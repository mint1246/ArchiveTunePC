/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.rukamori.archivetune.modelruntime.AndroidOnnxSession
import timber.log.Timber
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class AlignWordRecord(
    val lineIdx: Int,
    val text: String,
    val startTok: Int,
    val endTok: Int,
)

data class AlignedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

data class AlignedLyricLine(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isBackground: Boolean,
    val words: List<AlignedWord>,
)

data class ZipaWindowedOutput(
    val logProbs: FloatArray,
    val logProbsBg: FloatArray?,
    val totalOutFrames: Int,
    val vocabSize: Int,
)

/**
 * Pure-Kotlin windowed ZIPA inference + 3-pass Dual-Vocal CTC Viterbi forced alignment +
 * Apple Music / BetterLyrics TTML serialization, exact 1-to-1 port of `stem-worker/src/align.rs`.
 */
object AndroidCtcDualVocalAligner {
    const val WINDOW_FRAMES = 1000 // 10.0 s at 10ms/frame
    const val OVERLAP_FRAMES = 200 // 2.0 s overlap
    const val DEFAULT_BATCH_SIZE = 4 // optimal per-window throughput on ARM64 XNNPACK big cores
    private const val NEG_INF_THRESHOLD = -1e30f

    fun stripNonSungSectionTags(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val cleaned = StringBuilder(trimmed.length)
        var depth = 0
        for (ch in trimmed) {
            when (ch) {
                '[' -> depth++
                ']' -> if (depth > 0) depth--
                else -> if (depth == 0) cleaned.append(ch)
            }
        }
        val out = cleaned.toString().trim().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
        return out.ifEmpty { null }
    }

    fun normalizeWordForG2p(word: String): String {
        val out = StringBuilder(word.length + 2)
        for (i in word.indices) {
            val ch = word[i]
            if ((ch == '\'' || ch == '"' || ch == '/' || ch == '-' || ch == ':') &&
                i > 0 &&
                i + 1 < word.length &&
                word[i - 1] in '0'..'9' &&
                word[i + 1] in '0'..'9'
            ) {
                out.append(' ')
            } else {
                out.append(ch)
            }
        }
        return out.toString()
    }

    fun splitDisplayWords(line: String): List<String> {
        val ws = line.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (ws.size > 1) return ws
        val trimmed = line.trim()
        val cjk = trimmed.count { c -> c in '\u3040'..'\u30FF' || c in '\u4E00'..'\u9FFF' }
        if (cjk >= 4 && ws.size == 1) {
            return trimmed.chunked(3)
        }
        return ws
    }

