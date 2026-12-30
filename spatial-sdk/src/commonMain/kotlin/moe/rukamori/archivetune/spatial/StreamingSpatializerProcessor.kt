/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Top-level real-time streaming Stereo -> 3D Binaural Spatializer processor.
 *
 * Accepts arbitrary PCM chunk sizes (interleaved float32, planar float32, or interleaved PCM16),
 * maintains zero-allocation streaming ring buffers, smoothly crossfades wet/dry when toggled live,
 * loudness-matches output to input RMS without pumping, and protects peaks via a transparent
 * 5 ms lookahead brickwall limiter (ceiling = 0.95).
 */
class StreamingSpatializerProcessor(
    weights: SpatializerModelWeights,
    val sampleRate: Int = SpatializerModelSpec.DEFAULT_SAMPLE_RATE,
) {
    private val neural = StreamingMobileSpatialNet(weights, sampleRate)
    private val binaural = StreamingBinauralRenderer(sampleRate, weights.hopLength, irLen = 256)
    private val hop = weights.hopLength

    // Live thread-safe user controls (safe to write from UI thread while audio thread reads)
    @Volatile
    var enabled: Boolean = false

    @Volatile
    var strength: Float = 0.70f

    // Input accumulation buffers (hop = 512 samples)
    private val inAccL = FloatArray(hop)
    private val inAccR = FloatArray(hop)
    private var inCount = 0

    // FOA hop buffers
    private val foaW = FloatArray(hop)
    private val foaY = FloatArray(hop)
    private val foaZ = FloatArray(hop)
    private val foaX = FloatArray(hop)

    // Output ring buffer (holds aligned wet + dry stereo pairs ready to drain)
    private val outCap = hop * 4
    private val wetRingL = FloatArray(outCap)
    private val wetRingR = FloatArray(outCap)
    private val dryRingL = FloatArray(outCap)
    private val dryRingR = FloatArray(outCap)
    private var outRead = 0
    private var outWrite = 0
    private var outAvail = 0

    // 5 ms lookahead brickwall peak limiter (zero-distortion envelope limiting!)
    private val limDelay = max(1, (0.005 * sampleRate).toInt())
    private val limBufL = FloatArray(limDelay)
    private val limBufR = FloatArray(limDelay)
    private val limPeakBuf = FloatArray(limDelay)
    private var limPos = 0
    private var limGainSmooth = 1f

    // Exact sample-accurate alignment delay for dry signal so live wet/dry crossfade has 0-sample phase mismatch:
    // wet latency beyond the output ring's 1-hop prefill = hop (STFT) + 64 (HRIR offset) + limDelay (5 ms limiter)
    private val dryDelaySamples = hop + 64 + limDelay
    private val dryDelayL = FloatArray(dryDelaySamples)
    private val dryDelayR = FloatArray(dryDelaySamples)
    private var dryDelayPos = 0

    // Temporary binaural hop output
    private val binHopL = FloatArray(hop)
    private val binHopR = FloatArray(hop)

    // Slow RMS loudness-matching EMA (tau ~ 1.5s, zero pumping)
    private var dryEnergyEma = 1e-4f
    private var wetEnergyEma = 1e-4f
    private var currentMatchGain = 1f

    // Smooth wet/dry crossfade (~25 ms ramp when toggling live)
    private var wetMix = 0f
    private val mixStep = 1f / max(1f, 0.025f * sampleRate.toFloat())

    init {
        reset()
    }

    fun applySettings(settings: SpatializerSettings) {
        val norm = settings.normalized()
        strength = norm.strength
        enabled = norm.enabled
    }

    fun reset() {
        neural.reset()
        binaural.reset()
        inAccL.fill(0f)
        inAccR.fill(0f)
        inCount = 0
        outRead = 0
        outWrite = 0
        outAvail = 0
        dryDelayL.fill(0f)
        dryDelayR.fill(0f)
        dryDelayPos = 0
        dryEnergyEma = 1e-4f
        wetEnergyEma = 1e-4f
        currentMatchGain = 1f
        limBufL.fill(0f)
        limBufR.fill(0f)
        limPeakBuf.fill(0f)
        limPos = 0
        limGainSmooth = 1f
        wetMix = if (enabled) 1f else 0f
        // Pre-seed 1 hop of silence so caller always gets 1:1 sample count out == in
        for (i in 0 until hop) {
            wetRingL[outWrite] = 0f
            wetRingR[outWrite] = 0f
            dryRingL[outWrite] = 0f
            dryRingR[outWrite] = 0f
            outWrite = (outWrite + 1) % outCap
            outAvail++
        }
    }

    /** Process interleaved stereo float32 PCM (`samples.size >= frameCount * 2`) in place. */
    fun processInterleavedFloat(samples: FloatArray, frameCount: Int, offsetFloats: Int = 0) {
        if (!enabled && wetMix <= 1e-5f) return
        val targetMix = if (enabled) 1f else 0f
        for (i in 0 until frameCount) {
            val idx = offsetFloats + i * 2
            val inL = samples[idx]
            val inR = samples[idx + 1]
            feedSample(inL, inR)
            val wL = wetRingL[outRead]
            val wR = wetRingR[outRead]
            val dL = dryRingL[outRead]
            val dR = dryRingR[outRead]
            outRead = (outRead + 1) % outCap
            outAvail--

            wetMix = stepMix(wetMix, targetMix)
            val dryMix = 1f - wetMix
            samples[idx] = dL * dryMix + wL * wetMix
            samples[idx + 1] = dR * dryMix + wR * wetMix
        }
    }

    /** Process planar stereo float32 PCM (`left`, `right`, each length >= `frameCount`) in place. */
    fun processPlanarFloat(
        left: FloatArray,
        right: FloatArray,
        frameCount: Int,
        offset: Int = 0,
    ) {
        if (!enabled && wetMix <= 1e-5f) return
        val targetMix = if (enabled) 1f else 0f
        for (i in 0 until frameCount) {
            val idx = offset + i
            feedSample(left[idx], right[idx])
            val wL = wetRingL[outRead]
            val wR = wetRingR[outRead]
            val dL = dryRingL[outRead]
            val dR = dryRingR[outRead]
            outRead = (outRead + 1) % outCap
            outAvail--

            wetMix = stepMix(wetMix, targetMix)
            val dryMix = 1f - wetMix
            left[idx] = dL * dryMix + wL * wetMix
            right[idx] = dR * dryMix + wR * wetMix
        }
    }

    /** Process interleaved stereo 16-bit signed PCM (`samples.size >= frameCount * 2`) in place. */
    fun processInterleavedShort(samples: ShortArray, frameCount: Int, offsetShorts: Int = 0) {
        if (!enabled && wetMix <= 1e-5f) return
        val targetMix = if (enabled) 1f else 0f
        val invShort = 1f / 32768f
        for (i in 0 until frameCount) {
            val idx = offsetShorts + i * 2
            val inL = samples[idx].toFloat() * invShort
            val inR = samples[idx + 1].toFloat() * invShort
            feedSample(inL, inR)
            val wL = wetRingL[outRead]
            val wR = wetRingR[outRead]
            val dL = dryRingL[outRead]
            val dR = dryRingR[outRead]
            outRead = (outRead + 1) % outCap
            outAvail--

            wetMix = stepMix(wetMix, targetMix)
            val dryMix = 1f - wetMix
            val oL = ((dL * dryMix + wL * wetMix) * 32767f).coerceIn(-32768f, 32767f)
            val oR = ((dR * dryMix + wR * wetMix) * 32767f).coerceIn(-32768f, 32767f)
            samples[idx] = oL.toInt().toShort()
            samples[idx + 1] = oR.toInt().toShort()
        }
    }

    private fun stepMix(cur: Float, target: Float): Float =
        when {
            cur < target -> min(target, cur + mixStep)
            cur > target -> max(target, cur - mixStep)
            else -> cur
        }

    private fun feedSample(l: Float, r: Float) {
        // Push dry into alignment delay line
        val alignedDryL = dryDelayL[dryDelayPos]
        val alignedDryR = dryDelayR[dryDelayPos]
        dryDelayL[dryDelayPos] = l
        dryDelayR[dryDelayPos] = r
        dryDelayPos = (dryDelayPos + 1) % dryDelaySamples

        inAccL[inCount] = l
        inAccR[inCount] = r
        inCount++

        // Store aligned dry alongside wet once hop runs; temporarily stash dry in dryRing at write+inCount
        val slot = (outWrite + inCount - 1) % outCap
        dryRingL[slot] = alignedDryL
        dryRingR[slot] = alignedDryR

        if (inCount == hop) {
            inCount = 0
            processAccumulatedHop()
        }
    }

    private fun processAccumulatedHop() {
        val s = strength.coerceIn(0f, 1f)
        val settings = SpatializerSettings(enabled = true, strength = s)

        // Adaptive mono-boost: narrow/mono masters automatically get extra stage width so
        // every song sounds unmistakably wide while already-wide masters never over-widen!
        var midE = 1e-8f
        var sideE = 1e-8f
        for (i in 0 until hop) {
            val m = 0.5f * (inAccL[i] + inAccR[i])
            val d = 0.5f * (inAccL[i] - inAccR[i])
            midE += m * m
            sideE += d * d
        }
        val smRatio = sqrt(sideE / midE)
        val monoBoost = (1.0f + ((0.35f - smRatio).coerceIn(0f, 0.35f) / 0.35f) * 0.55f)
        val stageWidth = (settings.stageWidth() * monoBoost).coerceIn(1.0f, 3.1f)
        val externalize = settings.externalize()

        neural.processHop(inAccL, inAccR, 0, foaW, foaY, foaZ, foaX, 0)
        binaural.processHop(foaW, foaY, foaZ, foaX, stageWidth, externalize, binHopL, binHopR, 0)

        // Slow loudness-match EMA (~1.5s time constant -> ~140 hops)
        var hopDryE = 0f
        var hopWetE = 0f
        for (i in 0 until hop) {
            val dl = inAccL[i]
            val dr = inAccR[i]
            val wl = binHopL[i]
            val wr = binHopR[i]
            hopDryE += 0.5f * (dl * dl + dr * dr)
            hopWetE += 0.5f * (wl * wl + wr * wr)
        }
        hopDryE /= hop.toFloat()
        hopWetE /= hop.toFloat()
        if (hopDryE > 1e-6f && hopWetE > 1e-6f) {
            val alpha = 0.02f
            dryEnergyEma = (1f - alpha) * dryEnergyEma + alpha * hopDryE
            wetEnergyEma = (1f - alpha) * wetEnergyEma + alpha * hopWetE
            val targetGain = sqrt(dryEnergyEma / max(wetEnergyEma, 1e-8f)).coerceIn(0.65f, 1.35f)
            currentMatchGain = 0.92f * currentMatchGain + 0.08f * targetGain
        }

        // Apply loudness match + 5ms lookahead envelope brickwall limiter (ceiling = 0.95)
        val ceiling = 0.95f
        val gain = currentMatchGain
        for (i in 0 until hop) {
            val xL = binHopL[i] * gain
            val xR = binHopR[i] * gain
            val outL = limBufL[limPos]
            val outR = limBufR[limPos]
            limBufL[limPos] = xL
            limBufR[limPos] = xR
            limPeakBuf[limPos] = max(abs(xL), abs(xR))
            limPos = (limPos + 1) % limDelay

            var winPeak = 0f
            for (k in 0 until limDelay) {
                val p = limPeakBuf[k]
                if (p > winPeak) winPeak = p
            }
            val desiredGain = if (winPeak > ceiling) ceiling / winPeak else 1f
            // Fast attack (0.25), smooth release (0.015) -> zero clipping grit!
            val coeff = if (desiredGain < limGainSmooth) 0.25f else 0.015f
            limGainSmooth += coeff * (desiredGain - limGainSmooth)

            wetRingL[outWrite] = (outL * limGainSmooth).coerceIn(-ceiling, ceiling)
            wetRingR[outWrite] = (outR * limGainSmooth).coerceIn(-ceiling, ceiling)
            outWrite = (outWrite + 1) % outCap
            outAvail++
        }
    }
}
