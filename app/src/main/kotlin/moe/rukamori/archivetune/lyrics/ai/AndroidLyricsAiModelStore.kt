/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.sdk.stems.AndroidStemModelSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

data class AndroidAiAssetSpec(
    val key: String,
    val file: String,
    val size: Long,
    val sha256: String,
)

data class AndroidAiModelSpec(
    val id: String,
    val manifestKey: String,
    val version: String,
    val file: String,
    val size: Long,
    val sha256: String,
    val assets: List<AndroidAiAssetSpec> = emptyList(),
)

data class AndroidAiModelBundle(
    val spec: AndroidAiModelSpec,
    val model: File,
    val assets: Map<String, File>,
) {
    fun asset(key: String): File = checkNotNull(assets[key]) { "Missing model asset '$key' for ${spec.id}" }
}

object AndroidLyricsAiModels {
    val LYRICS_EXTRACTOR =
        AndroidAiModelSpec(
            id = "lyrics-extractor",
            manifestKey = "lyricsExtractor",
            version = "mmbert-lyrics-line-v4-nbits8",
            file = "mmbert-lyrics-line-v4-nbits8.onnx",
            size = 143_352_066L,
            sha256 = "70e96cf296e358b12efe8598e5ed751a4deb000d17452f9519e87bbf808e9b0f",
            assets =
                listOf(
                    AndroidAiAssetSpec(
                        key = "tokenizer",
                        file = "mmbert-lyrics-v2.tokenizer.json",
                        size = 34_363_188L,
                        sha256 = "609d8f4c067cd3950f88594c5a802616cea245823836ef5848ee4fc40aab5b6f",
                    ),
                ),
        )

    val LINK_SCORER =
        AndroidAiModelSpec(
            id = "lyrics-link-scorer",
            manifestKey = "lyricsLinkScorer",
            version = "mini-jev-link-v1",
            file = "mini-jev-link-v1.onnx",
            size = 3_282_089L,
            sha256 = "22620917f12eccb0b3a5193ad901d15412e48d5212bbc8b752520c4c6babd5a6",
        )

    val LYRICS_ALIGNER =
        AndroidAiModelSpec(
            id = "lyrics-aligner",
            manifestKey = "lyricsAligner",
            version = "zipa-dual-v3-nbits8",
            file = "zipa-dual-v3-nbits8.onnx",
            size = 82_308_832L,
            sha256 = "b1870ed37cc084634abfb93cddc79c04dd77f120f727b4c89c7cc5acdc95ae29",
            assets =
                listOf(
                    AndroidAiAssetSpec(
                        key = "tokens",
                        file = "zipa-small-crctc-ns-700k.tokens.txt",
                        size = 769L,
                        sha256 = "f8e042a0c9130532b22d03ec7cae2f75a23fbec70c450c31a8efb51787b2b8fe",
                    ),
                ),
        )

    val HEBREW_G2P =
        AndroidAiModelSpec(
            id = "hebrew-g2p",
            manifestKey = "hebrewG2p",
            version = "renikud-onnx-v1",
            file = "renikud-onnx-v1.onnx",
            size = 20_620_594L,
            sha256 = "8b881a3a8f00283d86c6d1feea44d37e09c1ea6609a4de7d820d937e7f3dbbca",
        )
}

/**
 * Verified, atomic multi-asset ONNX model store backed by ArchiveTune's R2 model manifest.
 * Uses a fast verified-stamp check (size + mtime + expected SHA-256) so previously verified
 * models do not re-hash 100+ MB on every song lookup.
 */
