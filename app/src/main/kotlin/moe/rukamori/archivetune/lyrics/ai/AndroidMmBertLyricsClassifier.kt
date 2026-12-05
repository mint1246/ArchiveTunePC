/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.modelruntime.AndroidOnnxModelContract
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import moe.rukamori.archivetune.modelruntime.AndroidOnnxSession
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import kotlin.math.exp

data class LineClassificationScore(
    val text: String,
    val notLyrics: Double,
    val originalLyrics: Double,
    val altLyrics: Double,
    val label: Int,
)

data class BlockClassificationScore(
    val notLyrics: Double,
    val originalLyrics: Double,
    val altLyrics: Double,
    val label: Int,
    val lines: List<LineClassificationScore> = emptyList(),
)

fun interface LyricsBlockClassifier {
    suspend fun classify(inputs: List<String>): List<BlockClassificationScore>
}

/**
 * In-process Android mmBERT line/block lyrics classifier (`mmbert-lyrics-line-v4-nbits8.onnx` +
 * `mmbert-lyrics-v2.tokenizer.json`) running on ARM64 XNNPACK/MLAS CPU (avoiding Dawn WebGPU
 * Vulkan compositor contention and ~3.6x slower quantized GPU dispatch),
 * exact 1-to-1 Kotlin port of `stem-worker/src/lyrics_extract.rs`.
 */
