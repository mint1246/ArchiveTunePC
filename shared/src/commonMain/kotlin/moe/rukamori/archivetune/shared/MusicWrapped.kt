/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class SharedWrappedPeriod(val displayLabel: String, val shortBadge: String, val days: Int?) {
    YEAR_2026("2026 Wrapped", "2026", 365),
    MONTHS_6("6-Month Wrapped", "6M", 180),
    MONTH_1("Monthly Wrapped", "30D", 30),
    ALL_TIME("All-Time Wrapped", "ALL TIME", null),
}

enum class SharedWrappedTheme(
    val id: String,
    val label: String,
    val bgStartHex: Long,
    val bgEndHex: Long,
    val accentHex: Long,
    val secondaryHex: Long,
    val fgHex: Long,
    val contourHex: Long,
) {
    TOPOGRAPHIC_2026("topographic_2026", "Topographic", 0xFF0A0D12L, 0xFF1A1026L, 0xFFFF2D78L, 0xFF1ED760L, 0xFFFFF8F0L, 0xFF34D399L),
    OBSIDIAN_FOIL("obsidian_foil", "Obsidian", 0xFF09090BL, 0xFF18181BL, 0xFFF5F5F4L, 0xFFFF3B6BL, 0xFFFFFFFFL, 0xFF71717AL),
    ACID_PULSE("acid_pulse", "Acid Lime", 0xFF0D1408L, 0xFF1B2B0AL, 0xFFD9FF3FL, 0xFF22D3EEL, 0xFFF7FEE7L, 0xFFA3E635L),
    WARM_EARTH("warm_earth", "Terra", 0xFF1C110AL, 0xFF33180DL, 0xFFFF8A3DL, 0xFFFDE047L, 0xFFFFF7EDL, 0xFFFB923CL),
    MIDNIGHT_GLOBE("midnight_globe", "Cobalt", 0xFF071124L, 0xFF132248L, 0xFF38BDF8L, 0xFFC084FCL, 0xFFF0F9FFL, 0xFF60A5FAL),
}

enum class SharedWrappedSlide {
    INTRO,
    INTRO_TRACK,
    MINUTES_AND_STREAK,
    SOUND_STATUS,
    TOP_SONG_QUIZ,
    TOP_SONG_SPOTLIGHT,
    TOP_SONGS_LIST,
    ARTIST_TRADING_CARDS,
    LISTENING_PLACE,
    YEAR_AS_BOOK_AND_ALBUMS,
    PERSONALITY_AND_SUMMARY,
}

enum class SharedRarityTier(val label: String, val accentHex: Long) {
    MYTHIC("MYTHIC", 0xFFFF2D78L),
    PLATINUM("PLATINUM", 0xFF38BDF8L),
    GOLD("GOLD", 0xFFF59E0BL),
    SILVER("SILVER", 0xFFA78BFAL),
    FOIL("FOIL", 0xFF1ED760L),
}

data class SharedArtistCard(
    val rank: Int,
    val artist: MusicRankedItem,
    val sharePercent: Int,
    val rarity: SharedRarityTier,
    val devotionBadge: String,
    val serialCode: String,
)

data class SharedSoundStatus(
    val statusTitle: String,
    val tagline: String,
    val description: String,
    val loyaltyPercent: Int,
    val replayRate: Double,
    val badgeLabel: String,
)

data class SharedListeningPlace(
    val name: String,
    val regionTag: String,
    val description: String,
    val peakTimeWindow: String,
    val peakHourLabel: String,
    val peakDayLabel: String,
)

data class SharedYearBook(
    val title: String,
    val subtitle: String,
    val editionLabel: String,
    val chapterOne: String,
    val chapterTwo: String,
    val chapterThree: String,
)

data class SharedPersonality(
    val code: String,
    val title: String,
    val description: String,
    val traits: List<String>,
)

data class SharedQuiz(
    val prompt: String,
    val options: List<MusicRankedItem>,
    val correctSongId: String,
)

data class SharedReceiptLine(
    val index: Int,
    val title: String,
    val subtitle: String,
    val durationLabel: String,
    val playsLabel: String,
)

