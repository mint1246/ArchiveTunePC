/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * High-speed, zero-allocation real FFT / IFFT for power-of-2 sizes N >= 4.
 *
 * Uses the standard N/2-point complex-packed real FFT trick (2x fewer butterflies than a full
 * N-point complex FFT) with contiguous unit-stride per-stage twiddle tables and branch-free
 * forward/inverse loops for optimal JVM C2 / ART / LLVM ARM64 NEON vectorization.
 *
 * Matches PyTorch / NumPy `rfft` and `irfft` (unnormalized forward, 1/N inverse).
 */
internal class RealFft(val n: Int) {
    val nFreqs: Int = n / 2 + 1
    private val halfN: Int = n / 2
    private val quarterN: Int = n / 4
    private val logHalf: Int = halfN.countTrailingZeroBits()

    private val bitRev = IntArray(halfN)
    // Contiguous per-stage twiddle tables for the N/2-point complex FFT (total length = halfN - 1)
    private val stageCos = FloatArray(halfN)
    private val stageSin = FloatArray(halfN)
    // Unpack / pack twiddles W_N^k = cos(2*pi*k/N) - i*sin(2*pi*k/N) for k = 0..halfN/2
    private val unpackCos = FloatArray(quarterN + 1)
    private val unpackSin = FloatArray(quarterN + 1)

    private val workRe = FloatArray(halfN)
    private val workIm = FloatArray(halfN)

    init {
        require(n >= 4 && (n and (n - 1)) == 0) { "FFT size must be a power of 2 >= 4, got $n" }
        for (i in 0 until halfN) {
            var x = i
            var r = 0
            for (b in 0 until logHalf) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            bitRev[i] = r
        }
        var off = 0
        var half = 1
        while (half < halfN) {
            val step = -PI / half.toDouble()
            for (j in 0 until half) {
                val angle = step * j.toDouble()
                stageCos[off + j] = cos(angle).toFloat()
                stageSin[off + j] = sin(angle).toFloat()
            }
            off += half
            half = half shl 1
        }
        for (k in 0..quarterN) {
            val angle = 2.0 * PI * k.toDouble() / n.toDouble()
            unpackCos[k] = cos(angle).toFloat()
            unpackSin[k] = sin(angle).toFloat()
        }
    }

    /** Forward real FFT: timeIn[0..n-1] -> reOut[0..n/2], imOut[0..n/2]. */
    fun rfft(timeIn: FloatArray, reOut: FloatArray, imOut: FloatArray) {
        val re = workRe
        val im = workIm
        val br = bitRev
        val m = halfN
        // Pack even/odd real samples into complex length-N/2 array with bit reversal
        for (i in 0 until m) {
            val dst = br[i]
            val src = i shl 1
            re[dst] = timeIn[src]
            im[dst] = timeIn[src + 1]
        }
        fftForward(re, im)

        // Unpack Hermitian spectrum X[0..N/2] from Z[0..N/2-1]
        val z0r = re[0]
        val z0i = im[0]
        reOut[0] = z0r + z0i
        imOut[0] = 0f
        reOut[m] = z0r - z0i
        imOut[m] = 0f

        val uCos = unpackCos
        val uSin = unpackSin
        val q = quarterN
        for (k in 1 until q) {
            val mk = m - k
            val zkr = re[k]
            val zki = im[k]
            val zmkr = re[mk]
            val zmki = im[mk]

            val evenRe = 0.5f * (zkr + zmkr)
            val evenIm = 0.5f * (zki - zmki)
            val oddRe = 0.5f * (zki + zmki)
            val oddIm = 0.5f * (zmkr - zkr)

            val ck = uCos[k]
            val sk = uSin[k]
            val tRe = oddRe * ck + oddIm * sk
            val tIm = oddIm * ck - oddRe * sk

            reOut[k] = evenRe + tRe
            imOut[k] = evenIm + tIm
            reOut[mk] = evenRe - tRe
            imOut[mk] = tIm - evenIm
        }
        if (q > 0) {
            reOut[q] = re[q]
            imOut[q] = -im[q]
        }
    }

