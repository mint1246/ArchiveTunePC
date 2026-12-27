package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class IosParityFixesTest {
    private fun mockClient(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher = Dispatchers.Unconfined
            addHandler(handler)
        })) { expectSuccess = false }

    @Test
    fun albumBrowseInheritsArtworkArtistAndAlbumIdsOntoEveryTrack() {
        val json = """{
          "background": {
            "musicThumbnailRenderer": {
              "thumbnail": { "thumbnails": [
                {"url": "//lh3.googleusercontent.com/album-cover=w544-h544"}
              ] }
            }
          },
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [
                {"musicResponsiveHeaderRenderer": {
                  "title": {"runs": [{"text": "Short n' Sweet"}]},
                  "subtitle": {"runs": [{"text": "Album"}, {"text": " • "}, {"text": "2024"}]},
                  "straplineTextOne": {"runs": [{
                    "text": "Sabrina Carpenter",
                    "navigationEndpoint": {"browseEndpoint": {"browseId": "UCartist12345"}}
                  }]},
                  "secondSubtitle": {"runs": [{"text": "12 songs • 36 minutes"}]}
                }}
              ]}}}}],
              "secondaryContents": {"sectionListRenderer": {"contents": [
                {"musicShelfRenderer": {"contents": [
                  {"musicResponsiveListItemRenderer": {
                    "playlistItemData": {"videoId": "aa11bb22cc3"},
                    "flexColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Taste"}]}}},
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "140M plays"}]}}}
                    ],
                    "fixedColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "2:37"}]}}}
                    ]
                  }}
                ]}}
              ]}}
            }
          }
        }"""

        val page = CatalogParsing.browse(Json.parseToJsonElement(json), browseId = "MPREb_shortnsweet")
        assertEquals("Short n' Sweet", page.title)
        assertEquals("Sabrina Carpenter", page.artistName)
        assertEquals("UCartist12345", page.artistId)
        assertEquals("https://lh3.googleusercontent.com/album-cover=w544-h544", page.artworkUrl)

        val track = page.tracks.single()
        assertEquals("aa11bb22cc3", track.id)
        assertEquals("Taste", track.title)
        assertEquals("Sabrina Carpenter", track.artist)
        assertEquals("UCartist12345", track.artistId)
        assertEquals("MPREb_shortnsweet", track.albumId)
        assertEquals("Short n' Sweet", track.albumName)
        assertEquals("https://lh3.googleusercontent.com/album-cover=w544-h544", track.artworkUrl)
        assertEquals(157_000L, track.durationMs)
    }

    @Test
    fun albumBrowseFallsBackToVlPlaylistIdWhenInlineTracksAbsent() = runTest {
        val client = mockClient { request ->
            val body = (request.body as io.ktor.http.content.OutgoingContent.ByteArrayContent).bytes().decodeToString()
            val response = when {
                "\"MPREb_fallback\"" in body -> """{
                  "contents": {"musicResponsiveHeaderRenderer": {
                    "title": {"runs": [{"text": "Midnight Album"}]},
                    "subtitle": {"runs": [{"text": "Album • 2025"}]},
                    "straplineTextOne": {"runs": [{"text": "Luna", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCluna"}}}]},
                    "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/midnight.jpg"}]}}},
                    "buttons": [{"musicPlayButtonRenderer": {"playNavigationEndpoint": {"watchPlaylistEndpoint": {"playlistId": "OLAK5uy_test123"}}}}]
                  }}
                }"""
                "\"VLOLAK5uy_test123\"" in body -> """{
                  "contents": [{"musicResponsiveListItemRenderer": {
                    "playlistItemData": {"videoId": "dd44ee55ff6"},
                    "flexColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Starlight"}]}}}
                    ]
                  }}]
                }"""
                else -> "{}"
            }
            respond(response, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val catalog = InnerTubeCatalog(client)
        try {
            val page = catalog.browse("MPREb_fallback")
            assertEquals(1, page.tracks.size)
            val track = page.tracks.single()
            assertEquals("dd44ee55ff6", track.id)
            assertEquals("Starlight", track.title)
            assertEquals("Luna", track.artist)
            assertEquals("UCluna", track.artistId)
            assertEquals("MPREb_fallback", track.albumId)
            assertEquals("https://lh3.googleusercontent.com/midnight.jpg", track.artworkUrl)
        } finally {
            catalog.close()
        }
    }

    @Test
    fun gridRendererAndPodcastEpisodesAreParsed() {
        val gridJson = """{
          "contents": {"gridRenderer": {
            "header": {"gridHeaderRenderer": {"title": {"runs": [{"text": "Albums"}]}}},
            "items": [
              {"musicTwoRowItemRenderer": {
                "title": {"runs": [{"text": "Album One"}]},
                "subtitle": {"runs": [{"text": "2024"}]},
                "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_one"}},
                "thumbnailRenderer": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/a1.jpg"}]}}}
              }}
            ]
          }}
        }"""
        val gridPage = CatalogParsing.browse(Json.parseToJsonElement(gridJson), browseId = "MPADartistalbums")
        assertEquals("Albums", gridPage.title)
        assertEquals(1, gridPage.gridItems.size)
        val albumItem = gridPage.gridItems.single() as MusicCatalogItem.Browse
        assertEquals("MPREb_one", albumItem.id)
        assertEquals(MusicBrowseKind.ALBUM, albumItem.kind)

        val podcastJson = """{
          "header": {"musicResponsiveHeaderRenderer": {
            "title": {"runs": [{"text": "Tech Show"}]},
            "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/pod.jpg"}]}}}
          }},
          "contents": [{"musicMultiRowListItemRenderer": {
            "title": {"runs": [{"text": "Episode 1"}]},
            "onTap": {"watchEndpoint": {"videoId": "aa11bb22cc3"}},
            "playbackProgress": {"musicPlaybackProgressRenderer": {"durationText": {"runs": [{"text": "42:10"}]}}}
          }}]
        }"""
        val podcastPage = CatalogParsing.browse(Json.parseToJsonElement(podcastJson), browseId = "MPSPP_show1")
        assertEquals(1, podcastPage.tracks.size)
        assertEquals("Episode 1", podcastPage.tracks.single().title)
        assertEquals("Tech Show", podcastPage.tracks.single().artist)
        assertEquals("https://lh3.googleusercontent.com/pod.jpg", podcastPage.tracks.single().artworkUrl)
    }

    @Test
    fun libraryPersistenceRetainsYtimgSqpThumbnailsAndRejectsUnsafeParams() = runTest {
        val sqpThumb = "https://i.ytimg.com/vi/aa11bb22cc3/sddefault.jpg?sqp=-oaymwEWCJADEOADSFQqQghq&rs=AMzJL3ktest"
        val unsafeThumb = "https://i.ytimg.com/vi/aa11bb22cc3/sddefault.jpg?token=secret123"
        var persisted: String? = null
        val store = object : MusicStore {
            override suspend fun read(): String? = persisted
            override suspend fun write(json: String) { persisted = json }
        }
        val library = MusicLibrary(store, backgroundScope)
        library.toggleFavorite(MusicTrack("aa11bb22cc3", "Song Good", "Artist", artworkUrl = sqpThumb))
        library.toggleFavorite(MusicTrack("dd44ee55ff6", "Song Bad", "Artist", artworkUrl = unsafeThumb))
        library.close()

        val reopened = MusicLibrary(store, backgroundScope)
        reopened.awaitLoaded()
        val byId = reopened.state.value.favorites.associateBy { it.id }
        assertEquals(sqpThumb, byId["aa11bb22cc3"]?.artworkUrl)
        assertNull(byId["dd44ee55ff6"]?.artworkUrl)
        reopened.close()
    }

    @Test
    fun resolveFallsBackToIosClientWhenVisionOsIsUnplayable() = runTest {
        var playerAttempts = 0
        val client = mockClient { request ->
            val path = request.url.encodedPath
            val resp = when {
                path.endsWith("/visitor_id") -> """{"responseContext":{"visitorData":"v1"}}"""
                path.endsWith("/player") -> {
                    playerAttempts++
                    if (playerAttempts == 1) CatalogFixtures.player(status = "UNPLAYABLE", reason = "Client blocked")
                    else CatalogFixtures.player()
                }
                else -> "{}"
            }
            respond(resp, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val catalog = InnerTubeCatalog(client)
        try {
            val resolved = catalog.resolve(MusicTrack(CatalogFixtures.CLICKED, "Song", "Artist"))
            assertEquals(CatalogFixtures.AUDIO_HIGH, resolved.url)
            assertEquals(2, playerAttempts)
        } finally {
            catalog.close()
        }
    }

    @Test
    fun lyricsControllerSupportsManualEditAndPersistsForTrack() = runTest {
        val repo = object : LyricsRepository {
            override suspend fun fetch(track: MusicTrack): List<LyricsLine> = throw LyricsException(LyricsError.NOT_FOUND)
            override fun close() {}
        }
        val controller = LyricsController(repo, backgroundScope)
        try {
            val track = MusicTrack("aa11bb22cc3", "Taste", "Sabrina Carpenter")
            controller.select(track)
            runCurrent()
            assertEquals(LyricsError.NOT_FOUND, controller.state.value.error)

            controller.editLyrics("[00:05.00]Oh I leave quite an impression\n[00:09.50]Five feet to be exact")
            assertNull(controller.state.value.error)
            assertEquals(LyricsSource.USER_EDITED, controller.state.value.source)
            assertEquals(2, controller.state.value.lines.size)
            assertEquals(5_000L, controller.state.value.lines.first().startTimeMs)
        } finally {
            controller.close()
        }
    }

    @Test
    fun ensureLyricsLoadedFetchesEvenWhileStartupContentionGateIsActive() = runTest {
        val taste = MusicTrack("aa11bb22cc3", "Taste", "Sabrina Carpenter")
        val fakeCatalog = object : MusicCatalog {
            override suspend fun search(query: String) = emptyList<MusicTrack>()
            override suspend fun resolve(track: MusicTrack) = ResolvedAudio(track.id, "https://example.com/a.m4a", "audio/mp4")
            override fun close() {}
        }
        val fakePlayer = object : PlayerEngine {
            private val s = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(track = taste, isBuffering = true, isPlaying = false))
            override val state: kotlinx.coroutines.flow.StateFlow<PlaybackState> = s
            override fun load(track: MusicTrack, source: ResolvedAudio) {}
            override fun play() {}
            override fun pause() {}
            override fun seekTo(positionMs: Long) {}
            override fun stop() {}
            override fun close() {}
        }
        val fakeLyricsRepo = object : LyricsRepository {
            override suspend fun fetch(track: MusicTrack) = listOf(LyricsLine(311L, "Oh, I leave quite an impression"))
            override fun close() {}
        }
        val lyricsController = LyricsController(fakeLyricsRepo, backgroundScope)
        val controller = MusicController(fakeCatalog, fakePlayer, backgroundScope, lyricsController = lyricsController)
        try {
            controller.startupContentionGate.beginStartup()
            controller.ensureLyricsLoaded(taste)
            runCurrent()
            assertEquals(taste.id, controller.lyrics.value.trackId)
            assertEquals(1, controller.lyrics.value.lines.size)
            assertEquals("Oh, I leave quite an impression", controller.lyrics.value.lines.single().text)
        } finally {
            controller.close()
        }
    }

    @Test
    fun searchSuggestionsRichParsesQueriesAndRecommendedItems() {
        val json = """{
          "contents": [
            {"searchSuggestionsSectionRenderer": {"contents": [
              {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text": "sabrina carpenter"}]}}},
              {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text": "sabrina carpenter espresso"}]}}}
            ]}},
            {"searchSuggestionsSectionRenderer": {"contents": [
              {"musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "aa11bb22cc3"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Taste"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Sabrina Carpenter"}]}}}
                ],
                "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/taste.jpg"}]}}}
              }}
            ]}}
          ]
        }"""
        val rich = CatalogParsing.searchSuggestionsRich(Json.parseToJsonElement(json))
        assertEquals(listOf("sabrina carpenter", "sabrina carpenter espresso"), rich.queries)
        assertEquals(1, rich.items.size)
        val track = (rich.items.single() as MusicCatalogItem.Track).track
        assertEquals("aa11bb22cc3", track.id)
        assertEquals("Taste", track.title)
        assertEquals("Sabrina Carpenter", track.artist)
    }

    @Test
    fun insertQueueItemRestoresRemovedTrackAndPreservesActiveIndex() = runTest {
        val t1 = MusicTrack("aa11bb22cc1", "One", "A")
        val t2 = MusicTrack("aa11bb22cc2", "Two", "A")
        val t3 = MusicTrack("aa11bb22cc3", "Three", "A")
        val fakeCatalog = object : MusicCatalog {
            override suspend fun search(query: String) = emptyList<MusicTrack>()
            override suspend fun resolve(track: MusicTrack) = ResolvedAudio(track.id, "https://example.com/${track.id}.m4a", "audio/mp4")
            override fun close() {}
        }
        val fakePlayer = object : PlayerEngine {
            private val s = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState())
            override val state: kotlinx.coroutines.flow.StateFlow<PlaybackState> = s
            override fun load(track: MusicTrack, source: ResolvedAudio) { s.value = PlaybackState(track = track, isPlaying = true) }
            override fun play() {}
            override fun pause() {}
            override fun seekTo(positionMs: Long) {}
            override fun stop() {}
            override fun close() {}
        }
        val controller = MusicController(fakeCatalog, fakePlayer, backgroundScope)
        try {
            controller.playAt(1, listOf(t1, t2, t3))
            runCurrent()
            assertEquals(1, controller.state.value.queueIndex)
            controller.removeQueueItem(0)
            assertEquals(listOf(t2, t3), controller.state.value.queue)
            assertEquals(0, controller.state.value.queueIndex)
            controller.insertQueueItem(0, t1)
            assertEquals(listOf(t1, t2, t3), controller.state.value.queue)
            assertEquals(1, controller.state.value.queueIndex)
        } finally {
            controller.close()
        }
    }
}
