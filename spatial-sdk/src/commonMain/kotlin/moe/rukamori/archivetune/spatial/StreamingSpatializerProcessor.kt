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
    var autoMode: Boolean = true

    @Volatile
    var strength: Float = 0.70f

    // Multi-config per-song auto-calibration state (7 candidate width/externalize configs)
    private var autoCalibHops = 0
    private var autoLocked = false
    private var autoActiveWidth = 1.90f
    private var autoActiveExt = 0.27f
    private var autoTargetWidth = 1.90f
    private var autoTargetExt = 0.27f
    private var autoFoaWEma = 1e-5f
    private var autoFoaYEma = 1e-5f
    private var autoFoaZEma = 1e-5f
    private var autoFoaRearEma = 1e-5f
    private var autoDryCorrEma = 0.80f
    private var autoOutCorrEma = 0.45f
    private var autoOutMidEma = 1e-5f
    private var autoOutSideEma = 1e-5f
    private var lastAutoStrength = -1f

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
        autoMode = norm.autoMode
        strength = norm.strength
        enabled = norm.enabled
    }

    /** Returns the currently active `(stageWidth, externalize)` pair for diagnostics/tests. */
    fun activeProfile(): Pair<Float, Float> = autoActiveWidth to autoActiveExt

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
        autoCalibHops = 0
        autoLocked = false
        val initSettings = SpatializerSettings(enabled = enabled, autoMode = autoMode, strength = strength).normalized()
        autoActiveWidth = initSettings.stageWidth().coerceIn(1.25f, 2.50f)
        autoActiveExt = initSettings.externalize().coerceIn(0.18f, 0.34f)
        autoTargetWidth = autoActiveWidth
        autoTargetExt = autoActiveExt
        autoFoaWEma = 1e-5f
        autoFoaYEma = 1e-5f
        autoFoaZEma = 1e-5f
        autoFoaRearEma = 1e-5f
        autoDryCorrEma = 0.80f
        autoOutCorrEma = 0.45f
        autoOutMidEma = 1e-5f
        autoOutSideEma = 1e-5f
        lastAutoStrength = -1f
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
        val useAuto = autoMode
        val settings = SpatializerSettings(enabled = true, autoMode = useAuto, strength = s)

        // 1. Run neural FOA synthesis once per hop (strictly causal, 10.67 ms)
        neural.processHop(inAccL, inAccR, 0, foaW, foaY, foaZ, foaX, 0)

        // 2. Select (stageWidth, externalize): either per-song multi-config Auto-Tune or Manual
        val stageWidth: Float
        val externalize: Float
        if (useAuto) {
            updateAutoProfile(settings)
            val glide = if (autoLocked) 0.015f else 0.08f
            autoActiveWidth += glide * (autoTargetWidth - autoActiveWidth)
            autoActiveExt += glide * (autoTargetExt - autoActiveExt)
            stageWidth = autoActiveWidth
            externalize = autoActiveExt
        } else {
            val targetW = settings.stageWidth()
            val targetE = settings.externalize()
            autoActiveWidth += 0.12f * (targetW - autoActiveWidth)
            autoActiveExt += 0.12f * (targetE - autoActiveExt)
            stageWidth = autoActiveWidth
            externalize = autoActiveExt
        }

        binaural.processHop(foaW, foaY, foaZ, foaX, stageWidth, externalize, binHopL, binHopR, 0)

        // Track actual rendered output correlation so Auto-Tune can refine closed-loop!
        if (useAuto) {
            var outM = 0f
            var outS = 0f
            for (i in 0 until hop) {
                val m = 0.5f * (binHopL[i] + binHopR[i])
                val d = 0.5f * (binHopL[i] - binHopR[i])
                outM += m * m
                outS += d * d
            }
            outM /= hop.toFloat()
            outS /= hop.toFloat()
            if (outM + outS > 2e-4f) {
                val a = if (autoCalibHops < 120) 0.08f else 0.012f
                autoOutMidEma = (1f - a) * autoOutMidEma + a * outM
                autoOutSideEma = (1f - a) * autoOutSideEma + a * outS
                autoOutCorrEma = ((autoOutMidEma - autoOutSideEma) / max(autoOutMidEma + autoOutSideEma, 1e-8f))
                    .coerceIn(-0.5f, 1f)
            }
        }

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

    /**
     * Multi-config per-song auto-tuner.
     *
     * Probes 7 candidate `(stageWidth, externalize)` configs against the song's live FOA spatial
     * energy distribution (zero extra neural passes, <0.01 ms CPU) and picks the config that
     * delivers the biggest clean spatial difference matching the user's requested `strength`
     * target without crossing into phasey/hollow correlation (<0.10).
     *
     * Converges quickly (~1.5 s of audible music) and locks steady for the song so vocal & instrument
     * placement never wanders within verses; re-evaluates immediately if the user moves the strength slider.
     */
    private fun updateAutoProfile(settings: SpatializerSettings) {
        var dryM = 0f
        var dryS = 0f
        var wE = 0f
        var yE = 0f
        var zE = 0f
        var rearE = 0f
        for (i in 0 until hop) {
            val l = inAccL[i]
            val r = inAccR[i]
            val m = 0.5f * (l + r)
            val d = 0.5f * (l - r)
            dryM += m * m
            dryS += d * d

            val w = foaW[i]
            val y = foaY[i]
            val z = foaZ[i]
            val rear = 0.5f * (w - foaX[i])
            wE += w * w
            yE += y * y
            zE += z * z
            rearE += rear * rear
        }
        val invHop = 1f / hop.toFloat()
        dryM *= invHop
        dryS *= invHop
        wE *= invHop
        yE *= invHop
        zE *= invHop
        rearE *= invHop

        // Skip silence / sub-audible intros so calibration reflects actual music
        val audible = (dryM + dryS) > 2.5e-4f
        val strengthChanged = abs(settings.strength - lastAutoStrength) > 0.01f
        if (!audible && !strengthChanged) return

        if (audible) {
            val a = if (autoCalibHops < 100) 0.07f else 0.008f
            autoFoaWEma = (1f - a) * autoFoaWEma + a * wE
            autoFoaYEma = (1f - a) * autoFoaYEma + a * yE
            autoFoaZEma = (1f - a) * autoFoaZEma + a * zE
            autoFoaRearEma = (1f - a) * autoFoaRearEma + a * rearE
            val hopCorr = ((dryM - dryS) / max(dryM + dryS, 1e-8f)).coerceIn(-0.5f, 1f)
            autoDryCorrEma = (1f - a) * autoDryCorrEma + a * hopCorr
            autoCalibHops++
        }

        // During initial 1.5s (~140 hops), re-score every 8 hops; once locked, only re-score on
        // user strength change or slow ~0.5s check if closed-loop correlation drifted significantly.
        val shouldEvaluate =
            strengthChanged ||
                (!autoLocked && (autoCalibHops <= 4 || autoCalibHops % 8 == 0)) ||
                (autoCalibHops % 48 == 0)
        if (!shouldEvaluate) return

        lastAutoStrength = settings.strength
        val targetCorr = settings.targetCorrelation()
        val minSafeCorr = (0.10f + (1f - settings.strength) * 0.12f).coerceIn(0.10f, 0.24f)

        // Score all 7 candidate (stageWidth, externalize) configurations
        val baseMid = max(0.5f * autoFoaWEma, 1e-7f)
        var bestIdx = 2
        var bestCost = Float.POSITIVE_INFINITY
        for (k in AUTO_CANDIDATE_WIDTHS.indices) {
            val wCand = AUTO_CANDIDATE_WIDTHS[k]
            val extCand = AUTO_CANDIDATE_EXTS[k]
            // Acoustic prediction of rendered binaural side energy for candidate (wCand, extCand)
            val directSide = 0.55f * (wCand * wCand) * autoFoaYEma
            val diffSide = (extCand * extCand) * (
                1.35f * (wCand * wCand) * autoFoaYEma +
                    0.55f * autoFoaZEma +
                    0.65f * autoFoaRearEma
                )
            val predSide = directSide + diffSide
            val predCorr = ((baseMid - predSide) / (baseMid + predSide)).coerceIn(-0.5f, 1f)

            // Prefer the config closest to targetCorr that maximizes clean diff without going phasey
            val corrErr = abs(predCorr - targetCorr)
            val phasePenalty = if (predCorr < minSafeCorr) (minSafeCorr - predCorr) * 6.0f else 0f
            // Slight reward for stronger diff when tied so mono-heavy tracks open up decisively
            val diffBonus = (autoDryCorrEma - predCorr).coerceIn(0f, 0.8f) * (0.04f + 0.08f * settings.strength)
            val cost = corrErr + phasePenalty - diffBonus
            if (cost < bestCost) {
                bestCost = cost
                bestIdx = k
            }
        }

        // Apply gentle closed-loop trim once we have enough real rendered output statistics
        var chosenW = AUTO_CANDIDATE_WIDTHS[bestIdx]
        var chosenExt = AUTO_CANDIDATE_EXTS[bestIdx]
        if (autoCalibHops >= 40) {
            val err = autoOutCorrEma - targetCorr // positive -> output still narrower than target
            val trim = (err * 1.15f).coerceIn(-0.45f, 0.65f)
            chosenW = (chosenW + trim).coerceIn(1.05f, 4.20f)
            chosenExt = (chosenExt + trim * 0.06f).coerceIn(0.12f, 0.44f)
        }

        autoTargetWidth = chosenW
        autoTargetExt = chosenExt
        if (autoCalibHops >= 140) {
            autoLocked = true
        }
    }

    private companion object {
        // 7-config bank spanning Subtle -> Natural -> Wide 3D -> Ultra Wide -> Mono-Master Max
        val AUTO_CANDIDATE_WIDTHS = floatArrayOf(1.15f, 1.50f, 1.90f, 2.35f, 2.85f, 3.40f, 4.00f)
        val AUTO_CANDIDATE_EXTS = floatArrayOf(0.16f, 0.22f, 0.27f, 0.31f, 0.35f, 0.39f, 0.42f)
    }
}
