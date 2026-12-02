/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.statistics.wrapped

import java.time.DayOfWeek
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure deterministic analytics engine powering ArchiveTune Wrapped (2026 edition).
 *
 * Computes all Wrapped story insights directly from authoritative audible-time statistics
 * without requiring network calls, reflection, or platform-specific APIs.
 */
object WrappedEngine {
    private val peakDateFormatter = DateTimeFormatter.ofPattern("MMMM d", Locale.US)

    fun build(input: WrappedInputData): WrappedReport {
        val hasData = input.totalListeningMs > 0L ||
            input.totalPlays > 0L ||
            input.topSongs.isNotEmpty() ||
            input.topArtists.isNotEmpty()

        val totalMinutes = if (input.totalListeningMs > 0L) {
            (input.totalListeningMs / 60_000L).coerceAtLeast(1L)
        } else {
            0L
        }
        val totalHours = input.totalListeningMs / 3_600_000.0

        val activeDaysList = input.dailyListening
            .filter { it.listeningMs > 0L || it.playCount > 0L }
            .sortedBy { it.date }
        val activeDays = activeDaysList.size
        val longestStreak = computeLongestStreakDays(activeDaysList)
        val peakDay = activeDaysList
            .maxWithOrNull(compareBy<WrappedDayInput> { it.listeningMs }.thenBy { it.playCount })
            ?.let {
                WrappedDayPeak(
                    date = it.date,
                    dateLabel = it.date.format(peakDateFormatter),
                    listeningMs = it.listeningMs,
                    playCount = it.playCount,
                )
            }

        val hoursArray = LongArray(24) { idx ->
            if (idx < input.hourlyListeningMs.size) input.hourlyListeningMs[idx].coerceAtLeast(0L) else 0L
        }
        val hourlyBuckets = (0..23).map { hour ->
            WrappedHourBucket(
                hour = hour,
                label = formatHourShort(hour),
                listeningMs = hoursArray[hour],
            )
        }

        val orderedDays = listOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
            DayOfWeek.SUNDAY,
        )
        val weekdayBuckets = orderedDays.map { dow ->
            WrappedWeekdayBucket(
                dayOfWeek = dow,
                shortLabel = dow.getDisplayName(TextStyle.SHORT, Locale.US),
                fullLabel = dow.getDisplayName(TextStyle.FULL, Locale.US),
                listeningMs = (input.weekdayListeningMs[dow] ?: 0L).coerceAtLeast(0L),
            )
        }

        val monthTotals = LongArray(12)
        activeDaysList.forEach { day ->
            monthTotals[day.date.monthValue - 1] += day.listeningMs
        }
        val monthlyBuckets = Month.entries.mapIndexed { idx, month ->
            WrappedMonthBucket(
                month = month,
                shortLabel = month.getDisplayName(TextStyle.SHORT, Locale.US),
                listeningMs = monthTotals[idx],
            )
        }
        val peakMonth = monthlyBuckets.filter { it.listeningMs > 0L }.maxByOrNull { it.listeningMs }

        val topSongs = input.topSongs.take(20)
        val topArtists = input.topArtists.take(20)
        val topAlbums = input.topAlbums.take(20)

        val artistCards = buildArtistCards(
            topArtists = topArtists.take(5),
            totalListeningMs = input.totalListeningMs,
            period = input.period,
        )
        val comparison = buildComparison(totalMinutes, totalHours, input.totalPlays)
        val soundStatus = buildSoundStatus(
            totalListeningMs = input.totalListeningMs,
            totalPlays = input.totalPlays,
            uniqueSongs = input.uniqueSongs,
            uniqueArtists = input.uniqueArtists,
            topArtist = topArtists.firstOrNull(),
            topSong = topSongs.firstOrNull(),
        )
        val listeningPlace = buildListeningPlace(
            hoursArray = hoursArray,
            weekdayBuckets = weekdayBuckets,
            totalMinutes = totalMinutes,
            uniqueArtists = input.uniqueArtists,
        )
        val personality = buildPersonality(
            hoursArray = hoursArray,
            weekdayBuckets = weekdayBuckets,
            totalListeningMs = input.totalListeningMs,
            totalPlays = input.totalPlays,
            uniqueSongs = input.uniqueSongs,
            uniqueArtists = input.uniqueArtists,
            uniqueAlbums = input.uniqueAlbums,
            topArtist = topArtists.firstOrNull(),
        )
        val yearBook = buildYearBook(
            period = input.period,
            topSong = topSongs.firstOrNull(),
            topArtist = topArtists.firstOrNull(),
            topAlbum = topAlbums.firstOrNull(),
            listeningPlace = listeningPlace,
            soundStatus = soundStatus,
            totalMinutes = totalMinutes,
            peakMonthName = peakMonth?.month?.getDisplayName(TextStyle.FULL, Locale.US),
        )
        val quiz = buildTopSongQuiz(topSongs, input.period)

