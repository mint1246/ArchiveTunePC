/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.sdk.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class BeatAnalysis(
    val beatsSeconds: FloatArray,
    val bpm: Float,
    val durationMs: Long,
)

/**
 * Pure Kotlin beat tracker used on Android when the desktop Essentia binding is unavailable.
 *
 * It derives a spectral-flux onset envelope, estimates tempo through normalized autocorrelation,
 * chooses the strongest grid phase, then locally snaps/adapts each beat to nearby onsets. The
 * output is a real timestamp grid; playback visuals sample those timestamps directly rather than
 * advancing a synthetic UI metronome.
 */
object BeatTracker {
    const val SAMPLE_RATE = 11_025

    fun analyze(samples: FloatArray): BeatAnalysis? {
        if (samples.size < SAMPLE_RATE * MIN_AUDIO_SECONDS) return null
        val novelty = spectralFlux(samples)
        if (novelty.size < 8) return null
        val periodFrames = estimateBeatPeriod(novelty) ?: return null
        val beatFrames = traceBeatGrid(novelty, periodFrames)
        if (beatFrames.size < 2) return null

        val beatsSeconds = FloatArray(beatFrames.size) { index -> (beatFrames[index] * HOP_SIZE.toDouble() / SAMPLE_RATE.toDouble()).toFloat() }
        val intervals =
            FloatArray(beatsSeconds.size - 1) { index -> beatsSeconds[index + 1] - beatsSeconds[index] }
                .filter { it.isFinite() && it > 0f }
                .sorted()
        if (intervals.isEmpty()) return null
        val medianInterval = intervals[intervals.size / 2].coerceAtLeast(0.05f)
        return BeatAnalysis(
            beatsSeconds = beatsSeconds,
            bpm = (60f / medianInterval).coerceIn(MIN_BPM.toFloat(), MAX_BPM.toFloat()),
            durationMs = samples.size.toLong() * 1_000L / SAMPLE_RATE,
        )
    }

    private val halfFft = FFT_SIZE ushr 1
    private val hannFloat = FloatArray(FFT_SIZE) { i -> (0.5 - 0.5 * cos((2.0 * PI * i) / (FFT_SIZE - 1))).toFloat() }
    private val cosHalf = FloatArray(halfFft / 2 + 1) { k -> cos(2.0 * PI * k / FFT_SIZE).toFloat() }
    private val sinHalf = FloatArray(halfFft / 2 + 1) { k -> sin(2.0 * PI * k / FFT_SIZE).toFloat() }
    private val twR = FloatArray(halfFft / 2) { i -> cos(2.0 * PI * i / halfFft).toFloat() }
    private val twI = FloatArray(halfFft / 2) { i -> (-sin(2.0 * PI * i / halfFft)).toFloat() }
    private val bitRev = IntArray(halfFft).also { t ->
        var j = 0
        for (i in 1 until halfFft) {
            var bit = halfFft ushr 1
            while (j and bit != 0) { j = j xor bit; bit = bit ushr 1 }
            j = j xor bit; t[i] = j
        }
    }
    private val firstBinConst = max(1, (MIN_ANALYSIS_HZ * FFT_SIZE / SAMPLE_RATE).roundToInt())
    private val lastBinConst = (MAX_ANALYSIS_HZ * FFT_SIZE / SAMPLE_RATE).roundToInt().coerceAtMost(FFT_SIZE / 2)
    private val binWeights = FloatArray(FFT_SIZE / 2 + 1) { bin ->
        val hz = bin.toDouble() * SAMPLE_RATE / FFT_SIZE
        if (hz <= BASS_WEIGHT_MAX_HZ) BASS_WEIGHT.toFloat() else 1f
    }

