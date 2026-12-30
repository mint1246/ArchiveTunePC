/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.spatial.SpatializerJvmModelStore
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.spatial.StreamingSpatializerProcessor

/**
 * Shared Android runtime owner for MobileSpatialNet v3 streaming weights and live settings.
 * One immutable [SpatializerModelWeights] instance is safely shared across primary and crossfade
 * ExoPlayer instances while each player owns its own causal streaming state.
 */
class AndroidSpatializerRuntime(context: Context) {
    private val modelStore = SpatializerJvmModelStore(File(context.filesDir, "models/spatializer"))
    private val loading = AtomicBoolean(false)

    @Volatile
    var settings: SpatializerSettings = SpatializerSettings()
        private set

    @Volatile
    var weights: SpatializerModelWeights? = runCatching { modelStore.loadCachedOrNull() }.getOrNull()
        private set

    fun updateSettings(newSettings: SpatializerSettings, scope: CoroutineScope) {
        val normalized = newSettings.normalized()
        settings = normalized
        if (normalized.enabled && weights == null) {
            ensureModelLoaded(scope)
        }
    }

    fun ensureModelLoaded(scope: CoroutineScope) {
        if (weights != null) return
        if (!loading.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                val loaded = modelStore.ensureWeights()
                weights = loaded
                Log.i(TAG, "Loaded verified MobileSpatialNet v3 streaming weights from R2 cache")
            } catch (error: Throwable) {
                Log.w(TAG, "Failed to load MobileSpatialNet v3 streaming weights", error)
            } finally {
                loading.set(false)
            }
        }
    }

    private companion object {
        const val TAG = "ArchiveTuneSpatial"
    }
}

/**
 * Real-time streaming Media3/ExoPlayer [AudioProcessor] running MobileSpatialNet v3 directly on
 * decoded stereo PCM frames (~10.7 ms hop, zero full-song download, zero disk cache).
 *
 * When disabled or before R2 weights finish loading, buffers pass straight through untouched with
 * zero processing overhead; once weights arrive, spatialization fades in smoothly over 25 ms.
 */
@UnstableApi
class NeuralSpatializerAudioProcessor(
    private val runtime: AndroidSpatializerRuntime,
) : BaseAudioProcessor() {
    private var activeSampleRate: Int = 0
    private var attachedWeights: SpatializerModelWeights? = null
    private var processor: StreamingSpatializerProcessor? = null
    private var shortScratch: ShortArray = ShortArray(2048)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount != 2 || inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioFormat.NOT_SET
        }
        activeSampleRate = inputAudioFormat.sampleRate
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remainingBytes = inputBuffer.remaining()
        if (remainingBytes <= 0) return

        val outputBuffer = replaceOutputBuffer(remainingBytes)
        val currentSettings = runtime.settings
        val currentWeights = runtime.weights

        // Fast bypass when completely off and no active wet tail needs to fade out
        val existing = processor
        if (currentWeights == null || (!currentSettings.enabled && existing == null)) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        val streamProcessor =
            if (existing != null && attachedWeights === currentWeights && existing.sampleRate == activeSampleRate) {
                existing
            } else {
                attachedWeights = currentWeights
                StreamingSpatializerProcessor(currentWeights, activeSampleRate).also {
                    processor = it
                }
            }
        streamProcessor.applySettings(currentSettings)

        val sampleCount = remainingBytes / 2
        val frameCount = sampleCount / 2
        if (frameCount <= 0) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        if (shortScratch.size < sampleCount) {
            shortScratch = ShortArray(sampleCount)
        }
        val shorts = shortScratch
        val inShortView = inputBuffer.asShortBuffer()
        inShortView.get(shorts, 0, sampleCount)
        inputBuffer.position(inputBuffer.position() + sampleCount * 2)

        streamProcessor.processInterleavedShort(shorts, frameCount, offsetShorts = 0)

        val outShortView = outputBuffer.asShortBuffer()
        outShortView.put(shorts, 0, sampleCount)
        outputBuffer.position(sampleCount * 2)
        if (remainingBytes > sampleCount * 2) {
            outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }

    override fun onFlush() {
        processor?.reset()
    }

    override fun onReset() {
        processor = null
        attachedWeights = null
        activeSampleRate = 0
    }
}