        val receiptSongs = topSongs.take(15).mapIndexed { i, item ->
            WrappedReceiptLine(
                index = i + 1,
                title = item.title,
                subtitle = item.subtitle.ifBlank { "Unknown Artist" },
                durationLabel = formatDurationCompact(item.listeningMs),
                playsLabel = "${item.playCount}x",
            )
        }
        val receiptArtists = topArtists.take(15).mapIndexed { i, item ->
            WrappedReceiptLine(
                index = i + 1,
                title = item.title,
                subtitle = if (item.uniqueSongs > 0) "${item.uniqueSongs} tracks" else "${item.playCount} plays",
                durationLabel = formatDurationCompact(item.listeningMs),
                playsLabel = "${item.playCount}x",
            )
        }
        val receiptAlbums = topAlbums.take(15).mapIndexed { i, item ->
            WrappedReceiptLine(
                index = i + 1,
                title = item.title,
                subtitle = item.subtitle.ifBlank { "Album" },
                durationLabel = formatDurationCompact(item.listeningMs),
                playsLabel = "${item.playCount}x",
            )
        }

        val slides = buildSlideDeck(
            hasData = hasData,
            hasIntroTrack = input.introTrack != null,
            hasQuiz = quiz != null,
            hasSongs = topSongs.isNotEmpty(),
            hasArtists = artistCards.isNotEmpty(),
        )

