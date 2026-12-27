package moe.rukamori.archivetune.shared

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Failure messages deliberately contain no server-supplied text, signed URLs, request headers,
 * identifiers, or raw HTTP exceptions. The caller may show [message] to a user.
 */
class CatalogException(
    val reason: Reason,
    message: String,
) : IllegalStateException(message) {
    enum class Reason {
        CLOSED,
        BAD_VIDEO_ID,
        NETWORK,
        ACCESS_DENIED,
        AUTH_REQUIRED,
        PO_TOKEN_REQUIRED,
        RATE_LIMITED,
        SERVER_ERROR,
        INVALID_RESPONSE,
        IDENTITY_MISMATCH,
        UNPLAYABLE,
        SIGNATURE_REQUIRED,
        UNSUPPORTED_STREAM,
    }
}

/** JSON projections, not a strict wire schema: youtubei renderer wrappers change frequently. */
internal object CatalogParsing {
    fun searchItems(response: JsonElement): List<MusicCatalogItem> {
        val androidSections = parseAndroidMusicSearchSections(response)
        if (androidSections.isNotEmpty()) {
            return androidSections
                .flatMap { it.items }
                .distinctBy(::catalogItemKey)
                .take(MAX_SEARCH_RESULTS)
        }
        val items = linkedMapOf<String, MusicCatalogItem>()
        walkRenderers(response) { key, value ->
            if (key in rendererNames) {
                if (items.size < MAX_SEARCH_RESULTS) parseCatalogItem(key, value)?.let { item ->
                    val id = catalogItemKey(item)
                    if (!items.containsKey(id)) items[id] = item
                }
                true
            } else false
        }
        return items.values.toList()
    }

    /** Grouped search sections for "All" search results (Top result + categorized shelves). */
    fun searchSections(response: JsonElement): List<MusicSearchSection> {
        val androidSections = parseAndroidMusicSearchSections(response)
        if (androidSections.isNotEmpty()) return androidSections

        val explicitShelves = mutableListOf<MusicSearchSection>()
        val cardItems = mutableListOf<RankedCatalogEntry>()
        val flatItems = mutableListOf<RankedCatalogEntry>()
        var cardHeaderTitle = "Top result"

        walkRenderers(response) { key, child ->
            when (key) {
                "musicCardShelfRenderer" -> {
                    cardHeaderTitle = child.field("header").field("musicCardShelfHeaderBasicRenderer")
                        .field("title").displayText() ?: "Top result"
                    parseCatalogItem(key, child)?.let { item ->
                        cardItems += RankedCatalogEntry(item, isVideo = isVideoRenderer(child), isEditorialPlaylist = isEditorialMoodPlaylist(item))
                    }
                    child.field("contents").elements().take(6).forEach { wrapper ->
                        (wrapper as? JsonObject)?.forEach { (type, renderer) ->
                            if (renderer is JsonObject && type in rendererNames) {
                                parseCatalogItem(type, renderer)?.let { item ->
                                    cardItems += RankedCatalogEntry(item, isVideo = isVideoRenderer(renderer), isEditorialPlaylist = isEditorialMoodPlaylist(item))
                                }
                            }
                        }
                    }
                    true
                }

                "musicShelfRenderer" -> {
                    val title = child.field("title").displayText().orEmpty().ifBlank { "Results" }
                    val filterParams = child.field("bottomEndpoint").field("searchEndpoint").field("params").str()
                    val items = mutableListOf<MusicCatalogItem>()
                    child.field("contents").elements().take(20).forEach { wrapper ->
                        (wrapper as? JsonObject)?.forEach { (type, renderer) ->
                            if (renderer is JsonObject && type in rendererNames) {
                                parseCatalogItem(type, renderer)?.let(items::add)
                            }
                        }
                    }
                    if (items.isNotEmpty()) {
                        explicitShelves += MusicSearchSection(title, items, filterParams)
                    }
                    true
                }

                "musicResponsiveListItemRenderer" -> {
                    parseCatalogItem(key, child)?.let { item ->
                        flatItems += RankedCatalogEntry(item, isVideo = isVideoRenderer(child), isEditorialPlaylist = isEditorialMoodPlaylist(item))
                    }
                    true
                }

                else -> false
            }
        }

        if (explicitShelves.isNotEmpty()) {
            val top = (cardItems + flatItems).map { it.item }.distinctBy(::catalogItemKey)
            return buildList {
                if (top.isNotEmpty()) add(MusicSearchSection(cardHeaderTitle, top))
                addAll(explicitShelves)
            }
        }

        return buildGroupedSearchSections(
            topHeaderTitle = cardHeaderTitle,
            cardItems = cardItems,
            flatItems = flatItems,
        )
    }

    private data class RankedCatalogEntry(
        val item: MusicCatalogItem,
        val isVideo: Boolean = false,
        val isEditorialPlaylist: Boolean = false,
        val isPodcastOrEpisode: Boolean = false,
    )

    private fun catalogItemKey(item: MusicCatalogItem): String = when (item) {
        is MusicCatalogItem.Track -> "track:${item.track.id}"
        is MusicCatalogItem.Browse -> "browse:${item.id}"
    }

    private fun isEditorialMoodPlaylist(item: MusicCatalogItem): Boolean {
        val browse = item as? MusicCatalogItem.Browse ?: return false
        if (browse.kind != MusicBrowseKind.PLAYLIST) return false
        val sub = browse.subtitle.orEmpty()
        return sub.split(" • ").any { it.trim().equals("YouTube Music", ignoreCase = true) }
    }

    private fun isVideoRenderer(renderer: JsonObject): Boolean {
        val mvt = renderer.field("onTap").field("watchEndpoint")
            .field("watchEndpointMusicSupportedConfigs").field("watchEndpointMusicConfig")
            .field("musicVideoType").str()
            ?: renderer.field("overlay").field("musicItemThumbnailOverlayRenderer").field("content")
                .field("musicPlayButtonRenderer").field("playNavigationEndpoint").field("watchEndpoint")
                .field("watchEndpointMusicSupportedConfigs").field("watchEndpointMusicConfig")
                .field("musicVideoType").str()
        if (mvt == "MUSIC_VIDEO_TYPE_UGC" || mvt == "MUSIC_VIDEO_TYPE_OMV") return true
        val subtitle = renderer.field("flexColumns").elements().drop(1).firstOrNull()
            .field("musicResponsiveListItemFlexColumnRenderer").field("text").displayText()
            ?: renderer.field("subtitle").displayText()
            ?: ""
        return subtitle.trimStart().startsWith("Video", ignoreCase = true)
    }

