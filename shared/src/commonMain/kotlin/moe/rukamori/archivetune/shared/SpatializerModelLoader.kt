/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.rukamori.archivetune.spatial.SpatialSha256
import moe.rukamori.archivetune.spatial.SpatializerModelSpec
import moe.rukamori.archivetune.spatial.SpatializerModelWeights

/**
 * Cross-platform (iOS Darwin / JVM) verified R2 loader for MobileSpatialNet v3 streaming weights.
 * Checks the platform byte cache first, otherwise validates the R2 manifest, downloads the ~350 KB
 * `mobile-spatialnet-v3-stream.nsm` file, verifies SHA-256, and persists it locally.
 */
internal class SharedSpatializerModelLoader(
    private val httpClient: HttpClient?,
    private val platformBridge: MusicPlatformBridge,
) {
    private val lock = Mutex()
    private var cached: SpatializerModelWeights? = null

    fun cachedOrNull(): SpatializerModelWeights? = cached

    suspend fun ensureWeights(): SpatializerModelWeights? = lock.withLock {
        cached?.let { return@withLock it }

        // 1. Try local verified cache first (instant, zero network!)
        val localBytes = runCatching { platformBridge.readCachedSpatialModelBytes() }.getOrNull()
        if (localBytes != null && isVerified(localBytes)) {
            return@withLock SpatializerModelWeights.parse(localBytes).also { cached = it }
        }

        val client = httpClient ?: return@withLock null

        // 2. Verify live R2 manifest pins the expected version & SHA-256
        val manifestResp = client.get(SpatializerModelSpec.MANIFEST_URL) {
            header("User-Agent", "ArchiveTune/16.3.0")
            header("Cache-Control", "no-cache")
        }
        if (!manifestResp.status.isSuccess()) return@withLock null
        val manifestText = manifestResp.bodyAsText()
        if (!manifestText.contains(SpatializerModelSpec.SHA256)) return@withLock null

        // 3. Download compact ~347 KB streaming weight pack & verify SHA-256
        val modelResp = client.get(SpatializerModelSpec.MODEL_URL) {
            header("User-Agent", "ArchiveTune/16.3.0")
        }
        if (!modelResp.status.isSuccess()) return@withLock null
        val bytes = modelResp.bodyAsBytes()
        if (!isVerified(bytes)) return@withLock null

        runCatching { platformBridge.writeCachedSpatialModelBytes(bytes) }
        SpatializerModelWeights.parse(bytes).also { cached = it }
    }

    private fun isVerified(bytes: ByteArray): Boolean =
        bytes.size.toLong() == SpatializerModelSpec.SIZE &&
            SpatialSha256.hex(bytes) == SpatializerModelSpec.SHA256
}
