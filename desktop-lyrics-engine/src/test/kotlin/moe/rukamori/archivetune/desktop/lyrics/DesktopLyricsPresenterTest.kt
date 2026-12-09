package moe.rukamori.archivetune.desktop.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import moe.rukamori.archivetune.lyrics.JvmLyricsClient
import moe.rukamori.archivetune.lyrics.JvmLyricsDiskCache
import moe.rukamori.archivetune.lyrics.JvmLyricsProvider
import moe.rukamori.archivetune.lyrics.NamedLyricsProvider
import moe.rukamori.archivetune.lyrics.LyricsRequest
import moe.rukamori.archivetune.lyrics.LyricsDocument
import moe.rukamori.archivetune.lyrics.LyricsFormat
import moe.rukamori.archivetune.lyrics.LyricsProviderSearchResult
import moe.rukamori.archivetune.lyrics.LyricsProviderSearchStatus
import java.nio.file.Files
import moe.rukamori.archivetune.chords.ChordEvent
import moe.rukamori.archivetune.chords.ChordTrack
import moe.rukamori.archivetune.chords.ChordTrackSource
import moe.rukamori.archivetune.playback.api.PlaybackController
import moe.rukamori.archivetune.playback.api.PlaybackEvent
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackArtist
import moe.rukamori.archivetune.playback.api.PlaybackMetadata
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot
import moe.rukamori.archivetune.playback.api.RepeatMode

class DesktopLyricsPresenterTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `real provider document is cached and timeline follows playback position`() = runTest {
        var requests = 0
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider {
            requests++
            "[00:00]Start\n[00:02]Next"
        })))
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0, positionMs = 2_100)
        advanceUntilIdle()
        val ready = presenter.state.value as DesktopLyricsState.Ready
        assertEquals(1, ready.activeLineIndex)
        // The active line index is computed when the document loads; live playback
        // position streams through positionMsFlow for the per-frame animator.
        playback.state.value = playback.state.value.copy(positionMs = 100)
        advanceUntilIdle()
        assertEquals(100L, presenter.positionMsFlow.value)
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()
        assertEquals(1, requests)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `inactive presenter defers provider lookup until lyrics surface activates`() = runTest {
        var requests = 0
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider {
            requests++
            "[00:00]Loaded on demand"
        })))
        val presenter = DesktopLyricsPresenter(playback, client, this, initiallyActive = false)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)

        advanceUntilIdle()
        assertEquals(0, requests)
        assertTrue(presenter.state.value is DesktopLyricsState.Idle)

        presenter.setActive(true)
        advanceUntilIdle()
        assertEquals(1, requests)
        assertTrue(presenter.state.value is DesktopLyricsState.Ready)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `search artist metadata is used when playback artist is absent`() = runTest {
        var requestedArtist: String? = null
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider {
            requestedArtist = it.artist
            "Lyrics"
        })))
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", extras = mapOf("searchArtist" to "Search Artist")))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)

        advanceUntilIdle()

        assertEquals("Search Artist", requestedArtist)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `hanging lyric provider leaves loading with an error`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(
            providers = listOf(NamedLyricsProvider("hanging", "Hanging", JvmLyricsProvider { delay(Long.MAX_VALUE); "" })),
            providerTimeoutMillis = 100,
            overallTimeoutMillis = 500,
        )
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)

        advanceUntilIdle()

        assertTrue(presenter.state.value is DesktopLyricsState.Error)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `manual search exposes providers and selected result becomes active`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(
            listOf(
                NamedLyricsProvider("empty", "Empty", JvmLyricsProvider { "" }),
                NamedLyricsProvider("found", "Found", JvmLyricsProvider { "[00:00]Manual lyrics" }),
            ),
        )
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()

        presenter.search(LyricsRequest("Edited song", "Edited artist"))
        advanceUntilIdle()

        val result = presenter.searchState.value.results.single { it.document != null }
        presenter.select(result)
        val ready = presenter.state.value as DesktopLyricsState.Ready
        assertEquals("Found", ready.providerName)
        assertEquals("Manual lyrics", ready.timeline.lines.single().text)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `late automatic miss cannot overwrite manually selected lyrics`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(
            listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { request ->
                if (request.title == "Song") {
                    delay(1_000)
                    ""
                } else {
                    "[00:00]Manually selected"
                }
            })),
            providerTimeoutMillis = 2_000,
            overallTimeoutMillis = 3_000,
        )
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        runCurrent()

        presenter.search(LyricsRequest("Edited song", "Artist"))
        runCurrent()
        presenter.select(presenter.searchState.value.results.single { it.document != null })
        advanceTimeBy(1_000)
        advanceUntilIdle()

        val ready = presenter.state.value as DesktopLyricsState.Ready
        assertEquals("Manually selected", ready.timeline.lines.single().text)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `unrenderable selection remains an error and is not cached`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("empty", "Empty", JvmLyricsProvider { "" })))
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()

        val selected = presenter.select(
            LyricsProviderSearchResult(
                "broken",
                "Broken provider",
                LyricsProviderSearchStatus.FOUND,
                LyricsDocument("broken", "Broken provider", "<tt><body/></tt>", LyricsFormat.TTML),
            ),
        )

        assertEquals(false, selected)
        assertTrue(presenter.state.value is DesktopLyricsState.Error)
        presenter.retry()
        advanceUntilIdle()
        assertTrue(presenter.state.value is DesktopLyricsState.Empty)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `automatic lookup skips unrenderable provider and displays a renderable result`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(
            listOf(
                NamedLyricsProvider("broken", "Broken", JvmLyricsProvider { "<tt><body/></tt>" }),
                NamedLyricsProvider("working", "Working", JvmLyricsProvider { "[00:00]Displayed automatically" }),
            ),
        )
        val presenter = DesktopLyricsPresenter(playback, client, this)
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)

        advanceUntilIdle()

        val ready = presenter.state.value as DesktopLyricsState.Ready
        assertEquals("Working", ready.providerName)
        assertEquals("Displayed automatically", ready.timeline.lines.single().text)
        assertEquals(2, presenter.searchState.value.results.count { it.document != null })
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `clicking a timed line seeks playback`() = runTest {
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { "[00:03]Timed" })))
        val presenter = DesktopLyricsPresenter(playback, client, this)
        playback.state.value = PlaybackSnapshot(
            queue = listOf(PlaybackItem(PlaybackMetadata("id", "Song", artists = listOf(PlaybackArtist(name = "Artist"))))),
            currentIndex = 0,
        )
        advanceUntilIdle()
        presenter.seekToLine(0)
        advanceUntilIdle()
        assertEquals(3_000L, playback.lastSeekMs)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `replacing lyrics providers reloads the current track`() = runTest {
        val playback = FakePlaybackController()
        val initialClient = JvmLyricsClient(listOf(NamedLyricsProvider("old", "Old", JvmLyricsProvider { "Old lyrics" })))
        val presenter = DesktopLyricsPresenter(playback, initialClient, this)
        playback.state.value = PlaybackSnapshot(
            queue = listOf(PlaybackItem(PlaybackMetadata("id", "Song", artists = listOf(PlaybackArtist(name = "Artist"))))),
            currentIndex = 0,
        )
        advanceUntilIdle()
        assertEquals("Old lyrics", (presenter.state.value as DesktopLyricsState.Ready).timeline.lines.single().text)

        presenter.updateLyricsClient(JvmLyricsClient(listOf(NamedLyricsProvider("new", "New", JvmLyricsProvider { "New lyrics" }))))
        advanceUntilIdle()

        assertEquals("New", (presenter.state.value as DesktopLyricsState.Ready).providerName)
        assertEquals("New lyrics", (presenter.state.value as DesktopLyricsState.Ready).timeline.lines.single().text)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `podcast playback does not start lyric or chord lookups`() = runTest {
        var lyricCalls = 0
        var chordCalls = 0
        val playback = FakePlaybackController()
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { lyricCalls++; "Lyrics" }))),
            scope = this,
            localChordAnalyzer = { _, _ -> chordCalls++; Result.failure(IllegalStateException("not expected")) },
        )
        val podcast = PlaybackItem(PlaybackMetadata(
            id = "podcast",
            title = "Episode",
            artists = listOf(PlaybackArtist(name = "Show")),
            isPodcast = true,
        ))
        playback.state.value = PlaybackSnapshot(queue = listOf(podcast), currentIndex = 0)
        advanceUntilIdle()
        presenter.loadChords()
        presenter.loadChordsFromLocalModel()
        advanceUntilIdle()

        assertEquals(0, lyricCalls)
        assertEquals(0, chordCalls)
        assertTrue(presenter.state.value is DesktopLyricsState.Idle)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `translation is user-triggered and preserves source timing`() = runTest {
        var translationCalls = 0
        var requestedLanguage: String? = null
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { "[00:00]Hello\n[00:02]World" })))
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = client,
            scope = this,
            lyricsTranslator = DesktopLyricsTranslator { _, _, sourceLines, targetLanguage ->
                translationCalls++
                requestedLanguage = targetLanguage
                assertEquals(listOf("Hello", "World"), sourceLines)
                listOf("Bonjour", "Monde")
            },
            translationTargetLanguage = { "fr" },
        )
        val item = PlaybackItem(PlaybackMetadata(id = "translated-track", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()

        assertEquals(0, translationCalls)
        presenter.translateCurrentLyrics()
        advanceUntilIdle()

        val original = presenter.state.value as DesktopLyricsState.Ready
        val translated = presenter.translationState.value as DesktopLyricsTranslationState.Ready
        assertEquals("fr", requestedLanguage)
        assertEquals(listOf("Bonjour", "Monde"), translated.lines)
        assertEquals(listOf(0L, 2_000L), original.timeline.lines.map { it.startTimeMs })
        assertEquals(1, translationCalls)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `changing tracks cancels an in-flight translation and drops stale output`() = runTest {
        var cancelled = false
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { "[00:00]Hello" })))
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = client,
            scope = this,
            lyricsTranslator = DesktopLyricsTranslator { _, _, _, _ ->
                try {
                    delay(Long.MAX_VALUE)
                    listOf("stale")
                } finally {
                    cancelled = true
                }
            },
        )
        val first = PlaybackItem(PlaybackMetadata(id = "first", title = "First", artists = listOf(PlaybackArtist(name = "Artist"))))
        val second = PlaybackItem(PlaybackMetadata(id = "second", title = "Second", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(first, second), currentIndex = 0)
        advanceUntilIdle()

        presenter.translateCurrentLyrics()
        runCurrent()
        playback.state.value = PlaybackSnapshot(queue = listOf(first, second), currentIndex = 1)
        runCurrent()

        assertTrue(cancelled)
        assertTrue(presenter.translationState.value is DesktopLyricsTranslationState.Idle)
        assertTrue((presenter.state.value as DesktopLyricsState.Ready).itemId == "second")
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `local model action bypasses Songsterr and publishes neural chords`() = runTest {
        var modelCalls = 0
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("test", "Test", JvmLyricsProvider { "Lyrics" })))
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = client,
            scope = this,
            localChordAnalyzer = { _, request ->
                modelCalls++
                Result.success(
                    ChordTrack(
                        songsterrSongId = 0,
                        title = request.title,
                        artist = request.artist,
                        guitarTrackName = null,
                        source = ChordTrackSource.LOCAL_NEURAL,
                        events = listOf(ChordEvent(0, 1_000, "C")),
                        tabDurationMs = 1_000,
                    ),
                )
            },
        )
        val item = PlaybackItem(PlaybackMetadata(id = "id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0, durationMs = 180_000)
        advanceUntilIdle()

        presenter.loadChordsFromLocalModel()
        advanceUntilIdle()

        assertEquals(1, modelCalls)
        val ready = presenter.chordState.value as DesktopChordState.Ready
        assertEquals(ChordTrackSource.LOCAL_NEURAL, ready.track.source)
        assertEquals("C", ready.track.events.single().name)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `align upgrades plain lyrics to word-synced timeline and cancels on track change`() = runTest {
        var alignCalls = 0
        var cancelled = false
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("web-ai", "Web Search + AI", JvmLyricsProvider { "Line one\nLine two" })))
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = client,
            scope = this,
            lyricsAligner = { item, lines ->
                alignCalls++
                if (item.metadata.id == "track-cancel") {
                    try {
                        delay(Long.MAX_VALUE)
                        Result.failure(IllegalStateException("unreachable"))
                    } finally {
                        cancelled = true
                    }
                } else {
                    assertEquals(listOf("Line one", "Line two"), lines)
                    Result.success(
                        LyricsTimeline(
                            lines = listOf(
                                TimedLyricLine(
                                    text = "Line one",
                                    startTimeMs = 1_000L,
                                    endTimeMs = 2_500L,
                                    words = listOf(
                                        TimedWord("Line", 1_000L, 1_600L),
                                        TimedWord("one", 1_650L, 2_500L),
                                    ),
                                ),
                                TimedLyricLine(
                                    text = "Line two",
                                    startTimeMs = 2_600L,
                                    endTimeMs = 4_000L,
                                    words = listOf(
                                        TimedWord("Line", 2_600L, 3_200L),
                                        TimedWord("two", 3_250L, 4_000L),
                                    ),
                                ),
                            ),
                            synchronized = true,
                        ),
                    )
                }
            },
        )

        val first = PlaybackItem(PlaybackMetadata(id = "track-1", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        val second = PlaybackItem(PlaybackMetadata(id = "track-cancel", title = "Song 2", artists = listOf(PlaybackArtist(name = "Artist"))))
        val third = PlaybackItem(PlaybackMetadata(id = "track-3", title = "Song 3", artists = listOf(PlaybackArtist(name = "Artist"))))

        playback.state.value = PlaybackSnapshot(queue = listOf(first, second, third), currentIndex = 0)
        advanceUntilIdle()
        assertTrue(presenter.canAlign)
        assertTrue(!(presenter.state.value as DesktopLyricsState.Ready).timeline.synchronized)

        presenter.alignCurrentLyrics()
        advanceUntilIdle()

        val aligned = presenter.state.value as DesktopLyricsState.Ready
        assertEquals(1, alignCalls)
        assertEquals("Web Search + AI · Aligned", aligned.providerName)
        assertTrue(aligned.timeline.synchronized)
        assertEquals(2, aligned.timeline.lines[0].words.size)
        assertTrue(presenter.alignmentState.value is DesktopLyricsAlignmentState.Ready)

        // Switching track mid-alignment cancels in-flight alignment cleanly
        playback.state.value = PlaybackSnapshot(queue = listOf(first, second, third), currentIndex = 1)
        advanceUntilIdle()
        presenter.alignCurrentLyrics()
        runCurrent()
        assertTrue(presenter.alignmentState.value is DesktopLyricsAlignmentState.Aligning)

        playback.state.value = PlaybackSnapshot(queue = listOf(first, second, third), currentIndex = 2)
        runCurrent()
        assertTrue(cancelled)
        assertTrue(presenter.alignmentState.value is DesktopLyricsAlignmentState.Idle)
        presenter.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `disk cache persists fetched and selected lyrics across presenter restarts`() = runTest {
        val dir = Files.createTempDirectory("archivetune-presenter-disk-cache-")
        val dispatcher = StandardTestDispatcher(testScheduler)
        var providerCalls = 0
        val playback1 = FakePlaybackController()
        val client1 = JvmLyricsClient(listOf(NamedLyricsProvider("lrclib", "LRCLIB", JvmLyricsProvider {
            providerCalls++
            "[00:01]Cached on disk"
        })))
        val item = PlaybackItem(PlaybackMetadata(id = "track-persist", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        val presenter1 = DesktopLyricsPresenter(
            playback = playback1,
            lyricsClient = client1,
            scope = this,
            diskCache = JvmLyricsDiskCache(dir),
            diskCacheDispatcher = dispatcher,
        )
        playback1.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()
        assertEquals(1, providerCalls)
        assertEquals("Cached on disk", (presenter1.state.value as DesktopLyricsState.Ready).timeline.lines.single().text)
        presenter1.close()

        // Simulate app restart with a fresh presenter and disk cache instance pointing at the same directory.
        var restartCalls = 0
        val playback2 = FakePlaybackController()
        val client2 = JvmLyricsClient(listOf(NamedLyricsProvider("lrclib", "LRCLIB", JvmLyricsProvider {
            restartCalls++
            "[00:01]Refetched"
        })))
        val presenter2 = DesktopLyricsPresenter(
            playback = playback2,
            lyricsClient = client2,
            scope = this,
            diskCache = JvmLyricsDiskCache(dir),
            diskCacheDispatcher = dispatcher,
        )
        playback2.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()
        assertEquals(0, restartCalls)
        assertEquals("Cached on disk", (presenter2.state.value as DesktopLyricsState.Ready).timeline.lines.single().text)

        // Manual provider selection overwrites the disk cache and survives restart.
        val manualDoc = LyricsDocument("betterlyrics", "BetterLyrics", "[00:02]User picked", LyricsFormat.LRC)
        assertTrue(
            presenter2.select(
                LyricsProviderSearchResult("betterlyrics", "BetterLyrics", LyricsProviderSearchStatus.FOUND, manualDoc),
            ),
        )
        advanceUntilIdle()
        presenter2.close()

        val playback3 = FakePlaybackController()
        val presenter3 = DesktopLyricsPresenter(
            playback = playback3,
            lyricsClient = client2,
            scope = this,
            diskCache = JvmLyricsDiskCache(dir),
            diskCacheDispatcher = dispatcher,
        )
        playback3.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()
        assertEquals(0, restartCalls)
        val reloaded = presenter3.state.value as DesktopLyricsState.Ready
        assertEquals("BetterLyrics", reloaded.providerName)
        assertEquals("User picked", reloaded.timeline.lines.single().text)

        // Retry bypasses disk cache and fetches fresh lyrics.
        presenter3.retry()
        advanceUntilIdle()
        assertEquals(1, restartCalls)
        assertEquals("Refetched", (presenter3.state.value as DesktopLyricsState.Ready).timeline.lines.single().text)
        presenter3.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `disk cache hit restores cached aligned timeline for plain lyrics`() = runTest {
        val dir = Files.createTempDirectory("archivetune-presenter-align-restore-")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val diskCache = JvmLyricsDiskCache(dir)
        val item = PlaybackItem(PlaybackMetadata(id = "plain-id", title = "Song", artists = listOf(PlaybackArtist(name = "Artist"))))
        diskCache.put("plain-id", LyricsDocument("web-ai", "Web Search + AI", "Hello world", LyricsFormat.PLAIN))

        val alignedTimeline = LyricsTimeline(
            lines = listOf(
                TimedLyricLine(
                    text = "Hello world",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    words = listOf(TimedWord("Hello", 1_000L, 1_800L), TimedWord("world", 1_900L, 3_000L)),
                ),
            ),
            synchronized = true,
        )
        val playback = FakePlaybackController()
        val client = JvmLyricsClient(listOf(NamedLyricsProvider("unused", "Unused", JvmLyricsProvider { error("Should not fetch") })))
        val presenter = DesktopLyricsPresenter(
            playback = playback,
            lyricsClient = client,
            scope = this,
            diskCache = JvmLyricsDiskCache(dir),
            cachedAlignedTimelineLookup = { _, lines -> if (lines == listOf("Hello world")) alignedTimeline else null },
            diskCacheDispatcher = dispatcher,
        )
        playback.state.value = PlaybackSnapshot(queue = listOf(item), currentIndex = 0)
        advanceUntilIdle()

        val ready = presenter.state.value as DesktopLyricsState.Ready
        assertEquals("Web Search + AI · Aligned", ready.providerName)
        assertTrue(ready.timeline.synchronized)
        assertEquals(2, ready.timeline.lines.single().words.size)
        presenter.close()
    }
}

private class FakePlaybackController : PlaybackController {
    var lastSeekMs: Long? = null
    override val state = MutableStateFlow(PlaybackSnapshot())
    override val events = MutableSharedFlow<PlaybackEvent>()
    override suspend fun replaceQueue(items: List<PlaybackItem>, startIndex: Int, startPositionMs: Long, title: String?, playWhenReady: Boolean) = Unit
    override suspend fun play() = Unit
    override suspend fun pause() = Unit
    override suspend fun stop() = Unit
    override suspend fun seekTo(positionMs: Long) { lastSeekMs = positionMs }
    override suspend fun seekToItem(index: Int, positionMs: Long) = Unit
    override suspend fun skipNext() = Unit
    override suspend fun skipPrevious(restartThresholdMs: Long) = Unit
    override suspend fun enqueue(items: List<PlaybackItem>) = Unit
    override suspend fun playNext(items: List<PlaybackItem>) = Unit
    override suspend fun removeQueueItem(index: Int) = Unit
    override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
    override suspend fun moveQueueItemToNext(index: Int) = Unit
    override suspend fun clearQueue() = Unit
    override suspend fun setRepeatMode(mode: RepeatMode) = Unit
    override suspend fun setShuffleEnabled(enabled: Boolean) = Unit
    override suspend fun setVolume(volume: Float) = Unit
    override suspend fun setSpeed(speed: Float) = Unit
    override suspend fun retry() = Unit
    override suspend fun clearError() = Unit
    override fun close() = Unit
}