    private fun parseAndroidMusicSearchSections(response: JsonElement): List<MusicSearchSection> {
        val sectionContents = response
            .field("contents")
            .field("tabbedSearchResultsRenderer")
            .field("tabs").elements().firstOrNull()
            .field("tabRenderer")
            .field("content")
            .field("sectionListRenderer")
            .field("contents").elements()
        if (sectionContents.isEmpty()) return emptyList()

        val cardItems = mutableListOf<RankedCatalogEntry>()
        val flatItems = mutableListOf<RankedCatalogEntry>()

        sectionContents.forEachIndexed { sectionIndex, sectionElement ->
            sectionElement.field("itemSectionRenderer").field("contents").elements().forEach { content ->
                val model = content.field("elementRenderer")
                    .field("newElement")
                    .field("type")
                    .field("componentType")
                    .field("model") as? JsonObject ?: return@forEach

                (model["musicTopResultCardShelfModel"] as? JsonObject)?.let { cardModel ->
                    var headerArtistName: String? = null
                    var headerArtistId: String? = null
                    cardModel.field("shelfData").field("cardItems").elements().forEach { cardEntry ->
                        (cardEntry.field("headerData") as? JsonObject)?.let { headerData ->
                            parseAndroidMusicEntry(headerData, null, null)?.let { entry ->
                                val browse = entry.item as? MusicCatalogItem.Browse
                                if (browse?.kind == MusicBrowseKind.ARTIST) {
                                    headerArtistName = browse.title
                                    headerArtistId = browse.id
                                }
                                cardItems += entry
                            }
                        }
                        (cardEntry.field("listItemData") as? JsonObject)?.let { listData ->
                            parseAndroidMusicEntry(listData, headerArtistName, headerArtistId)?.let { entry ->
                                cardItems += entry
                            }
                        }
                    }
                    return@forEach
                }

                (model.field("musicListItemWrapperModel").field("musicListItemData") as? JsonObject)?.let { itemData ->
                    parseAndroidMusicEntry(itemData, null, null)?.let(flatItems::add)
                    return@forEach
                }

                (model["musicListItemShelfModel"] as? JsonObject)?.field("data")?.field("items").elements().forEach { shelfEntry ->
                    (shelfEntry as? JsonObject)?.let { itemData ->
                        val target = if (sectionIndex == 0 && cardItems.isEmpty()) cardItems else flatItems
                        parseAndroidMusicEntry(itemData, null, null)?.let(target::add)
                    }
                }
            }
        }

        return buildGroupedSearchSections(
            topHeaderTitle = "Top result",
            cardItems = cardItems,
            flatItems = flatItems,
        )
    }

    private fun parseAndroidMusicEntry(
        data: JsonObject,
        fallbackArtistName: String?,
        fallbackArtistId: String?,
    ): RankedCatalogEntry? {
        val title = data.field("title").str()?.trim()?.takeIf(String::isNotBlank) ?: return null
        val subtitleRaw = data.field("subtitle").str()?.trim().orEmpty()
        val subtitleParts = subtitleRaw.split(" • ").map(String::trim).filter(String::isNotBlank)
        val artwork = data.field("thumbnail").field("image").field("sources").elements()
            .asReversed()
            .firstNotNullOfOrNull { normalizedPublicThumbnail(it.field("url").str()) }
        val explicit = data.field("musicInlineBadges").elements().any { badge ->
            val icon = badge.field("iconName").str().orEmpty()
            val label = badge.field("accessibilityData").field("label").str().orEmpty()
            icon.contains("explicit", ignoreCase = true) || label.equals("Explicit", ignoreCase = true)
        }
        val command = data.field("onTap").field("innertubeCommand") as? JsonObject ?: return null

        (command["watchEndpoint"] as? JsonObject)?.let { watch ->
            val videoId = watch.field("videoId").str()?.takeIf(::isYouTubeVideoId) ?: return null
            val videoType = watch.field("watchEndpointMusicSupportedConfigs")
                .field("watchEndpointMusicConfig").field("musicVideoType").str().orEmpty()
            val isEpisode = videoType == "MUSIC_VIDEO_TYPE_PODCAST_EPISODE" ||
                subtitleParts.firstOrNull()?.equals("Episode", ignoreCase = true) == true
            val isVideo = videoType == "MUSIC_VIDEO_TYPE_UGC" || videoType == "MUSIC_VIDEO_TYPE_OMV" ||
                subtitleParts.firstOrNull()?.equals("Video", ignoreCase = true) == true
            val durationMs = subtitleParts.asReversed().firstNotNullOfOrNull(::parseDuration)
            val artist = subtitleParts.firstOrNull { part ->
                part.lowercase() !in ANDROID_MEDIA_LABELS &&
                    parseDuration(part) == null &&
                    !part.endsWith("views", ignoreCase = true) &&
                    !part.endsWith("plays", ignoreCase = true)
            } ?: fallbackArtistName.orEmpty()
            val artistId = if (artist.isNotBlank() && "," !in artist && "&" !in artist) {
                findFirstMenuString(data.field("menuCommand"), "browseId") { it.startsWith("UC") } ?: fallbackArtistId
            } else {
                fallbackArtistId
            }
            return RankedCatalogEntry(
                item = MusicCatalogItem.Track(
                    MusicTrack(
                        id = videoId,
                        title = title,
                        artist = artist,
                        artworkUrl = artwork,
                        durationMs = durationMs,
                        artistId = artistId,
                        explicit = explicit,
                    ),
                ),
                isVideo = isVideo,
                isPodcastOrEpisode = isEpisode,
            )
        }

        (command["browseEndpoint"] as? JsonObject)?.let { browse ->
            val browseId = browse.field("browseId").str()?.takeIf(String::isNotBlank) ?: return null
            val musicConfig = browse.field("browseEndpointContextSupportedConfigs")
                .field("browseEndpointContextMusicConfig")
            val pageType = musicConfig.field("pageType").str().orEmpty()
            if (pageType == "MUSIC_PAGE_TYPE_USER_CHANNEL") return null
            if (pageType == "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE") {
                val videoId = findFirstMenuString(data.field("menuCommand"), "videoId", ::isYouTubeVideoId)
                    ?: browseId.removePrefix("MPED").takeIf(::isYouTubeVideoId)
                    ?: return null
                val durationMs = subtitleParts.asReversed().firstNotNullOfOrNull(::parseDuration)
                return RankedCatalogEntry(
                    item = MusicCatalogItem.Track(
                        MusicTrack(
                            id = videoId,
                            title = title,
                            artist = subtitleParts.firstOrNull { it.lowercase() !in ANDROID_MEDIA_LABELS && parseDuration(it) == null }.orEmpty(),
                            artworkUrl = artwork,
                            durationMs = durationMs,
                            explicit = explicit,
                        ),
                    ),
                    isPodcastOrEpisode = true,
                )
            }
            val kind = when {
                pageType.contains("ARTIST") || browseId.startsWith("UC") || browseId.startsWith("MPLA") -> MusicBrowseKind.ARTIST
                pageType.contains("ALBUM") || pageType.contains("AUDIOBOOK") || browseId.startsWith("MPRE") -> MusicBrowseKind.ALBUM
                pageType.contains("PODCAST") || browseId.startsWith("MPSP") -> MusicBrowseKind.PODCAST
                pageType.contains("PLAYLIST") || browseId.startsWith("VL") || browseId.startsWith("OLAK") || browseId.startsWith("PL") -> MusicBrowseKind.PLAYLIST
                else -> MusicBrowseKind.OTHER
            }
            val item = MusicCatalogItem.Browse(
                id = browseId,
                title = title,
                subtitle = subtitleRaw.takeIf(String::isNotBlank),
                artworkUrl = artwork,
                kind = kind,
                params = browse.field("params").str(),
            )
            return RankedCatalogEntry(
                item = item,
                isEditorialPlaylist = isEditorialMoodPlaylist(item),
                isPodcastOrEpisode = kind == MusicBrowseKind.PODCAST,
            )
        }

        return null
    }

