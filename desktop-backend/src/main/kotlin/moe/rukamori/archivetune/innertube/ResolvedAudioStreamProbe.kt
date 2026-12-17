/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.innertube

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Redaction-safe result of the ranged requests used to validate a freshly resolved stream. */
data class AudioStreamProbeResult(
    val httpStatus: Int,
    val bytesRead: Int,
    val rangedResponse: Boolean,
    val resolvedUrl: String? = null,
)

/** HTTP-only probe failure; deliberately carries no signed URL or request headers. */
class AudioStreamProbeHttpException(
    val httpStatus: Int,
) : IllegalStateException("Resolved audio stream probe returned HTTP $httpStatus")

/**
 * Verifies that the exact URL and headers handed to the desktop player are usable for more than the
 * first media range. libVLC seeks while opening WebM/MP4 streams, so a URL that accepts bytes at
 * offset zero but rejects a later range can otherwise begin playing and fail a moment later. Probe
 * the first bytes, then (when the total size is known) a tiny range at the end of the object before
 * returning the stream to the player.
 *
 * The probe follows the same HTTP redirects as libVLC's range transport, and never includes the
 * signed URL, headers, cookies, or tokens in an exception message.
 */
fun probeResolvedAudioStream(stream: ResolvedAudioStream, includeTailProbe: Boolean = true): Result<AudioStreamProbeResult> =
    runCatching {
        val first = probeRange(stream.url, stream.requestHeaders, 0L, MAX_PROBE_BYTES)
        val effectiveUrl = adoptRedirectedMediaUrl(stream.url, first.finalUrl)
        val totalLength = first.contentRangeTotal
        val tailFinalUrl =
            if (includeTailProbe && totalLength != null && totalLength > first.bytesRead) {
                val tailStart = (totalLength - MAX_PROBE_BYTES).coerceAtLeast(first.bytesRead.toLong())
                probeRange(effectiveUrl, stream.requestHeaders, tailStart, MAX_PROBE_BYTES).finalUrl
            } else {
                effectiveUrl
            }
        AudioStreamProbeResult(
            httpStatus = first.httpStatus,
            bytesRead = first.bytesRead,
            rangedResponse = first.rangedResponse,
            resolvedUrl = adoptRedirectedMediaUrl(effectiveUrl, tailFinalUrl),
        )
    }

/** The process resolver's CDN validation must also stop promptly on queue changes/cancellation. */
suspend fun probeResolvedAudioStreamCancellable(stream: ResolvedAudioStream, includeTailProbe: Boolean = true): Result<AudioStreamProbeResult> =
    try {
        val first = probeRangeCancellable(stream.url, stream.requestHeaders, 0L)
        val effectiveUrl = adoptRedirectedMediaUrl(stream.url, first.finalUrl)
        val tailFinalUrl =
            first.contentRangeTotal?.takeIf { includeTailProbe && it > first.bytesRead }?.let { length ->
                probeRangeCancellable(
                    effectiveUrl,
                    stream.requestHeaders,
                    (length - MAX_PROBE_BYTES).coerceAtLeast(first.bytesRead.toLong()),
                ).finalUrl
            } ?: effectiveUrl
        Result.success(
            AudioStreamProbeResult(
                httpStatus = first.httpStatus,
                bytesRead = first.bytesRead,
                rangedResponse = first.rangedResponse,
                resolvedUrl = adoptRedirectedMediaUrl(effectiveUrl, tailFinalUrl),
            ),
        )
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: AudioStreamProbeHttpException) {
        Result.failure(failure)
    } catch (_: Exception) {
        Result.failure(IOException("Resolved audio stream probe failed"))
    }

