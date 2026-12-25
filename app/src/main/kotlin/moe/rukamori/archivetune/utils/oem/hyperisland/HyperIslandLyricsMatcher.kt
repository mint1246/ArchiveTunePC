/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.graphics.Color
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import moe.rukamori.archivetune.db.entities.FormatEntity
import moe.rukamori.archivetune.db.entities.codecLabel
import moe.rukamori.archivetune.lyrics.LyricsSyncType
import moe.rukamori.archivetune.lyrics.PreparedLyrics
import moe.rukamori.archivetune.lyrics.PreparedLyricsLine
import moe.rukamori.archivetune.lyrics.PreparedLyricsWord
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

data class HyperIslandLyricSnapshot(
    val lineIndex: Int,
    val previousLine: String?,
    val primaryLine: String,
    val secondaryLine: String?,
    val lineStartMs: Long,
    val lineEndMs: Long,
    val nextTransitionMs: Long?,
    val isInstrumental: Boolean,
    val words: List<PreparedLyricsWord> = emptyList(),
    val activeWordIndex: Int = -1,
    val nextWordTransitionMs: Long? = null,
)

data class HyperIslandKaraokeSequence(
    val frames: List<CharSequence>,
    val initialFrame: Int,
    val stepIntervalMs: Int,
)

/**
 * Pure helper for resolving the active synced lyric line, previous/next/translation lines,
 * 8-keyframe native ViewFlipper word-by-word karaoke sequences (for both word-synced and
 * line-synced tracks), playback duration formatting, and compact quality/DSP badges.
 */
object HyperIslandLyricsMatcher {
    private const val SYNC_LEAD_MS = 250L
    private const val ACTIVE_WORD_COLOR = Color.WHITE
    private const val SUNG_WORD_COLOR = 0xE8FFFFFF.toInt()
    private const val UNSUNG_WORD_COLOR = 0x5AFFFFFF
    private const val ACTIVE_WORD_POP_SCALE = 1.06f
    const val KARAOKE_FRAME_COUNT = 8
    const val PAUSED_FLIP_INTERVAL_MS = 600_000

    fun matchActiveLine(
        preparedLyrics: PreparedLyrics?,
        positionMs: Long,
        showTranslationOrNextLine: Boolean,
        instrumentalPlaceholder: String,
    ): HyperIslandLyricSnapshot? {
        if (preparedLyrics == null || preparedLyrics.lines.isEmpty()) return null
        if (preparedLyrics.syncType == LyricsSyncType.PLAIN) {
            val firstText = preparedLyrics.lines.firstOrNull { it.text.isNotBlank() }?.text?.trim() ?: return null
            val secondText =
                if (showTranslationOrNextLine) {
                    preparedLyrics.lines.drop(1).firstOrNull { it.text.isNotBlank() }?.text?.trim()
                } else {
                    null
                }
            return HyperIslandLyricSnapshot(
                lineIndex = 0,
                previousLine = null,
                primaryLine = firstText,
                secondaryLine = secondText,
                lineStartMs = 0L,
                lineEndMs = 0L,
                nextTransitionMs = null,
                isInstrumental = false,
            )
        }

        val lines = preparedLyrics.lines
        val index = findLineIndex(lines, positionMs)
        if (index < 0) {
            val firstUpcoming = lines.firstOrNull { !it.isInstrumental && it.text.isNotBlank() }
            val firstStart = lines.firstOrNull()?.startMs ?: 0L
            return HyperIslandLyricSnapshot(
                lineIndex = -1,
                previousLine = null,
                primaryLine = instrumentalPlaceholder,
                secondaryLine = if (showTranslationOrNextLine) firstUpcoming?.text?.trim() else null,
                lineStartMs = 0L,
                lineEndMs = firstStart,
                nextTransitionMs = lines.firstOrNull()?.startMs,
                isInstrumental = true,
            )
        }

        val active = lines[index]
        val prevLineText =
            if (index > 0) {
                lines
                    .subList(0, index)
                    .lastOrNull { !it.isInstrumental && it.text.isNotBlank() }
                    ?.text
                    ?.trim()
            } else {
                null
            }
        val nextLine = lines.getOrNull(index + 1)
        val isInstrumental = active.isInstrumental || active.text.isBlank()
        val primary = if (isInstrumental) instrumentalPlaceholder else active.text.trim()

        val secondary =
            if (!showTranslationOrNextLine) {
                null
            } else {
                active.translation?.trim()?.takeIf { it.isNotEmpty() && !it.equals(primary, ignoreCase = true) }
                    ?: active.romanizedText?.trim()?.takeIf { it.isNotEmpty() && !it.equals(primary, ignoreCase = true) }
                    ?: lines
                        .drop(index + 1)
                        .firstOrNull { !it.isInstrumental && it.text.isNotBlank() }
                        ?.text
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && !it.equals(primary, ignoreCase = true) }
            }