        return WrappedReport(
            period = input.period,
            availablePeriods = input.availablePeriods.ifEmpty { listOf(input.period) },
            hasData = hasData,
            totalListeningMs = input.totalListeningMs,
            totalMinutes = totalMinutes,
            totalHours = totalHours,
            totalPlays = input.totalPlays,
            uniqueSongs = input.uniqueSongs,
            uniqueArtists = input.uniqueArtists,
            uniqueAlbums = input.uniqueAlbums,
            activeDays = activeDays,
            longestStreakDays = longestStreak,
            peakDay = peakDay,
            comparison = comparison,
            introTrack = input.introTrack,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            artistCards = artistCards,
            hourlyBuckets = hourlyBuckets,
            weekdayBuckets = weekdayBuckets,
            monthlyBuckets = monthlyBuckets,
            peakMonthLabel = peakMonth?.month?.getDisplayName(TextStyle.FULL, Locale.US),
            soundStatus = soundStatus,
            listeningPlace = listeningPlace,
            yearBook = yearBook,
            personality = personality,
            topSongQuiz = quiz,
            receiptSongs = receiptSongs,
            receiptArtists = receiptArtists,
            receiptAlbums = receiptAlbums,
            slides = slides,
        )
    }

    private fun buildSlideDeck(
        hasData: Boolean,
        hasIntroTrack: Boolean,
        hasQuiz: Boolean,
        hasSongs: Boolean,
        hasArtists: Boolean,
    ): List<WrappedSlideKind> {
        if (!hasData) return listOf(WrappedSlideKind.INTRO)
        return buildList {
            add(WrappedSlideKind.INTRO)
            if (hasIntroTrack) add(WrappedSlideKind.INTRO_TRACK)
            add(WrappedSlideKind.MINUTES_AND_STREAK)
            add(WrappedSlideKind.SOUND_STATUS)
            if (hasQuiz) add(WrappedSlideKind.TOP_SONG_QUIZ)
            if (hasSongs) {
                add(WrappedSlideKind.TOP_SONG_SPOTLIGHT)
                add(WrappedSlideKind.TOP_SONGS_LIST)
            }
            if (hasArtists) add(WrappedSlideKind.ARTIST_TRADING_CARDS)
            add(WrappedSlideKind.LISTENING_PLACE)
            add(WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS)
            add(WrappedSlideKind.PERSONALITY_AND_SUMMARY)
        }
    }

    internal fun computeLongestStreakDays(sortedActiveDays: List<WrappedDayInput>): Int {
        if (sortedActiveDays.isEmpty()) return 0
        var best = 1
        var current = 1
        for (i in 1 until sortedActiveDays.size) {
            val prev = sortedActiveDays[i - 1].date
            val curr = sortedActiveDays[i].date
            val gap = ChronoUnit.DAYS.between(prev, curr)
            when {
                gap == 0L -> continue
                gap == 1L -> {
                    current++
                    if (current > best) best = current
                }
                else -> current = 1
            }
        }
        return best
    }

    private fun buildArtistCards(
        topArtists: List<WrappedMediaItem>,
        totalListeningMs: Long,
        period: WrappedPeriod,
    ): List<WrappedArtistCard> {
        val safeTotal = max(totalListeningMs, 1L)
        val yearTag = when (period) {
            is WrappedPeriod.Year -> period.year.toString().takeLast(2)
            WrappedPeriod.AllTime -> "AT"
        }
        return topArtists.mapIndexed { index, artist ->
            val rank = index + 1
            val share = ((artist.listeningMs.toDouble() / safeTotal.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(1, 100)
            val rarity = when (rank) {
                1 -> WrappedRarityTier.MYTHIC
                2 -> WrappedRarityTier.PLATINUM
                3 -> WrappedRarityTier.GOLD
                4 -> WrappedRarityTier.SILVER
                else -> WrappedRarityTier.FOIL
            }
            val badge = when {
                rank == 1 && share >= 25 -> "Ultra Devotee · $share% of your sound"
                rank == 1 -> "Your #1 Headliner · $share% share"
                share >= 12 -> "Core Rotation · $share% share"
                else -> "Top $rank Essential · $share% share"
            }
            val codeHash = (abs(artist.title.hashCode()) % 900 + 100)
            WrappedArtistCard(
                rank = rank,
                artist = artist,
                sharePercent = share,
                rarity = rarity,
                devotionBadge = badge,
                serialCode = "AT$yearTag-0$rank-$codeHash",
            )
        }
    }

    private fun buildComparison(
        totalMinutes: Long,
        totalHours: Double,
        totalPlays: Long,
    ): WrappedComparison {
        val daysNonStop = totalHours / 24.0
        val flightsNycTokyo = totalHours / 14.0
        val movies = totalMinutes / 120.0
        return when {
            daysNonStop >= 7.0 -> WrappedComparison(
                headline = "${"%.1f".format(Locale.US, daysNonStop)} nonstop days",
                detail = "That's roughly ${flightsNycTokyo.roundToInt()} nonstop flights from New York to Tokyo.",
            )
            daysNonStop >= 1.5 -> WrappedComparison(
                headline = "${"%.1f".format(Locale.US, daysNonStop)} full days of sound",
                detail = "Enough listening time to sit through ${movies.roundToInt()} feature-length films back to back.",
            )
            movies >= 3.0 -> WrappedComparison(
                headline = "${movies.roundToInt()} full movies worth of music",
                detail = "Across $totalPlays counted plays — your speakers stayed warm.",
            )
            totalMinutes >= 60L -> WrappedComparison(
                headline = "${"%.1f".format(Locale.US, totalHours)} hours in the groove",
                detail = "That's ${totalMinutes / 3} full songs' worth of pure audible playback.",
            )
            else -> WrappedComparison(
                headline = "Just getting warmed up",
                detail = "Every great soundtrack starts with the first $totalMinutes minutes.",
            )
        }
    }

    private fun buildSoundStatus(
        totalListeningMs: Long,
        totalPlays: Long,
        uniqueSongs: Int,
        uniqueArtists: Int,
        topArtist: WrappedMediaItem?,
        topSong: WrappedMediaItem?,
    ): WrappedSoundStatus {
        val safeTotal = max(totalListeningMs, 1L)
        val topArtistShare = ((topArtist?.listeningMs ?: 0L).toDouble() / safeTotal.toDouble() * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        val replayRate = if (uniqueSongs > 0) totalPlays.toDouble() / uniqueSongs.toDouble() else 1.0
        val topSongShare = ((topSong?.listeningMs ?: 0L).toDouble() / safeTotal.toDouble() * 100.0)
            .roundToInt()
            .coerceIn(0, 100)

        return when {
            topArtistShare >= 32 || topSongShare >= 18 -> WrappedSoundStatus(
                statusTitle = "Head Over Heels",
                tagline = "Unapologetically devoted",
                description = "When a track clicks, you don't let go. Your #1 artist claimed $topArtistShare% of your entire listening time.",
                loyaltyPercent = topArtistShare,
                replayRate = replayRate,
                badgeLabel = "DEVOTED",
            )
            replayRate >= 4.0 -> WrappedSoundStatus(
                statusTitle = "Ride or Die",
                tagline = "Built for the repeat button",
                description = "You averaged ${"%.1f".format(Locale.US, replayRate)} plays per song — loyal to the tracks that earned a permanent spot.",
                loyaltyPercent = topArtistShare.coerceAtLeast(45),
                replayRate = replayRate,
                badgeLabel = "LOYAL LOOP",
            )
            uniqueArtists >= 40 && replayRate < 2.2 -> WrappedSoundStatus(
                statusTitle = "Playing the Field",
                tagline = "Always chasing the next obsession",
                description = "You crossed paths with $uniqueArtists different artists and $uniqueSongs unique tracks — curiosity ran the queue.",
                loyaltyPercent = topArtistShare,
                replayRate = replayRate,
                badgeLabel = "EXPLORER",
            )
            topArtistShare in 18..31 -> WrappedSoundStatus(
                statusTitle = "In a Committed Era",
                tagline = "Steady favorites, open mind",
                description = "You balanced deep loyalty to your core roster with fresh discoveries across $uniqueSongs unique songs.",
                loyaltyPercent = topArtistShare,
                replayRate = replayRate,
                badgeLabel = "COMMITTED",
            )
            replayRate < 1.8 -> WrappedSoundStatus(
                statusTitle = "Situationship",
                tagline = "Keeping the queue unpredictable",
                description = "No single track could tie you down for long — you floated across $uniqueSongs tracks like a late-night DJ.",
                loyaltyPercent = topArtistShare,
                replayRate = replayRate,
                badgeLabel = "SPONTANEOUS",
            )
            else -> WrappedSoundStatus(
                statusTitle = "Main Character Energy",
                tagline = "Curated to perfection",
                description = "With $uniqueArtists artists in rotation and a ${"%.1f".format(Locale.US, replayRate)}x replay factor, every session felt intentional.",
                loyaltyPercent = topArtistShare,
                replayRate = replayRate,
                badgeLabel = "CURATED",
            )
        }
    }

    private fun buildListeningPlace(
        hoursArray: LongArray,
        weekdayBuckets: List<WrappedWeekdayBucket>,
        totalMinutes: Long,
        uniqueArtists: Int,
    ): WrappedListeningPlace {
        val lateNight = (22..23).sumOf { hoursArray[it] } + (0..4).sumOf { hoursArray[it] }
        val morning = (5..11).sumOf { hoursArray[it] }
        val afternoon = (12..17).sumOf { hoursArray[it] }
        val evening = (18..21).sumOf { hoursArray[it] }

        val peakHour = hoursArray.indices.maxByOrNull { hoursArray[it] } ?: 20
        val peakDay = weekdayBuckets.maxByOrNull { it.listeningMs }?.fullLabel ?: "Friday"
        val weekendMs = weekdayBuckets
            .filter { it.dayOfWeek == DayOfWeek.FRIDAY || it.dayOfWeek == DayOfWeek.SATURDAY || it.dayOfWeek == DayOfWeek.SUNDAY }
            .sumOf { it.listeningMs }
        val totalWeekMs = max(weekdayBuckets.sumOf { it.listeningMs }, 1L)
        val weekendRatio = weekendMs.toDouble() / totalWeekMs.toDouble()

        val dominantBlock = listOf(
            "late" to lateNight,
            "morning" to morning,
            "afternoon" to afternoon,
            "evening" to evening,
        ).maxByOrNull { it.second }?.first ?: "evening"

        return when {
            dominantBlock == "late" && weekendRatio >= 0.45 -> WrappedListeningPlace(
                name = "Neon Rooftop at Midnight",
                regionTag = "AFTER-HOURS TERRACE",
                description = "City lights below, basslines up high. Your biggest sessions came alive after dark, peaking around ${formatHourLong(peakHour)} on ${peakDay}s.",
                peakTimeWindow = "Late Night (10 PM – 4 AM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFFFF2D78L,
                accentSecondaryHex = 0xFF7C3AEDL,
            )
            dominantBlock == "late" -> WrappedListeningPlace(
                name = "Quiet Late-Night Library",
                regionTag = "MIDNIGHT SANCTUARY",
                description = "Headphones on while the rest of the world slept. You locked into deep-focus listening around ${formatHourLong(peakHour)}.",
                peakTimeWindow = "After Hours (10 PM – 4 AM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFF38BDF8L,
                accentSecondaryHex = 0xFF6366F1L,
            )
            dominantBlock == "morning" -> WrappedListeningPlace(
                name = "Sunlit Corner Coffeehouse",
                regionTag = "FIRST-LIGHT STUDIO",
                description = "Fresh brew, crisp melodies, zero hesitation. You set the tone early, hitting your stride around ${formatHourLong(peakHour)} on ${peakDay}s.",
                peakTimeWindow = "Morning (5 AM – 11 AM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFFF59E0BL,
                accentSecondaryHex = 0xFFFB7185L,
            )
            dominantBlock == "afternoon" && uniqueArtists >= 20 -> WrappedListeningPlace(
                name = "Open-Air Coastal Highway",
                regionTag = "DAYLIGHT CRUISER",
                description = "Windows down, horizon wide. Your daytime queue kept moving through $uniqueArtists artists, peaking around ${formatHourLong(peakHour)}.",
                peakTimeWindow = "Afternoon (12 PM – 5 PM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFF1ED760L,
                accentSecondaryHex = 0xFF06B6D4L,
            )
            dominantBlock == "afternoon" -> WrappedListeningPlace(
                name = "Record Store Listening Booth",
                regionTag = "ANALOG ARCHIVE",
                description = "Focused midday sessions with zero filler. You dug deep into your favorites around ${formatHourLong(peakHour)} on ${peakDay}s.",
                peakTimeWindow = "Afternoon (12 PM – 5 PM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFFF97316L,
                accentSecondaryHex = 0xFFEAB308L,
            )
            weekendRatio >= 0.48 || totalMinutes >= 3_000L -> WrappedListeningPlace(
                name = "Golden-Hour Vinyl Lounge",
                regionTag = "SUNSET FREQUENCIES",
                description = "Warm glow, full speakers, peak vibes. Your soundtrack hit its crescendo around ${formatHourLong(peakHour)} on ${peakDay}s.",
                peakTimeWindow = "Evening (6 PM – 9 PM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFFEC4899L,
                accentSecondaryHex = 0xFFF59E0BL,
            )
            else -> WrappedListeningPlace(
                name = "Rainy Window Soundstage",
                regionTag = "EVENING ESCAPE",
                description = "Dusk settled in and the volume went up. Evening sessions around ${formatHourLong(peakHour)} carried your year.",
                peakTimeWindow = "Evening (6 PM – 9 PM)",
                peakHourLabel = formatHourLong(peakHour),
                peakDayLabel = peakDay,
                accentPrimaryHex = 0xFFA855F7L,
                accentSecondaryHex = 0xFF38BDF8L,
            )
        }
    }

    private fun buildPersonality(
        hoursArray: LongArray,
        weekdayBuckets: List<WrappedWeekdayBucket>,
        totalListeningMs: Long,
        totalPlays: Long,
        uniqueSongs: Int,
        uniqueArtists: Int,
        uniqueAlbums: Int,
        topArtist: WrappedMediaItem?,
    ): WrappedPersonality {
        val lateNight = (22..23).sumOf { hoursArray[it] } + (0..4).sumOf { hoursArray[it] }
        val morning = (5..11).sumOf { hoursArray[it] }
        val totalHoursMs = max(hoursArray.sum(), 1L)
        val isNight = lateNight.toDouble() / totalHoursMs.toDouble() >= 0.30
        val isMorning = !isNight && morning.toDouble() / totalHoursMs.toDouble() >= 0.28

        val replayRate = if (uniqueSongs > 0) totalPlays.toDouble() / uniqueSongs.toDouble() else 1.0
        val isRepeater = replayRate >= 2.8

        val songsPerAlbum = if (uniqueAlbums > 0) uniqueSongs.toDouble() / uniqueAlbums.toDouble() else 1.0
        val isAlbumFocused = uniqueAlbums >= 2 && songsPerAlbum >= 2.2

        val weekendMs = weekdayBuckets
            .filter { it.dayOfWeek == DayOfWeek.SATURDAY || it.dayOfWeek == DayOfWeek.SUNDAY || it.dayOfWeek == DayOfWeek.FRIDAY }
            .sumOf { it.listeningMs }
        val totalWeekMs = max(weekdayBuckets.sumOf { it.listeningMs }, 1L)
        val isWeekendHeavy = weekendMs.toDouble() / totalWeekMs.toDouble() >= 0.45

        val c1 = when {
            isNight -> 'N' // Nocturnal
            isMorning -> 'D' // Dawn
            else -> 'S' // Solar / All-day
        }
        val c2 = if (isRepeater) 'L' else 'E' // Loop vs Explorer
        val c3 = if (isAlbumFocused) 'A' else 'T' // Album vs Track
        val c4 = if (isWeekendHeavy) 'W' else 'R' // Weekend vs Routine/Weekday
        val code = "$c1$c2$c3$c4"

        val topShare = ((topArtist?.listeningMs ?: 0L).toDouble() / max(totalListeningMs, 1L).toDouble() * 100.0).roundToInt()

        return when {
            isNight && isRepeater -> WrappedPersonality(
                code = code,
                title = "The Midnight Archivist",
                description = "Your best discoveries happen after sunset, and once a track enters your vault, you play it until every note feels like home.",
                traits = listOf("After-Hours Peak", "Deep Replay", if (isAlbumFocused) "Album Vault" else "Precision Queue", "High Devotion"),
            )
            isNight && !isRepeater -> WrappedPersonality(
                code = code,
                title = "The Nocturnal Nomad",
                description = "Late-night queues are your playground. You roam freely across $uniqueArtists artists, hunting for whatever hits right at midnight.",
                traits = listOf("Night Owl", "Wide Discovery", "Genre Fluid", "Fresh Ears"),
            )
            isMorning -> WrappedPersonality(
                code = code,
                title = "The Dawn Chaser",
                description = "Music powers your mornings before the day even gets loud. Bright starts, steady momentum, and crisp playlists define your year.",
                traits = listOf("Early Spark", if (isRepeater) "Signature Anthems" else "Morning Explorer", "Steady Rhythm", "Daylight Energy"),
            )
            isRepeater && topShare >= 25 -> WrappedPersonality(
                code = code,
                title = "The Loop Devotee",
                description = "Why fix perfection? You found your core sound and poured $topShare% of your listening straight into your #1 artist.",
                traits = listOf("Obsessive Replay", "Superfan Core", "Zero Skips", "Loyalty First"),
            )
            isAlbumFocused -> WrappedPersonality(
                code = code,
                title = "The Album Purist",
                description = "You don't just graze singles — you live inside full records, tracing tracklists from opener to closer across $uniqueAlbums albums.",
                traits = listOf("Full-Record Listener", "Deep Cuts", "Front-to-Back", "Curated Taste"),
            )
            isWeekendHeavy -> WrappedPersonality(
                code = code,
                title = "The Weekend Headliner",
                description = "When the week winds down, your speakers take center stage. Friday through Sunday is where your soundtrack peaks.",
                traits = listOf("Weekend Surge", "Big Sessions", "Social Energy", "Peak Volume"),
            )
            !isRepeater -> WrappedPersonality(
                code = code,
                title = "The Sonic Explorer",
                description = "You treated ArchiveTune like an endless map — sampling $uniqueSongs unique tracks across $uniqueArtists artists without looking back.",
                traits = listOf("Restless Curiosity", "Broad Palette", "Crate Digger", "Discovery Engine"),
            )
            else -> WrappedPersonality(
                code = code,
                title = "The Rhythm Architect",
                description = "Balanced, deliberate, and always dialed in. You built a soundtrack that matched every shift of your year.",
                traits = listOf("Daily Ritual", "Balanced Queue", "Focused Listening", "All-Season Flow"),
            )
        }
    }

    private fun buildYearBook(
        period: WrappedPeriod,
        topSong: WrappedMediaItem?,
        topArtist: WrappedMediaItem?,
        topAlbum: WrappedMediaItem?,
        listeningPlace: WrappedListeningPlace,
        soundStatus: WrappedSoundStatus,
        totalMinutes: Long,
        peakMonthName: String?,
    ): WrappedYearBook {
        val yearLabel = period.shortBadge
        val title = when {
            listeningPlace.name.contains("Midnight") || listeningPlace.name.contains("Late-Night") ->
                "After Hours in the Archive"
            soundStatus.statusTitle == "Head Over Heels" ->
                "Notes on Total Devotion"
            soundStatus.statusTitle == "Playing the Field" ->
                "Atlas of Uncharted Frequencies"
            totalMinutes >= 10_000L ->
                "The Endless Soundtrack"
            listeningPlace.name.contains("Coffeehouse") ->
                "First Light & Static"
            else ->
                "Chronicles of the Queue"
        }
        val subtitle = buildString {
            append("An Anthology of ")
            if (topArtist != null) {
                append(topArtist.title)
            } else {
                append("Your Sound")
            }
            if (peakMonthName != null) {
                append(" · Peak in $peakMonthName")
            }
        }
        return WrappedYearBook(
            title = title,
            subtitle = subtitle,
            editionLabel = "EDITION $yearLabel · VOL. I",
            chapterOne = topSong?.let { "Ch. 1 — \"${it.title}\"" } ?: "Ch. 1 — First Play",
            chapterTwo = topArtist?.let { "Ch. 2 — The ${it.title} Era" } ?: "Ch. 2 — Finding the Signal",
            chapterThree = topAlbum?.let { "Ch. 3 — Inside ${it.title}" } ?: "Ch. 3 — ${listeningPlace.name}",
            coverPrimaryHex = listeningPlace.accentPrimaryHex,
            coverAccentHex = listeningPlace.accentSecondaryHex,
        )
    }

    private fun buildTopSongQuiz(
        topSongs: List<WrappedMediaItem>,
        period: WrappedPeriod,
    ): WrappedQuiz? {
        if (topSongs.size < 2) return null
        val winner = topSongs.first()
        val candidates = topSongs.take(4)
        // Deterministic shuffle based on winner id + period so it doesn't put #1 always at index 0.
        val seed = abs(winner.id.hashCode() * 31 + period.shortBadge.hashCode())
        val rotated = candidates.indices
            .sortedBy { idx -> ((idx * 7 + seed) % candidates.size) * 10 + idx }
            .map { candidates[it] }
        return WrappedQuiz(
            prompt = "Before we reveal it — which track owned your ${period.shortBadge}?",
            options = rotated,
            correctSongId = winner.id,
        )
    }

    fun formatDurationCompact(ms: Long): String {
        val totalMinutes = (ms / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m"
            totalMinutes > 0L -> "${totalMinutes}m"
            ms > 0L -> "${(ms / 1_000L).coerceAtLeast(1L)}s"
            else -> "0m"
        }
    }

    fun formatHourShort(hour: Int): String = when (hour) {
        0 -> "12a"
        12 -> "12p"
        in 1..11 -> "${hour}a"
        else -> "${hour - 12}p"
    }

    fun formatHourLong(hour: Int): String = when (hour) {
        0 -> "12:00 AM"
        12 -> "12:00 PM"
        in 1..11 -> "$hour:00 AM"
        else -> "${hour - 12}:00 PM"
    }

    fun buildTextShareRecap(report: WrappedReport): String = buildString {
        appendLine("My ${report.period.displayLabel} on ArchiveTune")
        appendLine("━━━━━━━━━━━━━━━━━━━━")
        appendLine("Minutes listened: ${formatNumber(report.totalMinutes)} min (${report.totalPlays} plays)")
        report.topArtist?.let { appendLine("Top Artist: ${it.title} (${formatDurationCompact(it.listeningMs)})") }
        report.topSong?.let { appendLine("Top Song: ${it.title} — ${it.subtitle} (${it.playCount} plays)") }
        report.topAlbum?.let { appendLine("Top Album: ${it.title}") }
        appendLine("Sound Status: ${report.soundStatus.statusTitle}")
        appendLine("Listening Place: ${report.listeningPlace.name}")
        appendLine("Personality: ${report.personality.title} [${report.personality.code}]")
        if (report.topSongs.size > 1) {
            appendLine()
            appendLine("Top Songs:")
            report.topSongs.take(5).forEachIndexed { idx, song ->
                appendLine("${idx + 1}. ${song.title} — ${song.subtitle}")
            }
        }
    }.trim()

    fun formatNumber(value: Long): String = "%,d".format(Locale.US, value)
}
