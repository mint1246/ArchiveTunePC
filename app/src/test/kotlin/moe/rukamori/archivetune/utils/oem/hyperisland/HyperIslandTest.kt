/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import com.google.common.collect.ImmutableList
import moe.rukamori.archivetune.db.entities.FormatEntity
import moe.rukamori.archivetune.lyrics.LyricsLineAlignment
import moe.rukamori.archivetune.lyrics.LyricsRenderingPreferences
import moe.rukamori.archivetune.lyrics.LyricsRomanizationPreferences
import moe.rukamori.archivetune.lyrics.LyricsSourceFormat
import moe.rukamori.archivetune.lyrics.LyricsSyncType
import moe.rukamori.archivetune.lyrics.LyricsTextDirection
import moe.rukamori.archivetune.lyrics.PreparedLyrics
import moe.rukamori.archivetune.lyrics.PreparedLyricsLine
import moe.rukamori.archivetune.lyrics.PreparedLyricsTrack
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperIslandTest {
    @Test
    fun payloadBuilderGeneratesValidParamV2WithDynamicBackgroundAndMediaExtension() {
        val jsonStr =
            HyperIslandPayloadBuilder(
                business = "archivetune_music",
                ticker = "Waiting in a car",
            ).setHighlightColor("#EC4899")
                .setSmallWindowTarget("moe.rukamori.archivetune.MainActivity")
                .setMediaShareData(title = "Midnight City", content = "M83")
                .setSmallIsland(
                    picKey = "artwork",
                    progress = IslandProgressSpec(progress = 64, colorHex = "#EC4899"),
                ).setBigIsland(
                    left = IslandTextSlot(title = "Midnight City", content = "M83", picKey = "artwork"),
                    right = IslandTextSlot(title = "Waiting in a car", content = "FLAC", showHighlightColor = true),
                    rightProgress = IslandProgressSpec(progress = 64, colorHex = "#EC4899"),
                ).setBaseInfo(
                    title = "Midnight City",
                    content = "M83",
                    subContent = "FLAC",
                    picKey = "artwork",
                ).setHighlightInfo(
                    title = "Waiting in a car",
                    content = "Next: The night city grows",
                    picKey = "artwork",
                ).setHintInfo(title = "Next: The night city grows")
                .setLinearProgress(IslandProgressSpec(progress = 64, colorHex = "#EC4899"))
                .setBackground(
                    IslandBackgroundSpec(
                        bgColorHex = "#3A1C4E",
                        bgColorDarkHex = "#241033",
                        picBgKey = "bg",
                        picBgDarkKey = "bg",
                    ),
                )
                .buildJsonParam()

        val root = JSONObject(jsonStr)
        assertTrue(root.getBoolean("isShowNotification"))
        val paramV2 = root.getJSONObject("param_v2")
        assertEquals(3, paramV2.getInt("protocol"))
        assertEquals("archivetune_music", paramV2.getString("business"))
        assertTrue(paramV2.getBoolean("updatable"))
        assertEquals(
            "moe.rukamori.archivetune.MainActivity",
            paramV2.getJSONObject("smallWindowInfo").getString("targetPage"),
        )

        // Dynamic background block
        val bgInfo = paramV2.getJSONObject("bgInfo")
        assertEquals("#3A1C4E", bgInfo.getString("bgColor"))
        assertEquals("#241033", bgInfo.getString("bgColorDark"))
        assertEquals("miui.focus.pic_bg", bgInfo.getString("picBg"))

        // Expanded lyrics highlight + hint
        val highlight = paramV2.getJSONObject("highlightInfo")
        assertEquals("Waiting in a car", highlight.getString("title"))
        assertEquals("#EC4899", highlight.getString("colorTitle"))
        assertEquals("Next: The night city grows", paramV2.getJSONObject("hintInfo").getString("title"))

        // Island capsule & expanded punch-hole blocks
        val island = paramV2.getJSONObject("param_island")
        assertEquals(2, island.getInt("islandPriority"))
        assertFalse(island.getBoolean("dismissIsland"))
        assertEquals("#EC4899", island.getString("highlightColor"))

        val combinePic = island.getJSONObject("smallIslandArea").getJSONObject("combinePicInfo")
        assertEquals("miui.focus.pic_artwork", combinePic.getJSONObject("picInfo").getString("pic"))
        assertEquals(64, combinePic.getJSONObject("progressInfo").getInt("progress"))

        val bigArea = island.getJSONObject("bigIslandArea")
        assertEquals(
            "Midnight City",
            bigArea.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"),
        )
        assertEquals(
            64,
            bigArea.getJSONObject("progressTextInfo").getJSONObject("progressInfo").getInt("progress"),
        )
        assertFalse(bigArea.has("imageTextInfoRight"))
    }

    @Test
    fun payloadBuilderEmitsCountdownTimerForSleepTimer() {
        val targetEpoch = 1_800_000_000_000L
        val jsonStr =
            HyperIslandPayloadBuilder(
                business = "archivetune_sleep_timer",
                ticker = "Sleep Timer",
            ).setSmallIsland(
                picKey = "sleep",
                timer = IslandTimerSpec.countDown(targetEpoch),
            ).setBigIsland(
                left = IslandTextSlot(title = "Sleep Timer", picKey = "sleep"),
                rightTimer = IslandTimerSpec.countDown(targetEpoch),
            ).setHighlightInfo(
                title = "Sleep Timer",
                timer = IslandTimerSpec.countDown(targetEpoch),
            ).buildJsonParam()

        val paramV2 = JSONObject(jsonStr).getJSONObject("param_v2")
        val smallPic =
            paramV2
                .getJSONObject("param_island")
                .getJSONObject("smallIslandArea")
                .getJSONObject("picInfo")
        assertEquals("miui.focus.pic_sleep", smallPic.getString("pic"))

        val bigTimer =
            paramV2
                .getJSONObject("param_island")
                .getJSONObject("bigIslandArea")
                .getJSONObject("sameWidthDigitInfo")
                .getJSONObject("timerInfo")
        assertEquals(-1, bigTimer.getInt("timerType"))
        assertEquals(targetEpoch, bigTimer.getLong("timerWhen"))
        assertTrue(bigTimer.has("timerTotal"))

        // Also verify custom DIY JSON carries param_island for RemoteViews cards
        val customJson =
            JSONObject(
                HyperIslandPayloadBuilder(
                    business = "archivetune_music",
                    ticker = "Ghost Town",
                ).setSmallIsland(picKey = "artwork", progress = IslandProgressSpec(progress = 40, colorHex = "#6EA8FF"))
                    .setBigIsland(
                        left = IslandTextSlot(title = "Ghost Town", content = "Kanye West", picKey = "artwork"),
                        rightTimer = IslandTimerSpec.countDown(targetEpoch, totalDurationMs = 271_000L),
                    ).buildCustomJsonParam(),
            )
        val customBig = customJson.getJSONObject("param_island").getJSONObject("bigIslandArea")
        assertEquals("Ghost Town", customBig.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"))
        assertEquals(-1, customBig.getJSONObject("sameWidthDigitInfo").getJSONObject("timerInfo").getInt("timerType"))
        assertEquals(271_000L, customBig.getJSONObject("sameWidthDigitInfo").getJSONObject("timerInfo").getLong("timerTotal"))
    }

    @Test
    fun parseHyperOsMajorRecognizesHyperOsVersions() {
        assertEquals(4, HyperIslandEnvironment.parseHyperOsMajor("OS4.0.1.0.WOCCNXM"))
        assertEquals(3, HyperIslandEnvironment.parseHyperOsMajor("OS3.0.12.0.VNCMIXM"))
        assertEquals(2, HyperIslandEnvironment.parseHyperOsMajor("HyperOS 2.0"))
        assertEquals(1, HyperIslandEnvironment.parseHyperOsMajor("V816"))
        assertNull(HyperIslandEnvironment.parseHyperOsMajor(null))
        assertNull(HyperIslandEnvironment.parseHyperOsMajor(""))
    }

    @Test
    fun lyricsMatcherSelectsActiveLineWithTranslationAndNextLineFallback() {
        val lines =
            listOf(
                makePreparedLine(0, 1_000L, 5_000L, "Hello world", translation = "Hola mundo"),
                makePreparedLine(1, 5_000L, 9_000L, "Second line", translation = null),
                makePreparedLine(2, 9_000L, 12_000L, "Third line", translation = null),
            )
        val prepared =
            PreparedLyrics(
                sourceFormat = LyricsSourceFormat.TTML,
                syncType = LyricsSyncType.LINE,
                lines = ImmutableList.copyOf(lines),
                preferences =
                    LyricsRenderingPreferences(
                        clickEnabled = true,
                        scrollEnabled = true,
                        textSizeSp = 26f,
                        lineSpacing = 1.3f,
                        lineBlurEnabled = true,
                        v2BounceFactor = 1f,
                        v2GlowFactor = 1f,
                        v2FillTransitionWidthDp = 8f,
                        v2LrcBounceEnabled = true,
                        romanization =
                            LyricsRomanizationPreferences(
                                romanizeJapanese = true,
                                romanizeKorean = true,
                                romanizeChinese = true,
                                romanizeHindi = true,
                                romanizeOther = true,
                            ),
                    ),
            )

        // Before first line -> instrumental intro + upcoming preview
        val intro = HyperIslandLyricsMatcher.matchActiveLine(prepared, 100L, true, "♪ Instrumental")
        assertNotNull(intro)
        assertTrue(intro!!.isInstrumental)
        assertEquals("♪ Instrumental", intro.primaryLine)
        assertEquals("Hello world", intro.secondaryLine)
        assertEquals(1_000L, intro.nextTransitionMs)

        // During line 0 -> prefers translation over next line
        val line0 = HyperIslandLyricsMatcher.matchActiveLine(prepared, 2_000L, true, "♪ Instrumental")
        assertEquals("Hello world", line0!!.primaryLine)
        assertEquals("Hola mundo", line0.secondaryLine)
        assertEquals(5_000L, line0.nextTransitionMs)
        assertFalse(line0.isInstrumental)

        // During line 1 (no translation) -> falls back to next line preview and exposes previous line
        val line1 = HyperIslandLyricsMatcher.matchActiveLine(prepared, 6_000L, true, "♪ Instrumental")
        assertEquals("Hello world", line1!!.previousLine)
        assertEquals("Second line", line1.primaryLine)
        assertEquals("Third line", line1.secondaryLine)
        assertEquals(9_000L, line1.nextTransitionMs)

        // With translation/next-line disabled -> secondary is null
        val line1NoSub = HyperIslandLyricsMatcher.matchActiveLine(prepared, 6_000L, false, "♪ Instrumental")
        assertNull(line1NoSub!!.secondaryLine)
    }

    @Test
    fun playbackBadgeFormatsCodecSpeedAndPitch() {
        val opusFormat =
            FormatEntity(
                id = "track1",
                itag = 251,
                mimeType = "audio/webm",
                codecs = "opus",
                bitrate = 160_000,
                sampleRate = 48_000,
                contentLength = 1_000_000L,
                loudnessDb = -5.0,
                playbackUrl = null,
            )
        assertEquals("OPUS 160k", HyperIslandLyricsMatcher.buildPlaybackBadge(opusFormat, 1f, 1f))
        assertEquals("OPUS 160k · 1.25x", HyperIslandLyricsMatcher.buildPlaybackBadge(opusFormat, 1.25f, 1f))

        val pitchUpTwoSemitones = Math.pow(2.0, 2.0 / 12.0).toFloat()
        assertEquals(
            "OPUS 160k · 1.5x · +2st",
            HyperIslandLyricsMatcher.buildPlaybackBadge(opusFormat, 1.5f, pitchUpTwoSemitones),
        )
    }

    @Test
    fun aiTaskTrackerLifecycleUpdatesAndClearsMatchingTaskOnly() {
        val tracker = HyperIslandAiTaskTracker()
        assertEquals(HyperIslandAiTaskState.Idle, tracker.state.value)

        tracker.reportProgress("task-1", "Lyrics Translation", "Translating (1/2)…", 0.5f)
        val running = tracker.state.value as HyperIslandAiTaskState.Running
        assertEquals(0.5f, running.progress)

        tracker.clearIfMatches("other-task")
        assertTrue(tracker.state.value is HyperIslandAiTaskState.Running)

        tracker.reportCompleted("task-1", "Lyrics Translation", "Done")
        assertTrue(tracker.state.value is HyperIslandAiTaskState.Completed)

        tracker.clearIfMatches("task-1")
        assertEquals(HyperIslandAiTaskState.Idle, tracker.state.value)
    }

    @Test
    fun generatedGlowOrbMathLoopsSeamlesslyAndStaysWithinBounds() {
        val vStart = HyperIslandDynamicBackdropRenderer.oscillate(0.2f, 0.8f, 0f, 0.33f)
        val vEnd = HyperIslandDynamicBackdropRenderer.oscillate(0.2f, 0.8f, 1f, 0.33f)
        assertEquals(vStart, vEnd, 0.001f)
        assertTrue(vStart in 0.2f..0.8f)

        val vMid = HyperIslandDynamicBackdropRenderer.oscillate(0.0f, 1.0f, 0.25f, 0f)
        assertEquals(1.0f, vMid, 0.001f)
    }

    @Test
    fun singleIslandBridgeTogglesReplacementModeCleanly() {
        HyperIslandMediaExtrasBridge.clear()
        assertFalse(HyperIslandMediaExtrasBridge.shouldReplaceStockMediaNotification())
        assertNull(HyperIslandMediaExtrasBridge.latestReplacementNotificationOrNull())

        HyperIslandMediaExtrasBridge.updateSingleIslandMode(replaceStockMedia = true, replacementNotification = null)
        assertTrue(HyperIslandMediaExtrasBridge.shouldReplaceStockMediaNotification())

        HyperIslandMediaExtrasBridge.clear()
        assertFalse(HyperIslandMediaExtrasBridge.shouldReplaceStockMediaNotification())
    }

    @Test
    fun resolveTimedWordsAndDurationFormattingWorkForLineSyncedLyrics() {
        val lineSynced =
            HyperIslandLyricSnapshot(
                lineIndex = 0,
                previousLine = null,
                primaryLine = "I remember this on some days",
                secondaryLine = null,
                lineStartMs = 10_000L,
                lineEndMs = 13_600L,
                nextTransitionMs = 13_600L,
                isInstrumental = false,
            )
        val estimated = HyperIslandLyricsMatcher.resolveTimedWords(lineSynced)
        assertEquals(6, estimated.size)
        assertEquals(10_000L, estimated.first().startMs)
        assertEquals(13_600L, estimated.last().endMs)
        assertEquals("4:31", HyperIslandLyricsMatcher.formatDurationMs(271_000L))
        assertEquals("1:02:05", HyperIslandLyricsMatcher.formatDurationMs(3_725_000L))
    }

    private fun makePreparedLine(
        index: Int,
        startMs: Long,
        endMs: Long,
        text: String,
        translation: String?,
    ): PreparedLyricsLine =
        PreparedLyricsLine(
            id = "line-$index",
            startMs = startMs,
            endMs = endMs,
            text = text,
            alignment = LyricsLineAlignment.START,
            direction = LyricsTextDirection.LTR,
            main =
                PreparedLyricsTrack(
                    text = text,
                    language = null,
                    words = ImmutableList.of(),
                    startMs = startMs,
                    endMs = endMs,
                ),
            backgrounds = ImmutableList.of(),
            translation = translation,
            romanizedText = null,
            phonetics = ImmutableList.of(),
            isInstrumental = false,
            translationTracks = ImmutableList.of(),
            romanizationTracks = ImmutableList.of(),
        )
}
