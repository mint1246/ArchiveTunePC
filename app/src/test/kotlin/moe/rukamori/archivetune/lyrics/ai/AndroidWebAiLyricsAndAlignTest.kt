/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import kotlinx.coroutines.runBlocking
import moe.rukamori.archivetune.betterlyrics.TTMLParser
import moe.rukamori.archivetune.lyrics.LyricsUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.sin

class AndroidWebAiLyricsAndAlignTest {
    @Test
    fun gemmaBpeTokenizer_mergesAndTracksExactUtf8ByteOffsets() {
        val miniJson =
            """
            {
              "version": "1.0",
              "model": {
                "type": "BPE",
                "vocab": {
                  "<pad>": 0, "<eos>": 1, "<bos>": 2, "<unk>": 3,
                  "▁": 10, "h": 11, "i": 12, "▁h": 13, "▁hi": 14,
                  "<0xD7>": 20, "<0x90>": 21
                },
                "merges": [
                  ["▁", "h"],
                  ["▁h", "i"]
                ]
              }
            }
            """.trimIndent()
        val tok = AndroidGemmaBpeTokenizer.fromReader(StringReader(miniJson))
        // "hi א" -> UTF-8 bytes: 'h'(0..1), 'i'(1..2), ' '(2..3), 'א'(3..5 -> 0xD7, 0x90)
        val seq = tok.encode("hi א", maxLength = 32)
        // Expected IDs: [<bos>=2, "▁hi"=14, "▁"=10, <0xD7>=20, <0x90>=21, <eos>=1]
        assertEquals(listOf(2, 14, 10, 20, 21, 1), seq.ids.toList())
        assertEquals(0, seq.startByteOffsets[1])
        assertEquals(2, seq.endByteOffsets[1])
        assertEquals(2, seq.startByteOffsets[2])
        assertEquals(3, seq.endByteOffsets[2])
        assertEquals(3, seq.startByteOffsets[3])
        assertEquals(4, seq.endByteOffsets[3])
        assertEquals(4, seq.startByteOffsets[4])
        assertEquals(5, seq.endByteOffsets[4])
    }

    @Test
    fun miniJev_encodesHebrewBandcampTrackWithDashSlugAccurately() {
        val (bytes, feats) =
            AndroidMiniJevLinkScorer.encodeExample(
                artist = "קורדרוי",
                title = "אתה כבר לא המלך יותר",
                pageTitle = "קורדרוי | קורדרוי",
                pageUrl = "https://corduroyband1111.bandcamp.com/album/--2",
                linkText = "אתה כבר לא המלך יותר",
                linkUrl = "https://corduroyband1111.bandcamp.com/track/---2",
            )
        assertEquals(1L, bytes[0]) // CLS
        assertEquals(1.0f, feats[0], 1e-5f) // full title word recall in anchor
        assertEquals(1.0f, feats[5], 1e-5f) // artist matched on current page
        assertEquals(1.0f, feats[6], 1e-5f) // exact title in anchor
        assertEquals(1.0f, feats[8], 1e-5f) // same domain
        assertEquals(1.0f, feats[11], 1e-5f) // /track/ hint
        assertEquals(0.0f, feats[13], 1e-5f) // not nav junk
        assertEquals(1.0f, feats[15], 1e-5f) // Hebrew script match
    }

    @Test
    fun mmBert_lineTokenPoolingHandlesMultibyteHebrewAndExcludesCredits() {
        val text = "Song: קורדרוי - מלך\nBlock:\nמילים: יוסי\nאתה כבר לא המלך יותר"
        val marker = "Block:\n"
        val bodyStartChar = text.indexOf(marker) + marker.length
        val bodyStartByte = text.substring(0, bodyStartChar).toByteArray(StandardCharsets.UTF_8).size
        val line1 = "מילים: יוסי"
        val line1Bytes = line1.toByteArray(StandardCharsets.UTF_8).size
        val l1Start = bodyStartByte
        val l1End = l1Start + line1Bytes
        val l2Start = l1End + 1
        val l2End = text.toByteArray(StandardCharsets.UTF_8).size

        val starts = intArrayOf(0, 0, l1Start, l2Start, 0)
        val ends = intArrayOf(0, bodyStartByte, l1End, l2End, 0)
        val mask = intArrayOf(1, 1, 1, 1, 1)
        val logits =
            floatArrayOf(
                0f, 0f, 0f,
                0f, 0f, 0f,
                5f, -2f, -2f, // credit line -> label 0
                -2f, 5f, -2f, // lyric line -> label 1
                0f, 0f, 0f,
            )

        val out = AndroidMmBertLyricsClassifier.poolLineTokenLogits(text, starts, ends, mask, logits)
        assertEquals(1, out.label)
        assertEquals(2, out.lines.size)
        assertEquals("מילים: יוסי", out.lines[0].text)
        assertEquals(0, out.lines[0].label)
        assertEquals("אתה כבר לא המלך יותר", out.lines[1].text)
        assertEquals(1, out.lines[1].label)
    }

