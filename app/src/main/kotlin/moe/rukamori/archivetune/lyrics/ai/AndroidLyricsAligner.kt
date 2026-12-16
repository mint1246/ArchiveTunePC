/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.lyrics.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.content.getSystemService
import androidx.media3.common.MediaItem
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.betterlyrics.TTMLParser
import moe.rukamori.archivetune.constants.AudioQuality
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.di.DownloadCache
import moe.rukamori.archivetune.di.PlayerCache
import moe.rukamori.archivetune.lyrics.LyricsUtils
import moe.rukamori.archivetune.modelruntime.AndroidOnnxModelContract
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import moe.rukamori.archivetune.modelruntime.AndroidOnnxSession
import moe.rukamori.archivetune.utils.StreamClientUtils
import moe.rukamori.archivetune.utils.YTPlayerUtils
import moe.rukamori.archivetune.utils.retryWithoutPlaybackLoginContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AndroidLyricsAlignmentState {
    data object Idle : AndroidLyricsAlignmentState

    data class Aligning(
        val mediaId: String,
        val stage: String,
        val progress: Float = 0f,
    ) : AndroidLyricsAlignmentState

    data class Error(
        val mediaId: String,
        val message: String,
    ) : AndroidLyricsAlignmentState
}

/**
 * In-process Android dual-vocal forced aligner powered by ArchiveTune's Dawn WebGPU ONNX runtime:
 * - Decodes local or remote track audio to 16 kHz mono via MediaCodec
 * - Phonemizes Hebrew runs with `renikud-onnx-v1.onnx` and non-Hebrew words with [AndroidMultilingualG2p]
 * - Computes 80-bin Kaldi log-mel filterbanks and runs windowed `zipa-dual-v3-nbits8.onnx`
 * - Runs 3-pass dual-vocal CTC Viterbi alignment and emits Apple Music / BetterLyrics TTML
 */
