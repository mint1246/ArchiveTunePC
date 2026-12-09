package moe.rukamori.archivetune.desktop.ui

import moe.rukamori.archivetune.desktop.platform.toRemotePlaybackSnapshot

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.desktop.library.LocalTrack
import moe.rukamori.archivetune.desktopauth.DesktopAccountState
import moe.rukamori.archivetune.desktop.platform.DesktopMusicServices
import moe.rukamori.archivetune.desktop.platform.DesktopDownloadServices
import moe.rukamori.archivetune.desktop.platform.AppPaths
import moe.rukamori.archivetune.desktop.platform.DesktopAlbumIndex
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRepository
import moe.rukamori.archivetune.desktop.platform.DesktopBrowseRoute
import moe.rukamori.archivetune.desktop.platform.DesktopPlaylistBrowseEffects
import moe.rukamori.archivetune.desktop.platform.DesktopPodcastRepository
import moe.rukamori.archivetune.desktop.platform.DesktopStemQueueState
import moe.rukamori.archivetune.desktop.platform.DesktopPlaylistSuggestionsRepository
import moe.rukamori.archivetune.desktop.party.PartyMode
import moe.rukamori.archivetune.desktop.party.PartyPhase
import moe.rukamori.archivetune.desktop.party.PartyTransport
import moe.rukamori.archivetune.desktop.party.PlayTogetherManager
import moe.rukamori.archivetune.desktop.social.DesktopSocialManager
import moe.rukamori.archivetune.desktop.lyrics.DesktopLyricsPane
import moe.rukamori.archivetune.desktop.ui.DesktopPlaylistSuggestionsSection
import moe.rukamori.archivetune.desktop.state.DesktopDestination
import moe.rukamori.archivetune.desktop.state.DesktopNavigationDirection
import moe.rukamori.archivetune.desktop.state.DesktopNavigator
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.logging.Logger
import moe.rukamori.archivetune.innertube.models.AlbumItem
import moe.rukamori.archivetune.innertube.models.ArtistItem
import moe.rukamori.archivetune.innertube.models.BrowseEndpoint
import moe.rukamori.archivetune.innertube.models.PlaylistItem
import moe.rukamori.archivetune.innertube.models.PodcastItem
import moe.rukamori.archivetune.innertube.models.EpisodeItem
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.models.YTItem
import moe.rukamori.archivetune.innertube.pages.AlbumPage
import moe.rukamori.archivetune.innertube.pages.ArtistItemsContinuationPage
import moe.rukamori.archivetune.innertube.pages.ArtistItemsPage
import moe.rukamori.archivetune.innertube.pages.ArtistPage
import moe.rukamori.archivetune.innertube.pages.ArtistSectionLayout
import moe.rukamori.archivetune.innertube.pages.PlaylistPage
import moe.rukamori.archivetune.innertube.pages.PodcastPage
import moe.rukamori.archivetune.innertube.playback.DesktopUpNextDiagnostics
import moe.rukamori.archivetune.innertube.playback.DesktopUpNextQueueResolver
import moe.rukamori.archivetune.innertube.playback.toPlaybackItem as sdkToPlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackAlbum
import moe.rukamori.archivetune.playback.api.PlaybackArtist
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackMetadata
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot
import moe.rukamori.archivetune.playback.api.PlaybackStatus
import moe.rukamori.archivetune.playback.api.RepeatMode
import moe.rukamori.archivetune.playback.api.requestedQueueItemIndex
import moe.rukamori.archivetune.sdk.playlist.LibraryFilterResult
import moe.rukamori.archivetune.sdk.playlist.PlaylistSongOccurrence as SdkPlaylistSongOccurrence
import moe.rukamori.archivetune.sdk.playlist.PlaylistSongSort
import moe.rukamori.archivetune.sdk.playlist.filterLibraryContent
import moe.rukamori.archivetune.sdk.playlist.playlistSongOccurrences as sdkPlaylistSongOccurrences
import moe.rukamori.archivetune.sdk.playlist.sortBySongSort
import moe.rukamori.archivetune.sdk.playlist.sortPlaylistSongOccurrences as sdkSortPlaylistSongOccurrences
import kotlin.math.roundToLong

internal sealed interface Detail {
    data class Album(val page: AlbumPage) : Detail
    data class Artist(val page: ArtistPage) : Detail
    data class ArtistItems(val page: ArtistItemsPage, val parent: ArtistPage) : Detail
    data class Playlist(val page: PlaylistPage) : Detail
    data class Podcast(val page: PodcastPage) : Detail
}

/**
 * Shares the currently-viewed detail page (album/artist/playlist) between the main content area
 * and the mini player, so the mini player can open the album of the song that is playing.
 */
internal class DesktopBrowseController(
    private val repository: DesktopBrowseRepository,
    private val podcasts: DesktopPodcastRepository,
    val navigator: DesktopNavigator,
) {
    private var generation = 0L
    private var detailRoute by mutableStateOf<DesktopBrowseRoute?>(null)
    var detail by mutableStateOf<Detail?>(null)
        private set
    var loading by mutableStateOf(false)
    var failure by mutableStateOf<String?>(null)

    fun detailFor(route: DesktopBrowseRoute?): Detail? {
        if (route == null) return null
        if (route == detailRoute && detail != null) return detail
        return cachedDetail(route)
    }

    fun syncToCurrentPage(scope: CoroutineScope) {
        val route = navigator.currentDetailRoute
        if (route == null) {
            generation++
            detailRoute = null
            detail = null
            loading = false
            failure = null
            return
        }
        if (route == detailRoute && detail != null) {
            loading = false
            failure = null
            return
        }
        cachedDetail(route)?.let { cached ->
            generation++
            detailRoute = route
            detail = cached
            loading = false
            failure = null
            return
        }

        // Reload an evicted or invalidated history route in place instead of silently skipping it.
        val requestGeneration = ++generation
        val expectedPage = navigator.currentPage
        detailRoute = null
        detail = null
        loading = true
        failure = null
        scope.launch {
            loadDetail(route, forceRefresh = false)
                .onSuccess { loaded ->
                    if (requestGeneration == generation && navigator.currentPage == expectedPage) {
                        detailRoute = route
                        detail = loaded
                        loading = false
                        failure = null
                    }
                }
                .onFailure { error ->
                    if (requestGeneration == generation && navigator.currentPage == expectedPage) {
                        loading = false
                        failure = error.message ?: "Could not load this item"
                    }
                }
        }
    }

    fun retryCurrentRoute(scope: CoroutineScope) {
        if (navigator.currentDetailRoute != null) {
            syncToCurrentPage(scope)
        }
    }

    fun clearCurrentStack() {
        generation++
        loading = false
        failure = null
        val currentRoute = navigator.currentDetailRoute
        detailRoute = null
        detail = null
        if (currentRoute != null) {
            navigator.removeDetailRoute(currentRoute)
        }
    }

    fun clearAll() {
        generation++
        loading = false
        failure = null
        detailRoute = null
        detail = null
        navigator.clearDetails()
    }

    fun openAlbum(
        browseId: String,
        scope: CoroutineScope,
        forceRefresh: Boolean = false,
        onOpened: () -> Unit = {},
    ) {
        open(DesktopBrowseRoute.Album(browseId), scope, forceRefresh, onOpened)
    }

    fun openArtist(
        id: String,
        scope: CoroutineScope,
        forceRefresh: Boolean = false,
        onOpened: () -> Unit = {},
    ) {
        open(DesktopBrowseRoute.Artist(id), scope, forceRefresh, onOpened)
    }

    fun openArtistItems(endpoint: BrowseEndpoint, parent: ArtistPage, scope: CoroutineScope, forceRefresh: Boolean = false) {
        val route = DesktopBrowseRoute.ArtistItems(parent.artist.id, endpoint)
        open(route, scope, forceRefresh, preloadedParent = parent)
    }

    fun openPlaylist(id: String, scope: CoroutineScope, forceRefresh: Boolean = false) {
        open(DesktopBrowseRoute.Playlist(id), scope, forceRefresh)
    }

    fun openPodcast(browseId: String, scope: CoroutineScope, forceRefresh: Boolean = false) {
        open(DesktopBrowseRoute.Podcast(browseId), scope, forceRefresh)
    }

    fun invalidatePlaylist(id: String) {
        repository.invalidate(DesktopBrowseRoute.Playlist(id))
    }

    fun invalidatePodcast(browseId: String) {
        repository.invalidate(DesktopBrowseRoute.Podcast(browseId))
    }

    fun refreshPlaylist(id: String, scope: CoroutineScope) {
        invalidatePlaylist(id)
        openPlaylist(id, scope, forceRefresh = true)
    }

    private fun open(
        route: DesktopBrowseRoute,
        scope: CoroutineScope,
        forceRefresh: Boolean,
        onOpened: () -> Unit = {},
        preloadedParent: ArtistPage? = null,
    ) {
        if (!forceRefresh) {
            cachedDetail(route, preloadedParent)?.let { cached ->
                generation++
                detailRoute = route
                detail = cached
                loading = false
                failure = null
                navigator.openDetail(route)
                onOpened()
                return
            }
        }

        val requestGeneration = ++generation
        val expectedPage = navigator.currentPage
        scope.launch {
            loading = true
            failure = null
            loadDetail(route, forceRefresh, preloadedParent)
                .onSuccess { loaded ->
                    if (requestGeneration == generation && navigator.currentPage == expectedPage) {
                        detailRoute = route
                        detail = loaded
                        loading = false
                        failure = null
                        navigator.openDetail(route)
                        onOpened()
                    }
                }
                .onFailure { error ->
                    if (requestGeneration == generation && navigator.currentPage == expectedPage) {
                        loading = false
                        failure = error.message ?: "Could not load this item"
                    }
                }
        }
    }

    private fun cachedDetail(
        route: DesktopBrowseRoute,
        preloadedParent: ArtistPage? = null,
    ): Detail? = when (route) {
        is DesktopBrowseRoute.Album -> repository.cachedAlbum(route)?.let(Detail::Album)
        is DesktopBrowseRoute.Artist -> repository.cachedArtist(route)?.let(Detail::Artist)
        is DesktopBrowseRoute.Playlist -> repository.cachedPlaylist(route)?.let(Detail::Playlist)
        is DesktopBrowseRoute.Podcast -> repository.cachedPodcast(route)?.let(Detail::Podcast)
        is DesktopBrowseRoute.ArtistItems -> {
            val page = repository.cachedArtistItems(route)
            val parent = preloadedParent ?: repository.cachedArtist(DesktopBrowseRoute.Artist(route.parentArtistId))
            if (page != null && parent != null) Detail.ArtistItems(page, parent) else null
        }
    }

    private suspend fun loadDetail(
        route: DesktopBrowseRoute,
        forceRefresh: Boolean,
        preloadedParent: ArtistPage? = null,
    ): Result<Detail> = when (route) {
        is DesktopBrowseRoute.Album -> repository.album(route, forceRefresh).map(Detail::Album)
        is DesktopBrowseRoute.Artist -> repository.artist(route, forceRefresh).map(Detail::Artist)
        is DesktopBrowseRoute.Playlist -> repository.playlist(route, forceRefresh).map(Detail::Playlist)
        is DesktopBrowseRoute.Podcast -> repository.podcast(route, podcasts, forceRefresh).map(Detail::Podcast)
        is DesktopBrowseRoute.ArtistItems -> {
            val parentResult = if (preloadedParent != null) {
                Result.success(preloadedParent)
            } else {
                repository.artist(DesktopBrowseRoute.Artist(route.parentArtistId), forceRefresh = false)
            }
            parentResult.fold(
                onSuccess = { parent ->
                    repository.artistItems(route, forceRefresh).map { Detail.ArtistItems(it, parent) }
                },
                onFailure = { Result.failure(it) },
            )
        }
    }
}

private data class DesktopRenderedPage(
    val destination: DesktopDestination,
    val detailRoute: DesktopBrowseRoute?,
    val detail: Detail?,
)

