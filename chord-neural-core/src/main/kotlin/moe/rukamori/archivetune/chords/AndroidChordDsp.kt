/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.chords

import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

data class AndroidChordConfig(val chordVocab: List<String>) {
    companion object {
        fun parseAndValidate(json: String): AndroidChordConfig {
            val root = JSONObject(json)
            val input = root.getJSONObject("input")
            val output = root.getJSONObject("output")
            val inputShape = input.getJSONArray("shape")
            val outputShape = output.getJSONArray("shape")
            check(input.getString("name") == "features")
            check(output.getString("name") == "logits")
            check(inputShape.getInt(1) == AndroidChordModelSpec.SEQUENCE_LENGTH)
            check(inputShape.getInt(2) == AndroidChordModelSpec.INPUT_BINS)
            check(outputShape.getInt(1) == AndroidChordModelSpec.SEQUENCE_LENGTH)
            check(outputShape.getInt(2) == AndroidChordModelSpec.OUTPUT_CLASSES)
            check(root.getInt("sampleRate") == AndroidChordModelSpec.SAMPLE_RATE)
            check(root.getInt("hopLength") == AndroidChordContract.HOP_LENGTH)
            check(root.optBoolean("normalizationInGraph", false))
            val vocabulary = root.getJSONArray("chordVocab")
            check(vocabulary.length() == AndroidChordModelSpec.OUTPUT_CLASSES)
            return AndroidChordConfig(List(vocabulary.length()) { index -> vocabulary.getString(index) })
        }
    }
}

internal object AndroidChordContract {
    const val HOP_LENGTH = 2_048
    const val FFT_SIZE = 512
    const val CQT_MAGIC = 0x5451434d
}

data class AndroidChordOctavePlan(
    val index: Int,
    val hopLength: Int,
    val fftSize: Int,
    val binStart: Int,
    val binCount: Int,
)

