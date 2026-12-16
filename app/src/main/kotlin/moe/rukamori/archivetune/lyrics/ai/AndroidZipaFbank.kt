/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure-Kotlin 16 kHz Kaldi 80-bin Log-Mel Filterbank + 100 Hz vocal high-pass filter,
 * exact 1-to-1 port of `stem-worker/src/align.rs` for ZIPA acoustic inference.
 */
object AndroidZipaFbank {
    const val TARGET_SAMPLE_RATE = 16_000
    const val FRAME_LEN = 400 // 25 ms at 16 kHz
    const val FRAME_SHIFT = 160 // 10 ms at 16 kHz
    const val FFT_SIZE = 512
    const val NUM_BINS = 80
    private const val LOW_FREQ = 20.0f
    private const val HIGH_FREQ = 8000.0f
    private const val PREEMPH = 0.97f
    private const val LOG_FLOOR = 1.1920929e-7f

    private val poveyWindow: FloatArray by lazy {
        FloatArray(FRAME_LEN) { i ->
            val a = 2.0 * PI * i.toDouble() / (FRAME_LEN - 1).toDouble()
            (0.5 - 0.5 * cos(a)).pow(0.85).toFloat()
        }
    }

    private class MelFilter(
        val bins: IntArray,
        val weights: FloatArray,
    )

    private val melBank: Array<MelFilter> by lazy {
        val nBins = FFT_SIZE / 2 + 1
        val melLow = hzToMel(LOW_FREQ)
        val melHigh = hzToMel(HIGH_FREQ)
        val melDelta = (melHigh - melLow) / (NUM_BINS + 1).toFloat()
        val fftBinWidth = TARGET_SAMPLE_RATE.toFloat() / FFT_SIZE.toFloat()

        Array(NUM_BINS) { m ->
            val leftMel = melLow + m * melDelta
            val centerMel = melLow + (m + 1) * melDelta
            val rightMel = melLow + (m + 2) * melDelta
            val binList = ArrayList<Int>(16)
            val weightList = ArrayList<Float>(16)
            for (k in 0 until nBins) {
                val mel = hzToMel(k * fftBinWidth)
                val up = (mel - leftMel) / (centerMel - leftMel)
                val down = (rightMel - mel) / (rightMel - centerMel)
                val w = minOf(up, down).coerceAtLeast(0f)
                if (w > 0f) {
                    binList.add(k)
                    weightList.add(w)
                }
            }
            MelFilter(
                bins = binList.toIntArray(),
                weights = weightList.toFloatArray(),
            )
        }
    }

