/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.statistics.wrapped

import androidx.compose.runtime.Immutable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

@Immutable
sealed interface WrappedPeriod {
    val displayLabel: String
    val shortBadge: String

    @Immutable
    data class Year(val year: Int) : WrappedPeriod {
        override val displayLabel: String = "$year Wrapped"
        override val shortBadge: String = year.toString()
    }

    @Immutable
    data object AllTime : WrappedPeriod {
        override val displayLabel: String = "All-Time Wrapped"
        override val shortBadge: String = "ALL TIME"
    }
}

@Immutable
data class WrappedMediaItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String? = null,
    val listeningMs: Long = 0L,
    val playCount: Long = 0L,
    val uniqueSongs: Int = 0,
    val targetId: String? = null,
) {
    val minutes: Long
        get() = (listeningMs / 60_000L).coerceAtLeast(if (listeningMs > 0L) 1L else 0L)
}

@Immutable
data class WrappedIntroTrack(
    val track: WrappedMediaItem,
    val playedDateLabel: String,
)

@Immutable
data class WrappedDayPeak(
    val date: LocalDate,
    val dateLabel: String,
    val listeningMs: Long,
    val playCount: Long,
) {
    val minutes: Long
        get() = (listeningMs / 60_000L).coerceAtLeast(if (listeningMs > 0L) 1L else 0L)
}

@Immutable
data class WrappedMonthBucket(
    val month: Month,
    val shortLabel: String,
    val listeningMs: Long,
)

@Immutable
data class WrappedHourBucket(
    val hour: Int,
    val label: String,
    val listeningMs: Long,
)

@Immutable
data class WrappedWeekdayBucket(
    val dayOfWeek: DayOfWeek,
    val shortLabel: String,
    val fullLabel: String,
    val listeningMs: Long,
)

@Immutable
data class WrappedComparison(
    val headline: String,
    val detail: String,
)

enum class WrappedRarityTier(
    val label: String,
    val subtitle: String,
    val accentHex: Long,
) {
    MYTHIC("MYTHIC", "Top Obsession", 0xFFFF2D78L),
    PLATINUM("PLATINUM", "Inner Circle", 0xFF38BDF8L),
    GOLD("GOLD", "Heavy Rotation", 0xFFF59E0BL),
    SILVER("SILVER", "Trusted Favorite", 0xFFA78BFAL),
    FOIL("FOIL", "Rising Star", 0xFF1ED760L),
}

/** 2026 Wrapped collectible Top Artist Trading Card. */
@Immutable
data class WrappedArtistCard(
    val rank: Int,
    val artist: WrappedMediaItem,
    val sharePercent: Int,
    val rarity: WrappedRarityTier,
    val devotionBadge: String,
    val serialCode: String,
)

/** 2026 Wrapped relationship-inspired Sound Status. */
@Immutable
data class WrappedSoundStatus(
    val statusTitle: String,
    val tagline: String,
    val description: String,
    val loyaltyPercent: Int,
    val replayRate: Double,
    val badgeLabel: String,
)

/** 2026 Wrapped atmospheric Listening Place. */
@Immutable
data class WrappedListeningPlace(
    val name: String,
    val regionTag: String,
    val description: String,
    val peakTimeWindow: String,
    val peakHourLabel: String,
    val peakDayLabel: String,
    val accentPrimaryHex: Long,
    val accentSecondaryHex: Long,
)

/** 2026 Wrapped "Your Year as a Book" cover & metadata. */
@Immutable
data class WrappedYearBook(
    val title: String,
    val subtitle: String,
    val editionLabel: String,
    val chapterOne: String,
    val chapterTwo: String,
    val chapterThree: String,
    val coverPrimaryHex: Long,
    val coverAccentHex: Long,
)

/** Deterministic Listening Personality archetype + 4-letter audio code. */
@Immutable
data class WrappedPersonality(
    val code: String,
    val title: String,
    val description: String,
    val traits: List<String>,
)

/** Interactive "Guess Your #1 Song" quiz slide data. */
@Immutable
data class WrappedQuiz(
    val prompt: String,
    val options: List<WrappedMediaItem>,
    val correctSongId: String,
)

/** 2026 Wrapped thermal-style Listening Receipt line item. */
@Immutable
data class WrappedReceiptLine(
    val index: Int,
    val title: String,
    val subtitle: String,
    val durationLabel: String,
    val playsLabel: String,
)