data class SharedWrappedReport(
    val period: SharedWrappedPeriod,
    val hasData: Boolean,
    val totalListeningMs: Long,
    val totalMinutes: Long,
    val totalPlays: Int,
    val uniqueSongs: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val activeDays: Int,
    val longestStreakDays: Int,
    val peakDayMinutes: Long,
    val comparisonHeadline: String,
    val comparisonDetail: String,
    val introTrack: MusicRankedItem?,
    val topSongs: List<MusicRankedItem>,
    val topArtists: List<MusicRankedItem>,
    val topAlbums: List<MusicRankedItem>,
    val artistCards: List<SharedArtistCard>,
    val hourlyMs: List<Long>, // length 24
    val soundStatus: SharedSoundStatus,
    val listeningPlace: SharedListeningPlace,
    val yearBook: SharedYearBook,
    val personality: SharedPersonality,
    val topSongQuiz: SharedQuiz?,
    val receiptSongs: List<SharedReceiptLine>,
    val receiptArtists: List<SharedReceiptLine>,
    val receiptAlbums: List<SharedReceiptLine>,
    val slides: List<SharedWrappedSlide>,
) {
    val topSong: MusicRankedItem? get() = topSongs.firstOrNull()
    val topArtist: MusicRankedItem? get() = topArtists.firstOrNull()
    val topAlbum: MusicRankedItem? get() = topAlbums.firstOrNull()
}

/** Platform-neutral 9:16 Story export payload rendered natively on iOS via UIKit / CoreGraphics. */
data class WrappedStoryCardPayload(
    val badge: String,
    val eyebrow: String,
    val headline: String,
    val subheadline: String,
    val detailLines: List<String>,
    val topArtists: List<String>,
    val topSongs: List<String>,
    val artworkUrl: String?,
    val footerLabel: String,
    val theme: SharedWrappedTheme,
    val fallbackShareText: String,
)

