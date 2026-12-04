/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.curlimpersonate

import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single reusable `libcurl-impersonate` session (retains TLS session cache, HTTP/2 connections,
 * and optional cookie jar file across requests). Thread-safe via internal lock.
 */
class CurlImpersonateSession internal constructor(
    private val native: CurlImpersonateNative,
    cookieFile: Path? = null,
    caBundlePath: Path? = null,
) : Closeable {
    private val lock = Any()
    private var handle: Pointer? = native.sessionCreate(
        cookieFile = cookieFile?.toAbsolutePath()?.normalize()?.toString(),
        caBundlePath = caBundlePath?.toAbsolutePath()?.normalize()?.toString(),
    ) ?: throw CurlImpersonateException("Failed to allocate native curl-impersonate session")

    fun execute(request: CurlImpersonateRequest): CurlImpersonateResponse {
        synchronized(lock) {
            val session = checkNotNull(handle) { "CurlImpersonateSession is closed" }
            val headerBlob = serializeHeaders(request.headers)
            val bodyBytes = request.body
            val bodyMem = if (bodyBytes != null && bodyBytes.isNotEmpty()) {
                Memory(bodyBytes.size.toLong()).apply { write(0, bodyBytes, 0, bodyBytes.size) }
            } else {
                null
            }

            val rc = native.sessionPerform(
                session = session,
                method = request.method.uppercase(),
                url = request.url,
                impersonate = request.impersonate,
                defaultHeaders = request.defaultHeaders,
                headersBlob = headerBlob,
                reqBody = bodyMem,
                reqBodyLen = bodyBytes?.size ?: 0,
                connectTimeoutMs = request.connectTimeoutMs,
                timeoutMs = request.timeoutMs,
                followRedirects = request.followRedirects,
                maxRedirects = request.maxRedirects,
                maxResponseBytes = request.maxResponseBytes,
                verifySsl = request.verifySsl,
            )
            if (rc != 0) {
                val detail = native.sessionLastError(session).trim()
                throw CurlImpersonateException(
                    detail.ifBlank { "curl-impersonate request failed (native status $rc)" },
                    nativeStatus = rc,
                )
            }

            val status = native.responseStatus(session)
            val bodyLen = native.responseBodyLen(session)
            val responseBody = if (bodyLen > 0) {
                val mem = Memory(bodyLen.toLong())
                val copied = native.responseCopyBody(session, mem, bodyLen)
                mem.getByteArray(0, copied)
            } else {
                ByteArray(0)
            }
            val rawHeaderText = native.responseHeaders(session)
            val rawHeaders = parseRawHeaders(rawHeaderText)
            val headerMap = buildMap<String, String> {
                for ((k, v) in rawHeaders) {
                    put(k.lowercase(), v)
                }
            }
            val finalUrl = native.responseFinalUrl(session).ifBlank { request.url }
            return CurlImpersonateResponse(
                statusCode = status,
                body = responseBody,
                headers = headerMap,
                rawHeaders = rawHeaders,
                finalUrl = finalUrl,
            )
        }
    }

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = BrowserProfile.CHROME_136,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse =
        execute(
            CurlImpersonateRequest(
                url = url,
                method = "GET",
                impersonate = impersonate,
                defaultHeaders = defaultHeaders,
                headers = headers,
                timeoutMs = timeoutMs,
            ),
        )

    fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = BrowserProfile.CHROME_136,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
        }
        val mergedHeaders = buildMap {
            put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            putAll(headers)
        }
        return execute(
            CurlImpersonateRequest(
                url = url,
                method = "POST",
                impersonate = impersonate,
                defaultHeaders = defaultHeaders,
                headers = mergedHeaders,
                body = encoded.toByteArray(StandardCharsets.UTF_8),
                timeoutMs = timeoutMs,
            ),
        )
    }

    override fun close() {
        synchronized(lock) {
            handle?.let(native::sessionDestroy)
            handle = null
        }
    }

    internal companion object {
        internal fun serializeHeaders(headers: Map<String, String>): String {
            if (headers.isEmpty()) return ""
            return headers.entries.joinToString("\n") { (rawKey, rawValue) ->
                val key = rawKey.replace("\r", "").replace("\n", "").trim()
                val value = rawValue.replace("\r", "").replace("\n", "").trim()
                require(key.isNotEmpty()) { "Header name must not be blank" }
                "$key: $value"
            }
        }

        internal fun parseRawHeaders(raw: String): List<Pair<String, String>> {
            if (raw.isBlank()) return emptyList()
            val result = mutableListOf<Pair<String, String>>()
            for (rawLine in raw.lineSequence()) {
                val line = rawLine.trimEnd('\r')
                if (line.isEmpty() || line.startsWith("HTTP/", ignoreCase = true)) continue
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                if (name.isNotEmpty()) {
                    result += name to value
                }
            }
            return result
        }
    }
}

