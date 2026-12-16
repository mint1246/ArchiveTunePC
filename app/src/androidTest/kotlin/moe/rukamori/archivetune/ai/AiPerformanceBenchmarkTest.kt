package moe.rukamori.archivetune.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import moe.rukamori.archivetune.chords.AndroidChordCqtPlan
import moe.rukamori.archivetune.chords.AndroidChordModelSpec
import moe.rukamori.archivetune.chords.AndroidChordOctavePlan
import moe.rukamori.archivetune.chords.computeAndroidChordCqt
import moe.rukamori.archivetune.chords.smoothAndroidChordArgmax
import moe.rukamori.archivetune.lyrics.ai.AndroidCtcDualVocalAligner
import moe.rukamori.archivetune.lyrics.ai.AndroidZipaFbank
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import moe.rukamori.archivetune.sdk.audio.BeatTracker
import moe.rukamori.archivetune.sdk.stems.DemucsContract
import moe.rukamori.archivetune.sdk.stems.DemucsDsp
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiPerformanceBenchmarkTest {
    private val tag = "AiBench"

    @Test
    fun benchmarkAllPipelinesAndInspectDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val cores = Runtime.getRuntime().availableProcessors()
        val env = OrtEnvironment.getEnvironment()
        val providers = OrtEnvironment.getAvailableProviders().map { it.name }.sorted()
        Log.i(tag, "DEVICE=${Build.MODEL} ABI=${Build.SUPPORTED_ABIS.firstOrNull()} CORES=$cores ORT=${env.version} PROVIDERS=$providers")

        val modelsDir = File(ctx.noBackupFilesDir, "models")
        val modelFiles =
            if (modelsDir.isDirectory) {
                modelsDir.walkTopDown().filter { it.isFile }.toList()
            } else {
                emptyList()
            }
        Log.i(tag, "MODELS_DIR=${modelsDir.absolutePath} files=${modelFiles.size}")
        modelFiles.forEach { f ->
            Log.i(tag, "MODEL_FILE: ${f.relativeTo(modelsDir).path} (${f.length() / 1024} KB)")
        }

        // 1. DemucsDsp STFT + reconstruct (5 chunks = 5s audio)
        val dsp = DemucsDsp()
        val mix = Array(DemucsContract.CHANNELS) { ch ->
            FloatArray(DemucsContract.SEGMENT) { i ->
                sin(2.0 * PI * (440.0 + ch * 110.0) * i / DemucsContract.SAMPLE_RATE).toFloat() * 0.5f
            }
        }
        val fakeFreq = FloatArray(DemucsContract.FREQ_OUTPUT_SIZE) { i -> ((i % 97) - 48) * 0.01f }
        val fakeTime = FloatArray(DemucsContract.TIME_OUTPUT_SIZE) { i -> ((i % 53) - 26) * 0.005f }
        dsp.stftMagnitude(mix)
        dsp.reconstruct(fakeFreq, fakeTime)
        val demucsStftStart = System.nanoTime()
        repeat(5) { dsp.stftMagnitude(mix) }
        val demucsStftMs = (System.nanoTime() - demucsStftStart) / 1_000_000L
        val demucsRecStart = System.nanoTime()
        repeat(5) { dsp.reconstruct(fakeFreq, fakeTime) }
        val demucsRecMs = (System.nanoTime() - demucsRecStart) / 1_000_000L
        Log.i(tag, "BENCH_DEMUCS_DSP_5CHUNKS: stft=${demucsStftMs}ms reconstruct=${demucsRecMs}ms total=${demucsStftMs + demucsRecMs}ms (est 233 chunks=${(demucsStftMs + demucsRecMs) * 233 / 5}ms)")

        // 2. ChordMini CQT + smoothArgmax (30s @ 22050Hz)
        val chordAudio = FloatArray(AndroidChordModelSpec.SAMPLE_RATE * 30) { i ->
            sin(2.0 * PI * 261.63 * i / AndroidChordModelSpec.SAMPLE_RATE).toFloat() * 0.5f
        }
        val syntheticPlan = buildSyntheticChordPlan()
        computeAndroidChordCqt(chordAudio.copyOf(AndroidChordModelSpec.SAMPLE_RATE * 2), syntheticPlan)
        val cqtStart = System.nanoTime()
        val cqtFeatures = computeAndroidChordCqt(chordAudio, syntheticPlan)
        val cqtMs = (System.nanoTime() - cqtStart) / 1_000_000L
        val frameCount = cqtFeatures.size / AndroidChordModelSpec.INPUT_BINS
        val windowCount = (frameCount + AndroidChordModelSpec.SEQUENCE_LENGTH - 1) / AndroidChordModelSpec.SEQUENCE_LENGTH
        val fakeLogits = FloatArray(windowCount * AndroidChordModelSpec.SEQUENCE_LENGTH * AndroidChordModelSpec.OUTPUT_CLASSES) { i ->
            ((i % 29) - 14) * 0.1f
        }
        val smoothStart = System.nanoTime()
        val preds = smoothAndroidChordArgmax(fakeLogits, frameCount, windowCount)
        val smoothMs = (System.nanoTime() - smoothStart) / 1_000_000L
        assertTrue(preds.size == frameCount)
        Log.i(tag, "BENCH_CHORD_DSP_30S: cqt=${cqtMs}ms smooth=${smoothMs}ms total=${cqtMs + smoothMs}ms frames=$frameCount")

        // 3. ZIPA Fbank + CTC Viterbi (60s @ 16kHz, 300 tokens)
        val zipaAudio = FloatArray(AndroidZipaFbank.TARGET_SAMPLE_RATE * 60) { i ->
            sin(2.0 * PI * 300.0 * i / AndroidZipaFbank.TARGET_SAMPLE_RATE).toFloat() * 0.4f
        }
        val fbank = runBlocking {
            AndroidZipaFbank.computeKaldiFbankParallel(zipaAudio.copyOf(16000 * 3), workers = 3)
            val fbStart = System.nanoTime()
            val out = AndroidZipaFbank.computeKaldiFbankParallel(zipaAudio, workers = AndroidOnnxRuntime.optimalComputeThreads(5))
            val fbMs = (System.nanoTime() - fbStart) / 1_000_000L
            Log.i(tag, "BENCH_ZIPA_FBANK_60S: fbank=${fbMs}ms frames=${out.size / AndroidZipaFbank.NUM_BINS}")
            out
        }
        val vitFrames = 3000
        val vitVocab = 128
        val vitTokens = IntArray(300) { (it % 40) + 4 }
        val vitLogProbs = FloatArray(vitFrames * vitVocab) { -3.5f }
        val vitPenalties = FloatArray(vitTokens.size + 1)
        AndroidCtcDualVocalAligner.ctcViterbiAlign(vitLogProbs, 0, 400, vitVocab, vitTokens, 0, 50, vitPenalties)
        val vitStart = System.nanoTime()
        repeat(3) {
            AndroidCtcDualVocalAligner.ctcViterbiAlign(vitLogProbs, 0, vitFrames, vitVocab, vitTokens, 0, vitTokens.size, vitPenalties)
        }
        val vitMs = (System.nanoTime() - vitStart) / 1_000_000L
        Log.i(tag, "BENCH_ZIPA_VITERBI_3X: total=${vitMs}ms perPass=${vitMs / 3}ms")

        // 4. BeatTracker (60s @ 11025Hz)
        val beatAudio = FloatArray(BeatTracker.SAMPLE_RATE * 60) { i ->
            val env = if ((i % (BeatTracker.SAMPLE_RATE / 2)) < 400) 1.0 else 0.1
            (sin(2.0 * PI * 110.0 * i / BeatTracker.SAMPLE_RATE) * env).toFloat()
        }
        BeatTracker.analyze(beatAudio.copyOf(BeatTracker.SAMPLE_RATE * 10))
        val beatStart = System.nanoTime()
        val beatRes = BeatTracker.analyze(beatAudio)
        val beatMs = (System.nanoTime() - beatStart) / 1_000_000L
        Log.i(tag, "BENCH_BEAT_60S: total=${beatMs}ms bpm=${beatRes?.bpm}")

        // 5. Real ONNX models if cached on device
        val runtime = AndroidOnnxRuntime(ctx)
        val onnxFiles = modelFiles.filter { it.extension.equals("onnx", ignoreCase = true) }
        for (modelFile in onnxFiles) {
            Log.i(tag, "ONNX_FOUND: ${modelFile.name} (${modelFile.length() / (1024 * 1024)} MB)")
            if (modelFile.name.contains("chord", ignoreCase = true)) {
                val s = runtime.createAcceleratedSession(modelFile)
                val dummy = FloatArray(AndroidChordModelSpec.SEQUENCE_LENGTH * AndroidChordModelSpec.INPUT_BINS)
                val shape = longArrayOf(1L, AndroidChordModelSpec.SEQUENCE_LENGTH.toLong(), AndroidChordModelSpec.INPUT_BINS.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(dummy), shape).use { t ->
                    s.run(mapOf("features" to t)).close()
                    val t0 = System.nanoTime()
                    repeat(5) { s.run(mapOf("features" to t)).close() }
                    val ms = (System.nanoTime() - t0) / 1_000_000L
                    Log.i(tag, "BENCH_ONNX_CHORD_5WIN: ${ms}ms provider=${s.diagnostics.selectedProvider} create=${s.diagnostics.sessionCreateMs}ms")
                }
                s.close()
            } else if (modelFile.name.contains("demucs", ignoreCase = true) || modelFile.name.contains("htdemucs", ignoreCase = true)) {
                val s = runtime.createAcceleratedSession(modelFile)
                val mag = FloatArray(4 * DemucsContract.FREQ_BINS * DemucsContract.FRAMES)
                val mixIn = FloatArray(2 * DemucsContract.SEGMENT)
                OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), DemucsContract.MAG_SHAPE).use { tMag ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(mixIn), DemucsContract.MIX_SHAPE).use { tMix ->
                        s.run(mapOf("mag" to tMag, "mix" to tMix)).close()
                        val t0 = System.nanoTime()
                        repeat(3) { s.run(mapOf("mag" to tMag, "mix" to tMix)).close() }
                        val ms = (System.nanoTime() - t0) / 1_000_000L
                        Log.i(tag, "BENCH_ONNX_DEMUCS_3CHUNKS: ${ms}ms provider=${s.diagnostics.selectedProvider} create=${s.diagnostics.sessionCreateMs}ms")
                    }
                }
                s.close()
            }
        }
        // 6. Real cached models through production AndroidOnnxRuntime (tests opt-graph cache + big cores + batching)
        val zipaFile = File(modelsDir, "zipa-dual-v3-nbits8.onnx")
        if (zipaFile.isFile) {
            // Cold (writes opt cache)
            val s1 = runtime.createQuantizedCpuSession(zipaFile)
            val c1 = s1.diagnostics.sessionCreateMs
            val xData = FloatArray(4 * 1000 * 80) { 0.1f }
            val xLens = LongArray(4) { 1000L }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(xData), longArrayOf(4L, 1000L, 80L)).use { tx ->
                OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(xLens), longArrayOf(4L)).use { tl ->
                    s1.run(mapOf("x" to tx, "x_lens" to tl)).close()
                    val t0 = System.nanoTime()
                    repeat(2) { s1.run(mapOf("x" to tx, "x_lens" to tl)).close() }
                    Log.i(tag, "BENCH_ONNX_ZIPA_8WIN: run=${(System.nanoTime() - t0) / 1_000_000L}ms createCold=${c1}ms")
                }
            }
            s1.close()
            // Warm (loads opt cache!)
            val s2 = runtime.createQuantizedCpuSession(zipaFile)
            Log.i(tag, "BENCH_ONNX_ZIPA_WARM_CREATE: ${s2.diagnostics.sessionCreateMs}ms")
            s2.close()
        }
        val mmFile = File(modelsDir, "mmbert-lyrics-line-v4-nbits8.onnx")
        if (mmFile.isFile) {
            val s1 = runtime.createQuantizedCpuSession(mmFile)
            val c1 = s1.diagnostics.sessionCreateMs
            val ids = LongArray(4 * 128) { 10L }
            val mask = LongArray(4 * 128) { 1L }
            OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(ids), longArrayOf(4L, 128L)).use { ti ->
                OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(mask), longArrayOf(4L, 128L)).use { tm ->
                    s1.run(mapOf("input_ids" to ti, "attention_mask" to tm)).close()
                    val t0 = System.nanoTime()
                    repeat(2) { s1.run(mapOf("input_ids" to ti, "attention_mask" to tm)).close() }
                    Log.i(tag, "BENCH_ONNX_MMBERT_8BLK: run=${(System.nanoTime() - t0) / 1_000_000L}ms createCold=${c1}ms")
                }
            }
            s1.close()
            val s2 = runtime.createQuantizedCpuSession(mmFile)
            Log.i(tag, "BENCH_ONNX_MMBERT_WARM_CREATE: ${s2.diagnostics.sessionCreateMs}ms")
            s2.close()
        }
        val renFile = File(modelsDir, "renikud-onnx-v1.onnx")
        if (renFile.isFile) {
            val g2p = moe.rukamori.archivetune.lyrics.ai.AndroidRenikudG2p.load(renFile, runtime)
            val hebrewLine = "\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD \u05E9\u05D9\u05E8 \u05D9\u05E4\u05D4 \u05DE\u05D0\u05D5\u05D3 \u05D1\u05E2\u05D1\u05E8\u05D9\u05EA"
            val lines = List(40) { hebrewLine }
            val single = g2p.phonemize(hebrewLine)
            val t0 = System.nanoTime()
            val out = g2p.phonemizeBatch(lines)
            val ms = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("ReNikud batch mismatch: single=$single batch=${out[0]}", single == out[0] && single.isNotBlank())
            Log.i(tag, "BENCH_ONNX_RENIKUD_BATCH_40: ${ms}ms parity=OK sample=${out[0]}")
            g2p.close()
        }
        assertTrue(fbank.isNotEmpty())
    }

    private fun buildSyntheticChordPlan(): AndroidChordCqtPlan {
        val nBins = AndroidChordModelSpec.INPUT_BINS
        val coeffsPerBin = 24
        val rowOffsets = IntArray(nBins + 1) { it * coeffsPerBin }
        val fftBins = IntArray(nBins * coeffsPerBin) { idx -> (idx % 200) + 10 }
        val coefficients = FloatArray(nBins * coeffsPerBin * 2) { idx -> ((idx % 17) - 8) * 0.01f }
        val half = FloatArray(128) { idx -> if (idx == 0) 0.5f else 0.002f }
        val octaves = List(6) { idx ->
            AndroidChordOctavePlan(
                index = idx,
                hopLength = 2048 shr (idx + 1).coerceAtMost(6),
                fftSize = 512,
                binStart = idx * 24,
                binCount = 24,
            )
        }
        return AndroidChordCqtPlan(
            sampleRate = AndroidChordModelSpec.SAMPLE_RATE.toDouble(),
            hopLength = 2048,
            nBins = nBins,
            earlyDownsampleCount = 1,
            tapCount = 255,
            rowOffsets = rowOffsets,
            fftBins = fftBins,
            coefficients = coefficients,
            downsampleHalfCoefficients = half,
            octaves = octaves,
        )
    }
}
