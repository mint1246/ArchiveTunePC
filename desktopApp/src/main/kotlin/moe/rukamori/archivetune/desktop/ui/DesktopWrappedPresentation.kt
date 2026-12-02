/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.desktop.platform.DesktopMusicServices
import moe.rukamori.archivetune.desktop.statistics.DesktopStatisticsStore
import moe.rukamori.archivetune.desktop.statistics.StatisticsAlbum
import moe.rukamori.archivetune.desktop.statistics.StatisticsArtist
import moe.rukamori.archivetune.desktop.statistics.StatisticsRange
import moe.rukamori.archivetune.desktop.statistics.StatisticsSongMetadata
import moe.rukamori.archivetune.innertube.playback.toPlaybackItem as sdkToPlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackStatus
import moe.rukamori.archivetune.statistics.wrapped.WrappedDayInput
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedInputData
import moe.rukamori.archivetune.statistics.wrapped.WrappedIntroTrack
import moe.rukamori.archivetune.statistics.wrapped.WrappedMediaItem
import moe.rukamori.archivetune.statistics.wrapped.WrappedPeriod
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun DesktopWrappedHost(
    services: DesktopMusicServices,
    browse: DesktopBrowseController,
    beatPulse: () -> Float,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val statsRevision by services.statistics.revision.collectAsState()
    val playbackState by services.playback.state.collectAsState()
    val localTracks by services.library.tracksFlow.collectAsState()
    var selectedPeriod by remember { mutableStateOf(services.statistics.defaultWrappedPeriod()) }

    val presentation = remember(statsRevision, selectedPeriod) {
        services.statistics.wrappedPresentation(selectedPeriod)
    }

    fun playWrappedSong(songId: String) {
        scope.launch {
            val local = localTracks.firstOrNull { it.id == songId }
            if (local != null) {
                services.playback.replaceQueue(listOf(toPlaybackItem(local)), title = presentation.report.period.displayLabel)
                return@launch
            }
            val meta = presentation.songsById[songId] ?: return@launch
            val item = meta.toSongItem().sdkToPlaybackItem(services.albumIndex::learn, services.albumIndex::albumFor)
            services.playback.replaceQueue(listOf(item), title = presentation.report.period.displayLabel)
        }
    }

    val topSongId = presentation.report.topSong?.id
    val isSoundtrackPlaying = topSongId != null &&
        playbackState.currentItem?.metadata?.id == topSongId &&
        playbackState.isPlaying

    DesktopWrappedSurface(
        report = presentation.report,
        selectedPeriod = selectedPeriod,
        onSelectPeriod = { selectedPeriod = it },
        onPlaySong = ::playWrappedSong,
        onOpenArtist = { artistTargetId ->
            browse.openArtist(artistTargetId, scope)
            onClose()
        },
        onClose = onClose,
        isSoundtrackPlaying = isSoundtrackPlaying,
        onToggleSoundtrack = {
            val id = topSongId ?: return@DesktopWrappedSurface
            scope.launch {
                if (playbackState.currentItem?.metadata?.id == id) {
                    if (playbackState.isPlaying) {
                        services.playback.pause()
                    } else {
                        services.playback.play()
                    }
                } else {
                    playWrappedSong(id)
                }
            }
        },
        beatPulse = beatPulse,
        modifier = modifier,
    )
}

internal data class DesktopWrappedPresentation(
    val report: WrappedReport,
    val songsById: Map<String, StatisticsSongMetadata>,
    val artistTargets: Map<String, String>,
    val albumTargets: Map<String, String>,
)

internal fun DesktopStatisticsStore.defaultWrappedPeriod(
    nowEpochMs: Long = System.currentTimeMillis(),
): WrappedPeriod {
    val currentYear = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).year
    val years = availableYears()
    return when {
        currentYear in years -> WrappedPeriod.Year(currentYear)
        years.isNotEmpty() -> WrappedPeriod.Year(years.first())
        totals(StatisticsRange.All).let { it.listeningTimeMs > 0L || it.playCount > 0L } -> WrappedPeriod.AllTime
        else -> WrappedPeriod.Year(currentYear)
    }
}

