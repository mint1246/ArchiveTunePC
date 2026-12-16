/*
 * ArchiveTune (2026)
 * Ac Rukamori ? github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.sdk.stems

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Constants and DSP layout matching stem-worker/src/main.rs. */
object DemucsContract {
    const val SAMPLE_RATE = 44_100
    const val CHANNELS = 2
    const val SOURCES = 6
    const val NFFT = 4096
    const val HOP = 1024
    const val FREQ_BINS = 2048
    const val FRAMES = 44
    const val SEGMENT = SAMPLE_RATE
    const val STRIDE = 39_690 // 90% of the one-second segment.
    const val SHIFT_CONTEXT = SAMPLE_RATE / 4

    val MAG_SHAPE = longArrayOf(1, 4, FREQ_BINS.toLong(), FRAMES.toLong())
    val MIX_SHAPE = longArrayOf(1, 2, SEGMENT.toLong())
    const val FREQ_OUTPUT_SIZE = SOURCES * 4 * FREQ_BINS * FRAMES
    const val TIME_OUTPUT_SIZE = SOURCES * CHANNELS * SEGMENT
}

class DemucsDsp {
    private val realFft = FloatRealFft(DemucsContract.NFFT)
    private val hann = FloatArray(DemucsContract.NFFT) { i -> (0.5 - 0.5 * cos(2.0 * PI * i / DemucsContract.NFFT)).toFloat() }
    private val invFftScale = 1f / sqrt(DemucsContract.NFFT.toFloat())
    private val hannScaled = FloatArray(DemucsContract.NFFT) { i -> hann[i] * invFftScale }
    private val paddedLength = DemucsContract.HOP * DemucsContract.FRAMES + 2 * (DemucsContract.HOP / 2 * 3)
    private val centeredLength = paddedLength + DemucsContract.NFFT
    private val cropStart = DemucsContract.NFFT / 2 + DemucsContract.HOP / 2 * 3

