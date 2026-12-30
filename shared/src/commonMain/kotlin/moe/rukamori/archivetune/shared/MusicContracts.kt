package moe.rukamori.archivetune.shared

import kotlinx.coroutines.flow.StateFlow
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.playback.api.PlaybackAlbum
import moe.rukamori.archivetune.playback.api.PlaybackArtist
import moe.rukamori.archivetune.playback.api.PlaybackFailure
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackMetadata
import moe.rukamori.archivetune.playback.api.PlaybackSource
import moe.rukamori.archivetune.playback.api.PlaybackSourceResolver
import moe.rukamori.archivetune.playback.api.ResolvedPlaybackSource
import moe.rukamori.archivetune.playback.ios.IosPlaybackException

data class MusicTrack(
    val id: String,
    val title: String,
    val artist: String = "",
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val explicit: Boolean = false,
    val localFilePath: String? = null,
)

data class MusicSearchSection(
    val title: String,
    val items: List<MusicCatalogItem>,
    val filterParams: String? = null,
)

data class MusicHomePage(
    val shelves: List<MusicShelf> = emptyList(),
    val chips: List<MusicHomeChip> = emptyList(),
    val continuation: String? = null,
)

enum class MusicAudioQuality { AUTO, LOW, HIGH }

data class MusicYouTubeAccount(
    val name: String,
    val email: String = "",
    val handle: String = "",
    val avatarUrl: String? = null,
)

data class MusicYouTubeAuth(
    val cookie: String,
    val sapisid: String,
    val account: MusicYouTubeAccount? = null,
) {
    override fun toString(): String = "MusicYouTubeAuth(signedIn=${cookie.isNotBlank()})"
}

fun MusicTrack.toPlaybackItem(): PlaybackItem = PlaybackItem(
    metadata = PlaybackMetadata(
        id = id,
        title = title,
        artists = artist.takeIf(String::isNotBlank)?.let { listOf(PlaybackArtist(id = artistId, name = it)) }.orEmpty(),
        album = albumName?.takeIf(String::isNotBlank)?.let { PlaybackAlbum(id = albumId, title = it) },
        artworkUri = artworkUrl,
        durationHintMs = durationMs,
        explicit = explicit,
    ),
    source = localFilePath?.takeIf(String::isNotBlank)?.let { PlaybackSource.LocalFile(it) } ?: PlaybackSource.Deferred(id),
)

fun PlaybackItem.toMusicTrack(): MusicTrack = MusicTrack(
    id = metadata.id,
    title = metadata.title,
    artist = metadata.artistText,
    artworkUrl = metadata.artworkUri,
    durationMs = metadata.durationHintMs,
    artistId = metadata.artists.firstOrNull()?.id,
    albumId = metadata.album?.id,
    albumName = metadata.album?.title,
    explicit = metadata.explicit,
    localFilePath = (source as? PlaybackSource.LocalFile)?.path,
)

/** Ephemeral source: never persist signed URLs or request headers. */
data class ResolvedAudio(
    val trackId: String,
    val url: String,
    val mimeType: String,
    val headers: Map<String, String> = emptyMap(),
) {
    fun toResolvedPlaybackSource(): ResolvedPlaybackSource = ResolvedPlaybackSource(
        uri = url,
        mimeType = mimeType,
        headers = headers,
    )

    override fun toString(): String = "ResolvedAudio(trackId=$trackId, mimeType=$mimeType)"
}

data class MusicSearchSuggestions(
    val queries: List<String> = emptyList(),
    val items: List<MusicCatalogItem> = emptyList(),
)

data class MusicSearchPage(
    val items: List<MusicCatalogItem> = emptyList(),
    val continuation: String? = null,
)