    private fun spectralFlux(samples: FloatArray): FloatArray {
        val sampleCount = samples.size
        val frameCount = ((sampleCount - 1) / HOP_SIZE) + 1
        val raw = FloatArray(frameCount)
        val zRe = FloatArray(halfFft)
        val zIm = FloatArray(halfFft)
        val specRe = FloatArray(halfFft + 1)
        val specIm = FloatArray(halfFft + 1)
        val previousSpectrum = FloatArray(halfFft + 1)
        val firstBin = firstBinConst
        val lastBin = lastBinConst
        val invBinCount = 1f / (lastBin - firstBin + 1).coerceAtLeast(1)
        val invFftSize = 1f / FFT_SIZE.toFloat()
        var previousLogRms = 0f

        for (frameIndex in 0 until frameCount) {
            val start = frameIndex * HOP_SIZE
            val actual = minOf(FFT_SIZE, sampleCount - start)
            if (actual <= 0) break
            var meanSum = 0f
            var i = 0
            while (i < actual) {
                meanSum += samples[start + i]
                i++
            }
            val mean = meanSum / actual.toFloat()

            var sumSquares = 0f
            if (actual == FFT_SIZE) {
                var k = 0; var srcIdx = start
                while (k < halfFft) {
                    val s0 = samples[srcIdx] - mean
                    val s1 = samples[srcIdx + 1] - mean
                    sumSquares += s0 * s0 + s1 * s1
                    val n0 = k shl 1
                    zRe[k] = s0 * hannFloat[n0]
                    zIm[k] = s1 * hannFloat[n0 + 1]
                    srcIdx += 2; k++
                }
            } else {
                var k = 0
                while (k < halfFft) {
                    val n0 = k shl 1
                    val s0 = if (n0 < actual) samples[start + n0] - mean else 0f
                    val s1 = if (n0 + 1 < actual) samples[start + n0 + 1] - mean else 0f
                    sumSquares += s0 * s0 + s1 * s1
                    zRe[k] = s0 * hannFloat[n0]
                    zIm[k] = s1 * hannFloat[n0 + 1]
                    k++
                }
            }
            realFft1024(zRe, zIm, specRe, specIm)

            var flux = 0f
            for (bin in firstBin..lastBin) {
                val re = specRe[bin]; val im = specIm[bin]
                val magnitude = ln1p(sqrt(re * re + im * im))
                val delta = magnitude - previousSpectrum[bin]
                if (delta > 0f) flux += delta * binWeights[bin]
                previousSpectrum[bin] = magnitude
            }
            flux *= invBinCount

            val logRms = ln1p(sqrt(sumSquares * invFftSize) * 32f)
            val transient = max(0f, logRms - previousLogRms)
            previousLogRms = logRms
            raw[frameIndex] = if (frameIndex == 0) 0f else flux + transient * RMS_TRANSIENT_WEIGHT.toFloat()
        }

        val prefix = DoubleArray(raw.size + 1)
        val prefixSquares = DoubleArray(raw.size + 1)
        for (index in raw.indices) {
            val v = raw[index].toDouble()
            prefix[index + 1] = prefix[index] + v
            prefixSquares[index + 1] = prefixSquares[index] + v * v
        }
        val normalized = FloatArray(raw.size)
        for (index in raw.indices) {
            val from = (index - LOCAL_NORMALIZE_RADIUS).coerceAtLeast(0)
            val until = (index + LOCAL_NORMALIZE_RADIUS + 1).coerceAtMost(raw.size)
            val count = (until - from).coerceAtLeast(1)
            val mean = (prefix[until] - prefix[from]) / count
            val meanSquare = (prefixSquares[until] - prefixSquares[from]) / count
            val std = sqrt(max(0.0, meanSquare - mean * mean)).coerceAtLeast(MIN_LOCAL_STD)
            normalized[index] = max(0.0, (raw[index] - mean) / std).toFloat()
        }

        val smoothed = FloatArray(normalized.size)
        for (index in normalized.indices) {
            val previous = normalized[(index - 1).coerceAtLeast(0)]
            val current = normalized[index]
            val next = normalized[(index + 1).coerceAtMost(normalized.lastIndex)]
            smoothed[index] = (previous + current * 2f + next) * 0.25f
        }
        return smoothed
    }

