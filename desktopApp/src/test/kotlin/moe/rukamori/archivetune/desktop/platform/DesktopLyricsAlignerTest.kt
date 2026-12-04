/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.desktop.platform

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.json.JSONObject

class DesktopLyricsAlignerTest {
    @Test
    fun parsesWordAndLineTimestampsFromRunnerJson() {
        val tmp = Files.createTempDirectory("at-aligner-test")
        try {
            val aligner =
                DesktopLyricsAligner(
                    cacheDirectory = tmp,
                    modelDirectory = tmp,
                    manifestUrl = "https://unused.invalid/manifest.json",
                    decodeInput = { _, _, _, _ -> },
                )
            val json =
                JSONObject(
                    """
                    {
                      "duration_ms": 6000,
                      "frames": 296,
                      "lines": [
                        {
                          "text": "אתה כבר לא המלך יותר",
                          "start_ms": 0,
                          "end_ms": 2736,
                          "words": [
                            {"text": "אתה", "start_ms": 0, "end_ms": 345},
                            {"text": "כבר", "start_ms": 649, "end_ms": 1074},
                            {"text": "לא", "start_ms": 1095, "end_ms": 1175},
                            {"text": "המלך", "start_ms": 1459, "end_ms": 2291},
                            {"text": "יותר", "start_ms": 2331, "end_ms": 2736}
                          ]
                        },
                        {
                          "text": "Hello world tonight",
                          "start_ms": 4318,
                          "end_ms": 5919,
                          "is_background": true,
                          "words": [
                            {"text": "Hello", "start_ms": 4318, "end_ms": 4743},
                            {"text": "world", "start_ms": 4764, "end_ms": 5108},
                            {"text": "tonight", "start_ms": 5108, "end_ms": 5919}
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            val timeline = aligner.parseAlignedTimeline(json)
            assertTrue(timeline.synchronized)
            assertEquals(2, timeline.lines.size)
            assertEquals("אתה כבר לא המלך יותר", timeline.lines[0].text)
            assertEquals(false, timeline.lines[0].isBackground)
            assertEquals(5, timeline.lines[0].words.size)
            assertEquals("המלך", timeline.lines[0].words[3].text)
            assertEquals(1459L, timeline.lines[0].words[3].startTimeMs)
            assertEquals(2291L, timeline.lines[0].words[3].endTimeMs)
            assertEquals(true, timeline.lines[1].isBackground)
            assertEquals(3, timeline.lines[1].words.size)
            assertEquals("tonight", timeline.lines[1].words[2].text)
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }
}
