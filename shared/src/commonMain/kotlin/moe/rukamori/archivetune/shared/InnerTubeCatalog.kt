package moe.rukamori.archivetune.shared

import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlin.concurrent.Volatile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.rukamori.archivetune.playback.api.ResolvedPlaybackSource
import moe.rukamori.archivetune.playback.api.ResolvedSourceCache
import moe.rukamori.archivetune.playback.api.YouTubeListenEndpoints
import moe.rukamori.archivetune.playback.api.YouTubeListenTransport
import moe.rukamori.archivetune.playback.api.sendYouTubeListenPing

/**
 * Minimal KMP youtubei implementation using only Ktor core + kotlinx.serialization JSON.
 *
 * Searches YouTube Music with WEB_REMIX and resolves the exact clicked video through VISIONOS.
 * The latter can supply plain AAC/MP4 or HLS streams, but availability is NOT guaranteed:
 * YouTube may require session authentication, client changes, PO tokens, JS transforms, or SABR.
 *
 * The supplied HttpClient is dedicated to the catalog and is closed by [close].
 * No authenticated session, cookies, signed media URLs or headers are cached or logged.
 */
class InnerTubeCatalog(
    private val httpClient: HttpClient,
    private val preferHls: Boolean = false,
    private val listenClient: HttpClient? = null,
    private val ownsHttpClient: Boolean = true,
) : MusicCatalog {
    override fun newYouTubeListenTransport(enabled: () -> Boolean): YouTubeListenTransport? {
        val initial = auth ?: return null
        val client = listenClient ?: return null
        val profile = SEARCH_CLIENT
        fun active() = !closed && enabled() && auth === initial
        fun JsonElement?.value(key: String): JsonElement? = (this as? JsonObject)?.get(key)
        fun JsonElement?.trackingUrl(key: String): String? =
            (value(key).value("baseUrl") as? JsonPrimitive)?.contentOrNull
        return object : YouTubeListenTransport {
            override suspend fun endpoints(videoId: String): YouTubeListenEndpoints? {
                if (!active()) return null
                takeCachedPlaybackTracking(videoId)?.let { return it }
                val body = buildJsonObject {
                    put("context", profile.context(visitorData, localeHl, localeGl))
                    put("videoId", videoId)
                }
                val tracking = request(profile, "player", body.toString()).value("playbackTracking") ?: return null
                return YouTubeListenEndpoints(
                    tracking.trackingUrl("videostatsPlaybackUrl"),
                    tracking.trackingUrl("videostatsWatchtimeUrl"),
                )
            }

            override suspend fun ping(url: String, parameters: Map<String, String>): Boolean {
                if (!active()) return false
                return sendYouTubeListenPing(client, url, parameters, buildMap {
                    put(HttpHeaders.Cookie, initial.cookie)
                    put(HttpHeaders.Authorization, KmpSha1.sapisidHash(initial.sapisid, profile.baseUrl, currentEpochMillis() / 1000L))
                    put("X-Goog-AuthUser", "0")
                    put("X-Goog-Api-Format-Version", "1")
                    put("X-Origin", profile.baseUrl)
                    put(HttpHeaders.Referrer, profile.baseUrl + "/")
                    put(HttpHeaders.UserAgent, profile.userAgent)
                    put("X-YouTube-Client-Name", profile.clientId.toString())
                    put("X-YouTube-Client-Version", profile.version)
                    put(HttpHeaders.CacheControl, "no-cache")
                    visitorData?.let { put("X-Goog-Visitor-Id", it) }
                })
            }
        }
    }
    override suspend fun searchItems(query: String): List<MusicCatalogItem> = searchItems(query, null)

    override suspend fun searchItems(query: String, params: String?): List<MusicCatalogItem> =
        searchItemsPage(query, params, null).items

    override suspend fun searchItemsPage(query: String, params: String?, continuation: String?): MusicSearchPage {
        ensureOpen()
        val normalized = query.trim().take(200)
        if (continuation == null && normalized.isEmpty()) return MusicSearchPage()
        if (continuation == null && params == null) {
            val androidItems = try {
                val androidBody = buildJsonObject {
                    put("context", ANDROID_MUSIC_SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
                    put("query", normalized)
                }
                val androidResponse = request(ANDROID_MUSIC_SEARCH_CLIENT, "search", androidBody.toString())
                CatalogParsing.searchItems(androidResponse)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (androidItems.isNotEmpty()) {
                return MusicSearchPage(items = androidItems, continuation = null)
            }
        }
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            if (continuation != null) {
                put("continuation", continuation)
            } else {
                put("query", normalized)
                if (params != null && params.length <= 4096) put("params", params)
            }
        }
        val response = request(SEARCH_CLIENT, "search", body.toString())
        return MusicSearchPage(
            items = CatalogParsing.searchItems(response),
            continuation = CatalogParsing.homeContinuation(response),
        )
    }

    override suspend fun searchSections(query: String): List<MusicSearchSection> {
        ensureOpen()
        val normalized = query.trim().take(200)
        if (normalized.isEmpty()) return emptyList()
        val androidSections = try {
            val androidBody = buildJsonObject {
                put("context", ANDROID_MUSIC_SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
                put("query", normalized)
            }
            CatalogParsing.searchSections(request(ANDROID_MUSIC_SEARCH_CLIENT, "search", androidBody.toString()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        if (androidSections.isNotEmpty()) return androidSections
        val body = buildJsonObject { put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl)); put("query", normalized) }
        val response = request(SEARCH_CLIENT, "search", body.toString())
        val sections = CatalogParsing.searchSections(response)
        if (sections.isNotEmpty()) return sections
        val flat = CatalogParsing.searchItems(response)
        return if (flat.isEmpty()) emptyList() else listOf(MusicSearchSection("Results", flat))
    }

    override suspend fun searchSuggestions(query: String): List<String> =
        searchSuggestionsRich(query).queries

    override suspend fun searchSuggestionsRich(query: String): MusicSearchSuggestions {
        ensureOpen()
        val normalized = query.trim().take(200)
        if (normalized.isEmpty()) return MusicSearchSuggestions()
        val body = buildJsonObject { put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl)); put("input", normalized) }
        return CatalogParsing.searchSuggestionsRich(request(SEARCH_CLIENT, "music/get_search_suggestions", body.toString()))
    }

    private var closed = false
    private var visitorData: String? = null
    private val visitorMutex = Mutex()
    private var cachedHomeChips: List<MusicHomeChip>? = null
    private var localeHl: String = "en"
    private var localeGl: String = "US"
    private var audioQuality: MusicAudioQuality = MusicAudioQuality.AUTO
    private var auth: MusicYouTubeAuth? = null
    private val resolvedSourceCache = ResolvedSourceCache()
    private val trackingMutex = Mutex()
    private val playbackTrackingCache = LinkedHashMap<String, Pair<Long, YouTubeListenEndpoints>>()
    @Volatile private var trackingEpoch: Long = 0L

    override fun setLocale(language: String, country: String) {
        localeHl = language.takeIf { it.isNotBlank() && it != "system" } ?: "en"
        localeGl = country.takeIf { it.isNotBlank() && it != "system" } ?: "US"
        trackingEpoch++
        resolvedSourceCache.clear()
    }

    override fun setAudioQuality(quality: MusicAudioQuality) {
        if (audioQuality != quality) {
            audioQuality = quality
            resolvedSourceCache.clear()
        }
    }

    override fun setAuth(auth: MusicYouTubeAuth?) {
        this.auth = auth?.takeIf { it.cookie.isNotBlank() && it.sapisid.isNotBlank() }
        visitorData = null
        cachedHomeChips = null
        trackingEpoch++
        resolvedSourceCache.clear()
    }

    override fun invalidateResolved(trackId: String) {
        resolvedSourceCache.invalidatePrefix("$trackId|")
    }

    override suspend fun fetchAccountInfo(): MusicYouTubeAccount? {
        ensureOpen()
        if (auth == null) return null
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            put("deviceTheme", "DEVICE_THEME_SUPPORTED")
            put("userInterfaceTheme", "USER_INTERFACE_THEME_DARK")
        }
        return try {
            CatalogParsing.accountInfo(request(SEARCH_CLIENT, "account/account_menu", body.toString()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun homePage(continuation: String?): MusicHomePage {
        ensureOpen()
        ensureVisitorContext()
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            if (continuation == null) put("browseId", "FEmusic_home")
            else put("continuation", continuation)
        }
        val response = request(SEARCH_CLIENT, "browse", body.toString())
        if (continuation == null) {
            cachedHomeChips = CatalogParsing.homeChips(response)
        }
        return MusicHomePage(
            shelves = CatalogParsing.home(response),
            chips = cachedHomeChips.orEmpty(),
            continuation = CatalogParsing.homeContinuation(response),
        )
    }

    override suspend fun resolveForDownload(track: MusicTrack): ResolvedAudio {
        ensureOpen()
        val clickedId = track.id
        if (!CatalogParsing.isYouTubeVideoId(clickedId)) {
            throw CatalogException(
                CatalogException.Reason.BAD_VIDEO_ID,
                "This item does not have a valid YouTube video ID and cannot be downloaded.",
            )
        }
        ensureVisitorContext()
        return resolveAcrossClients(clickedId = clickedId, preferHls = false).resolved
    }

    override suspend fun radioQueue(clicked: MusicTrack): MusicRadioQueue {
        ensureOpen()
        require(CatalogParsing.isYouTubeVideoId(clicked.id))
        ensureVisitorContext()
        val body = buildJsonObject { put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl)); put("videoId", clicked.id) }
        var response = request(SEARCH_CLIENT, "next", body.toString())
        val initial = CatalogParsing.radioQueuePage(response)
        val tracks = initial.tracks.toMutableList()
        val seen = mutableSetOf<String>()
        // Follow the automix preview into the actual mix; cap eager continuations to 1
        // (or 2 if the first page yielded fewer than 20 tracks) to avoid excessive /next fan-out.
        while (seen.size < 2 && tracks.size < 500) {
            if (seen.size >= 1 && tracks.size >= 20) break
            val endpoint = CatalogParsing.radioAutomixEndpoint(response) ?: break
            val playlist = (endpoint["playlistId"] as? JsonPrimitive)?.contentOrNull ?: break
            if (!seen.add(playlist)) break
            val nextBody = buildJsonObject {
                put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
                listOf("videoId", "playlistId", "playlistSetVideoId", "index", "params").forEach { key ->
                    endpoint[key]?.let { put(key, it) }
                }
            }
            response = request(SEARCH_CLIENT, "next", nextBody.toString())
            tracks += CatalogParsing.radioQueuePage(response).tracks.take(500 - tracks.size)
        }
        return MusicRadioQueue(if (tracks.any { it.id == clicked.id }) tracks else listOf(clicked), initial.title)
    }

    override suspend fun discovery(): MusicDiscovery {
        val explore = browseResponse("FEmusic_explore", null)
        return MusicDiscovery(moods = CatalogParsing.moods(explore), shelves = CatalogParsing.home(explore))
    }

    override suspend fun moodArtwork(mood: MusicMood): String? {
        val page = CatalogParsing.browse(browseResponse(mood.endpoint.id, mood.endpoint.params), mood.endpoint.id)
        // Android BrowseResult falls back to the first shelf item's cover on headerless moods.
        return page.artworkUrl ?: page.shelves.asSequence().flatMap { it.items.asSequence() }
            .mapNotNull { item -> when (item) {
                is MusicCatalogItem.Browse -> item.artworkUrl
                is MusicCatalogItem.Track -> item.track.artworkUrl
            } }.firstOrNull()
    }

    override suspend fun home(): List<MusicShelf> {
        ensureOpen()
        ensureVisitorContext()
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            put("browseId", "FEmusic_home")
        }
        val response = request(SEARCH_CLIENT, "browse", body.toString())
        cachedHomeChips = CatalogParsing.homeChips(response)
        return CatalogParsing.home(response)
    }

    override suspend fun homeChips(): List<MusicHomeChip> {
        if (cachedHomeChips == null) home()
        return cachedHomeChips.orEmpty()
    }

    override suspend fun browse(id: String, params: String?): MusicBrowsePage {
        require(id.isNotBlank() && id.length <= 512)
        val normalizedId = if (
            !id.startsWith("VL") &&
            (id.startsWith("PL") || id.startsWith("RDCLAK") || id.startsWith("OLAK5uy_"))
        ) "VL$id" else id
        val first = CatalogParsing.browse(browseResponse(normalizedId, params), normalizedId)
        val tracks = first.tracks.toMutableList()
        val gridItems = first.gridItems.toMutableList()
        var token = first.continuation
        val seen = mutableSetOf<String>()
        while ((tracks.size < 500 && gridItems.size < 400) && seen.size < 10) {
            val currentToken = token ?: break
            if (currentToken.length > 4096 || !seen.add(currentToken)) break
            val body = buildJsonObject {
                put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
                put("continuation", currentToken)
            }
            val page = CatalogParsing.browse(request(SEARCH_CLIENT, "browse", body.toString()), normalizedId)
            tracks += page.tracks.take(500 - tracks.size)
            gridItems += page.gridItems.take(400 - gridItems.size)
            token = page.continuation
        }

        // Android YouTube.album() fetches VL<playlistId> when album tracks are missing or incomplete.
        val isAlbum = normalizedId.startsWith("MPRE", ignoreCase = true)
        val albumPlaylistId = first.playlistId
        val finalTracks = if (isAlbum && !albumPlaylistId.isNullOrBlank() && tracks.isEmpty()) {
            try {
                val vlId = if (albumPlaylistId.startsWith("VL")) albumPlaylistId else "VL$albumPlaylistId"
                val vlFirst = CatalogParsing.browse(browseResponse(vlId, null), vlId)
                val vlTracks = vlFirst.tracks.toMutableList()
                var vlToken = vlFirst.continuation
                val vlSeen = mutableSetOf<String>()
                while (vlTracks.size < 500 && vlSeen.size < 10) {
                    val t = vlToken ?: break
                    if (t.length > 4096 || !vlSeen.add(t)) break
                    val body = buildJsonObject {
                        put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
                        put("continuation", t)
                    }
                    val page = CatalogParsing.browse(request(SEARCH_CLIENT, "browse", body.toString()), vlId)
                    vlTracks += page.tracks.take(500 - vlTracks.size)
                    vlToken = page.continuation
                }
                if (vlTracks.isNotEmpty()) vlTracks else tracks
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                tracks
            }
        } else {
            tracks
        }

        val enrichedTracks = if (isAlbum) {
            finalTracks.map { tr ->
                tr.copy(
                    artworkUrl = tr.artworkUrl ?: first.artworkUrl,
                    artist = tr.artist.ifBlank { first.artistName.orEmpty() },
                    artistId = tr.artistId ?: first.artistId,
                    albumId = tr.albumId ?: normalizedId,
                    albumName = tr.albumName ?: first.title.takeIf(String::isNotBlank),
                )
            }
        } else {
            finalTracks
        }

        return first.copy(
            tracks = enrichedTracks,
            gridItems = gridItems.distinctBy { item ->
                when (item) {
                    is MusicCatalogItem.Track -> "track:${item.track.id}"
                    is MusicCatalogItem.Browse -> "browse:${item.id}:${item.params.orEmpty()}"
                }
            },
            continuation = token,
        )
    }

    private suspend fun browseResponse(id: String, params: String?): JsonElement {
        ensureOpen()
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            put("browseId", id)
            if (!params.isNullOrBlank() && params.length <= 4096) put("params", params)
        }
        return request(SEARCH_CLIENT, "browse", body.toString())
    }

    override suspend fun search(query: String): List<MusicTrack> {
        ensureOpen()
        val normalized = query.trim().take(200)
        if (normalized.isEmpty()) return emptyList()
        val body = buildJsonObject {
            put("context", SEARCH_CLIENT.context(visitorData, localeHl, localeGl))
            put("query", normalized)
        }
        return CatalogParsing.search(request(SEARCH_CLIENT, "search", body.toString()))
    }

    override suspend fun resolve(track: MusicTrack): ResolvedAudio {
        ensureOpen()
        val clickedId = track.id
        if (!CatalogParsing.isYouTubeVideoId(clickedId)) {
            throw CatalogException(
                CatalogException.Reason.BAD_VIDEO_ID,
                "This item does not have a valid YouTube video ID and cannot be played.",
            )
        }
        val cacheKey = resolveCacheKey(clickedId)
        resolvedSourceCache.get(cacheKey)?.let { cached ->
            return ResolvedAudio(
                trackId = clickedId,
                url = cached.uri,
                mimeType = cached.mimeType ?: "audio/mp4",
                headers = cached.headers,
            )
        }
        ensureVisitorContext()
        // Never search by title here, and never accept a different ID returned by the player API.
        val clientResult = resolveAcrossClients(clickedId = clickedId, preferHls = preferHls)
        clientResult.playbackTracking?.let { cachePlaybackTracking(clickedId, it) }
        val resolved = clientResult.resolved
        val finalResolved =
            if (resolved.mimeType != "application/vnd.apple.mpegurl") {
                resolved
            } else {
                // Use the master manifest's audio rendition when available, so a music player
                // need not download/decode its accompanying video variants. URLs stay ephemeral.
                val audioUrl = try {
                    withTimeoutOrNull(HLS_RENDITION_TIMEOUT_MS) {
                        val response = httpClient.get(resolved.url)
                        if (response.status != HttpStatusCode.OK) return@withTimeoutOrNull null
                        val manifest = response.bodyAsText()
                        CatalogParsing.hlsAudioRendition(manifest, audioQuality)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (audioUrl != null) {
                    resolved.copy(url = audioUrl)
                } else if (preferHls) {
                    // Never fall back to a raw video-bearing HLS master manifest; use audio-only adaptiveFormats.
                    clientResult.directAudioFallback
                        ?: resolveAcrossClients(clickedId = clickedId, preferHls = false)
                            .resolved
                            .takeIf { it.mimeType != "application/vnd.apple.mpegurl" }
                        ?: throw CatalogException(
                            CatalogException.Reason.UNSUPPORTED_STREAM,
                            "No audio-only stream was available for this track.",
                        )
                } else {
                    resolved
                }
            }
        resolvedSourceCache.put(
            cacheKey,
            ResolvedPlaybackSource(
                uri = finalResolved.url,
                mimeType = finalResolved.mimeType,
                headers = finalResolved.headers,
            ),
        )
        return finalResolved
    }

    private data class ClientResolveResult(
        val resolved: ResolvedAudio,
        val directAudioFallback: ResolvedAudio? = null,
        val playbackTracking: YouTubeListenEndpoints? = null,
    )

    private suspend fun resolveAcrossClients(clickedId: String, preferHls: Boolean): ClientResolveResult {
        var primaryFailure: CatalogException? = null
        val clients = listOf(PLAYER_CLIENT, IOS_PLAYER_CLIENT, ANDROID_VR_PLAYER_CLIENT)
        for ((idx, client) in clients.withIndex()) {
            val body = buildJsonObject {
                put("context", client.context(visitorData, localeHl, localeGl))
                put("videoId", clickedId)
            }
            try {
                val playerJson = request(client, "player", body.toString())
                val resolved = CatalogParsing.resolve(
                    response = playerJson,
                    clickedId = clickedId,
                    preferHls = preferHls,
                    audioQuality = audioQuality,
                )
                val directFallback = if (preferHls && resolved.mimeType == "application/vnd.apple.mpegurl") {
                    try {
                        CatalogParsing.resolve(
                            response = playerJson,
                            clickedId = clickedId,
                            preferHls = false,
                            audioQuality = audioQuality,
                        ).takeIf { it.mimeType != "application/vnd.apple.mpegurl" }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                return ClientResolveResult(
                    resolved = resolved,
                    directAudioFallback = directFallback,
                    playbackTracking = extractPlaybackTracking(playerJson),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: CatalogException) {
                if (idx == 0) primaryFailure = failure
                val retryableClientFailure = failure.reason in setOf(
                    CatalogException.Reason.UNPLAYABLE,
                    CatalogException.Reason.SIGNATURE_REQUIRED,
                    CatalogException.Reason.UNSUPPORTED_STREAM,
                    CatalogException.Reason.PO_TOKEN_REQUIRED,
                    CatalogException.Reason.AUTH_REQUIRED,
                    CatalogException.Reason.ACCESS_DENIED,
                )
                if (!retryableClientFailure) throw failure
            }
        }
        throw primaryFailure ?: CatalogException(
            CatalogException.Reason.UNSUPPORTED_STREAM,
            "No AVPlayer-compatible AAC/MP4 or HLS stream was returned.",
        )
    }

    private fun extractPlaybackTracking(response: JsonElement): YouTubeListenEndpoints? {
        val player = ((response as? JsonObject)?.get("playerResponse") as? JsonObject) ?: (response as? JsonObject)
        val tracking = player?.get("playbackTracking") as? JsonObject ?: return null
        fun trackingUrl(key: String): String? =
            ((tracking[key] as? JsonObject)?.get("baseUrl") as? JsonPrimitive)?.contentOrNull
        val playback = trackingUrl("videostatsPlaybackUrl")
        val watchtime = trackingUrl("videostatsWatchtimeUrl")
        return if (playback != null || watchtime != null) YouTubeListenEndpoints(playback, watchtime) else null
    }

    private suspend fun cachePlaybackTracking(videoId: String, endpoints: YouTubeListenEndpoints) {
        if (endpoints.playback == null && endpoints.watchtime == null) return
        val epoch = trackingEpoch
        trackingMutex.withLock {
            playbackTrackingCache.remove(videoId)
            playbackTrackingCache[videoId] = epoch to endpoints
            while (playbackTrackingCache.size > MAX_PLAYBACK_TRACKING_CACHE) {
                val oldest = playbackTrackingCache.entries.firstOrNull()?.key ?: break
                playbackTrackingCache.remove(oldest)
            }
        }
    }

    private suspend fun takeCachedPlaybackTracking(videoId: String): YouTubeListenEndpoints? {
        val epoch = trackingEpoch
        return trackingMutex.withLock {
            val entry = playbackTrackingCache.remove(videoId) ?: return@withLock null
            if (entry.first == epoch) entry.second else null
        }
    }

    private fun resolveCacheKey(videoId: String): String =
        "$videoId|${audioQuality.name}|$preferHls|$localeHl|$localeGl|${auth != null}"

    private suspend fun ensureVisitorContext() {
        if (visitorData != null) return
        visitorMutex.withLock {
            if (visitorData != null) return@withLock
            // Prefer YouTube's tiny /visitor_id endpoint (~320 B on wire) over fetching the full
            // FEmusic_home browse payload (~225 KB JSON) just to obtain an anonymous visitorData.
            val lightweightBody = buildJsonObject {
                put("context", SEARCH_CLIENT.context(hl = localeHl, gl = localeGl))
            }
            try {
                request(SEARCH_CLIENT, "visitor_id", lightweightBody.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Fall back to FEmusic_home below when visitor_id is unavailable.
            }
            if (visitorData != null) return@withLock
            // Restored queues can be played before search has established an anonymous session.
            // This bootstrap never chooses a song or changes the requested video identity.
            val body = buildJsonObject {
                put("context", SEARCH_CLIENT.context())
                put("browseId", "FEmusic_home")
            }
            request(SEARCH_CLIENT, "browse", body.toString())
        }
    }

    private suspend fun request(profile: ClientProfile, endpoint: String, body: String): JsonElement {
        ensureOpen()
        val responseText = try {
            withTimeoutOrNull(20_000L) {
                val response = httpClient.post(profile.baseUrl + "/youtubei/v1/" + endpoint) {
                    url.parameters.append("prettyPrint", "false")
                    contentType(ContentType.Application.Json)
                    accept(ContentType.Application.Json)
                    header("X-Goog-Api-Format-Version", "1")
                    visitorData?.let { header("X-Goog-Visitor-Id", it) }
                    header("X-YouTube-Client-Name", profile.clientId)
                    header("X-YouTube-Client-Version", profile.version)
                    header("X-Origin", profile.baseUrl)
                    header(HttpHeaders.Origin, profile.baseUrl)
                    header(HttpHeaders.Referrer, profile.baseUrl + "/")
                    header(HttpHeaders.UserAgent, profile.userAgent)
                    val activeAuth = auth
                    if (activeAuth != null && profile.clientName == "WEB_REMIX") {
                        header(HttpHeaders.Cookie, activeAuth.cookie)
                        header("X-Goog-AuthUser", "0")
                        val tsSeconds = (currentEpochMillis() / 1000L).coerceAtLeast(1L)
                        header(HttpHeaders.Authorization, KmpSha1.sapisidHash(activeAuth.sapisid, profile.baseUrl, tsSeconds))
                    }
                    setBody(body)
                }
                if (response.status.value !in 200..299) throw httpFailure(response.status)
                response.bodyAsText()
            } ?: throw CatalogException(
                CatalogException.Reason.NETWORK,
                "YouTube Music did not respond in time. Check the connection and retry.",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CatalogException) {
            throw failure
        } catch (failure: ResponseException) {
            // Client may be configured with expectSuccess = true.
            throw httpFailure(failure.response.status)
        } catch (_: Exception) {
            throw CatalogException(
                CatalogException.Reason.NETWORK,
                "Could not contact YouTube Music. Check the connection and retry.",
            )
        }
        ensureOpen()
        if (responseText.length > 4_000_000) {
            throw CatalogException(
                CatalogException.Reason.INVALID_RESPONSE,
                "YouTube returned an unexpectedly large response. Please retry.",
            )
        }
        return try {
            Json.parseToJsonElement(responseText).also { response ->
                val context = (response as? JsonObject)?.get("responseContext") as? JsonObject
                val visitor = (context?.get("visitorData") as? JsonPrimitive)?.contentOrNull
                if (!visitor.isNullOrBlank() && visitor.length <= 4096) visitorData = visitor
            }
        } catch (_: Exception) {
            throw CatalogException(
                CatalogException.Reason.INVALID_RESPONSE,
                "YouTube returned an unexpected response. This client profile may need an update or sign-in.",
            )
        }
    }

    private fun ensureOpen() {
        if (closed) {
            throw CatalogException(CatalogException.Reason.CLOSED, "The music catalog is closed.")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        visitorData = null
        trackingEpoch++
        resolvedSourceCache.clear()
        listenClient?.close()
        if (ownsHttpClient) httpClient.close()
    }

    private fun httpFailure(status: HttpStatusCode): CatalogException =
        when (status.value) {
            401 -> CatalogException(
                CatalogException.Reason.AUTH_REQUIRED,
                "YouTube requires authentication for this request. Anonymous playback is unavailable.",
            )
            403 -> CatalogException(
                CatalogException.Reason.ACCESS_DENIED,
                "YouTube refused this client (403). A valid account, PO token, or updated client may be required.",
            )
            429 -> CatalogException(
                CatalogException.Reason.RATE_LIMITED,
                "YouTube is rate-limiting requests. Retry later rather than repeatedly requesting this song.",
            )
            in 500..599 -> CatalogException(
                CatalogException.Reason.SERVER_ERROR,
                "YouTube is temporarily unavailable. Retry later.",
            )
            else -> CatalogException(
                CatalogException.Reason.ACCESS_DENIED,
                "YouTube rejected this request. The selected client or access context may no longer be supported.",
            )
        }

    private data class ClientProfile(
        val clientName: String,
        val clientId: String,
        val version: String,
        val userAgent: String,
        val baseUrl: String,
        val osName: String? = null,
        val osVersion: String? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
    ) {
        fun context(visitorData: String? = null, hl: String = "en", gl: String = "US") = buildJsonObject {
            put("client", buildJsonObject {
                put("clientName", clientName)
                put("clientVersion", version)
                put("userAgent", userAgent)
                put("hl", hl)
                put("gl", gl)
                if (visitorData != null) put("visitorData", visitorData)
                if (osName != null) put("osName", osName)
                if (osVersion != null) put("osVersion", osVersion)
                if (deviceMake != null) put("deviceMake", deviceMake)
                if (deviceModel != null) put("deviceModel", deviceModel)
            })
            put("request", buildJsonObject { put("internalExperimentFlags", JsonArray(emptyList())); put("useSsl", true) })
            put("user", buildJsonObject { put("lockedSafetyMode", false) })
        }
    }

    private companion object {
        private const val HLS_RENDITION_TIMEOUT_MS = 8_000L
        private const val MAX_PLAYBACK_TRACKING_CACHE = 32

        // See core/ InnerTube.ytClient(), and yt-dlp's public youtubei client profiles.
        private val SEARCH_CLIENT = ClientProfile(
            clientName = "WEB_REMIX",
            clientId = "67",
            version = "1.20260707.12.00",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
            baseUrl = "https://music.youtube.com",
        )

        private val ANDROID_MUSIC_SEARCH_CLIENT = ClientProfile(
            clientName = "ANDROID_MUSIC",
            clientId = "21",
            version = "7.27.52",
            userAgent = "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip",
            baseUrl = "https://music.youtube.com",
            osName = "Android",
            osVersion = "15",
            deviceMake = "Google",
            deviceModel = "Pixel 9 Pro",
        )

        // Native Apple player-compatible response preference; deliberately no JS cipher or POT.
        private val PLAYER_CLIENT = ClientProfile(
            clientName = "VISIONOS",
            clientId = "101",
            version = "1.02",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) " +
                "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            baseUrl = "https://www.youtube.com",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
        )

        private val IOS_PLAYER_CLIENT = ClientProfile(
            clientName = "IOS",
            clientId = "5",
            version = "20.10.4",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            baseUrl = "https://www.youtube.com",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
        )

        private val ANDROID_VR_PLAYER_CLIENT = ClientProfile(
            clientName = "ANDROID_VR",
            clientId = "28",
            version = "1.61.48",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1) gzip",
            baseUrl = "https://www.youtube.com",
            osName = "Android",
            osVersion = "12",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
        )
    }
}