@Composable
internal fun DesktopMusicContent(state: DesktopContentState, services: DesktopMusicServices, downloadServices: DesktopDownloadServices, paths: AppPaths, logger: Logger, browse: DesktopBrowseController, playTogether: PlayTogetherManager, social: DesktopSocialManager, onOpenChat: (moe.rukamori.archivetune.desktop.social.SocialUser) -> Unit = {}, onOpenDevices: () -> Unit = {}, onBeatVisualPreferencesChanged: (Boolean, Float) -> Unit = { _, _ -> }, onOpenWrapped: () -> Unit = {}, updateStateFlow: kotlinx.coroutines.flow.StateFlow<moe.rukamori.archivetune.desktop.platform.DesktopUpdateState>? = null, onCheckForUpdates: () -> Unit = {}, modifier: Modifier = Modifier) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val playlistMutations = remember(services, browse, scope) {
        services.playlistMutations(object : DesktopPlaylistBrowseEffects {
            override fun invalidatePlaylist(playlistId: String) = browse.invalidatePlaylist(playlistId)

            override fun refreshPlaylist(playlistId: String) = browse.refreshPlaylist(playlistId, scope)

            override fun clearCurrentStack() = browse.clearCurrentStack()

            override fun currentlyOpenPlaylistId(): String? =
                (browse.detailFor(browse.navigator.currentDetailRoute) as? Detail.Playlist)?.page?.playlist?.id
                    ?: (browse.navigator.currentDetailRoute as? DesktopBrowseRoute.Playlist)?.id
        })
    }
    val partyState by playTogether.state.collectAsState()
    val guestInParty = partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED
    val accountState by services.account.state.collectAsState()
    val browseAccountScope = services.currentBrowseAccountScope()
    val homeSnapshot by services.homeStore.snapshot.collectAsState()
    val remoteLibraryState by services.libraryRepository.state.collectAsState()
    val searchState by services.searchRepository.state.collectAsState()
    val podcastLibrary by services.podcastRepository.library.collectAsState()
    val localTracks by services.library.tracksFlow.collectAsState()
    val stemQueueState by services.stems.queueState.collectAsState()
    val stemReadyTrackIds by services.stems.readyTrackIds.collectAsState()
    val downloadSnapshots by downloadServices.downloads.collectAsState()
    val downloadedTrackIds = remember(downloadSnapshots) {
        downloadSnapshots.asSequence()
            .filter { snapshot ->
                snapshot.status == moe.rukamori.archivetune.downloads.DownloadStatus.COMPLETED &&
                    snapshot.mediaId?.let(downloadServices::completedFileFor) != null
            }
            .mapNotNull { it.mediaId }
            .toSet()
    }
    val songAvailability = remember(downloadedTrackIds, stemReadyTrackIds) {
        DesktopSongAvailability(
            downloadedIds = downloadedTrackIds,
            stemReadyIds = stemReadyTrackIds,
        )
    }
    val onlinePlaylists = remoteLibraryState.playlists
    var libraryLoading by remember { mutableStateOf(false) }
    var libraryError by remember { mutableStateOf<String?>(null) }
    var showSpotifyImport by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var createPlaylistSongs by remember { mutableStateOf<List<SongItem>>(emptyList()) }
    var playlistPickerSession by remember { mutableStateOf<AddToPlaylistPickerSession?>(null) }
    var downloadBatchNotice by remember { mutableStateOf<String?>(null) }
    var statisticsRange by remember { mutableStateOf(DesktopStatisticsRange.DAYS_7) }
    suspend fun rescanLibrary() {
        if (libraryLoading) return
        libraryLoading = true
        libraryError = null
        try {
            services.library.rescan()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            libraryError = failure.message ?: "Library scan failed"
        } finally {
            libraryLoading = false
        }
    }
    LaunchedEffect(browse.navigator.revision) {
        browse.syncToCurrentPage(scope)
    }
    LaunchedEffect(state.destination) {
        if (state.destination != moe.rukamori.archivetune.desktop.state.DesktopDestination.DOWNLOADS) {
            downloadBatchNotice = null
        }
        if (state.destination != moe.rukamori.archivetune.desktop.state.DesktopDestination.LIBRARY) return@LaunchedEffect
        services.libraryRepository.activate()
    }
    var lastBrowseAccountScope by remember { mutableStateOf(browseAccountScope) }
    LaunchedEffect(browseAccountScope) {
        if (lastBrowseAccountScope != browseAccountScope) {
            lastBrowseAccountScope = browseAccountScope
            browse.clearAll()
        }
    }
    LaunchedEffect(state.searchQuery, state.destination) {
        if (state.destination != moe.rukamori.archivetune.desktop.state.DesktopDestination.SEARCH) return@LaunchedEffect
        if (state.searchQuery.isNotBlank()) delay(250)
        services.searchRepository.activate(state.searchQuery)
    }
    var pendingUpNextJob by remember { mutableStateOf<Job?>(null) }
    fun playLocal(track: LocalTrack) {
        if (partyState.mode != PartyMode.NONE) return
        pendingUpNextJob?.cancel()
        scope.launch {
            val queue = localTracks.map(::toPlaybackItem)
            services.playback.replaceQueue(
                queue,
                localTracks.indexOf(track).coerceAtLeast(0),
                title = "Local library",
            )
        }
    }
    fun playEpisode(episode: EpisodeItem) {
        if (guestInParty && !partyState.canChangeSong) return
        pendingUpNextJob?.cancel()
        scope.launch {
            playTogether.playQueue(listOf(toPlaybackItem(episode)), title = episode.podcast?.name ?: "Podcast")
        }
    }
    fun open(item: YTItem) {
        when (item) {
            is SongItem -> {
                val local = localTracks.firstOrNull { it.id == item.id }
                if (local != null) {
                    playLocal(local)
                    return
                }
                if (guestInParty && !partyState.canChangeSong) return
                pendingUpNextJob?.cancel()
                pendingUpNextJob = scope.launch {
                    browse.failure = null
                    val resolution = DesktopUpNextQueueResolver(
                        fetchUpNext = services::upNext,
                        learnAlbum = services.albumIndex::learn,
                        lookupAlbum = services.albumIndex::albumFor,
                        diagnostics = object : DesktopUpNextDiagnostics {
                            override fun info(message: String) = logger.info(message)
                            override fun warning(message: String) = logger.warning(message)
                        },
                    ).resolve(item)
                    ensureActive()
                    resolution.failureMessage?.let { browse.failure = it }
                    playTogether.playQueue(
                        items = resolution.selection.items,
                        startIndex = resolution.selection.startIndex,
                        title = resolution.selection.title,
                    )
                }
            }
            is AlbumItem -> browse.openAlbum(item.browseId, scope)
            is ArtistItem -> browse.openArtist(item.id, scope)
            is PlaylistItem -> browse.openPlaylist(item.id, scope)
            is PodcastItem -> browse.openPodcast(item.browseId, scope)
            is EpisodeItem -> playEpisode(item)
        }
    }
    fun playPodcastEpisodes(episodes: List<EpisodeItem>, requestedId: String, title: String) {
        if (episodes.isEmpty() || (guestInParty && !partyState.canChangeSong)) return
        val startIndex = requestedEpisodeQueueIndex(episodes.map(EpisodeItem::id), requestedId) ?: return
        pendingUpNextJob?.cancel()
        scope.launch { playTogether.playQueue(episodes.map(::toPlaybackItem), startIndex, title = title) }
    }
    fun openBrowseItem(item: YTItem) {
        when (item) {
            is AlbumItem -> browse.openAlbum(item.browseId, scope)
            is ArtistItem -> browse.openArtist(item.id, scope)
            is PlaylistItem -> browse.openPlaylist(item.id, scope)
            is PodcastItem -> browse.openPodcast(item.browseId, scope)
            is EpisodeItem -> playEpisode(item)
            is SongItem -> Unit
        }
    }
    fun playQueue(songs: List<SongItem>, startIndex: Int, title: String) {
        if (songs.isEmpty() || (guestInParty && !partyState.canChangeSong)) return
        pendingUpNextJob?.cancel()
        scope.launch {
            playTogether.playQueue(
                songs.map { toPlaybackItem(it, services.albumIndex) },
                startIndex.coerceIn(0, songs.lastIndex),
                title = title,
            )
        }
    }
    fun downloadSong(song: SongItem) {
        scope.launch {
            downloadServices.enqueue(song)
                .onSuccess {
                    downloadBatchNotice = null
                    state.navigate(moe.rukamori.archivetune.desktop.state.DesktopDestination.DOWNLOADS)
                }
                .onFailure { browse.failure = it.message ?: "Could not resolve a stream for download" }
        }
    }
    fun downloadSongs(songs: List<SongItem>) {
        scope.launch {
            val outcome = downloadServices.enqueueAll(songs).toUiOutcome()
            if (outcome.navigateToDownloads) {
                downloadBatchNotice = outcome.message
                browse.failure = null
                state.navigate(moe.rukamori.archivetune.desktop.state.DesktopDestination.DOWNLOADS)
            } else if (outcome.message != null) {
                browse.failure = outcome.message
            }
        }
    }
    fun playNextSong(song: SongItem) {
        scope.launch {
            if (!playTogether.playNext(listOf(toPlaybackItem(song, services.albumIndex))) && guestInParty) {
                browse.failure = if (partyState.canEditQueue) "Could not add this song next in the shared queue." else "The party owner disabled queue editing for you."
            }
        }
    }
    fun enqueueSong(song: SongItem) {
        scope.launch {
            if (!playTogether.addToQueue(listOf(toPlaybackItem(song, services.albumIndex))) && guestInParty) {
                browse.failure = if (partyState.canEditQueue) "Could not add this song to the shared queue." else "The party owner disabled queue editing for you."
            }
        }
    }
    fun playNextLocal(track: LocalTrack) {
        if (partyState.mode != PartyMode.NONE) return
        scope.launch { services.playback.playNext(listOf(toPlaybackItem(track))) }
    }
    fun enqueueLocal(track: LocalTrack) {
        if (partyState.mode != PartyMode.NONE) return
        scope.launch { services.playback.enqueue(listOf(toPlaybackItem(track))) }
    }
    fun isLiked(song: SongItem) = homeSnapshot.likedSongs.any { it.id == song.id }
    fun setLiked(song: SongItem, liked: Boolean) {
        scope.launch {
            services.backend.setSongLiked(song.id, liked)
                .onSuccess { services.homeStore.setSongLiked(song, liked) }
                .onFailure { browse.failure = it.message ?: "Could not update like" }
        }
    }
    fun choosePlaylist(song: SongItem) {
        playlistPickerSession = AddToPlaylistPickerSession(song)
        scope.launch {
            services.libraryRepository.refresh()
        }
    }
    fun createStems(songs: List<SongItem>) {
        services.stems.enqueueAll(songs.map { toPlaybackItem(it, services.albumIndex) })
    }
    fun choosePlaylist(songs: List<SongItem>) {
        val first = songs.firstOrNull() ?: return
        playlistPickerSession = AddToPlaylistPickerSession(first, songs)
        scope.launch { services.libraryRepository.refresh() }
    }
    fun createPlaylist(song: SongItem? = null) {
        playlistPickerSession = null
        createPlaylistSongs = song?.let(::listOf).orEmpty()
        showCreatePlaylist = true
    }
    fun createPlaylist(songs: List<SongItem>) {
        playlistPickerSession = null
        createPlaylistSongs = songs
        showCreatePlaylist = true
    }
    val currentDetailRoute = browse.navigator.currentDetailRoute
    val renderedPage = DesktopRenderedPage(
        destination = state.destination,
        detailRoute = currentDetailRoute,
        detail = browse.detailFor(currentDetailRoute),
    )
    CompositionLocalProvider(LocalDesktopSongAvailability provides songAvailability) {
        AnimatedContent(
            targetState = renderedPage,
            transitionSpec = {
                val directionSign = if (browse.navigator.lastDirection == DesktopNavigationDirection.BACK) -1 else 1
                val enter = fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { directionSign * (it / 18) }
                val exit = fadeOut(tween(160, easing = FastOutSlowInEasing)) +
                    slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { -directionSign * (it / 24) }
                (enter togetherWith exit).using(SizeTransform(clip = false))
            },
            contentKey = { it.destination to it.detailRoute },
            label = "desktop-page-transition",
            modifier = modifier.fillMaxSize(),
        ) { rendered ->
            val page = rendered.detail
            when {
        page == null && rendered.detailRoute != null -> Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            if (browse.failure != null && !browse.loading) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp),
                ) {
                    Text(
                        browse.failure ?: "Could not load this page",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = { browse.retryCurrentRoute(scope) }) {
                        Text("Retry")
                    }
                }
            } else {
                CircularProgressIndicator()
            }
        }
        page == null -> when (rendered.destination) {
            moe.rukamori.archivetune.desktop.state.DesktopDestination.SEARCH -> SearchResults(
                query = state.searchQuery,
                items = searchState.items,
                localItems = localSearchMatches(state.searchQuery, localTracks),
                history = searchState.history,
                loading = searchState.isInitialLoading,
                refreshing = searchState.isRefreshing,
                error = searchState.error,
                onRetry = { scope.launch { services.searchRepository.retry() } },
                onHistorySelected = state.setSearchQuery,
                onHistoryRemoved = services.searchRepository::removeHistory,
                onHistoryCleared = services.searchRepository::clearHistory,
                open = ::open,
                download = ::downloadSong,
                onPlayNext = ::playNextSong,
                onAddToQueue = ::enqueueSong,
                onAddToPlaylist = ::choosePlaylist,
                onSetLiked = ::setLiked,
                isLiked = ::isLiked,
                openLocal = ::playLocal,
                onPlayNextLocal = ::playNextLocal,
                onAddToQueueLocal = ::enqueueLocal,
                searchPodcasts = services.podcastRepository::search,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.DOWNLOADS -> DesktopDownloadsSurface(
                downloadServices,
                { path, item -> if (partyState.mode == PartyMode.NONE) scope.launch { services.playback.replaceQueue(listOf(toPlaybackItem(item, path, services.albumIndex)), title = "Downloads") } },
                { path, item -> if (partyState.mode == PartyMode.NONE) scope.launch { services.playback.playNext(listOf(toPlaybackItem(item, path, services.albumIndex))) } },
                { path, item -> if (partyState.mode == PartyMode.NONE) scope.launch { services.playback.enqueue(listOf(toPlaybackItem(item, path, services.albumIndex))) } },
                notice = downloadBatchNotice,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.FRIENDS -> DesktopFriendsSurface(
                social = social,
                playTogether = playTogether,
                onOpenChat = onOpenChat,
                onOpenDevices = onOpenDevices,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.LIBRARY -> LocalLibrary(
                tracks = localTracks,
                onlinePlaylists = onlinePlaylists,
                folders = services.library.folders,
                savedPodcasts = podcastLibrary.podcasts,
                savedEpisodes = podcastLibrary.episodes,
                loading = libraryLoading || remoteLibraryState.isInitialLoading || browse.loading,
                error = browse.failure ?: libraryError ?: remoteLibraryState.error,
                onAddFolder = { scope.launch { chooseLibraryFolder()?.let { services.library.setFolders(services.library.folders + it); rescanLibrary() } } },
                onRescan = { scope.launch { rescanLibrary() } },
                spotifyImportEnabled = accountState is DesktopAccountState.SignedIn,
                onImportSpotify = { showSpotifyImport = true },
                onCreatePlaylist = { createPlaylist() },
                onOpenPlaylist = ::open,
                onOpenPodcast = { browse.openPodcast(it.browseId, scope) },
                onRefreshPodcastLibrary = { scope.launch {
                    services.podcastRepository.refreshLibrary().onFailure { browse.failure = it.message ?: "Could not refresh podcast library" }
                } },
                onPlayEpisode = ::playEpisode,
                onPlay = ::playLocal,
                onPlayNext = ::playNextLocal,
                onAddToQueue = ::enqueueLocal,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.HOME -> DesktopHomeSurface(
                services,
                onOpenItem = ::open,
                onDownload = ::downloadSong,
                onPlayNext = ::playNextSong,
                onAddToQueue = ::enqueueSong,
                onAddToPlaylist = ::choosePlaylist,
                onSetLiked = ::setLiked,
                onOpenWrapped = onOpenWrapped,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.EXPLORE -> DesktopExploreSurface(
                services,
                onOpenItem = ::openBrowseItem,
                onPlayQueue = ::playQueue,
                onDownload = ::downloadSong,
                onPlayNext = ::playNextSong,
                onAddToQueue = ::enqueueSong,
                onAddToPlaylist = ::choosePlaylist,
                onSetLiked = ::setLiked,
                isLiked = ::isLiked,
                modifier = modifier,
            )
            moe.rukamori.archivetune.desktop.state.DesktopDestination.STATISTICS -> {
                val statisticsRevision by services.statistics.revision.collectAsState()
                val presentation = remember(statisticsRevision, statisticsRange) {
                    services.statistics.presentation(statisticsRange)
                }
                fun playStatisticsSong(id: String) {
                    val local = localTracks.firstOrNull { it.id == id }
                    if (local != null) {
                        playLocal(local)
                    } else {
                        presentation.songsById[id]?.toSongItem()?.let(::open)
                    }
                }
                val wrappedBannerReport = remember(statisticsRevision) {
                    val period = services.statistics.defaultWrappedPeriod()
                    services.statistics.wrappedPresentation(period).report
                }
                DesktopStatisticsSurface(
                    model = presentation.model,
                    selectedRange = statisticsRange,
                    onRangeSelected = { statisticsRange = it },
                    onPlaySong = ::playStatisticsSong,
                    onOpenSong = ::playStatisticsSong,
                    onOpenArtist = { id ->
                        presentation.artistTargets[id]?.let { browse.openArtist(it, scope) }
                    },
                    onOpenAlbum = { id ->
                        presentation.albumTargets[id]?.let { browse.openAlbum(it, scope) }
                    },
                    wrappedBanner = {
                        DesktopWrappedBannerCard(
                            periodLabel = wrappedBannerReport.period.displayLabel,
                            totalMinutes = wrappedBannerReport.totalMinutes,
                            topArtistName = wrappedBannerReport.topArtist?.title,
                            onOpenWrapped = onOpenWrapped,
                        )
                    },
                    modifier = modifier,
                )
            }
            moe.rukamori.archivetune.desktop.state.DesktopDestination.SETTINGS -> FoundationDestinationContent(
                state.copy(destination = rendered.destination),
                paths,
                logger,
                services.account,
                settingsStore = services.settingsStore,
                playback = services.playback,
                playbackModesEnabled = partyState.mode != PartyMode.GUEST,
                shuffleModeEnabled = partyState.mode == PartyMode.NONE,
                audioEffects = services.playback.audioEffects,
                audioOutput = services.playback,
                downloads = downloadServices,
                paxsenixApiKeyConfigured = services::hasPaxsenixApiKey,
                onPaxsenixApiKeyChanged = services::updatePaxsenixApiKey,
                cachedLyricsCount = services::cachedLyricsCount,
                onClearLyricsCache = services::clearLyricsCache,
                lyricsTranslationApiKeyConfigured = services.lyricsTranslationService::hasApiKey,
                onLyricsTranslationApiKeyChanged = services.lyricsTranslationService::setApiKey,
                lastFmStateFlow = services.lastFm.state,
                onLastFmCredentialsChanged = services.lastFm::saveCredentials,
                onLastFmStartAuthorization = services.lastFm::startAuthorization,
                onLastFmFinishAuthorization = services.lastFm::finishAuthorization,
                onLastFmDisconnect = services.lastFm::disconnect,
                onLastFmScrobblingChanged = services.lastFm::setScrobblingEnabled,
                onLastFmNowPlayingChanged = services.lastFm::setNowPlayingEnabled,
                libraryFolders = services.library.folders,
                libraryTrackCount = localTracks.size,
                libraryScanning = libraryLoading,
                libraryScanError = libraryError,
                onLibraryFoldersChanged = { folders ->
                    services.library.setFolders(folders)
                    scope.launch { rescanLibrary() }
                },
                onLibraryRescan = { scope.launch { rescanLibrary() } },
                onKeybindsChanged = services::refreshKeybindings,
                onKeybindCaptureChanged = services::setKeybindCaptureActive,
                onStatisticsPreferenceChanged = services::refreshStatisticsEligibility,
                onBeatVisualPreferencesChanged = onBeatVisualPreferencesChanged,
                keybindPressedKeys = services.keybindPressedKeys,
                keybindStatus = services.keybindStatus,
                updateStateFlow = updateStateFlow,
                onCheckForUpdates = onCheckForUpdates,
                modifier = modifier,
            )
        }
        page is Detail.Playlist -> PlaylistDetailPage(
            page.page,
            suggestionsRepository = services.playlistSuggestions,
            onRefreshPlaylist = { browse.refreshPlaylist(it, scope) },
            error = browse.failure,
            onPlay = { songs, index, title -> playQueue(songs, index, title) },
            onDownload = ::downloadSong,
            onDownloadAll = ::downloadSongs,
            onCreateStems = ::createStems,
            stemQueueState = stemQueueState,
            onPlayNext = ::playNextSong,
            onAddToQueue = ::enqueueSong,
            onAddToPlaylist = ::choosePlaylist,
            onSetLiked = ::setLiked,
            isLiked = ::isLiked,
            onRemoveFromPlaylist = { song ->
                browse.failure = null
                scope.launch {
                    playlistMutations.removeSongFromPlaylist(page.page.playlist.id, song)
                        .onFailure { browse.failure = it.message ?: "Could not remove song from playlist" }
                }
            },
            onRenamePlaylist = { name ->
                val original = page.page.playlist
                browse.failure = null
                scope.launch {
                    playlistMutations.renamePlaylist(original, name)
                        .onFailure { browse.failure = it.message ?: "Could not rename playlist" }
                }
            },
            onDeletePlaylist = {
                val original = page.page.playlist
                browse.failure = null
                scope.launch {
                    playlistMutations.deletePlaylist(original.id)
                        .onFailure { browse.failure = it.message ?: "Could not delete playlist" }
                }
            },
            onExportCsv = {
                browse.failure = null
                scope.launch {
                    if (page.page.songs.isEmpty()) {
                        browse.failure = "Playlist has no songs"
                        return@launch
                    }
                    val destination = choosePlaylistCsvFile(page.page.playlist.title) ?: return@launch
                    try {
                        withContext(Dispatchers.IO) {
                            val csv = PlaylistCsvExporter.encode(PlaylistCsvExporter.records(page.page.songs, localTracks))
                            java.nio.file.Files.write(destination, csv)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        browse.failure = failure.message ?: "Could not export playlist CSV"
                    }
                }
            },
            modifier = modifier,
        )
        page is Detail.ArtistItems -> ArtistItemsDetailPage(
            detail = page,
            onOpen = ::open,
            onDownload = ::downloadSong,
            onPlayNext = ::playNextSong,
            onAddToQueue = ::enqueueSong,
            onAddToPlaylist = ::choosePlaylist,
            onSetLiked = ::setLiked,
            isLiked = ::isLiked,
            loadMore = services.browseRepository::artistItemsContinuation,
            modifier = modifier,
        )
        page is Detail.Podcast -> PodcastDetailPage(
            page = page.page,
            isSaved = services.podcastRepository.isPodcastSaved(page.page.podcast.browseId),
            isEpisodeSaved = services.podcastRepository::isEpisodeSaved,
            onTogglePodcastSaved = { saved -> scope.launch {
                services.podcastRepository.setPodcastSaved(page.page.podcast, saved)
                    .onSuccess { browse.invalidatePodcast(page.page.podcast.browseId) }
                    .onFailure { browse.failure = it.message ?: "Could not update podcast library" }
            } },
            onToggleEpisodeSaved = { episode, saved -> scope.launch {
                services.podcastRepository.setEpisodeSaved(episode, saved)
                    .onFailure { browse.failure = it.message ?: "Could not update episode library" }
            } },
            onPlayEpisodes = ::playPodcastEpisodes,
            loadMore = services.podcastRepository::continuation,
            modifier = modifier,
        )
        else -> DetailPage(
            page,
            browse.loading,
            browse.failure,
            onOpen = ::open,
            onOpenArtistItems = { endpoint ->
                if (page is Detail.Artist) browse.openArtistItems(endpoint, page.page, scope)
            },
            onPlay = { songs, title, index -> playQueue(songs, index, title) },
            onDownload = ::downloadSong,
            onDownloadAll = ::downloadSongs,
            onCreateStems = ::createStems,
            stemQueueState = stemQueueState,
            onPlayNext = ::playNextSong,
            onAddToQueue = ::enqueueSong,
            onAddToPlaylist = ::choosePlaylist,
            onAddAlbumToPlaylist = { songs -> choosePlaylist(songs) },
            onSetLiked = ::setLiked,
            isLiked = ::isLiked,
            isArtistSubscribed = { artist -> homeSnapshot.subscribedArtists.any { it.id == artist.id || (it.channelId != null && it.channelId == artist.channelId) } },
            onSetArtistSubscribed = { artist, subscribed ->
                scope.launch {
                    val channelId = artist.channelId ?: artist.id
                    services.backend.setArtistSubscribed(channelId, subscribed)
                        .onSuccess { services.homeStore.setArtistSubscribed(artist, subscribed) }
                        .onFailure { browse.failure = it.message ?: "Could not update artist subscription" }
                }
            },
            modifier = modifier,
        )
        }
    }
    }

    if (showSpotifyImport) {
        SpotifyPlaylistImportDialog(
            services = services,
            onDismiss = { showSpotifyImport = false },
            onImported = { result ->
                showSpotifyImport = false
                libraryError = result.warning
                scope.launch {
                    services.libraryRepository.activate(forceRefresh = true)
                    if (services.libraryRepository.state.value.error != null) {
                        libraryError = "Playlist imported, but the library could not be refreshed."
                    }
                }
            },
        )
    }

    playlistPickerSession?.let { session ->
        val editablePlaylists = onlinePlaylists.filter { it.isEditable }
        AddToPlaylistDialog(
            songs = session.songs,
            playlists = editablePlaylists,
            refreshing = remoteLibraryState.isInitialLoading || remoteLibraryState.isRefreshing,
            refreshError = remoteLibraryState.error,
            adding = session.adding,
            addError = session.addError,
            onDismiss = { playlistPickerSession = null },
            onRetry = { scope.launch { services.libraryRepository.refresh() } },
            onCreate = { createPlaylist(session.songs) },
            onAdd = { playlist ->
                browse.failure = null
                playlistPickerSession = session.beginAdd()
                scope.launch {
                    val result = playlistMutations.addSongsToPlaylist(playlist.id, session.songs) {
                        val current = playlistPickerSession
                        current != null && current.adding && current.song.id == session.song.id
                    }
                    val current = playlistPickerSession
                    if (current?.song?.id != session.song.id || !current.adding) return@launch
                    if (result.isSuccess) {
                        playlistPickerSession = null
                    } else {
                        playlistPickerSession = current.finishAdd(result)
                        result.onFailure { browse.failure = it.message ?: "Could not add songs to playlist" }
                    }
                }
            },
        )
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            songs = createPlaylistSongs,
            onDismiss = { showCreatePlaylist = false; createPlaylistSongs = emptyList() },
            onCreate = { name ->
                val songs = createPlaylistSongs
                showCreatePlaylist = false
                createPlaylistSongs = emptyList()
                scope.launch {
                    playlistMutations.createPlaylist(name, songs)
                        .onFailure { browse.failure = it.message ?: "Could not create playlist" }
                }
            },
        )
    }
}

internal typealias LocalLibraryFilterResult = LibraryFilterResult<PlaylistItem, LocalTrack>

internal fun filterLocalLibrary(
    playlists: List<PlaylistItem>,
    tracks: List<LocalTrack>,
    query: String,
): LocalLibraryFilterResult = filterLibraryContent(
    playlists = playlists,
    tracks = tracks,
    query = query,
    playlistTitle = PlaylistItem::title,
    playlistAuthor = { it.author?.name },
    trackTitle = LocalTrack::title,
    trackArtist = LocalTrack::artist,
    trackAlbum = LocalTrack::album,
)

@Composable private fun LocalLibrary(tracks: List<LocalTrack>, onlinePlaylists: List<PlaylistItem>, folders: List<java.nio.file.Path>, savedPodcasts: List<PodcastItem>, savedEpisodes: List<EpisodeItem>, loading: Boolean, error: String?, onAddFolder: () -> Unit, onRescan: () -> Unit, spotifyImportEnabled: Boolean, onImportSpotify: () -> Unit, onCreatePlaylist: () -> Unit, onOpenPlaylist: (PlaylistItem) -> Unit, onOpenPodcast: (PodcastItem) -> Unit, onRefreshPodcastLibrary: () -> Unit, onPlayEpisode: (EpisodeItem) -> Unit, onPlay: (LocalTrack) -> Unit, onPlayNext: (LocalTrack) -> Unit, onAddToQueue: (LocalTrack) -> Unit, modifier: Modifier) {
    val listState = rememberPersistedLazyListState("library")
    var filterQuery by remember { mutableStateOf("") }
    var songSort by remember { mutableStateOf(DesktopSongSort.ORIGINAL) }
    val filtered = remember(onlinePlaylists, tracks, filterQuery) {
        filterLocalLibrary(onlinePlaylists, tracks, filterQuery)
    }
    val filteredPodcasts = remember(savedPodcasts, filterQuery) {
        savedPodcasts.filter { filterQuery.isBlank() || it.title.contains(filterQuery, ignoreCase = true) || it.author?.name?.contains(filterQuery, ignoreCase = true) == true }
    }
    val filteredEpisodes = remember(savedEpisodes, filterQuery) {
        savedEpisodes.filter { filterQuery.isBlank() || it.title.contains(filterQuery, ignoreCase = true) || it.podcast?.name?.contains(filterQuery, ignoreCase = true) == true }
    }
    val sortedTracks = remember(filtered.tracks, songSort) { sortLocalTracks(filtered.tracks, songSort) }
    val filtering = filterQuery.isNotBlank()
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                label = { Text("Filter library") },
                placeholder = { Text("Podcasts, playlists, artists, albums, tracks") },
            )
        }
        if (filtering && filtered.playlists.isEmpty() && filtered.tracks.isEmpty() && filteredPodcasts.isEmpty() && filteredEpisodes.isEmpty()) {
            item {
                Text(
                    "No library items match “${filterQuery.trim()}”.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Saved podcasts • ${filteredPodcasts.size}", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onRefreshPodcastLibrary) { Text("Refresh") }
            }
        }
        if (filteredPodcasts.isEmpty()) {
            item { Text(if (filtering) "No saved podcasts match this filter." else "Save podcasts to find them here.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(filteredPodcasts, key = { "saved-podcast:${it.browseId}" }) { podcast ->
                ResultCard(podcast, { onOpenPodcast(podcast) })
            }
        }
        if (savedEpisodes.isNotEmpty()) {
            item { Text("Saved podcast episodes • ${filteredEpisodes.size}", style = MaterialTheme.typography.headlineSmall) }
            items(filteredEpisodes, key = { "saved-episode:${it.id}" }) { episode ->
                ResultCard(episode, { onPlayEpisode(episode) })
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (filtering) "YouTube Music playlists • ${filtered.playlists.size} of ${onlinePlaylists.size}" else "YouTube Music playlists",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = onCreatePlaylist, enabled = spotifyImportEnabled) { Text("Create playlist") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onImportSpotify, enabled = spotifyImportEnabled) { Text("Import Spotify") }
            }
        }
        if (onlinePlaylists.isEmpty()) {
            item { Text("No signed-in playlists found.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else if (filtered.playlists.isEmpty()) {
            item { Text("No playlists match this filter.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(filtered.playlists, key = { it.id }) { playlist -> ResultCard(playlist, { onOpenPlaylist(playlist) }) }
        }
        item {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Local library", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        when {
                            folders.isEmpty() -> "Choose a music folder to begin."
                            filtering -> "${filtered.tracks.size} of ${tracks.size} tracks from ${folders.size} folder${if (folders.size == 1) "" else "s"}"
                            else -> "${tracks.size} tracks from ${folders.size} folder${if (folders.size == 1) "" else "s"}"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                androidx.compose.material3.Button(onClick = onAddFolder, enabled = !loading) { Text("Add folder") }
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.OutlinedButton(onClick = onRescan, enabled = folders.isNotEmpty() && !loading) { Text("Rescan") }
                Spacer(Modifier.width(8.dp))
                SongSortMenu(songSort, { songSort = it })
            }
        }
        item {
            AnimatedVisibility(
                visible = loading,
                enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
                label = "library-loading",
            ) { Loading() }
        }
        error?.let { message -> item { Error(message) } }
        if (tracks.isNotEmpty() && filtered.tracks.isEmpty() && filtering) {
            item { Text("No local tracks match this filter.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(sortedTracks, key = { it.id }) { track ->
            LocalTrackCard(track, { onPlay(track) }, { onPlayNext(track) }, { onAddToQueue(track) })
        }
    }
}

@Composable
private fun SongSortMenu(
    selected: DesktopSongSort,
    onSelected: (DesktopSongSort) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("Sort: ${selected.label}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DesktopSongSort.entries.forEach { sort ->
                DropdownMenuItem(
                    text = { Text(sort.label) },
                    onClick = {
                        open = false
                        onSelected(sort)
                    },
                )
            }
        }
    }
}

@Composable
private fun StemQueueSummary(state: DesktopStemQueueState) {
    val activeCount = state.pending + if (state.activeTrackId != null) 1 else 0
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.active) {
            Text(
                buildString {
                    append("Stem queue · ").append(activeCount).append(" remaining")
                    state.activeTitle?.let { append(" · Creating ").append(it) }
                    if (state.completed > 0) append(" · ").append(state.completed).append(" ready")
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.failed > 0) {
            Text(
                "${state.failed} stem job${if (state.failed == 1) "" else "s"} failed${state.lastError?.let { ": $it" }.orEmpty()}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun LocalTrackCard(
    track: LocalTrack,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onPlay)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(54.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.MusicNote, "Track artwork unavailable") }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(track.artist, track.album?.takeIf(String::isNotBlank), track.durationMs?.let(::format)).joinToString(" • "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DesktopSongStatusBadges(track.id, Modifier.padding(top = 3.dp))
            }
            SongQueueMenu(onPlayNext = onPlayNext, onAddToQueue = onAddToQueue)
            Icon(Icons.Rounded.PlayArrow, "Play ${track.title}")
        }
    }
}