interface MusicCatalog : AutoCloseable {
    suspend fun searchItems(query: String, params: String?): List<MusicCatalogItem> = searchItems(query)
    suspend fun searchItems(query: String): List<MusicCatalogItem> = search(query).map { MusicCatalogItem.Track(it) }
    suspend fun searchItemsPage(query: String, params: String?, continuation: String? = null): MusicSearchPage =
        if (continuation == null) MusicSearchPage(searchItems(query, params), null) else MusicSearchPage()
    suspend fun searchSections(query: String): List<MusicSearchSection> =
        searchItems(query, null).takeIf { it.isNotEmpty() }?.let { listOf(MusicSearchSection("Results", it)) }.orEmpty()
    suspend fun searchSuggestions(query: String): List<String> = emptyList()
    suspend fun searchSuggestionsRich(query: String): MusicSearchSuggestions =
        MusicSearchSuggestions(queries = searchSuggestions(query))
    suspend fun radioQueue(clicked: MusicTrack): MusicRadioQueue = MusicRadioQueue(listOf(clicked))
    suspend fun discovery(): MusicDiscovery = MusicDiscovery()
    suspend fun moodArtwork(mood: MusicMood): String? = mood.artworkUrl
    suspend fun home(): List<MusicShelf> = emptyList()
    suspend fun homePage(continuation: String? = null): MusicHomePage =
        if (continuation == null) MusicHomePage(home(), homeChips(), null) else MusicHomePage()
    suspend fun homeChips(): List<MusicHomeChip> = emptyList()
    suspend fun browse(id: String, params: String? = null): MusicBrowsePage = MusicBrowsePage(title = "")
    suspend fun search(query: String): List<MusicTrack>
    suspend fun resolve(track: MusicTrack): ResolvedAudio
    suspend fun resolveForDownload(track: MusicTrack): ResolvedAudio = resolve(track)
    fun invalidateResolved(trackId: String) {}
    fun setLocale(language: String, country: String) {}
    fun setAudioQuality(quality: MusicAudioQuality) {}
    fun newYouTubeListenTransport(enabled: () -> Boolean): moe.rukamori.archivetune.playback.api.YouTubeListenTransport? = null
    fun setAuth(auth: MusicYouTubeAuth?) {}
    suspend fun fetchAccountInfo(): MusicYouTubeAccount? = null
    override fun close()
}

fun MusicCatalog.asPlaybackSourceResolver(): PlaybackSourceResolver = PlaybackSourceResolver { item ->
    val track = item.toMusicTrack()
    try {
        val resolved = resolve(track)
        if (resolved.trackId != track.id) {
            return@PlaybackSourceResolver Result.failure(
                IosPlaybackException(
                    PlaybackFailure(
                        message = "Resolved track does not match the selected song.",
                        kind = PlaybackFailure.Kind.SOURCE_RESOLUTION,
                        recoverable = true,
                    ),
                ),
            )
        }
        Result.success(resolved.toResolvedPlaybackSource())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: CatalogException) {
        val kind = when (failure.reason) {
            CatalogException.Reason.NETWORK,
            CatalogException.Reason.RATE_LIMITED,
            CatalogException.Reason.SERVER_ERROR,
            -> PlaybackFailure.Kind.NETWORK
            CatalogException.Reason.UNSUPPORTED_STREAM -> PlaybackFailure.Kind.UNSUPPORTED_FORMAT
            else -> PlaybackFailure.Kind.SOURCE_RESOLUTION
        }
        Result.failure(
            IosPlaybackException(
                PlaybackFailure(
                    message = failure.message ?: "This song could not be played. Try another song or retry.",
                    kind = kind,
                    recoverable = kind != PlaybackFailure.Kind.UNSUPPORTED_FORMAT,
                ),
                cause = failure,
            ),
        )
    } catch (error: Throwable) {
        Result.failure(error)
    }
}

data class PlaybackState(
    val track: MusicTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val ended: Boolean = false,
    val error: String? = null,
)

/** Implementations report actual transport state; commands must run on the main dispatcher. */
interface PlayerEngine : AutoCloseable {
    val canAdjustVolume: Boolean get() = false
    val state: StateFlow<PlaybackState>
    fun load(track: MusicTrack, source: ResolvedAudio)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float) {}
    fun setVolume(volume: Float) {}
    fun setSpatialAudio(settings: SpatializerSettings, weights: SpatializerModelWeights?) {}
    fun stop()
    override fun close()
}