    private fun estimateBeatPeriod(novelty: FloatArray): Double? {
        val framesPerSecond = SAMPLE_RATE.toDouble() / HOP_SIZE
        val minLag = (framesPerSecond * 60.0 / MAX_BPM).roundToInt().coerceAtLeast(2)
        val maxLag = (framesPerSecond * 60.0 / MIN_BPM).roundToInt().coerceAtMost(novelty.size / 2)
        if (minLag > maxLag) return null

        val n = novelty.size
        val prefixSq = DoubleArray(n + 1)
        for (i in 0 until n) {
            val v = novelty[i].toDouble()
            prefixSq[i + 1] = prefixSq[i] + v * v
        }
        val totalSq = prefixSq[n]
        val correlations = DoubleArray(maxLag + 1)
        fun correlation(lag: Int): Double {
            if (lag !in 1..maxLag || lag >= n) return 0.0
            val leftEnergy = totalSq - prefixSq[lag]
            val rightEnergy = prefixSq[n - lag]
            if (leftEnergy <= 1e-12 || rightEnergy <= 1e-12) return 0.0
            var product = 0f
            var i = lag
            var j = 0
            while (i < n) {
                product += novelty[i] * novelty[j]
                i++; j++
            }
            return product.toDouble() / sqrt(leftEnergy * rightEnergy)
        }

        for (lag in minLag..maxLag) correlations[lag] = correlation(lag)
        var bestLag = -1
        var bestScore = 0.0
        for (lag in minLag..maxLag) {
            val bpm = framesPerSecond * 60.0 / lag
            val octaveSupport = if (lag * 2 <= maxLag) correlations[lag * 2] else correlation(lag * 2)
            val tripleSupport = if (lag * 3 < novelty.size) correlation(lag * 3) else 0.0
            val logDistance = ln(bpm / TEMPO_PRIOR_BPM) / LN_2
            val broadPrior = exp(-0.5 * (logDistance / TEMPO_PRIOR_OCTAVES) * (logDistance / TEMPO_PRIOR_OCTAVES))
            val score = (correlations[lag] + 0.42 * octaveSupport + 0.12 * tripleSupport) * (0.82 + 0.18 * broadPrior)
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        if (bestLag < 0 || bestScore < MIN_TEMPO_SCORE) return null

        val center = correlations[bestLag]
        val left = if (bestLag > minLag) correlations[bestLag - 1] else center
        val right = if (bestLag < maxLag) correlations[bestLag + 1] else center
        val denominator = left - 2.0 * center + right
        val adjustment =
            if (abs(denominator) > 1e-9) {
                (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5)
            } else {
                0.0
            }
        return bestLag + adjustment
    }

    private fun traceBeatGrid(novelty: FloatArray, estimatedPeriod: Double): DoubleArray {
        val period = estimatedPeriod.coerceAtLeast(2.0)
        val roundedPeriod = period.roundToInt().coerceAtLeast(2)
        var bestPhase = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (phase in 0 until roundedPeriod) {
            var expected = phase.toDouble()
            var score = 0.0
            var slots = 0
            while (expected < novelty.size) {
                val center = expected.roundToInt()
                var localBest = 0f
                for (offset in -PHASE_SEARCH_RADIUS..PHASE_SEARCH_RADIUS) {
                    val index = center + offset
                    if (index in novelty.indices) {
                        localBest = max(localBest, novelty[index] / (1f + abs(offset) * 0.16f))
                    }
                }
                score += localBest
                slots++
                expected += period
            }
            if (slots >= 2) score /= sqrt(slots.toDouble())
            if (score > bestScore) {
                bestScore = score
                bestPhase = phase
            }
        }

        val peakFloor = adaptivePeakFloor(novelty)
        val firstActive = novelty.indices.firstOrNull { index -> isLocalPeak(novelty, index, peakFloor) } ?: return DoubleArray(0)
        val lastActive = novelty.indices.reversed().firstOrNull { index -> isLocalPeak(novelty, index, peakFloor) } ?: return DoubleArray(0)

        var currentPeriod = period
        var predicted = bestPhase.toDouble()
        while (predicted + currentPeriod * 0.55 < firstActive) predicted += currentPeriod
        while (predicted - currentPeriod * 0.55 > firstActive) predicted -= currentPeriod

        val output = ArrayList<Double>()
        var lastBeat = Double.NEGATIVE_INFINITY
        var previousSnapped = false
        while (predicted <= lastActive + currentPeriod * 0.65 && predicted < novelty.size + currentPeriod) {
            val radius = max(2, (currentPeriod * LOCAL_SNAP_FRACTION).roundToInt())
            val center = predicted.roundToInt()
            var selected = center.coerceIn(0, novelty.lastIndex)
            var selectedValue = -1f
            for (index in (center - radius)..(center + radius)) {
                if (index !in novelty.indices) continue
                val distancePenalty = 1f + (abs(index - predicted) / radius.coerceAtLeast(1)) * 0.22f
                val value = novelty[index] / distancePenalty.toFloat()
                if (value > selectedValue) {
                    selectedValue = value
                    selected = index
                }
            }
            val snapped = selectedValue >= peakFloor * SNAP_FLOOR_MULTIPLIER
            var beat = if (snapped) selected.toDouble() else predicted
            val minimumSpacing = currentPeriod * MIN_SPACING_FRACTION
            if (lastBeat.isFinite() && beat - lastBeat < minimumSpacing) beat = predicted.coerceAtLeast(lastBeat + minimumSpacing)
            if (beat >= 0.0 && beat < novelty.size + currentPeriod * 0.5) output += beat

            if (lastBeat.isFinite() && snapped && previousSnapped) {
                val observed = beat - lastBeat
                val ratio = observed / currentPeriod
                if (ratio in ADAPT_MIN_RATIO..ADAPT_MAX_RATIO) {
                    currentPeriod = currentPeriod * (1.0 - PERIOD_ADAPT_ALPHA) + observed * PERIOD_ADAPT_ALPHA
                }
            }
            lastBeat = beat
            previousSnapped = snapped
            predicted = beat + currentPeriod
        }
        return output.toDoubleArray()
    }

    private fun adaptivePeakFloor(novelty: FloatArray): Float {
        val positive = novelty.filter { it > 0f }.sorted()
        if (positive.isEmpty()) return Float.POSITIVE_INFINITY
        val q70 = positive[((positive.size - 1) * 0.70).roundToInt().coerceIn(0, positive.lastIndex)]
        return max(MIN_PEAK_FLOOR, q70 * PEAK_FLOOR_QUANTILE_SCALE)
    }

    private fun isLocalPeak(novelty: FloatArray, index: Int, floor: Float): Boolean {
        if (novelty[index] < floor) return false
        val left = novelty[(index - 1).coerceAtLeast(0)]
        val right = novelty[(index + 1).coerceAtMost(novelty.lastIndex)]
        return novelty[index] >= left && novelty[index] >= right
    }

    private fun realFft1024(zRe: FloatArray, zIm: FloatArray, outRe: FloatArray, outIm: FloatArray) {
        val rev = bitRev
        for (i in 1 until halfFft) {
            val j = rev[i]
            if (i < j) {
                val tr = zRe[i]; zRe[i] = zRe[j]; zRe[j] = tr
                val ti = zIm[i]; zIm[i] = zIm[j]; zIm[j] = ti
            }
        }
        var length = 2
        while (length <= halfFft) {
            val h = length ushr 1; val step = halfFft / length; var base = 0
            while (base < halfFft) {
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
        outRe[halfFft] = z0r - z0i; outIm[halfFft] = 0f
        val quarter = halfFft ushr 1
        for (k in 1..quarter) {
            val mk = halfFft - k
            val zkr = zRe[k]; val zki = zIm[k]; val zmkr = zRe[mk]; val zmki = zIm[mk]
            val ar = 0.5f * (zkr + zmkr); val ai = 0.5f * (zki - zmki)
            val br = 0.5f * (zki + zmki); val bi = -0.5f * (zkr - zmkr)
            val c = cosHalf[k]; val s = -sinHalf[k]
            val tr = c * br - s * bi; val ti = c * bi + s * br
            outRe[k] = ar + tr; outIm[k] = ai + ti
            outRe[mk] = ar - tr; outIm[mk] = -ai + ti
        }
    }

    private const val FFT_SIZE = 1_024
    private const val HOP_SIZE = 256
    private const val MIN_AUDIO_SECONDS = 2
    private const val MIN_BPM = 55
    private const val MAX_BPM = 210
    private const val MIN_ANALYSIS_HZ = 45.0
    private const val MAX_ANALYSIS_HZ = 5_000.0
    private const val BASS_WEIGHT_MAX_HZ = 260.0
    private const val BASS_WEIGHT = 1.28
    private const val RMS_TRANSIENT_WEIGHT = 0.32
    private const val LOCAL_NORMALIZE_RADIUS = 16
    private const val MIN_LOCAL_STD = 1e-4
    private const val MIN_TEMPO_SCORE = 0.035
    private const val TEMPO_PRIOR_BPM = 120.0
    private const val TEMPO_PRIOR_OCTAVES = 1.45
    private const val LN_2 = 0.6931471805599453
    private const val PHASE_SEARCH_RADIUS = 2
    private const val LOCAL_SNAP_FRACTION = 0.20
    private const val MIN_PEAK_FLOOR = 0.22f
    private const val PEAK_FLOOR_QUANTILE_SCALE = 0.62f
    private const val SNAP_FLOOR_MULTIPLIER = 0.70f
    private const val MIN_SPACING_FRACTION = 0.48
    private const val PERIOD_ADAPT_ALPHA = 0.10
    private const val ADAPT_MIN_RATIO = 0.72
    private const val ADAPT_MAX_RATIO = 1.28
}