object MusicWrappedEngine {
    private val weekdayNames = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun build(
        data: MusicStatisticsStoreData,
        period: SharedWrappedPeriod,
        nowEpochMs: Long,
    ): SharedWrappedReport {
        val range = when (period) {
            SharedWrappedPeriod.YEAR_2026 -> MusicStatisticsRange.YEAR_1
            SharedWrappedPeriod.MONTHS_6 -> MusicStatisticsRange.MONTHS_6
            SharedWrappedPeriod.MONTH_1 -> MusicStatisticsRange.MONTH_1
            SharedWrappedPeriod.ALL_TIME -> MusicStatisticsRange.ALL_TIME
        }
        val overview = MusicStatisticsQuery.overview(data, range, nowEpochMs, topLimit = 20)
        val hasData = !overview.isEmpty
        val totalMinutes = if (overview.totalListeningMs > 0L) (overview.totalListeningMs / 60_000L).coerceAtLeast(1L) else 0L
        val totalHours = overview.totalListeningMs / 3_600_000.0

        val cutoff = period.days?.let { nowEpochMs - it.toLong() * 86_400_000L }
        val filteredEvents = if (cutoff == null) data.events else data.events.filter { it.epochMs >= cutoff }

        val dayBuckets = mutableMapOf<Long, Long>()
        val hourTotals = LongArray(24)
        val weekdayTotals = LongArray(7)
        filteredEvents.forEach { ev ->
            val dayKey = ev.epochMs / 86_400_000L
            dayBuckets[dayKey] = (dayBuckets[dayKey] ?: 0L) + ev.listeningMs
            if (ev.hourOfDay in 0..23) hourTotals[ev.hourOfDay] += ev.listeningMs
            if (ev.dayOfWeek in 0..6) weekdayTotals[ev.dayOfWeek] += ev.listeningMs
        }
        val sortedDays = dayBuckets.entries.filter { it.value > 0L }.map { it.key }.sorted()
        val longestStreak = computeStreak(sortedDays)
        val peakDayMs = dayBuckets.values.maxOrNull() ?: 0L
        val peakDayMinutes = if (peakDayMs > 0L) (peakDayMs / 60_000L).coerceAtLeast(1L) else 0L

        val introTrack = filteredEvents
            .minByOrNull { it.epochMs }
            ?.let { ev -> data.tracks[ev.trackId] }
            ?.let { stat ->
                MusicRankedItem(
                    id = stat.trackId,
                    title = stat.title,
                    subtitle = stat.artist,
                    artworkUrl = stat.artworkUrl,
                    listeningMs = stat.totalListeningMs,
                    playCount = stat.playCount,
                    track = MusicTrack(
                        id = stat.trackId,
                        title = stat.title,
                        artist = stat.artist,
                        artworkUrl = stat.artworkUrl,
                        durationMs = stat.durationMs,
                        artistId = stat.artistId,
                        albumId = stat.albumId,
                        albumName = stat.albumName,
                    ),
                )
            }

        val (compHead, compDetail) = buildComparison(totalMinutes, totalHours, overview.totalPlays)
        val artistCards = buildArtistCards(overview.topArtists.take(5), overview.totalListeningMs, period)
        val soundStatus = buildSoundStatus(
            totalListeningMs = overview.totalListeningMs,
            totalPlays = overview.totalPlays,
            uniqueSongs = overview.uniqueSongs,
            uniqueArtists = overview.uniqueArtists,
            topArtist = overview.topArtists.firstOrNull(),
            topSong = overview.topSongs.firstOrNull(),
        )
        val place = buildListeningPlace(hourTotals, weekdayTotals, totalMinutes, overview.uniqueArtists)
        val personality = buildPersonality(
            hourTotals = hourTotals,
            weekdayTotals = weekdayTotals,
            totalListeningMs = overview.totalListeningMs,
            totalPlays = overview.totalPlays,
            uniqueSongs = overview.uniqueSongs,
            uniqueArtists = overview.uniqueArtists,
            uniqueAlbums = overview.uniqueAlbums,
            topArtist = overview.topArtists.firstOrNull(),
        )
        val book = buildYearBook(period, overview.topSongs.firstOrNull(), overview.topArtists.firstOrNull(), overview.topAlbums.firstOrNull(), place, soundStatus, totalMinutes)
        val quiz = buildQuiz(overview.topSongs, period)

        val receiptSongs = overview.topSongs.take(15).mapIndexed { i, item ->
            SharedReceiptLine(i + 1, item.title, item.subtitle.ifBlank { "Artist" }, MusicStatisticsQuery.formatListeningTime(item.listeningMs), "${item.playCount}x")
        }
        val receiptArtists = overview.topArtists.take(15).mapIndexed { i, item ->
            SharedReceiptLine(i + 1, item.title, item.subtitle, MusicStatisticsQuery.formatListeningTime(item.listeningMs), "${item.playCount}x")
        }
        val receiptAlbums = overview.topAlbums.take(15).mapIndexed { i, item ->
            SharedReceiptLine(i + 1, item.title, item.subtitle, MusicStatisticsQuery.formatListeningTime(item.listeningMs), "${item.playCount}x")
        }

        val slides = if (!hasData) {
            listOf(SharedWrappedSlide.INTRO)
        } else {
            buildList {
                add(SharedWrappedSlide.INTRO)
                if (introTrack != null) add(SharedWrappedSlide.INTRO_TRACK)
                add(SharedWrappedSlide.MINUTES_AND_STREAK)
                add(SharedWrappedSlide.SOUND_STATUS)
                if (quiz != null) add(SharedWrappedSlide.TOP_SONG_QUIZ)
                if (overview.topSongs.isNotEmpty()) {
                    add(SharedWrappedSlide.TOP_SONG_SPOTLIGHT)
                    add(SharedWrappedSlide.TOP_SONGS_LIST)
                }
                if (artistCards.isNotEmpty()) add(SharedWrappedSlide.ARTIST_TRADING_CARDS)
                add(SharedWrappedSlide.LISTENING_PLACE)
                add(SharedWrappedSlide.YEAR_AS_BOOK_AND_ALBUMS)
                add(SharedWrappedSlide.PERSONALITY_AND_SUMMARY)
            }
        }

        return SharedWrappedReport(
            period = period,
            hasData = hasData,
            totalListeningMs = overview.totalListeningMs,
            totalMinutes = totalMinutes,
            totalPlays = overview.totalPlays,
            uniqueSongs = overview.uniqueSongs,
            uniqueArtists = overview.uniqueArtists,
            uniqueAlbums = overview.uniqueAlbums,
            activeDays = sortedDays.size,
            longestStreakDays = longestStreak,
            peakDayMinutes = peakDayMinutes,
            comparisonHeadline = compHead,
            comparisonDetail = compDetail,
            introTrack = introTrack,
            topSongs = overview.topSongs,
            topArtists = overview.topArtists,
            topAlbums = overview.topAlbums,
            artistCards = artistCards,
            hourlyMs = hourTotals.toList(),
            soundStatus = soundStatus,
            listeningPlace = place,
            yearBook = book,
            personality = personality,
            topSongQuiz = quiz,
            receiptSongs = receiptSongs,
            receiptArtists = receiptArtists,
            receiptAlbums = receiptAlbums,
            slides = slides,
        )
    }

