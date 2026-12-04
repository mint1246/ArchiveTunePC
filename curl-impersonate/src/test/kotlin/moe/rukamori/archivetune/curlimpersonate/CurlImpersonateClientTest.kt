/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.curlimpersonate

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CurlImpersonateClientTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var client: CurlImpersonateClient

    @BeforeAll
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/echo") { ex ->
            val method = ex.requestMethod
            val reqBody = ex.requestBody.readAllBytes()
            val customHeader = ex.requestHeaders.getFirst("X-ArchiveTune-Test").orEmpty()
            val ua = ex.requestHeaders.getFirst("User-Agent").orEmpty()
            val payload = "method=$method|hdr=$customHeader|ua=$ua|body=${String(reqBody, StandardCharsets.UTF_8)}"
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.responseHeaders.add("X-Server-Tag", "ok")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/redirect") { ex ->
            ex.responseHeaders.add("X-Hop", "redirect")
            ex.responseHeaders.add("Location", "/final")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/final") { ex ->
            val payload = "שלום עולם こんにちは".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("X-Hop", "final")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/large") { ex ->
            val payload = ByteArray(256 * 1024) { 'A'.code.toByte() }
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
        client = CurlImpersonateClient(maxPoolSize = 4)
    }

    @AfterAll
    fun tearDown() {
        if (::client.isInitialized) client.close()
        if (::server.isInitialized) server.stop(0)
    }

    @Test
    fun reportsBoringSslCurlImpersonateVersion() {
        val version = client.curlVersion
        assertTrue(version.contains("libcurl/"), "Unexpected curl version: $version")
        assertTrue(version.contains("BoringSSL", ignoreCase = true), "Expected BoringSSL curl-impersonate, got: $version")
    }

    @Test
    fun getSendsImpersonatedChromeHeadersAndCustomHeaders() {
        val response = client.get(
            url = "$baseUrl/echo",
            headers = mapOf("X-ArchiveTune-Test" to "archivetune-ok-123"),
            impersonate = BrowserProfile.CHROME_136,
            defaultHeaders = true,
        )
        assertEquals(200, response.statusCode)
        val body = response.bodyAsText()
        assertTrue(body.contains("method=GET"), body)
        assertTrue(body.contains("hdr=archivetune-ok-123"), body)
        assertTrue(body.contains("Chrome/"), "Expected Chrome default User-Agent from curl_easy_impersonate, got: $body")
        assertEquals("ok", response.header("x-server-tag"))
    }

    @Test
    fun postPreservesUtf8HebrewAndJapaneseBody() {
        val sample = "קורדרוי - מילים לשיר / ヨルシカ"
        val response = client.post(
            url = "$baseUrl/echo",
            body = sample.toByteArray(StandardCharsets.UTF_8),
            headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
        )
        assertEquals(200, response.statusCode)
        assertTrue(response.bodyAsText().endsWith("body=$sample"), response.bodyAsText())
    }

    @Test
    fun redirectsResetHeadersAndUpdateFinalUrl() {
        val response = client.get("$baseUrl/redirect")
        assertEquals(200, response.statusCode)
        assertEquals("$baseUrl/final", response.finalUrl)
        assertEquals("final", response.header("X-Hop"))
        assertEquals("שלום עולם こんにちは", response.bodyAsText())
    }

    @Test
    fun enforcesMaxResponseBytesCeiling() {
        val ex = assertFailsWith<CurlImpersonateException> {
            client.execute(
                CurlImpersonateRequest(
                    url = "$baseUrl/large",
                    maxResponseBytes = 16 * 1024,
                ),
            )
        }
        assertEquals(-4, ex.nativeStatus, "Expected AT_ERR_TOO_LARGE (-4), got: ${ex.message}")
    }

    @Test
    fun rejectsUnknownImpersonateProfile() {
        val ex = assertFailsWith<CurlImpersonateException> {
            client.get("$baseUrl/echo", impersonate = "not_a_real_browser_profile_999")
        }
        assertEquals(-3, ex.nativeStatus, "Expected AT_ERR_IMPERSONATE (-3), got: ${ex.message}")
    }

    @Test
    fun concurrentPooledRequestsSucceed() = runBlocking {
        val responses = (1..8).map { i ->
            async {
                client.getAsync("$baseUrl/echo", headers = mapOf("X-ArchiveTune-Test" to "req-$i"))
            }
        }.awaitAll()
        assertEquals(8, responses.size)
        responses.forEachIndexed { idx, res ->
            assertEquals(200, res.statusCode)
            assertTrue(res.bodyAsText().contains("hdr=req-${idx + 1}"))
        }
    }

    @Test
    fun liveChromeTlsFingerprintAndHttpsVerification() {
        if (!java.lang.Boolean.getBoolean("archivetune.curlImpersonate.liveTests")) return

        val tls = client.get("https://tls.browserleaks.com/json", impersonate = BrowserProfile.CHROME_136)
        assertEquals(200, tls.statusCode, "tls.browserleaks.com returned ${tls.statusCode}")
        val tlsBody = tls.bodyAsText()
        assertTrue(tlsBody.contains("Chrome/136"), "Expected Chrome/136 UA, got: $tlsBody")
        assertTrue(tlsBody.contains("\"ja4\""), "Expected JA4 fingerprint payload, got: $tlsBody")

        val ddg = client.get(
            "https://duckduckgo.com/?q=%D7%A7%D7%95%D7%A8%D7%93%D7%A8%D7%95%D7%99+%D7%9E%D7%99%D7%9C%D7%99%D7%9D&ia=web",
            impersonate = BrowserProfile.CHROME_136,
        )
        assertEquals(200, ddg.statusCode, "DDG web returned ${ddg.statusCode}")
        assertTrue(ddg.body.size > 5_000, "Expected non-trivial DDG response (${ddg.body.size} bytes)")
    }
}
