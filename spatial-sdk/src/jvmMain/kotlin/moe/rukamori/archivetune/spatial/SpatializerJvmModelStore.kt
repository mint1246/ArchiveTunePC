/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Verified R2 downloader & local cache for the MobileSpatialNet v3 streaming weight pack on JVM
 * platforms (Android and Desktop). Uses atomic `.part` download + SHA-256 verification.
 */
class SpatializerJvmModelStore(
    private val rootDir: File,
    private val manifestUrl: String = SpatializerModelSpec.MANIFEST_URL,
) {
    private val lock = Mutex()

    @Volatile
    private var cachedWeights: SpatializerModelWeights? = null

    fun modelFile(): File = File(rootDir, SpatializerModelSpec.FILE)

    fun isInstalled(): Boolean = isVerified(modelFile())

    fun cachedWeightsOrNull(): SpatializerModelWeights? = cachedWeights

    /** Loads already-cached verified weights from disk without touching the network. */
    fun loadCachedOrNull(): SpatializerModelWeights? {
        cachedWeights?.let { return it }
        val envOverride = System.getenv(SpatializerModelSpec.MODEL_PATH_ENV)?.trim()?.takeIf { it.isNotEmpty() }
        if (envOverride != null) {
            val envFile = File(envOverride)
            if (envFile.isFile) {
                return SpatializerModelWeights.parse(envFile.readBytes()).also { cachedWeights = it }
            }
        }
        val file = modelFile()
        if (!isVerified(file)) return null
        return SpatializerModelWeights.parse(file.readBytes()).also { cachedWeights = it }
    }

    /** Ensures the verified R2 weight pack is present locally and returns parsed weights. */
    suspend fun ensureWeights(
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): SpatializerModelWeights =
        lock.withLock {
            loadCachedOrNull()?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                rootDir.mkdirs()
                val destination = modelFile()
                if (!isVerified(destination)) {
                    val downloadUrl = resolveModelUrl(manifestUrl)
                    val temp = File(rootDir, ".${SpatializerModelSpec.FILE}.${UUID.randomUUID()}.part")
                    try {
                        downloadVerified(downloadUrl, temp, onProgress)
                        if (destination.exists() && !destination.delete()) {
                            error("Could not replace ${destination.name}")
                        }
                        if (!temp.renameTo(destination)) {
                            temp.copyTo(destination, overwrite = true)
                            temp.delete()
                        }
                        check(isVerified(destination)) {
                            "Downloaded ${destination.name} failed SHA-256 verification"
                        }
                    } finally {
                        temp.delete()
                    }
                }
                SpatializerModelWeights.parse(destination.readBytes()).also { cachedWeights = it }
            }
        }

    private fun resolveModelUrl(manifestUrl: String): String {
        // Validate live R2 manifest metadata first (ensures file matches pinned spec)
        val manifestText = fetchText(manifestUrl)
        check(manifestText.contains(SpatializerModelSpec.SHA256)) {
            "Spatializer manifest SHA-256 does not match pinned ${SpatializerModelSpec.VERSION}"
        }
        check(manifestText.contains(SpatializerModelSpec.FILE)) {
            "Spatializer manifest does not list ${SpatializerModelSpec.FILE}"
        }
        val base = manifestUrl.substringBeforeLast('/')
        return "$base/${SpatializerModelSpec.FILE}"
    }

    private fun fetchText(url: String): String {
        val conn = openConnection(url, "application/json", 15_000, 20_000)
        return try {
            check(conn.responseCode in 200..299) { "Model manifest HTTP ${conn.responseCode}" }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun downloadVerified(
        url: String,
        destination: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val conn = openConnection(url, "application/octet-stream", 15_000, 60_000)
        try {
            check(conn.responseCode in 200..299) { "Spatializer model HTTP ${conn.responseCode}" }
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            FileOutputStream(destination).use { out ->
                conn.inputStream.buffered(64 * 1024).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        downloaded += n
                        check(downloaded <= SpatializerModelSpec.SIZE) {
                            "${SpatializerModelSpec.FILE} exceeded pinned size ${SpatializerModelSpec.SIZE}"
                        }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        onProgress(downloaded, SpatializerModelSpec.SIZE)
                    }
                    out.fd.sync()
                }
            }
            check(downloaded == SpatializerModelSpec.SIZE) {
                "${SpatializerModelSpec.FILE} incomplete: $downloaded / ${SpatializerModelSpec.SIZE}"
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            check(actualHash == SpatializerModelSpec.SHA256) {
                "${SpatializerModelSpec.FILE} SHA-256 mismatch: $actualHash"
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(
        url: String,
        accept: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "ArchiveTune/16.3.0")
            setRequestProperty("Cache-Control", "no-cache")
        }

    private fun isVerified(file: File): Boolean {
        if (!file.isFile || file.length() != SpatializerModelSpec.SIZE) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual == SpatializerModelSpec.SHA256
    }
}