    fun buildStoryPayload(
        report: SharedWrappedReport,
        slide: SharedWrappedSlide,
        theme: SharedWrappedTheme,
        selectedArtistIndex: Int = 0,
    ): WrappedStoryCardPayload {
        val textRecap = buildTextRecap(report)
        val badge = "ARCHIVETUNE · ${report.period.shortBadge} WRAPPED"
        val footer = "${report.period.displayLabel} · #ArchiveTuneWrapped"
        return when (slide) {
            SharedWrappedSlide.MINUTES_AND_STREAK -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "TOTAL AUDIBLE TIME",
                headline = "${formatNumber(report.totalMinutes)} MIN",
                subheadline = report.comparisonHeadline,
                detailLines = listOf(
                    report.comparisonDetail,
                    "Longest Streak: ${report.longestStreakDays} days (${report.activeDays} active days)",
                    "Unique Catalog: ${report.uniqueSongs} songs · ${report.uniqueArtists} artists",
                ),
                topArtists = emptyList(),
                topSongs = emptyList(),
                artworkUrl = report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
            SharedWrappedSlide.SOUND_STATUS -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "2026 SOUND STATUS · ${report.soundStatus.badgeLabel}",
                headline = report.soundStatus.statusTitle,
                subheadline = report.soundStatus.tagline,
                detailLines = listOf(
                    report.soundStatus.description,
                    "Top Artist Loyalty: ${report.soundStatus.loyaltyPercent}%",
                    "Replay Factor: ${formatTenths(report.soundStatus.replayRate)}x",
                ),
                topArtists = emptyList(),
                topSongs = emptyList(),
                artworkUrl = report.topArtist?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
            SharedWrappedSlide.ARTIST_TRADING_CARDS -> {
                val card = report.artistCards.getOrNull(selectedArtistIndex) ?: report.artistCards.firstOrNull()
                WrappedStoryCardPayload(
                    badge = badge,
                    eyebrow = "#${card?.rank ?: 1} ${card?.rarity?.label ?: "MYTHIC"} TRADING CARD · ${card?.serialCode.orEmpty()}",
                    headline = card?.artist?.title ?: "Top Artist",
                    subheadline = card?.devotionBadge.orEmpty(),
                    detailLines = listOf(
                        "Share of Year: ${card?.sharePercent ?: 0}%",
                        "Time Listened: ${MusicStatisticsQuery.formatListeningTime(card?.artist?.listeningMs ?: 0L)}",
                        "Plays: ${card?.artist?.playCount ?: 0}",
                    ),
                    topArtists = emptyList(),
                    topSongs = emptyList(),
                    artworkUrl = card?.artist?.artworkUrl,
                    footerLabel = footer,
                    theme = theme,
                    fallbackShareText = textRecap,
                )
            }
            SharedWrappedSlide.TOP_SONG_SPOTLIGHT, SharedWrappedSlide.TOP_SONG_QUIZ -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "YOUR #1 SONG OF ${report.period.shortBadge}",
                headline = report.topSong?.title ?: "Top Song",
                subheadline = report.topSong?.subtitle.orEmpty(),
                detailLines = listOf(
                    "Counted Plays: ${report.topSong?.playCount ?: 0}x",
                    "Audible Time: ${MusicStatisticsQuery.formatListeningTime(report.topSong?.listeningMs ?: 0L)}",
                ),
                topArtists = emptyList(),
                topSongs = emptyList(),
                artworkUrl = report.topSong?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
            SharedWrappedSlide.LISTENING_PLACE -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "2026 LISTENING PLACE · ${report.listeningPlace.regionTag}",
                headline = report.listeningPlace.name,
                subheadline = "${report.listeningPlace.peakHourLabel} · ${report.listeningPlace.peakDayLabel}s",
                detailLines = listOf(report.listeningPlace.description, report.listeningPlace.peakTimeWindow),
                topArtists = emptyList(),
                topSongs = emptyList(),
                artworkUrl = report.topArtist?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
            SharedWrappedSlide.YEAR_AS_BOOK_AND_ALBUMS -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "YOUR YEAR AS A BOOK · ${report.yearBook.editionLabel}",
                headline = report.yearBook.title,
                subheadline = report.yearBook.subtitle,
                detailLines = listOf(report.yearBook.chapterOne, report.yearBook.chapterTwo, report.yearBook.chapterThree),
                topArtists = emptyList(),
                topSongs = emptyList(),
                artworkUrl = report.topAlbum?.artworkUrl ?: report.topArtist?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
            else -> WrappedStoryCardPayload(
                badge = badge,
                eyebrow = "${report.personality.title} · [${report.personality.code}]",
                headline = "${formatNumber(report.totalMinutes)} MINUTES",
                subheadline = "${report.soundStatus.statusTitle} · ${report.listeningPlace.name}",
                detailLines = report.personality.traits,
                topArtists = report.topArtists.take(5).mapIndexed { i, a -> "${i + 1}. ${a.title}" },
                topSongs = report.topSongs.take(5).mapIndexed { i, s -> "${i + 1}. ${s.title}" },
                artworkUrl = report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl,
                footerLabel = footer,
                theme = theme,
                fallbackShareText = textRecap,
            )
        }
    }