        val words = if (isInstrumental) emptyList() else active.main.words
        val activeWordIdx = findActiveWordIndex(words, positionMs)
        val nextWordMs =
            if (words.isNotEmpty()) {
                val target = positionMs + SYNC_LEAD_MS
                words.firstOrNull { it.startMs > target }?.startMs
            } else {
                null
            }

        val effectiveEnd =
            active.endMs.takeIf { it > active.startMs }
                ?: nextLine?.startMs?.takeIf { it > active.startMs }
                ?: (active.startMs + 3_500L)

        return HyperIslandLyricSnapshot(
            lineIndex = index,
            previousLine = prevLineText,
            primaryLine = primary,
            secondaryLine = secondary,
            lineStartMs = active.startMs,
            lineEndMs = effectiveEnd,
            nextTransitionMs = nextLine?.startMs,
            isInstrumental = isInstrumental,
            words = words,
            activeWordIndex = activeWordIdx,
            nextWordTransitionMs = nextWordMs,
        )
    }

    /**
     * Generates [KARAOKE_FRAME_COUNT] progressive native QHD+ `SpannableStringBuilder` keyframes
     * so SystemUI's inner `ViewFlipper` smoothly crossfades word-by-word across the line at 120fps
     * with only ONE `notify()` per lyric line! Works for both word-synced and line-synced lyrics.
     */
    fun buildWordKaraokeSequence(
        snapshot: HyperIslandLyricSnapshot,
        positionMs: Long,
        playbackSpeed: Float,
        animateWords: Boolean,
        isPlaying: Boolean,
    ): HyperIslandKaraokeSequence {
        if (!animateWords || snapshot.isInstrumental || snapshot.primaryLine.isBlank()) {
            return HyperIslandKaraokeSequence(
                frames = List(KARAOKE_FRAME_COUNT) { snapshot.primaryLine },
                initialFrame = 0,
                stepIntervalMs = PAUSED_FLIP_INTERVAL_MS,
            )
        }

        val effectiveWords = resolveTimedWords(snapshot)
        if (effectiveWords.size <= 1) {
            return HyperIslandKaraokeSequence(
                frames = List(KARAOKE_FRAME_COUNT) { snapshot.primaryLine },
                initialFrame = 0,
                stepIntervalMs = PAUSED_FLIP_INTERVAL_MS,
            )
        }

        val startMs = effectiveWords.first().startMs
        val endMs = effectiveWords.last().endMs.coerceAtLeast(startMs + 800L)
        val totalDurationMs = (endMs - startMs).coerceAtLeast(800L)

        // Generate 7 progressive keyframes across [startMs..endMs] + 1 held full-line keyframe at index 7
        val activeSteps = KARAOKE_FRAME_COUNT - 1
        val frames =
            List(KARAOKE_FRAME_COUNT) { frameIdx ->
                if (frameIdx >= activeSteps) {
                    buildStyledLine(effectiveWords, endMs + 100L, popActiveWord = false)
                } else {
                    val sampleFraction = (frameIdx.toFloat() + 0.5f) / activeSteps.toFloat()
                    val sampleTimeMs = startMs + (totalDurationMs * sampleFraction).toLong()
                    buildStyledLine(effectiveWords, sampleTimeMs, popActiveWord = true)
                }
            }

        val clampedElapsed = (positionMs + SYNC_LEAD_MS - startMs).coerceIn(0L, totalDurationMs)
        val initialFrame =
            ((clampedElapsed.toFloat() / totalDurationMs.toFloat()) * activeSteps)
                .toInt()
                .coerceIn(0, activeSteps)

        val safeSpeed = playbackSpeed.coerceIn(0.25f, 4f)
        val rawInterval = ((totalDurationMs / activeSteps.toFloat()) / safeSpeed).toLong()
        val intervalMs =
            if (isPlaying) {
                rawInterval.coerceIn(170L, 1_400L).toInt()
            } else {
                PAUSED_FLIP_INTERVAL_MS
            }

        return HyperIslandKaraokeSequence(
            frames = frames,
            initialFrame = initialFrame,
            stepIntervalMs = intervalMs,
        )
    }

    internal fun resolveTimedWords(snapshot: HyperIslandLyricSnapshot): List<PreparedLyricsWord> {
        if (snapshot.words.isNotEmpty()) {
            return snapshot.words.filter { it.text.isNotBlank() }
        }
        val tokens = snapshot.primaryLine.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val start = snapshot.lineStartMs.coerceAtLeast(0L)
        val duration = (snapshot.lineEndMs - start).coerceAtLeast(1_200L)
        val totalChars = tokens.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
        var cursorMs = start
        return tokens.mapIndexed { idx, token ->
            val weight = token.length.coerceAtLeast(1).toDouble() / totalChars.toDouble()
            val wordDur = (duration * weight).toLong().coerceAtLeast(90L)
            val wordEnd = if (idx == tokens.lastIndex) start + duration else (cursorMs + wordDur).coerceAtMost(start + duration)
            val result = PreparedLyricsWord(text = token, startMs = cursorMs, endMs = wordEnd.coerceAtLeast(cursorMs + 1L))
            cursorMs = wordEnd
            result
        }
    }

    private fun buildStyledLine(
        words: List<PreparedLyricsWord>,
        sampleTimeMs: Long,
        popActiveWord: Boolean,
    ): CharSequence {
        val builder = SpannableStringBuilder()
        var activeIdx = -1
        for (i in words.indices) {
            if (sampleTimeMs >= words[i].startMs) activeIdx = i else break
        }
        words.forEachIndexed { idx, word ->
            val token = word.text.trim()
            if (token.isEmpty()) return@forEachIndexed
            if (builder.isNotEmpty()) builder.append(' ')
            val start = builder.length
            builder.append(token)
            val end = builder.length

            val color =
                when {
                    idx < activeIdx -> SUNG_WORD_COLOR
                    idx == activeIdx -> ACTIVE_WORD_COLOR
                    else -> UNSUNG_WORD_COLOR
                }
            builder.setSpan(
                ForegroundColorSpan(color),
                start,
                end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            if (popActiveWord && idx == activeIdx) {
                builder.setSpan(
                    RelativeSizeSpan(ACTIVE_WORD_POP_SCALE),
                    start,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return builder
    }

    fun formatDurationMs(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    internal fun findLineIndex(
        lines: List<PreparedLyricsLine>,
        positionMs: Long,
        leadMs: Long = SYNC_LEAD_MS,
    ): Int {
        if (lines.isEmpty()) return -1
        val target = positionMs + leadMs
        var low = 0
        var high = lines.lastIndex
        while (low <= high) {
            val mid = (low + high).ushr(1)
            if (lines[mid].startMs <= target) {
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return high
    }

    internal fun findActiveWordIndex(
        words: List<PreparedLyricsWord>,
        positionMs: Long,
        leadMs: Long = SYNC_LEAD_MS,
    ): Int {
        if (words.isEmpty()) return -1
        val target = positionMs + leadMs
        var active = -1
        for (i in words.indices) {
            if (words[i].startMs <= target) {
                active = i
            } else {
                break
            }
        }
        return active
    }

    /**
     * Builds a compact pill/header badge combining codec/bitrate + non-default playback speed/pitch.
     * Example outputs: "OPUS 160k", "FLAC", "1.25x", "OPUS 160k · 1.25x · +2st".
     */
    fun buildPlaybackBadge(
        format: FormatEntity?,
        speed: Float,
        pitchMultiplier: Float,
    ): String? {
        val parts = mutableListOf<String>()

        format?.let { fmt ->
            val codec = fmt.codecLabel()
            val kbps = (fmt.bitrate / 1000).takeIf { it > 0 }
            val quality =
                if (codec.equals("Lossless", ignoreCase = true)) {
                    "FLAC"
                } else if (kbps != null) {
                    "$codec ${kbps}k"
                } else {
                    codec
                }
            if (quality.isNotBlank()) parts.add(quality)
        }

        if (abs(speed - 1f) >= 0.04f) {
            val formattedSpeed =
                if (abs(speed - speed.roundToInt()) < 0.04f) {
                    "${speed.roundToInt()}x"
                } else {
                    String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "x"
                }
            parts.add(formattedSpeed)
        }

        if (pitchMultiplier > 0f && abs(pitchMultiplier - 1f) >= 0.015f) {
            val semitones = (12.0 * (ln(pitchMultiplier.toDouble()) / ln(2.0)))
            val roundedHalf = (semitones * 2.0).roundToInt() / 2.0
            if (abs(roundedHalf) >= 0.5) {
                val sign = if (roundedHalf > 0) "+" else ""
                val text =
                    if (abs(roundedHalf - roundedHalf.roundToInt()) < 0.05) {
                        "$sign${roundedHalf.roundToInt()}st"
                    } else {
                        String.format(Locale.US, "%s%.1fst", sign, roundedHalf)
                    }
                parts.add(text)
            }
        }

        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}
