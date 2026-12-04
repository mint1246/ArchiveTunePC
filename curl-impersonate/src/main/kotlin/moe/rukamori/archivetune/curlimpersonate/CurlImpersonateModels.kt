/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.curlimpersonate

import java.nio.charset.Charset

/** Common `lexiforest/curl-impersonate` v2.x browser TLS/HTTP2 impersonation profiles. */
object BrowserProfile {
    const val CHROME_136 = "chrome136"
    const val CHROME_131 = "chrome131"
    const val CHROME_124 = "chrome124"
    const val CHROME_131_ANDROID = "chrome131_android"
    const val FIREFOX_135 = "firefox135"
    const val SAFARI_180 = "safari180"
    const val EDGE_101 = "edge101"
}

data class CurlImpersonateRequest(
    val url: String,
    val method: String = "GET",
    val impersonate: String = BrowserProfile.CHROME_136,
    val defaultHeaders: Boolean = true,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val connectTimeoutMs: Int = 10_000,
    val timeoutMs: Int = 20_000,
    val followRedirects: Boolean = true,
    val maxRedirects: Int = 8,
    val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    val verifySsl: Boolean = true,
) {
    init {
        require(url.isNotBlank()) { "url must not be blank" }
        require(method.isNotBlank()) { "method must not be blank" }
        require(connectTimeoutMs >= 0) { "connectTimeoutMs must be non-negative" }
        require(timeoutMs >= 0) { "timeoutMs must be non-negative" }
        require(maxRedirects >= 0) { "maxRedirects must be non-negative" }
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CurlImpersonateRequest) return false
        return url == other.url &&
            method == other.method &&
            impersonate == other.impersonate &&
            defaultHeaders == other.defaultHeaders &&
            headers == other.headers &&
            (body contentEquals other.body) &&
            connectTimeoutMs == other.connectTimeoutMs &&
            timeoutMs == other.timeoutMs &&
            followRedirects == other.followRedirects &&
            maxRedirects == other.maxRedirects &&
            maxResponseBytes == other.maxResponseBytes &&
            verifySsl == other.verifySsl
    }

    override fun hashCode(): Int {
        var result = url.hashCode()
        result = 31 * result + method.hashCode()
        result = 31 * result + impersonate.hashCode()
        result = 31 * result + defaultHeaders.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (body?.contentHashCode() ?: 0)
        result = 31 * result + connectTimeoutMs
        result = 31 * result + timeoutMs
        result = 31 * result + followRedirects.hashCode()
        result = 31 * result + maxRedirects
        result = 31 * result + maxResponseBytes
        result = 31 * result + verifySsl.hashCode()
        return result
    }

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES: Int = 4 * 1024 * 1024
    }
}

data class CurlImpersonateResponse(
    val statusCode: Int,
    val body: ByteArray,
    val headers: Map<String, String>,
    val rawHeaders: List<Pair<String, String>>,
    val finalUrl: String,
) {
    val isSuccessful: Boolean
        get() = statusCode in 200..299

    fun bodyAsText(charset: Charset = Charsets.UTF_8): String = String(body, charset)

    /** Case-insensitive header lookup. */
    fun header(name: String): String? =
        rawHeaders.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second

    /** Returns all values for a multi-valued header such as `Set-Cookie`. */
    fun headers(name: String): List<String> =
        rawHeaders.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CurlImpersonateResponse) return false
        return statusCode == other.statusCode &&
            body.contentEquals(other.body) &&
            headers == other.headers &&
            rawHeaders == other.rawHeaders &&
            finalUrl == other.finalUrl
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + body.contentHashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + rawHeaders.hashCode()
        result = 31 * result + finalUrl.hashCode()
        return result
    }
}

class CurlImpersonateException(
    message: String,
    val nativeStatus: Int = -1,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
