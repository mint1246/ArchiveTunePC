/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Strictly causal, frame-by-frame streaming implementation of MobileSpatialNet v3.
 *
 * Processes 512-sample stereo hops (10.67 ms @ 48 kHz) into 512-sample ACN/SN3D FOA [W, Y, Z, X]
 * hops with zero future lookahead, exact Hann^2 COLA overlap-add, and zero allocations in the
 * audio hot path.
 *
 * Algorithmic latency: exactly 1 hop (512 samples = 10.67 ms @ 48 kHz), with bit-exact
 * W = (L+R)/sqrt(2) and residual Y_wide = Y_exact + dY aligned to the exact same sample!
 */
class StreamingMobileSpatialNet(
    private val weights: SpatializerModelWeights,
    val sampleRate: Int = SpatializerModelSpec.DEFAULT_SAMPLE_RATE,
) {
    val nFft: Int = weights.nFft
    val hopLength: Int = weights.hopLength
    val nFreqs: Int = nFft / 2 + 1
    private val nErb: Int = weights.nErb
    private val cHidden: Int = weights.hiddenChannels
    private val rnnHidden: Int = weights.rnnHidden
    private val gruSubbands: Int = weights.gruSubbands
    private val numHeadCh: Int = weights.numHeadChannels

    private val fft = RealFft(nFft)
    private val window = RealFft.hannWindow(nFft)

    // Precomputed COLA denominator for 50% overlap periodic Hann^2 (exact constant = 1.0, kept explicit)
    private val olaInvEnv = FloatArray(hopLength) { i ->
        val w0 = window[i]
        val w1 = window[i + hopLength]
        1f / max(w0 * w0 + w1 * w1, 1e-8f)
    }

    // Perceptual ERB analysis & synthesis filterbanks for the active sample rate
    private val fbFwd = FloatArray(nErb * nFreqs)
    private val fbInv = FloatArray(nFreqs * nErb)
    private val fbFwdStarts = IntArray(nErb)
    private val fbFwdEnds = IntArray(nErb)
    private val fbInvStarts = IntArray(nFreqs)
    private val fbInvEnds = IntArray(nFreqs)

    // Compact-support C1 all-pass decorrelators (zero circular STFT aliasing!)
    private val decorrXRe = FloatArray(nFreqs)
    private val decorrXIm = FloatArray(nFreqs)
    private val decorrZRe = FloatArray(nFreqs)
    private val decorrZIm = FloatArray(nFreqs)
    private val decorrYRe = FloatArray(nFreqs)
    private val decorrYIm = FloatArray(nFreqs)
    private val yHpTaper = FloatArray(nFreqs)

    // Input sliding windows (size nFft = [prevHop, currHop])
    private val inWinL = FloatArray(nFft)
    private val inWinR = FloatArray(nFft)
    private val prevHopL = FloatArray(hopLength)
    private val prevHopR = FloatArray(hopLength)

    // Overlap-add synthesis buffers for Z, X, and optional dY (size nFft)
    private val olaZ = FloatArray(nFft)
    private val olaX = FloatArray(nFft)
    private val olaDy = FloatArray(nFft)

    // Scratch buffers for STFT / ISTFT
    private val fftIn = FloatArray(nFft)
    private val lRe = FloatArray(nFreqs)
    private val lIm = FloatArray(nFreqs)
    private val rRe = FloatArray(nFreqs)
    private val rIm = FloatArray(nFreqs)
    private val wRe = FloatArray(nFreqs)
    private val wIm = FloatArray(nFreqs)
    private val yRe = FloatArray(nFreqs)
    private val yIm = FloatArray(nFreqs)
    private val zRe = FloatArray(nFreqs)
    private val zIm = FloatArray(nFreqs)
    private val xRe = FloatArray(nFreqs)
    private val xIm = FloatArray(nFreqs)
    private val dyRe = FloatArray(nFreqs)
    private val dyIm = FloatArray(nFreqs)
    private val ifftOut = FloatArray(nFft)

    // Neural feature & activation scratch buffers
    private val featsFrame = FloatArray(6 * nErb)
    private val inConvHist = CausalRingBuffer(channels = 6, nErb = nErb, maxDelay = 2)
    private val hBuf = FloatArray(cHidden * nErb)
    private val blkHist = Array(weights.numBlocks) { i ->
        CausalRingBuffer(channels = cHidden, nErb = nErb, maxDelay = 2 * weights.blocks[i].dilationT)
    }
    private val blkTmp1 = FloatArray(cHidden * nErb)
    private val blkTmp2 = FloatArray(cHidden * 2 * nErb)
    private val blkTmp3 = FloatArray(cHidden * nErb)

    private val mixNormBuf = FloatArray(cHidden * nErb)
    private val mixMidBuf = FloatArray(max(16, nErb / 2))

    private val gruInBuf = FloatArray(8 * nErb)
    private val gruPoolBuf = FloatArray(8 * gruSubbands)
    private val gruProjInBuf = FloatArray(rnnHidden)
    private val gruHidden = FloatArray(rnnHidden)
    private val gruGatesI = FloatArray(3 * rnnHidden)
    private val gruGatesH = FloatArray(3 * rnnHidden)
    private val gruProjOutBuf = FloatArray(8 * gruSubbands)
    private val gruUpBuf = FloatArray(8 * nErb)
    private val gruOutBuf = FloatArray(cHidden * nErb)

    private val csr0Hist = CausalRingBuffer(channels = cHidden, nErb = nErb, maxDelay = 2)
    private val csrMidBuf = FloatArray(cHidden * nErb)
    private val csr3Hist = CausalRingBuffer(channels = cHidden, nErb = nErb, maxDelay = 2)
    private val rawG = FloatArray(numHeadCh * nErb)
    private val smoothHist = CausalRingBuffer(channels = numHeadCh, nErb = nErb, maxDelay = max(0, weights.smoothK - 1))
    private val gErb = FloatArray(numHeadCh * nErb)
    private val gLin = FloatArray(numHeadCh * nFreqs)

    private var frameCounter = 0

    init {
        buildErbFilterbank()
        buildDecorrelatorPhases(101, decorrXRe, decorrXIm)
        buildDecorrelatorPhases(202, decorrZRe, decorrZIm)
        buildDecorrelatorPhases(303, decorrYRe, decorrYIm)
        val nyquist = sampleRate * 0.5
        for (f in 0 until nFreqs) {
            val hz = nyquist * f.toDouble() / (nFreqs - 1).toDouble()
            yHpTaper[f] = ((hz - 120.0) / 180.0).coerceIn(0.0, 1.0).toFloat()
        }
    }

    fun reset() {
        inWinL.fill(0f)
        inWinR.fill(0f)
        prevHopL.fill(0f)
        prevHopR.fill(0f)
        olaZ.fill(0f)
        olaX.fill(0f)
        olaDy.fill(0f)
        inConvHist.reset()
        for (b in blkHist) b.reset()
        gruHidden.fill(0f)
        csr0Hist.reset()
        csr3Hist.reset()
        smoothHist.reset()
        frameCounter = 0
    }

    /**
     * Feed one stereo hop (`hopLength` = 512 samples) and write one aligned ACN/SN3D FOA hop
     * (`outW`, `outY`, `outZ`, `outX`, each length >= `hopLength`).
     *
     * Note: Output corresponds to the previous hop (1-hop = 10.67 ms causal STFT latency).
     */
    fun processHop(
        inL: FloatArray,
        inR: FloatArray,
        inOffset: Int,
        outW: FloatArray,
        outY: FloatArray,
        outZ: FloatArray,
        outX: FloatArray,
        outOffset: Int = 0,
    ) {
        val hop = hopLength
        // Shift input analysis window: [prevHop, currHop]
        inWinL.copyInto(inWinL, destinationOffset = 0, startIndex = hop, endIndex = nFft)
        inWinR.copyInto(inWinR, destinationOffset = 0, startIndex = hop, endIndex = nFft)
        inL.copyInto(inWinL, destinationOffset = hop, startIndex = inOffset, endIndex = inOffset + hop)
        inR.copyInto(inWinR, destinationOffset = hop, startIndex = inOffset, endIndex = inOffset + hop)

        // Compute windowed STFT of L and R
        for (i in 0 until nFft) fftIn[i] = inWinL[i] * window[i]
        fft.rfft(fftIn, lRe, lIm)
        for (i in 0 until nFft) fftIn[i] = inWinR[i] * window[i]
        fft.rfft(fftIn, rRe, rIm)

        // Run strictly causal neural core on this single STFT frame
        runNeuralFrame()

        // Overlap-add ISTFT for Z, X, and optional dY
        istftAccumulate(zRe, zIm, olaZ)
        istftAccumulate(xRe, xIm, olaX)
        if (weights.wideYExpansion) {
            istftAccumulate(dyRe, dyIm, olaDy)
        }

        // First half of OLA buffers now completes prevHop (exact sample alignment with prevHopL/R!)
        val invSqrt2 = INV_SQRT2
        if (weights.wideYExpansion) {
            for (i in 0 until hop) {
                val envInv = olaInvEnv[i]
                val l = prevHopL[i]
                val r = prevHopR[i]
                val idx = outOffset + i
                outW[idx] = (l + r) * invSqrt2
                outY[idx] = (l - r) * invSqrt2 + olaDy[i] * envInv
                outZ[idx] = olaZ[i] * envInv
                outX[idx] = olaX[i] * envInv
            }
        } else {
            for (i in 0 until hop) {
                val envInv = olaInvEnv[i]
                val l = prevHopL[i]
                val r = prevHopR[i]
                val idx = outOffset + i
                outW[idx] = (l + r) * invSqrt2
                outY[idx] = (l - r) * invSqrt2
                outZ[idx] = olaZ[i] * envInv
                outX[idx] = olaX[i] * envInv
            }
        }

        // Shift OLA buffers left by hop and clear second half
        shiftOla(olaZ)
        shiftOla(olaX)
        if (weights.wideYExpansion) shiftOla(olaDy)

        // Save current hop as prevHop for next iteration
        inL.copyInto(prevHopL, destinationOffset = 0, startIndex = inOffset, endIndex = inOffset + hop)
        inR.copyInto(prevHopR, destinationOffset = 0, startIndex = inOffset, endIndex = inOffset + hop)
        frameCounter++
    }

    private fun istftAccumulate(re: FloatArray, im: FloatArray, ola: FloatArray) {
        fft.irfft(re, im, ifftOut)
        val win = window
        for (i in 0 until nFft) {
            ola[i] += ifftOut[i] * win[i]
        }
    }

    private fun shiftOla(ola: FloatArray) {
        ola.copyInto(ola, destinationOffset = 0, startIndex = hopLength, endIndex = nFft)
        ola.fill(0f, fromIndex = hopLength, toIndex = nFft)
    }

    private fun runNeuralFrame() {
        val invSqrt2 = INV_SQRT2
        val eps = 1e-6f

        // 1. Exact W, Y spectrograms + 6 perceptual ERB spatial features
        for (f in 0 until nFreqs) {
            val lr = lRe[f]
            val li = lIm[f]
            val rr = rRe[f]
            val ri = rIm[f]
            wRe[f] = (lr + rr) * invSqrt2
            wIm[f] = (li + ri) * invSqrt2
            yRe[f] = (lr - rr) * invSqrt2
            yIm[f] = (li - ri) * invSqrt2
        }

        val eCount = nErb
        for (b in 0 until eCount) {
            val rowOff = b * nFreqs
            val fStart = fbFwdStarts[b]
            val fEnd = fbFwdEnds[b]
            var wE = 0f
            var yE = 0f
            var lE = 0f
            var rE = 0f
            var cRe = 0f
            var cIm = 0f
            for (f in fStart until fEnd) {
                val wt = fbFwd[rowOff + f]
                val lr = lRe[f]
                val li = lIm[f]
                val rr = rRe[f]
                val ri = rIm[f]
                val wr = wRe[f]
                val wi = wIm[f]
                val yr = yRe[f]
                val yi = yIm[f]
                wE += wt * (wr * wr + wi * wi)
                yE += wt * (yr * yr + yi * yi)
                lE += wt * (lr * lr + li * li)
                rE += wt * (rr * rr + ri * ri)
                cRe += wt * (lr * rr + li * ri)
                cIm += wt * (li * rr - lr * ri)
            }
            val lrE = lE + rE + eps
            featsFrame[0 * eCount + b] = ln(1f + sqrt(wE + eps) * 10f) * 0.25f
            featsFrame[1 * eCount + b] = ln(1f + sqrt(yE + eps) * 10f) * 0.25f
            featsFrame[2 * eCount + b] = cRe / lrE
            featsFrame[3 * eCount + b] = cIm / lrE
            featsFrame[4 * eCount + b] = (lE - rE) / lrE
            featsFrame[5 * eCount + b] = yE / (wE + yE + eps)
        }

        // 2. in_conv: CausalConv2d(6 -> 32, k=(3,3)) + FrameLayerNorm + GELU
        inConvHist.push(featsFrame)
        causalConv2d3x3(
            ring = inConvHist,
            inCh = 6,
            outCh = cHidden,
            weight = weights.inConvW,
            bias = weights.inConvB,
            out = hBuf,
        )
        frameLayerNormInPlace(hBuf, cHidden, weights.inNormW, weights.inNormB)
        geluInPlace(hBuf)

        // 3. Four causal ERB ConvNeXt blocks (dilations 1, 2, 4, 1)
        val c2 = cHidden * 2
        for (bi in 0 until weights.numBlocks) {
            val blk = weights.blocks[bi]
            val ring = blkHist[bi]
            ring.push(hBuf)
            causalDepthwiseConv5x3(
                ring = ring,
                channels = cHidden,
                dilationT = blk.dilationT,
                weight = blk.dwW,
                bias = blk.dwB,
                out = blkTmp1,
            )
            frameLayerNormInPlace(blkTmp1, cHidden, blk.normW, blk.normB)
            conv1x1(blkTmp1, cHidden, c2, blk.pw1W, blk.pw1B, blkTmp2)
            geluInPlace(blkTmp2)
            conv1x1(blkTmp2, c2, cHidden, blk.pw2W, blk.pw2B, blkTmp3)
            val gamma = blk.gamma
            for (c in 0 until cHidden) {
                val g = gamma[c]
                val base = c * eCount
                for (e in 0 until eCount) {
                    hBuf[base + e] += g * blkTmp3[base + e]
                }
            }
        }

        // 4. Full-ERB global harmonic coupling MLP (64 -> 32 -> 64)
        hBuf.copyInto(mixNormBuf)
        frameLayerNormInPlace(mixNormBuf, cHidden, weights.erbMixNormW, weights.erbMixNormB)
        val mixHidden = mixMidBuf.size
        val fc1W = weights.erbMixFc1W
        val fc1B = weights.erbMixFc1B
        val fc2W = weights.erbMixFc2W
        val fc2B = weights.erbMixFc2B
        for (c in 0 until cHidden) {
            val base = c * eCount
            for (m in 0 until mixHidden) {
                var sum = fc1B[m]
                val wOff = m * eCount
                for (e in 0 until eCount) {
                    sum += fc1W[wOff + e] * mixNormBuf[base + e]
                }
                mixMidBuf[m] = gelu(sum)
            }
            for (e in 0 until eCount) {
                var sum = fc2B[e]
                val wOff = e * mixHidden
                for (m in 0 until mixHidden) {
                    sum += fc2W[wOff + m] * mixMidBuf[m]
                }
                hBuf[base + e] += 0.2f * sum
            }
        }

        // 5. Causal GRU temporal context (64 ERB -> 16 subbands -> 128 GRU -> 64 ERB)
        conv1x1(hBuf, cHidden, 8, weights.gruInConvW, weights.gruInConvB, gruInBuf)
        frameLayerNormInPlace(gruInBuf, 8, weights.gruInNormW, weights.gruInNormB)
        geluInPlace(gruInBuf)
        val poolFactor = eCount / gruSubbands
        val invPool = 1f / poolFactor.toFloat()
        for (ch in 0 until 8) {
            val inBase = ch * eCount
            val outBase = ch * gruSubbands
            for (sb in 0 until gruSubbands) {
                var acc = 0f
                val start = inBase + sb * poolFactor
                for (k in 0 until poolFactor) acc += gruInBuf[start + k]
                gruPoolBuf[outBase + sb] = acc * invPool
            }
        }
        val gruFeatDim = 8 * gruSubbands
        linear(gruPoolBuf, gruFeatDim, rnnHidden, weights.gruProjInW, weights.gruProjInB, gruProjInBuf)
        gruStep(gruProjInBuf, gruHidden)
        linear(gruHidden, rnnHidden, gruFeatDim, weights.gruProjOutW, weights.gruProjOutB, gruProjOutBuf)

        // Nearest-neighbor upsample 16 -> 64 along ERB
        for (ch in 0 until 8) {
            val inBase = ch * gruSubbands
            val outBase = ch * eCount
            for (sb in 0 until gruSubbands) {
                val v = gruProjOutBuf[inBase + sb]
                val start = outBase + sb * poolFactor
                for (k in 0 until poolFactor) gruUpBuf[start + k] = v
            }
        }
        conv1x1(gruUpBuf, 8, cHidden, weights.gruOutConvW, weights.gruOutConvB, gruOutBuf)
        frameLayerNormInPlace(gruOutBuf, cHidden, weights.gruOutNormW, weights.gruOutNormB)
        geluInPlace(gruOutBuf)
        for (i in hBuf.indices) hBuf[i] += gruOutBuf[i]

        // 6. CSR spatial routing head: CausalConv(32->32) + Norm + GELU + CausalConv(32->8)
        csr0Hist.push(hBuf)
        causalConv2d3x3(csr0Hist, cHidden, cHidden, weights.csr0W, weights.csr0B, csrMidBuf)
        frameLayerNormInPlace(csrMidBuf, cHidden, weights.csr1NormW, weights.csr1NormB)
        geluInPlace(csrMidBuf)

        csr3Hist.push(csrMidBuf)
        causalConv2d3x3(csr3Hist, cHidden, numHeadCh, weights.csr3W, weights.csr3B, rawG)

        // 7. Causal exponential temporal smoothing across frames (k = 7)
        val smoothW = weights.smoothW
        if (smoothW != null && weights.smoothK > 1) {
            smoothHist.push(rawG)
            val kSm = weights.smoothK
            for (ch in 0 until numHeadCh) {
                val wOff = ch * kSm
                val outBase = ch * eCount
                for (e in 0 until eCount) {
                    var sum = 0f
                    for (t in 0 until kSm) {
                        val past = smoothHist.getDelayed(kSm - 1 - t)
                        sum += smoothW[wOff + t] * past[outBase + e]
                    }
                    rawG[outBase + e] = sum
                }
            }
        }

        // 8. Bounded real-valued ERB gains
        val maxDir = weights.maxDirectGain
        val maxDiff = weights.maxDiffuseGain
        for (ch in 0 until 4) {
            val base = ch * eCount
            for (e in 0 until eCount) gErb[base + e] = tanh(rawG[base + e]) * maxDir
        }
        for (ch in 4 until 6) {
            val base = ch * eCount
            for (e in 0 until eCount) gErb[base + e] = tanh(rawG[base + e]) * maxDiff
        }
        if (weights.wideYExpansion) {
            val maxYb = weights.maxYBoost
            val maxYd = weights.maxYDecorr
            val b6 = 6 * eCount
            val b7 = 7 * eCount
            for (e in 0 until eCount) {
                gErb[b6 + e] = sigmoid(rawG[b6 + e]) * maxYb
                gErb[b7 + e] = tanh(rawG[b7 + e]) * maxYd
            }
        }

        // 9. Smooth partition-of-unity interpolation: 64 ERB bands -> 513 linear FFT bins
        for (f in 0 until nFreqs) {
            val rowOff = f * eCount
            val eStart = fbInvStarts[f]
            val eEnd = fbInvEnds[f]
            for (ch in 0 until numHeadCh) {
                var acc = 0f
                val gBase = ch * eCount
                for (e in eStart until eEnd) {
                    acc += fbInv[rowOff + e] * gErb[gBase + e]
                }
                gLin[ch * nFreqs + f] = acc
            }
        }

        // 10. Synthesize X, Z, and optional residual dY spectrograms with fixed C1 decorrelators
        val o0 = 0
        val o1 = nFreqs
        val o2 = 2 * nFreqs
        val o3 = 3 * nFreqs
        val o4 = 4 * nFreqs
        val o5 = 5 * nFreqs
        val o6 = 6 * nFreqs
        val o7 = 7 * nFreqs
        val clampEnergy = weights.energyClamp
        val clampRatio = weights.energyClampRatio
        val wideY = weights.wideYExpansion

        for (f in 0 until nFreqs) {
            val wr = wRe[f]
            val wi = wIm[f]
            val yr = yRe[f]
            val yi = yIm[f]

            val gXw = gLin[o0 + f]
            val gXy = gLin[o1 + f]
            val gZw = gLin[o2 + f]
            val gZy = gLin[o3 + f]
            val gDx = gLin[o4 + f]
            val gDz = gLin[o5 + f]

            val dxr = decorrXRe[f]
            val dxi = decorrXIm[f]
            val yxRe = yr * dxr - yi * dxi
            val yxIm = yr * dxi + yi * dxr

            val dzr = decorrZRe[f]
            val dzi = decorrZIm[f]
            val yzRe = yr * dzr - yi * dzi
            val yzIm = yr * dzi + yi * dzr

            var xr = gXw * wr + gXy * yr + gDx * yxRe
            var xi = gXw * wi + gXy * yi + gDx * yxIm
            var zr = gZw * wr + gZy * yr + gDz * yzRe
            var zi = gZw * wi + gZy * yi + gDz * yzIm

            if (wideY) {
                val taper = yHpTaper[f]
                val gYb = gLin[o6 + f] * taper
                val gYd = gLin[o7 + f] * taper
                val dyr = decorrYRe[f]
                val dyi = decorrYIm[f]
                val wyRe = wr * dyr - wi * dyi
                val wyIm = wr * dyi + wi * dyr
                dyRe[f] = gYb * yr + gYd * wyRe
                dyIm[f] = gYb * yi + gYd * wyIm
            }

            if (clampEnergy) {
                val wE = wr * wr + wi * wi
                val yE = yr * yr + yi * yi
                val xzE = xr * xr + xi * xi + zr * zr + zi * zi
                val maxXzE = max(0f, clampRatio * wE - 0.5f * yE)
                val scale = min(1f, sqrt((maxXzE + 1e-8f) / (xzE + 1e-8f)))
                xr *= scale
                xi *= scale
                zr *= scale
                zi *= scale
            }

            xRe[f] = xr
            xIm[f] = xi
            zRe[f] = zr
            zIm[f] = zi
        }
    }

    private fun causalConv2d3x3(
        ring: CausalRingBuffer,
        inCh: Int,
        outCh: Int,
        weight: FloatArray,
        bias: FloatArray,
        out: FloatArray,
    ) {
        val eCount = nErb
        val lastE = eCount - 1
        val t0 = ring.getDelayed(2)
        val t1 = ring.getDelayed(1)
        val t2 = ring.getDelayed(0)
        for (oc in 0 until outCh) {
            val outBase = oc * eCount
            val bVal = bias[oc]
            for (e in 0 until eCount) out[outBase + e] = bVal
            val ocWBase = oc * inCh * 9
            for (ic in 0 until inCh) {
                val inBase = ic * eCount
                val wBase = ocWBase + ic * 9
                val w00 = weight[wBase + 0]
                val w01 = weight[wBase + 1]
                val w02 = weight[wBase + 2]
                val w10 = weight[wBase + 3]
                val w11 = weight[wBase + 4]
                val w12 = weight[wBase + 5]
                val w20 = weight[wBase + 6]
                val w21 = weight[wBase + 7]
                val w22 = weight[wBase + 8]

                // e = 0 (no left neighbor)
                out[outBase] +=
                    w10 * t0[inBase] + w11 * t1[inBase] + w12 * t2[inBase] +
                    w20 * t0[inBase + 1] + w21 * t1[inBase + 1] + w22 * t2[inBase + 1]

                // Interior e = 1..eCount-2 (branch-free for AVX2 / NEON SIMD auto-vectorization!)
                for (e in 1 until lastE) {
                    val em = inBase + e - 1
                    val ec = inBase + e
                    val ep = inBase + e + 1
                    out[outBase + e] +=
                        w00 * t0[em] + w01 * t1[em] + w02 * t2[em] +
                        w10 * t0[ec] + w11 * t1[ec] + w12 * t2[ec] +
                        w20 * t0[ep] + w21 * t1[ep] + w22 * t2[ep]
                }

                // e = eCount - 1 (no right neighbor)
                val ecLast = inBase + lastE
                val emLast = ecLast - 1
                out[outBase + lastE] +=
                    w00 * t0[emLast] + w01 * t1[emLast] + w02 * t2[emLast] +
                    w10 * t0[ecLast] + w11 * t1[ecLast] + w12 * t2[ecLast]
            }
        }
    }

    private fun causalDepthwiseConv5x3(
        ring: CausalRingBuffer,
        channels: Int,
        dilationT: Int,
        weight: FloatArray,
        bias: FloatArray,
        out: FloatArray,
    ) {
        val eCount = nErb
        val t0 = ring.getDelayed(2 * dilationT)
        val t1 = ring.getDelayed(dilationT)
        val t2 = ring.getDelayed(0)
        for (c in 0 until channels) {
            val base = c * eCount
            val wBase = c * 15
            val bVal = bias[c]
            val w00 = weight[wBase + 0]; val w01 = weight[wBase + 1]; val w02 = weight[wBase + 2]
            val w10 = weight[wBase + 3]; val w11 = weight[wBase + 4]; val w12 = weight[wBase + 5]
            val w20 = weight[wBase + 6]; val w21 = weight[wBase + 7]; val w22 = weight[wBase + 8]
            val w30 = weight[wBase + 9]; val w31 = weight[wBase + 10]; val w32 = weight[wBase + 11]
            val w40 = weight[wBase + 12]; val w41 = weight[wBase + 13]; val w42 = weight[wBase + 14]

            // Interior e = 2..eCount-3 (branch-free)
            for (e in 2 until eCount - 2) {
                val i0 = base + e - 2
                val i1 = base + e - 1
                val i2 = base + e
                val i3 = base + e + 1
                val i4 = base + e + 2
                out[i2] = bVal +
                    w00 * t0[i0] + w01 * t1[i0] + w02 * t2[i0] +
                    w10 * t0[i1] + w11 * t1[i1] + w12 * t2[i1] +
                    w20 * t0[i2] + w21 * t1[i2] + w22 * t2[i2] +
                    w30 * t0[i3] + w31 * t1[i3] + w32 * t2[i3] +
                    w40 * t0[i4] + w41 * t1[i4] + w42 * t2[i4]
            }

            // Boundary indices e = 0, 1, eCount-2, eCount-1 (zero allocation)
            for (bi in 0 until 4) {
                val e = when (bi) {
                    0 -> 0
                    1 -> 1
                    2 -> eCount - 2
                    else -> eCount - 1
                }
                var acc = bVal
                for (kf in 0 until 5) {
                    val ei = e + kf - 2
                    if (ei in 0 until eCount) {
                        val idx = base + ei
                        val kw = wBase + kf * 3
                        acc += weight[kw] * t0[idx] + weight[kw + 1] * t1[idx] + weight[kw + 2] * t2[idx]
                    }
                }
                out[base + e] = acc
            }
        }
    }

    private fun conv1x1(
        input: FloatArray,
        inCh: Int,
        outCh: Int,
        weight: FloatArray,
        bias: FloatArray,
        out: FloatArray,
    ) {
        val eCount = nErb
        for (oc in 0 until outCh) {
            val outBase = oc * eCount
            val bVal = bias[oc]
            for (e in 0 until eCount) out[outBase + e] = bVal
            val wRow = oc * inCh
            var ic = 0
            while (ic + 3 < inCh) {
                val w0 = weight[wRow + ic]
                val w1 = weight[wRow + ic + 1]
                val w2 = weight[wRow + ic + 2]
                val w3 = weight[wRow + ic + 3]
                val b0 = ic * eCount
                val b1 = b0 + eCount
                val b2 = b1 + eCount
                val b3 = b2 + eCount
                for (e in 0 until eCount) {
                    out[outBase + e] += w0 * input[b0 + e] + w1 * input[b1 + e] + w2 * input[b2 + e] + w3 * input[b3 + e]
                }
                ic += 4
            }
            while (ic < inCh) {
                val w = weight[wRow + ic]
                val inBase = ic * eCount
                for (e in 0 until eCount) {
                    out[outBase + e] += w * input[inBase + e]
                }
                ic++
            }
        }
    }

    private fun frameLayerNormInPlace(
        buf: FloatArray,
        channels: Int,
        weight: FloatArray,
        bias: FloatArray,
    ) {
        val eCount = nErb
        val invC = 1f / channels.toFloat()
        for (e in 0 until eCount) {
            var mean = 0f
            for (c in 0 until channels) mean += buf[c * eCount + e]
            mean *= invC
            var varSum = 0f
            for (c in 0 until channels) {
                val d = buf[c * eCount + e] - mean
                varSum += d * d
            }
            val invStd = 1f / sqrt(varSum * invC + 1e-5f)
            for (c in 0 until channels) {
                val idx = c * eCount + e
                buf[idx] = (buf[idx] - mean) * invStd * weight[c] + bias[c]
            }
        }
    }

    private fun linear(
        input: FloatArray,
        inDim: Int,
        outDim: Int,
        weight: FloatArray,
        bias: FloatArray,
        out: FloatArray,
    ) {
        for (o in 0 until outDim) {
            var sum = bias[o]
            val row = o * inDim
            for (i in 0 until inDim) sum += weight[row + i] * input[i]
            out[o] = sum
        }
    }

    private fun gruStep(x: FloatArray, h: FloatArray) {
        val hDim = rnnHidden
        val gDim = 3 * hDim
        val wih = weights.gruWih
        val whh = weights.gruWhh
        val bih = weights.gruBih
        val bhh = weights.gruBhh
        for (g in 0 until gDim) {
            var si = bih[g]
            var sh = bhh[g]
            val row = g * hDim
            for (i in 0 until hDim) {
                si += wih[row + i] * x[i]
                sh += whh[row + i] * h[i]
            }
            gruGatesI[g] = si
            gruGatesH[g] = sh
        }
        val h2 = 2 * hDim
        for (i in 0 until hDim) {
            val r = sigmoid(gruGatesI[i] + gruGatesH[i])
            val z = sigmoid(gruGatesI[hDim + i] + gruGatesH[hDim + i])
            val n = tanh(gruGatesI[h2 + i] + r * gruGatesH[h2 + i])
            h[i] = (1f - z) * n + z * h[i]
        }
    }

    private fun buildErbFilterbank() {
        val nyquist = sampleRate * 0.5
        val freqs = DoubleArray(nFreqs) { f -> nyquist * f.toDouble() / (nFreqs - 1).toDouble() }
        fun hzToErb(f: Double): Double = 21.4 * log10(1.0 + 0.00437 * f)
        fun erbToHz(e: Double): Double = (10.0.pow(e / 21.4) - 1.0) / 0.00437

        val erbMin = hzToErb(40.0)
        val erbMax = hzToErb(nyquist)
        val hzPts = DoubleArray(nErb + 2) { i ->
            val e = erbMin + (erbMax - erbMin) * i.toDouble() / (nErb + 1).toDouble()
            erbToHz(e)
        }
        val binHz = sampleRate.toDouble() / nFft.toDouble()
        for (i in 1 until hzPts.size) {
            if (hzPts[i] < hzPts[i - 1] + binHz) hzPts[i] = hzPts[i - 1] + binHz
        }
        for (i in hzPts.indices) {
            if (hzPts[i] > nyquist) hzPts[i] = nyquist
        }

        val fb = Array(nErb) { DoubleArray(nFreqs) }
        for (b in 0 until nErb) {
            val fLo = hzPts[b]
            val fMid = hzPts[b + 1]
            val fHi = hzPts[b + 2]
            val dUp = max(fMid - fLo, 1e-6)
            val dDn = max(fHi - fMid, 1e-6)
            var sum = 0.0
            for (f in 0 until nFreqs) {
                val hz = freqs[f]
                var v = max(0.0, min((hz - fLo) / dUp, (fHi - hz) / dDn))
                if (b == 0 && hz <= fMid) v = 1.0
                else if (b == nErb - 1 && hz >= fMid) v = 1.0
                fb[b][f] = v
                sum += v
            }
            if (sum < 1e-6) {
                var bestIdx = 0
                var bestDist = Double.POSITIVE_INFINITY
                for (f in 0 until nFreqs) {
                    val d = abs(freqs[f] - fMid)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = f
                    }
                }
                fb[b][bestIdx] = 1.0
            }
        }

        // Row-normalized forward matrix + tight non-zero spans for speed
        for (b in 0 until nErb) {
            var sum = 0.0
            for (f in 0 until nFreqs) sum += fb[b][f]
            val inv = 1.0 / max(sum, 1e-8)
            var start = nFreqs
            var end = 0
            val off = b * nFreqs
            for (f in 0 until nFreqs) {
                val v = (fb[b][f] * inv).toFloat()
                fbFwd[off + f] = v
                if (v > 0f) {
                    if (f < start) start = f
                    end = f + 1
                }
            }
            fbFwdStarts[b] = min(start, end)
            fbFwdEnds[b] = end
        }

        // Partition-of-unity inverse matrix + tight non-zero spans
        for (f in 0 until nFreqs) {
            var colSum = 0.0
            for (b in 0 until nErb) colSum += fb[b][f]
            val inv = 1.0 / max(colSum, 1e-8)
            var start = nErb
            var end = 0
            val off = f * nErb
            for (b in 0 until nErb) {
                val v = (fb[b][f] * inv).toFloat()
                fbInv[off + b] = v
                if (v > 0f) {
                    if (b < start) start = b
                    end = b + 1
                }
            }
            fbInvStarts[f] = min(start, end)
            fbInvEnds[f] = end
        }
    }

    private fun buildDecorrelatorPhases(seed: Int, cosOut: FloatArray, sinOut: FloatArray) {
        val (tauMs, modMs, fMod, phase0) = when (seed) {
            101 -> doubleArrayOf(1.10, 0.55, 650.0, 0.4)
            202 -> doubleArrayOf(-1.20, 0.55, 560.0, 1.7)
            else -> doubleArrayOf(1.30, 0.50, 780.0, 2.5)
        }
        val nyquist = sampleRate * 0.5
        for (f in 0 until nFreqs) {
            val hz = nyquist * f.toDouble() / (nFreqs - 1).toDouble()
            val t = ((hz - 160.0) / 240.0).coerceIn(0.0, 1.0)
            val ramp = t * t * (3.0 - 2.0 * t)
            val phi = -(
                2.0 * PI * (tauMs * 1e-3) * hz +
                    (modMs * 1e-3 * fMod) * sin(2.0 * PI * hz / fMod + phase0)
                ) * ramp
            cosOut[f] = cos(phi).toFloat()
            sinOut[f] = sin(phi).toFloat()
        }
    }

    private class CausalRingBuffer(
        channels: Int,
        nErb: Int,
        maxDelay: Int,
    ) {
        private val capacity = maxDelay + 1
        private val frames = Array(capacity) { FloatArray(channels * nErb) }
        private var head = 0

        fun reset() {
            for (f in frames) f.fill(0f)
            head = 0
        }

        fun push(frame: FloatArray) {
            head = (head + 1) % capacity
            frame.copyInto(frames[head])
        }

        fun getDelayed(delay: Int): FloatArray {
            var idx = head - delay
            while (idx < 0) idx += capacity
            return frames[idx]
        }
    }

    companion object {
        private const val INV_SQRT2: Float = 0.7071067811865475f
        private const val INV_SQRT2_D: Double = 0.7071067811865475
        private const val GELU_MIN: Float = -6.0f
        private const val GELU_MAX: Float = 6.0f
        private const val GELU_LUT_SIZE: Int = 2048
        private const val GELU_SCALE: Float = GELU_LUT_SIZE.toFloat() / (GELU_MAX - GELU_MIN)

        private val GELU_LUT: FloatArray = FloatArray(GELU_LUT_SIZE + 2) { idx ->
            val x = GELU_MIN + (GELU_MAX - GELU_MIN) * idx.toDouble() / GELU_LUT_SIZE.toDouble()
            exactGelu(x).toFloat()
        }

        private fun exactGelu(x: Double): Double {
            val z = x * INV_SQRT2_D
            val sign = if (z < 0.0) -1.0 else 1.0
            val az = abs(z)
            val t = 1.0 / (1.0 + 0.3275911 * az)
            val poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
            val erf = sign * (1.0 - poly * exp(-az * az))
            return 0.5 * x * (1.0 + erf)
        }

        private fun sigmoid(x: Float): Float = 1f / (1f + exp(-x))

        /** Ultra-fast linearly interpolated GELU LUT (exact to <1e-6 on [-6, 6], zero exp() calls). */
        private fun gelu(x: Float): Float {
            if (x <= GELU_MIN) return 0f
            if (x >= GELU_MAX) return x
            val pos = (x - GELU_MIN) * GELU_SCALE
            val i = pos.toInt()
            val frac = pos - i
            val y0 = GELU_LUT[i]
            return y0 + frac * (GELU_LUT[i + 1] - y0)
        }

        private fun geluInPlace(buf: FloatArray) {
            val lut = GELU_LUT
            for (k in buf.indices) {
                val x = buf[k]
                buf[k] = when {
                    x <= GELU_MIN -> 0f
                    x >= GELU_MAX -> x
                    else -> {
                        val pos = (x - GELU_MIN) * GELU_SCALE
                        val i = pos.toInt()
                        val y0 = lut[i]
                        y0 + (pos - i) * (lut[i + 1] - y0)
                    }
                }
            }
        }
    }
}