@Composable
private fun AddToPlaylistDialog(
    songs: List<SongItem>,
    playlists: List<PlaylistItem>,
    refreshing: Boolean,
    refreshError: String?,
    adding: Boolean,
    addError: String?,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onCreate: () -> Unit,
    onAdd: (PlaylistItem) -> Unit,
) {
    val presentation = addToPlaylistPickerPresentation(playlists.size, refreshing, refreshError)
    AlertDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        title = { Text("Add to playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (songs.size == 1) songs.first().title else "${songs.size} songs",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (presentation.showInitialLoading) Loading()
                presentation.refreshError?.let { message ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = onRetry, enabled = !refreshing && !adding) { Text("Retry") }
                    }
                }
                addError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (presentation.showEmptyState) {
                    Text("No editable playlists found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (playlists.isNotEmpty()) {
                    if (refreshing) {
                        Text("Refreshing playlists…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(playlists, key = { it.id }) { playlist ->
                            TextButton(onClick = { onAdd(playlist) }, enabled = !adding, modifier = Modifier.fillMaxWidth()) {
                                Text(playlist.title, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
                if (adding) Loading()
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !adding) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = onCreate, enabled = !adding) { Text("New playlist") } },
    )
}

@Composable
private fun CreatePlaylistDialog(
    songs: List<SongItem>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember(songs.firstOrNull()?.id, songs.size) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Playlist name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (songs.isNotEmpty()) {
                    Text(
                        if (songs.size == 1) "${songs.first().title} will be added to the new playlist."
                        else "${songs.size} songs will be added to the new playlist.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) { Text("Create") }
        },
    )
}

@Composable
private fun SpotifyPlaylistImportDialog(
    services: DesktopMusicServices,
    onDismiss: () -> Unit,
    onImported: (moe.rukamori.archivetune.spotify.SpotifyPlaylistImportResult) -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!importing) onDismiss() },
        title = { Text("Import Spotify playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Paste a public Spotify playlist link. ArchiveTune will match the songs on YouTube Music and copy the playlist name and image.")
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it; error = null },
                    enabled = !importing,
                    singleLine = true,
                    label = { Text("Spotify playlist link") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (importing) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(progress ?: "Importing…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !importing) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                enabled = !importing && link.isNotBlank(),
                onClick = {
                    importing = true
                    error = null
                    scope.launch {
                        services.importSpotifyPlaylist(link) { update -> progress = update.message }
                            .onSuccess(onImported)
                            .onFailure { failure ->
                                error = failure.message ?: "Spotify playlist import failed"
                                importing = false
                            }
                    }
                },
            ) { Text(if (importing) "Importing…" else "Import") }
        },
    )
}

