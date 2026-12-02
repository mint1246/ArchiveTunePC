/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.viewmodels

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.statistics.AndroidStatisticsEpochRange
import moe.rukamori.archivetune.statistics.AndroidStatisticsMedia
import moe.rukamori.archivetune.statistics.AndroidStatisticsStore
import moe.rukamori.archivetune.statistics.wrapped.WrappedDayInput
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedInputData
import moe.rukamori.archivetune.statistics.wrapped.WrappedIntroTrack
import moe.rukamori.archivetune.statistics.wrapped.WrappedMediaItem
import moe.rukamori.archivetune.statistics.wrapped.WrappedPeriod
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class YearInMusicViewModel
    @Inject
    constructor(
        val database: MusicDatabase,
    ) : ViewModel() {
        private val store = AndroidStatisticsStore(database)
        private val zoneId: ZoneId = store.zoneId
        private val selectedPeriod = MutableStateFlow<WrappedPeriod>(WrappedPeriod.Year(LocalDate.now(zoneId).year))
        private val refreshNonce = MutableStateFlow(0L)

        val uiState: StateFlow<YearInMusicUiState> =
            combine(selectedPeriod, refreshNonce, AndroidStatisticsStore.revision) { period, _, _ -> period }
                .flatMapLatest { period ->
                    flow<YearInMusicUiState> {
                        val report = loadWrappedReport(period)
                        emit(YearInMusicUiState.Content(report = report))
                    }.flowOn(Dispatchers.IO)
                        .catch { throwable ->
                            if (throwable is CancellationException) throw throwable
                            emit(
                                YearInMusicUiState.Content(
                                    report = emptyReport(period),
                                ),
                            )
                        }
                }.stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5_000L),
                    initialValue = YearInMusicUiState.Loading,
                )

        fun selectYear(year: Int) {
            selectedPeriod.value = WrappedPeriod.Year(year)
        }

        fun selectPeriod(period: WrappedPeriod) {
            selectedPeriod.value = period
        }

        fun refresh() {
            refreshNonce.value = refreshNonce.value + 1L
        }

        private suspend fun loadWrappedReport(period: WrappedPeriod): WrappedReport {
            val currentYear = LocalDate.now(zoneId).year
            val authYears = store.queryAvailableYears()
            val firstLegacyYear = runCatching { database.firstEvent().first()?.event?.timestamp?.year }.getOrNull()
            val legacyYears = if (firstLegacyYear != null && firstLegacyYear <= currentYear) {
                (currentYear downTo firstLegacyYear).toList()
            } else {
                emptyList()
            }
            val years = (authYears + legacyYears + currentYear).distinct().sortedDescending()
            val availablePeriods: List<WrappedPeriod> = years.map { WrappedPeriod.Year(it) } + WrappedPeriod.AllTime

            val epochRange = period.toEpochRange(zoneId)
            val summary = store.querySummary(epochRange)
            if (summary.totalListeningMs > 0L || summary.totalPlays > 0L) {
                return buildFromAuthoritativeStore(period, availablePeriods, epochRange)
            }

            // Graceful fallback to legacy Room event history for historical years before authoritative stats existed.
            val legacyReport = buildFromLegacyEvents(period, availablePeriods)
            if (legacyReport != null && legacyReport.hasData) {
                return legacyReport
            }

            return emptyReport(period, availablePeriods)
        }

        private fun buildFromAuthoritativeStore(
            period: WrappedPeriod,
            availablePeriods: List<WrappedPeriod>,
            range: AndroidStatisticsEpochRange,
        ): WrappedReport {
            val summary = store.querySummary(range)
            val topSongs = store.queryTopSongs(range, 20).map { it.toWrappedMedia() }
            val topArtists = store.queryTopArtists(range, 20).map { it.toWrappedMedia() }
            val topAlbums = store.queryTopAlbums(range, 20).map { it.toWrappedMedia() }
            val hourSlices = store.queryHourSlices(range)

            val dailyMap = LinkedHashMap<LocalDate, Long>()
            val hourlyMs = LongArray(24)
            val weekdayMs = LinkedHashMap<DayOfWeek, Long>()
            hourSlices.forEach { slice ->
                val zoned = Instant.ofEpochMilli(slice.hourStartEpochMs).atZone(zoneId)
                val date = zoned.toLocalDate()
                dailyMap[date] = (dailyMap[date] ?: 0L) + slice.listeningMs
                hourlyMs[zoned.hour] += slice.listeningMs
                weekdayMs[zoned.dayOfWeek] = (weekdayMs[zoned.dayOfWeek] ?: 0L) + slice.listeningMs
            }

            val introFormatter = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
            val introTrack = store.queryEarliestSong(range)?.let { (media, epochMs) ->
                val dateLabel = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate().format(introFormatter)
                WrappedIntroTrack(
                    track = media.toWrappedMedia(),
                    playedDateLabel = dateLabel,
                )
            }

            return WrappedEngine.build(
                WrappedInputData(
                    period = period,
                    availablePeriods = availablePeriods,
                    totalListeningMs = summary.totalListeningMs,
                    totalPlays = summary.totalPlays,
                    uniqueSongs = summary.uniqueSongs,
                    uniqueArtists = summary.uniqueArtists,
                    uniqueAlbums = summary.uniqueAlbums,
                    topSongs = topSongs,
                    topArtists = topArtists,
                    topAlbums = topAlbums,
                    dailyListening = dailyMap.entries.map { (date, ms) -> WrappedDayInput(date, ms, if (ms > 0L) 1L else 0L) },
                    hourlyListeningMs = hourlyMs,
                    weekdayListeningMs = weekdayMs,
                    introTrack = introTrack,
                ),
            )
        }

        private suspend fun buildFromLegacyEvents(
            period: WrappedPeriod,
            availablePeriods: List<WrappedPeriod>,
        ): WrappedReport? {
            val fromMs = when (period) {
                WrappedPeriod.AllTime -> 0L
                is WrappedPeriod.Year -> LocalDateTime.of(period.year, 1, 1, 0, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
            }
            val toMs = when (period) {
                WrappedPeriod.AllTime -> Long.MAX_VALUE
                is WrappedPeriod.Year -> LocalDateTime.of(period.year, 12, 31, 23, 59, 59).toInstant(ZoneOffset.UTC).toEpochMilli()
            }
            val totals = runCatching { database.listeningTotals(fromMs, toMs).first() }.getOrNull() ?: return null
            val topSongStats = runCatching { database.mostPlayedSongsStats(fromMs, limit = 20, toTimeStamp = toMs).first() }.getOrElse { emptyList() }
            val topSongsFull = runCatching { database.mostPlayedSongs(fromMs, limit = 20, toTimeStamp = toMs).first() }.getOrElse { emptyList() }
            val artistsBySongId = topSongsFull.associate { song -> song.id to song.artists.joinToString { it.name } }
            val topArtistsDb = runCatching { database.mostPlayedArtists(fromMs, limit = 20, toTimeStamp = toMs).first() }.getOrElse { emptyList() }
            val topAlbumsDb = runCatching { database.mostPlayedAlbums(fromMs, limit = 20, toTimeStamp = toMs).first() }.getOrElse { emptyList() }

            if (totals.totalTimeListened <= 0L && topSongStats.isEmpty() && topArtistsDb.isEmpty()) return null

            val topSongs = topSongStats.map { s ->
                WrappedMediaItem(
                    id = s.id,
                    title = s.title,
                    subtitle = artistsBySongId[s.id].orEmpty(),
                    artworkUrl = s.thumbnailUrl,
                    listeningMs = s.timeListened ?: 0L,
                    playCount = s.songCountListened.toLong(),
                    targetId = s.id,
                )
            }
            val topArtists = topArtistsDb.filter { it.artist.blockedAt == null }.map { a ->
                WrappedMediaItem(
                    id = a.id,
                    title = a.artist.name,
                    artworkUrl = a.artist.thumbnailUrl,
                    listeningMs = a.timeListened?.toLong() ?: 0L,
                    playCount = a.songCount.toLong(),
                    uniqueSongs = a.songCount,
                    targetId = a.id,
                )
            }
            val topAlbums = topAlbumsDb.filter { album -> album.artists.none { it.blockedAt != null } }.map { al ->
                WrappedMediaItem(
                    id = al.id,
                    title = al.album.title,
                    subtitle = al.artists.joinToString { it.name },
                    artworkUrl = al.album.thumbnailUrl,
                    listeningMs = al.timeListened?.toLong() ?: 0L,
                    playCount = al.songCountListened?.toLong() ?: 0L,
                    targetId = al.id,
                )
            }

            return WrappedEngine.build(
                WrappedInputData(
                    period = period,
                    availablePeriods = availablePeriods,
                    totalListeningMs = totals.totalTimeListened,
                    totalPlays = totals.totalPlayCount.toLong(),
                    uniqueSongs = topSongs.size,
                    uniqueArtists = topArtists.size,
                    uniqueAlbums = topAlbums.size,
                    topSongs = topSongs,
                    topArtists = topArtists,
                    topAlbums = topAlbums,
                    dailyListening = emptyList(),
                    hourlyListeningMs = LongArray(24),
                    weekdayListeningMs = emptyMap(),
                ),
            )
        }

        private fun emptyReport(
            period: WrappedPeriod,
            availablePeriods: List<WrappedPeriod> = listOf(period, WrappedPeriod.AllTime).distinct(),
        ): WrappedReport =
            WrappedEngine.build(
                WrappedInputData(
                    period = period,
                    availablePeriods = availablePeriods,
                    totalListeningMs = 0L,
                    totalPlays = 0L,
                    uniqueSongs = 0,
                    uniqueArtists = 0,
                    uniqueAlbums = 0,
                    topSongs = emptyList(),
                    topArtists = emptyList(),
                    topAlbums = emptyList(),
                    dailyListening = emptyList(),
                    hourlyListeningMs = LongArray(24),
                    weekdayListeningMs = emptyMap(),
                ),
            )
    }

private fun WrappedPeriod.toEpochRange(zoneId: ZoneId): AndroidStatisticsEpochRange =
    when (this) {
        WrappedPeriod.AllTime -> AndroidStatisticsEpochRange()
        is WrappedPeriod.Year -> {
            val from = LocalDate.of(year, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            AndroidStatisticsEpochRange(fromEpochMs = from, toEpochMs = to)
        }
    }

private fun AndroidStatisticsMedia.toWrappedMedia(): WrappedMediaItem =
    WrappedMediaItem(
        id = target?.id ?: stableId,
        title = title,
        subtitle = subtitle.orEmpty(),
        artworkUrl = artworkUrl,
        listeningMs = listeningMs,
        playCount = playCount,
        uniqueSongs = uniqueSongs,
        targetId = target?.id,
    )

sealed interface YearInMusicUiState {
    data object Loading : YearInMusicUiState

    @Immutable
    data class Content(
        val report: WrappedReport,
    ) : YearInMusicUiState
}