    fun buildTextRecap(report: SharedWrappedReport): String = buildString {
        appendLine("My ${report.period.displayLabel} on ArchiveTune")
        appendLine("Minutes listened: ${formatNumber(report.totalMinutes)} min (${report.totalPlays} plays)")
        report.topArtist?.let { appendLine("Top Artist: ${it.title}") }
        report.topSong?.let { appendLine("Top Song: ${it.title} — ${it.subtitle}") }
        appendLine("Sound Status: ${report.soundStatus.statusTitle}")
        appendLine("Listening Place: ${report.listeningPlace.name}")
        appendLine("Personality: ${report.personality.title} [${report.personality.code}]")
    }.trim()

    fun formatNumber(value: Long): String {
        val raw = value.toString()
        if (raw.length <= 3) return raw
        return buildString {
            for (i in raw.indices) {
                if (i > 0 && (raw.length - i) % 3 == 0) append(',')
                append(raw[i])
            }
        }
    }

    fun formatTenths(value: Double): String {
        val scaled = (value * 10.0).roundToInt()
        return "${scaled / 10}.${abs(scaled % 10)}"
    }

    private fun computeStreak(sortedDays: List<Long>): Int {
        if (sortedDays.isEmpty()) return 0
        var best = 1
        var cur = 1
        for (i in 1 until sortedDays.size) {
            when (sortedDays[i] - sortedDays[i - 1]) {
                0L -> continue
                1L -> {
                    cur++
                    if (cur > best) best = cur
                }
                else -> cur = 1
            }
        }
        return best
    }