/**
 * Pooled, thread-safe Kotlin client for `libcurl-impersonate` (Chrome/Firefox/Safari TLS + HTTP/2
 * fingerprinting). Maintains up to [maxPoolSize] warm sessions so concurrent callers run in
 * parallel without sharing a global blocking lock.
 */
class CurlImpersonateClient(
    nativeDirectory: Path? = null,
    private val defaultImpersonate: String = BrowserProfile.CHROME_136,
    private val maxPoolSize: Int = 4,
    private val caBundlePath: Path? = null,
) : Closeable {
    init {
        require(maxPoolSize in 1..16) { "maxPoolSize must be in 1..16" }
    }

    private val native = CurlImpersonateNative.load(nativeDirectory)
    private val pool = ArrayBlockingQueue<CurlImpersonateSession>(maxPoolSize)
    private val closed = AtomicBoolean(false)

    val curlVersion: String
        get() = native.curlVersion()

    fun newSession(cookieFile: Path? = null): CurlImpersonateSession {
        check(!closed.get()) { "CurlImpersonateClient is closed" }
        return CurlImpersonateSession(native, cookieFile = cookieFile, caBundlePath = caBundlePath)
    }

    fun execute(request: CurlImpersonateRequest): CurlImpersonateResponse {
        check(!closed.get()) { "CurlImpersonateClient is closed" }
        val session = pool.poll() ?: CurlImpersonateSession(native, cookieFile = null, caBundlePath = caBundlePath)
        var keep = false
        return try {
            val response = session.execute(request)
            keep = !closed.get() && pool.offer(session)
            response
        } finally {
            if (!keep) {
                session.close()
            }
        }
    }

    suspend fun executeAsync(request: CurlImpersonateRequest): CurlImpersonateResponse =
        withContext(Dispatchers.IO) { execute(request) }

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = defaultImpersonate,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse =
        execute(
            CurlImpersonateRequest(
                url = url,
                method = "GET",
                impersonate = impersonate,
                defaultHeaders = defaultHeaders,
                headers = headers,
                timeoutMs = timeoutMs,
            ),
        )

    suspend fun getAsync(
        url: String,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = defaultImpersonate,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse =
        withContext(Dispatchers.IO) { get(url, headers, impersonate, defaultHeaders, timeoutMs) }

    fun post(
        url: String,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = defaultImpersonate,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse =
        execute(
            CurlImpersonateRequest(
                url = url,
                method = "POST",
                impersonate = impersonate,
                defaultHeaders = defaultHeaders,
                headers = headers,
                body = body,
                timeoutMs = timeoutMs,
            ),
        )

    fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = defaultImpersonate,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
        }
        val mergedHeaders = buildMap {
            put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            putAll(headers)
        }
        return post(url, encoded.toByteArray(StandardCharsets.UTF_8), mergedHeaders, impersonate, defaultHeaders, timeoutMs)
    }

    suspend fun postFormAsync(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        impersonate: String = defaultImpersonate,
        defaultHeaders: Boolean = true,
        timeoutMs: Int = 20_000,
    ): CurlImpersonateResponse =
        withContext(Dispatchers.IO) { postForm(url, form, headers, impersonate, defaultHeaders, timeoutMs) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        while (true) {
            val session = pool.poll() ?: break
            session.close()
        }
    }

    companion object {
        fun isAvailable(nativeDirectory: Path? = null): Boolean =
            CurlImpersonateNative.findNativeDirectory(nativeDirectory) != null
    }
}
