/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class InMemoryMusicStore : MusicStore {
    var payload: String? = null
    var writeCount = 0
    override suspend fun read(): String? = payload
    override suspend fun write(json: String) {
        writeCount++
        payload = json
    }
}

private class CountingLyricsRepository(
    private val response: () -> List<LyricsLine>,
) : LyricsRepository {
    var fetchCalls = 0
    var versionFetchCalls = 0
    override suspend fun fetch(track: MusicTrack): List<LyricsLine> {
        fetchCalls++
        return response()
    }

    override suspend fun searchVersions(track: MusicTrack): List<LyricsVersion> = emptyList()

    override suspend fun fetchVersion(version: LyricsVersion): List<LyricsLine> {
        versionFetchCalls++
        return listOf(LyricsLine(startTimeMs = 2_000L, text = "Selected version line", endTimeMs = 4_000L))
    }

    override suspend fun invalidate(track: MusicTrack) = Unit
    override fun close() = Unit
}

class PersistentLyricsCacheTest {
    @Test
    fun roundTripsWordTimedLinesVersionAndEvictsLru() = runTest {
        val store = InMemoryMusicStore()
        val cache = PersistentLyricsCache(store, maxEntries = 2)
        val entry1 =
            CachedLyricsEntry(
                lines = listOf(
                    LyricsLine(
                        startTimeMs = 1_000L,
                        text = "Hello world",
                        endTimeMs = 3_000L,
                        words = listOf(
                            LyricsWord("Hello", 1_000L, 1_800L, background = false),
                            LyricsWord("world", 1_900L, 3_000L, background = true),
                        ),
                    ),
                ),
                source = LyricsSource.YOULY_PLUS,
                selectedVersion = LyricsVersion(
                    id = 42L,
                    title = "Song",
                    artist = "Artist",
                    album = "Album",
                    durationSeconds = 200.0,
                    isSynced = true,
                    provider = LyricsProvider.YOULY_PLUS,
                    wordTimed = true,
                    preview = "Hello world",
                    lineCount = 1,
                    characterCount = 11,
                ),
            )
        val entry2 = CachedLyricsEntry(lines = listOf(LyricsLine(null, "Plain two")), source = LyricsSource.DEFAULT)
        val entry3 = CachedLyricsEntry(lines = listOf(LyricsLine(null, "Plain three")), source = LyricsSource.DEFAULT)

        cache.put("t1", entry1)
        cache.put("t2", entry2)
        // Touch t1 so t2 becomes least-recently-used.
        assertEquals(entry1, cache.get("t1"))
        cache.put("t3", entry3)

        val reopened = PersistentLyricsCache(store, maxEntries = 2)
        assertEquals(2, reopened.size())
        assertEquals(entry1, reopened.get("t1"))
        assertNull(reopened.get("t2"))
        assertEquals(entry3, reopened.get("t3"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lyricsControllerLoadsFromDiskCacheAcrossRestartsAndRefreshesOnDemand() = runTest {
        val store = InMemoryMusicStore()
        val track = MusicTrack(id = "vid-1", title = "Song", artist = "Artist", durationMs = 180_000L)
        var text = "First fetch"
        val repo1 = CountingLyricsRepository {
            listOf(
                LyricsLine(
                    startTimeMs = 500L,
                    text = text,
                    endTimeMs = 2_500L,
                    words = listOf(LyricsWord(text, 500L, 2_500L)),
                ),
            )
        }
        val controller1 = LyricsController(repo1, this, diskCache = PersistentLyricsCache(store))
        controller1.select(track)
        advanceUntilIdle()
        assertEquals(1, repo1.fetchCalls)
        assertEquals("First fetch", controller1.state.value.lines.single().text)
        assertEquals(LyricsSource.YOULY_PLUS, controller1.state.value.source)
        controller1.close()

        // Simulate cold restart with a fresh LyricsController and PersistentLyricsCache over the same store.
        text = "Fresh network fetch"
        val repo2 = CountingLyricsRepository {
            listOf(LyricsLine(startTimeMs = 500L, text = text, endTimeMs = 2_500L))
        }
        val controller2 = LyricsController(repo2, this, diskCache = PersistentLyricsCache(store))
        controller2.select(track)
        advanceUntilIdle()
        assertEquals(0, repo2.fetchCalls)
        assertEquals("First fetch", controller2.state.value.lines.single().text)
        assertTrue(controller2.state.value.lines.single().words.isNotEmpty())

        // Explicit refresh bypasses and updates disk cache.
        controller2.select(track, refresh = true)
        advanceUntilIdle()
        assertEquals(1, repo2.fetchCalls)
        assertEquals("Fresh network fetch", controller2.state.value.lines.single().text)

        // Manual edit persists across restart too.
        controller2.editLyrics("[00:01.00]Edited line")
        advanceUntilIdle()
        controller2.close()

        val controller3 = LyricsController(repo2, this, diskCache = PersistentLyricsCache(store))
        controller3.select(track)
        advanceUntilIdle()
        assertEquals(1, repo2.fetchCalls)
        assertEquals("Edited line", controller3.state.value.lines.single().text)
        assertEquals(LyricsSource.USER_EDITED, controller3.state.value.source)
        controller3.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun debouncedPersistenceCoalescesRapidWritesAndFlushPersistsImmediately() = runTest {
        val store = InMemoryMusicStore()
        val cache = PersistentLyricsCache(store, scope = backgroundScope, persistDebounceMs = 5_000L)
        val entry = CachedLyricsEntry(lines = listOf(LyricsLine(0L, "Line")))

        cache.put("t1", entry)
        cache.put("t2", entry)
        cache.put("t3", entry)
        runCurrent()
        assertEquals(0, store.writeCount)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, store.writeCount)

        cache.put("t4", entry)
        runCurrent()
        assertEquals(1, store.writeCount)
        cache.flush()
        assertEquals(2, store.writeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun negativeCachePersistsNotFoundWithTtlAndDeferredSelectSkipsRemoteFetch() = runTest {
        val store = InMemoryMusicStore()
        val cache = PersistentLyricsCache(store)
        val now = currentEpochMillis()
        cache.putNotFound("instrumental-1", ttlMs = 60_000L, nowEpochMs = now)
        assertTrue(cache.isNotFoundCached("instrumental-1", nowEpochMs = now + 30_000L))
        val reopened = PersistentLyricsCache(store)
        assertTrue(reopened.isNotFoundCached("instrumental-1", nowEpochMs = now + 30_000L))
        assertFalse(reopened.isNotFoundCached("instrumental-1", nowEpochMs = now + 61_000L))

        val track = MusicTrack(id = "vid-defer", title = "Defer", artist = "Artist")
        val repo = CountingLyricsRepository { listOf(LyricsLine(1_000L, "Remote line")) }
        val controller = LyricsController(repo, this, diskCache = PersistentLyricsCache(store))
        controller.select(track, fetchRemote = false)
        advanceUntilIdle()
        assertEquals(0, repo.fetchCalls)
        assertTrue(controller.state.value.lines.isEmpty())
        assertFalse(controller.state.value.loading)

        controller.select(track, fetchRemote = true)
        advanceUntilIdle()
        assertEquals(1, repo.fetchCalls)
        assertEquals("Remote line", controller.state.value.lines.single().text)
        controller.close()
    }
}