class AndroidLyricsAiModelStore(
    private val root: File,
    private val manifestUrl: String = AndroidStemModelSpec.MANIFEST_URL,
) {
    private val lock = Mutex()
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .followRedirects(true)
            .build()

    fun findVerifiedBundle(spec: AndroidAiModelSpec): AndroidAiModelBundle? {
        val modelFile = File(root, spec.file)
        if (!isFastVerified(modelFile, spec.size, spec.sha256)) return null
        val assets = LinkedHashMap<String, File>()
        for (asset in spec.assets) {
            val file = File(root, asset.file)
            if (!isFastVerified(file, asset.size, asset.sha256)) return null
            assets[asset.key] = file
        }
        return AndroidAiModelBundle(spec = spec, model = modelFile, assets = assets)
    }

    suspend fun ensureBundle(
        spec: AndroidAiModelSpec,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): AndroidAiModelBundle =
        lock.withLock {
            withContext(Dispatchers.IO) {
                root.mkdirs()
                findVerifiedBundle(spec)?.let { return@withContext it }

                val manifestText = fetchManifestText()
                val manifestEntry = parseManifestEntry(manifestText, spec)
                val totalBytes = manifestEntry.size + manifestEntry.assets.sumOf { it.size }
                var completedBeforeCurrent = 0L

                val modelFile =
                    ensureFile(
                        fileName = manifestEntry.file,
                        expectedSize = manifestEntry.size,
                        expectedSha256 = manifestEntry.sha256,
                        onFileProgress = { dl -> onProgress(completedBeforeCurrent + dl, totalBytes) },
                    )
                completedBeforeCurrent += manifestEntry.size

                val assetFiles = LinkedHashMap<String, File>()
                for (asset in manifestEntry.assets) {
                    val file =
                        ensureFile(
                            fileName = asset.file,
                            expectedSize = asset.size,
                            expectedSha256 = asset.sha256,
                            onFileProgress = { dl -> onProgress(completedBeforeCurrent + dl, totalBytes) },
                        )
                    completedBeforeCurrent += asset.size
                    assetFiles[asset.key] = file
                }

                onProgress(totalBytes, totalBytes)
                AndroidAiModelBundle(spec = spec, model = modelFile, assets = assetFiles)
            }
        }

    private suspend fun ensureFile(
        fileName: String,
        expectedSize: Long,
        expectedSha256: String,
        onFileProgress: (Long) -> Unit,
    ): File {
        val destination = File(root, fileName)
        if (isFastVerified(destination, expectedSize, expectedSha256)) {
            onFileProgress(expectedSize)
            return destination
        }
        if (destination.isFile && destination.length() == expectedSize && sha256Hex(destination) == expectedSha256) {
            writeVerifiedStamp(destination, expectedSize, expectedSha256)
            onFileProgress(expectedSize)
            return destination
        }

        val temporary = File(root, ".$fileName.${UUID.randomUUID()}.part")
        val url = resolveRelativeUrl(manifestUrl, fileName)
        try {
            downloadVerified(url, temporary, expectedSize, expectedSha256, onFileProgress)
            if (destination.exists() && !destination.delete()) {
                error("Could not replace old model asset $fileName")
            }
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
            writeVerifiedStamp(destination, expectedSize, expectedSha256)
            return destination
        } finally {
            temporary.delete()
        }
    }

    private fun fetchManifestText(): String {
        val request =
            Request.Builder()
                .url(manifestUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
        http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Model manifest HTTP ${response.code}" }
            return response.body?.string() ?: error("Empty model manifest response")
        }
    }

    private suspend fun downloadVerified(
        url: String,
        destination: File,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: (Long) -> Unit,
    ) {
        val request =
            Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", USER_AGENT)
                .build()
        http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Model download HTTP ${response.code} for $url" }
            val body = response.body ?: error("Empty response body for $url")
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            onProgress(0L)
            FileOutputStream(destination).use { output ->
                body.byteStream().buffered(512 * 1024).use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        downloaded += read
                        check(downloaded <= expectedSize) {
                            "Downloaded model exceeded pinned size ($downloaded > $expectedSize)"
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        onProgress(downloaded)
                    }
                    output.fd.sync()
                }
            }
            check(downloaded == expectedSize) { "Incomplete model download: $downloaded / $expectedSize" }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            check(actualHash == expectedSha256) {
                "SHA-256 mismatch for $url: expected $expectedSha256, got $actualHash"
            }
        }
    }

    private fun parseManifestEntry(rawJson: String, spec: AndroidAiModelSpec): AndroidAiModelSpec {
        val rootJson = JSONObject(rawJson)
        val models = rootJson.optJSONObject("models") ?: error("Manifest missing 'models' object")
        val entry = models.optJSONObject(spec.manifestKey) ?: error("Manifest missing models.${spec.manifestKey}")
        val file = entry.getString("file")
        val size = entry.getLong("size")
        val sha = entry.getString("sha256").lowercase()
        check(file == spec.file && size == spec.size && sha == spec.sha256) {
            "Pinned manifest mismatch for ${spec.id}"
        }
        val assetsJson = entry.optJSONObject("assets")
        for (asset in spec.assets) {
            val assetObj = assetsJson?.optJSONObject(asset.key)
                ?: error("Manifest missing models.${spec.manifestKey}.assets.${asset.key}")
            check(
                assetObj.getString("file") == asset.file &&
                    assetObj.getLong("size") == asset.size &&
                    assetObj.getString("sha256").lowercase() == asset.sha256,
            ) { "Pinned asset mismatch for ${spec.id}.${asset.key}" }
        }
        return spec
    }

    private fun stampFile(target: File): File = File(target.parentFile, ".${target.name}.verified")

    private fun isFastVerified(file: File, expectedSize: Long, expectedSha256: String): Boolean {
        if (!file.isFile || file.length() != expectedSize) return false
        val stamp = stampFile(file)
        if (!stamp.isFile) return false
        val expectedStamp = "$expectedSize:${file.lastModified()}:$expectedSha256"
        return runCatching { stamp.readText(Charsets.UTF_8).trim() == expectedStamp }.getOrDefault(false)
    }

    private fun writeVerifiedStamp(file: File, expectedSize: Long, expectedSha256: String) {
        runCatching {
            stampFile(file).writeText("$expectedSize:${file.lastModified()}:$expectedSha256", Charsets.UTF_8)
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(512 * 1024).use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun resolveRelativeUrl(baseUrl: String, relativeFile: String): String =
        URI(baseUrl).resolve(relativeFile).toString()

    private companion object {
        const val USER_AGENT = "ArchiveTune/Android"
    }
}