    private val invCropEnvelope: FloatArray =
        run {
            val env = FloatArray(centeredLength)
            val hannSq = FloatArray(DemucsContract.NFFT) { i -> hann[i] * hann[i] }
            for (frame48 in 0 until DemucsContract.FRAMES + 4) {
                val start = frame48 * DemucsContract.HOP
                for (n in 0 until DemucsContract.NFFT) env[start + n] += hannSq[n]
            }
            FloatArray(DemucsContract.SEGMENT) { i ->
                val e = env[cropStart + i]
                if (e > 1e-11f) 1f / e else 0f
            }
        }

    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 5)

    fun stftMagnitude(mix: Array<FloatArray>): FloatArray {
        require(mix.size == DemucsContract.CHANNELS)
        require(mix.all { it.size == DemucsContract.SEGMENT })
        val le = (DemucsContract.SEGMENT + DemucsContract.HOP - 1) / DemucsContract.HOP
        check(le == DemucsContract.FRAMES)
        val manualLeft = DemucsContract.HOP / 2 * 3
        val manualRight = manualLeft + le * DemucsContract.HOP - DemucsContract.SEGMENT
        val output = FloatArray(4 * DemucsContract.FREQ_BINS * DemucsContract.FRAMES)

        val computeChannel: (Int) -> Unit = { channel ->
            val manual = reflectPad(mix[channel], manualLeft, manualRight)
            val half = DemucsContract.NFFT / 2
            val scratch = threadScratch.get()!!
            val zRe = scratch.zRe; val zIm = scratch.zIm
            val specRe = scratch.specRe; val specIm = scratch.specIm
            val complexChannel = channel * 2
            val reChanBase = complexChannel * DemucsContract.FREQ_BINS * DemucsContract.FRAMES
            val imChanBase = (complexChannel + 1) * DemucsContract.FREQ_BINS * DemucsContract.FRAMES
            val manualLen = manual.size

            for (frame in 0 until DemucsContract.FRAMES) {
                val start = (frame + 2) * DemucsContract.HOP - half
                if (start >= 0 && start + DemucsContract.NFFT <= manualLen) {
                    var k = 0; var idx = start
                    while (k < half) {
                        zRe[k] = manual[idx] * hann[k shl 1]
                        zIm[k] = manual[idx + 1] * hann[(k shl 1) + 1]
                        idx += 2; k++
                    }
                } else {
                    var k = 0
                    while (k < half) {
                        val n0 = k shl 1
                        zRe[k] = reflectedSample(manual, start + n0) * hann[n0]
                        zIm[k] = reflectedSample(manual, start + n0 + 1) * hann[n0 + 1]
                        k++
                    }
                }
                realFft.forwardPacked(zRe, zIm, specRe, specIm)
                var reIdx = reChanBase + frame
                var imIdx = imChanBase + frame
                for (freq in 0 until DemucsContract.FREQ_BINS) {
                    output[reIdx] = specRe[freq] * invFftScale
                    output[imIdx] = specIm[freq] * invFftScale
                    reIdx += DemucsContract.FRAMES
                    imIdx += DemucsContract.FRAMES
                }
            }
        }
        if (workerCount >= 2) {
            val f1 = dspPool.submit(Callable { computeChannel(1) })
            computeChannel(0)
            f1.get()
        } else {
            computeChannel(0); computeChannel(1)
        }
        return output
    }

    fun reconstruct(freq: FloatArray, time: FloatArray): Array<FloatArray> {
        require(freq.size == DemucsContract.FREQ_OUTPUT_SIZE) { "Unexpected freq_stems size ${freq.size}" }
        require(time.size == DemucsContract.TIME_OUTPUT_SIZE) { "Unexpected time_stems size ${time.size}" }
        val totalTracks = DemucsContract.SOURCES * DemucsContract.CHANNELS
        val output = Array(totalTracks) { FloatArray(DemucsContract.SEGMENT) }

        val reconstructTrack: (Int) -> Unit = { trackIdx ->
            val source = trackIdx / DemucsContract.CHANNELS
            val channel = trackIdx % DemucsContract.CHANNELS
            val half = DemucsContract.NFFT / 2
            val scratch = threadScratch.get()!!
            val ola = scratch.ola
            ola.fill(0f)
            val specRe = scratch.specRe; val specIm = scratch.specIm
            val zRe = scratch.zRe; val zIm = scratch.zIm
            val complexChannel = channel * 2
            val reChanBase = (source * 4 + complexChannel) * DemucsContract.FREQ_BINS * DemucsContract.FRAMES
            val imChanBase = (source * 4 + complexChannel + 1) * DemucsContract.FREQ_BINS * DemucsContract.FRAMES

            for (frame in 0 until DemucsContract.FRAMES) {
                var reIdx = reChanBase + frame
                var imIdx = imChanBase + frame
                for (f in 0 until DemucsContract.FREQ_BINS) {
                    specRe[f] = freq[reIdx]; specIm[f] = freq[imIdx]
                    reIdx += DemucsContract.FRAMES; imIdx += DemucsContract.FRAMES
                }
                specIm[0] = 0f; specRe[half] = 0f; specIm[half] = 0f
                realFft.inverseUnscaledPacked(specRe, specIm, zRe, zIm)
                val start = (frame + 2) * DemucsContract.HOP
                var k = 0; var dst = start
                while (k < half) {
                    val n0 = k shl 1
                    ola[dst] += zRe[k] * hannScaled[n0]
                    ola[dst + 1] += zIm[k] * hannScaled[n0 + 1]
                    dst += 2; k++
                }
            }
            val outputChannel = output[trackIdx]
            val timeBase = trackIdx * DemucsContract.SEGMENT
            for (i in 0 until DemucsContract.SEGMENT) {
                outputChannel[i] = ola[cropStart + i] * invCropEnvelope[i] + time[timeBase + i]
            }
        }

        if (workerCount >= 2) {
            val workers = minOf(workerCount, totalTracks)
            val chunkSize = (totalTracks + workers - 1) / workers
            val futures = ArrayList<Future<*>>(workers - 1)
            for (w in 1 until workers) {
                val from = w * chunkSize
                val until = minOf(totalTracks, from + chunkSize)
                if (from < until) futures += dspPool.submit(Callable { for (t in from until until) reconstructTrack(t) })
            }
            for (t in 0 until minOf(totalTracks, chunkSize)) reconstructTrack(t)
            for (f in futures) f.get()
        } else {
            for (t in 0 until totalTracks) reconstructTrack(t)
        }
        return output
    }

    private class WorkerScratch(half: Int, centeredLen: Int) {
        val zRe = FloatArray(half)
        val zIm = FloatArray(half)
        val specRe = FloatArray(half + 1)
        val specIm = FloatArray(half + 1)
        val ola = FloatArray(centeredLen)
    }

    private val threadScratch = ThreadLocal.withInitial { WorkerScratch(DemucsContract.NFFT / 2, centeredLength) }

    private companion object {
        val dspPool =
            Executors.newFixedThreadPool(
                Runtime.getRuntime().availableProcessors().coerceIn(2, 6),
                object : ThreadFactory {
                    private val counter = AtomicInteger(1)
                    override fun newThread(r: Runnable): Thread =
                        Thread(r, "DemucsDsp-${counter.getAndIncrement()}").apply { isDaemon = true }
                },
            )
    }
}