    private fun buildGroupedSearchSections(
        topHeaderTitle: String,
        cardItems: List<RankedCatalogEntry>,
        flatItems: List<RankedCatalogEntry>,
    ): List<MusicSearchSection> {
        val ranked = (cardItems + flatItems).distinctBy { catalogItemKey(it.item) }
        if (ranked.isEmpty()) return emptyList()

        val podcastFocused = ranked.take(3).any { it.isPodcastOrEpisode }
        val topLimit = maxOf(6, cardItems.size.coerceAtMost(8))
        val seen = mutableSetOf<String>()
        val topResults = mutableListOf<MusicCatalogItem>()

        cardItems.forEach { entry ->
            if (seen.add(catalogItemKey(entry.item))) {
                topResults += entry.item
            }
        }
        flatItems.forEachIndexed { index, entry ->
            if (topResults.size >= topLimit) return@forEachIndexed
            if (!podcastFocused && entry.isPodcastOrEpisode) return@forEachIndexed
            if (index >= 2 && entry.isEditorialPlaylist) return@forEachIndexed
            if (seen.add(catalogItemKey(entry.item))) {
                topResults += entry.item
            }
        }
        if (topResults.isEmpty()) {
            ranked.take(topLimit).forEach { entry ->
                if (seen.add(catalogItemKey(entry.item))) {
                    topResults += entry.item
                }
            }
        }

        val buckets = linkedMapOf<String, MutableList<MusicCatalogItem>>()
        ranked.forEachIndexed { rankedIndex, entry ->
            val key = catalogItemKey(entry.item)
            if (key in seen) return@forEachIndexed
            if (rankedIndex >= 3 && entry.isEditorialPlaylist) return@forEachIndexed
            if (entry.isPodcastOrEpisode && !podcastFocused && rankedIndex >= 12) return@forEachIndexed
            val category = when (val item = entry.item) {
                is MusicCatalogItem.Track -> when {
                    entry.isPodcastOrEpisode -> "Podcasts"
                    entry.isVideo -> "Videos"
                    else -> "Songs"
                }
                is MusicCatalogItem.Browse -> when (item.kind) {
                    MusicBrowseKind.ARTIST -> "Artists"
                    MusicBrowseKind.ALBUM -> "Albums"
                    MusicBrowseKind.PLAYLIST -> "Playlists"
                    MusicBrowseKind.PODCAST -> "Podcasts"
                    MusicBrowseKind.OTHER -> "Results"
                }
            }
            buckets.getOrPut(category) { mutableListOf() }.add(entry.item)
            seen.add(key)
        }

        return buildList {
            if (topResults.isNotEmpty()) add(MusicSearchSection(topHeaderTitle, topResults))
            buckets.forEach { (title, items) ->
                if (items.isNotEmpty()) add(MusicSearchSection(title, items))
            }
        }
    }

    private fun findFirstMenuString(
        element: JsonElement?,
        key: String,
        predicate: (String) -> Boolean,
    ): String? {
        when (element) {
            is JsonObject -> {
                val direct = element[key]?.str()
                if (direct != null && predicate(direct)) return direct
                element.values.forEach { value ->
                    findFirstMenuString(value, key, predicate)?.let { return it }
                }
            }
            is JsonArray -> element.forEach { item ->
                findFirstMenuString(item, key, predicate)?.let { return it }
            }
            else -> Unit
        }
        return null
    }

    private val ANDROID_MEDIA_LABELS = setOf(
        "song", "video", "artist", "album", "single", "ep", "playlist", "episode", "podcast", "profile",
    )

    fun homeContinuation(response: JsonElement): String? {
        var token: String? = null
        walkRenderers(response) { key, child ->
            when (key) {
                "nextContinuationData" -> {
                    if (token == null) token = child.field("continuation").str()
                    true
                }
                "continuationItemRenderer" -> {
                    if (token == null) {
                        token = child.field("continuationEndpoint").field("continuationCommand").field("token").str()
                            ?: child.field("continuationEndpoint").field("nextContinuationData").field("continuation").str()
                    }
                    true
                }
                else -> false
            }
        }
        return token
    }

    fun accountInfo(response: JsonElement): MusicYouTubeAccount? {
        var account: MusicYouTubeAccount? = null
        walkRenderers(response) { key, child ->
            if (key == "activeAccountHeaderRenderer") {
                val name = child.field("accountName").displayText().orEmpty()
                val email = child.field("email").displayText().orEmpty()
                val handle = child.field("channelHandle").displayText().orEmpty()
                val avatar = artwork(child) ?: child.field("accountPhoto").field("thumbnails").elements()
                    .asReversed().firstNotNullOfOrNull { it.field("url").str()?.takeIf(::isPublicThumbnail) }
                if (name.isNotBlank() || email.isNotBlank() || handle.isNotBlank()) {
                    account = MusicYouTubeAccount(
                        name = name.ifBlank { handle.ifBlank { email } },
                        email = email,
                        handle = handle,
                        avatarUrl = avatar,
                    )
                }
                true
            } else false
        }
        return account
    }

    fun searchSuggestions(response: JsonElement): List<String> = searchSuggestionsRich(response).queries