data class AndroidChordCqtPlan(
    val sampleRate: Double,
    val hopLength: Int,
    val nBins: Int,
    val earlyDownsampleCount: Int,
    val tapCount: Int,
    val rowOffsets: IntArray,
    val fftBins: IntArray,
    val coefficients: FloatArray,
    val downsampleHalfCoefficients: FloatArray,
    val octaves: List<AndroidChordOctavePlan>,
) {
    fun validate(): AndroidChordCqtPlan = also {
        check(abs(sampleRate - AndroidChordModelSpec.SAMPLE_RATE) <= 0.001)
        check(hopLength == AndroidChordContract.HOP_LENGTH)
        check(nBins == AndroidChordModelSpec.INPUT_BINS)
        check(earlyDownsampleCount == 1)
        check(tapCount == 255)
        check(octaves.size == 6)
        check(octaves.all { octave -> octave.fftSize == AndroidChordContract.FFT_SIZE })
        check(rowOffsets.size == nBins + 1)
        check(coefficients.size == fftBins.size * 2)
        val spectrumBins = AndroidChordContract.FFT_SIZE / 2 + 1
        for (o in octaves) {
            check(o.hopLength > 0) { "Invalid CQT octave hop length" }
            check(o.binStart >= 0 && o.binCount >= 0 && o.binStart + o.binCount <= nBins)
        }
        for (bin in 0 until nBins) {
            val s = rowOffsets[bin]; val e = rowOffsets[bin + 1]
            check(s in 0..e && e <= fftBins.size) { "Invalid CQT coefficient row" }
        }
        for (b in fftBins) check(b in 0 until spectrumBins) { "CQT plan references FFT bin $b outside spectrum" }
    }

    companion object {
        fun decode(bytes: ByteArray): AndroidChordCqtPlan {
            check(bytes.size >= 128) { "Invalid CQT plan artifact" }
            val reader = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun intAt(offset: Int): Int {
                check(offset >= 0 && offset + 4 <= bytes.size) { "CQT plan range is outside artifact" }
                return reader.getInt(offset)
            }
            fun doubleAt(offset: Int): Double {
                check(offset >= 0 && offset + 8 <= bytes.size) { "CQT plan range is outside artifact" }
                return reader.getDouble(offset)
            }
            fun floatAt(offset: Int): Float {
                check(offset >= 0 && offset + 4 <= bytes.size) { "CQT plan range is outside artifact" }
                return reader.getFloat(offset)
            }

            check(intAt(0) == AndroidChordContract.CQT_MAGIC) { "Invalid CQT plan artifact" }
            val headerSize = intAt(8)
            check(headerSize == 128) { "Unsupported CQT plan header size $headerSize" }
            val sampleRate = doubleAt(16)
            val hopLength = intAt(24)
            val nBins = intAt(28)
            val earlyDownsampleCount = intAt(36)
            val octaveCount = intAt(48)
            val tapCount = intAt(52)
            val coefficientCount = intAt(56)
            val payloadSize = intAt(60)
            check(nBins >= 0 && octaveCount >= 0 && tapCount >= 0 && coefficientCount >= 0 && payloadSize >= 0)
            check(headerSize.toLong() + payloadSize.toLong() == bytes.size.toLong()) { "CQT plan payload size mismatch" }
            val octavesOffset = intAt(72)
            val rowOffsetsOffset = intAt(76)
            val fftBinsOffset = intAt(80)
            val coefficientsOffset = intAt(84)
            val downsampleOffset = intAt(92)

            fun checkedOffset(base: Int, index: Int, stride: Int, width: Int): Int {
                val offset = base.toLong() + index.toLong() * stride.toLong()
                check(offset >= 0 && offset + width <= bytes.size.toLong()) { "CQT plan range is outside artifact" }
                return offset.toInt()
            }
            val octaves =
                List(octaveCount) { index ->
                    val base = checkedOffset(octavesOffset, index, 32, 32)
                    AndroidChordOctavePlan(
                        index = intAt(base),
                        hopLength = intAt(base + 12),
                        fftSize = intAt(base + 16),
                        binStart = intAt(base + 20),
                        binCount = intAt(base + 24),
                    )
                }
            val rowOffsets = IntArray(nBins + 1) { index -> intAt(checkedOffset(rowOffsetsOffset, index, 4, 4)) }
            val fftBins = IntArray(coefficientCount) { index -> intAt(checkedOffset(fftBinsOffset, index, 4, 4)) }
            val coefficients = FloatArray(coefficientCount * 2) { index -> floatAt(checkedOffset(coefficientsOffset, index, 4, 4)) }
            val halfCount = (tapCount + 1) / 2
            val half = FloatArray(halfCount) { index -> floatAt(checkedOffset(downsampleOffset, index, 4, 4)) }
            return AndroidChordCqtPlan(
                sampleRate = sampleRate,
                hopLength = hopLength,
                nBins = nBins,
                earlyDownsampleCount = earlyDownsampleCount,
                tapCount = tapCount,
                rowOffsets = rowOffsets,
                fftBins = fftBins,
                coefficients = coefficients,
                downsampleHalfCoefficients = half,
                octaves = octaves,
            )
        }
    }
}

private val chordDspPool =
    Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 6),
        object : ThreadFactory {
            private val counter = AtomicInteger(1)
            override fun newThread(r: Runnable): Thread =
                Thread(r, "ChordDsp-${counter.getAndIncrement()}").apply { isDaemon = true }
        },
    )

private val sharedChordRealFft = AndroidChordRealFft(AndroidChordContract.FFT_SIZE)