    private val bitReverse512: IntArray by lazy {
        IntArray(FFT_SIZE) { i ->
            var x = i
            var rev = 0
            repeat(9) { // log2(512) == 9
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            rev
        }
    }

    private val cosTable512: FloatArray by lazy {
        FloatArray(FFT_SIZE / 2) { k -> cos(-2.0 * PI * k / FFT_SIZE).toFloat() }
    }

    private val sinTable512: FloatArray by lazy {
        FloatArray(FFT_SIZE / 2) { k -> sin(-2.0 * PI * k / FFT_SIZE).toFloat() }
    }

    /** First-order high-pass filter (~100 Hz at 16 kHz) clearing kick/808 sub-bass. */
    fun applyVocalHighpass100hz(audio: FloatArray): FloatArray {
        val out = audio.copyOf()
        applyVocalHighpass100hzInPlace(out)
        return out
    }

    /** In-place variant avoiding an extra multi-megabyte PCM allocation on mobile. */
    fun applyVocalHighpass100hzInPlace(audio: FloatArray) {
        if (audio.size < 2) return
        val alpha = 0.9622f
        var prevIn = audio[0]
        var prevOut = prevIn
        for (i in 1 until audio.size) {
            val curIn = audio[i]
            val curOut = alpha * (prevOut + curIn - prevIn)
            audio[i] = curOut
            prevIn = curIn
            prevOut = curOut
        }
    }

    /** Computes flat `[numFrames * 80]` Kaldi log-mel features (`snip_edges = false`). */
    fun computeKaldiFbank(
        audio: FloatArray,
        onCheckActive: () -> Unit = {},
    ): FloatArray {
        if (audio.isEmpty()) return FloatArray(0)
        val numFrames = (audio.size + FRAME_SHIFT / 2) / FRAME_SHIFT
        if (numFrames == 0) return FloatArray(0)
        val features = FloatArray(numFrames * NUM_BINS)
        computeKaldiFbankRange(audio, features, 0, numFrames, onCheckActive)
        return features
    }

    /** Multi-core parallel Kaldi log-mel computation yielding bit-identical output to [computeKaldiFbank]. */
    suspend fun computeKaldiFbankParallel(
        audio: FloatArray,
        workers: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
        onCheckActive: () -> Unit = {},
    ): FloatArray {
        if (audio.isEmpty()) return FloatArray(0)
        val numFrames = (audio.size + FRAME_SHIFT / 2) / FRAME_SHIFT
        if (numFrames == 0) return FloatArray(0)
        val features = FloatArray(numFrames * NUM_BINS)
        val workerCount = workers.coerceIn(1, 4)
        if (workerCount <= 1 || numFrames < 256) {
            computeKaldiFbankRange(audio, features, 0, numFrames, onCheckActive)
            return features
        }
        // Trigger lazy table initialization once before spawning workers.
        poveyWindow
        melBank
        bitReverse512
        cosTable512
        sinTable512

        val chunk = (numFrames + workerCount - 1) / workerCount
        coroutineScope {
            (0 until workerCount).map { w ->
                val startF = w * chunk
                val endF = (startF + chunk).coerceAtMost(numFrames)
                async(Dispatchers.Default) {
                    if (startF < endF) {
                        AndroidMmBertLyricsClassifier.withReducedComputePriority {
                            computeKaldiFbankRange(audio, features, startF, endF, onCheckActive)
                        }
                    }
                }
            }.awaitAll()
        }
        return features
    }

    private fun computeKaldiFbankRange(
        audio: FloatArray,
        features: FloatArray,
        startFrame: Int,
        endFrame: Int,
        onCheckActive: () -> Unit,
    ) {
        val window = poveyWindow
        val bank = melBank
        val n = audio.size
        val halfWin = FRAME_LEN / 2

        val halfFft = FFT_SIZE ushr 1
        val frame = FloatArray(FRAME_LEN)
        val zRe = FloatArray(halfFft)
        val zIm = FloatArray(halfFft)
        val specRe = FloatArray(halfFft + 1)
        val specIm = FloatArray(halfFft + 1)
        val power = FloatArray(halfFft + 1)
        val invFrameLen = 1f / FRAME_LEN.toFloat()

        for (f in startFrame until endFrame) {
            if ((f and 0xFF) == 0) onCheckActive()
            val center = f * FRAME_SHIFT + FRAME_SHIFT / 2
            val start = center - halfWin

            var mean = 0f
            if (start >= 0 && start + FRAME_LEN <= n) {
                for (i in 0 until FRAME_LEN) {
                    val v = audio[start + i]
                    frame[i] = v
                    mean += v
                }
            } else {
                for (i in 0 until FRAME_LEN) {
                    var idx = start + i
                    if (idx < 0) idx = (-idx).coerceAtMost(n - 1)
                    else if (idx >= n) idx = (2 * n - 1 - idx).coerceIn(0, n - 1)
                    val v = audio[idx]
                    frame[i] = v
                    mean += v
                }
            }
            mean *= invFrameLen

            var prev = frame[0] - mean
            zRe[0] = (prev - PREEMPH * prev) * window[0]
            var cur1 = frame[1] - mean
            zIm[0] = (cur1 - PREEMPH * prev) * window[1]
            prev = cur1
            val halfFrame = FRAME_LEN ushr 1
            var k = 1
            while (k < halfFrame) {
                val i0 = k shl 1
                val c0 = frame[i0] - mean
                zRe[k] = (c0 - PREEMPH * prev) * window[i0]
                val c1 = frame[i0 + 1] - mean
                zIm[k] = (c1 - PREEMPH * c0) * window[i0 + 1]
                prev = c1
                k++
            }
            while (k < halfFft) {
                zRe[k] = 0f
                zIm[k] = 0f
                k++
            }

            realFft512(zRe, zIm, specRe, specIm)

            for (bin in 0..halfFft) {
                val re = specRe[bin]
                val im = specIm[bin]
                power[bin] = re * re + im * im
            }

            val dstBase = f * NUM_BINS
            for (m in 0 until NUM_BINS) {
                val filter = bank[m]
                val bins = filter.bins
                val weights = filter.weights
                var energy = 0f
                for (j in bins.indices) {
                    energy += weights[j] * power[bins[j]]
                }
                features[dstBase + m] = ln(energy.coerceAtLeast(LOG_FLOOR))
            }
        }
    }

    private fun hzToMel(hz: Float): Float =
        (1127.0 * ln(1.0 + hz.toDouble() / 700.0)).toFloat()

    private val bitReverse256 = IntArray(256).also { t ->
        var j = 0
        for (i in 1 until 256) {
            var bit = 128
            while (j and bit != 0) { j = j xor bit; bit = bit ushr 1 }
            j = j xor bit; t[i] = j
        }
    }
    private val cosTable256 = FloatArray(128) { i -> kotlin.math.cos(2.0 * Math.PI * i / 256.0).toFloat() }
    private val sinTable256 = FloatArray(128) { i -> (-kotlin.math.sin(2.0 * Math.PI * i / 256.0)).toFloat() }
    private val cosUnpack512 = FloatArray(129) { i -> kotlin.math.cos(2.0 * Math.PI * i / 512.0).toFloat() }
    private val sinUnpack512 = FloatArray(129) { i -> kotlin.math.sin(2.0 * Math.PI * i / 512.0).toFloat() }

    /** Half-size Real FFT for N = 512 using a 256-point complex FFT. */
    private fun realFft512(zRe: FloatArray, zIm: FloatArray, outRe: FloatArray, outIm: FloatArray) {
        val rev = bitReverse256
        for (i in 1 until 256) {
            val j = rev[i]
            if (i < j) {
                val tr = zRe[i]; zRe[i] = zRe[j]; zRe[j] = tr
                val ti = zIm[i]; zIm[i] = zIm[j]; zIm[j] = ti
            }
        }
        val twR = cosTable256; val twI = sinTable256
        var len = 2
        while (len <= 256) {
            val halfLen = len ushr 1; val step = 256 / len; var i = 0
            while (i < 256) {
                var twIdx = 0
                for (j in 0 until halfLen) {
                    val wr = twR[twIdx]; val wi = twI[twIdx]
                    val even = i + j; val odd = even + halfLen
                    val or = zRe[odd]; val oi = zIm[odd]
                    val vr = or * wr - oi * wi; val vi = or * wi + oi * wr
                    val ur = zRe[even]; val ui = zIm[even]
                    zRe[odd] = ur - vr; zIm[odd] = ui - vi
                    zRe[even] = ur + vr; zIm[even] = ui + vi
                    twIdx += step
                }
                i += len
            }
            len = len shl 1
        }
        val z0r = zRe[0]; val z0i = zIm[0]
        outRe[0] = z0r + z0i; outIm[0] = 0f
        outRe[256] = z0r - z0i; outIm[256] = 0f
        for (k in 1..128) {
            val mk = 256 - k
            val zkr = zRe[k]; val zki = zIm[k]; val zmkr = zRe[mk]; val zmki = zIm[mk]
            val ar = 0.5f * (zkr + zmkr); val ai = 0.5f * (zki - zmki)
            val br = 0.5f * (zki + zmki); val bi = -0.5f * (zkr - zmkr)
            val c = cosUnpack512[k]; val s = -sinUnpack512[k]
            val tr = c * br - s * bi; val ti = c * bi + s * br
            outRe[k] = ar + tr; outIm[k] = ai + ti
            outRe[mk] = ar - tr; outIm[mk] = -ai + ti
        }
    }
}