    private fun buildComparison(totalMinutes: Long, totalHours: Double, totalPlays: Int): Pair<String, String> {
        val daysNonStop = totalHours / 24.0
        val movies = totalMinutes / 120.0
        return when {
            daysNonStop >= 7.0 -> "${formatTenths(daysNonStop)} nonstop days" to "Roughly ${(totalHours / 14.0).roundToInt()} nonstop flights from New York to Tokyo."
            daysNonStop >= 1.5 -> "${formatTenths(daysNonStop)} full days of sound" to "Enough music for ${movies.roundToInt()} feature films back to back."
            movies >= 3.0 -> "${movies.roundToInt()} movies worth of music" to "Across $totalPlays counted plays — your queue never cooled down."
            totalMinutes >= 60L -> "${formatTenths(totalHours)} hours in the groove" to "Pure audible playback, pause-free and seek-proof."
            else -> "Just getting warmed up" to "Every great soundtrack starts with the first $totalMinutes minutes."
        }
    }

    private fun buildArtistCards(topArtists: List<MusicRankedItem>, totalMs: Long, period: SharedWrappedPeriod): List<SharedArtistCard> {
        val safeTotal = max(totalMs, 1L)
        val tag = period.shortBadge.takeLast(2)
        return topArtists.mapIndexed { idx, artist ->
            val rank = idx + 1
            val share = ((artist.listeningMs.toDouble() / safeTotal.toDouble()) * 100.0).roundToInt().coerceIn(1, 100)
            val rarity = when (rank) {
                1 -> SharedRarityTier.MYTHIC
                2 -> SharedRarityTier.PLATINUM
                3 -> SharedRarityTier.GOLD
                4 -> SharedRarityTier.SILVER
                else -> SharedRarityTier.FOIL
            }
            val badge = when {
                rank == 1 && share >= 25 -> "Ultra Devotee · $share% share"
                rank == 1 -> "Your #1 Headliner · $share% share"
                share >= 12 -> "Core Rotation · $share% share"
                else -> "Top $rank Essential · $share% share"
            }
            val code = (abs(artist.title.hashCode()) % 900 + 100)
            SharedArtistCard(rank, artist, share, rarity, badge, "AT$tag-0$rank-$code")
        }
    }

    private fun buildSoundStatus(
        totalListeningMs: Long,
        totalPlays: Int,
        uniqueSongs: Int,
        uniqueArtists: Int,
        topArtist: MusicRankedItem?,
        topSong: MusicRankedItem?,
    ): SharedSoundStatus {
        val safeTotal = max(totalListeningMs, 1L)
        val artistShare = ((topArtist?.listeningMs ?: 0L).toDouble() / safeTotal.toDouble() * 100.0).roundToInt().coerceIn(0, 100)
        val songShare = ((topSong?.listeningMs ?: 0L).toDouble() / safeTotal.toDouble() * 100.0).roundToInt().coerceIn(0, 100)
        val replay = if (uniqueSongs > 0) totalPlays.toDouble() / uniqueSongs.toDouble() else 1.0
        return when {
            artistShare >= 32 || songShare >= 18 -> SharedSoundStatus(
                "Head Over Heels",
                "Unapologetically devoted",
                "When a track hits, you stay locked in. Your #1 artist claimed $artistShare% of your listening time.",
                artistShare,
                replay,
                "DEVOTED",
            )
            replay >= 4.0 -> SharedSoundStatus(
                "Ride or Die",
                "Built for the repeat button",
                "You averaged ${formatTenths(replay)} plays per track — loyal to the songs that earned a permanent spot.",
                artistShare.coerceAtLeast(45),
                replay,
                "LOYAL LOOP",
            )
            uniqueArtists >= 30 && replay < 2.2 -> SharedSoundStatus(
                "Playing the Field",
                "Always chasing the next obsession",
                "You wandered through $uniqueArtists artists and $uniqueSongs tracks with endless curiosity.",
                artistShare,
                replay,
                "EXPLORER",
            )
            artistShare in 18..31 -> SharedSoundStatus(
                "In a Committed Era",
                "Steady favorites, open mind",
                "You balanced loyalty to your favorites with fresh finds across $uniqueSongs songs.",
                artistShare,
                replay,
                "COMMITTED",
            )
            else -> SharedSoundStatus(
                "Main Character Energy",
                "Curated to perfection",
                "Across $uniqueArtists artists and a ${formatTenths(replay)}x replay factor, every session felt intentional.",
                artistShare,
                replay,
                "CURATED",
            )
        }
    }

