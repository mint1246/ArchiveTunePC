/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MusicWrappedTest {
    @Test
    fun emptyStatisticsProducesSafeEmptyWrappedReport() {
        val report = MusicWrappedEngine.build(
            data = MusicStatisticsStoreData(),
            period = SharedWrappedPeriod.YEAR_2026,
            nowEpochMs = 1_796_200_000_000L,
        )
        assertFalse(report.hasData)
        assertEquals(0L, report.totalMinutes)
        assertEquals(listOf(SharedWrappedSlide.INTRO), report.slides)
    }

    @Test
    fun listeningDataComputes2026WrappedCardsQuizReceiptsAndStoryPayload() {
        val now = 1_796_200_000_000L
        val dayMs = 86_400_000L
        val tracks = mapOf(
            "t1" to MusicTrackStat("t1", "Contour Drift", "Neon Archive", artistId = "a1", albumId = "al1", albumName = "Topography", totalListeningMs = 90 * 60_000L, playCount = 24),
            "t2" to MusicTrackStat("t2", "Velvet Loop", "Glass Coast", artistId = "a2", albumId = "al2", albumName = "Night Tape", totalListeningMs = 50 * 60_000L, playCount = 14),
            "t3" to MusicTrackStat("t3", "Rain Signal", "Mono Loom", artistId = "a3", albumId = "al3", albumName = "Quiet Room", totalListeningMs = 30 * 60_000L, playCount = 8),
        )
        val events = listOf(
            MusicStatisticsEvent("t1", now - 4 * dayMs, 30 * 60_000L, true, dayOfWeek = 4, hourOfDay = 23),
            MusicStatisticsEvent("t1", now - 3 * dayMs, 60 * 60_000L, true, dayOfWeek = 5, hourOfDay = 23),
            MusicStatisticsEvent("t2", now - 2 * dayMs, 50 * 60_000L, true, dayOfWeek = 5, hourOfDay = 0),
            MusicStatisticsEvent("t3", now - 1 * dayMs, 30 * 60_000L, true, dayOfWeek = 6, hourOfDay = 1),
        )

        val report = MusicWrappedEngine.build(
            data = MusicStatisticsStoreData(tracks = tracks, events = events),
            period = SharedWrappedPeriod.YEAR_2026,
            nowEpochMs = now,
        )

        assertTrue(report.hasData)
        assertEquals(170L, report.totalMinutes)
        assertEquals(4, report.longestStreakDays)
        assertEquals("Contour Drift", report.introTrack?.title)
        assertEquals("Neon Archive", report.topArtist?.title)
        assertEquals(3, report.artistCards.size)
        assertEquals(SharedRarityTier.MYTHIC, report.artistCards[0].rarity)
        assertEquals("Neon Rooftop at Midnight", report.listeningPlace.name)
        assertNotNull(report.topSongQuiz)
        assertEquals("t1", report.topSongQuiz?.correctSongId)
        assertEquals(3, report.receiptSongs.size)

        val payload = MusicWrappedEngine.buildStoryPayload(
            report = report,
            slide = SharedWrappedSlide.PERSONALITY_AND_SUMMARY,
            theme = SharedWrappedTheme.TOPOGRAPHIC_2026,
        )
        assertTrue(payload.headline.contains("170"))
        assertTrue(payload.topArtists.first().contains("Neon Archive"))
        assertTrue(payload.fallbackShareText.contains("2026 Wrapped"))
    }
}