    fun loadZipaTokens(file: File): Map<String, Int> {
        val map = HashMap<String, Int>(256)
        file.forEachLine(Charsets.UTF_8) { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 2) {
                val id = parts[1].toIntOrNull()
                if (id != null && id >= 4) {
                    map[parts[0]] = id
                }
            }
        }
        return map
    }

    fun ipaToZipaTokenIds(ipa: String, vocab: Map<String, Int>): IntArray {
        val ids = ArrayList<Int>(ipa.length)
        for (ch in ipa) {
            if (ch.isWhitespace() || ch in "ˈˌ_-.,!?\"'()ː") continue
            val mapped = when (ch) {
                'ɡ' -> 'g'
                'ɫ' -> 'l'
                'ᵻ' -> 'ɨ'
                'ɝ' -> 'ɜ'
                'ɚ' -> 'ə'
                else -> ch
            }
            vocab[mapped.toString()]?.let(ids::add)
        }
        return ids.toIntArray()
    }

    private data class ZipaWindowSpec(
        val index: Int,
        val start: Int,
        val end: Int,
        val isLast: Boolean,
    ) {
        val len: Int get() = end - start
    }

    suspend fun runZipaWindowed(
        session: AndroidOnnxSession,
        fbank: FloatArray,
        totalFrames: Int,
        maxBatchSize: Int = DEFAULT_BATCH_SIZE,
        onWindowProgress: (Float) -> Unit = {},
    ): ZipaWindowedOutput {
        val stride = WINDOW_FRAMES - OVERLAP_FRAMES
        val windows = ArrayList<ZipaWindowSpec>((totalFrames / stride) + 2)
        var winStart = 0
        var winIdx = 0
        while (winStart < totalFrames) {
            val winEnd = (winStart + WINDOW_FRAMES).coerceAtMost(totalFrames)
            val winLen = winEnd - winStart
            if (winLen < 8 && winIdx > 0) break
            val isLast = winEnd >= totalFrames
            windows += ZipaWindowSpec(index = winIdx, start = winStart, end = winEnd, isLast = isLast)
            if (isLast) break
            winStart += stride
            winIdx++
        }
        if (windows.isEmpty()) {
            return ZipaWindowedOutput(FloatArray(0), null, 0, 0)
        }

        val env = OrtEnvironment.getEnvironment()
        val stitchedChunks = ArrayList<FloatArray>(windows.size)
        val stitchedBgChunks = ArrayList<FloatArray>(windows.size)
        var hasBg = false
        var totalOutFrames = 0
        var vocabSize = 0
        var activeBatchSize = maxBatchSize.coerceAtLeast(1)

        var cursor = 0
        while (cursor < windows.size) {
            currentCoroutineContext().ensureActive()
            val first = windows[cursor]
            // Batch consecutive equal-length windows together to amortize GPU dispatch + weight reads.
            var batchCount = 1
            if (activeBatchSize > 1 && first.len == WINDOW_FRAMES) {
                while (batchCount < activeBatchSize &&
                    cursor + batchCount < windows.size &&
                    windows[cursor + batchCount].len == first.len
                ) {
                    batchCount++
                }
            }

            val batch = windows.subList(cursor, cursor + batchCount)
            val ran =
                if (batchCount > 1) {
                    runCatching {
                        runZipaBatch(env, session, fbank, batch)
                    }.onFailure { err ->
                        Timber.tag("LyricsAligner").w(err, "ZIPA batch=%d rejected by EP; falling back to batch=1", batchCount)
                        activeBatchSize = 1
                    }.getOrNull()
                } else {
                    null
                }

            val results = ran ?: batch.map { spec ->
                currentCoroutineContext().ensureActive()
                runZipaBatch(env, session, fbank, listOf(spec)).first()
            }

            for (item in results) {
                if (vocabSize == 0) vocabSize = item.vocabSize
                if (item.outFrames > 0) {
                    stitchedChunks += item.logProbs
                    if (item.logProbsBg != null) {
                        stitchedBgChunks += item.logProbsBg
                        hasBg = true
                    }
                    totalOutFrames += item.outFrames
                }
            }

            cursor += batchCount
            onWindowProgress(batch.last().end.toFloat() / totalFrames.toFloat().coerceAtLeast(1f))
        }

        val expectedLen = totalOutFrames * vocabSize
        val stitched = FloatArray(expectedLen)
        var offset = 0
        for (chunk in stitchedChunks) {
            chunk.copyInto(stitched, offset)
            offset += chunk.size
        }

        val stitchedBg = if (hasBg && stitchedBgChunks.sumOf { it.size } == expectedLen && expectedLen > 0) {
            val buf = FloatArray(expectedLen)
            var bgOffset = 0
            for (chunk in stitchedBgChunks) {
                chunk.copyInto(buf, bgOffset)
                bgOffset += chunk.size
            }
            buf
        } else {
            null
        }

        return ZipaWindowedOutput(
            logProbs = stitched,
            logProbsBg = stitchedBg,
            totalOutFrames = totalOutFrames,
            vocabSize = vocabSize,
        )
    }

    private class ZipaWindowChunk(
        val logProbs: FloatArray,
        val logProbsBg: FloatArray?,
        val outFrames: Int,
        val vocabSize: Int,
    )

    private fun runZipaBatch(
        env: OrtEnvironment,
        session: AndroidOnnxSession,
        fbank: FloatArray,
        batch: List<ZipaWindowSpec>,
    ): List<ZipaWindowChunk> {
        val batchSize = batch.size
        val winLen = batch[0].len
        val bins = AndroidZipaFbank.NUM_BINS
        val singleStride = winLen * bins
        val packed = FloatArray(batchSize * singleStride)
        val lens = LongArray(batchSize) { winLen.toLong() }
        for (b in 0 until batchSize) {
            val spec = batch[b]
            System.arraycopy(fbank, spec.start * bins, packed, b * singleStride, singleStride)
        }

        val xShape = longArrayOf(batchSize.toLong(), winLen.toLong(), bins.toLong())
        val lenShape = longArrayOf(batchSize.toLong())

        return OnnxTensor.createTensor(env, FloatBuffer.wrap(packed), xShape).use { xTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(lens), lenShape).use { xLensTensor ->
                session.run(mapOf("x" to xTensor, "x_lens" to xLensTensor)).use { outputs ->
                    val lpTensor = outputs.get("log_probs").orElseThrow() as OnnxTensor
                    val lpLensTensor = outputs.get("log_probs_len").orElseThrow() as OnnxTensor
                    val lpShape = lpTensor.info.shape
                    val maxOutT = lpShape[1].toInt()
                    val v = lpShape[2].toInt()
                    val lpBuf = lpTensor.floatBuffer
                    val lpData = FloatArray(lpBuf.remaining()).also { lpBuf.get(it) }
                    val lenBuf = lpLensTensor.longBuffer
                    val reportedLens = LongArray(lenBuf.remaining()).also { lenBuf.get(it) }

                    val bgOpt = outputs.get("log_probs_bg")
                    val bgData =
                        if (bgOpt.isPresent) {
                            val bgBuf = (bgOpt.get() as OnnxTensor).floatBuffer
                            FloatArray(bgBuf.remaining()).also { bgBuf.get(it) }
                        } else {
                            null
                        }

                    val out = ArrayList<ZipaWindowChunk>(batchSize)
                    val batchRowStride = maxOutT * v
                    for (b in 0 until batchSize) {
                        val spec = batch[b]
                        val reportedLen = reportedLens.getOrElse(b) { maxOutT.toLong() }.toInt()
                        val outT = reportedLen.coerceAtMost(maxOutT)
                        val scale = outT.toDouble() / spec.len.toDouble()
                        val leftTrim = if (spec.index == 0) 0 else ((OVERLAP_FRAMES * 0.5) * scale).roundToInt()
                        val rightTrim = if (spec.isLast) 0 else ((OVERLAP_FRAMES * 0.5) * scale).roundToInt()
                        val keepStart = leftTrim.coerceAtMost(outT)
                        val keepEnd = (outT - rightTrim).coerceAtLeast(keepStart)
                        val keepFrames = keepEnd - keepStart
                        if (keepFrames > 0) {
                            val base = b * batchRowStride
                            val lpSlice = lpData.copyOfRange(base + keepStart * v, base + keepEnd * v)
                            val bgSlice =
                                if (bgData != null && bgData.size >= base + keepEnd * v) {
                                    bgData.copyOfRange(base + keepStart * v, base + keepEnd * v)
                                } else {
                                    null
                                }
                            out += ZipaWindowChunk(lpSlice, bgSlice, keepFrames, v)
                        } else {
                            out += ZipaWindowChunk(FloatArray(0), null, 0, v)
                        }
                    }
                    out
                }
            }
        }
    }

    fun buildBlankStayPenalties(numTokens: Int, words: List<AlignWordRecord>): FloatArray {
        val penalties = FloatArray(numTokens + 1)
        for (w in words) {
            if (w.endTok > w.startTok + 1) {
                for (b in (w.startTok + 1) until w.endTok) {
                    if (b < penalties.size) penalties[b] = -0.35f
                }
            }
        }
        for (i in 0 until words.size - 1) {
            val a = words[i]
            val b = words[i + 1]
            if (a.lineIdx == b.lineIdx && a.endTok == b.startTok && a.endTok > 0 && a.endTok < penalties.size) {
                penalties[a.endTok] = -0.06f
            }
        }
        return penalties
    }

    fun ctcViterbiAlign(
        logProbs: FloatArray,
        logProbsOffset: Int,
        numFrames: Int,
        vocabSize: Int,
        tokens: IntArray,
        tokensStart: Int,
        tokensLen: Int,
        blankStayPenalties: FloatArray,
    ): Array<IntArray> {
        require(tokensLen > 0 && numFrames > 0) { "Cannot align empty tokens or empty frames" }
        val sLen = 2 * tokensLen + 1
        val states = IntArray(sLen)
        var repeatCount = 0
        var prevTok = -1
        for (i in 0 until tokensLen) {
            val tok = tokens[tokensStart + i].coerceAtMost(vocabSize - 1)
            states[2 * i + 1] = tok
            if (tok == prevTok) repeatCount++
            prevTok = tok
        }

        val stayPenalties = FloatArray(sLen)
        val penLimit = minOf(blankStayPenalties.size, tokensLen + 1)
        for (b in 0 until penLimit) {
            stayPenalties[b shl 1] = blankStayPenalties[b]
        }

        val canSkip = BooleanArray(sLen)
        for (s in 2 until sLen) {
            canSkip[s] = states[s] != 0 && states[s] != states[s - 2]
        }

        val negInf = Float.NEGATIVE_INFINITY
        var prev = FloatArray(sLen) { negInf }
        var curr = FloatArray(sLen) { negInf }
        val back = ByteArray(numFrames * sLen)

        prev[0] = logProbs[logProbsOffset + states[0]]
        if (sLen > 1) {
            prev[1] = logProbs[logProbsOffset + states[1]]
        }

        val canPruneLower = numFrames >= tokensLen + repeatCount + 2
        val lastFrameIdx = numFrames - 1

        for (t in 1 until numFrames) {
            val rowBase = logProbsOffset + t * vocabSize
            val bpBase = t * sLen
            curr.fill(negInf)

            val sMax = minOf(sLen - 1, 1 + (t shl 1))
            val sMin =
                if (canPruneLower) {
                    maxOf(0, (sLen - 2) - ((lastFrameIdx - t) shl 1))
                } else {
                    0
                }

            var s = sMin
            if (s == 0 && s <= sMax) {
                val best0 = prev[0] + stayPenalties[0]
                if (best0 > NEG_INF_THRESHOLD) {
                    curr[0] = best0 + logProbs[rowBase + states[0]]
                    back[bpBase] = 0
                }
                s = 1
            }
            if (s == 1 && s <= sMax) {
                var best1 = prev[1] + stayPenalties[1]
                var step1: Byte = 0
                val p0 = prev[0]
                if (p0 > best1) {
                    best1 = p0
                    step1 = 1
                }
                if (best1 > NEG_INF_THRESHOLD) {
                    curr[1] = best1 + logProbs[rowBase + states[1]]
                    back[bpBase + 1] = step1
                }
                s = 2
            }

            val blankLp = logProbs[rowBase]
            // Align to even (blank) state first if s is odd
            if ((s and 1) == 1 && s <= sMax) {
                var best = prev[s]
                var step: Byte = 0
                val p1 = prev[s - 1]
                if (p1 > best) { best = p1; step = 1 }
                if (canSkip[s]) {
                    val p2 = prev[s - 2]
                    if (p2 > best) { best = p2; step = 2 }
                }
                if (best > NEG_INF_THRESHOLD) {
                    curr[s] = best + logProbs[rowBase + states[s]]
                    back[bpBase + s] = step
                }
                s++
            }
            // Main unrolled loop: even s (blank: canSkip=false, emit=blankLp) + odd s+1 (token: stayPenalty=0)
            while (s + 1 <= sMax) {
                // Even state s (blank)
                var bestB = prev[s] + stayPenalties[s]
                var stepB: Byte = 0
                val prevTokBefore = prev[s - 1]
                if (prevTokBefore > bestB) { bestB = prevTokBefore; stepB = 1 }
                if (bestB > NEG_INF_THRESHOLD) {
                    curr[s] = bestB + blankLp
                    back[bpBase + s] = stepB
                }
                // Odd state s + 1 (token)
                val sOdd = s + 1
                var bestT = prev[sOdd]
                var stepT: Byte = 0
                val p1 = prev[s]
                if (p1 > bestT) { bestT = p1; stepT = 1 }
                if (canSkip[sOdd]) {
                    val p2 = prevTokBefore
                    if (p2 > bestT) { bestT = p2; stepT = 2 }
                }
                if (bestT > NEG_INF_THRESHOLD) {
                    curr[sOdd] = bestT + logProbs[rowBase + states[sOdd]]
                    back[bpBase + sOdd] = stepT
                }
                s += 2
            }
            if (s == sMax) {
                var bestB = prev[s] + stayPenalties[s]
                var stepB: Byte = 0
                val p1 = prev[s - 1]
                if (p1 > bestB) { bestB = p1; stepB = 1 }
                if (bestB > NEG_INF_THRESHOLD) {
                    curr[s] = bestB + blankLp
                    back[bpBase + s] = stepB
                }
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }

        var s = if (sLen >= 2 && prev[sLen - 2] > prev[sLen - 1]) sLen - 2 else sLen - 1
        if (prev[s] <= NEG_INF_THRESHOLD) {
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (idx in 0 until sLen) {
                if (prev[idx] > NEG_INF_THRESHOLD && prev[idx] > bestVal) {
                    bestVal = prev[idx]
                    bestIdx = idx
                }
            }
            s = bestIdx
        }

        val path = IntArray(numFrames)
        path[numFrames - 1] = s
        for (t in numFrames - 1 downTo 1) {
            val step = back[t * sLen + s].toInt() and 0xFF
            s = (s - step).coerceAtLeast(0)
            path[t - 1] = s
        }

        val spans = Array(tokensLen) { intArrayOf(Int.MAX_VALUE, 0) }
        for (t in 0 until numFrames) {
            val stateIdx = path[t]
            if ((stateIdx and 1) == 1) {
                val tokIdx = stateIdx ushr 1
                if (t < spans[tokIdx][0]) spans[tokIdx][0] = t
                if (t + 1 > spans[tokIdx][1]) spans[tokIdx][1] = t + 1
            }
        }

        var lastFrame = 0
        for (span in spans) {
            if (span[0] == Int.MAX_VALUE) {
                span[0] = lastFrame
                span[1] = (lastFrame + 1).coerceAtMost(numFrames)
            } else {
                lastFrame = span[1]
            }
        }
        return spans
    }

    fun isParenthesizedLine(line: String): Boolean {
        val t = line.trim()
        return t.startsWith('(') && t.endsWith(')') && t.length >= 3
    }

    fun isEchoOfAnchor(candidate: String, anchor: String): Boolean {
        fun normWords(s: String): List<String> =
            s.split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotEmpty).map(String::lowercase)

        val candWords = normWords(candidate)
        val ancWords = normWords(anchor)
        if (candWords.isEmpty() || ancWords.isEmpty()) return false
        var matched = 0
        var longStemHit = false
        for (cw in candWords) {
            val hit = ancWords.any { aw ->
                when {
                    aw == cw -> {
                        if (cw.length >= 5) longStemHit = true
                        true
                    }
                    cw.length >= 5 && aw.length >= 5 && cw.regionMatches(0, aw, 0, 5) -> {
                        longStemHit = true
                        true
                    }
                    else -> cw.length >= 4 && aw.length >= 4 && cw.regionMatches(0, aw, 0, 4)
                }
            }
            if (hit) matched++
        }
        return longStemHit || (matched.toFloat() / candWords.size.toFloat()) >= 0.45f
    }

    private fun headBActivity(bgLp: FloatArray, vocabSize: Int, startF: Int, endF: Int): Pair<Float, Int> {
        val totalFrames = bgLp.size / vocabSize.coerceAtLeast(1)
        val sf = startF.coerceAtMost(totalFrames)
        val ef = endF.coerceAtMost(totalFrames)
        if (ef <= sf || vocabSize <= 1) return 0f to 0
        var nonBlankSum = 0f
        var activeFrames = 0
        for (t in sf until ef) {
            val pBlk = exp(bgLp[t * vocabSize].toDouble()).toFloat().coerceIn(0f, 1f)
            val pNb = 1f - pBlk
            nonBlankSum += pNb
            if (pNb >= 0.12f) activeFrames++
        }
        return (nonBlankSum / (ef - sf).toFloat()) to activeFrames
    }

    private fun meanTokenConfidence(
        logProbs: FloatArray,
        vocabSize: Int,
        tokens: IntArray,
        tokensStart: Int,
        tokensLen: Int,
        spans: Array<IntArray>,
        spansStart: Int,
    ): Float {
        if (tokensLen == 0) return Float.NEGATIVE_INFINITY
        val totalFrames = logProbs.size / vocabSize.coerceAtLeast(1)
        var sum = 0f
        var count = 0
        for (k in 0 until tokensLen) {
            val tok = tokens[tokensStart + k].coerceAtMost(vocabSize - 1)
            val sf = spans[spansStart + k][0]
            val ef = spans[spansStart + k][1]
            if (sf >= totalFrames || ef <= sf) continue
            val end = ef.coerceAtMost(totalFrames)
            var best = Float.NEGATIVE_INFINITY
            for (t in sf until end) {
                val v = logProbs[t * vocabSize + tok]
                if (v > best) best = v
            }
            if (best.isFinite()) {
                sum += best
                count++
            }
        }
        return if (count == 0) Float.NEGATIVE_INFINITY else sum / count.toFloat()
    }

    fun alignLinesWithDualVocal(
        lines: List<String>,
        wordRecords: List<AlignWordRecord>,
        flatTokens: IntArray,
        logProbs: FloatArray,
        logProbsBg: FloatArray?,
        totalOutFrames: Int,
        vocabSize: Int,
        frameMs: Double,
        durationMs: Long,
    ): List<AlignedLyricLine> {
        val blankPenalties = buildBlankStayPenalties(flatTokens.size, wordRecords)
        val tokenSpans = ctcViterbiAlign(
            logProbs = logProbs,
            logProbsOffset = 0,
            numFrames = totalOutFrames,
            vocabSize = vocabSize,
            tokens = flatTokens,
            tokensStart = 0,
            tokensLen = flatTokens.size,
            blankStayPenalties = blankPenalties,
        )

        val isOverlap = BooleanArray(lines.size)
        val isBackground = BooleanArray(lines.size)
        val bgLineSpans = HashMap<Int, Array<IntArray>>()

        if (logProbsBg != null) {
            val lineTokStart = IntArray(lines.size) { Int.MAX_VALUE }
            val lineTokEnd = IntArray(lines.size)
            val lineWords = Array(lines.size) { mutableListOf<AlignWordRecord>() }
            for (w in wordRecords) {
                if (w.endTok > w.startTok) {
                    if (w.startTok < lineTokStart[w.lineIdx]) lineTokStart[w.lineIdx] = w.startTok
                    if (w.endTok > lineTokEnd[w.lineIdx]) lineTokEnd[w.lineIdx] = w.endTok
                }
                lineWords[w.lineIdx].add(w)
            }

            val lineFrameStart = IntArray(lines.size)
            val lineFrameEnd = IntArray(lines.size)
            for (i in lines.indices) {
                val ts = lineTokStart[i]
                val te = lineTokEnd[i]
                if (ts < te && te <= tokenSpans.size) {
                    lineFrameStart[i] = tokenSpans[ts][0]
                    lineFrameEnd[i] = tokenSpans[te - 1][1]
                }
            }

            val safeFrameMs = frameMs.coerceAtLeast(1.0)
            val padAfter = (1400.0 / safeFrameMs).roundToInt()
            val minOverlapFrames = (300.0 / safeFrameMs).roundToInt().coerceAtLeast(4)
            val echoOnsetDelay = (250.0 / safeFrameMs).roundToInt().coerceAtLeast(2)
            val minStaggerFrames = (120.0 / safeFrameMs).roundToInt().coerceAtLeast(2)

            var lastLeadIdx: Int? = if (lines.isNotEmpty() && lineTokStart[0] < lineTokEnd[0]) 0 else null
            var bgCountOnAnchor = 0
            val anchorWithBg = mutableListOf<Int>()

            for (i in 1 until lines.size) {
                val ts = lineTokStart[i]
                val te = lineTokEnd[i]
                val nTok = (te - ts).coerceAtLeast(0)
                if (ts >= te || nTok < 2 || te > flatTokens.size) continue

                val anchorIdx = lastLeadIdx
                if (anchorIdx == null) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }
                val isParen = isParenthesizedLine(lines[i])
                val maxBgForAnchor = if (isParen) 2 else 1
                if (bgCountOnAnchor >= maxBgForAnchor) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }
                val ancS = lineFrameStart[anchorIdx]
                val ancE = lineFrameEnd[anchorIdx]
                if (ancE <= ancS) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }

                val nextStartCap = if (i + 1 < lines.size && lineFrameEnd[i + 1] > lineFrameStart[i + 1] && lineFrameStart[i + 1] > ancS) {
                    lineFrameStart[i + 1]
                } else {
                    totalOutFrames
                }
                val winS = ancS
                val winE = minOf(ancE + padAfter, nextStartCap, totalOutFrames)
                if (winE <= winS + nTok + 2) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }

                val localWords = lineWords[i].map { w ->
                    AlignWordRecord(
                        lineIdx = 0,
                        text = w.text,
                        startTok = (w.startTok - ts).coerceAtLeast(0),
                        endTok = (w.endTok - ts).coerceAtLeast(0),
                    )
                }
                val localPen = buildBlankStayPenalties(nTok, localWords)
                val localSpans = runCatching {
                    ctcViterbiAlign(
                        logProbs = logProbsBg,
                        logProbsOffset = winS * vocabSize,
                        numFrames = winE - winS,
                        vocabSize = vocabSize,
                        tokens = flatTokens,
                        tokensStart = ts,
                        tokensLen = nTok,
                        blankStayPenalties = localPen,
                    )
                }.getOrNull()
                if (localSpans == null) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }

                val globalBgSpans = Array(nTok) { k -> intArrayOf(localSpans[k][0] + winS, localSpans[k][1] + winS) }
                val bgS = globalBgSpans[0][0]
                val bgE = globalBgSpans[nTok - 1][1]
                val ovS = maxOf(bgS, ancS)
                val ovE = minOf(bgE, ancE)
                val overlap = (ovE - ovS).coerceAtLeast(0)
                val bgDurFrames = (bgE - bgS).coerceAtLeast(0)
                val maxSaneFrames = ((nTok * 600.0 + 2500.0) / safeFrameMs).toInt()
                val overlapFrac = overlap.toFloat() / bgDurFrames.coerceAtLeast(1).toFloat()

                if (overlap < minOverlapFrames ||
                    overlapFrac < 0.28f ||
                    bgDurFrames < nTok ||
                    bgDurFrames > maxSaneFrames
                ) {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                    continue
                }

                val (meanNb, activeFrames) = headBActivity(logProbsBg, vocabSize, ovS, ovE)
                val confSerial = meanTokenConfidence(logProbs, vocabSize, flatTokens, ts, nTok, tokenSpans, ts)
                val confBg = meanTokenConfidence(logProbsBg, vocabSize, flatTokens, ts, nTok, globalBgSpans, 0)
                val isEcho = isEchoOfAnchor(lines[i], lines[anchorIdx])
                val p1S = lineFrameStart[i]
                val detachedFromPass1 = p1S > 0 && bgE <= p1S

                val accept = when {
                    isParen ->
                        meanNb >= 0.12f &&
                            activeFrames >= 3 &&
                            ((confBg > -5.5f && confBg > confSerial + 0.55f) ||
                                (confSerial < -4.5f && confBg > -5.2f))
                    isEcho ->
                        bgS >= ancS + echoOnsetDelay &&
                            confSerial < -3.5f &&
                            meanNb >= 0.16f &&
                            activeFrames >= 4 &&
                            confBg > -4.2f &&
                            confBg > confSerial + 1.4f
                    else -> {
                        val onsetOk = bgS >= ancS + minStaggerFrames || confBg > -2.5f
                        val jumpOk = !detachedFromPass1 || confSerial < -3.6f
                        onsetOk &&
                            jumpOk &&
                            confSerial <= -2.6f &&
                            meanNb >= 0.16f &&
                            activeFrames >= 4 &&
                            confBg > -4.6f &&
                            confBg > confSerial + 1.4f
                    }
                }

                if (accept) {
                    isOverlap[i] = true
                    isBackground[i] = isParen || overlapFrac >= 0.65f
                    bgCountOnAnchor++
                    bgLineSpans[i] = globalBgSpans
                    if (anchorWithBg.lastOrNull() != anchorIdx) {
                        anchorWithBg.add(anchorIdx)
                    }
                } else {
                    lastLeadIdx = i
                    bgCountOnAnchor = 0
                }
            }

            // Pass 3: Re-align ONLY anchor lines that had promoted overlapping lines
            if (bgLineSpans.isNotEmpty()) {
                for (anchorIdx in anchorWithBg) {
                    val ats = lineTokStart[anchorIdx]
                    val ate = lineTokEnd[anchorIdx]
                    val aNtok = (ate - ats).coerceAtLeast(0)
                    if (ats >= ate || aNtok == 0 || ate > flatTokens.size) continue
                    val ancS = lineFrameStart[anchorIdx]
                    var nextLeadS = totalOutFrames
                    for (j in (anchorIdx + 1) until lines.size) {
                        if (!isOverlap[j] && lineFrameEnd[j] > lineFrameStart[j]) {
                            nextLeadS = lineFrameStart[j]
                            break
                        }
                    }
                    val winS = ancS.coerceAtMost(totalOutFrames)
                    val winE = nextLeadS.coerceAtMost(totalOutFrames)
                    if (winE <= winS + aNtok + 1) continue
                    val localWords = lineWords[anchorIdx].map { w ->
                        AlignWordRecord(
                            lineIdx = 0,
                            text = w.text,
                            startTok = (w.startTok - ats).coerceAtLeast(0),
                            endTok = (w.endTok - ats).coerceAtLeast(0),
                        )
                    }
                    val localPen = buildBlankStayPenalties(aNtok, localWords)
                    val localSpans = runCatching {
                        ctcViterbiAlign(
                            logProbs = logProbs,
                            logProbsOffset = winS * vocabSize,
                            numFrames = winE - winS,
                            vocabSize = vocabSize,
                            tokens = flatTokens,
                            tokensStart = ats,
                            tokensLen = aNtok,
                            blankStayPenalties = localPen,
                        )
                    }.getOrNull()
                    if (localSpans != null) {
                        for (k in 0 until aNtok) {
                            tokenSpans[ats + k] = intArrayOf(localSpans[k][0] + winS, localSpans[k][1] + winS)
                        }
                    }
                }

                for ((lineIdx, spans) in bgLineSpans) {
                    val ts = lineTokStart[lineIdx]
                    val te = lineTokEnd[lineIdx]
                    if (te - ts == spans.size) {
                        for (k in spans.indices) {
                            tokenSpans[ts + k] = spans[k]
                        }
                    }
                }
            }
        }

        return buildAlignedLines(lines, wordRecords, tokenSpans, isOverlap, isBackground, frameMs, durationMs)
    }

    private fun buildAlignedLines(
        lines: List<String>,
        words: List<AlignWordRecord>,
        tokenSpans: Array<IntArray>,
        isOverlap: BooleanArray,
        isBackground: BooleanArray,
        frameMs: Double,
        durationMs: Long,
    ): List<AlignedLyricLine> {
        val perLine = Array(lines.size) { mutableListOf<AlignedWord>() }
        val lineStart = LongArray(lines.size) { Long.MAX_VALUE }
        val lineEnd = LongArray(lines.size)
        var prevLeadEndMs = 0L
        val prevLineWordEnd = LongArray(lines.size)

        for (w in words) {
            val ov = isOverlap.getOrElse(w.lineIdx) { false }
            val minStartMs = if (ov) {
                prevLineWordEnd[w.lineIdx]
            } else {
                maxOf(prevLeadEndMs, prevLineWordEnd[w.lineIdx])
            }

            val (s, e) = if (w.endTok > w.startTok && w.endTok <= tokenSpans.size) {
                val sf = tokenSpans[w.startTok][0]
                val ef = tokenSpans[w.endTok - 1][1]
                val rawS = (sf.toDouble() * frameMs).roundToLong()
                val rawE = (ef.toDouble() * frameMs).roundToLong()
                val clampedS = rawS.coerceAtLeast(minStartMs).coerceAtMost((durationMs - 40L).coerceAtLeast(0L))
                val clampedE = rawE.coerceAtLeast(clampedS + 80L).coerceAtMost(durationMs)
                clampedS to clampedE
            } else {
                val clampedS = minStartMs.coerceAtMost((durationMs - 40L).coerceAtLeast(0L))
                val clampedE = (clampedS + 160L).coerceAtMost(durationMs)
                clampedS to clampedE
            }

            prevLineWordEnd[w.lineIdx] = e
            if (!ov) prevLeadEndMs = e

            if (s < lineStart[w.lineIdx]) lineStart[w.lineIdx] = s
            if (e > lineEnd[w.lineIdx]) lineEnd[w.lineIdx] = e
            perLine[w.lineIdx].add(AlignedWord(text = w.text, startMs = s, endMs = e))
        }

        val out = ArrayList<AlignedLyricLine>(lines.size)
        var lastLineEnd = 0L
        for (idx in lines.indices) {
            val bg = isBackground.getOrElse(idx) { false }
            val lineWordList = perLine[idx]
            if (lineWordList.size >= 2) {
                val w0 = lineWordList[0]
                val w1 = lineWordList[1]
                if ((w0.endMs - w0.startMs) <= 240L && (w1.startMs - w0.endMs) >= 1000L) {
                    val newE = w1.startMs
                    val newS = (w1.startMs - 180L).coerceAtLeast(0L)
                    lineWordList[0] = w0.copy(startMs = newS, endMs = newE)
                    lineStart[idx] = newS
                }
            }
            val (s, e) = if (lineStart[idx] != Long.MAX_VALUE) {
                lineStart[idx] to lineEnd[idx]
            } else {
                val fallbackS = lastLineEnd.coerceAtMost((durationMs - 100L).coerceAtLeast(0L))
                fallbackS to (fallbackS + 1000L).coerceAtMost(durationMs)
            }
            if (!bg) lastLineEnd = e
            out += AlignedLyricLine(
                text = lines[idx],
                startMs = s,
                endMs = e,
                isBackground = bg,
                words = lineWordList.toList(),
            )
        }
        return out
    }

    /**
     * Serializes aligned lines into Apple Music / BetterLyrics TTML format (`itunes:timing="Word"`),
     * nesting overlapping background-vocal lines inside `<span ttm:role="x-bg">` on their anchor
     * paragraph so Android's `TTMLParser` / `LyricsV2` / `LyricsEnhanced` render both word-level
     * karaoke sweep and dual-vocal background vocals natively.
     */
    fun formatAlignedLinesAsTtml(lines: List<AlignedLyricLine>, durationMs: Long): String {
        data class GroupedLine(
            val main: AlignedLyricLine,
            val backgrounds: MutableList<AlignedLyricLine> = mutableListOf(),
            val agent: String = "v1",
        )

        val grouped = ArrayList<GroupedLine>(lines.size)
        for (line in lines) {
            val prev = grouped.lastOrNull()
            if (line.isBackground && prev != null && !prev.main.isBackground) {
                prev.backgrounds.add(line)
            } else {
                grouped.add(GroupedLine(main = line, agent = if (line.isBackground) "v2" else "v1"))
            }
        }

        val totalEnd = maxOf(durationMs, lines.maxOfOrNull { it.endMs } ?: 0L)
        return buildString(lines.size * 160) {
            append("""<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Word">""")
            append('\n')
            append("  <head><metadata>")
            append("""<ttm:agent type="person" xml:id="v1"/>""")
            append("""<ttm:agent type="person" xml:id="v2"/>""")
            append("</metadata></head>\n")
            append("  <body dur=\"").append(formatTtmlTime(totalEnd)).append("\">\n")
            append("    <div begin=\"0.000s\" end=\"").append(formatTtmlTime(totalEnd)).append("\">\n")
            for (group in grouped) {
                val pStart = minOf(
                    group.main.startMs,
                    group.backgrounds.minOfOrNull { it.startMs } ?: group.main.startMs,
                )
                val pEnd = maxOf(
                    group.main.endMs,
                    group.backgrounds.maxOfOrNull { it.endMs } ?: group.main.endMs,
                )
                append("      <p begin=\"")
                    .append(formatTtmlTime(pStart))
                    .append("\" end=\"")
                    .append(formatTtmlTime(pEnd))
                    .append("\" ttm:agent=\"")
                    .append(group.agent)
                    .append("\">")

                appendWordSpans(this, group.main.words)
                for (bg in group.backgrounds) {
                    append("<span ttm:role=\"x-bg\">")
                    appendWordSpans(this, bg.words)
                    append("</span>")
                }
                append("</p>\n")
            }
            append("    </div>\n")
            append("  </body>\n")
            append("</tt>")
        }
    }

    private fun appendWordSpans(sb: StringBuilder, words: List<AlignedWord>) {
        words.forEachIndexed { index, word ->
            if (index > 0) sb.append(' ')
            sb.append("<span begin=\"")
                .append(formatTtmlTime(word.startMs))
                .append("\" end=\"")
                .append(formatTtmlTime(word.endMs))
                .append("\">")
                .append(escapeXml(word.text))
                .append("</span>")
        }
    }

    private fun formatTtmlTime(ms: Long): String =
        String.format(Locale.US, "%.3fs", ms.coerceAtLeast(0L) / 1000.0)

    private fun escapeXml(text: String): String =
        buildString(text.length) {
            for (ch in text) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(ch)
                }
            }
        }
}