    private fun buildListeningPlace(
        hours: LongArray,
        weekdays: LongArray,
        totalMinutes: Long,
        uniqueArtists: Int,
    ): SharedListeningPlace {
        val late = hours[22] + hours[23] + hours[0] + hours[1] + hours[2] + hours[3] + hours[4]
        val morning = (5..11).sumOf { hours[it] }
        val afternoon = (12..17).sumOf { hours[it] }
        val evening = (18..21).sumOf { hours[it] }
        val peakHour = hours.indices.maxByOrNull { hours[it] } ?: 20
        val peakDayIdx = weekdays.indices.maxByOrNull { weekdays[it] } ?: 4
        val peakDay = weekdayNames[peakDayIdx]
        val weekendRatio = (weekdays[4] + weekdays[5] + weekdays[6]).toDouble() / max(weekdays.sum(), 1L).toDouble()
        val dominant = listOf("late" to late, "morning" to morning, "afternoon" to afternoon, "evening" to evening)
            .maxByOrNull { it.second }?.first ?: "evening"

        return when {
            dominant == "late" && weekendRatio >= 0.45 -> SharedListeningPlace(
                "Neon Rooftop at Midnight",
                "AFTER-HOURS TERRACE",
                "City lights below, basslines up high. Your biggest sessions peaked around ${formatHour(peakHour)} on ${peakDay}s.",
                "Late Night (10 PM – 4 AM)",
                formatHour(peakHour),
                peakDay,
            )
            dominant == "late" -> SharedListeningPlace(
                "Quiet Late-Night Library",
                "MIDNIGHT SANCTUARY",
                "Headphones on while the world slept. You locked into deep-focus listening around ${formatHour(peakHour)}.",
                "After Hours (10 PM – 4 AM)",
                formatHour(peakHour),
                peakDay,
            )
            dominant == "morning" -> SharedListeningPlace(
                "Sunlit Corner Coffeehouse",
                "FIRST-LIGHT STUDIO",
                "Fresh brew, crisp melodies, zero hesitation. You hit your stride around ${formatHour(peakHour)} on ${peakDay}s.",
                "Morning (5 AM – 11 AM)",
                formatHour(peakHour),
                peakDay,
            )
            dominant == "afternoon" && uniqueArtists >= 15 -> SharedListeningPlace(
                "Open-Air Coastal Highway",
                "DAYLIGHT CRUISER",
                "Windows down, horizon wide. Your queue cruised across $uniqueArtists artists around ${formatHour(peakHour)}.",
                "Afternoon (12 PM – 5 PM)",
                formatHour(peakHour),
                peakDay,
            )
            else -> SharedListeningPlace(
                "Golden-Hour Vinyl Lounge",
                "SUNSET FREQUENCIES",
                "Warm glow, full volume, peak vibes. Your soundtrack hit its crescendo around ${formatHour(peakHour)} on ${peakDay}s.",
                "Evening (6 PM – 9 PM)",
                formatHour(peakHour),
                peakDay,
            )
        }
    }