class AndroidMmBertLyricsClassifier(
    private val modelStore: AndroidLyricsAiModelStore,
    private val runtime: AndroidOnnxRuntime,
    private val maxLength: Int = 256,
    private val batchSize: Int = 4,
) : LyricsBlockClassifier, AutoCloseable {
    private val mutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleEvictJob: Job? = null
    @Volatile private var session: AndroidOnnxSession? = null
    @Volatile private var tokenizer: AndroidGemmaBpeTokenizer? = null

    override suspend fun classify(inputs: List<String>): List<BlockClassificationScore> {
        if (inputs.isEmpty()) return emptyList()
        return mutex.withLock {
            idleEvictJob?.cancel()
            try {
                val (activeSession, activeTokenizer) = ensureLoaded()
                val env = OrtEnvironment.getEnvironment()
                // Tokenize all windows once and sort by token length so short windows aren't padded
                // to the longest window in a batch, then restore original order.
                val encodedIndexed =
                    withContext(Dispatchers.Default) {
                        withReducedComputePriority {
                            inputs.mapIndexed { idx, text -> idx to activeTokenizer.encode(text, maxLength) }
                        }
                    }
                val sorted = encodedIndexed.sortedBy { it.second.ids.size }
                val out = arrayOfNulls<BlockClassificationScore>(inputs.size)

                for (chunk in sorted.chunked(batchSize.coerceAtLeast(1))) {
                    currentCoroutineContext().ensureActive()
                    val chunkScores =
                        withContext(Dispatchers.Default) {
                            withReducedComputePriority {
                                val bsz = chunk.size
                                val seqLen = chunk.maxOfOrNull { it.second.ids.size } ?: 0
                                if (seqLen == 0) {
                                    return@withReducedComputePriority List(bsz) {
                                        BlockClassificationScore(1.0, 0.0, 0.0, 0)
                                    }
                                }

                                val ids = LongArray(bsz * seqLen) { activeTokenizer.padId.toLong() }
                                val mask = LongArray(bsz * seqLen)
                                for (b in 0 until bsz) {
                                    val seq = chunk[b].second.ids
                                    val base = b * seqLen
                                    for (t in seq.indices) {
                                        ids[base + t] = seq[t].toLong()
                                        mask[base + t] = 1L
                                    }
                                }

                                val shape = longArrayOf(bsz.toLong(), seqLen.toLong())
                                OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { idsTensor ->
                                    OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { maskTensor ->
                                        activeSession.run(
                                            mapOf(
                                                "input_ids" to idsTensor,
                                                "attention_mask" to maskTensor,
                                            ),
                                        ).use { output ->
                                            val outTensor = output.get("logits").orElseThrow() as OnnxTensor
                                            val outShape = outTensor.info.shape
                                            val fb = outTensor.floatBuffer
                                            val totalElems = fb.remaining()
                                            val logits = FloatArray(totalElems)
                                            fb.get(logits)

                                            when {
                                                outShape.size == 2 && outShape[0].toInt() == bsz && outShape[1].toInt() == NUM_LABELS -> {
                                                    List(bsz) { b ->
                                                        val base = b * NUM_LABELS
                                                        val probs = softmax3(logits[base], logits[base + 1], logits[base + 2])
                                                        BlockClassificationScore(
                                                            notLyrics = probs[0].toDouble(),
                                                            originalLyrics = probs[1].toDouble(),
                                                            altLyrics = probs[2].toDouble(),
                                                            label = argmax3(probs),
                                                        )
                                                    }
                                                }
                                                outShape.size == 3 &&
                                                    outShape[0].toInt() == bsz &&
                                                    outShape[1].toInt() == seqLen &&
                                                    outShape[2].toInt() == NUM_LABELS -> {
                                                    List(bsz) { b ->
                                                        val (origIdx, enc) = chunk[b]
                                                        val rowStart = b * seqLen * NUM_LABELS
                                                        val rowLogits = logits.copyOfRange(rowStart, rowStart + seqLen * NUM_LABELS)
                                                        val tokMask = IntArray(seqLen) { t -> if (t < enc.ids.size) 1 else 0 }
                                                        poolLineTokenLogits(
                                                            text = inputs[origIdx],
                                                            startByteOffsets = enc.startByteOffsets,
                                                            endByteOffsets = enc.endByteOffsets,
                                                            attentionMask = tokMask,
                                                            tokenLogits = rowLogits,
                                                        )
                                                    }
                                                }
                                                else -> error("Unexpected mmBERT logits shape: ${outShape.contentToString()}")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    for (b in chunk.indices) {
                        out[chunk[b].first] = chunkScores[b]
                    }
                }
                List(inputs.size) { i -> out[i] ?: BlockClassificationScore(1.0, 0.0, 0.0, 0) }
            } finally {
                scheduleIdleEviction()
            }
        }
    }

    private suspend fun ensureLoaded(): Pair<AndroidOnnxSession, AndroidGemmaBpeTokenizer> {
        val existingSession = session
        val existingTokenizer = tokenizer
        if (existingSession != null && existingTokenizer != null) {
            return existingSession to existingTokenizer
        }
        val bundle = modelStore.ensureBundle(AndroidLyricsAiModels.LYRICS_EXTRACTOR)
        currentCoroutineContext().ensureActive()
        val loadedTok = existingTokenizer ?: withContext(Dispatchers.IO) {
            withReducedComputePriority {
                AndroidGemmaBpeTokenizer.fromFile(bundle.asset("tokenizer"))
            }
        }.also { tokenizer = it }
        currentCoroutineContext().ensureActive()
        val loadedSession = existingSession ?: withContext(Dispatchers.Default) {
            withReducedComputePriority {
                runtime.createQuantizedCpuSession(
                    model = bundle.model,
                    contract =
                        AndroidOnnxModelContract(
                            expectedInputs = setOf("input_ids", "attention_mask"),
                            expectedOutputs = setOf("logits"),
                        ),
                    maxThreads = 4,
                )
            }
        }.also { session = it }
        return loadedSession to loadedTok
    }

    private fun scheduleIdleEviction() {
        idleEvictJob?.cancel()
        idleEvictJob =
            idleScope.launch {
                delay(IDLE_EVICT_DELAY_MS)
                mutex.withLock {
                    runCatching { session?.close() }
                    session = null
                    tokenizer = null
                }
            }
    }

    override fun close() {
        idleEvictJob?.cancel()
        idleEvictJob = null
        runCatching { session?.close() }
        session = null
        tokenizer = null
    }

    companion object {
        private const val NUM_LABELS = 3
        private const val BLOCK_MARKER = "Block:\n"
        private const val IDLE_EVICT_DELAY_MS = 90_000L

        internal inline fun <T> withReducedComputePriority(block: () -> T): T {
            val prev = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
            if (prev != null && prev < Process.THREAD_PRIORITY_DEFAULT + 4) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 4) }
            }
            return try {
                block()
            } finally {
                if (prev != null) {
                    runCatching { Process.setThreadPriority(prev) }
                }
            }
        }

        internal fun softmax3(a: Float, b: Float, c: Float): FloatArray {
            val m = maxOf(a, b, c)
            val ea = exp((a - m).toDouble()).toFloat()
            val eb = exp((b - m).toDouble()).toFloat()
            val ec = exp((c - m).toDouble()).toFloat()
            val sum = (ea + eb + ec).coerceAtLeast(1e-12f)
            return floatArrayOf(ea / sum, eb / sum, ec / sum)
        }

        internal fun argmax3(p: FloatArray): Int =
            when {
                p[1] >= p[0] && p[1] >= p[2] -> 1
                p[2] >= p[0] && p[2] >= p[1] -> 2
                else -> 0
            }

        /**
         * Pools per-token logits `[seq_len, 3]` over every non-empty line following `Block:\n`
         * using UTF-8 byte offsets, matching `stem-worker/src/lyrics_extract.rs`.
         */
        internal fun poolLineTokenLogits(
            text: String,
            startByteOffsets: IntArray,
            endByteOffsets: IntArray,
            attentionMask: IntArray,
            tokenLogits: FloatArray,
        ): BlockClassificationScore {
            val markerCharIdx = text.indexOf(BLOCK_MARKER)
            val bodyStartChar = if (markerCharIdx >= 0) markerCharIdx + BLOCK_MARKER.length else 0
            val bodyStartByte = text.substring(0, bodyStartChar).toByteArray(StandardCharsets.UTF_8).size
            val body = text.substring(bodyStartChar)

            data class LineSpan(val startByte: Int, val endByte: Int, val text: String)
            val lineSpans = mutableListOf<LineSpan>()
            var cursorByte = bodyStartByte
            for (rawLine in body.split('\n')) {
                val rawBytes = rawLine.toByteArray(StandardCharsets.UTF_8).size
                val trimmed = rawLine.trim()
                if (trimmed.isNotEmpty()) {
                    val trimmedStartStr = rawLine.trimStart()
                    val leadChars = rawLine.length - trimmedStartStr.length
                    val leadBytes = rawLine.substring(0, leadChars).toByteArray(StandardCharsets.UTF_8).size
                    val trimmedBytes = trimmed.toByteArray(StandardCharsets.UTF_8).size
                    val start = cursorByte + leadBytes
                    lineSpans += LineSpan(start, start + trimmedBytes, trimmed)
                }
                cursorByte += rawBytes + 1 // +1 for '\n'
            }

            val lineResults = ArrayList<LineClassificationScore>(lineSpans.size)
            val origProbs = mutableListOf<Float>()
            val altProbs = mutableListOf<Float>()
            val notProbs = mutableListOf<Float>()

            val tokCount = minOf(startByteOffsets.size, endByteOffsets.size, attentionMask.size)
            for (span in lineSpans) {
                var s0 = 0f
                var s1 = 0f
                var s2 = 0f
                var count = 0
                for (t in 0 until tokCount) {
                    if (attentionMask[t] == 0) break
                    val o0 = startByteOffsets[t]
                    val o1 = endByteOffsets[t]
                    if (o1 <= o0) continue
                    if (o1 <= span.startByte) continue
                    if (o0 >= span.endByte) break
                    val base = t * NUM_LABELS
                    if (base + 2 < tokenLogits.size) {
                        s0 += tokenLogits[base]
                        s1 += tokenLogits[base + 1]
                        s2 += tokenLogits[base + 2]
                        count++
                    }
                }
                val probs = if (count > 0) {
                    val inv = 1f / count.toFloat()
                    softmax3(s0 * inv, s1 * inv, s2 * inv)
                } else {
                    floatArrayOf(1f, 0f, 0f)
                }
                val label = argmax3(probs)
                when (label) {
                    1 -> origProbs += probs[1]
                    2 -> altProbs += probs[2]
                    else -> notProbs += probs[0]
                }
                lineResults += LineClassificationScore(
                    text = span.text,
                    notLyrics = probs[0].toDouble(),
                    originalLyrics = probs[1].toDouble(),
                    altLyrics = probs[2].toDouble(),
                    label = label,
                )
            }

            return when {
                origProbs.isNotEmpty() -> {
                    val meanOrig = origProbs.sum() / origProbs.size.toFloat()
                    BlockClassificationScore(
                        notLyrics = (1f - meanOrig).coerceAtLeast(0f).toDouble(),
                        originalLyrics = meanOrig.toDouble(),
                        altLyrics = 0.0,
                        label = 1,
                        lines = lineResults,
                    )
                }
                altProbs.isNotEmpty() -> {
                    val meanAlt = altProbs.sum() / altProbs.size.toFloat()
                    BlockClassificationScore(
                        notLyrics = (1f - meanAlt).coerceAtLeast(0f).toDouble(),
                        originalLyrics = 0.0,
                        altLyrics = meanAlt.toDouble(),
                        label = 2,
                        lines = lineResults,
                    )
                }
                else -> {
                    val meanNot = if (notProbs.isEmpty()) 1f else notProbs.sum() / notProbs.size.toFloat()
                    BlockClassificationScore(
                        notLyrics = meanNot.toDouble(),
                        originalLyrics = 0.0,
                        altLyrics = 0.0,
                        label = 0,
                        lines = lineResults,
                    )
                }
            }
        }
    }
}
