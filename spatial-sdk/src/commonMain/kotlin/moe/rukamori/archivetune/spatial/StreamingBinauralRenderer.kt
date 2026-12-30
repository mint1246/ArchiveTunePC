/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Real-time streaming MagLS / Rayleigh-Duplex FOA-to-Binaural renderer + flat-spectrum
 * 2-stage Schroeder all-pass diffused 3D early-reflection diffuser.
 *
 * Exact streaming port of `neuralspatializer/binaural.py`:
 *   - 12-vertex icosahedron decode with Woodworth ITD (< 1.1 kHz) and in-phase Brown & Duda
 *     (1998) head-shadow ILD + pinna cues (> 1.5 kHz) -> ±0.4 dB studio-flat EQ, zero muffling!
 *   - 256-tap HRIR convolution via zero-allocation 1024-pt FFT overlap-add (512 + 256 - 1 <= 1024).
 *   - Vocal-safe >150 Hz stage-width boost + >220 Hz spatial-only 3D virtual studio reflections.
 */
class StreamingBinauralRenderer(
    val sampleRate: Int = SpatializerModelSpec.DEFAULT_SAMPLE_RATE,
    val hopLength: Int = SpatializerModelSpec.HOP_LENGTH,
    val irLen: Int = 256,
) {
    private val convFftSize = 1024
    private val convFft = RealFft(convFftSize)
    private val convFreqs = convFft.nFreqs
    private val irOffset = irLen / 4

    // Precomputed FFT spectra of the 2x4 FOA-to-Binaural HRIRs: [ear * 4 + ch]
    private val hrirRe = Array(8) { FloatArray(convFreqs) }
    private val hrirIm = Array(8) { FloatArray(convFreqs) }

    // Overlap-add tails for Left and Right ears (length convFftSize)
    private val olaL = FloatArray(convFftSize)
    private val olaR = FloatArray(convFftSize)
    private val timePad = FloatArray(convFftSize)
    private val chRe = Array(4) { FloatArray(convFreqs) }
    private val chIm = Array(4) { FloatArray(convFreqs) }
    private val accRe = FloatArray(convFreqs)
    private val accIm = FloatArray(convFreqs)
    private val ifftTmp = FloatArray(convFftSize)

    // Stateful 2nd-order Butterworth high-pass filters (150 Hz for stageWidth Y boost, 220 Hz for 3D ER)
    private val hp150Y = BiquadHighPass(150.0, sampleRate.toDouble())
    private val hp220Y = BiquadHighPass(220.0, sampleRate.toDouble())
    private val hp220Z = BiquadHighPass(220.0, sampleRate.toDouble())
    private val hp220Rear = BiquadHighPass(220.0, sampleRate.toDouble())

    // Scratch buffers for width-scaled Y and 220 Hz high-passed spatial sources
    private val yScaled = FloatArray(hopLength)
    private val yHpBuf = FloatArray(hopLength)
    private val zHpBuf = FloatArray(hopLength)
    private val rearHpBuf = FloatArray(hopLength)

    // Circular delay lines for the 3D early reflection taps (max delay ~45 ms)
    private val maxTapDelay = (0.050 * sampleRate).toInt().coerceAtLeast(256)
    private val delayY = DelayLine(maxTapDelay)
    private val delayZ = DelayLine(maxTapDelay)
    private val delayRear = DelayLine(maxTapDelay)

    // Exact tap delays & gains matching binaural.py
    private val dOffR = max(1, (0.0017 * sampleRate).toInt())
    private val d8 = max(1, (0.008 * sampleRate).toInt())
    private val d15 = max(1, (0.015 * sampleRate).toInt())
    private val d12 = max(1, (0.012 * sampleRate).toInt())
    private val d21 = max(1, (0.021 * sampleRate).toInt())
    private val d31 = max(1, (0.031 * sampleRate).toInt())
    private val d41 = max(1, (0.041 * sampleRate).toInt())

    // 2-stage flat-spectrum Schroeder all-pass diffusers (coprime L/R delays, zero comb-filtering!)
    private val apL1 = SchroederAllPass(max(1, (0.0047 * sampleRate).toInt()), 0.50f)
    private val apL2 = SchroederAllPass(max(1, (0.0113 * sampleRate).toInt()), 0.42f)
    private val apR1 = SchroederAllPass(max(1, (0.0053 * sampleRate).toInt()), 0.50f)
    private val apR2 = SchroederAllPass(max(1, (0.0127 * sampleRate).toInt()), 0.42f)

    // Delay compensation so early reflections align cleanly with HRIR irOffset (irLen/4 = 64 samples)
    private val erAlignL = DelayLine(irOffset + 1)
    private val erAlignR = DelayLine(irOffset + 1)

    init {
        require(hopLength + irLen - 1 <= convFftSize) {
            "hopLength ($hopLength) + irLen ($irLen) exceeds convFftSize ($convFftSize)"
        }
        buildFoaBinauralFilters()
    }

    fun reset() {
        olaL.fill(0f)
        olaR.fill(0f)
        hp150Y.reset()
        hp220Y.reset()
        hp220Z.reset()
        hp220Rear.reset()
        delayY.reset()
        delayZ.reset()
        delayRear.reset()
        apL1.reset()
        apL2.reset()
        apR1.reset()
        apR2.reset()
        erAlignL.reset()
        erAlignR.reset()
    }

    /**
     * Render one hop (`hopLength` samples) of ACN/SN3D FOA `[W, Y, Z, X]` into crisp wide 3D
     * binaural stereo `(outL, outR)`.
     */
    fun processHop(
        foaW: FloatArray,
        foaY: FloatArray,
        foaZ: FloatArray,
        foaX: FloatArray,
        stageWidth: Float,
        externalize: Float,
        outL: FloatArray,
        outR: FloatArray,
        outOffset: Int = 0,
    ) {
        val hop = hopLength
        val extraY = stageWidth - 1f
        if (kotlin.math.abs(extraY) > 1e-5f) {
            for (i in 0 until hop) {
                val y = foaY[i]
                yScaled[i] = y + extraY * hp150Y.process(y)
            }
        } else {
            for (i in 0 until hop) {
                val y = foaY[i]
                hp150Y.process(y)
                yScaled[i] = y
            }
        }

        // 1. FFT each of the 4 FOA channels (zero-padded to 1024)
        fftChannel(foaW, chRe[0], chIm[0])
        fftChannel(yScaled, chRe[1], chIm[1])
        fftChannel(foaZ, chRe[2], chIm[2])
        fftChannel(foaX, chRe[3], chIm[3])

        // 2. Complex multiply-accumulate against MagLS HRIRs -> IFFT overlap-add per ear
        convolveEar(ear = 0, ola = olaL)
        convolveEar(ear = 1, ola = olaR)

        // 3. Flat-spectrum Schroeder-diffused 3D virtual studio early reflections (>220 Hz)
        val ext = externalize.coerceIn(0f, 0.55f)
        for (i in 0 until hop) {
            val yH = hp220Y.process(yScaled[i])
            val zH = hp220Z.process(foaZ[i])
            val rH = hp220Rear.process(0.5f * (foaW[i] - foaX[i]))
            yHpBuf[i] = yH
            zHpBuf[i] = zH
            rearHpBuf[i] = rH

            delayY.write(yH)
            delayZ.write(zH)
            delayRear.write(rH)

            val erRawL =
                0.42f * delayY.read(d8) -
                    0.34f * delayY.read(d15) +
                    0.34f * delayZ.read(d12) +
                    0.38f * delayRear.read(d21) -
                    0.26f * delayRear.read(d31) +
                    0.18f * delayY.read(d41)

            val erRawR =
                -0.42f * delayY.read(d8 + dOffR) +
                    0.34f * delayY.read(d15 + dOffR) -
                    0.34f * delayZ.read(d12 + dOffR) -
                    0.38f * delayRear.read(d21 + dOffR) -
                    0.26f * delayRear.read(d31 + dOffR) -
                    0.18f * delayY.read(d41 + dOffR)

            val diffL = apL2.process(apL1.process(erRawL))
            val diffR = apR2.process(apR1.process(erRawR))

            // Align with HRIR irOffset (irLen / 4)
            erAlignL.write(diffL)
            erAlignR.write(diffR)

            val idx = outOffset + i
            outL[idx] = olaL[i] + ext * erAlignL.read(irOffset)
            outR[idx] = olaR[i] + ext * erAlignR.read(irOffset)
        }

        // Shift ear OLA buffers left by hop
        olaL.copyInto(olaL, destinationOffset = 0, startIndex = hop, endIndex = convFftSize)
        olaL.fill(0f, fromIndex = convFftSize - hop, toIndex = convFftSize)
        olaR.copyInto(olaR, destinationOffset = 0, startIndex = hop, endIndex = convFftSize)
        olaR.fill(0f, fromIndex = convFftSize - hop, toIndex = convFftSize)
    }

    private fun fftChannel(src: FloatArray, reOut: FloatArray, imOut: FloatArray) {
        src.copyInto(timePad, destinationOffset = 0, startIndex = 0, endIndex = hopLength)
        timePad.fill(0f, fromIndex = hopLength, toIndex = convFftSize)
        convFft.rfft(timePad, reOut, imOut)
    }

    private fun convolveEar(ear: Int, ola: FloatArray) {
        accRe.fill(0f)
        accIm.fill(0f)
        val earOff = ear * 4
        for (ch in 0 until 4) {
            val sr = chRe[ch]
            val si = chIm[ch]
            val hr = hrirRe[earOff + ch]
            val hi = hrirIm[earOff + ch]
            for (k in 0 until convFreqs) {
                val a = sr[k]
                val b = si[k]
                val c = hr[k]
                val d = hi[k]
                accRe[k] += a * c - b * d
                accIm[k] += a * d + b * c
            }
        }
        convFft.irfft(accRe, accIm, ifftTmp)
        for (i in 0 until convFftSize) {
            ola[i] += ifftTmp[i]
        }
    }

    private fun buildFoaBinauralFilters() {
        val phi = (1.0 + sqrt(5.0)) * 0.5
        val rawVerts = arrayOf(
            doubleArrayOf(0.0, 1.0, phi),
            doubleArrayOf(0.0, -1.0, phi),
            doubleArrayOf(0.0, 1.0, -phi),
            doubleArrayOf(0.0, -1.0, -phi),
            doubleArrayOf(1.0, phi, 0.0),
            doubleArrayOf(-1.0, phi, 0.0),
            doubleArrayOf(1.0, -phi, 0.0),
            doubleArrayOf(-1.0, -phi, 0.0),
            doubleArrayOf(phi, 0.0, 1.0),
            doubleArrayOf(-phi, 0.0, 1.0),
            doubleArrayOf(phi, 0.0, -1.0),
            doubleArrayOf(-phi, 0.0, -1.0),
        )
        val dirs = Array(12) { i ->
            val v = rawVerts[i]
            val norm = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            doubleArrayOf(v[0] / norm, v[1] / norm, v[2] / norm)
        }

        // Exact Moore-Penrose pseudoinverse of SN3D icosahedron (spherical 5-design)
        // scaled by [1.0, 1.05, 0.85, 0.85] matching binaural.py
        val dMat = Array(12) { i ->
            val (x, y, z) = dirs[i]
            doubleArrayOf(
                1.0 / 12.0,
                1.05 * y / 4.0,
                0.85 * z / 4.0,
                0.85 * x / 4.0,
            )
        }

        val headRadius = 0.0875
        val speedOfSound = 343.0
        val aOverC = headRadius / speedOfSound
        val f0 = speedOfSound / (PI * headRadius)
        val nIrFreqs = irLen / 2 + 1
        val baseDelaySec = (irLen * 0.25) / sampleRate.toDouble()
        val alphaMin = 0.14
        val thetaMin = 150.0 * PI / 180.0

        val hFoaRe = Array(2) { Array(4) { DoubleArray(nIrFreqs) } }
        val hFoaIm = Array(2) { Array(4) { DoubleArray(nIrFreqs) } }

        for (eIdx in 0 until 2) {
            val earSign = if (eIdx == 0) 1.0 else -1.0
            for (s in 0 until 12) {
                val (x, y, z) = dirs[s]
                val cosTheta = (earSign * y).coerceIn(-1.0, 1.0)
                val theta = acos(cosTheta)
                val itdSec = if (theta <= 0.5 * PI) {
                    -aOverC * cos(theta)
                } else {
                    aOverC * (theta - 0.5 * PI)
                }
                val alpha = (1.0 + 0.5 * alphaMin) +
                    (1.0 - 0.5 * alphaMin) * cos(min(theta, thetaMin) / thetaMin * PI)
                val rearFactor = 0.5 * (1.0 - x)
                val frontFactor = 0.5 * (1.0 + x)

                for (k in 0 until nIrFreqs) {
                    val freq = sampleRate.toDouble() * k.toDouble() / irLen.toDouble()
                    val itdBlend = 1.0 / (1.0 + (freq / 1100.0).pow(4.0))
                    val phase = -2.0 * PI * freq * (baseDelaySec + itdSec * itdBlend)

                    val wRatio = freq / f0
                    val shadowMag = hypot(1.0, alpha * wRatio) / hypot(1.0, wRatio)

                    val rearDb = -2.5 * rearFactor / (1.0 + (5500.0 / (freq + 1.0)).pow(2.0))
                    val frontDb = 0.6 * frontFactor * exp(-0.5 * ((freq - 3800.0) / 1600.0).pow(2.0))
                    val elevDb = 1.8 * z * exp(-0.5 * ((freq - 8000.0) / 2400.0).pow(2.0))
                    val pinnaMag = 10.0.pow((rearDb + frontDb + elevDb) / 20.0)

                    val mag = shadowMag * pinnaMag
                    val sr = mag * cos(phase)
                    val si = mag * sin(phase)
                    for (c in 0 until 4) {
                        val w = dMat[s][c]
                        hFoaRe[eIdx][c][k] += w * sr
                        hFoaIm[eIdx][c][k] += w * si
                    }
                }
            }
        }

        // Exact flat equalization on W + low-mid wideband stereo shelf (>140 Hz)
        val invSqrt2 = 1.0 / sqrt(2.0)
        for (k in 0 until nIrFreqs) {
            val wMag = max(hypot(hFoaRe[0][0][k], hFoaIm[0][0][k]), 1e-4)
            val eq = invSqrt2 / wMag
            for (eIdx in 0 until 2) {
                for (c in 0 until 4) {
                    hFoaRe[eIdx][c][k] *= eq
                    hFoaIm[eIdx][c][k] *= eq
                }
            }
            val freq = sampleRate.toDouble() * k.toDouble() / irLen.toDouble()
            val lowYShelf = 1.0 / (1.0 + (freq / 950.0).pow(2.0))
            val subHp = 1.0 / (1.0 + (140.0 / (freq + 1.0)).pow(4.0))
            val basePhase = -2.0 * PI * freq * baseDelaySec
            val shelfGain = (0.85 * invSqrt2) * lowYShelf * subHp
            val addRe = shelfGain * cos(basePhase)
            val addIm = shelfGain * sin(basePhase)
            hFoaRe[0][1][k] += addRe
            hFoaIm[0][1][k] += addIm
            hFoaRe[1][1][k] -= addRe
            hFoaIm[1][1][k] -= addIm
        }

        // Inverse FFT to 256-tap HRIR, apply Tukey window, then zero-pad to 1024 and forward FFT
        val irFft = RealFft(irLen)
        val irReF = FloatArray(nIrFreqs)
        val irImF = FloatArray(nIrFreqs)
        val irTime = FloatArray(irLen)
        val edge = max(12, irLen / 16)
        val tukey = FloatArray(irLen) { i ->
            when {
                i < edge -> (0.5 * (1.0 - cos(PI * i.toDouble() / max(1, edge - 1).toDouble()))).toFloat()
                i >= irLen - edge -> {
                    val j = i - (irLen - edge)
                    (0.5 * (1.0 + cos(PI * j.toDouble() / max(1, edge - 1).toDouble()))).toFloat()
                }
                else -> 1f
            }
        }

        for (eIdx in 0 until 2) {
            for (c in 0 until 4) {
                for (k in 0 until nIrFreqs) {
                    irReF[k] = hFoaRe[eIdx][c][k].toFloat()
                    irImF[k] = hFoaIm[eIdx][c][k].toFloat()
                }
                irFft.irfft(irReF, irImF, irTime)
                timePad.fill(0f)
                for (i in 0 until irLen) timePad[i] = irTime[i] * tukey[i]
                convFft.rfft(timePad, hrirRe[eIdx * 4 + c], hrirIm[eIdx * 4 + c])
            }
        }
    }

    /** Exact 2nd-order Butterworth high-pass biquad (Direct Form II Transposed). */
    private class BiquadHighPass(cutoffHz: Double, sampleRate: Double) {
        private val b0: Float
        private val b1: Float
        private val b2: Float
        private val a1: Float
        private val a2: Float
        private var z1 = 0f
        private var z2 = 0f

        init {
            val k = tan(PI * cutoffHz / sampleRate)
            val k2 = k * k
            val sqrt2K = sqrt(2.0) * k
            val norm = 1.0 / (1.0 + sqrt2K + k2)
            b0 = norm.toFloat()
            b1 = (-2.0 * norm).toFloat()
            b2 = norm.toFloat()
            a1 = (2.0 * (k2 - 1.0) * norm).toFloat()
            a2 = ((1.0 - sqrt2K + k2) * norm).toFloat()
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private class DelayLine(maxDelay: Int) {
        private val size = maxDelay + 2
        private val buf = FloatArray(size)
        private var writePos = 0

        fun reset() {
            buf.fill(0f)
            writePos = 0
        }

        fun write(sample: Float) {
            writePos = (writePos + 1) % size
            buf[writePos] = sample
        }

        fun read(delay: Int): Float {
            var idx = writePos - delay
            while (idx < 0) idx += size
            return buf[idx]
        }
    }

    /** Flat-spectrum Schroeder all-pass filter: y[n] = -g*x[n] + x[n-D] + g*y[n-D]. */
    private class SchroederAllPass(private val delay: Int, private val g: Float) {
        private val xBuf = FloatArray(delay)
        private val yBuf = FloatArray(delay)
        private var pos = 0

        fun reset() {
            xBuf.fill(0f)
            yBuf.fill(0f)
            pos = 0
        }

        fun process(x: Float): Float {
            val xDel = xBuf[pos]
            val yDel = yBuf[pos]
            val y = -g * x + xDel + g * yDel
            xBuf[pos] = x
            yBuf[pos] = y
            pos = (pos + 1) % delay
            return y
        }
    }
}