private suspend fun chooseLibraryFolder(): java.nio.file.Path? = withContext(Dispatchers.IO) {
    var selected: java.io.File? = null
    javax.swing.SwingUtilities.invokeAndWait {
        javax.swing.JFileChooser().apply {
            dialogTitle = "Select a music folder"
            fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
            if (showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) selected = selectedFile
        }
    }
    selected?.toPath()
}

private suspend fun choosePlaylistCsvFile(playlistName: String): java.nio.file.Path? = withContext(Dispatchers.IO) {
    var selected: java.io.File? = null
    javax.swing.SwingUtilities.invokeAndWait {
        javax.swing.JFileChooser().apply {
            dialogTitle = "Export playlist as CSV"
            fileSelectionMode = javax.swing.JFileChooser.FILES_ONLY
            isAcceptAllFileFilterUsed = false
            fileFilter = javax.swing.filechooser.FileNameExtensionFilter("CSV files", "csv")
            selectedFile = java.io.File(PlaylistCsvExporter.suggestedFileName(playlistName))
            if (showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) selected = selectedFile
        }
    }
    selected?.toPath()?.let { chosen ->
        if (chosen.fileName.toString().substringAfterLast('.', "").equals("csv", ignoreCase = true)) chosen
        else chosen.resolveSibling("${chosen.fileName}.csv")
    }
}

internal fun localSearchMatches(
    query: String,
    tracks: List<LocalTrack>,
    maxResults: Int = 20,
): List<LocalTrack> {
    if (query.isBlank() || maxResults <= 0) return emptyList()
    return filterLibraryContent(
        playlists = emptyList<PlaylistItem>(),
        tracks = tracks,
        query = query,
        playlistTitle = { "" },
        playlistAuthor = { null },
        trackTitle = LocalTrack::title,
        trackArtist = LocalTrack::artist,
        trackAlbum = LocalTrack::album,
    ).tracks.take(maxResults)
}

internal typealias DesktopSongSort = PlaylistSongSort

internal fun sortSongs(songs: List<SongItem>, sort: DesktopSongSort): List<SongItem> = sortBySongSort(
    items = songs,
    sort = sort,
    title = SongItem::title,
    firstArtist = { it.artists.firstOrNull()?.name.orEmpty() },
    album = { it.album?.name.orEmpty() },
    duration = { it.duration?.toLong() },
)

internal fun sortLocalTracks(tracks: List<LocalTrack>, sort: DesktopSongSort): List<LocalTrack> = sortBySongSort(
    items = tracks,
    sort = sort,
    title = LocalTrack::title,
    firstArtist = LocalTrack::artist,
    album = { it.album.orEmpty() },
    duration = LocalTrack::durationMs,
)

internal fun requestedSongQueueIndex(
    songIds: List<String>,
    requestedVideoId: String,
): Int? = requestedQueueItemIndex(songIds, requestedVideoId)

internal fun requestedEpisodeQueueIndex(
    episodeIds: List<String>,
    requestedEpisodeId: String,
): Int? = requestedQueueItemIndex(episodeIds, requestedEpisodeId)

