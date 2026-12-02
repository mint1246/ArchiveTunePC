/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.statistics.wrapped

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate

class WrappedEngineTest {
    @Test
    fun `empty input builds safe empty report with intro slide only`() {
        val report = WrappedEngine.build(
            WrappedInputData(
                period = WrappedPeriod.Year(2026),
                availablePeriods = listOf(WrappedPeriod.Year(2026), WrappedPeriod.AllTime),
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

        assertFalse(report.hasData)
        assertEquals(0L, report.totalMinutes)
        assertEquals(0, report.longestStreakDays)
        assertEquals(listOf(WrappedSlideKind.INTRO), report.slides)
    }

    @Test
    fun `full year data computes streak peak day cards personality quiz receipts and 2026 slides`() {
        val hours = LongArray(24)
        hours[23] = 240 * 60_000L
        hours[0] = 180 * 60_000L
        hours[1] = 90 * 60_000L
        hours[14] = 60 * 60_000L

        val topSongs = listOf(
            WrappedMediaItem("s1", "Midnight Signal", "Neon Archive", listeningMs = 150 * 60_000L, playCount = 42),
            WrappedMediaItem("s2", "Velvet Static", "Neon Archive", listeningMs = 95 * 60_000L, playCount = 28),
            WrappedMediaItem("s3", "Topographic Echo", "Glass Coast", listeningMs = 80 * 60_000L, playCount = 22),
            WrappedMediaItem("s4", "Rain On Tape", "Mono Loom", listeningMs = 60 * 60_000L, playCount = 15),
            WrappedMediaItem("s5", "Last Train Home", "City Pulse", listeningMs = 45 * 60_000L, playCount = 12),
        )
        val topArtists = listOf(
            WrappedMediaItem("a1", "Neon Archive", listeningMs = 245 * 60_000L, playCount = 70, uniqueSongs = 6),
            WrappedMediaItem("a2", "Glass Coast", listeningMs = 120 * 60_000L, playCount = 30, uniqueSongs = 4),
            WrappedMediaItem("a3", "Mono Loom", listeningMs = 90 * 60_000L, playCount = 22, uniqueSongs = 3),
            WrappedMediaItem("a4", "City Pulse", listeningMs = 65 * 60_000L, playCount = 16, uniqueSongs = 2),
            WrappedMediaItem("a5", "Solar Drift", listeningMs = 50 * 60_000L, playCount = 12, uniqueSongs = 2),
        )
        val topAlbums = listOf(
            WrappedMediaItem("al1", "Night Frequencies", "Neon Archive", listeningMs = 210 * 60_000L, playCount = 60, uniqueSongs = 5),
            WrappedMediaItem("al2", "Contour Lines", "Glass Coast", listeningMs = 110 * 60_000L, playCount = 28, uniqueSongs = 4),
        )
        val daily = listOf(
            WrappedDayInput(LocalDate.of(2026, 1, 1), 35 * 60_000L, 10),
            WrappedDayInput(LocalDate.of(2026, 1, 2), 45 * 60_000L, 14),
            WrappedDayInput(LocalDate.of(2026, 1, 3), 120 * 60_000L, 34),
            WrappedDayInput(LocalDate.of(2026, 1, 4), 50 * 60_000L, 15),
            WrappedDayInput(LocalDate.of(2026, 3, 12), 40 * 60_000L, 11),
            WrappedDayInput(LocalDate.of(2026, 3, 13), 40 * 60_000L, 11),
        )

        val report = WrappedEngine.build(
            WrappedInputData(
                period = WrappedPeriod.Year(2026),
                availablePeriods = listOf(WrappedPeriod.Year(2026), WrappedPeriod.AllTime),
                totalListeningMs = 570 * 60_000L,
                totalPlays = 150L,
                uniqueSongs = 30,
                uniqueArtists = 12,
                uniqueAlbums = 8,
                topSongs = topSongs,
                topArtists = topArtists,
                topAlbums = topAlbums,
                dailyListening = daily,
                hourlyListeningMs = hours,
                weekdayListeningMs = mapOf(
                    DayOfWeek.FRIDAY to 220 * 60_000L,
                    DayOfWeek.SATURDAY to 200 * 60_000L,
                    DayOfWeek.MONDAY to 150 * 60_000L,
                ),
                introTrack = WrappedIntroTrack(topSongs.first(), "January 1"),
            ),
        )

        assertTrue(report.hasData)
        assertEquals(570L, report.totalMinutes)
        assertEquals(4, report.longestStreakDays)
        assertEquals(6, report.activeDays)
        assertEquals(LocalDate.of(2026, 1, 3), report.peakDay?.date)
        assertEquals(120L, report.peakDay?.minutes)
        assertEquals("January", report.peakMonthLabel)
        assertEquals("Head Over Heels", report.soundStatus.statusTitle)
        assertEquals("Neon Rooftop at Midnight", report.listeningPlace.name)
        assertEquals("The Midnight Archivist", report.personality.title)
        assertTrue(report.personality.code.startsWith("NL"))
        assertEquals(5, report.artistCards.size)
        assertEquals(WrappedRarityTier.MYTHIC, report.artistCards[0].rarity)
        assertEquals(WrappedRarityTier.FOIL, report.artistCards[4].rarity)
        assertEquals(43, report.artistCards[0].sharePercent)
        assertNotNull(report.topSongQuiz)
        assertEquals("s1", report.topSongQuiz?.correctSongId)
        assertEquals(4, report.topSongQuiz?.options?.size)
        assertEquals(5, report.receiptSongs.size)
        assertTrue(report.slides.contains(WrappedSlideKind.INTRO_TRACK))
        assertTrue(report.slides.contains(WrappedSlideKind.ARTIST_TRADING_CARDS))
        assertTrue(report.slides.contains(WrappedSlideKind.LISTENING_PLACE))
        assertTrue(report.slides.contains(WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS))
        assertTrue(report.slides.contains(WrappedSlideKind.PERSONALITY_AND_SUMMARY))

        val recapText = WrappedEngine.buildTextShareRecap(report)
        assertTrue(recapText.contains("2026 Wrapped"))
        assertTrue(recapText.contains("Neon Archive"))
        assertTrue(recapText.contains("Midnight Signal"))
    }
}
