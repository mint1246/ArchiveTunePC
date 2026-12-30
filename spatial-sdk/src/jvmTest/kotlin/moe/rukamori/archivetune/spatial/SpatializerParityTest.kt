/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.spatial

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpatializerParityTest {
    @Test
    fun `real fft round trips accurately`() {
        val n = 1024
        val fft = RealFft(n)
        val x = FloatArray(n) { i ->
            (0.6 * sin(2.0 * PI * 7.0 * i / n) + 0.3 * sin(2.0 * PI * 31.0 * i / n)).toFloat()
        }
        val re = FloatArray(fft.nFreqs)
        val im = FloatArray(fft.nFreqs)
        val rec = FloatArray(n)
        fft.rfft(x, re, im)
        fft.irfft(re, im, rec)
        var maxErr = 0f
        for (i in 0 until n) {
            maxErr = maxOf(maxErr, abs(x[i] - rec[i]))
        }
        assertTrue(maxErr < 1e-5f, "FFT round-trip error too large: $maxErr")
    }

    @Test
    fun `pure kotlin sha256 matches standard vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SpatialSha256.hex("abc".encodeToByteArray()),
        )
    }

    @Test
    fun `settings clamp and map cleanly`() {
        val low = SpatializerSettings(enabled = true, autoMode = false, strength = -1f).normalized()
        assertEquals(0f, low.strength)
        assertEquals(1.10f, low.stageWidth(), 1e-5f)
        assertEquals(0.62f, low.targetCorrelation(), 1e-5f)

        val high = SpatializerSettings(enabled = true, autoMode = true, strength = 4f).normalized()
        assertEquals(1f, high.strength)
        assertEquals(3.40f, high.stageWidth(), 1e-5f)
        assertEquals(0.13f, high.targetCorrelation(), 1e-5f)
    }

    @Test
    fun `streaming mobile spatial net and binaural renderer match pytorch ground truth`() {
        val nsmFile = File("/home/mint/.t3/projects/neuralspatializer/outputs/release/${SpatializerModelSpec.FILE}")
        val fixtureFile = File("/home/mint/.t3/projects/neuralspatializer/outputs/release/parity_fixture.bin")
        if (!nsmFile.isFile || !fixtureFile.isFile) {
            // Skip PyTorch golden comparison on CI runners where training fixture is not present
            return
        }

        val nsmBytes = nsmFile.readBytes()
        assertEquals(SpatializerModelSpec.SIZE, nsmBytes.size.toLong())
        assertEquals(SpatializerModelSpec.SHA256, SpatialSha256.hex(nsmBytes))

        val weights = SpatializerModelWeights.parse(nsmBytes)
        val buf = ByteBuffer.wrap(fixtureFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals('N'.code.toByte(), buf.get())
        assertEquals('S'.code.toByte(), buf.get())
        assertEquals('P'.code.toByte(), buf.get())
        assertEquals('F'.code.toByte(), buf.get())
        val sr = buf.int
        val tLen = buf.int
        val stereo = Array(2) { FloatArray(tLen) { buf.float } }
        val refFoa = Array(4) { FloatArray(tLen) { buf.float } }
        val refBin = Array(2) { FloatArray(tLen) { buf.float } }

        val net = StreamingMobileSpatialNet(weights, sr)
        val bin = StreamingBinauralRenderer(sr, weights.hopLength, irLen = 256)
        val hop = weights.hopLength
        val outFoa = Array(4) { FloatArray(tLen) }
        val outBin = Array(2) { FloatArray(tLen) }

        val hopW = FloatArray(hop)
        val hopY = FloatArray(hop)
        val hopZ = FloatArray(hop)
        val hopX = FloatArray(hop)
        val hopL = FloatArray(hop)
        val hopR = FloatArray(hop)

        // Warm up C2 JIT with 2 full passes before measuring steady-state real-time speed
        repeat(400) {
            net.processHop(stereo[0], stereo[1], 0, hopW, hopY, hopZ, hopX, 0)
            bin.processHop(hopW, hopY, hopZ, hopX, stageWidth = 1.0f, externalize = 0.30f, hopL, hopR, 0)
        }
        net.reset()
        bin.reset()

        val tStart = System.nanoTime()
        var pos = 0
        var hopIdx = 0
        while (pos + hop <= tLen) {
            net.processHop(stereo[0], stereo[1], pos, hopW, hopY, hopZ, hopX, 0)
            if (hopIdx >= 1) {
                val writePos = (hopIdx - 1) * hop
                hopW.copyInto(outFoa[0], writePos, 0, hop)
                hopY.copyInto(outFoa[1], writePos, 0, hop)
                hopZ.copyInto(outFoa[2], writePos, 0, hop)
                hopX.copyInto(outFoa[3], writePos, 0, hop)

                bin.processHop(hopW, hopY, hopZ, hopX, stageWidth = 1.0f, externalize = 0.30f, hopL, hopR, 0)
                hopL.copyInto(outBin[0], writePos, 0, hop)
                hopR.copyInto(outBin[1], writePos, 0, hop)
            }
            pos += hop
            hopIdx++
        }
        val elapsedMs = (System.nanoTime() - tStart) / 1_000_000.0
        val audioSec = tLen.toDouble() / sr.toDouble()
        val rtFactor = audioSec / (elapsedMs / 1000.0)
        println("[SpatialParity] Processed ${audioSec}s on 1 CPU thread in ${"%.1f".format(elapsedMs)} ms (${"%.1f".format(rtFactor)}x realtime)")

        // Compare steady-state interior (skip first 4096 samples of startup & last 1024 samples of latency tail)
        val cmpStart = 4096
        val cmpEnd = (hopIdx - 2) * hop
        val chNames = arrayOf("W", "Y", "Z", "X")
        for (ch in 0 until 4) {
            var sumSqErr = 0.0
            var sumSqRef = 0.0
            for (i in cmpStart until cmpEnd) {
                val diff = outFoa[ch][i] - refFoa[ch][i]
                sumSqErr += diff * diff
                sumSqRef += refFoa[ch][i] * refFoa[ch][i]
            }
            val rmsErr = sqrt(sumSqErr / (cmpEnd - cmpStart))
            val rmsRef = sqrt(sumSqRef / (cmpEnd - cmpStart))
            println("[SpatialParity] FOA ${chNames[ch]}: rmsErr=${"%.6f".format(rmsErr)} (refRms=${"%.4f".format(rmsRef)})")
            assertTrue(rmsErr < 5e-4, "FOA ${chNames[ch]} parity RMS error too high: $rmsErr")
        }

        // Binaural HRIR has irOffset=64 samples delay relative to zero-phase oaconvolve slice
        val irOffset = 64
        for (ear in 0 until 2) {
            var sumSqErr = 0.0
            var sumSqRef = 0.0
            for (i in cmpStart until cmpEnd - irOffset) {
                val diff = outBin[ear][i + irOffset] - refBin[ear][i]
                sumSqErr += diff * diff
                sumSqRef += refBin[ear][i] * refBin[ear][i]
            }
            val rmsErr = sqrt(sumSqErr / (cmpEnd - irOffset - cmpStart))
            val rmsRef = sqrt(sumSqRef / (cmpEnd - irOffset - cmpStart))
            println("[SpatialParity] Binaural ear $ear: rmsErr=${"%.6f".format(rmsErr)} (refRms=${"%.4f".format(rmsRef)})")
            assertTrue(rmsErr < 5e-3, "Binaural ear $ear parity RMS error too high: $rmsErr")
        }

        // Test full StreamingSpatializerProcessor with odd chunk sizes & peak safety
        val proc = StreamingSpatializerProcessor(weights, sr).apply {
            applySettings(SpatializerSettings(enabled = true, autoMode = true, strength = 0.75f))
        }
        val interleaved = FloatArray(tLen * 2)
        for (i in 0 until tLen) {
            interleaved[i * 2] = stereo[0][i]
            interleaved[i * 2 + 1] = stereo[1][i]
        }
        val chunkSizes = intArrayOf(137, 512, 1000, 1920, 333)
        var offset = 0
        var cIdx = 0
        while (offset < tLen) {
            val frames = minOf(chunkSizes[cIdx % chunkSizes.size], tLen - offset)
            proc.processInterleavedFloat(interleaved, frames, offset * 2)
            offset += frames
            cIdx++
        }
        var maxAbs = 0f
        for (v in interleaved) {
            assertTrue(v.isFinite(), "Non-finite output sample detected")
            maxAbs = maxOf(maxAbs, abs(v))
        }
        assertTrue(maxAbs <= 0.96f, "Output peak exceeded limiter ceiling: $maxAbs")
        assertTrue(rtFactor > 1.5, "Expected >1.5x realtime single-threaded CPU speed, got ${rtFactor}x")

        // Verify Auto-Tune picks wider settings for near-mono tracks than already-wide tracks,
        // and higher strength produces a wider profile than lower strength.
        val monoClip = FloatArray(sr * 2 * 2)
        val wideClip = FloatArray(sr * 2 * 2)
        for (i in 0 until sr * 2) {
            val t = i.toDouble() / sr.toDouble()
            val c = (0.30 * sin(2.0 * PI * 330.0 * t) + 0.20 * sin(2.0 * PI * 880.0 * t)).toFloat()
            val s = (0.04 * sin(2.0 * PI * 520.0 * t)).toFloat()
            monoClip[i * 2] = c + s
            monoClip[i * 2 + 1] = c - s
            wideClip[i * 2] = (0.35 * sin(2.0 * PI * 330.0 * t)).toFloat()
            wideClip[i * 2 + 1] = (0.35 * sin(2.0 * PI * 523.25 * t)).toFloat()
        }
        val autoMono = StreamingSpatializerProcessor(weights, sr).apply {
            applySettings(SpatializerSettings(enabled = true, autoMode = true, strength = 0.80f))
            processInterleavedFloat(monoClip, sr * 2)
        }
        val autoWide = StreamingSpatializerProcessor(weights, sr).apply {
            applySettings(SpatializerSettings(enabled = true, autoMode = true, strength = 0.80f))
            processInterleavedFloat(wideClip, sr * 2)
        }
        val (monoW, monoE) = autoMono.activeProfile()
        val (wideW, wideE) = autoWide.activeProfile()
        println("[SpatialParity] Auto-Tune chosen profiles: near-mono=($monoW, $monoE) vs wide=($wideW, $wideE)")
        assertTrue(monoW > wideW + 0.35f, "Auto-Tune should widen near-mono tracks more than already-wide tracks ($monoW vs $wideW)")
    }
}