@Composable
private fun SearchResults(
    query: String,
    items: List<YTItem>,
    localItems: List<LocalTrack>,
    history: List<String>,
    loading: Boolean,
    refreshing: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onHistorySelected: (String) -> Unit,
    onHistoryRemoved: (String) -> Unit,
    onHistoryCleared: () -> Unit,
    open: (YTItem) -> Unit,
    download: (SongItem) -> Unit,
    onPlayNext: (SongItem) -> Unit,
    onAddToQueue: (SongItem) -> Unit,
    onAddToPlaylist: (SongItem) -> Unit,
    onSetLiked: (SongItem, Boolean) -> Unit,
    isLiked: (SongItem) -> Boolean,
    openLocal: (LocalTrack) -> Unit,
    onPlayNextLocal: (LocalTrack) -> Unit,
    onAddToQueueLocal: (LocalTrack) -> Unit,
    searchPodcasts: suspend (String) -> Result<List<YTItem>>,
    modifier: Modifier,
) {
    var podcastFilter by remember { mutableStateOf(false) }
    var podcastItems by remember { mutableStateOf<List<YTItem>>(emptyList()) }
    var podcastLoading by remember { mutableStateOf(false) }
    var podcastError by remember { mutableStateOf<String?>(null) }
    val podcastScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(query, podcastFilter) {
        if (!podcastFilter || query.isBlank()) {
            podcastItems = emptyList()
            podcastLoading = false
            podcastError = null
        } else {
            podcastLoading = true
            podcastError = null
            searchPodcasts(query).onSuccess { podcastItems = it }.onFailure { podcastError = it.message ?: "Podcast search failed" }
            podcastLoading = false
        }
    }
    val displayedItems = if (podcastFilter) podcastItems else items
    val listState = rememberPersistedLazyListState("search:${query.trim().lowercase(java.util.Locale.ROOT)}")
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                if (query.isBlank()) "Search YouTube Music + local library" else "Results for “$query”",
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        if (query.isNotBlank()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !podcastFilter, onClick = { podcastFilter = false }, label = { Text("Songs") })
                    FilterChip(selected = podcastFilter, onClick = { podcastFilter = true }, label = { Text("Podcasts") })
                }
            }
        }
        if (query.isBlank()) {
            if (history.isEmpty()) {
                item { Text("Your recent searches will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Recent searches", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = onHistoryCleared) { Text("Clear") }
                    }
                }
                items(history, key = { "search-history:$it" }) { recent ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { onHistorySelected(recent) }, modifier = Modifier.weight(1f)) {
                            Text(recent, modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = { onHistoryRemoved(recent) }) { Text("Remove") }
                    }
                }
            }
        }
        if (!podcastFilter && localItems.isNotEmpty()) {
            item { Text("Local library", style = MaterialTheme.typography.titleLarge) }
            items(localItems, key = { "local:${it.id}" }) { track ->
                LocalTrackCard(
                    track = track,
                    onPlay = { openLocal(track) },
                    onPlayNext = { onPlayNextLocal(track) },
                    onAddToQueue = { onAddToQueueLocal(track) },
                )
            }
            item { Text("YouTube Music", style = MaterialTheme.typography.titleLarge) }
        } else if (!podcastFilter && query.isNotBlank()) {
            item { Text("YouTube Music", style = MaterialTheme.typography.titleLarge) }
        }
        if (!podcastFilter && refreshing && items.isNotEmpty()) {
            item { Text("Refreshing results…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        item {
            AnimatedVisibility(
                visible = if (podcastFilter) podcastLoading else loading,
                enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
                label = "search-loading",
            ) { Loading() }
        }
        (if (podcastFilter) podcastError else error)?.let { message ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Error(message)
                    OutlinedButton(
                        onClick = { if (podcastFilter) podcastScope.launch { searchPodcasts(query).onSuccess { podcastItems = it }.onFailure { podcastError = it.message } } else onRetry() },
                        enabled = !loading && !refreshing && !podcastLoading,
                    ) { Text("Retry") }
                }
            }
        }
        if (!(if (podcastFilter) podcastLoading else loading) && (if (podcastFilter) podcastError else error) == null && query.isNotBlank() && displayedItems.isEmpty() && (podcastFilter || localItems.isEmpty())) {
            item { Text(if (podcastFilter) "No podcasts found." else "No music results found.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(displayedItems, key = { item -> item::class to item.id }) { item ->
            ResultCard(
                item,
                { open(item) },
                (item as? SongItem)?.let { song -> { download(song) } },
                (item as? SongItem)?.let { song -> { onPlayNext(song) } },
                (item as? SongItem)?.let { song -> { onAddToQueue(song) } },
                (item as? SongItem)?.let { song -> { onAddToPlaylist(song) } },
                (item as? SongItem)?.let { song -> { liked -> onSetLiked(song, liked) } },
                (item as? SongItem)?.let(isLiked) == true,
            )
        }
    }
}

@Composable private fun DetailPage(page: Detail, loading: Boolean, error: String?, onOpen: (YTItem) -> Unit, onOpenArtistItems: (BrowseEndpoint) -> Unit, onPlay: (List<SongItem>, String, Int) -> Unit, onDownload: (SongItem) -> Unit, onDownloadAll: (List<SongItem>) -> Unit, onCreateStems: (List<SongItem>) -> Unit, stemQueueState: DesktopStemQueueState, onPlayNext: (SongItem) -> Unit, onAddToQueue: (SongItem) -> Unit, onAddToPlaylist: (SongItem) -> Unit, onAddAlbumToPlaylist: (List<SongItem>) -> Unit, onSetLiked: (SongItem, Boolean) -> Unit, isLiked: (SongItem) -> Boolean, isArtistSubscribed: (ArtistItem) -> Boolean, onSetArtistSubscribed: (ArtistItem, Boolean) -> Unit, modifier: Modifier) {
    val title = when (page) { is Detail.Album -> page.page.album.title; is Detail.Playlist -> page.page.playlist.title; is Detail.Artist -> page.page.artist.title; is Detail.ArtistItems -> page.page.title; is Detail.Podcast -> page.page.podcast.title }
    val image = when (page) { is Detail.Album -> page.page.album.thumbnail; is Detail.Playlist -> page.page.playlist.thumbnail; is Detail.Artist -> page.page.artist.thumbnail; is Detail.ArtistItems -> page.parent.artist.thumbnail; is Detail.Podcast -> page.page.podcast.thumbnail }
    val extra = when (page) { is Detail.Album -> "Album"; is Detail.Playlist -> page.page.playlist.author?.name ?: "Playlist"; is Detail.Artist -> page.page.description ?: "Artist"; is Detail.ArtistItems -> "Artist"; is Detail.Podcast -> "Podcast" }
    val tracks = when (page) { is Detail.Album -> page.page.songs; is Detail.Playlist -> page.page.songs; is Detail.Artist, is Detail.ArtistItems, is Detail.Podcast -> emptyList() }
    val detailKey = when (page) {
        is Detail.Album -> "album:${page.page.album.browseId}"
        is Detail.Playlist -> "playlist:${page.page.playlist.id}"
        is Detail.Artist -> "artist:${page.page.artist.id}"
        is Detail.ArtistItems -> "artist-items:${page.parent.artist.id}:${page.page.title}"
        is Detail.Podcast -> "podcast:${page.page.podcast.browseId}"
    }
    var songSort by remember(detailKey) { mutableStateOf(DesktopSongSort.ORIGINAL) }
    val sortedTracks = remember(tracks, songSort) { sortSongs(tracks, songSort) }
    val listState = rememberPersistedLazyListState(
        when (page) {
            is Detail.Album -> "detail:album:${page.page.album.browseId}"
            is Detail.Playlist -> "detail:playlist:${page.page.playlist.id}"
            is Detail.Artist -> "detail:artist:${page.page.artist.id}"
            is Detail.ArtistItems -> "detail:artist-items:${page.parent.artist.id}:${page.page.title}"
            is Detail.Podcast -> "detail:podcast:${page.page.podcast.browseId}"
        },
    )
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(image, Modifier.size(112.dp))
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(extra, color = MaterialTheme.colorScheme.primary)
                    Text(title, style = MaterialTheme.typography.headlineMedium)
                    if (tracks.isNotEmpty()) Text("${tracks.size} songs")
                }
                if (tracks.isNotEmpty()) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilledIconButton(onClick = { onPlay(sortedTracks, title, 0) }) { Icon(Icons.Rounded.PlayArrow, "Play all") }
                            OutlinedButton(onClick = { onDownloadAll(tracks) }) { Icon(Icons.Rounded.Download, "Download all"); Spacer(Modifier.width(6.dp)); Text("Download all") }
                        }
                        if (page is Detail.Album) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { onCreateStems(tracks) }) { Icon(Icons.Rounded.GraphicEq, null); Spacer(Modifier.width(6.dp)); Text("Create stems") }
                                OutlinedButton(onClick = { onAddAlbumToPlaylist(tracks) }) { Text("Add to playlist") }
                            }
                        }
                    }
                }
                if (page is Detail.Artist) {
                    val subscribed = isArtistSubscribed(page.page.artist)
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { onSetArtistSubscribed(page.page.artist, !subscribed) }) {
                        Text(if (subscribed) "Unsubscribe" else "Subscribe")
                    }
                }
            }
        }
        item {
            AnimatedVisibility(
                visible = loading,
                enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
                label = "detail-loading",
            ) { Loading() }
        }
        error?.let { message -> item { Error(message) } }
        if (tracks.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tracks", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    SongSortMenu(songSort, { songSort = it })
                }
            }
            if (stemQueueState.active || stemQueueState.failed > 0) {
                item { StemQueueSummary(stemQueueState) }
            }
        }
        if (page is Detail.Artist) {
            page.page.sections.forEach { section ->
                val sectionItems = section.items.distinctBy { it.id }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(section.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        section.moreEndpoint?.let { endpoint ->
                            TextButton(onClick = { onOpenArtistItems(endpoint) }) { Text("See all") }
                        }
                    }
                }
                if (section.layout == ArtistSectionLayout.LIST && sectionItems.all { it is SongItem }) {
                    itemsIndexed(sectionItems, key = { index, item -> "${section.title}:${item::class}:${item.id}:$index" }) { _, item ->
                        val song = item as SongItem
                        ResultCard(
                            item,
                            { onOpen(item) },
                            { onDownload(song) },
                            { onPlayNext(song) },
                            { onAddToQueue(song) },
                            { onAddToPlaylist(song) },
                            { liked -> onSetLiked(song, liked) },
                            isLiked(song),
                        )
                    }
                } else {
                    item {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(sectionItems, key = { item -> "${section.title}:${item::class}:${item.id}" }) { item ->
                                val song = item as? SongItem
                                Box(Modifier.width(280.dp)) {
                                    ResultCard(
                                        item,
                                        { onOpen(item) },
                                        song?.let { { onDownload(it) } },
                                        song?.let { { onPlayNext(it) } },
                                        song?.let { { onAddToQueue(it) } },
                                        song?.let { { onAddToPlaylist(it) } },
                                        song?.let { { liked -> onSetLiked(it, liked) } },
                                        song?.let(isLiked) == true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            itemsIndexed(sortedTracks, key = { index, song -> "${song.id}:$index" }) { index, song ->
                ResultCard(song, { onPlay(sortedTracks, title, index) }, { onDownload(song) }, { onPlayNext(song) }, { onAddToQueue(song) }, { onAddToPlaylist(song) }, { onSetLiked(song, it) }, isLiked(song))
            }
        }
    }
}

@Composable
private fun ArtistItemsDetailPage(
    detail: Detail.ArtistItems,
    onOpen: (YTItem) -> Unit,
    onDownload: (SongItem) -> Unit,
    onPlayNext: (SongItem) -> Unit,
    onAddToQueue: (SongItem) -> Unit,
    onAddToPlaylist: (SongItem) -> Unit,
    onSetLiked: (SongItem, Boolean) -> Unit,
    isLiked: (SongItem) -> Boolean,
    loadMore: suspend (String) -> Result<ArtistItemsContinuationPage>,
    modifier: Modifier,
) {
    val page = detail.page
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var items by remember(page) { mutableStateOf(page.items) }
    var continuation by remember(page) { mutableStateOf(page.continuation) }
    var loadingMore by remember(page) { mutableStateOf(false) }
    var loadMoreError by remember(page) { mutableStateOf<String?>(null) }
    val listState = rememberPersistedLazyListState("detail:artist-items:${detail.parent.artist.id}:${page.title}")

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    page.title.ifBlank { "More from ${detail.parent.artist.title}" },
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        itemsIndexed(items, key = { index, item -> "artist-items:${item::class}:${item.id}:$index" }) { _, item ->
            ResultCard(
                item = item,
                open = { onOpen(item) },
                download = (item as? SongItem)?.let { song -> { onDownload(song) } },
                onPlayNext = (item as? SongItem)?.let { song -> { onPlayNext(song) } },
                onAddToQueue = (item as? SongItem)?.let { song -> { onAddToQueue(song) } },
                onAddToPlaylist = (item as? SongItem)?.let { song -> { onAddToPlaylist(song) } },
                onSetLiked = (item as? SongItem)?.let { song -> { liked -> onSetLiked(song, liked) } },
                isLiked = (item as? SongItem)?.let(isLiked) == true,
            )
        }
        loadMoreError?.let { message -> item { Error(message) } }
        continuation?.let { token ->
            item {
                TextButton(
                    enabled = !loadingMore,
                    onClick = {
                        loadingMore = true
                        loadMoreError = null
                        scope.launch {
                            loadMore(token)
                                .onSuccess { next ->
                                    items = (items + next.items).distinctBy { it::class to it.id }
                                    continuation = next.continuation
                                }
                                .onFailure { loadMoreError = it.message ?: "Could not load more artist items" }
                            loadingMore = false
                        }
                    },
                ) {
                    if (loadingMore) {
                        CircularProgressIndicator(Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (loadingMore) "Loading…" else "Load more")
                }
            }
        }
    }
}

@Composable
private fun PodcastDetailPage(
    page: PodcastPage,
    isSaved: Boolean,
    isEpisodeSaved: (String) -> Boolean,
    onTogglePodcastSaved: (Boolean) -> Unit,
    onToggleEpisodeSaved: (EpisodeItem, Boolean) -> Unit,
    onPlayEpisodes: (List<EpisodeItem>, String, String) -> Unit,
    loadMore: suspend (String) -> Result<PodcastPage.Continuation>,
    modifier: Modifier,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var episodes by remember(page.podcast.browseId) { mutableStateOf(page.episodes.distinctBy(EpisodeItem::id)) }
    var continuation by remember(page.podcast.browseId) { mutableStateOf(page.continuation) }
    var query by remember(page.podcast.browseId) { mutableStateOf("") }
    var loadingMore by remember(page.podcast.browseId) { mutableStateOf(false) }
    var loadError by remember(page.podcast.browseId) { mutableStateOf<String?>(null) }
    val visible = remember(episodes, query) {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        if (terms.isEmpty()) episodes else episodes.filter { episode ->
            terms.all { term -> episode.title.contains(term, ignoreCase = true) || episode.description?.contains(term, ignoreCase = true) == true }
        }
    }
    val listState = rememberPersistedLazyListState("detail:podcast:${page.podcast.browseId}")
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(page.podcast.thumbnail, Modifier.size(120.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(page.podcast.author?.name ?: "Podcast", color = MaterialTheme.colorScheme.primary)
                    Text(page.podcast.title, style = MaterialTheme.typography.headlineMedium)
                    Text("${episodes.size} episodes", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (episodes.isNotEmpty()) FilledIconButton(onClick = { onPlayEpisodes(visible, visible.firstOrNull()?.id.orEmpty(), page.podcast.title) }, enabled = visible.isNotEmpty()) {
                        Icon(Icons.Rounded.PlayArrow, "Play episodes")
                    }
                    OutlinedButton(onClick = { onTogglePodcastSaved(!isSaved) }) { Text(if (isSaved) "Remove from library" else "Save podcast") }
                }
            }
        }
        page.description?.takeIf(String::isNotBlank)?.let { description -> item { Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                label = { Text("Search episodes") },
            )
        }
        item { Text("Episodes • ${visible.size}", style = MaterialTheme.typography.headlineSmall) }
        if (visible.isEmpty()) {
            item { Text(if (episodes.isEmpty()) "No episodes are available." else "No episodes match this search.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        itemsIndexed(visible, key = { _, episode -> "podcast-episode:${episode.id}" }) { _, episode ->
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onPlayEpisodes(visible, episode.id, page.podcast.title) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(episode.thumbnail, Modifier.size(68.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(episode.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(episode.dateText, episode.durationText).joinToString(" • ").ifBlank { page.podcast.title }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { onToggleEpisodeSaved(episode, !isEpisodeSaved(episode.id)) }) {
                    Text(if (isEpisodeSaved(episode.id)) "Saved" else "Save")
                }
            }
        }
        loadError?.let { message -> item { Error(message) } }
        continuation?.let { token ->
            item {
                TextButton(enabled = !loadingMore, onClick = {
                    loadingMore = true
                    loadError = null
                    scope.launch {
                        loadMore(token).onSuccess { next ->
                            episodes = (episodes + next.episodes).distinctBy(EpisodeItem::id)
                            continuation = next.continuation
                        }.onFailure { loadError = it.message ?: "Could not load more episodes" }
                        loadingMore = false
                    }
                }) {
                    if (loadingMore) { CircularProgressIndicator(Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
                    Text(if (loadingMore) "Loading…" else "Load more episodes")
                }
            }
        }
    }
}

internal typealias PlaylistSongOccurrence = SdkPlaylistSongOccurrence<SongItem>

internal fun playlistSongOccurrences(
    songs: List<SongItem>,
    query: String,
): List<PlaylistSongOccurrence> = sdkPlaylistSongOccurrences(
    songs = songs,
    query = query,
    id = SongItem::id,
    title = SongItem::title,
    artists = { it.artists.map { artist -> artist.name } },
    album = { it.album?.name },
)

internal fun sortPlaylistSongOccurrences(
    songs: List<PlaylistSongOccurrence>,
    sort: DesktopSongSort,
): List<PlaylistSongOccurrence> = sdkSortPlaylistSongOccurrences(
    occurrences = songs,
    sort = sort,
    title = SongItem::title,
    firstArtist = { it.artists.firstOrNull()?.name.orEmpty() },
    album = { it.album?.name.orEmpty() },
    duration = { it.duration?.toLong() },
)

@Composable
private fun PlaylistDetailPage(
    page: PlaylistPage,
    suggestionsRepository: DesktopPlaylistSuggestionsRepository,
    onRefreshPlaylist: (String) -> Unit,
    error: String?,
    onPlay: (List<SongItem>, Int, String) -> Unit,
    onDownload: (SongItem) -> Unit,
    onDownloadAll: (List<SongItem>) -> Unit,
    onCreateStems: (List<SongItem>) -> Unit,
    stemQueueState: DesktopStemQueueState,
    onPlayNext: (SongItem) -> Unit,
    onAddToQueue: (SongItem) -> Unit,
    onAddToPlaylist: (SongItem) -> Unit,
    onSetLiked: (SongItem, Boolean) -> Unit,
    isLiked: (SongItem) -> Boolean,
    onRemoveFromPlaylist: (SongItem) -> Unit,
    onRenamePlaylist: (String) -> Unit,
    onDeletePlaylist: () -> Unit,
    onExportCsv: () -> Unit,
    modifier: Modifier,
) {
    var query by remember(page.playlist.id) { mutableStateOf("") }
    var showRename by remember(page.playlist.id) { mutableStateOf(false) }
    var showDeleteConfirm by remember(page.playlist.id) { mutableStateOf(false) }
    var songSort by remember(page.playlist.id) { mutableStateOf(DesktopSongSort.ORIGINAL) }
    val sortedAll = remember(page.songs, songSort) {
        sortPlaylistSongOccurrences(playlistSongOccurrences(page.songs, ""), songSort)
    }
    val filtered = remember(page.songs, query, songSort) {
        sortPlaylistSongOccurrences(playlistSongOccurrences(page.songs, query), songSort)
    }
    val subtitle = listOfNotNull(
        page.playlist.author?.name,
        page.playlist.songCountText ?: "${page.songs.size} songs",
    ).joinToString(" • ")
    val listState = rememberPersistedLazyListState("detail:playlist:${page.playlist.id}")

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // The minimum supported window is 640dp wide. Stack the artwork and actions there;
                // the old fixed 180dp image plus three buttons could otherwise force the text column
                // below zero width and clip the hero card.
                BoxWithConstraints {
                    val narrow = maxWidth < 720.dp
                    if (narrow) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Artwork(page.playlist.thumbnail, Modifier.size(140.dp))
                            PlaylistHeroDetails(page, subtitle, sortedAll.map { it.song }, onPlay, onDownloadAll, onCreateStems, onRename = { showRename = true }, onDelete = { showDeleteConfirm = true }, onExportCsv = onExportCsv)
                        }
                    } else {
                        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                            Artwork(page.playlist.thumbnail, Modifier.size(180.dp))
                            Spacer(Modifier.width(24.dp))
                            PlaylistHeroDetails(page, subtitle, sortedAll.map { it.song }, onPlay, onDownloadAll, onCreateStems, Modifier.weight(1f), onRename = { showRename = true }, onDelete = { showDeleteConfirm = true }, onExportCsv = onExportCsv)
                        }
                    }
                }
            }
        }
        error?.let { message -> item { Error(message) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tracks", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                SongSortMenu(songSort, { songSort = it })
                Spacer(Modifier.width(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, "Search playlist tracks") },
                    placeholder = { Text("Search in playlist") },
                    modifier = Modifier.width(320.dp),
                )
            }
        }
        if (stemQueueState.active || stemQueueState.failed > 0) {
            item { StemQueueSummary(stemQueueState) }
        }
        if (page.songs.isEmpty()) {
            item { Text("This playlist has no available tracks.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else if (filtered.isEmpty()) {
            item { Text("No matching tracks.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        itemsIndexed(filtered, key = { _, occurrence -> occurrence.stableKey }) { _, occurrence ->
            val song = occurrence.song
            val sortedIndex = sortedAll.indexOfFirst { it.stableKey == occurrence.stableKey }.coerceAtLeast(0)
            ResultCard(
                song,
                { onPlay(sortedAll.map { it.song }, sortedIndex, page.playlist.title) },
                { onDownload(song) },
                { onPlayNext(song) },
                { onAddToQueue(song) },
                { onAddToPlaylist(song) },
                { onSetLiked(song, it) },
                isLiked(song),
                if (page.playlist.isEditable) ({ onRemoveFromPlaylist(song) }) else null,
            )
        }
        if (page.playlist.isEditable) {
            item(key = "playlist-suggestions:${page.playlist.id}") {
                DesktopPlaylistSuggestionsSection(
                    repository = suggestionsRepository,
                    playlistId = page.playlist.id,
                    title = page.playlist.title,
                    playlistSongs = page.songs,
                    onAdded = { onRefreshPlaylist(page.playlist.id) },
                )
            }
        }
    }

    if (showRename) {
        var name by remember(page.playlist.id) { mutableStateOf(page.playlist.title) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Playlist name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && name.trim() != page.playlist.title,
                    onClick = { showRename = false; onRenamePlaylist(name.trim()) },
                ) { Text("Rename") }
            },
        )
    }
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete playlist?") },
            text = { Text("${page.playlist.title} will be permanently deleted from YouTube Music.") },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { showDeleteConfirm = false; onDeletePlaylist() }) { Text("Delete") } },
        )
    }
}