enum class WrappedStoryTheme(
    val id: String,
    val label: String,
    val backgroundStartHex: Long,
    val backgroundEndHex: Long,
    val accentHex: Long,
    val secondaryAccentHex: Long,
    val onBackgroundHex: Long,
    val contourHex: Long,
) {
    TOPOGRAPHIC_2026(
        id = "topographic_2026",
        label = "Topographic",
        backgroundStartHex = 0xFF0A0D12L,
        backgroundEndHex = 0xFF1A1026L,
        accentHex = 0xFFFF2D78L,
        secondaryAccentHex = 0xFF1ED760L,
        onBackgroundHex = 0xFFFFF8F0L,
        contourHex = 0xFF34D399L,
    ),
    OBSIDIAN_FOIL(
        id = "obsidian_foil",
        label = "Obsidian",
        backgroundStartHex = 0xFF09090BL,
        backgroundEndHex = 0xFF18181BL,
        accentHex = 0xFFF5F5F4L,
        secondaryAccentHex = 0xFFFF3B6BL,
        onBackgroundHex = 0xFFFFFFFFL,
        contourHex = 0xFF71717AL,
    ),
    ACID_PULSE(
        id = "acid_pulse",
        label = "Acid Lime",
        backgroundStartHex = 0xFF0D1408L,
        backgroundEndHex = 0xFF1B2B0AL,
        accentHex = 0xFFD9FF3FL,
        secondaryAccentHex = 0xFF22D3EEL,
        onBackgroundHex = 0xFFF7FEE7L,
        contourHex = 0xFFA3E635L,
    ),
    WARM_EARTH(
        id = "warm_earth",
        label = "Terra",
        backgroundStartHex = 0xFF1C110AL,
        backgroundEndHex = 0xFF33180DL,
        accentHex = 0xFFFF8A3DL,
        secondaryAccentHex = 0xFFFDE047L,
        onBackgroundHex = 0xFFFFF7EDL,
        contourHex = 0xFFFB923CL,
    ),
    MIDNIGHT_GLOBE(
        id = "midnight_globe",
        label = "Cobalt",
        backgroundStartHex = 0xFF071124L,
        backgroundEndHex = 0xFF132248L,
        accentHex = 0xFF38BDF8L,
        secondaryAccentHex = 0xFFC084FCL,
        onBackgroundHex = 0xFFF0F9FFL,
        contourHex = 0xFF60A5FAL,
    ),
}

enum class WrappedSlideKind {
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

@Immutable
data class WrappedDayInput(
    val date: LocalDate,
    val listeningMs: Long,
    val playCount: Long,
)

@Immutable
data class WrappedInputData(
    val period: WrappedPeriod,
    val availablePeriods: List<WrappedPeriod>,
    val totalListeningMs: Long,
    val totalPlays: Long,
    val uniqueSongs: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val topSongs: List<WrappedMediaItem>,
    val topArtists: List<WrappedMediaItem>,
    val topAlbums: List<WrappedMediaItem>,
    val dailyListening: List<WrappedDayInput>,
    val hourlyListeningMs: LongArray, // length 24
    val weekdayListeningMs: Map<DayOfWeek, Long>,
    val introTrack: WrappedIntroTrack? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WrappedInputData) return false
        return period == other.period &&
            availablePeriods == other.availablePeriods &&
            totalListeningMs == other.totalListeningMs &&
            totalPlays == other.totalPlays &&
            uniqueSongs == other.uniqueSongs &&
            uniqueArtists == other.uniqueArtists &&
            uniqueAlbums == other.uniqueAlbums &&
            topSongs == other.topSongs &&
            topArtists == other.topArtists &&
            topAlbums == other.topAlbums &&
            dailyListening == other.dailyListening &&
            hourlyListeningMs.contentEquals(other.hourlyListeningMs) &&
            weekdayListeningMs == other.weekdayListeningMs &&
            introTrack == other.introTrack
    }

    override fun hashCode(): Int {
        var result = period.hashCode()
        result = 31 * result + availablePeriods.hashCode()
        result = 31 * result + totalListeningMs.hashCode()
        result = 31 * result + totalPlays.hashCode()
        result = 31 * result + uniqueSongs
        result = 31 * result + uniqueArtists
        result = 31 * result + uniqueAlbums
        result = 31 * result + topSongs.hashCode()
        result = 31 * result + topArtists.hashCode()
        result = 31 * result + topAlbums.hashCode()
        result = 31 * result + dailyListening.hashCode()
        result = 31 * result + hourlyListeningMs.contentHashCode()
        result = 31 * result + weekdayListeningMs.hashCode()
        result = 31 * result + (introTrack?.hashCode() ?: 0)
        return result
    }
}

@Immutable
data class WrappedReport(
    val period: WrappedPeriod,
    val availablePeriods: List<WrappedPeriod>,
    val hasData: Boolean,
    val totalListeningMs: Long,
    val totalMinutes: Long,
    val totalHours: Double,
    val totalPlays: Long,
    val uniqueSongs: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val activeDays: Int,
    val longestStreakDays: Int,
    val peakDay: WrappedDayPeak?,
    val comparison: WrappedComparison,
    val introTrack: WrappedIntroTrack?,
    val topSongs: List<WrappedMediaItem>,
    val topArtists: List<WrappedMediaItem>,
    val topAlbums: List<WrappedMediaItem>,
    val artistCards: List<WrappedArtistCard>,
    val hourlyBuckets: List<WrappedHourBucket>,
    val weekdayBuckets: List<WrappedWeekdayBucket>,
    val monthlyBuckets: List<WrappedMonthBucket>,
    val peakMonthLabel: String?,
    val soundStatus: WrappedSoundStatus,
    val listeningPlace: WrappedListeningPlace,
    val yearBook: WrappedYearBook,
    val personality: WrappedPersonality,
    val topSongQuiz: WrappedQuiz?,
    val receiptSongs: List<WrappedReceiptLine>,
    val receiptArtists: List<WrappedReceiptLine>,
    val receiptAlbums: List<WrappedReceiptLine>,
    val slides: List<WrappedSlideKind>,
) {
    val topSong: WrappedMediaItem? get() = topSongs.firstOrNull()
    val topArtist: WrappedMediaItem? get() = topArtists.firstOrNull()
    val topAlbum: WrappedMediaItem? get() = topAlbums.firstOrNull()
}
