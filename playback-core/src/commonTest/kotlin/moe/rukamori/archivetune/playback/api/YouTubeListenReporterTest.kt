package moe.rukamori.archivetune.playback.api

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeListenReporterTest {
    private class Recorder : YouTubeListenTransport {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        override suspend fun endpoints(videoId: String) = YouTubeListenEndpoints("history", "watchtime")
        override suspend fun ping(url: String, parameters: Map<String, String>): Boolean {
            calls.add(url to parameters)
            return true
        }
    }

    @Test
    fun historyOnceAndWatchtimeUsesActualPositionAndTheSameSession() = runTest {
        val transport = Recorder()
        val reporter = YouTubeListenReporter(backgroundScope) { transport }
        for (s in 0L..9) reporter.sample(1, "abcdefghijk", s * 1000, s * 1000, true, true)
        runCurrent()
        assertTrue(transport.calls.isEmpty())
        for (s in 10L..25) reporter.sample(1, "abcdefghijk", s * 1000, s * 1000, true, true)
        runCurrent()
        assertEquals(listOf("history", "watchtime"), transport.calls.map { it.first })
        for (s in 26L..55) reporter.sample(1, "abcdefghijk", s * 1000, s * 1000, true, true)
        runCurrent()
        assertEquals(listOf("history", "watchtime", "watchtime"), transport.calls.map { it.first })
        val nonce = transport.calls.first().second["cpn"]
        assertEquals(16, nonce?.length)
        assertTrue(transport.calls.all { it.second["cpn"] == nonce })
        assertEquals("55.000", transport.calls.last().second["ct"])
        assertEquals("10.000", transport.calls.last().second["st"])
        assertEquals("55.000", transport.calls.last().second["et"])
        for (s in 0L..10) reporter.sample(2, "abcdefghijk", s * 1000, (s + 56) * 1000, true, true)
        runCurrent()
        assertEquals(2, transport.calls.count { it.first == "history" })
        assertNotEquals(nonce, transport.calls.last().second["cpn"])
    }

    @Test
    fun doesNotIncludePausedOrSeekedSections() = runTest {
        val transport = Recorder()
        val reporter = YouTubeListenReporter(backgroundScope, minimumListenMs = { 2_000 }) { transport }
        reporter.sample(1, "abcdefghijk", 0, 0, true, true)
        reporter.sample(1, "abcdefghijk", 1_000, 1_000, false, true)
        reporter.sample(1, "abcdefghijk", 1_000, 10_000, false, true)
        reporter.sample(1, "abcdefghijk", 1_000, 11_000, true, true)
        reporter.discontinuity()
        reporter.sample(1, "abcdefghijk", 90_000, 12_000, true, true)
        reporter.sample(1, "abcdefghijk", 91_000, 13_000, true, true)
        runCurrent()
        assertEquals("0.000,90.000", transport.calls.last().second["st"])
        assertEquals("1.000,91.000", transport.calls.last().second["et"])
    }

    @Test
    fun disabledOrLocalOrLoggedOutDoesNotReport() = runTest {
        val transport = Recorder()
        val reporter = YouTubeListenReporter(backgroundScope, minimumListenMs = { 1_000 }) { transport }
        for (s in 0L..12) reporter.sample(1, "abcdefghijk", s * 1000, s * 1000, true, false)
        for (s in 0L..12) reporter.sample(2, "local:abc", s * 1000, (s + 13) * 1000, true, true)
        val signedOut = YouTubeListenReporter(backgroundScope) { null }
        for (s in 0L..11) signedOut.sample(1, "abcdefghijk", s * 1000, s * 1000, true, true)
        runCurrent()
        assertTrue(transport.calls.isEmpty())
    }
}