@Composable
private fun PlaylistHeroDetails(
    page: PlaylistPage,
    subtitle: String,
    songs: List<SongItem>,
    onPlay: (List<SongItem>, Int, String) -> Unit,
    onDownloadAll: (List<SongItem>) -> Unit,
    onCreateStems: (List<SongItem>) -> Unit,
    modifier: Modifier = Modifier,
    onRename: () -> Unit = {},
    onDelete: () -> Unit = {},
    onExportCsv: () -> Unit = {},
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("PLAYLIST", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Text(page.playlist.title, style = MaterialTheme.typography.headlineLarge)
        if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        page.playlist.description?.takeIf(String::isNotBlank)?.let {
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Button(
                    onClick = { if (songs.isNotEmpty()) onPlay(songs, 0, page.playlist.title) },
                    enabled = songs.isNotEmpty(),
                ) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Play") }
                OutlinedButton(
                    onClick = {
                        if (songs.isNotEmpty()) {
                            val shuffled = songs.shuffled()
                            onPlay(shuffled, 0, page.playlist.title)
                        }
                    },
                    enabled = songs.isNotEmpty(),
                ) { Icon(Icons.Rounded.Shuffle, null); Spacer(Modifier.width(8.dp)); Text("Shuffle") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { onDownloadAll(page.songs) },
                    enabled = page.songs.isNotEmpty(),
                ) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(8.dp)); Text("Download all") }
                OutlinedButton(
                    onClick = { onCreateStems(page.songs) },
                    enabled = page.songs.isNotEmpty(),
                ) { Icon(Icons.Rounded.GraphicEq, null); Spacer(Modifier.width(8.dp)); Text("Create stems") }
                var menuOpen by remember(page.playlist.id) { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, "Playlist actions") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Export as CSV") }, onClick = { menuOpen = false; onExportCsv() })
                        if (page.playlist.isEditable) {
                            DropdownMenuItem(text = { Text("Rename playlist") }, onClick = { menuOpen = false; onRename() })
                            DropdownMenuItem(text = { Text("Delete playlist") }, onClick = { menuOpen = false; onDelete() })
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ResultCard(item: YTItem, open: () -> Unit, download: (() -> Unit)? = null, onPlayNext: (() -> Unit)? = null, onAddToQueue: (() -> Unit)? = null, onAddToPlaylist: (() -> Unit)? = null, onSetLiked: ((Boolean) -> Unit)? = null, isLiked: Boolean = false, onRemoveFromPlaylist: (() -> Unit)? = null) {
    Card(Modifier.fillMaxWidth().animateContentSize(tween(180, easing = FastOutSlowInEasing)).clickable(onClick = open)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(item.thumbnail, Modifier.size(58.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(itemSubtitle(item), maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (item is SongItem) DesktopSongStatusBadges(item.id, Modifier.padding(top = 3.dp))
            }
            if (download != null) IconButton(onClick = download) { Icon(Icons.Rounded.Download, "Download") }
            if (item is SongItem) SongQueueMenu(onPlayNext = onPlayNext, onAddToQueue = onAddToQueue, onAddToPlaylist = onAddToPlaylist, onSetLiked = onSetLiked, isLiked = isLiked, onRemoveFromPlaylist = onRemoveFromPlaylist)
            Icon(if (item is SongItem) Icons.Rounded.PlayArrow else Icons.Rounded.MusicNote, null)
        }
    }
}

@Composable
private fun SongQueueMenu(onPlayNext: (() -> Unit)? = null, onAddToQueue: (() -> Unit)? = null, onDownload: (() -> Unit)? = null, onAddToPlaylist: (() -> Unit)? = null, onSetLiked: ((Boolean) -> Unit)? = null, isLiked: Boolean = false, onRemoveFromPlaylist: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, "More actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            onPlayNext?.let { action -> DropdownMenuItem(text = { Text("Play next") }, onClick = { open = false; action() }) }
            onAddToQueue?.let { action -> DropdownMenuItem(text = { Text("Add to queue") }, onClick = { open = false; action() }) }
            onDownload?.let { action -> DropdownMenuItem(text = { Text("Download") }, onClick = { open = false; action() }) }
            onSetLiked?.let { action -> DropdownMenuItem(text = { Text(if (isLiked) "Remove like" else "Like song") }, onClick = { open = false; action(!isLiked) }) }
            onAddToPlaylist?.let { action -> DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { open = false; action() }) }
            onRemoveFromPlaylist?.let { action -> DropdownMenuItem(text = { Text("Remove from playlist") }, onClick = { open = false; action() }) }
        }
    }
}
private fun itemSubtitle(item: YTItem) = when (item) { is SongItem -> item.artists.joinToString { it.name } + (item.album?.let { " • ${it.name}" } ?: "") + (item.duration?.let { " • ${format(it * 1000L)}" } ?: ""); is AlbumItem -> "Album • " + item.artists.orEmpty().joinToString { it.name }; is ArtistItem -> "Artist"; is PlaylistItem -> listOfNotNull("Playlist", item.author?.name, item.songCountText).joinToString(" • "); is PodcastItem -> listOfNotNull("Podcast", item.author?.name).joinToString(" • "); is EpisodeItem -> listOfNotNull("Episode", item.podcast?.name, item.dateText, item.durationText).joinToString(" • ") }
@Composable private fun Artwork(url: String?, modifier: Modifier) { if (!url.isNullOrBlank()) AsyncImage(url, null, modifier.clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop) else Box(modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.MusicNote, null) } }
@Composable private fun Loading() = Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
@Composable private fun Error(message: String) = Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) { Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer) }