    private fun buildPersonality(
        hourTotals: LongArray,
        weekdayTotals: LongArray,
        totalListeningMs: Long,
        totalPlays: Int,
        uniqueSongs: Int,
        uniqueArtists: Int,
        uniqueAlbums: Int,
        topArtist: MusicRankedItem?,
    ): SharedPersonality {
        val late = hourTotals[22] + hourTotals[23] + hourTotals[0] + hourTotals[1] + hourTotals[2] + hourTotals[3] + hourTotals[4]
        val morning = (5..11).sumOf { hourTotals[it] }
        val totalH = max(hourTotals.sum(), 1L)
        val isNight = late.toDouble() / totalH.toDouble() >= 0.30
        val isMorning = !isNight && morning.toDouble() / totalH.toDouble() >= 0.28
        val replay = if (uniqueSongs > 0) totalPlays.toDouble() / uniqueSongs.toDouble() else 1.0
        val isRepeater = replay >= 2.8
        val isAlbumFocused = uniqueAlbums >= 2 && (uniqueSongs.toDouble() / uniqueAlbums.toDouble()) >= 2.2
        val isWeekend = (weekdayTotals[4] + weekdayTotals[5] + weekdayTotals[6]).toDouble() / max(weekdayTotals.sum(), 1L).toDouble() >= 0.45

        val code = "${if (isNight) 'N' else if (isMorning) 'D' else 'S'}${if (isRepeater) 'L' else 'E'}${if (isAlbumFocused) 'A' else 'T'}${if (isWeekend) 'W' else 'R'}"
        val topShare = ((topArtist?.listeningMs ?: 0L).toDouble() / max(totalListeningMs, 1L).toDouble() * 100.0).roundToInt()

        return when {
            isNight && isRepeater -> SharedPersonality(code, "The Midnight Archivist", "After-hours sessions and deep replays define your vault.", listOf("After-Hours Peak", "Deep Replay", "High Devotion", "Vault Curator"))
            isNight -> SharedPersonality(code, "The Nocturnal Nomad", "You roam freely across $uniqueArtists artists after dark.", listOf("Night Owl", "Wide Discovery", "Genre Fluid", "Fresh Ears"))
            isMorning -> SharedPersonality(code, "The Dawn Chaser", "Music powers your mornings before the day gets loud.", listOf("Early Spark", "Steady Rhythm", "Daylight Energy", "Crisp Starts"))
            isRepeater && topShare >= 25 -> SharedPersonality(code, "The Loop Devotee", "You poured $topShare% of your year straight into your #1 artist.", listOf("Obsessive Replay", "Superfan Core", "Zero Skips", "Loyalty First"))
            isAlbumFocused -> SharedPersonality(code, "The Album Purist", "You live inside full records across $uniqueAlbums albums.", listOf("Full-Record Listener", "Deep Cuts", "Front-to-Back", "Curated Taste"))
            else -> SharedPersonality(code, "The Rhythm Architect", "Balanced, deliberate, and dialed in through every chapter.", listOf("Daily Ritual", "Balanced Queue", "Focused Listening", "All-Season Flow"))
        }
    }

    private fun buildYearBook(
        period: SharedWrappedPeriod,
        topSong: MusicRankedItem?,
        topArtist: MusicRankedItem?,
        topAlbum: MusicRankedItem?,
        place: SharedListeningPlace,
        status: SharedSoundStatus,
        totalMinutes: Long,
    ): SharedYearBook {
        val title = when {
            place.name.contains("Midnight") || place.name.contains("Late-Night") -> "After Hours in the Archive"
            status.statusTitle == "Head Over Heels" -> "Notes on Total Devotion"
            totalMinutes >= 10_000L -> "The Endless Soundtrack"
            else -> "Chronicles of the Queue"
        }
        return SharedYearBook(
            title = title,
            subtitle = "An Anthology of ${topArtist?.title ?: "Your Sound"}",
            editionLabel = "EDITION ${period.shortBadge} · VOL. I",
            chapterOne = topSong?.let { "Ch. 1 — \"${it.title}\"" } ?: "Ch. 1 — First Play",
            chapterTwo = topArtist?.let { "Ch. 2 — The ${it.title} Era" } ?: "Ch. 2 — Finding the Signal",
            chapterThree = topAlbum?.let { "Ch. 3 — Inside ${it.title}" } ?: "Ch. 3 — ${place.name}",
        )
    }

    private fun buildQuiz(topSongs: List<MusicRankedItem>, period: SharedWrappedPeriod): SharedQuiz? {
        if (topSongs.size < 2) return null
        val winner = topSongs.first()
        val candidates = topSongs.take(4)
        val seed = abs(winner.id.hashCode() * 31 + period.shortBadge.hashCode())
        val ordered = candidates.indices
            .sortedBy { idx -> ((idx * 7 + seed) % candidates.size) * 10 + idx }
            .map { candidates[it] }
        return SharedQuiz("Before we reveal it — which track owned your ${period.shortBadge}?", ordered, winner.id)
    }

    private fun formatHour(hour: Int): String = when (hour) {
        0 -> "12:00 AM"
        12 -> "12:00 PM"
        in 1..11 -> "$hour:00 AM"
        else -> "${hour - 12}:00 PM"
    }
}
