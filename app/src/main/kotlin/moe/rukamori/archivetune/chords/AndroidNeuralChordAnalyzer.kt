/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.chords

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.content.getSystemService
import androidx.media3.common.MediaItem
import java.io.File
import java.nio.FloatBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.constants.AudioQuality
import moe.rukamori.archivetune.modelruntime.AndroidOnnxModelContract
import moe.rukamori.archivetune.modelruntime.AndroidOnnxRuntime
import moe.rukamori.archivetune.modelruntime.AndroidOnnxSession
import moe.rukamori.archivetune.utils.StreamClientUtils
import moe.rukamori.archivetune.utils.YTPlayerUtils
import moe.rukamori.archivetune.utils.retryWithoutPlaybackLoginContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/** Whole-mix ChordMini analysis using ArchiveTune's accelerated-only Android ONNX runtime. */
internal class AndroidNeuralChordAnalyzer(
    context: Context,
    private val modelStore: AndroidChordModelStore =
        AndroidChordModelStore(File(context.applicationContext.noBackupFilesDir, "models")),
    private val runtime: AndroidOnnxRuntime = AndroidOnnxRuntime(context.applicationContext),
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val decoder = AndroidChordAudioDecoder(appContext)
    private val analysisMutex = Mutex()
    @Volatile private var session: AndroidOnnxSession? = null
    @Volatile private var cachedConfigKey: String? = null
    @Volatile private var cachedConfig: AndroidChordConfig? = null
    @Volatile private var cachedPlanKey: String? = null
    @Volatile private var cachedPlan: AndroidChordCqtPlan? = null
    @Volatile private var closed = false

    suspend fun analyze(
        mediaItem: MediaItem?,
        request: ChordRequest,
        forceRecompute: Boolean = false,
    ): Result<ChordTrack> =
        try {
            analysisMutex.withLock {
                check(!closed) { "Local chord analyzer is closed" }
                val trackId = analysisTrackId(mediaItem, request)
                if (!forceRecompute) {
                    withContext(Dispatchers.IO) { readCache(trackId, request) }
                        ?.let { return@withLock Result.success(it) }
                }

                val bundle = modelStore.ensureBundle()
                currentCoroutineContext().ensureActive()
                val (config, plan, activeSession, audio) =
                    coroutineScope {
                        val configDeferred = async(Dispatchers.IO) { loadCachedConfig(bundle.config) }
                        val planDeferred = async(Dispatchers.IO) { loadCachedPlan(bundle.cqtPlan) }
                        val sessionDeferred = async(Dispatchers.Default) { ensureSession(bundle.model) }
                        val audioDeferred = async(Dispatchers.IO) {
                            val input = resolveAudioInput(mediaItem, request)
                            decoder.decode(input)
                        }
                        Quad(
                            configDeferred.await(),
                            planDeferred.await(),
                            sessionDeferred.await(),
                            audioDeferred.await(),
                        )
                    }
                currentCoroutineContext().ensureActive()
                val durationMs = audio.size.toLong() * 1_000L / AndroidChordModelSpec.SAMPLE_RATE
                val coroutineContext = currentCoroutineContext()
                val features =
                    withContext(Dispatchers.Default) {
                        computeAndroidChordCqt(audio, plan) { coroutineContext.ensureActive() }
                    }
                val frameCount = features.size / AndroidChordModelSpec.INPUT_BINS
                if (frameCount == 0) throw ChordUnavailableException("Local chord analysis produced no CQT frames")
                val windowCount =
                    (frameCount + AndroidChordModelSpec.SEQUENCE_LENGTH - 1) / AndroidChordModelSpec.SEQUENCE_LENGTH
                val padded =
                    FloatArray(
                        windowCount * AndroidChordModelSpec.SEQUENCE_LENGTH * AndroidChordModelSpec.INPUT_BINS,
                    )
                features.copyInto(padded)
                currentCoroutineContext().ensureActive()
                val logits = withContext(Dispatchers.Default) { runModel(activeSession, padded, windowCount) }
                currentCoroutineContext().ensureActive()
                val events =
                    withContext(Dispatchers.Default) {
                        val predictions = smoothAndroidChordArgmax(logits, frameCount, windowCount)
                        androidChordPredictionsToEvents(
                            predictions = predictions,
                            logits = logits,
                            frameCount = frameCount,
                            vocabulary = config.chordVocab,
                            durationMs = durationMs,
                        )
                    }
                if (events.isEmpty()) throw ChordUnavailableException("The local chord model found no reliable chords")
                val track =
                    ChordTrack(
                        songsterrSongId = 0,
                        title = request.title,
                        artist = request.artist,
                        guitarTrackName = null,
                        source = ChordTrackSource.LOCAL_NEURAL,
                        events = events,
                        tabDurationMs = durationMs,
                    )
                withContext(Dispatchers.IO) { writeCache(trackId, request, track) }
                Result.success(track)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Timber.tag(LOG_TAG).w(error, "Local ChordMini analysis unavailable")
            Result.failure(error)
        } finally {
            if (closed && !analysisMutex.isLocked) closeSession()
        }

    override fun close() {
        if (closed) return
        closed = true
        // Never tear down an ORT session while a cancelled Compose effect is still unwinding from
        // inference. The analyze() finally block closes it immediately after the lease drains.
        if (!analysisMutex.isLocked) closeSession()
    }

    @Synchronized
    private fun closeSession() {
        val active = session ?: return
        session = null
        active.close()
    }

    private fun ensureSession(model: File): AndroidOnnxSession {
        session?.let { return it }
        return runtime
            .createAcceleratedSession(
                model = model,
                contract =
                    AndroidOnnxModelContract(
                        expectedInputs = setOf("features"),
                        expectedOutputs = setOf("logits"),
                    ),
            ).also { session = it }
    }

    private fun loadCachedConfig(file: File): AndroidChordConfig {
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        cachedConfig?.takeIf { cachedConfigKey == key }?.let { return it }
        return AndroidChordConfig.parseAndValidate(file.readText(Charsets.UTF_8)).also {
            cachedConfig = it
            cachedConfigKey = key
        }
    }

    private fun loadCachedPlan(file: File): AndroidChordCqtPlan {
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        cachedPlan?.takeIf { cachedPlanKey == key }?.let { return it }
        return AndroidChordCqtPlan.decode(file.readBytes()).validate().also {
            cachedPlan = it
            cachedPlanKey = key
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun runModel(
        activeSession: AndroidOnnxSession,
        padded: FloatArray,
        windowCount: Int,
    ): FloatArray {
        val environment = OrtEnvironment.getEnvironment()
        val windowFeatures = AndroidChordModelSpec.SEQUENCE_LENGTH * AndroidChordModelSpec.INPUT_BINS
        val windowLogits = AndroidChordModelSpec.SEQUENCE_LENGTH * AndroidChordModelSpec.OUTPUT_CLASSES
        val output = FloatArray(windowCount * windowLogits)
        var maxBatch = if (windowCount > 1) 4 else 1
        var windowIndex = 0
        while (windowIndex < windowCount) {
            val batch = minOf(maxBatch, windowCount - windowIndex)
            val ranBatch =
                if (batch > 1) {
                    runCatching {
                        runWindowBatch(environment, activeSession, padded, windowIndex, batch, windowFeatures, windowLogits, output)
                        true
                    }.onFailure { err ->
                        Timber.tag(LOG_TAG).w(err, "ChordMini batch=%d rejected by EP; falling back to batch=1", batch)
                        maxBatch = 1
                    }.getOrDefault(false)
                } else {
                    false
                }
            if (!ranBatch) {
                for (b in 0 until batch) {
                    runWindowBatch(environment, activeSession, padded, windowIndex + b, 1, windowFeatures, windowLogits, output)
                }
            }
            windowIndex += batch
        }
        return output
    }

    private fun runWindowBatch(
        environment: OrtEnvironment,
        activeSession: AndroidOnnxSession,
        padded: FloatArray,
        startWindow: Int,
        batchSize: Int,
        windowFeatures: Int,
        windowLogits: Int,
        output: FloatArray,
    ) {
        val buffer = FloatBuffer.wrap(padded, startWindow * windowFeatures, batchSize * windowFeatures)
        val shape =
            longArrayOf(
                batchSize.toLong(),
                AndroidChordModelSpec.SEQUENCE_LENGTH.toLong(),
                AndroidChordModelSpec.INPUT_BINS.toLong(),
            )
        OnnxTensor.createTensor(environment, buffer, shape).use { inputTensor ->
            activeSession.run(mapOf("features" to inputTensor)).use { result ->
                val tensor = result.get("logits").orElseThrow() as OnnxTensor
                val logitsBuffer = tensor.floatBuffer.duplicate().apply { rewind() }
                val expected = batchSize * windowLogits
                check(logitsBuffer.remaining() == expected) {
                    "Unexpected ChordMini logits size ${logitsBuffer.remaining()}; expected $expected"
                }
                logitsBuffer.get(output, startWindow * windowLogits, expected)
            }
        }
    }

    private suspend fun resolveAudioInput(
        mediaItem: MediaItem?,
        request: ChordRequest,
    ): AndroidChordAudioInput {
        val configured = mediaItem?.localConfiguration?.uri
        if (configured != null && configured.scheme != null) {
            return AndroidChordAudioInput(configured)
        }
        val videoId =
            mediaItem?.mediaId?.trim()?.takeIf(String::isNotEmpty)
                ?: request.videoId?.trim()?.takeIf(String::isNotEmpty)
                ?: throw ChordUnavailableException("No playable audio source is available for local chord analysis")
        val connectivity = appContext.getSystemService<ConnectivityManager>()
            ?: throw ChordUnavailableException("Network service is unavailable")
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
        return AndroidChordAudioInput(Uri.parse(playback.streamUrl), headers)
    }

    private fun analysisTrackId(mediaItem: MediaItem?, request: ChordRequest): String =
        mediaItem?.mediaId?.takeIf(String::isNotBlank)
            ?: request.videoId?.takeIf(String::isNotBlank)
            ?: "${request.artist}\u0000${request.title}"

    private fun cacheFile(trackId: String, durationMs: Long?): File {
        val identity =
            AndroidChordModelSpec.VERSION + "\u0000" + trackId + "\u0000" + (durationMs ?: -1L)
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(StandardCharsets.UTF_8))
        val key = digest.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(File(appContext.cacheDir, "chords"), "$key.json")
    }

    private fun readCache(trackId: String, request: ChordRequest): ChordTrack? {
        val file = cacheFile(trackId, request.durationMs)
        if (!file.isFile) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optString("modelVersion") != AndroidChordModelSpec.VERSION) return@runCatching null
            parseCachedResult(root.getJSONObject("result"), request)
        }.getOrNull()
    }

    private fun writeCache(
        trackId: String,
        request: ChordRequest,
        track: ChordTrack,
    ) {
        val file = cacheFile(trackId, request.durationMs)
        file.parentFile?.mkdirs()
        val events = JSONArray()
        track.events.forEach { event ->
            events.put(
                JSONObject()
                    .put("start_ms", event.startMs)
                    .put("end_ms", event.endMs)
                    .put("chord", event.name)
                    .put("confidence", event.confidence.toDouble()),
            )
        }
        val result = JSONObject().put("duration_ms", track.tabDurationMs).put("events", events)
        val root = JSONObject().put("modelVersion", AndroidChordModelSpec.VERSION).put("result", result)
        val temporary = File(file.parentFile, ".${file.name}.${System.nanoTime()}.part")
        temporary.writeText(root.toString(), Charsets.UTF_8)
        if (file.exists() && !file.delete()) error("Could not replace chord cache")
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    private fun parseCachedResult(root: JSONObject, request: ChordRequest): ChordTrack {
        val eventsJson = root.getJSONArray("events")
        val events = buildList {
            for (index in 0 until eventsJson.length()) {
                val event = eventsJson.getJSONObject(index)
                val start = event.getLong("start_ms").coerceAtLeast(0L)
                val end = event.getLong("end_ms").coerceAtLeast(start + 1L)
                val chord = event.getString("chord").trim()
                if (chord.isBlank()) continue
                add(
                    ChordEvent(
                        startMs = start,
                        endMs = end,
                        name = chord,
                        confidence = event.optDouble("confidence", 0.0).toFloat().coerceIn(0f, 1f),
                    ),
                )
            }
        }
        if (events.isEmpty()) throw ChordUnavailableException("Cached local chord result is empty")
        return ChordTrack(
            songsterrSongId = 0,
            title = request.title,
            artist = request.artist,
            guitarTrackName = null,
            source = ChordTrackSource.LOCAL_NEURAL,
            events = events,
            tabDurationMs = root.optLong("duration_ms", request.durationMs ?: events.last().endMs),
        )
    }

    private companion object {
        const val LOG_TAG = "OnnxRuntime"
    }
}

internal suspend fun resolveAndroidChordPriority(
    authored: suspend () -> Result<ChordTrack>,
    localNeural: suspend () -> Result<ChordTrack>,
    derived: suspend () -> Result<ChordTrack>,
): Result<ChordTrack> {
    val authoredResult = authored()
    authoredResult.getOrNull()?.let { return Result.success(it) }
    val localResult = localNeural()
    localResult.getOrNull()?.let { return Result.success(it) }
    val derivedResult = derived()
    derivedResult.getOrNull()?.let { return Result.success(it) }
    val failures =
        listOfNotNull(
            authoredResult.exceptionOrNull()?.message,
            localResult.exceptionOrNull()?.message,
            derivedResult.exceptionOrNull()?.message,
        ).distinct()
    return Result.failure(
        ChordUnavailableException(
            failures.lastOrNull() ?: "No authored, local neural, or derived chords were available",
        ),
    )
}