private const val ALBUM_LINK_TAG = "album-link"
private const val ARTIST_LINK_TAG = "artist-link"

@Composable
private fun NowPlayingTitle(item: PlaybackItem?, onAlbumClick: (String) -> Unit, modifier: Modifier = Modifier) {
    val albumId = item?.metadata?.album?.id?.takeIf { it.isNotBlank() }
    Text(
        text = item?.metadata?.title ?: "Nothing playing",
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = androidx.compose.material3.LocalContentColor.current,
        modifier = modifier.then(
            if (albumId == null) Modifier
            else Modifier
                .pointerInput(albumId) { detectTapGestures { onAlbumClick(albumId) } }
                .pointerHoverIcon(PointerIcon.Hand),
        ),
    )
}

@Composable
private fun NowPlayingSubtitle(
    snapshot: PlaybackSnapshot,
    item: PlaybackItem?,
    onAlbumClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val errorText = snapshot.error?.let {
        if (it.kind.name == "ENGINE_UNAVAILABLE") {
            "VLC runtime is required for desktop playback — package VLC or set ARCHIVETUNE_VLC_DIR"
        } else {
            it.message
        }
    }
    val busyText = when (snapshot.status) {
        PlaybackStatus.RESOLVING -> "Resolving audio stream…"
        PlaybackStatus.BUFFERING -> "Buffering…"
        else -> null
    }
    if (errorText != null || busyText != null || item == null) {
        Text(
            text = errorText ?: busyText ?: "Choose a song to begin",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = if (snapshot.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier,
        )
        return
    }
    val album = item.metadata.album
    val albumLink = album?.takeIf { !it.id.isNullOrBlank() && !it.title.isBlank() }
    val baseColor = MaterialTheme.colorScheme.onSurfaceVariant
    val annotated = buildAnnotatedString {
        item.metadata.artists.forEachIndexed { index, artist ->
            pushStringAnnotation(tag = ARTIST_LINK_TAG, annotation = artist.id.orEmpty())
            withStyle(SpanStyle(color = baseColor)) { append(artist.name) }
            pop()
            if (index != item.metadata.artists.lastIndex) append(", ")
        }
        if (albumLink != null) {
            if (item.metadata.artists.isNotEmpty()) append(" • ")
            pushStringAnnotation(tag = ALBUM_LINK_TAG, annotation = albumLink.id.orEmpty())
            withStyle(SpanStyle(color = baseColor)) { append(albumLink.title) }
            pop()
        }
    }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = annotated,
        style = MaterialTheme.typography.bodySmall,
        color = baseColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layoutResult = it },
        modifier = modifier.pointerInput(annotated) {
            detectTapGestures { offset ->
                val layout = layoutResult ?: return@detectTapGestures
                val position = layout.getOffsetForPosition(offset)
                annotated.getStringAnnotations(position, position).firstOrNull()?.let { range ->
                    when (range.tag) {
                        ALBUM_LINK_TAG -> onAlbumClick(range.item)
                        ARTIST_LINK_TAG -> if (range.item.isNotBlank()) onArtistClick(range.item)
                    }
                }
            }
        }.pointerHoverIcon(PointerIcon.Hand),
    )
}