fun computeAndroidChordCqt(
    audio: FloatArray,
    plan: AndroidChordCqtPlan,
    cancellationCheck: () -> Unit = {},
): FloatArray {
    plan.validate()
    val levels = ArrayList<FloatArray>(plan.earlyDownsampleCount + plan.octaves.size + 1)
    levels += audio
    repeat(plan.earlyDownsampleCount + plan.octaves.size) {
        cancellationCheck()
        levels += downsampleAndroidChord(levels.last(), plan)
    }
    val frameCount =
        plan.octaves.minOfOrNull { octave ->
            val level = plan.earlyDownsampleCount + octave.index
            check(level in levels.indices) { "CQT octave references unavailable downsample level" }
            1 + levels[level].size / octave.hopLength
        } ?: 0
    if (frameCount == 0) return FloatArray(0)

    val output = FloatArray(frameCount * plan.nBins)
    val nBins = plan.nBins
    val rowOffsets = plan.rowOffsets
    val fftBins = plan.fftBins
    val coeffs = plan.coefficients
    val fftSize = AndroidChordContract.FFT_SIZE
    val halfFft = fftSize ushr 1

    val processOctave: (AndroidChordOctavePlan) -> Unit = { octave ->
        val level = levels[plan.earlyDownsampleCount + octave.index]
        val levelLen = level.size; val hop = octave.hopLength
        val binStart = octave.binStart; val binCount = octave.binCount
        val zRe = FloatArray(halfFft); val zIm = FloatArray(halfFft)
        val specRe = FloatArray(halfFft + 1); val specIm = FloatArray(halfFft + 1)

        for (frameIndex in 0 until frameCount) {
            if (frameIndex and 0x1f == 0) cancellationCheck()
            val baseOffset = frameIndex * hop - halfFft
            if (baseOffset >= 0 && baseOffset + fftSize <= levelLen) {
                var k = 0; var s = baseOffset
                while (k < halfFft) { zRe[k] = level[s]; zIm[k] = level[s + 1]; s += 2; k++ }
            } else {
                var k = 0; var s = baseOffset
                while (k < halfFft) {
                    zRe[k] = if (s in 0 until levelLen) level[s] else 0f
                    val s1 = s + 1
                    zIm[k] = if (s1 in 0 until levelLen) level[s1] else 0f
                    s += 2; k++
                }
            }
            sharedChordRealFft.forwardPacked(zRe, zIm, specRe, specIm)
            val outBase = frameIndex * nBins + binStart
            for (localBin in 0 until binCount) {
                val globalBin = binStart + localBin
                val start = rowOffsets[globalBin]; val end = rowOffsets[globalBin + 1]
                var sumRe = 0f; var sumIm = 0f; var cIdx = start; var c2 = start shl 1
                while (cIdx < end) {
                    val fb = fftBins[cIdx]
                    val cRe = coeffs[c2]; val cIm = coeffs[c2 + 1]
                    val sRe = specRe[fb]; val sIm = specIm[fb]
                    sumRe += cRe * sRe - cIm * sIm
                    sumIm += cRe * sIm + cIm * sRe
                    cIdx++; c2 += 2
                }
                output[outBase + localBin] = ln(sqrt(sumRe * sumRe + sumIm * sumIm) + 1e-6f)
            }
        }
    }

    val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 5)
    if (workers >= 2 && frameCount >= 32) {
        val futures = ArrayList<Future<*>>(plan.octaves.size - 1)
        for (i in 1 until plan.octaves.size) {
            val oct = plan.octaves[i]
            futures += chordDspPool.submit(Callable { processOctave(oct) })
        }
        processOctave(plan.octaves[0])
        for (f in futures) f.get()
    } else {
        for (oct in plan.octaves) processOctave(oct)
    }
    return output
}

internal fun downsampleAndroidChord(input: FloatArray, plan: AndroidChordCqtPlan): FloatArray {
    val inputSize = input.size
    val outputCount = (inputSize + 1) / 2
    val delay = (plan.tapCount - 1) / 2
    val gain = sqrt(2f)
    val half = plan.downsampleHalfCoefficients
    val h0 = half[0]
    val out = FloatArray(outputCount)

    val computeRange: (Int, Int) -> Unit = { from, until ->
        val safeStart = ((delay + 1) / 2).coerceIn(from, until)
        val safeEnd = ((inputSize - 1 - delay) / 2 + 1).coerceIn(safeStart, until)
        for (oi in from until safeStart) {
            val center = oi shl 1
            var sum = if (center < inputSize) input[center] * h0 else 0f
            for (d in 1..delay) {
                var pair = 0f
                val l = center - d; if (l >= 0) pair += input[l]
                val r = center + d; if (r < inputSize) pair += input[r]
                sum += pair * half[d]
            }
            out[oi] = sum * gain
        }
        for (oi in safeStart until safeEnd) {
            val center = oi shl 1
            var sum = input[center] * h0
            var d = 1
            while (d <= delay) {
                sum += (input[center - d] + input[center + d]) * half[d]
                d++
            }
            out[oi] = sum * gain
        }
        for (oi in safeEnd until until) {
            val center = oi shl 1
            var sum = if (center < inputSize) input[center] * h0 else 0f
            for (d in 1..delay) {
                var pair = 0f
                val l = center - d; if (l >= 0) pair += input[l]
                val r = center + d; if (r < inputSize) pair += input[r]
                sum += pair * half[d]
            }
            out[oi] = sum * gain
        }
    }

    val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 5)
    if (workers >= 2 && outputCount >= 4096) {
        val chunk = (outputCount + workers - 1) / workers
        val futures = ArrayList<Future<*>>(workers - 1)
        for (w in 1 until workers) {
            val from = w * chunk
            val until = minOf(outputCount, from + chunk)
            if (from < until) futures += chordDspPool.submit(Callable { computeRange(from, until) })
        }
        computeRange(0, minOf(outputCount, chunk))
        for (f in futures) f.get()
    } else {
        computeRange(0, outputCount)
    }
    return out
}