@Singleton
class AndroidLyricsAligner
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @DownloadCache private val downloadCache: Cache,
        @PlayerCache private val playerCache: Cache,
        private val database: MusicDatabase,
    ) : AutoCloseable {
        private val appContext = context.applicationContext
        private val modelStore = AndroidLyricsAiModelStore(File(appContext.noBackupFilesDir, "models"))
        private val runtime = AndroidOnnxRuntime(appContext)
        private val audioHttp =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        private val alignMutex = Mutex()
        private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var idleEvictJob: Job? = null

        @Volatile private var zipaSession: AndroidOnnxSession? = null
        @Volatile private var renikudG2p: AndroidRenikudG2p? = null

        private val _state = MutableStateFlow<AndroidLyricsAlignmentState>(AndroidLyricsAlignmentState.Idle)
        val state: StateFlow<AndroidLyricsAlignmentState> = _state.asStateFlow()

        fun resetStateIfFor(mediaId: String) {
            val cur = _state.value
            if ((cur is AndroidLyricsAlignmentState.Aligning && cur.mediaId == mediaId) ||
                (cur is AndroidLyricsAlignmentState.Error && cur.mediaId == mediaId)
            ) {
                _state.value = AndroidLyricsAlignmentState.Idle
            }
        }

        suspend fun alignToTtml(
            mediaId: String,
            mediaItem: MediaItem?,
            rawLyrics: String,
            forceRecompute: Boolean = false,
        ): Result<String> =
            try {
                alignMutex.withLock {
                    idleEvictJob?.cancel()
                    try {
                    val totalStarted = System.nanoTime()
                    val plainLines = extractAlignableLines(rawLyrics)
                    if (plainLines.isEmpty()) {
                        throw IllegalStateException("No alignable lyric lines found")
                    }

                    if (!forceRecompute) {
                        withContext(Dispatchers.IO) { readCachedTtml(mediaId, plainLines) }?.let { cached ->
                            if (TTMLParser.parseDocument(cached).isSuccess) {
                                _state.value = AndroidLyricsAlignmentState.Idle
                                return@withLock Result.success(cached)
                            }
                        }
                    }

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Preparing alignment model…", 0.05f)
                    val zipaBundle =
                        modelStore.ensureBundle(AndroidLyricsAiModels.LYRICS_ALIGNER) { dl, total ->
                            val frac = if (total > 0L) (dl.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                            _state.value =
                                AndroidLyricsAlignmentState.Aligning(
                                    mediaId = mediaId,
                                    stage = "Downloading aligner model (${(frac * 100).toInt()}%)…",
                                    progress = 0.05f + frac * 0.25f,
                                )
                        }
                    currentCoroutineContext().ensureActive()

                    val needsHebrew = plainLines.any { line -> line.any(AndroidRenikudG2p::isHebrewChar) }
                    val renikudBundle =
                        if (needsHebrew) {
                            modelStore.ensureBundle(AndroidLyricsAiModels.HEBREW_G2P) { dl, total ->
                                val frac = if (total > 0L) (dl.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                _state.value =
                                    AndroidLyricsAlignmentState.Aligning(
                                        mediaId = mediaId,
                                        stage = "Downloading Hebrew G2P (${(frac * 100).toInt()}%)…",
                                        progress = 0.30f + frac * 0.05f,
                                    )
                            }
                        } else {
                            null
                        }
                    currentCoroutineContext().ensureActive()

                    val tokenToId = withContext(Dispatchers.IO) {
                        AndroidCtcDualVocalAligner.loadZipaTokens(zipaBundle.asset("tokens"))
                    }
                    check(tokenToId.isNotEmpty()) { "ZIPA tokens file is empty" }

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Loading ONNX model…", 0.36f)
                    val loadStarted = System.nanoTime()
                    val audioStarted = System.nanoTime()
                    val (activeZipa, activeRenikud, audio) =
                        coroutineScope {
                            val zipaDeferred = async(Dispatchers.Default) { ensureZipaSession(zipaBundle.model) }
                            val renikudDeferred =
                                async(Dispatchers.Default) {
                                    renikudBundle?.let { ensureRenikud(it.model) }
                                }
                            val audioDeferred = async(Dispatchers.IO) { decodeTrackAudio16kMono(mediaId, mediaItem) }
                            Triple(zipaDeferred.await(), renikudDeferred.await(), audioDeferred.await())
                        }
                    val loadMs = elapsedMs(loadStarted)
                    val audioMs = elapsedMs(audioStarted)
                    currentCoroutineContext().ensureActive()

                    val durationMs = ((audio.size.toLong() * 1_000L) / AndroidZipaFbank.TARGET_SAMPLE_RATE.toLong()).coerceAtLeast(1L)

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Phonemizing lyrics…", 0.52f)
                    val g2pStarted = System.nanoTime()
                    val (wordRecords, flatTokens) =
                        withContext(Dispatchers.Default) {
                            AndroidMmBertLyricsClassifier.withReducedComputePriority {
                                phonemizeLines(plainLines, activeRenikud, tokenToId)
                            }
                        }
                    val g2pMs = elapsedMs(g2pStarted)
                    check(flatTokens.isNotEmpty()) { "Phonemization produced no alignable IPA tokens" }
                    currentCoroutineContext().ensureActive()

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Extracting vocal features…", 0.58f)
                    val fbankStarted = System.nanoTime()
                    val coroutineCtx = currentCoroutineContext()
                    val fbankWorkers = AndroidOnnxRuntime.optimalComputeThreads(maxCap = 5)
                    val fbank =
                        withContext(Dispatchers.Default) {
                            AndroidMmBertLyricsClassifier.withReducedComputePriority {
                                AndroidZipaFbank.applyVocalHighpass100hzInPlace(audio)
                            }
                            AndroidZipaFbank.computeKaldiFbankParallel(audio, workers = fbankWorkers) { coroutineCtx.ensureActive() }
                        }
                    val fbankMs = elapsedMs(fbankStarted)
                    val totalFbankFrames = fbank.size / AndroidZipaFbank.NUM_BINS
                    check(totalFbankFrames >= 4) { "Audio is too short for alignment" }
                    currentCoroutineContext().ensureActive()

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Running acoustic alignment…", 0.65f)
                    val zipaStarted = System.nanoTime()
                    val zipaOut =
                        withContext(Dispatchers.Default) {
                            AndroidMmBertLyricsClassifier.withReducedComputePriority {
                                AndroidCtcDualVocalAligner.runZipaWindowed(activeZipa, fbank, totalFbankFrames) { winFrac ->
                                    _state.value =
                                        AndroidLyricsAlignmentState.Aligning(
                                            mediaId = mediaId,
                                            stage = "Aligning vocals (${(winFrac * 100).toInt()}%)…",
                                            progress = 0.65f + winFrac * 0.25f,
                                        )
                                }
                            }
                        }
                    val zipaMs = elapsedMs(zipaStarted)
                    check(zipaOut.totalOutFrames > 0 && zipaOut.vocabSize > 0) { "ZIPA produced empty acoustic output" }
                    currentCoroutineContext().ensureActive()

                    _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Solving dual-vocal timing…", 0.92f)
                    val viterbiStarted = System.nanoTime()
                    val frameMs = durationMs.toDouble() / zipaOut.totalOutFrames.toDouble()
                    val ttml =
                        withContext(Dispatchers.Default) {
                            AndroidMmBertLyricsClassifier.withReducedComputePriority {
                                val alignedLines =
                                    AndroidCtcDualVocalAligner.alignLinesWithDualVocal(
                                        lines = plainLines,
                                        wordRecords = wordRecords,
                                        flatTokens = flatTokens,
                                        logProbs = zipaOut.logProbs,
                                        logProbsBg = zipaOut.logProbsBg,
                                        totalOutFrames = zipaOut.totalOutFrames,
                                        vocabSize = zipaOut.vocabSize,
                                        frameMs = frameMs,
                                        durationMs = durationMs,
                                    )
                                AndroidCtcDualVocalAligner.formatAlignedLinesAsTtml(alignedLines, durationMs)
                            }
                        }
                    val parsedDoc = TTMLParser.parseDocument(ttml).getOrThrow()
                    val viterbiMs = elapsedMs(viterbiStarted)

                    withContext(Dispatchers.IO) { writeCachedTtml(mediaId, plainLines, ttml) }
                    val totalMs = elapsedMs(totalStarted)
                    Timber.tag(LOG_TAG).i(
                        "Forced alignment finished for %s (lines=%d, parsed=%d, timing=%s, tokens=%d, dualVocal=%s, provider=%s) " +
                            "timings: load=%dms audio=%dms g2p=%dms fbank=%dms zipa=%dms viterbi=%dms total=%dms",
                        mediaId,
                        plainLines.size,
                        parsedDoc.lines.size,
                        parsedDoc.timingMode,
                        flatTokens.size,
                        zipaOut.logProbsBg != null,
                        activeZipa.diagnostics.selectedProvider,
                        loadMs,
                        audioMs,
                        g2pMs,
                        fbankMs,
                        zipaMs,
                        viterbiMs,
                        totalMs,
                    )
                    _state.value = AndroidLyricsAlignmentState.Idle
                    Result.success(ttml)
                    } finally {
                        scheduleIdleEviction()
                    }
                }
            } catch (cancelled: CancellationException) {
                resetStateIfFor(mediaId)
                throw cancelled
            } catch (error: Throwable) {
                Timber.tag(LOG_TAG).w(error, "Forced alignment failed for %s", mediaId)
                val msg = error.message?.takeIf(String::isNotBlank) ?: "Forced alignment failed"
                _state.value = AndroidLyricsAlignmentState.Error(mediaId, msg)
                Result.failure(error)
            }

        private fun phonemizeLines(
            lines: List<String>,
            renikud: AndroidRenikudG2p?,
            tokenToId: Map<String, Int>,
        ): Pair<List<AlignWordRecord>, IntArray> {
            val wordRecords = ArrayList<AlignWordRecord>(lines.size * 6)
            val flatTokens = ArrayList<Int>(lines.size * 24)
            val splitLines = lines.map { AndroidCtcDualVocalAligner.splitDisplayWords(it) }
            val renikudCache = HashMap<String, String>(lines.size)
            if (renikud != null) {
                val uniqueRuns = LinkedHashSet<String>()
                for (words in splitLines) {
                    var i = 0
                    while (i < words.size) {
                        if (words[i].any(AndroidRenikudG2p::isHebrewChar)) {
                            val start = i
                            while (i < words.size && words[i].any(AndroidRenikudG2p::isHebrewChar)) i++
                            uniqueRuns += words.subList(start, i).joinToString(" ")
                        } else {
                            i++
                        }
                    }
                }
                if (uniqueRuns.isNotEmpty()) {
                    val runList = uniqueRuns.toList()
                    val ipas = runCatching { renikud.phonemizeBatch(runList) }.getOrNull()
                    if (ipas != null && ipas.size == runList.size) {
                        for (idx in runList.indices) renikudCache[runList[idx]] = ipas[idx]
                    }
                }
            }

            for (lineIdx in lines.indices) {
                val words = splitLines[lineIdx]
                val ipaWords = phonemizeLineMixed(words, renikud, renikudCache)
                for (wIdx in words.indices) {
                    val wordText = words[wIdx]
                    val ipa = ipaWords[wIdx]
                    val startTok = flatTokens.size
                    var ids = AndroidCtcDualVocalAligner.ipaToZipaTokenIds(ipa, tokenToId)
                    if (ids.isEmpty()) {
                        ids = AndroidCtcDualVocalAligner.ipaToZipaTokenIds(wordText.lowercase(), tokenToId)
                    }
                    for (id in ids) flatTokens.add(id)
                    val endTok = flatTokens.size
                    wordRecords.add(
                        AlignWordRecord(
                            lineIdx = lineIdx,
                            text = wordText,
                            startTok = startTok,
                            endTok = endTok,
                        ),
                    )
                }
            }
            return wordRecords to flatTokens.toIntArray()
        }

        private fun phonemizeLineMixed(
            words: List<String>,
            renikud: AndroidRenikudG2p?,
            renikudCache: MutableMap<String, String>,
        ): List<String> {
            val out = MutableList(words.size) { "" }
            var i = 0
            while (i < words.size) {
                if (words[i].any(AndroidRenikudG2p::isHebrewChar)) {
                    val start = i
                    while (i < words.size && words[i].any(AndroidRenikudG2p::isHebrewChar)) i++
                    val run = words.subList(start, i)
                    if (renikud != null) {
                        val joined = run.joinToString(" ")
                        val ipaRun =
                            renikudCache[joined] ?: runCatching { renikud.phonemize(joined) }.getOrNull()?.also {
                                renikudCache[joined] = it
                            }
                        val parts = ipaRun?.trim()?.split(WHITESPACE_REGEX)?.filter(String::isNotEmpty)
                        if (parts != null && parts.size == run.size) {
                            for (offset in parts.indices) out[start + offset] = parts[offset]
                        } else {
                            for (offset in run.indices) {
                                val w = run[offset]
                                out[start + offset] =
                                    renikudCache[w] ?: runCatching { renikud.phonemize(w) }.getOrDefault(w).also {
                                        renikudCache[w] = it
                                    }
                            }
                        }
                    } else {
                        for (offset in run.indices) out[start + offset] = run[offset]
                    }
                } else {
                    out[i] = AndroidMultilingualG2p.phonemizeWord(words[i])
                    i++
                }
            }
            return out
        }

        private fun ensureZipaSession(modelFile: File): AndroidOnnxSession {
            zipaSession?.let { return it }
            val created =
                runtime.createQuantizedCpuSession(
                    model = modelFile,
                    contract =
                        AndroidOnnxModelContract(
                            expectedInputs = setOf("x", "x_lens"),
                            expectedOutputs = setOf("log_probs", "log_probs_len"),
                        ),
                    maxThreads = 6,
                )
            zipaSession = created
            return created
        }

        private fun scheduleIdleEviction() {
            idleEvictJob?.cancel()
            idleEvictJob =
                idleScope.launch {
                    delay(IDLE_EVICT_DELAY_MS)
                    alignMutex.withLock {
                        runCatching { zipaSession?.close() }
                        runCatching { renikudG2p?.close() }
                        zipaSession = null
                        renikudG2p = null
                    }
                }
        }

        private fun ensureRenikud(modelFile: File): AndroidRenikudG2p {
            renikudG2p?.let { return it }
            val created = AndroidRenikudG2p.load(modelFile, runtime)
            renikudG2p = created
            return created
        }

        private suspend fun decodeTrackAudio16kMono(
            mediaId: String,
            mediaItem: MediaItem?,
        ): FloatArray {
            val localUri = mediaItem?.localConfiguration?.uri
            val localScheme = localUri?.scheme?.lowercase()
            if (localUri != null && (localScheme == "file" || localScheme == "content" || localScheme == "android.resource")) {
                _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Decoding local audio…", 0.46f)
                return decodeAudio16kMono(localUri, emptyMap())
            }

            val cacheKeys =
                linkedSetOf<String>().apply {
                    mediaItem?.localConfiguration?.customCacheKey?.takeIf(String::isNotBlank)?.let(::add)
                    mediaId.takeIf(String::isNotBlank)?.let(::add)
                    mediaItem?.mediaId?.takeIf(String::isNotBlank)?.let(::add)
                }

            for (cacheKey in cacheKeys) {
                val formatLength =
                    runCatching { database.format(cacheKey).first()?.contentLength?.takeIf { it > 0L } }.getOrNull()
                val cachedSource =
                    findCompleteCacheSource(downloadCache, cacheKey, formatLength, allowSpanFallback = true)
                        ?: findCompleteCacheSource(playerCache, cacheKey, formatLength, allowSpanFallback = false)
                if (cachedSource != null) {
                    val (cache, contentLength) = cachedSource
                    val spans = runCatching { cache.getCachedSpans(cacheKey).sortedBy { it.position } }.getOrDefault(emptyList())
                    val singleFile =
                        spans.singleOrNull()?.takeIf { span ->
                            span.position == 0L && span.length >= contentLength && span.file?.isFile == true
                        }?.file
                    if (singleFile != null) {
                        Timber.tag(LOG_TAG).i(
                            "Direct cached audio hit for %s (%s, %d bytes, 1 span)",
                            cacheKey,
                            if (cache === downloadCache) "downloadCache" else "playerCache",
                            contentLength,
                        )
                        _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Decoding downloaded audio…", 0.46f)
                        return decodeAudio16kMono(Uri.fromFile(singleFile), emptyMap())
                    }

                    val tmpDir = File(appContext.cacheDir, "lyrics-align")
                    tmpDir.mkdirs()
                    val tempAudio = File(tmpDir, ".cached-${UUID.randomUUID()}.bin")
                    try {
                        _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Reading downloaded audio…", 0.44f)
                        materializeCachedInput(cache, cacheKey, contentLength, tempAudio)
                        Timber.tag(LOG_TAG).i(
                            "Materialized cached audio for %s (%s, %d bytes, %d spans)",
                            cacheKey,
                            if (cache === downloadCache) "downloadCache" else "playerCache",
                            contentLength,
                            spans.size,
                        )
                        currentCoroutineContext().ensureActive()
                        _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Decoding audio…", 0.48f)
                        return decodeAudio16kMono(Uri.fromFile(tempAudio), emptyMap())
                    } finally {
                        tempAudio.delete()
                    }
                }
            }

            Timber.tag(LOG_TAG).i("Cache miss for %s (keys=%s); resolving remote stream", mediaId, cacheKeys)
            _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Fetching audio…", 0.40f)
            val (audioUri, headers) = resolveAudioSource(mediaItem, mediaId)
            return decodeAudio16kMonoFast(mediaId, audioUri, headers)
        }

        private fun findCompleteCacheSource(
            cache: Cache,
            cacheKey: String,
            formatLength: Long?,
            allowSpanFallback: Boolean,
        ): Pair<Cache, Long>? {
            val metaLength =
                runCatching {
                    cache.getContentMetadata(cacheKey).get(ContentMetadata.KEY_CONTENT_LENGTH, -1L)
                }.getOrNull()?.takeIf { it > 0L }
            val knownLength = metaLength ?: formatLength
            if (knownLength != null && runCatching { cache.isCached(cacheKey, 0L, knownLength) }.getOrDefault(false)) {
                return cache to knownLength
            }
            if (!allowSpanFallback) return null

            // Downloaded songs may lack exo_len / formatLength yet still have complete contiguous spans from 0.
            val spans = runCatching { cache.getCachedSpans(cacheKey).sortedBy { it.position } }.getOrDefault(emptyList())
            if (spans.isEmpty()) return null
            var covered = 0L
            for (span in spans) {
                if (span.file?.isFile != true) return null
                if (span.position > covered) return null
                val end = span.position + span.length
                if (end > covered) covered = end
            }
            return if (covered > 0L) cache to covered else null
        }

        private suspend fun materializeCachedInput(
            cache: Cache,
            key: String,
            contentLength: Long,
            destination: File,
        ) {
            val spans = cache.getCachedSpans(key).sortedBy { it.position }
            var cursor = 0L
            val copyBuffer = ByteArray(256 * 1024)
            FileOutputStream(destination).buffered(256 * 1024).use { output ->
                for (span in spans) {
                    currentCoroutineContext().ensureActive()
                    if (cursor >= contentLength) break
                    val spanEnd = span.position + span.length
                    if (spanEnd <= cursor) continue
                    check(span.position <= cursor) { "Downloaded audio cache has a gap at byte $cursor" }
                    val file = span.file ?: error("Downloaded audio cache span has no backing file")
                    val sourceOffset = (cursor - span.position).coerceAtLeast(0L)
                    var remaining = minOf(span.length - sourceOffset, contentLength - cursor)
                    FileInputStream(file).use { input ->
                        input.channel.position(sourceOffset)
                        while (remaining > 0L) {
                            currentCoroutineContext().ensureActive()
                            val wanted = minOf(copyBuffer.size.toLong(), remaining).toInt()
                            val read = input.read(copyBuffer, 0, wanted)
                            check(read > 0) { "Downloaded audio cache span ended early" }
                            output.write(copyBuffer, 0, read)
                            cursor += read
                            remaining -= read
                        }
                    }
                }
            }
            check(cursor == contentLength) { "Downloaded audio cache is incomplete ($cursor / $contentLength bytes)" }
        }

        private suspend fun resolveAudioSource(
            mediaItem: MediaItem?,
            mediaId: String,
        ): Pair<Uri, Map<String, String>> {
            val localUri = mediaItem?.localConfiguration?.uri
            val scheme = localUri?.scheme?.lowercase()
            if (localUri != null && (scheme == "file" || scheme == "content" || scheme == "android.resource")) {
                return localUri to emptyMap()
            }
            val videoId = mediaId.takeIf(String::isNotBlank)
                ?: mediaItem?.mediaId?.takeIf(String::isNotBlank)
                ?: error("No audio source is available for forced alignment")
            val connectivity = checkNotNull(appContext.getSystemService<ConnectivityManager>()) {
                "ConnectivityManager is unavailable"
            }
            val playback =
                appContext
                    .retryWithoutPlaybackLoginContext {
                        YTPlayerUtils.playerResponseForDownload(
                            videoId = videoId,
                            audioQuality = AudioQuality.LOW,
                            connectivityManager = connectivity,
                        )
                    }.getOrThrow()
            val profile = StreamClientUtils.resolveRequestProfile(playback.streamUrl)
            val headers = buildMap {
                put("User-Agent", profile.userAgent)
                profile.origin?.let { put("Origin", it) }
                profile.referer?.let { put("Referer", it) }
            }
            return Uri.parse(playback.streamUrl) to headers
        }

        /**
         * Downloads remote HTTP/HTTPS audio streams in 512 KiB Range bursts to bypass YouTube's
         * ~1x realtime single-stream throttle on MediaExtractor's NuHTTPDataSource, then decodes
         * locally via MediaExtractor + MediaCodec.
         */
        private suspend fun decodeAudio16kMonoFast(
            mediaId: String,
            uri: Uri,
            headers: Map<String, String>,
        ): FloatArray {
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Decoding audio…", 0.46f)
                return decodeAudio16kMono(uri, headers)
            }
            val tmpDir = File(appContext.cacheDir, "lyrics-align")
            tmpDir.mkdirs()
            val tempAudio = File(tmpDir, ".audio-${UUID.randomUUID()}.bin")
            try {
                downloadRangedAudio(mediaId, uri.toString(), headers, tempAudio)
                currentCoroutineContext().ensureActive()
                _state.value = AndroidLyricsAlignmentState.Aligning(mediaId, "Decoding audio…", 0.48f)
                return decodeAudio16kMono(Uri.fromFile(tempAudio), emptyMap())
            } finally {
                tempAudio.delete()
            }
        }

        private suspend fun downloadRangedAudio(
            mediaId: String,
            url: String,
            headers: Map<String, String>,
            destination: File,
        ) {
            val chunkSize = 512L * 1024L
            var offset = 0L
            var totalLength = -1L
            val copyBuf = ByteArray(64 * 1024)

            FileOutputStream(destination).use { out ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val end = if (totalLength > 0L) minOf(offset + chunkSize - 1L, totalLength - 1L) else offset + chunkSize - 1L
                    val reqBuilder = Request.Builder().url(url)
                    for ((k, v) in headers) reqBuilder.header(k, v)
                    reqBuilder.header("Range", "bytes=$offset-$end")

                    audioHttp.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.code == 416 && offset > 0L) return
                        check(resp.isSuccessful) { "Audio fetch HTTP ${resp.code}" }
                        val body = resp.body ?: error("Empty audio response body")

                        if (resp.code == 206) {
                            val contentRange = resp.header("Content-Range")
                            val slashIdx = contentRange?.lastIndexOf('/') ?: -1
                            if (slashIdx >= 0) {
                                contentRange?.substring(slashIdx + 1)?.trim()?.toLongOrNull()?.let { parsed ->
                                    if (parsed > 0L) totalLength = parsed
                                }
                            }
                            var chunkRead = 0L
                            body.byteStream().use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(copyBuf)
                                    if (n < 0) break
                                    if (n > 0) {
                                        out.write(copyBuf, 0, n)
                                        offset += n
                                        chunkRead += n
                                    }
                                }
                            }
                            if (totalLength > 0L) {
                                val frac = (offset.toFloat() / totalLength.toFloat()).coerceIn(0f, 1f)
                                _state.value =
                                    AndroidLyricsAlignmentState.Aligning(
                                        mediaId = mediaId,
                                        stage = "Downloading audio (${(frac * 100).toInt()}%)…",
                                        progress = 0.40f + frac * 0.08f,
                                    )
                            }
                            if ((totalLength > 0L && offset >= totalLength) || chunkRead == 0L || chunkRead < (end - (offset - chunkRead) + 1L)) {
                                return
                            }
                        } else {
                            // Server ignored Range and returned full 200 response
                            val fullLen = body.contentLength()
                            body.byteStream().use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(copyBuf)
                                    if (n < 0) break
                                    if (n > 0) {
                                        out.write(copyBuf, 0, n)
                                        offset += n
                                        if (fullLen > 0L) {
                                            val frac = (offset.toFloat() / fullLen.toFloat()).coerceIn(0f, 1f)
                                            _state.value =
                                                AndroidLyricsAlignmentState.Aligning(
                                                    mediaId = mediaId,
                                                    stage = "Downloading audio (${(frac * 100).toInt()}%)…",
                                                    progress = 0.40f + frac * 0.08f,
                                                )
                                        }
                                    }
                                }
                            }
                            return
                        }
                    }
                }
            }
        }

        private suspend fun decodeAudio16kMono(
            uri: Uri,
            headers: Map<String, String>,
        ): FloatArray {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                val scheme = uri.scheme?.lowercase()
                if (scheme == "content" || scheme == "file" || scheme == "android.resource") {
                    extractor.setDataSource(appContext, uri, headers)
                } else {
                    extractor.setDataSource(uri.toString(), headers)
                }
                val trackIndex =
                    (0 until extractor.trackCount).firstOrNull { index ->
                        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    } ?: error("Audio track not found")
                extractor.selectTrack(trackIndex)
                val inputFormat = extractor.getTrackFormat(trackIndex)
                val mime = checkNotNull(inputFormat.getString(MediaFormat.KEY_MIME))
                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(inputFormat, null, null, 0)
                codec.start()

                var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                var encoding = AudioFormat.ENCODING_PCM_16BIT
                var resampler: LinearMonoResampler? = null
                val durationUs =
                    if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                        runCatching { inputFormat.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                    } else {
                        0L
                    }
                val estimatedSamples =
                    if (durationUs > 0L) {
                        ((durationUs * AndroidZipaFbank.TARGET_SAMPLE_RATE.toLong()) / 1_000_000L + 16_000L)
                            .coerceIn(16_000L, 16_000L * 60L * 30L)
                            .toInt()
                    } else {
                        16_000 * 180
                    }
                val out = FloatArrayBuilder(estimatedSamples)
                var shortScratch = ShortArray(8192)
                var floatScratch = FloatArray(8192)
                var inputEnded = false
                var outputEnded = false
                val info = MediaCodec.BufferInfo()
                var loopCount = 0

                while (!outputEnded) {
                    if ((loopCount++ and 0x3F) == 0) currentCoroutineContext().ensureActive()
                    var progressed = false

                    // Drain all immediately available input buffers without stalling
                    while (!inputEnded) {
                        val inIdx = codec.dequeueInputBuffer(0L)
                        if (inIdx < 0) break
                        progressed = true
                        val buf = checkNotNull(codec.getInputBuffer(inIdx))
                        val read = extractor.readSampleData(buf, 0)
                        if (read < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }

                    // Drain all immediately available output buffers
                    var waitUs = if (progressed) 0L else 2_000L
                    while (!outputEnded) {
                        val outIdx = codec.dequeueOutputBuffer(info, waitUs)
                        waitUs = 0L
                        if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        progressed = true
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val fmt = codec.outputFormat
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            encoding = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else {
                                AudioFormat.ENCODING_PCM_16BIT
                            }
                            resampler = LinearMonoResampler(sampleRate, AndroidZipaFbank.TARGET_SAMPLE_RATE)
                        } else if (outIdx >= 0) {
                            if (info.size > 0) {
                                val buffer = checkNotNull(codec.getOutputBuffer(outIdx)).duplicate().order(ByteOrder.nativeOrder())
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val activeResampler =
                                    resampler ?: LinearMonoResampler(sampleRate, AndroidZipaFbank.TARGET_SAMPLE_RATE).also {
                                        resampler = it
                                    }
                                if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val fb = buffer.asFloatBuffer()
                                    val count = fb.remaining()
                                    if (floatScratch.size < count) floatScratch = FloatArray(count)
                                    fb.get(floatScratch, 0, count)
                                    activeResampler.pushFloatChunk(floatScratch, count, channels, out)
                                } else {
                                    val sb = buffer.asShortBuffer()
                                    val count = sb.remaining()
                                    if (shortScratch.size < count) shortScratch = ShortArray(count)
                                    sb.get(shortScratch, 0, count)
                                    activeResampler.pushShortChunk(shortScratch, count, channels, out)
                                }
                            }
                            outputEnded = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                    }
                }
                check(out.size > 0) { "Decoded audio was empty" }
                return out.toFloatArray()
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                extractor.release()
            }
        }

        private class LinearMonoResampler(
            srcRate: Int,
            dstRate: Int,
        ) {
            private val step = srcRate.toDouble() / dstRate.toDouble()
            private var prev = 0f
            private var hasPrev = false
            private var srcIndex = 0L
            private var nextPos = 0.0

            fun pushShortChunk(
                pcm: ShortArray,
                count: Int,
                channels: Int,
                out: FloatArrayBuilder,
            ) {
                val frames = count / channels
                if (frames <= 0) return
                when (channels) {
                    1 -> {
                        for (i in 0 until frames) {
                            pushSample(pcm[i] * INV_SHORT_SCALE, out)
                        }
                    }
                    2 -> {
                        var idx = 0
                        for (i in 0 until frames) {
                            val mono = (pcm[idx] + pcm[idx + 1]) * HALF_INV_SHORT_SCALE
                            idx += 2
                            pushSample(mono, out)
                        }
                    }
                    else -> {
                        val scale = INV_SHORT_SCALE / channels.toFloat()
                        var idx = 0
                        for (i in 0 until frames) {
                            var sum = 0
                            for (c in 0 until channels) sum += pcm[idx++]
                            pushSample(sum * scale, out)
                        }
                    }
                }
            }

            fun pushFloatChunk(
                pcm: FloatArray,
                count: Int,
                channels: Int,
                out: FloatArrayBuilder,
            ) {
                val frames = count / channels
                if (frames <= 0) return
                when (channels) {
                    1 -> {
                        for (i in 0 until frames) pushSample(pcm[i], out)
                    }
                    2 -> {
                        var idx = 0
                        for (i in 0 until frames) {
                            val mono = (pcm[idx] + pcm[idx + 1]) * 0.5f
                            idx += 2
                            pushSample(mono, out)
                        }
                    }
                    else -> {
                        val invCh = 1f / channels.toFloat()
                        var idx = 0
                        for (i in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channels) sum += pcm[idx++]
                            pushSample(sum * invCh, out)
                        }
                    }
                }
            }

            private fun pushSample(sample: Float, out: FloatArrayBuilder) {
                if (!hasPrev) {
                    prev = sample
                    hasPrev = true
                    while (nextPos <= 0.0) {
                        out.add(sample)
                        nextPos += step
                    }
                    return
                }
                srcIndex++
                val curIdxD = srcIndex.toDouble()
                while (nextPos <= curIdxD) {
                    val frac = (nextPos - (curIdxD - 1.0)).toFloat().coerceIn(0f, 1f)
                    out.add(prev + (sample - prev) * frac)
                    nextPos += step
                }
                prev = sample
            }
        }

        private class FloatArrayBuilder(initialCap: Int = 16_000 * 60) {
            private var data = FloatArray(initialCap)
            var size = 0
                private set

            fun add(v: Float) {
                if (size == data.size) {
                    data = data.copyOf(data.size + (data.size ushr 1).coerceAtLeast(16_384))
                }
                data[size++] = v
            }

            fun toFloatArray(): FloatArray = data.copyOf(size)
        }

        private fun cacheFile(mediaId: String, lines: List<String>): File {
            val keyRaw = buildString {
                append(CACHE_VERSION).append('\u0000')
                append(mediaId).append('\u0000')
                lines.forEach { append(it).append('\n') }
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(keyRaw.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                .take(32)
            return File(File(appContext.cacheDir, "lyrics-align"), "$digest.json")
        }

        private fun readCachedTtml(mediaId: String, lines: List<String>): String? {
            val file = cacheFile(mediaId, lines)
            if (!file.isFile) return null
            return runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                if (root.optString("version") != CACHE_VERSION) return@runCatching null
                root.optString("ttml").takeIf(String::isNotBlank)
            }.getOrNull()
        }

        private fun writeCachedTtml(mediaId: String, lines: List<String>, ttml: String) {
            runCatching {
                val file = cacheFile(mediaId, lines)
                file.parentFile?.mkdirs()
                val root = JSONObject().put("version", CACHE_VERSION).put("ttml", ttml)
                val part = File(file.parentFile, ".${file.name}.${System.nanoTime()}.part")
                part.writeText(root.toString(), Charsets.UTF_8)
                if (file.exists()) file.delete()
                if (!part.renameTo(file)) {
                    part.copyTo(file, overwrite = true)
                    part.delete()
                }
            }
        }

        override fun close() {
            idleEvictJob?.cancel()
            idleEvictJob = null
            runCatching { zipaSession?.close() }
            runCatching { renikudG2p?.close() }
            zipaSession = null
            renikudG2p = null
        }

        internal companion object {
            private const val LOG_TAG = "LyricsAligner"
            private const val IDLE_EVICT_DELAY_MS = 300_000L
            private const val INV_SHORT_SCALE = 1f / 32768f
            private const val HALF_INV_SHORT_SCALE = 0.5f / 32768f
            private val WHITESPACE_REGEX = Regex("\\s+")
            private val CACHE_VERSION =
                AndroidLyricsAiModels.LYRICS_ALIGNER.version + "+" + AndroidLyricsAiModels.HEBREW_G2P.version + "+android-v2"

            private fun elapsedMs(startedNanos: Long): Long =
                ((System.nanoTime() - startedNanos).coerceAtLeast(0L) / 1_000_000L)

            /**
             * Extracts sung plain-text lyric lines from plain text, LRC, QRC, or Apple/BetterLyrics TTML.
             * Unwraps nested TTML up to 3 levels so re-aligning TTML (or recovering from a previously
             * double-wrapped TTML payload) always yields clean lyric lines rather than XML markup.
             */
            fun extractAlignableLines(rawLyrics: String): List<String> {
                var current = rawLyrics.removePrefix("\uFEFF").trim()
                if (current.isEmpty()) return emptyList()

                repeat(3) {
                    if (!LyricsUtils.isTtml(current)) return@repeat
                    val doc = TTMLParser.parseDocument(current).getOrNull()
                    val ttmlLines =
                        if (doc != null && doc.lines.isNotEmpty()) {
                            buildList {
                                for (line in doc.lines) {
                                    line.main.text.trim().takeIf(String::isNotEmpty)?.let(::add)
                                    for (bg in line.backgrounds) {
                                        bg.text.trim().takeIf(String::isNotEmpty)?.let(::add)
                                    }
                                }
                            }
                        } else {
                            runCatching { LyricsUtils.parseTtml(current).map { it.text } }
                                .getOrDefault(emptyList())
                                .map(String::trim)
                                .filter(String::isNotEmpty)
                        }
                    if (ttmlLines.isEmpty()) return emptyList()
                    val rejoined = ttmlLines.joinToString("\n")
                    if (LyricsUtils.isTtml(rejoined)) {
                        current = rejoined
                    } else {
                        return ttmlLines.mapNotNull(AndroidCtcDualVocalAligner::stripNonSungSectionTags)
                    }
                }

                if (LyricsUtils.isTtml(current)) return emptyList()

                val parsedLines =
                    runCatching { LyricsUtils.parseLyrics(current).map { it.text } }
                        .getOrDefault(emptyList())
                        .filter(String::isNotBlank)
                val sourceLines =
                    if (parsedLines.isNotEmpty()) {
                        parsedLines
                    } else {
                        current.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                    }
                return sourceLines.mapNotNull(AndroidCtcDualVocalAligner::stripNonSungSectionTags)
            }
        }
    }