@Composable
private fun DesktopPlayTogetherDialog(
    playTogether: PlayTogetherManager,
    partyState: moe.rukamori.archivetune.desktop.party.PlayTogetherState,
    onDismiss: () -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var inviteInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (partyState.phase != PartyPhase.STARTING) onDismiss() },
        title = { Text("Play together") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    partyState.phase == PartyPhase.STARTING -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            Text(partyState.message ?: "Connecting…")
                        }
                    }
                    partyState.mode == PartyMode.HOST && partyState.phase == PartyPhase.CONNECTED -> {
                        Text("${partyState.participantCount} connected. share this invite with anyone you want in the party.")
                        if (partyState.participantCount > 1) {
                            val fallbackPeers = (partyState.participantCount - 1 - partyState.directPeerCount).coerceAtLeast(0)
                            Text(
                                buildString {
                                    append("${partyState.directPeerCount} direct P2P")
                                    if (fallbackPeers > 0) append(" · $fallbackPeers tunnel fallback")
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = partyState.invite.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Invite") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        partyState.participants.forEach { participant ->
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(participant.name, style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Queue", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Switch(
                                        checked = participant.canEditQueue,
                                        onCheckedChange = { playTogether.setGuestQueueEditing(participant.id, it) },
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text("Play / pause", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    Switch(
                                        checked = participant.canControlPlayback,
                                        onCheckedChange = { playTogether.setGuestPlaybackControl(participant.id, it) },
                                    )
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Skip / play new songs", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Switch(
                                        checked = participant.canChangeSong,
                                        onCheckedChange = { playTogether.setGuestSongChanging(participant.id, it) },
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text("Seek", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    Switch(
                                        checked = participant.canSeek,
                                        onCheckedChange = { playTogether.setGuestSeeking(participant.id, it) },
                                    )
                                }
                            }
                        }
                    }
                    partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED -> {
                        Text(
                            when (partyState.transport) {
                                PartyTransport.DIRECT -> if (partyState.canControlPlayback) "Connected directly P2P. you can play or pause for everyone." else "Connected directly P2P. the host controls playback."
                                PartyTransport.RELAY -> if (partyState.canControlPlayback) "Connected through the Quick Tunnel fallback. you can play or pause for everyone." else "Connected through the Quick Tunnel fallback. the host controls playback."
                                else -> partyState.message ?: if (partyState.canControlPlayback) "Connected. you can play or pause for everyone." else "Connected. the host controls playback."
                            },
                        )
                        partyState.roundTripMs?.let { Text("${it} ms round trip", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    else -> {
                        partyState.message?.takeIf { partyState.phase == PartyPhase.ERROR }?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                        Text("Create a temporary party, or paste an invite from someone else.")
                        OutlinedTextField(
                            value = inviteInput,
                            onValueChange = { inviteInput = it },
                            singleLine = true,
                            label = { Text("Party invite") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                partyState.phase == PartyPhase.STARTING -> Unit
                partyState.mode == PartyMode.HOST && partyState.phase == PartyPhase.CONNECTED -> {
                    TextButton(onClick = {
                        partyState.invite?.let { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) }
                    }) { Text("Copy invite") }
                }
                partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED -> {
                    TextButton(onClick = { playTogether.leave(); onDismiss() }) { Text("Leave") }
                }
                else -> {
                    TextButton(onClick = { scope.launch { playTogether.startHosting() } }) { Text("Create party") }
                }
            }
        },
        dismissButton = {
            when {
                partyState.phase == PartyPhase.STARTING -> Unit
                partyState.mode == PartyMode.HOST && partyState.phase == PartyPhase.CONNECTED -> {
                    TextButton(onClick = { playTogether.leave(); onDismiss() }) { Text("End party") }
                }
                partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED -> Unit
                else -> {
                    TextButton(
                        onClick = {
                            scope.launch {
                                if (playTogether.join(inviteInput).isSuccess) onDismiss()
                            }
                        },
                        enabled = inviteInput.isNotBlank(),
                    ) { Text("Join") }
                }
            }
        },
    )
}

@Composable
private fun rememberEffectiveDesktopSnapshot(
    localSnapshot: PlaybackSnapshot,
    activeRemote: moe.rukamori.archivetune.desktop.social.SocialDevice?,
): PlaybackSnapshot {
    if (activeRemote == null) return localSnapshot
    val playback = activeRemote.playback
    var nowMs by remember(activeRemote.deviceId, activeRemote.receivedAtLocalMs) {
        androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(activeRemote.deviceId, playback.isPlaying, activeRemote.receivedAtLocalMs) {
        nowMs = System.currentTimeMillis()
        while (playback.isPlaying) {
            delay(250L)
            nowMs = System.currentTimeMillis()
        }
    }
    return activeRemote.toRemotePlaybackSnapshot(
        nowMs = nowMs,
        fallbackVolume = localSnapshot.volume,
    )
}

@Composable
private fun DesktopPlayerTransportButtons(
    services: DesktopMusicServices,
    playTogether: PlayTogetherManager,
    snapshot: PlaybackSnapshot,
    partyState: moe.rukamori.archivetune.desktop.party.PlayTogetherState,
    onLyricsClick: () -> Unit,
    lyricsActive: Boolean,
    onShowStems: () -> Unit,
    onShowPartyDialog: () -> Unit,
    activeRemote: moe.rukamori.archivetune.desktop.social.SocialDevice? = null,
    deviceRemote: moe.rukamori.archivetune.desktop.platform.DesktopDeviceRemoteController? = null,
    onShowDevices: (() -> Unit)? = null,
    otherDevicesOnline: Int = 0,
    onShowQueue: () -> Unit,
    queueVisible: Boolean,
    scope: CoroutineScope,
) {
    val item = snapshot.currentItem
    val remoteActive = activeRemote != null && deviceRemote != null
    val guestInParty = !remoteActive && partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED
    DesktopTooltip(if (lyricsActive) "Close lyrics" else "Lyrics") {
        TextButton(onClick = onLyricsClick, enabled = item != null || lyricsActive) {
            Text(
                "Lyrics",
                color = if (lyricsActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    DesktopTooltip("Stem player") {
        IconButton(onClick = onShowStems, enabled = !remoteActive && item != null) {
            Icon(Icons.Rounded.GraphicEq, "Stem player")
        }
    }
    IconButton(
        onClick = {
            scope.launch {
                if (remoteActive) {
                    deviceRemote.skipPrevious(activeRemote.deviceId)
                } else {
                    playTogether.skipPrevious()
                }
            }
        },
        enabled = snapshot.canSkipPrevious && (remoteActive || !guestInParty || partyState.canChangeSong),
    ) {
        Icon(Icons.Rounded.SkipPrevious, "Previous")
    }
    FilledIconButton(
        onClick = {
            scope.launch {
                if (remoteActive) {
                    deviceRemote.togglePlayPause(activeRemote)
                } else {
                    playTogether.togglePlayback()
                }
            }
        },
        enabled = (remoteActive || item != null) && (remoteActive || !guestInParty || partyState.canControlPlayback),
    ) {
        AnimatedContent(
            targetState = snapshot.isPlaying,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
            label = "player-play-state",
        ) { playing ->
            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play")
        }
    }
    IconButton(
        onClick = {
            scope.launch {
                if (remoteActive) {
                    deviceRemote.skipNext(activeRemote.deviceId)
                } else {
                    playTogether.skipNext()
                }
            }
        },
        enabled = snapshot.canSkipNext && (remoteActive || !guestInParty || partyState.canChangeSong),
    ) {
        Icon(Icons.Rounded.SkipNext, "Next")
    }
    DesktopTooltip(if (snapshot.shuffleEnabled) "Shuffle on" else "Shuffle off") {
        IconButton(
            onClick = {
                scope.launch {
                    if (remoteActive) {
                        deviceRemote.setShuffle(activeRemote.deviceId, !snapshot.shuffleEnabled)
                    } else {
                        services.playback.setShuffleEnabled(!snapshot.shuffleEnabled)
                    }
                }
            },
            enabled = remoteActive || (partyState.mode == PartyMode.NONE && item != null),
        ) {
            Icon(
                Icons.Rounded.Shuffle,
                if (snapshot.shuffleEnabled) "Shuffle on" else "Shuffle off",
                tint = if (snapshot.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    DesktopTooltip(when (snapshot.repeatMode) { RepeatMode.OFF -> "Repeat off"; RepeatMode.ALL -> "Repeat all"; RepeatMode.ONE -> "Repeat one" }) {
        IconButton(
            onClick = {
                scope.launch {
                    if (remoteActive) {
                        deviceRemote.cycleRepeat(activeRemote)
                    } else {
                        services.playback.setRepeatMode(
                            when (snapshot.repeatMode) {
                                RepeatMode.OFF -> RepeatMode.ALL
                                RepeatMode.ALL -> RepeatMode.ONE
                                RepeatMode.ONE -> RepeatMode.OFF
                            },
                        )
                    }
                }
            },
            enabled = remoteActive || (!guestInParty && item != null),
        ) {
            Icon(
                if (snapshot.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                if (snapshot.repeatMode == RepeatMode.OFF) "Repeat off" else "Repeat on",
                tint = if (snapshot.repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    DesktopTooltip("Play together") {
        IconButton(onClick = onShowPartyDialog) {
            Icon(
                Icons.Rounded.Group,
                "Play together",
                tint = if (partyState.phase == PartyPhase.CONNECTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    onShowDevices?.let { openDevices ->
        DesktopTooltip(if (remoteActive) "Controlling ${activeRemote.name}" else "Devices") {
            IconButton(onClick = openDevices) {
                BadgedBox(
                    badge = {
                        if (otherDevicesOnline > 0 && !remoteActive) {
                            Badge()
                        }
                    },
                ) {
                    Icon(
                        if (remoteActive) activeRemote.platform.icon() else Icons.Rounded.Devices,
                        "Devices",
                        tint = if (remoteActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    DesktopTooltip("Queue") {
        IconButton(onClick = onShowQueue, enabled = item != null || queueVisible) {
            Icon(
                Icons.Rounded.QueueMusic,
                "Queue",
                tint = if (queueVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Icon(Icons.Rounded.VolumeUp, null)
    var draggingRemoteVolume by remember(activeRemote?.deviceId) { mutableStateOf(false) }
    var remoteVolumeDraft by remember(activeRemote?.deviceId, snapshot.volume) {
        androidx.compose.runtime.mutableFloatStateOf(snapshot.volume)
    }
    val shownVolume = if (remoteActive && draggingRemoteVolume) remoteVolumeDraft else snapshot.volume
    Slider(
        value = shownVolume,
        onValueChange = { value ->
            if (remoteActive) {
                draggingRemoteVolume = true
                remoteVolumeDraft = value
            } else {
                scope.launch { services.playback.setVolume(value) }
            }
        },
        onValueChangeFinished = {
            if (remoteActive) {
                val target = remoteVolumeDraft
                draggingRemoteVolume = false
                scope.launch { deviceRemote.setVolume(activeRemote.deviceId, target) }
            }
        },
        modifier = Modifier.width(90.dp),
    )
}

@Composable internal fun DesktopMiniPlayer(
    services: DesktopMusicServices,
    playTogether: PlayTogetherManager,
    social: DesktopSocialManager? = null,
    deviceRemote: moe.rukamori.archivetune.desktop.platform.DesktopDeviceRemoteController? = null,
    browse: DesktopBrowseController,
    beatSync: DesktopBeatSyncController,
    onShowLyrics: () -> Unit,
    onShowStems: () -> Unit,
    onShowDevices: (() -> Unit)? = null,
    onShowQueue: () -> Unit = {},
    queueVisible: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val localSnapshot by services.playback.state.collectAsState()
    val partyState by playTogether.state.collectAsState()
    val socialState = social?.state?.collectAsState()?.value
    val activeRemote = deviceRemote?.activeRemoteDevice?.collectAsState()?.value
    val otherDevices = remember(socialState?.devices, socialState?.ownDeviceId) {
        socialState?.devices.orEmpty().filter { it.deviceId != socialState?.ownDeviceId }
    }
    val snapshot = rememberEffectiveDesktopSnapshot(localSnapshot, activeRemote)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val item = snapshot.currentItem
    val remoteActive = activeRemote != null && deviceRemote != null
    var showPartyDialog by remember { mutableStateOf(false) }

    if (showPartyDialog) {
        DesktopPlayTogetherDialog(
            playTogether = playTogether,
            partyState = partyState,
            onDismiss = { showPartyDialog = false },
        )
    }

    val beatTint = MaterialTheme.colorScheme.primary
    Surface(
        modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .animateContentSize(tween(220, easing = FastOutSlowInEasing))
            .drawWithContent {
                drawContent()
                val pulse = beatSync.visualPulse
                if (pulse > 0.001f) {
                    drawRoundRect(
                        color = beatTint.copy(alpha = 0.10f * pulse),
                        cornerRadius = CornerRadius(12.dp.toPx()),
                    )
                }
            },
        color = dynamicGlassColor(MaterialTheme.colorScheme.surfaceContainerHigh, alpha = 0.62f),
        shape = MaterialTheme.shapes.large,
        border = dynamicGlassBorder(alpha = 0.14f),
    ) { Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
        val guestInParty = !remoteActive && partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED
        Row(verticalAlignment = Alignment.CenterVertically) {
            BeatSyncedArtwork(item?.metadata?.artworkUri, Modifier.size(46.dp), beatSync)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                NowPlayingTitle(item, { albumId -> if (!remoteActive) browse.openAlbum(albumId, scope) })
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NowPlayingSubtitle(
                        snapshot = snapshot,
                        item = item,
                        onAlbumClick = { albumId -> if (!remoteActive) browse.openAlbum(albumId, scope) },
                        onArtistClick = { artistId -> if (!remoteActive) browse.openArtist(artistId, scope) },
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (remoteActive && onShowDevices != null) {
                        Text(
                            text = "• ${activeRemote.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(onClick = onShowDevices),
                        )
                    }
                }
            }
            DesktopPlayerTransportButtons(
                services = services,
                playTogether = playTogether,
                snapshot = snapshot,
                partyState = partyState,
                onLyricsClick = onShowLyrics,
                lyricsActive = false,
                onShowStems = onShowStems,
                onShowPartyDialog = { showPartyDialog = true },
                activeRemote = activeRemote,
                deviceRemote = deviceRemote,
                onShowDevices = onShowDevices,
                otherDevicesOnline = otherDevices.size,
                onShowQueue = onShowQueue,
                queueVisible = queueVisible,
                scope = scope,
            )
        }
        if (item != null) {
            var draggingSeek by remember(activeRemote?.deviceId, item.metadata.id) { mutableStateOf(false) }
            var seekDraft by remember(activeRemote?.deviceId, item.metadata.id) {
                androidx.compose.runtime.mutableFloatStateOf(0f)
            }
            val progressFraction = if (draggingSeek && remoteActive) {
                seekDraft
            } else if (snapshot.durationMs > 0) {
                (snapshot.positionMs.toFloat() / snapshot.durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
            Slider(
                value = progressFraction,
                onValueChange = { fraction ->
                    if (remoteActive) {
                        draggingSeek = true
                        seekDraft = fraction
                    } else {
                        scope.launch { playTogether.seekTo((fraction * snapshot.durationMs).roundToLong()) }
                    }
                },
                onValueChangeFinished = {
                    if (remoteActive) {
                        val targetMs = (seekDraft * snapshot.durationMs).roundToLong()
                        draggingSeek = false
                        scope.launch { deviceRemote.seekTo(activeRemote.deviceId, targetMs) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = remoteActive || !guestInParty || partyState.canSeek,
            )
        }
    } }
}

/** Immersive lyrics content rendered inside the app shell so it shares the integrated chrome. */
@Composable
internal fun DesktopLyricsView(
    services: DesktopMusicServices,
    playTogether: PlayTogetherManager,
    social: DesktopSocialManager? = null,
    deviceRemote: moe.rukamori.archivetune.desktop.platform.DesktopDeviceRemoteController? = null,
    browse: DesktopBrowseController,
    beatSync: DesktopBeatSyncController,
    onBrowseOpened: () -> Unit = {},
    onCloseLyrics: () -> Unit = onBrowseOpened,
    onShowStems: () -> Unit = {},
    onShowDevices: (() -> Unit)? = null,
    onShowQueue: () -> Unit = {},
    queueVisible: Boolean = false,
    modifier: Modifier = Modifier,
    useShellDynamicBackdrop: Boolean = false,
    windowActive: Boolean = true,
) {
    val localSnapshot by services.playback.state.collectAsState()
    val canvasState by services.canvas.state.collectAsState()
    val partyState by playTogether.state.collectAsState()
    val socialState = social?.state?.collectAsState()?.value
    val activeRemote = deviceRemote?.activeRemoteDevice?.collectAsState()?.value
    val otherDevicesCount = remember(socialState?.devices, socialState?.ownDeviceId) {
        socialState?.devices.orEmpty().count { it.deviceId != socialState?.ownDeviceId }
    }
    val snapshot = rememberEffectiveDesktopSnapshot(localSnapshot, activeRemote)
    val remoteActive = activeRemote != null && deviceRemote != null
    val guestInParty = !remoteActive && partyState.mode == PartyMode.GUEST && partyState.phase == PartyPhase.CONNECTED
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val item = snapshot.currentItem
    var showPartyDialog by remember { mutableStateOf(false) }

    if (showPartyDialog) {
        DesktopPlayTogetherDialog(
            playTogether = playTogether,
            partyState = partyState,
            onDismiss = { showPartyDialog = false },
        )
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = if (useShellDynamicBackdrop) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surface,
    ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val canvasVideo = if (remoteActive) null else canvasState.videoUri.takeIf { canvasState.mediaId == item?.metadata?.id }
                    DesktopCanvasSurface(
                        mediaId = item?.metadata?.id,
                        videoUri = canvasVideo,
                        artworkUri = if (remoteActive) item?.metadata?.artworkUri else (canvasState.artwork?.static ?: item?.metadata?.artworkUri),
                        isPlaying = snapshot.isPlaying,
                        modifier = Modifier.size(64.dp).graphicsLayer {
                            val scale = 1f + 0.030f * beatSync.visualPulse
                            scaleX = scale
                            scaleY = scale
                        },
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        NowPlayingTitle(item, { albumId -> if (!remoteActive) browse.openAlbum(albumId, scope, onOpened = onBrowseOpened) }, Modifier.fillMaxWidth())
                        NowPlayingSubtitle(
                            snapshot,
                            item,
                            onAlbumClick = { albumId -> if (!remoteActive) browse.openAlbum(albumId, scope, onOpened = onBrowseOpened) },
                            onArtistClick = { artistId -> if (!remoteActive) browse.openArtist(artistId, scope, onOpened = onBrowseOpened) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    DesktopPlayerTransportButtons(
                        services = services,
                        playTogether = playTogether,
                        snapshot = snapshot,
                        partyState = partyState,
                        onLyricsClick = onCloseLyrics,
                        lyricsActive = true,
                        onShowStems = onShowStems,
                        onShowPartyDialog = { showPartyDialog = true },
                        activeRemote = activeRemote,
                        deviceRemote = deviceRemote,
                        onShowDevices = onShowDevices,
                        otherDevicesOnline = otherDevicesCount,
                        onShowQueue = onShowQueue,
                        queueVisible = queueVisible,
                        scope = scope,
                    )
                }
                if (item != null) {
                    var draggingLyricsSeek by remember(activeRemote?.deviceId, item.metadata.id) { mutableStateOf(false) }
                    var lyricsSeekDraft by remember(activeRemote?.deviceId, item.metadata.id) {
                        androidx.compose.runtime.mutableFloatStateOf(0f)
                    }
                    val lyricsProgressFraction = if (draggingLyricsSeek && remoteActive) {
                        lyricsSeekDraft
                    } else if (snapshot.durationMs > 0) {
                        (snapshot.positionMs.toFloat() / snapshot.durationMs).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    Slider(
                        value = lyricsProgressFraction,
                        onValueChange = { fraction ->
                            if (remoteActive) {
                                draggingLyricsSeek = true
                                lyricsSeekDraft = fraction
                            } else {
                                scope.launch { playTogether.seekTo((fraction * snapshot.durationMs).roundToLong()) }
                            }
                        },
                        onValueChangeFinished = {
                            if (remoteActive) {
                                val targetMs = (lyricsSeekDraft * snapshot.durationMs).roundToLong()
                                draggingLyricsSeek = false
                                scope.launch { deviceRemote.seekTo(activeRemote.deviceId, targetMs) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        enabled = remoteActive || !guestInParty || partyState.canSeek,
                    )
                }
                DesktopLyricsPane(
                    presenter = services.lyrics,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    drawBackground = !useShellDynamicBackdrop,
                    seekEnabled = remoteActive || !guestInParty || partyState.canSeek,
                    windowActive = windowActive,
                    onSeek = { positionMs ->
                        scope.launch {
                            if (remoteActive) {
                                deviceRemote.seekTo(activeRemote.deviceId, positionMs)
                            } else {
                                playTogether.seekTo(positionMs)
                            }
                        }
                    },
                )
            }
    }
}

@Composable
private fun BeatSyncedArtwork(
    url: String?,
    modifier: Modifier,
    beatSync: DesktopBeatSyncController,
) {
    Artwork(
        url = url,
        modifier = modifier.graphicsLayer {
            val scale = 1f + 0.030f * beatSync.visualPulse
            scaleX = scale
            scaleY = scale
        },
    )
}
private fun toPlaybackItem(song: SongItem, albumIndex: DesktopAlbumIndex): PlaybackItem =
    song.sdkToPlaybackItem(albumIndex::learn, albumIndex::albumFor)

private fun toPlaybackItem(episode: EpisodeItem): PlaybackItem = episode.sdkToPlaybackItem()
internal fun toPlaybackItem(track: LocalTrack) = PlaybackItem(
    PlaybackMetadata(
        id = track.id,
        title = track.title,
        artists = listOf(PlaybackArtist(name = track.artist)),
        albumArtist = track.albumArtist,
        trackNumber = track.trackNumber,
        discNumber = track.discNumber,
        year = track.year,
        album = track.album?.let { PlaybackAlbum(title = it) },
        durationHintMs = track.durationMs,
    ),
    moe.rukamori.archivetune.playback.api.PlaybackSource.LocalFile(track.path.toString()),
)
private fun toPlaybackItem(item: moe.rukamori.archivetune.downloads.DownloadSnapshot, path: java.nio.file.Path, albumIndex: DesktopAlbumIndex) = PlaybackItem(
    PlaybackMetadata(
        id = item.mediaId ?: item.id,
        title = item.title,
        artists = item.artist?.let { listOf(PlaybackArtist(name = it)) }.orEmpty(),
        album =
            item.albumTitle?.let { PlaybackAlbum(item.albumId, it) }
                ?.takeIf { !it.id.isNullOrBlank() && !it.title.isBlank() }
                ?.also { albumIndex.learn(item.mediaId ?: item.id, it) }
                ?: albumIndex.albumFor(item.mediaId ?: item.id),
        artworkUri = item.artworkUrl,
        durationHintMs = item.durationMs,
        explicit = item.explicit,
    ),
    moe.rukamori.archivetune.playback.api.PlaybackSource.LocalFile(path.toString()),
)
private fun format(ms: Long) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
