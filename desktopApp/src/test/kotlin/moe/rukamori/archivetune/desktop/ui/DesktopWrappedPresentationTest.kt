/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.desktop.ui

import kotlinx.coroutines.runBlocking
import moe.rukamori.archivetune.desktop.statistics.DesktopStatisticsStore
import moe.rukamori.archivetune.desktop.statistics.StatisticsAlbum
import moe.rukamori.archivetune.desktop.statistics.StatisticsArtist
import moe.rukamori.archivetune.desktop.statistics.StatisticsSongMetadata
import moe.rukamori.archivetune.desktop.statistics.StatisticsWriteMode
import moe.rukamori.archivetune.statistics.wrapped.WrappedPeriod
import moe.rukamori.archivetune.statistics.wrapped.WrappedSlideKind
import moe.rukamori.archivetune.statistics.wrapped.WrappedStoryTheme
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopWrappedPresentationTest {
    @Test
    fun wrappedPresentationAndStoryCardRendererProduceValid1080x1920Poster() = runBlocking {
        val file = Files.createTempDirectory("archivetune-desktop-wrapped").resolve("stats.json")
        val songA = StatisticsSongMetadata(
            id = "vid-1",
            title = "Contour Drift",
            artists = listOf(StatisticsArtist("art-1", "Aurora Mono")),
            album = StatisticsAlbum("alb-1", "Topography"),
            durationMs = 210_000L,
        )
        val songB = StatisticsSongMetadata(
            id = "vid-2",
            title = "Neon Horizon",
            artists = listOf(StatisticsArtist("art-2", "Velvet Loop")),
            album = StatisticsAlbum("alb-2", "After Hours"),
            durationMs = 195_000L,
        )
        val jan1 = Instant.parse("2026-01-01T23:10:00Z").toEpochMilli()
        val jan2 = Instant.parse("2026-01-02T23:20:00Z").toEpochMilli()
        val now = Instant.parse("2026-12-02T18:00:00Z").toEpochMilli()

        DesktopStatisticsStore(file, ZoneOffset.UTC, StatisticsWriteMode.Immediate).use { store ->
            store.recordAudible(songA, jan1, 3_600_000L, jan1 + 30_000L)
            store.recordAudible(songA, jan2, 2_400_000L, jan2 + 30_000L)
            store.recordAudible(songB, jan2 + 300_000L, 1_200_000L, jan2 + 330_000L)

            val defaultPeriod = store.defaultWrappedPeriod(now)
            assertEquals(WrappedPeriod.Year(2026), defaultPeriod)

            val presentation = store.wrappedPresentation(defaultPeriod, now)
            val report = presentation.report
            assertTrue(report.hasData)
            assertEquals(120L, report.totalMinutes)
            assertEquals("Contour Drift", report.introTrack?.track?.title)
            assertEquals("Aurora Mono", report.topArtist?.title)
            assertEquals(2, report.artistCards.size)
            assertNotNull(report.topSongQuiz)

            for (slide in listOf(
                WrappedSlideKind.PERSONALITY_AND_SUMMARY,
                WrappedSlideKind.MINUTES_AND_STREAK,
                WrappedSlideKind.ARTIST_TRADING_CARDS,
                WrappedSlideKind.LISTENING_PLACE,
                WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS,
            )) {
                val image = DesktopWrappedStoryExporter.renderStoryCard(
                    report = report,
                    slide = slide,
                    theme = WrappedStoryTheme.TOPOGRAPHIC_2026,
                )
                assertEquals(DesktopWrappedStoryExporter.STORY_WIDTH, image.width)
                assertEquals(DesktopWrappedStoryExporter.STORY_HEIGHT, image.height)
                // Verify non-transparent rendered pixel in background
                val pixelAlpha = (image.getRGB(100, 100) ushr 24) and 0xFF
                assertEquals(255, pixelAlpha)
            }
        }
    }
}