fun smoothAndroidChordArgmax(
    logits: FloatArray,
    frameCount: Int,
    windowCount: Int,
): IntArray {
    val sequenceLength = AndroidChordModelSpec.SEQUENCE_LENGTH
    val classes = AndroidChordModelSpec.OUTPUT_CLASSES
    require(logits.size == windowCount * sequenceLength * classes) { "Invalid chord logits buffer" }
    val out = IntArray(frameCount)
    val running = FloatArray(classes)
    for (window in 0 until windowCount) {
        val winStart = window * sequenceLength
        if (winStart >= frameCount) break
        val localCount = minOf(frameCount, winStart + sequenceLength) - winStart
        val winBase = window * sequenceLength * classes
        running.fill(0f)
        for (n in 0..minOf(4, sequenceLength - 1)) {
            val row = winBase + n * classes
            for (c in 0 until classes) running[c] += logits[row + c]
        }
        for (local in 0 until localCount) {
            if (local > 0) {
                val rem = local - 5
                if (rem >= 0) {
                    val row = winBase + rem * classes
                    for (c in 0 until classes) running[c] -= logits[row + c]
                }
                val add = local + 4
                if (add < sequenceLength) {
                    val row = winBase + add * classes
                    for (c in 0 until classes) running[c] += logits[row + c]
                }
            }
            var bestClass = 0; var bestVal = running[0]
            for (c in 1 until classes) {
                val v = running[c]
                if (v > bestVal) { bestVal = v; bestClass = c }
            }
            out[winStart + local] = bestClass
        }
    }
    return out
}

fun androidChordPredictionsToEvents(
    predictions: IntArray,
    logits: FloatArray,
    frameCount: Int,
    vocabulary: List<String>,
    durationMs: Long,
): List<ChordEvent> {
    if (predictions.isEmpty()) return emptyList()
    val result = mutableListOf<ChordEvent>()
    var start = 0
    while (start < predictions.size) {
        val clazz = predictions[start]
        var end = start + 1
        while (end < predictions.size && predictions[end] == clazz) end++
        val raw = vocabulary.getOrNull(clazz) ?: "N"
        if (raw != "N" && raw != "X") {
            val startMs = androidChordFrameToMs(start)
            val endMs = androidChordFrameToMs(end).coerceAtMost(durationMs).coerceAtLeast(startMs + 1L)
            result +=
                ChordEvent(
                    startMs = startMs,
                    endMs = endMs,
                    name = prettyAndroidChord(raw),
                    confidence = androidChordSegmentConfidence(logits, clazz, start, end, frameCount),
                )
        }
        start = end
    }
    return result
}

internal fun androidChordSegmentConfidence(
    logits: FloatArray,
    clazz: Int,
    start: Int,
    end: Int,
    frameCount: Int,
): Float {
    val sequenceLength = AndroidChordModelSpec.SEQUENCE_LENGTH
    val classes = AndroidChordModelSpec.OUTPUT_CLASSES
    var accumulated = 0f
    var count = 0
    for (frameIndex in start until minOf(end, frameCount)) {
        val window = frameIndex / sequenceLength
        val local = frameIndex % sequenceLength
        val base = (window * sequenceLength + local) * classes
        var max = Float.NEGATIVE_INFINITY
        for (i in 0 until classes) max = maxOf(max, logits[base + i])
        var denom = 0f
        for (i in 0 until classes) denom += exp((logits[base + i] - max).toDouble()).toFloat()
        if (denom > 0f) {
            accumulated += exp((logits[base + clazz] - max).toDouble()).toFloat() / denom
            count++
        }
    }
    return if (count == 0) 0f else accumulated / count
}