    /** Inverse real FFT: Hermitian spectrum reIn[0..n/2], imIn[0..n/2] -> timeOut[0..n-1]. */
    fun irfft(reIn: FloatArray, imIn: FloatArray, timeOut: FloatArray) {
        val re = workRe
        val im = workIm
        val br = bitRev
        val m = halfN
        val q = quarterN
        val uCos = unpackCos
        val uSin = unpackSin

        // Pack Hermitian X[0..N/2] back into complex Z[0..N/2-1] with bit reversal
        run {
            val d0 = br[0]
            val x0 = reIn[0]
            val xm = reIn[m]
            re[d0] = 0.5f * (x0 + xm)
            im[d0] = 0.5f * (x0 - xm)
        }
        for (k in 1 until q) {
            val mk = m - k
            val xkr = reIn[k]
            val xki = imIn[k]
            val xmkr = reIn[mk]
            val xmki = imIn[mk]

            val evenRe = 0.5f * (xkr + xmkr)
            val evenIm = 0.5f * (xki - xmki)
            val diffRe = 0.5f * (xkr - xmkr)
            val diffIm = 0.5f * (xki + xmki)

            val ck = uCos[k]
            val sk = uSin[k]
            // Multiply diff by +i * W_N^{-k} = (-sin + i*cos)
            val oddRe = diffRe * ck - diffIm * sk
            val oddIm = diffIm * ck + diffRe * sk

            val dk = br[k]
            val dmk = br[mk]
            re[dk] = evenRe - oddIm
            im[dk] = evenIm + oddRe
            re[dmk] = evenRe + oddIm
            im[dmk] = oddRe - evenIm
        }
        if (q > 0) {
            val dq = br[q]
            re[dq] = reIn[q]
            im[dq] = -imIn[q]
        }

        fftInverse(re, im)

        val invM = 1f / m.toFloat()
        for (i in 0 until m) {
            val dst = i shl 1
            timeOut[dst] = re[i] * invM
            timeOut[dst + 1] = im[i] * invM
        }
    }

    private fun fftForward(re: FloatArray, im: FloatArray) {
        val m = halfN
        val sCos = stageCos
        val sSin = stageSin
        var off = 0
        var half = 1
        while (half < m) {
            val size = half shl 1
            var i = 0
            while (i < m) {
                for (j in 0 until half) {
                    val wr = sCos[off + j]
                    val wi = sSin[off + j]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val r2 = re[idx2]
                    val i2 = im[idx2]
                    val tr = r2 * wr - i2 * wi
                    val ti = r2 * wi + i2 * wr
                    val r1 = re[idx1]
                    val i1 = im[idx1]
                    re[idx2] = r1 - tr
                    im[idx2] = i1 - ti
                    re[idx1] = r1 + tr
                    im[idx1] = i1 + ti
                }
                i += size
            }
            off += half
            half = size
        }
    }

    private fun fftInverse(re: FloatArray, im: FloatArray) {
        val m = halfN
        val sCos = stageCos
        val sSin = stageSin
        var off = 0
        var half = 1
        while (half < m) {
            val size = half shl 1
            var i = 0
            while (i < m) {
                for (j in 0 until half) {
                    val wr = sCos[off + j]
                    val wi = -sSin[off + j]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val r2 = re[idx2]
                    val i2 = im[idx2]
                    val tr = r2 * wr - i2 * wi
                    val ti = r2 * wi + i2 * wr
                    val r1 = re[idx1]
                    val i1 = im[idx1]
                    re[idx2] = r1 - tr
                    im[idx2] = i1 - ti
                    re[idx1] = r1 + tr
                    im[idx1] = i1 + ti
                }
                i += size
            }
            off += half
            half = size
        }
    }

    companion object {
        /** Periodic Hann window matching `torch.hann_window(n, periodic=True)`. */
        fun hannWindow(n: Int): FloatArray =
            FloatArray(n) { i ->
                (0.5 - 0.5 * cos(2.0 * PI * i.toDouble() / n.toDouble())).toFloat()
            }
    }
}