fun interleavedDemucsMix(chunk: Array<FloatArray>): FloatArray {
    require(chunk.size == 2 && chunk.all { it.size == DemucsContract.SEGMENT })
    return FloatArray(DemucsContract.CHANNELS * DemucsContract.SEGMENT).also { output ->
        chunk[0].copyInto(output, 0); chunk[1].copyInto(output, DemucsContract.SEGMENT)
    }
}

fun triangularDemucsWeight(): FloatArray {
    val half = DemucsContract.SEGMENT / 2
    val output = FloatArray(DemucsContract.SEGMENT)
    for (index in 0 until half) output[index] = (index + 1).toFloat() / half
    for (index in half until DemucsContract.SEGMENT) output[index] = (DemucsContract.SEGMENT - index).toFloat() / half
    return output
}

fun reflectedSample(input: FloatArray, rawIndex: Int): Float {
    var index = rawIndex
    val length = input.size
    require(length > 1)
    while (index < 0 || index >= length) {
        if (index < 0) index = -index
        if (index >= length) index = 2 * length - 2 - index
    }
    return input[index]
}

private fun reflectPad(input: FloatArray, left: Int, right: Int): FloatArray =
    FloatArray(left + input.size + right) { offset -> reflectedSample(input, offset - left) }

private class FloatRealFft(val size: Int) {
    private val half = size ushr 1
    private val complexFft = FloatComplexFft(half)
    private val cosHalf = FloatArray(half / 2 + 1) { k -> cos(2.0 * PI * k / size).toFloat() }
    private val sinHalf = FloatArray(half / 2 + 1) { k -> sin(2.0 * PI * k / size).toFloat() }

    fun forwardPacked(zRe: FloatArray, zIm: FloatArray, outRe: FloatArray, outIm: FloatArray) {
        complexFft.transform(zRe, zIm, inverse = false)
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

    fun inverseUnscaledPacked(specRe: FloatArray, specIm: FloatArray, zRe: FloatArray, zIm: FloatArray) {
        val r0 = specRe[0]; val rM = specRe[half]
        zRe[0] = r0 + rM; zIm[0] = r0 - rM
        val quarter = half ushr 1
        for (k in 1..quarter) {
            val mk = half - k
            val xkr = specRe[k]; val xki = specIm[k]; val xmkr = specRe[mk]; val xmki = specIm[mk]
            val er = xkr + xmkr; val ei = xki - xmki
            val dr = xkr - xmkr; val di = xki + xmki
            val c = cosHalf[k]; val s = sinHalf[k]
            val or = dr * c - di * s; val oi = dr * s + di * c
            zRe[k] = er - oi; zIm[k] = ei + or
            if (mk != k) {
                val omr = (-dr) * (-c) - di * s
                val omi = (-dr) * s + di * (-c)
                zRe[mk] = er - omi; zIm[mk] = -ei + omr
            }
        }
        complexFft.transform(zRe, zIm, inverse = true)
    }
}

private class FloatComplexFft(private val size: Int) {
    private val twR = FloatArray(size / 2) { i -> cos(2.0 * PI * i / size).toFloat() }
    private val twI = FloatArray(size / 2) { i -> (-sin(2.0 * PI * i / size)).toFloat() }
    private val bitRev = IntArray(size).also { t ->
        var j = 0
        for (i in 1 until size) {
            var bit = size ushr 1
            while (j and bit != 0) { j = j xor bit; bit = bit ushr 1 }
            j = j xor bit; t[i] = j
        }
    }

    fun transform(real: FloatArray, imag: FloatArray, inverse: Boolean) {
        val rev = bitRev
        for (i in 1 until size) {
            val j = rev[i]
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        val sign = if (inverse) -1f else 1f
        var length = 2
        while (length <= size) {
            val half = length ushr 1
            val step = size / length
            var base = 0
            while (base < size) {
                var twIdx = 0
                for (offset in 0 until half) {
                    val wr = twR[twIdx]; val wi = twI[twIdx] * sign
                    val even = base + offset; val odd = even + half
                    val or = real[odd]; val oi = imag[odd]
                    val tr = wr * or - wi * oi; val ti = wr * oi + wi * or
                    val er = real[even]; val ei = imag[even]
                    real[odd] = er - tr; imag[odd] = ei - ti
                    real[even] = er + tr; imag[even] = ei + ti
                    twIdx += step
                }
                base += length
            }
            length = length shl 1
        }
    }
}