internal fun prettyAndroidChord(raw: String): String {
    val separator = raw.indexOf(':')
    if (separator < 0) return raw
    val root = raw.substring(0, separator)
    val quality = raw.substring(separator + 1)
    val suffix =
        when (quality) {
            "min" -> "m"
            "dim" -> "dim"
            "aug" -> "aug"
            "min6" -> "m6"
            "maj6" -> "6"
            "min7" -> "m7"
            "minmaj7" -> "mMaj7"
            "maj7" -> "maj7"
            "7" -> "7"
            "dim7" -> "dim7"
            "hdim7" -> "m7b5"
            "sus2" -> "sus2"
            "sus4" -> "sus4"
            else -> quality
        }
    return root + suffix
}

internal fun androidChordFrameToMs(frame: Int): Long =
    frame.toLong() * AndroidChordContract.HOP_LENGTH * 1_000L / AndroidChordModelSpec.SAMPLE_RATE

private class AndroidChordRealFft(size: Int) {
    private val half = size ushr 1
    private val cosHalf = FloatArray(half / 2 + 1) { k -> cos(2.0 * PI * k / size).toFloat() }
    private val sinHalf = FloatArray(half / 2 + 1) { k -> sin(2.0 * PI * k / size).toFloat() }
    private val twR = FloatArray(half / 2) { i -> cos(2.0 * PI * i / half).toFloat() }
    private val twI = FloatArray(half / 2) { i -> (-sin(2.0 * PI * i / half)).toFloat() }
    private val bitRev = IntArray(half).also { t ->
        var j = 0
        for (i in 1 until half) {
            var bit = half ushr 1
            while (j and bit != 0) { j = j xor bit; bit = bit ushr 1 }
            j = j xor bit; t[i] = j
        }
    }

    fun forwardPacked(zRe: FloatArray, zIm: FloatArray, outRe: FloatArray, outIm: FloatArray) {
        val rev = bitRev
        for (i in 1 until half) {
            val j = rev[i]
            if (i < j) {
                val tr = zRe[i]; zRe[i] = zRe[j]; zRe[j] = tr
                val ti = zIm[i]; zIm[i] = zIm[j]; zIm[j] = ti
            }
        }
        var length = 2
        while (length <= half) {
            val h = length ushr 1; val step = half / length; var base = 0
            while (base < half) {
                var twIdx = 0
                for (offset in 0 until h) {
                    val wr = twR[twIdx]; val wi = twI[twIdx]
                    val even = base + offset; val odd = even + h
                    val or = zRe[odd]; val oi = zIm[odd]
                    val tr = wr * or - wi * oi; val ti = wr * oi + wi * or
                    val er = zRe[even]; val ei = zIm[even]
                    zRe[odd] = er - tr; zIm[odd] = ei - ti
                    zRe[even] = er + tr; zIm[even] = ei + ti
                    twIdx += step
                }
                base += length
            }
            length = length shl 1
        }
        val z0r = zRe[0]; val z0i = zIm[0]
        outRe[0] = z0r + z0i; outIm[0] = 0f
        outRe[half] = z0r - z0i; outIm[half] = 0f
        val quarter = half ushr 1
        for (k in 1..quarter) {
            val mk = half - k
            val zkr = zRe[k]; val zki = zIm[k]; val zmkr = zRe[mk]; val zmki = zIm[mk]
            val ar = 0.5f * (zkr + zmkr); val ai = 0.5f * (zki - zmki)
            val br = 0.5f * (zki + zmki); val bi = -0.5f * (zkr - zmkr)
            val c = cosHalf[k]; val s = -sinHalf[k]
            val tr = c * br - s * bi; val ti = c * bi + s * br
            outRe[k] = ar + tr; outIm[k] = ai + ti
            outRe[mk] = ar - tr; outIm[mk] = -ai + ti
        }
    }
}