private suspend fun probeRangeCancellable(
    url: String,
    requestHeaders: Map<String, String>,
    offset: Long,
): RangeProbeResult {
    val request = Request.Builder().url(url)
        .apply { requestHeaders.forEach { (name, value) -> header(name, value) } }
        .header("Range", "bytes=$offset-${offset + MAX_PROBE_BYTES - 1}")
        .build()
    val result = suspendCancellableCoroutine<Result<RangeProbeResult>> { continuation ->
        val call = PROBE_CLIENT.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(Result.failure(IOException("Resolved audio stream probe failed")))
            }

            override fun onResponse(call: Call, response: Response) {
                val probed = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw AudioStreamProbeHttpException(it.code)
                        val bytesRead = it.body.byteStream().readNBytes(MAX_PROBE_BYTES).size
                        check(bytesRead > 0) { "Resolved audio stream probe returned no audio bytes" }
                        val range = it.header("Content-Range")
                        RangeProbeResult(
                            httpStatus = it.code,
                            bytesRead = bytesRead,
                            rangedResponse = it.code == 206 || range != null,
                            contentRangeTotal = range?.substringAfterLast('/')?.toLongOrNull(),
                            finalUrl = it.request.url.toString(),
                        )
                    }
                }
                continuation.resume(probed)
            }
        })
    }
    return result.getOrThrow()
}

private data class RangeProbeResult(
    val httpStatus: Int,
    val bytesRead: Int,
    val rangedResponse: Boolean,
    val contentRangeTotal: Long?,
    val finalUrl: String,
)

private fun probeRange(
    url: String,
    requestHeaders: Map<String, String>,
    offset: Long,
    maxBytes: Int,
): RangeProbeResult {
    val endInclusive = offset + maxBytes - 1L
    val request =
        Request.Builder()
            .url(url)
            .header("Range", "bytes=$offset-$endInclusive")
            .apply { requestHeaders.forEach { (name, value) -> header(name, value) } }
            .build()
    PROBE_CLIENT.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw AudioStreamProbeHttpException(response.code)
        val bytesRead = response.body.byteStream().readNBytes(maxBytes).size
        check(bytesRead > 0) { "Resolved audio stream probe returned no audio bytes" }
        val contentRange = response.header("Content-Range")
        return RangeProbeResult(
            httpStatus = response.code,
            bytesRead = bytesRead,
            rangedResponse = response.code == 206 || contentRange != null,
            contentRangeTotal = contentRange
                ?.substringAfterLast('/', missingDelimiterValue = "")
                ?.takeUnless { it == "*" }
                ?.toLongOrNull(),
            finalUrl = response.request.url.toString(),
        )
    }
}

/**
 * Keeps a CDN 302 redirect target (common on niche/cold-edge googlevideo tracks) so the tail probe
 * and libVLC's ranged callback transport reuse the warm edge socket instead of re-paying 302 hops.
 * Refuses HTTPS->HTTP downgrades or redirects off the googlevideo CDN host family.
 */
internal fun adoptRedirectedMediaUrl(originalUrl: String, finalUrl: String): String {
    if (originalUrl == finalUrl) return originalUrl
    val originalUri = runCatching { java.net.URI(originalUrl) }.getOrNull() ?: return originalUrl
    val finalUri = runCatching { java.net.URI(finalUrl) }.getOrNull() ?: return originalUrl
    val originalScheme = originalUri.scheme?.lowercase() ?: return originalUrl
    val finalScheme = finalUri.scheme?.lowercase() ?: return originalUrl
    if (originalScheme == "https" && finalScheme != "https") return originalUrl
    if (finalScheme !in setOf("http", "https")) return originalUrl
    val originalHost = originalUri.host?.lowercase().orEmpty()
    val finalHost = finalUri.host?.lowercase().orEmpty()
    if (finalHost.isBlank()) return originalUrl
    val originalIsGoogleVideo = originalHost == "googlevideo.com" || originalHost.endsWith(".googlevideo.com")
    val finalIsGoogleVideo = finalHost == "googlevideo.com" || finalHost.endsWith(".googlevideo.com")
    if (originalIsGoogleVideo && !finalIsGoogleVideo) return originalUrl
    return finalUrl
}

private const val MAX_PROBE_BYTES = 1_024

private val PROBE_CLIENT: OkHttpClient =
    desktopStreamHttpClient().newBuilder()
        // VLC's VlcjCallbackMedia enables both redirect modes for the same media URL. Rejecting a
        // playable 301/302 here would discard a stream the player can actually open.
        .followRedirects(true)
        .followSslRedirects(true)
        // Tolerate high-RTT / 302-redirecting niche CDN edges while still staying bounded inside
        // the native fast-path timeout budget.
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()