    @Test
    fun kaldiFbank_producesFinite80BinFeatures() {
        // 0.5 s of 440 Hz sine wave at 16 kHz
        val audio = FloatArray(8_000) { i -> (0.4 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
        val hp = AndroidZipaFbank.applyVocalHighpass100hz(audio)
        val fbank = AndroidZipaFbank.computeKaldiFbank(hp)
        val expectedFrames = (audio.size + AndroidZipaFbank.FRAME_SHIFT / 2) / AndroidZipaFbank.FRAME_SHIFT
        assertEquals(expectedFrames * AndroidZipaFbank.NUM_BINS, fbank.size)
        assertTrue(fbank.all { it.isFinite() })
    }

    @Test
    fun ctcViterbi_recoversOrderedTokenFramesAndPreventsTransientStretch() {
        val lp = FloatArray(12 * 5) { -10f }
        val peaks = intArrayOf(0, 0, 1, 1, 0, 2, 2, 2, 0, 3, 3, 0)
        for (t in peaks.indices) lp[t * 5 + peaks[t]] = -0.05f
        val spans =
            AndroidCtcDualVocalAligner.ctcViterbiAlign(
                logProbs = lp,
                logProbsOffset = 0,
                numFrames = 12,
                vocabSize = 5,
                tokens = intArrayOf(1, 2, 3),
                tokensStart = 0,
                tokensLen = 3,
                blankStayPenalties = FloatArray(4),
            )
        assertEquals(2, spans[0][0])
        assertEquals(4, spans[0][1])
        assertEquals(5, spans[1][0])
        assertEquals(8, spans[1][1])
        assertEquals(9, spans[2][0])
        assertEquals(11, spans[2][1])

        // Transient stretch test
        val lp2 = FloatArray(30 * 4) { -8f }
        for (t in 0 until 30) lp2[t * 4] = -0.05f
        lp2[0 * 4 + 1] = -0.2f
        lp2[22 * 4 + 1] = -1.2f
        lp2[23 * 4 + 2] = -0.2f
        lp2[24 * 4 + 2] = -0.2f
        val words = listOf(AlignWordRecord(lineIdx = 0, text = "Find", startTok = 0, endTok = 2))
        val pen = AndroidCtcDualVocalAligner.buildBlankStayPenalties(2, words)
        val spans2 = AndroidCtcDualVocalAligner.ctcViterbiAlign(lp2, 0, 30, 4, intArrayOf(1, 2), 0, 2, pen)
        assertTrue("Expected word start >= 20, got ${spans2[0][0]}", spans2[0][0] >= 20)
    }

    @Test
    fun sectionTagStrippingAndDualVocalTtmlRoundTripWork() {
        assertNull(AndroidCtcDualVocalAligner.stripNonSungSectionTags("[Verse 1: Artist]"))
        assertEquals("(Guyku music)", AndroidCtcDualVocalAligner.stripNonSungSectionTags("(Guyku music)"))
        assertEquals("6 4", AndroidCtcDualVocalAligner.normalizeWordForG2p("6'4"))

        // Dual-vocal overlap test + TTML round-trip through TTMLParser!
        val tTotal = 40
        val v = 6
        val leadLp = FloatArray(tTotal * v) { -8f }
        val bgLp = FloatArray(tTotal * v) { -8f }
        for (t in 0 until tTotal) {
            leadLp[t * v] = -0.05f
            bgLp[t * v] = -0.05f
        }
        for (t in 4 until 11) { leadLp[t * v + 1] = -0.1f; leadLp[t * v] = -4f }
        for (t in 11 until 18) { leadLp[t * v + 2] = -0.1f; leadLp[t * v] = -4f }
        for (t in 24 until 29) { leadLp[t * v + 5] = -0.1f; leadLp[t * v] = -4f }
        for (t in 29 until 34) { leadLp[t * v + 1] = -0.1f; leadLp[t * v] = -4f }
        for (t in 8 until 12) { bgLp[t * v + 3] = -0.1f; bgLp[t * v] = -4f }
        for (t in 12 until 16) { bgLp[t * v + 4] = -0.1f; bgLp[t * v] = -4f }

        val lines = listOf("lead one", "duet overlap", "lead two")
        val words =
            listOf(
                AlignWordRecord(0, "lead", 0, 1),
                AlignWordRecord(0, "one", 1, 2),
                AlignWordRecord(1, "duet", 2, 3),
                AlignWordRecord(1, "overlap", 3, 4),
                AlignWordRecord(2, "lead", 4, 5),
                AlignWordRecord(2, "two", 5, 6),
            )
        val aligned =
            AndroidCtcDualVocalAligner.alignLinesWithDualVocal(
                lines = lines,
                wordRecords = words,
                flatTokens = intArrayOf(1, 2, 3, 4, 5, 1),
                logProbs = leadLp,
                logProbsBg = bgLp,
                totalOutFrames = tTotal,
                vocabSize = v,
                frameMs = 40.0,
                durationMs = 1600L,
            )
        assertFalse(aligned[0].isBackground)
        assertTrue(aligned[1].isBackground)
        assertFalse(aligned[2].isBackground)
        assertTrue(aligned[1].startMs < aligned[0].endMs && aligned[1].endMs > aligned[0].startMs)

        // Verify TTML round-trips cleanly through Android's TTMLParser with word timing & x-bg!
        val ttml = AndroidCtcDualVocalAligner.formatAlignedLinesAsTtml(aligned, 1600L)
        val parsed = TTMLParser.parseTTML(ttml)
        assertEquals(2, parsed.size)
        val firstMainWords = parsed[0].words.filterNot { it.isBackground }
        val firstBgWords = parsed[0].words.filter { it.isBackground }
        assertEquals(2, firstMainWords.size)
        assertEquals(2, firstBgWords.size)
        assertEquals("lead", firstMainWords[0].text.trim())
        assertEquals("duet", firstBgWords[0].text.trim())
    }

    @Test
    fun webSearchHelpers_unwrapRedirectsAndRankLyricsHits() {
        val unwrapped =
            AndroidWebLyricsSearchClient.unwrapDdgRedirect(
                "//duckduckgo.com/l/?uddg=https%3A%2F%2Fgenius.com%2FTest-artist-test-song-lyrics&rut=abc",
            )
        assertEquals("https://genius.com/Test-artist-test-song-lyrics", unwrapped)
        assertEquals("שחר הלל מילים לשיר", AndroidWebLyricsSearchClient.buildLocalizedQuery("שחר", "הלל"))
        assertTrue(AndroidWebLyricsSearchClient.isLikelyHubUrl("https://artist.bandcamp.com/album/demo"))
        assertFalse(AndroidWebLyricsSearchClient.isLikelyHubUrl("https://artist.bandcamp.com/track/song"))
    }

    @Test
    fun extractAlignableLines_parsesTtmlAndRecoversDoubleWrappedTtml() {
        val ttml =
            AndroidCtcDualVocalAligner.formatAlignedLinesAsTtml(
                lines =
                    listOf(
                        AlignedLyricLine(
                            text = "אתה כבר לא המלך",
                            startMs = 1000L,
                            endMs = 3000L,
                            isBackground = false,
                            words =
                                listOf(
                                    AlignedWord("אתה", 1000L, 1400L),
                                    AlignedWord("כבר", 1400L, 1800L),
                                    AlignedWord("לא", 1800L, 2200L),
                                    AlignedWord("המלך", 2200L, 3000L),
                                ),
                        ),
                        AlignedLyricLine(
                            text = "(לא המלך)",
                            startMs = 2000L,
                            endMs = 3200L,
                            isBackground = true,
                            words =
                                listOf(
                                    AlignedWord("(לא", 2000L, 2500L),
                                    AlignedWord("המלך)", 2500L, 3200L),
                                ),
                        ),
                        AlignedLyricLine(
                            text = "A < B & C's",
                            startMs = 4000L,
                            endMs = 5500L,
                            isBackground = false,
                            words =
                                listOf(
                                    AlignedWord("A", 4000L, 4300L),
                                    AlignedWord("<", 4300L, 4600L),
                                    AlignedWord("B", 4600L, 4900L),
                                    AlignedWord("&", 4900L, 5200L),
                                    AlignedWord("C's", 5200L, 5500L),
                                ),
                        ),
                    ),
                durationMs = 6000L,
            )

        // Valid TTML containing escaped &lt; must NOT be corrupted by LyricsUtils.normalizeLyricsText
        assertTrue(LyricsUtils.isTtml(ttml))
        assertTrue(LyricsUtils.hasMeaningfulLyricsContent(ttml))
        assertEquals(2, TTMLParser.parseDocument(ttml).getOrThrow().lines.size)

        // Re-aligning valid TTML extracts clean lyric lines (including x-bg), never XML tags
        val extracted = AndroidLyricsAligner.extractAlignableLines(ttml)
        assertEquals(listOf("אתה כבר לא המלך", "(לא המלך)", "A < B & C's"), extracted)

        // Simulate the legacy double-wrapped TTML payload and verify self-healing recovery
        val corruptedLines =
            ttml.lines().mapIndexed { idx, line ->
                val start = idx * 500L + 100L
                val words =
                    line.trim().split(Regex("\\s+")).filter(String::isNotEmpty).mapIndexed { wIdx, w ->
                        AlignedWord(w, start + wIdx * 50L, start + (wIdx + 1) * 50L)
                    }
                AlignedLyricLine(line.trim(), start, start + 400L, false, words)
            }
        val doubleWrapped = AndroidCtcDualVocalAligner.formatAlignedLinesAsTtml(corruptedLines, 10_000L)
        assertTrue(LyricsUtils.hasMeaningfulLyricsContent(doubleWrapped))
        val recovered = AndroidLyricsAligner.extractAlignableLines(doubleWrapped)
        assertEquals(listOf("אתה כבר לא המלך", "(לא המלך)", "A < B & C's"), recovered)
    }

    @Test
    fun fbankParallelAndInPlaceHighpass_matchSequentialBitForBit() = runBlocking {
        val sampleRate = AndroidZipaFbank.TARGET_SAMPLE_RATE
        val pcm =
            FloatArray(sampleRate * 4) { i ->
                (0.4 * sin(2.0 * Math.PI * 330.0 * i / sampleRate) +
                    0.2 * sin(2.0 * Math.PI * 80.0 * i / sampleRate)).toFloat()
            }
        val hpCopy = AndroidZipaFbank.applyVocalHighpass100hz(pcm)
        val hpInPlace = pcm.copyOf().also(AndroidZipaFbank::applyVocalHighpass100hzInPlace)
        assertArrayEquals(hpCopy, hpInPlace, 0f)

        val seq = AndroidZipaFbank.computeKaldiFbank(hpCopy)
        val par = AndroidZipaFbank.computeKaldiFbankParallel(hpCopy, workers = 4)
        assertArrayEquals(seq, par, 0f)
    }

    @Test
    fun ctcViterbi_prunedLoopIsFastAndExactOnFullSongScale() {
        val numFrames = 3000
        val vocabSize = 64
        val tokens = IntArray(500) { (it % 40) + 1 }
        val logProbs = FloatArray(numFrames * vocabSize) { -8f }
        for (t in 0 until numFrames) {
            logProbs[t * vocabSize + 0] = -0.3f
        }
        for (k in tokens.indices) {
            val center = (k * numFrames) / tokens.size
            for (dt in 0..2) {
                val f = (center + dt).coerceAtMost(numFrames - 1)
                logProbs[f * vocabSize + tokens[k]] = -0.05f
            }
        }
        val penalties = FloatArray(tokens.size + 1)
        val started = System.nanoTime()
        val spans =
            AndroidCtcDualVocalAligner.ctcViterbiAlign(
                logProbs = logProbs,
                logProbsOffset = 0,
                numFrames = numFrames,
                vocabSize = vocabSize,
                tokens = tokens,
                tokensStart = 0,
                tokensLen = tokens.size,
                blankStayPenalties = penalties,
            )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(tokens.size, spans.size)
        for (k in 1 until spans.size) {
            assertTrue("Token $k must be non-decreasing", spans[k][0] >= spans[k - 1][0])
        }
        assertTrue("Full-song CTC Viterbi should be fast (<1500ms on JVM, got ${elapsedMs}ms)", elapsedMs < 1500L)
    }

    @Test
    fun formatLineWindows_boundsLinesAndCharsForMmbertV4() {
        val longLines = (1..24).map { i -> "Line $i with a typical rap verse length of about fifty characters" }
        val block =
            HtmlTextBlock(
                index = 0,
                text = longLines.joinToString("\n"),
                prevHeading = "-",
                tag = "div",
                lineCount = longLines.size,
                avgLineWidth = 58.0,
                linkRatio = 0.0,
                dupLineRatio = 0.0,
                charCount = longLines.sumOf { it.length + 1 },
            )
        val windows =
            AndroidHtmlLyricsBlocks.formatLineWindows(
                artist = "Yuvi",
                title = "מיניוואן",
                pageTitle = "Yuvi – Minivan Lyrics",
                urlHost = "genius.com",
                block = block,
            )
        assertTrue("Expected multiple char-bounded windows, got ${windows.size}", windows.size >= 4)
        val reconstructed = mutableListOf<String>()
        for (w in windows) {
            val body = w.substringAfter("Block:\n")
            val wLines = body.lines()
            assertTrue("Window exceeded 8 lines: ${wLines.size}", wLines.size <= 8)
            assertTrue("Window exceeded 360 chars: ${body.length}", body.length <= 360)
            reconstructed += wLines
        }
        assertEquals(longLines, reconstructed)
        assertEquals(2, AndroidCtcDualVocalAligner.DEFAULT_BATCH_SIZE)
    }
}