internal fun DesktopStatisticsStore.wrappedPresentation(
    period: WrappedPeriod,
    nowEpochMs: Long = System.currentTimeMillis(),
): DesktopWrappedPresentation {
    val currentYear = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).year
    val years = (availableYears() + currentYear).distinct().sortedDescending()
    val availablePeriods: List<WrappedPeriod> = years.map { WrappedPeriod.Year(it) } + WrappedPeriod.AllTime

    val range = period.toStatisticsRange(zoneId)
    val overview = overview(range, limit = 20)
    val songsById = overview.topSongs.associate { it.song.id to it.song }

    val artistTargets = LinkedHashMap<String, String>()
    val topArtists = overview.topArtists.map { stats ->
        val uiId = stats.artist.wrappedUiId()
        stats.artist.id?.takeIf(String::isNotBlank)?.let { artistTargets[uiId] = it }
        WrappedMediaItem(
            id = uiId,
            title = stats.artist.name,
            subtitle = "${stats.uniqueSongs} songs",
            artworkUrl = wrappedArtworkForArtist(stats.artist, overview.topSongs.map { it.song }),
            listeningMs = stats.listeningTimeMs,
            playCount = stats.playCount,
            uniqueSongs = stats.uniqueSongs,
            targetId = stats.artist.id?.takeIf(String::isNotBlank),
        )
    }

    val albumTargets = LinkedHashMap<String, String>()
    val topAlbums = overview.topAlbums.map { stats ->
        val uiId = stats.album.wrappedUiId()
        stats.album.id?.takeIf(String::isNotBlank)?.let { albumTargets[uiId] = it }
        val representative = overview.topSongs.firstOrNull { it.song.album.sameWrappedAlbum(stats.album) }?.song
        WrappedMediaItem(
            id = uiId,
            title = stats.album.title,
            subtitle = representative?.artistText?.takeIf(String::isNotBlank).orEmpty(),
            artworkUrl = representative?.artworkUri,
            listeningMs = stats.listeningTimeMs,
            playCount = stats.playCount,
            uniqueSongs = stats.uniqueSongs,
            targetId = stats.album.id?.takeIf(String::isNotBlank),
        )
    }

    val topSongs = overview.topSongs.map { stats ->
        WrappedMediaItem(
            id = stats.song.id,
            title = stats.song.title,
            subtitle = stats.song.artistText,
            artworkUrl = stats.song.artworkUri,
            listeningMs = stats.listeningTimeMs,
            playCount = stats.playCount,
            targetId = stats.song.id,
        )
    }

    val daily = dailyTrend(range).map { bucket ->
        WrappedDayInput(
            date = bucket.date,
            listeningMs = bucket.listeningTimeMs,
            playCount = bucket.playCount,
        )
    }

    val hourly = LongArray(24)
    hourOfDayTrend(range).forEach { bucket ->
        if (bucket.hour in 0..23) hourly[bucket.hour] = bucket.listeningTimeMs
    }

    val weekdayMap = dayOfWeekTrend(range).associate { it.dayOfWeek to it.listeningTimeMs }

    val introFormatter = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
    val introTrack = earliestTrack(range)?.let { (meta, startMs) ->
        val dateLabel = Instant.ofEpochMilli(startMs).atZone(zoneId).toLocalDate().format(introFormatter)
        WrappedIntroTrack(
            track = WrappedMediaItem(
                id = meta.id,
                title = meta.title,
                subtitle = meta.artistText,
                artworkUrl = meta.artworkUri,
                targetId = meta.id,
            ),
            playedDateLabel = dateLabel,
        )
    }

    val allSongsMap = LinkedHashMap<String, StatisticsSongMetadata>(songsById)
    earliestTrack(range)?.first?.let { allSongsMap.putIfAbsent(it.id, it) }

    val report = WrappedEngine.build(
        WrappedInputData(
            period = period,
            availablePeriods = availablePeriods,
            totalListeningMs = overview.totals.listeningTimeMs,
            totalPlays = overview.totals.playCount,
            uniqueSongs = overview.totals.uniqueSongs,
            uniqueArtists = overview.totals.uniqueArtists,
            uniqueAlbums = overview.totals.uniqueAlbums,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            dailyListening = daily,
            hourlyListeningMs = hourly,
            weekdayListeningMs = weekdayMap,
            introTrack = introTrack,
        ),
    )

    return DesktopWrappedPresentation(
        report = report,
        songsById = allSongsMap,
        artistTargets = artistTargets,
        albumTargets = albumTargets,
    )
}

private fun WrappedPeriod.toStatisticsRange(zoneId: ZoneId): StatisticsRange = when (this) {
    WrappedPeriod.AllTime -> StatisticsRange.All
    is WrappedPeriod.Year -> {
        val from = LocalDate.of(year, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        StatisticsRange.between(from, to)
    }
}

private fun StatisticsArtist.wrappedUiId(): String =
    id?.takeIf(String::isNotBlank) ?: "artist-name:${name.lowercase()}"

private fun StatisticsAlbum.wrappedUiId(): String =
    id?.takeIf(String::isNotBlank) ?: "album-title:${title.lowercase()}"

private fun StatisticsAlbum?.sameWrappedAlbum(other: StatisticsAlbum): Boolean = when {
    this == null -> false
    id?.isNotBlank() == true && other.id?.isNotBlank() == true -> id == other.id
    else -> title.equals(other.title, ignoreCase = true)
}

private fun wrappedArtworkForArtist(
    artist: StatisticsArtist,
    songs: List<StatisticsSongMetadata>,
): String? = songs.firstOrNull { song ->
    song.artists.any { candidate ->
        when {
            artist.id?.isNotBlank() == true && candidate.id?.isNotBlank() == true -> artist.id == candidate.id
            else -> artist.name.equals(candidate.name, ignoreCase = true)
        }
    }
}?.artworkUri