    fun searchSuggestionsRich(response: JsonElement): MusicSearchSuggestions {
        val queries = mutableListOf<String>()
        val items = linkedMapOf<String, MusicCatalogItem>()
        walkRenderers(response) { key, value ->
            when (key) {
                "searchSuggestionRenderer" -> {
                    value.field("suggestion").displayText()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 }
                        ?.let { if (queries.size < 20 && it !in queries) queries += it }
                    true
                }
                "musicResponsiveListItemRenderer" -> {
                    if (items.size < 10) {
                        parseCatalogItem(key, value)?.let { item ->
                            val id = when (item) {
                                is MusicCatalogItem.Track -> "track:${item.track.id}"
                                is MusicCatalogItem.Browse -> "browse:${item.id}"
                            }
                            if (!items.containsKey(id)) items[id] = item
                        }
                    }
                    true
                }
                else -> false
            }
        }
        return MusicSearchSuggestions(queries = queries, items = items.values.toList())
    }

    private const val MAX_SEARCH_RESULTS = 60
    private const val MAX_RENDERER_WALK_DEPTH = 40
    private const val MAX_RENDERER_VISITS = 12_000
    private val rendererNames = setOf(
        "musicResponsiveListItemRenderer",
        "musicTwoRowItemRenderer",
        "musicCardShelfRenderer",
        "videoRenderer",
        "compactVideoRenderer",
    )
    private val durationPattern = Regex("""^\d{1,3}:\d{2}(?::\d{2})?$""")
    private val codecPattern = Regex("""(?i)\bcodecs\s*=\s*["']?([^"';\s]+)""")
    private val hlsAttributePattern = Regex("""([A-Z0-9-]+)=(?:"([^"]*)"|([^,]*))""")
    private val aacItags = setOf(139, 140, 141, 256, 258, 325, 328)

    fun search(response: JsonElement): List<MusicTrack> {
        val tracks = linkedMapOf<String, MusicTrack>()
        var visited = 0

        fun visit(value: JsonElement?, depth: Int) {
            if (depth > MAX_RENDERER_WALK_DEPTH || visited >= MAX_RENDERER_VISITS ||
                tracks.size >= MAX_SEARCH_RESULTS
            ) return
            visited++
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    if (tracks.size >= MAX_SEARCH_RESULTS) return@forEach
                    if (key in rendererNames && child is JsonObject) {
                        parseSearchRenderer(key, child)?.let { track ->
                            if (!tracks.containsKey(track.id)) tracks[track.id] = track
                        }
                    } else {
                        visit(child, depth + 1)
                    }
                }
                is JsonArray -> value.forEach { visit(it, depth + 1) }
                else -> Unit
            }
        }

        visit(response, 0)
        return tracks.values.toList()
    }

    fun radioQueue(response: JsonElement, clicked: MusicTrack): MusicRadioQueue {
        val queue = radioQueuePage(response)
        // A server-selected currentIndex can point elsewhere. Preserve the explicit click.
        return if (queue.tracks.any { it.id == clicked.id }) queue
            else queue.copy(tracks = listOf(clicked))
    }

    fun radioQueuePage(response: JsonElement): MusicRadioQueue {
        val tracks = mutableListOf<MusicTrack>()
        var title: String? = null
        walkRenderers(response) { key, value ->
            when (key) {
                "musicQueueHeaderRenderer" -> {
                    title = value.field("subtitle").displayText() ?: value.field("title").displayText()
                    true
                }
                "playlistPanelVideoRenderer" -> {
                    if (tracks.size < 500) parseSearchRenderer("videoRenderer", value)?.let(tracks::add)
                    true
                }
                else -> false
            }
        }
        return MusicRadioQueue(tracks, title)
    }

    fun radioAutomixEndpoint(response: JsonElement): JsonObject? {
        var endpoint: JsonObject? = null
        walkRenderers(response) { key, value ->
            if (key == "automixPreviewVideoRenderer") {
                val candidate = value.field("content").field("automixPlaylistVideoRenderer")
                    .field("navigationEndpoint").field("watchPlaylistEndpoint") as? JsonObject
                if (candidate?.field("playlistId").str()?.takeIf { it.length in 1..512 } != null) endpoint = candidate
                true
            } else false
        }
        return endpoint
    }

    fun moods(response: JsonElement): List<MusicMood> {
        val items = mutableListOf<MusicMood>()
        var visits = 0
        fun walk(node: JsonElement?, depth: Int) {
            if (depth > MAX_RENDERER_WALK_DEPTH || ++visits > MAX_RENDERER_VISITS || items.size >= 60) return
            when (node) {
                is JsonObject -> node.forEach { (key, value) ->
                    if (key == "musicNavigationButtonRenderer") {
                        val title = value.field("buttonText").displayText()
                        val endpoint = value.field("clickCommand").field("browseEndpoint")
                        val id = endpoint.field("browseId").str()
                        val color = value.field("solid").field("leftStripeColor").str()?.toLongOrNull()
                        if (title != null && id != null && color != null) items += MusicMood(
                            title, color, MusicCatalogItem.Browse(id, title, params = endpoint.field("params").str()),
                        )
                    } else walk(value, depth + 1)
                }
                is JsonArray -> node.forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(response, 0)
        return items.distinctBy { it.endpoint.id to it.endpoint.params }
    }

    fun home(response: JsonElement): List<MusicShelf> {
        val shelves = mutableListOf<MusicShelf>()
        walkRenderers(response) { key, child ->
            if ((key == "musicCarouselShelfRenderer" || key == "musicShelfRenderer") && shelves.size < 40) {
                val header = child.field("header").field("musicCarouselShelfBasicHeaderRenderer")
                val title = header.field("title").displayText() ?: child.field("title").displayText()
                val items = mutableListOf<MusicCatalogItem>()
                val featured = mutableListOf<MusicFeaturedCard>()
                child.field("contents").elements().take(100).forEach { wrapper ->
                    (wrapper as? JsonObject)?.forEach { (type, renderer) ->
                        if (renderer is JsonObject && type in rendererNames + "musicMultiRowListItemRenderer") {
                            val item = parseCatalogItem(type, renderer)
                            item?.let(items::add)
                            if (type == "musicCardShelfRenderer" && item is MusicCatalogItem.Browse) {
                                val preview = renderer.field("contents").elements().mapNotNull {
                                    (it.field("musicResponsiveListItemRenderer") as? JsonObject)?.let { row ->
                                        parseSearchRenderer("musicResponsiveListItemRenderer", row)
                                    }
                                }
                                if (preview.isNotEmpty()) {
                                    featured += MusicFeaturedCard(item, preview)
                                    items += preview.map { MusicCatalogItem.Track(it) }
                                }
                            }
                        }
                    }
                }
                if (!title.isNullOrBlank() && items.isNotEmpty()) {
                    val endpoint = header.field("moreContentButton").field("buttonRenderer")
                        .field("navigationEndpoint").field("browseEndpoint")
                    shelves += MusicShelf(title, items.mapNotNull { (it as? MusicCatalogItem.Track)?.track },
                        items, header.field("strapline").displayText(), artwork(header),
                        endpoint.field("browseId").str(), endpoint.field("params").str(), featuredCards = featured)
                }
                true
            } else if (key == "musicCardShelfRenderer" && shelves.size < 40) {
                val item = parseCatalogItem(key, child) as? MusicCatalogItem.Browse
                val preview = child.field("contents").elements().mapNotNull {
                    (it.field("musicResponsiveListItemRenderer") as? JsonObject)?.let { row ->
                        parseSearchRenderer("musicResponsiveListItemRenderer", row)
                    }
                }
                if (item != null && preview.isNotEmpty()) {
                    val title = child.field("header").field("musicCardShelfHeaderBasicRenderer")
                        .field("title").displayText() ?: item.title
                    shelves += MusicShelf(title, preview, featuredCards = listOf(MusicFeaturedCard(item, preview)))
                }
                true
            } else false
        }
        return shelves
    }

    fun homeChips(response: JsonElement): List<MusicHomeChip> {
        val chips = mutableListOf<MusicHomeChip>()
        walkRenderers(response) { key, child ->
            if (key == "chipCloudChipRenderer" && chips.size < 50) {
                val endpoint = child.field("navigationEndpoint").field("browseEndpoint")
                val title = child.field("text").displayText()
                val id = endpoint.field("browseId").str()
                if (!title.isNullOrBlank() && !id.isNullOrBlank()) chips += MusicHomeChip(title, id, endpoint.field("params").str())
                true
            } else false
        }
        return chips
    }

    fun browse(response: JsonElement, browseId: String? = null): MusicBrowsePage {
        var title: String? = null
        var subtitle: String? = null
        var image: String? = null
        var metadata: String? = null
        var description: String? = null
        var artistName: String? = null
        var artistId: String? = null
        var playlistId: String? = null
        var isAlbumHeader = browseId?.startsWith("MPRE", ignoreCase = true) == true
        var isArtistPage = browseId?.startsWith("UC") == true || browseId?.startsWith("MPLA") == true
        var isPodcastPage = browseId?.startsWith("MPSPP") == true
        val tracks = mutableListOf<MusicTrack>()
        val gridItems = mutableListOf<MusicCatalogItem>()
        var continuation: String? = null

        // Background artwork is frequently the highest-resolution cover on Album & Artist pages.
        val backgroundImage = artwork(response.field("background"))

        fun extractHeaderArtist(header: JsonObject) {
            val straplineRuns = header.field("straplineTextOne").field("runs").elements()
            if (straplineRuns.isNotEmpty()) {
                val names = mutableListOf<String>()
                straplineRuns.forEach { run ->
                    val text = run.field("text").str()?.trim()
                    if (!text.isNullOrBlank() && text != "•" && text != "·" && text != "&" && text != ",") {
                        names += text
                    }
                    val endpoint = run.field("navigationEndpoint").field("browseEndpoint")
                    val id = endpoint.field("browseId").str()
                    if (artistId == null && id != null && (id.startsWith("UC") ||
                            endpoint.field("browseEndpointContextSupportedConfigs")
                                .field("browseEndpointContextMusicConfig").field("pageType").str()
                                .orEmpty().contains("ARTIST"))) {
                        artistId = id
                    }
                }
                if (artistName == null && names.isNotEmpty()) {
                    artistName = names.joinToString(", ")
                }
            }
            if (artistName == null) {
                val subtitleRuns = header.field("subtitle").field("runs").elements()
                subtitleRuns.forEach { run ->
                    val endpoint = run.field("navigationEndpoint").field("browseEndpoint")
                    val id = endpoint.field("browseId").str()
                    val text = run.field("text").str()?.trim()
                    if (id != null && !text.isNullOrBlank() &&
                        (id.startsWith("UC") ||
                            endpoint.field("browseEndpointContextSupportedConfigs")
                                .field("browseEndpointContextMusicConfig").field("pageType").str()
                                .orEmpty().contains("ARTIST"))
                    ) {
                        if (artistName == null) artistName = text
                        if (artistId == null) artistId = id
                    }
                }
            }
        }

        fun extractPlaylistId(node: JsonElement?) {
            if (playlistId != null || node == null) return
            val candidates = listOf(
                node.field("watchPlaylistEndpoint").field("playlistId").str(),
                node.field("watchEndpoint").field("playlistId").str(),
                node.field("navigationEndpoint").field("watchPlaylistEndpoint").field("playlistId").str(),
                node.field("navigationEndpoint").field("watchEndpoint").field("playlistId").str(),
                node.field("playNavigationEndpoint").field("watchPlaylistEndpoint").field("playlistId").str(),
                node.field("playNavigationEndpoint").field("watchEndpoint").field("playlistId").str(),
            )
            playlistId = candidates.firstOrNull { !it.isNullOrBlank() }
        }

        fun consumeHeader(header: JsonObject) {
            if (title == null) {
                title = header.field("title").displayText()
            }
            if (subtitle == null) {
                subtitle = header.field("subtitle").displayText() ?: header.field("secondSubtitle").displayText()
            }
            if (image == null) {
                image = artwork(header)
                    ?: artwork(header.field("foregroundThumbnail"))
            }
            if (metadata == null) {
                metadata = header.field("secondSubtitle").displayText()
            }
            if (description == null) {
                description = header.field("description").field("musicDescriptionShelfRenderer").field("description").displayText()
                    ?: header.field("description").displayText()
            }
            val subtitleLower = header.field("subtitle").displayText().orEmpty().lowercase()
            if (subtitleLower.startsWith("album") || subtitleLower.startsWith("ep") || subtitleLower.startsWith("single")) {
                isAlbumHeader = true
            }
            extractHeaderArtist(header)
            extractPlaylistId(header.field("playButton").field("buttonRenderer"))
            header.field("buttons").elements().forEach { btn ->
                extractPlaylistId(btn.field("musicPlayButtonRenderer"))
                extractPlaylistId(btn.field("buttonRenderer"))
            }
        }

        val headerRenderers = setOf(
            "musicDetailHeaderRenderer",
            "musicResponsiveHeaderRenderer",
            "musicImmersiveHeaderRenderer",
            "musicVisualHeaderRenderer",
            "musicHeaderRenderer",
        )
        walkRenderers(response) { key, child ->
            when {
                key == "nextContinuationData" -> {
                    if (continuation == null) continuation = child.field("continuation").str()
                    true
                }
                key == "continuationItemRenderer" -> {
                    if (continuation == null) {
                        continuation = child.field("continuationEndpoint").field("continuationCommand").field("token").str()
                            ?: child.field("continuationEndpoint").field("nextContinuationData").field("continuation").str()
                    }
                    true
                }
                key == "musicEditablePlaylistDetailHeaderRenderer" -> {
                    (child.field("header").field("musicResponsiveHeaderRenderer") as? JsonObject)?.let(::consumeHeader)
                    (child.field("header").field("musicDetailHeaderRenderer") as? JsonObject)?.let(::consumeHeader)
                    false
                }
                key in headerRenderers -> {
                    consumeHeader(child)
                    false
                }
                key == "gridHeaderRenderer" -> {
                    if (title == null) title = child.field("title").displayText()
                    true
                }
                key == "gridRenderer" || key == "gridContinuation" -> {
                    if (title == null) {
                        title = child.field("header").field("gridHeaderRenderer").field("title").displayText()
                    }
                    child.field("items").elements().take(200).forEach { wrapper ->
                        (wrapper as? JsonObject)?.forEach { (type, renderer) ->
                            if (renderer is JsonObject && type in rendererNames + "musicMultiRowListItemRenderer") {
                                parseCatalogItem(type, renderer)?.let(gridItems::add)
                            }
                        }
                    }
                    // Also check continuations inside gridRenderer/gridContinuation
                    if (continuation == null) {
                        continuation = child.field("continuations").elements().firstNotNullOfOrNull {
                            it.field("nextContinuationData").field("continuation").str()
                        }
                    }
                    true
                }
                key == "musicPlayButtonRenderer" -> {
                    extractPlaylistId(child)
                    false
                }
                key == "musicResponsiveListItemRenderer" && tracks.size < 500 -> {
                    parseSearchRenderer(key, child)?.let(tracks::add)
                    true
                }
                key == "musicMultiRowListItemRenderer" && tracks.size < 500 -> {
                    parseSearchRenderer(key, child)?.let(tracks::add)
                    true
                }
                else -> false
            }
        }

        // Also check microformat / urlCanonical for playlistId if still missing
        if (playlistId == null) {
            val canonical = response.field("microformat").field("microformatDataRenderer").field("urlCanonical").str()
            if (canonical != null && "list=" in canonical) {
                playlistId = canonical.substringAfter("list=").substringBefore('&').takeIf(String::isNotBlank)
            }
        }

        val resolvedImage = image ?: backgroundImage
        val resolvedTitle = title.orEmpty()

        // Propagate album/podcast header metadata onto tracks that omit per-row artwork/artist
        // (matching Android AlbumPage.getSong and PodcastPage).
        val enrichedTracks = tracks.map { track ->
            val fallbackArtist = when {
                isAlbumHeader -> artistName.orEmpty()
                isArtistPage -> resolvedTitle
                isPodcastPage -> artistName ?: resolvedTitle
                else -> artistName.orEmpty()
            }
            val fallbackArtistId = when {
                isArtistPage -> browseId
                else -> artistId
            }
            track.copy(
                artworkUrl = track.artworkUrl ?: resolvedImage,
                artist = track.artist.ifBlank { fallbackArtist },
                artistId = track.artistId ?: fallbackArtistId,
                albumId = track.albumId ?: if (isAlbumHeader) browseId else null,
                albumName = track.albumName ?: if (isAlbumHeader && resolvedTitle.isNotBlank()) resolvedTitle else null,
            )
        }

        // On Artist pages, home(response) also picks up the Top Songs musicShelfRenderer whose
        // tracks were already collected into enrichedTracks. Avoid rendering Songs twice!
        val trackIdSet = enrichedTracks.map { it.id }.toSet()
        val parsedShelves = home(response).filterNot { shelf ->
            isArtistPage &&
                trackIdSet.isNotEmpty() &&
                shelf.items.isNotEmpty() &&
                shelf.items.all { it is MusicCatalogItem.Track && it.track.id in trackIdSet }
        }

        val distinctGridItems = gridItems.distinctBy { item ->
            when (item) {
                is MusicCatalogItem.Track -> "track:${item.track.id}"
                is MusicCatalogItem.Browse -> "browse:${item.id}:${item.params.orEmpty()}"
            }
        }

        return MusicBrowsePage(
            title = resolvedTitle,
            subtitle = subtitle,
            artworkUrl = resolvedImage,
            tracks = enrichedTracks,
            shelves = parsedShelves,
            continuation = continuation,
            metadata = metadata,
            description = description,
            artistName = artistName,
            artistId = artistId,
            playlistId = playlistId,
            gridItems = distinctGridItems,
        )
    }

    private fun parseCatalogItem(type: String, renderer: JsonObject): MusicCatalogItem? {
        val titleColumn = renderer.field("flexColumns").elements().firstOrNull()
            .field("musicResponsiveListItemFlexColumnRenderer").field("text")
        val endpoint = renderer.field("navigationEndpoint").field("browseEndpoint")
            ?: renderer.field("onTap").field("browseEndpoint")
            ?: renderer.field("title").field("runs").elements().firstOrNull().field("navigationEndpoint").field("browseEndpoint")
            ?: titleColumn.field("runs").elements().firstOrNull().field("navigationEndpoint").field("browseEndpoint")
        val id = endpoint.field("browseId").str()
        if (id != null) {
            val title = titleColumn.displayText() ?: renderer.field("title").displayText() ?: return null
            val secondary = renderer.field("flexColumns").elements().drop(1).firstOrNull()
                .field("musicResponsiveListItemFlexColumnRenderer").field("text").displayText()
                ?: renderer.field("subtitle").displayText()
            val pageType = endpoint.field("browseEndpointContextSupportedConfigs")
                .field("browseEndpointContextMusicConfig").field("pageType").str().orEmpty()
            val kind = when {
                pageType.contains("ARTIST") || id.startsWith("UC") || id.startsWith("MPLA") -> MusicBrowseKind.ARTIST
                pageType.contains("ALBUM") || id.startsWith("MPRE") -> MusicBrowseKind.ALBUM
                pageType.contains("PODCAST") || id.startsWith("MPSPP") -> MusicBrowseKind.PODCAST
                pageType.contains("PLAYLIST") || id.startsWith("VL") || id.startsWith("OLAK") || id.startsWith("PL") -> MusicBrowseKind.PLAYLIST
                else -> MusicBrowseKind.OTHER
            }
            return MusicCatalogItem.Browse(id, title, secondary, artwork(renderer), kind, endpoint.field("params").str())
        }
        return parseSearchRenderer(type, renderer)?.let { MusicCatalogItem.Track(it) }
    }

    private fun artwork(renderer: JsonElement?): String? {
        val candidates = listOf(
            renderer.field("thumbnail").field("musicThumbnailRenderer").field("thumbnail"),
            renderer.field("thumbnailRenderer").field("musicThumbnailRenderer").field("thumbnail"),
            renderer.field("musicThumbnailRenderer").field("thumbnail"),
            renderer.field("thumbnail").field("croppedSquareThumbnailRenderer").field("thumbnail"),
            renderer.field("thumbnail"),
            renderer.field("thumbnailRenderer").field("thumbnail"),
        )
        return candidates.firstNotNullOfOrNull { candidate ->
            (candidate.field("thumbnails").elements() + candidate.field("croppedSquareThumbnailRenderer")
                .field("thumbnail").field("thumbnails").elements()).asReversed()
                .firstNotNullOfOrNull { normalizedPublicThumbnail(it.field("url").str()) }
        }
    }

    /** Bounded walk, with callers able to prune a renderer after processing it. */
    private fun walkRenderers(response: JsonElement, visit: (String, JsonObject) -> Boolean) {
        var count = 0
        fun walk(value: JsonElement?, depth: Int) {
            if (depth > MAX_RENDERER_WALK_DEPTH || ++count > MAX_RENDERER_VISITS) return
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    if (child !is JsonObject || !visit(key, child)) walk(child, depth + 1)
                }
                is JsonArray -> value.forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(response, 0)
    }

    /**
     * Stream response is bound to the *clicked* video ID, never to a title or search guess.
     * Unsupported media/cipher/SABR/POT cannot be made playable by passing it to AVPlayer.
     */
    fun resolve(
        response: JsonElement,
        clickedId: String,
        preferHls: Boolean = false,
        audioQuality: MusicAudioQuality = MusicAudioQuality.AUTO,
    ): ResolvedAudio {
        val player = response.field("playerResponse") ?: response
        val playability = player.field("playabilityStatus")
        val status = playability.field("status").str()?.uppercase()
        val reasonText = buildString {
            append(playability.field("reason").str().orEmpty())
            playability.field("messages").elements().forEach {
                append(' ')
                append(it.str().orEmpty())
            }
            append(' ')
            append(playability.field("errorScreen").field("playerErrorMessageRenderer")
                .field("reason").displayText().orEmpty())
        }.lowercase()

        val responseId = player.field("videoDetails").field("videoId").str()
            ?: player.field("videoId").str()
        if (responseId != null && responseId != clickedId) {
            throw CatalogException(
                CatalogException.Reason.IDENTITY_MISMATCH,
                "YouTube returned a different video than the song you selected. Playback stopped.",
            )
        }

        if (reasonText.contains("po token") || reasonText.contains("potoken") ||
            reasonText.contains("proof of origin") || reasonText.contains("proof-of-origin") ||
            status == "PO_TOKEN_REQUIRED"
        ) {
            throw CatalogException(
                CatalogException.Reason.PO_TOKEN_REQUIRED,
                "YouTube requires a proof-of-origin token for this stream. This client cannot supply one.",
            )
        }
        if (status == "LOGIN_REQUIRED" || status == "AGE_CHECK_REQUIRED" ||
            status == "CONTENT_CHECK_REQUIRED" || status == "AGE_VERIFICATION_REQUIRED" ||
            reasonText.contains("sign in") || reasonText.contains("login required")
        ) {
            throw CatalogException(
                CatalogException.Reason.AUTH_REQUIRED,
                "This song requires a YouTube account or age verification; anonymous playback is unavailable.",
            )
        }
        if (status != null && status != "OK") {
            throw CatalogException(
                CatalogException.Reason.UNPLAYABLE,
                "YouTube did not allow playback for this song (unavailable, region-limited, or client-blocked).",
            )
        }
        if (responseId == null) {
            throw CatalogException(
                CatalogException.Reason.IDENTITY_MISMATCH,
                "YouTube omitted the video identity, so playback cannot be verified safely.",
            )
        }

        val streaming = player.field("streamingData")
        val hls = validatedMediaUrl(streaming.field("hlsManifestUrl").str())
        if (preferHls && hls != null && !hasEncryptedSignature(hls)) {
            // AVFoundation counts the edit-list duration twice for some YouTube direct
            // fragmented MP4 files. HLS carries the actual segment timeline; don't alter
            // the native clock or substitute catalog duration to conceal the mismatch.
            return ResolvedAudio(clickedId, hls, "application/vnd.apple.mpegurl")
        }
        val formats = streaming.field("adaptiveFormats").elements() +
            streaming.field("formats").elements()
        var hasCipher = formats.any { candidate ->
            candidate.field("signatureCipher").str() != null ||
                candidate.field("cipher").str() != null
        }
        val aacCandidates = formats.mapNotNull { candidate ->
            val mime = candidate.field("mimeType").str().orEmpty()
            if (!isSupportedAac(mime, candidate.field("itag").str()?.toIntOrNull())) return@mapNotNull null
            val rawUrl = candidate.field("url").str() ?: return@mapNotNull null
            val safeUrl = validatedMediaUrl(rawUrl) ?: return@mapNotNull null
            if (hasEncryptedSignature(safeUrl)) {
                hasCipher = true
                return@mapNotNull null
            }
            val bitrate = candidate.field("bitrate").str()?.toLongOrNull()?.coerceAtLeast(0)
                ?: candidate.field("averageBitrate").str()?.toLongOrNull()?.coerceAtLeast(0)
                ?: 0L
            bitrate to safeUrl
        }
        val aac = when (audioQuality) {
            MusicAudioQuality.LOW -> aacCandidates.minByOrNull { it.first }
            MusicAudioQuality.AUTO, MusicAudioQuality.HIGH -> aacCandidates.maxByOrNull { it.first }
        }

        if (aac != null) {
            return ResolvedAudio(
                trackId = clickedId,
                url = aac.second,
                mimeType = "audio/mp4",
            )
        }

        if (hls != null && !hasEncryptedSignature(hls)) {
            return ResolvedAudio(
                trackId = clickedId,
                url = hls,
                mimeType = "application/vnd.apple.mpegurl",
            )
        }
        if (hls != null && hasEncryptedSignature(hls)) hasCipher = true

        if (hasCipher) {
            throw CatalogException(
                CatalogException.Reason.SIGNATURE_REQUIRED,
                "YouTube supplied encrypted signatures; this client cannot decipher them. Try a supported playback client.",
            )
        }
        throw CatalogException(
            CatalogException.Reason.UNSUPPORTED_STREAM,
            "No AVPlayer-compatible AAC/MP4 or HLS stream was returned. YouTube may require a token, sign-in, or SABR playback.",
        )
    }

    /** Bounded HLS projection: select an audio-only rendition matching [audioQuality], never video. */
    fun hlsAudioRendition(
        manifest: String,
        audioQuality: MusicAudioQuality = MusicAudioQuality.AUTO,
    ): String? {
        if (manifest.length > 512_000 || !manifest.trimStart().startsWith("#EXTM3U")) return null
        val lines = manifest.lineSequence().take(2000).toList()
        fun attributes(line: String): Map<String, String> =
            hlsAttributePattern.findAll(line.substringAfter(':'))
                .associate { it.groupValues[1] to (it.groups[2]?.value ?: it.groups[3]?.value.orEmpty()) }
        val codecs = mutableMapOf<String, String>()
        val bandwidths = mutableMapOf<String, Long>()
        lines.filter { it.startsWith("#EXT-X-STREAM-INF:") }.forEach { line ->
            val fields = attributes(line)
            val groupId = fields["AUDIO"] ?: return@forEach
            val codec = fields["CODECS"].orEmpty()
            if (codec.isNotEmpty() && codecs[groupId].isNullOrEmpty()) {
                codecs[groupId] = codec
            }
            val bw = fields["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                ?: fields["BANDWIDTH"]?.toLongOrNull()
            if (bw != null && bw > 0L) {
                val existing = bandwidths[groupId]
                if (existing == null || bw < existing) bandwidths[groupId] = bw
            }
        }
        val preferLow = audioQuality == MusicAudioQuality.LOW
        val candidates = lines.asSequence().filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attributes)
            .filter { it["TYPE"] == "AUDIO" }
            .mapNotNull { fields ->
                val url = validatedMediaUrl(fields["URI"])?.takeUnless(::hasEncryptedSignature) ?: return@mapNotNull null
                val groupId = fields["GROUP-ID"]
                val codec = codecs[groupId].orEmpty()
                val bandwidth = bandwidths[groupId]
                val codecRank = if (preferLow) {
                    when { "mp4a.40.5" in codec -> 2; "mp4a.40.2" in codec -> 1; else -> 0 }
                } else {
                    when { "mp4a.40.2" in codec -> 2; "mp4a.40.5" in codec -> 1; else -> 0 }
                }
                HlsAudioCandidate(codecRank, bandwidth, fields["DEFAULT"] == "YES", url)
            }
        val comparator = if (preferLow) {
            compareByDescending<HlsAudioCandidate> { it.codecRank }
                .thenBy { it.bandwidth ?: Long.MAX_VALUE }
                .thenByDescending { it.isDefault }
        } else {
            compareByDescending<HlsAudioCandidate> { it.codecRank }
                .thenByDescending { it.bandwidth ?: 0L }
                .thenByDescending { it.isDefault }
        }
        return candidates.sortedWith(comparator).firstOrNull()?.url
    }

    private data class HlsAudioCandidate(
        val codecRank: Int,
        val bandwidth: Long?,
        val isDefault: Boolean,
        val url: String,
    )

    internal fun isYouTubeVideoId(id: String): Boolean =
        id.length == 11 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun parseSearchRenderer(type: String, renderer: JsonObject): MusicTrack? {
        val id = when (type) {
            "videoRenderer", "compactVideoRenderer" -> renderer.field("videoId").str()
                ?: renderer.field("navigationEndpoint").field("watchEndpoint").field("videoId").str()
            else -> renderer.field("playlistItemData").field("videoId").str()
                ?: renderer.field("navigationEndpoint").field("watchEndpoint").field("videoId").str()
                ?: renderer.field("onTap").field("watchEndpoint").field("videoId").str()
                ?: renderer.field("overlay").field("musicItemThumbnailOverlayRenderer")
                    .field("content").field("musicPlayButtonRenderer")
                    .field("playNavigationEndpoint").field("watchEndpoint").field("videoId").str()
                ?: renderer.field("title").field("runs").elements().firstOrNull()
                    .field("navigationEndpoint").field("watchEndpoint").field("videoId").str()
                ?: renderer.field("flexColumns").elements().firstOrNull()
                    .field("musicResponsiveListItemFlexColumnRenderer").field("text")
                    .field("runs").elements().firstOrNull()
                    .field("navigationEndpoint").field("watchEndpoint").field("videoId").str()
        } ?: return null
        if (!isYouTubeVideoId(id)) return null

        val titleColumn = renderer.field("flexColumns").elements().firstOrNull()
            .field("musicResponsiveListItemFlexColumnRenderer").field("text")
        val title = (titleColumn.displayText()
            ?: renderer.field("title").displayText()
            ?: renderer.field("headline").displayText()
            ?: "").trim()
        if (title.isEmpty()) return null

        val secondaryColumn = renderer.field("flexColumns").elements().drop(1).firstOrNull()
            .field("musicResponsiveListItemFlexColumnRenderer").field("text")
        val allRuns = buildList {
            addAll(renderer.field("ownerText").field("runs").elements())
            addAll(renderer.field("shortBylineText").field("runs").elements())
            addAll(renderer.field("longBylineText").field("runs").elements())
            addAll(secondaryColumn.field("runs").elements())
            addAll(renderer.field("subtitle").field("runs").elements())
            renderer.field("flexColumns").elements().drop(2).forEach { col ->
                addAll(col.field("musicResponsiveListItemFlexColumnRenderer").field("text").field("runs").elements())
            }
        }
        var artistId: String? = null
        var albumId: String? = null
        var albumName: String? = null
        allRuns.forEach { run ->
            val endpoint = run.field("navigationEndpoint").field("browseEndpoint")
            val browseId = endpoint.field("browseId").str()
            val pageType = endpoint.field("browseEndpointContextSupportedConfigs")
                .field("browseEndpointContextMusicConfig").field("pageType").str().orEmpty()
            val runText = run.field("text").str()?.trim()
            if (browseId != null) {
                if (artistId == null && (pageType.contains("ARTIST") || browseId.startsWith("UC"))) {
                    artistId = browseId
                } else if (albumId == null && (pageType.contains("ALBUM") || browseId.startsWith("MPRE"))) {
                    albumId = browseId
                    if (!runText.isNullOrBlank()) albumName = runText
                }
            }
        }
        val explicit = renderer.field("badges").elements().any { badge ->
            badge.field("musicInlineBadgeRenderer").field("icon").field("iconType").str() == "MUSIC_EXPLICIT_BADGE"
        }
        val artist = (
            renderer.field("ownerText").displayText()
                ?: renderer.field("shortBylineText").displayText()
                ?: renderer.field("longBylineText").displayText()
                ?: artistFromRuns(secondaryColumn)
                ?: artistFromRuns(renderer.field("subtitle"))
                ?: ""
        ).trim()
        val durationText = renderer.field("fixedColumns").elements().firstOrNull()?.let { col ->
            col.field("musicResponsiveListItemFixedColumnRenderer").field("text").displayText()
                ?: col.field("musicResponsiveListItemFlexColumnRenderer").field("text").displayText()
        }
            ?: renderer.field("lengthText").displayText()
            ?: renderer.field("playbackProgress").field("musicPlaybackProgressRenderer").field("durationText").displayText()
            ?: renderer.field("thumbnailOverlays").elements().firstOrNull()
                .field("thumbnailOverlayTimeStatusRenderer").field("text").displayText()
        val duration = parseDuration(durationText)
            ?: secondaryColumn.field("runs").elements().firstNotNullOfOrNull {
                parseDuration(it.field("text").str())
            }
            ?: parseDuration(renderer.field("subtitle").displayText())

        val thumbnails = listOf(
            renderer.field("thumbnail").field("musicThumbnailRenderer").field("thumbnail").field("thumbnails"),
            renderer.field("thumbnailRenderer").field("musicThumbnailRenderer").field("thumbnail").field("thumbnails"),
            renderer.field("thumbnail").field("musicAnimatedThumbnailRenderer").field("backupRenderer")
                .field("musicThumbnailRenderer").field("thumbnail").field("thumbnails"),
            renderer.field("thumbnail").field("thumbnails"),
            renderer.field("thumbnailRenderer").field("thumbnail").field("thumbnails"),
            renderer.field("thumbnail").field("musicThumbnailRenderer").field("thumbnail")
                .field("croppedSquareThumbnailRenderer").field("thumbnail").field("thumbnails"),
        )
        val artwork = thumbnails.firstNotNullOfOrNull { thumbList ->
            thumbList.elements().asReversed().firstNotNullOfOrNull { thumb ->
                normalizedPublicThumbnail(thumb.field("url").str())
            }
        }
        return MusicTrack(
            id = id,
            title = title,
            artist = artist,
            artworkUrl = artwork,
            durationMs = duration,
            artistId = artistId,
            albumId = albumId,
            albumName = albumName,
            explicit = explicit,
        )
    }

    private val noiseMetadataPattern = Regex(
        """^(\d{4}|\d+(?:[.,]\d+)?[KMBkmb]?\s+(?:plays?|views?|listeners?|subscribers?|songs?|tracks?|episodes?)|episode)$""",
        RegexOption.IGNORE_CASE,
    )

    private fun artistFromRuns(text: JsonElement?): String? {
        val runs = text.field("runs").elements()
        // Prefer runs that explicitly carry an ARTIST navigation endpoint.
        val linkedArtists = runs.mapNotNull { run ->
            val endpoint = run.field("navigationEndpoint").field("browseEndpoint")
            val browseId = endpoint.field("browseId").str()
            val pageType = endpoint.field("browseEndpointContextSupportedConfigs")
                .field("browseEndpointContextMusicConfig").field("pageType").str().orEmpty()
            val label = run.field("text").str()?.trim()
            if (browseId != null && !label.isNullOrBlank() &&
                (pageType.contains("ARTIST") || browseId.startsWith("UC"))
            ) label else null
        }
        if (linkedArtists.isNotEmpty()) return linkedArtists.joinToString(", ")

        return runs.mapNotNull { it.field("text").str()?.trim() }
            .firstOrNull { part ->
                part.isNotBlank() && part != "•" && part != "-" && part != "·" && part != "&" && part != "," &&
                    part.lowercase() !in setOf("song", "video", "album", "single", "ep", "artist", "episode", "podcast") &&
                    parseDuration(part) == null &&
                    !noiseMetadataPattern.matches(part)
            } ?: text.field("simpleText").str()?.takeUnless { noiseMetadataPattern.matches(it.trim()) }
    }

    private fun parseDuration(value: String?): Long? {
        val valueTrimmed = value?.trim() ?: return null
        if (!durationPattern.matches(valueTrimmed)) return null
        val fields = valueTrimmed.split(':').mapNotNull { it.toLongOrNull() }
        if (fields.size !in 2..3 || fields.last() >= 60L) return null
        val seconds = when (fields.size) {
            2 -> fields[0] * 60L + fields[1]
            else -> if (fields[1] >= 60L) return null
                else fields[0] * 3600L + fields[1] * 60L + fields[2]
        }
        return seconds.takeIf { it > 0L }?.times(1000L)
    }

    private fun isSupportedAac(mimeType: String, itag: Int?): Boolean {
        if (!mimeType.substringBefore(';').trim().equals("audio/mp4", ignoreCase = true)) return false
        val codec = codecPattern.find(mimeType)?.groupValues?.getOrNull(1)
        return if (codec != null) codec.startsWith("mp4a.40.", ignoreCase = true)
        else itag in aacItags
    }

    /** AVPlayer receives first-party HTTPS media URLs only; never forward a response-provided host. */
    private fun validatedMediaUrl(value: String?): String? {
        val candidate = value?.trim()?.takeIf { it.length in 15..16_384 } ?: return null
        if (!candidate.startsWith("https://", ignoreCase = true)) return null
        val parsed = try { Url(candidate) } catch (_: Exception) { return null }
        val host = parsed.host.lowercase()
        if (parsed.protocol != URLProtocol.HTTPS ||
            !(host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
        ) return null
        return candidate
    }

    private fun hasEncryptedSignature(url: String): Boolean =
        try { Url(url).parameters["s"] != null } catch (_: Exception) { true }

    private fun normalizedPublicThumbnail(value: String?): String? {
        val trimmed = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        return normalized.takeIf(::isPublicThumbnail)
    }

    private fun isPublicThumbnail(value: String): Boolean {
        if (!value.startsWith("https://", ignoreCase = true)) return false
        val parsed = try { Url(value) } catch (_: Exception) { return false }
        val host = parsed.host.lowercase()
        return parsed.protocol == URLProtocol.HTTPS &&
            (host == "ytimg.com" || host.endsWith(".ytimg.com") ||
                host == "ggpht.com" || host.endsWith(".ggpht.com") ||
                host == "googleusercontent.com" || host.endsWith(".googleusercontent.com"))
    }

    private fun JsonElement?.field(name: String): JsonElement? =
        (this as? JsonObject)?.get(name)

    private fun JsonElement?.elements(): List<JsonElement> =
        (this as? JsonArray)?.toList().orEmpty()

    private fun JsonElement?.str(): String? =
        (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonElement?.displayText(): String? {
        val simple = field("simpleText").str() ?: str()
        if (simple != null) return simple
        return field("runs").elements().mapNotNull { it.field("text").str() }
            .joinToString("").takeIf { it.isNotBlank() }
    }
}
