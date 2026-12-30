/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.rukamori.archivetune.playback.ios

import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.spatial.StreamingSpatializerProcessor
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMutableAudioMix
import platform.AVFoundation.AVMutableAudioMixInputParameters
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.asset
import platform.AVFoundation.audioMix
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.AudioBufferList
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.kAudioFormatFlagIsFloat
import platform.CoreAudioTypes.kAudioFormatFlagIsNonInterleaved
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.MediaToolbox.MTAudioProcessingTapCallbacks
import platform.MediaToolbox.MTAudioProcessingTapCreate
import platform.MediaToolbox.MTAudioProcessingTapFlags
import platform.MediaToolbox.MTAudioProcessingTapGetSourceAudio
import platform.MediaToolbox.MTAudioProcessingTapGetStorage
import platform.MediaToolbox.MTAudioProcessingTapRefVar
import platform.MediaToolbox.kMTAudioProcessingTapCallbacksVersion_0
import platform.MediaToolbox.kMTAudioProcessingTapCreationFlag_PostEffects
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Thread-safe holder shared between the iOS main thread (UI/AVPlayer) and CoreAudio's real-time
 * `MTAudioProcessingTap` render thread.
 */
internal class IosSpatialTapState {
    @Volatile
    var settings: SpatializerSettings = SpatializerSettings()
        private set

    @Volatile
    var weights: SpatializerModelWeights? = null
        private set

    fun update(newSettings: SpatializerSettings, newWeights: SpatializerModelWeights?) {
        settings = newSettings.normalized()
        if (newWeights != null) {
            weights = newWeights
        }
    }

    fun isReadyAndEnabled(): Boolean = settings.enabled && weights != null
}

/** Per-AVPlayerItem CoreAudio tap context holding zero-allocation DSP scratch buffers. */
private class IosSpatialTapContext(
    val state: IosSpatialTapState,
) {
    var sampleRate: Int = 48_000
    var channels: Int = 2
    var isFloat: Boolean = true
    var isNonInterleaved: Boolean = true

    private var attachedWeights: SpatializerModelWeights? = null
    private var processor: StreamingSpatializerProcessor? = null
    private var leftScratch = FloatArray(4096)
    private var rightScratch = FloatArray(4096)
    private var interScratch = FloatArray(8192)

    fun configure(format: AudioStreamBasicDescription) {
        sampleRate = format.mSampleRate.toInt().coerceIn(8_000, 192_000)
        channels = format.mChannelsPerFrame.toInt()
        val flags = format.mFormatFlags
        isFloat = (flags and kAudioFormatFlagIsFloat) != 0u
        isNonInterleaved = (flags and kAudioFormatFlagIsNonInterleaved) != 0u
        processor?.reset()
    }

    fun reset() {
        processor?.reset()
    }

    fun processBuffers(bufferList: AudioBufferList, frameCount: Int) {
        if (frameCount <= 0 || !isFloat || channels != 2) return
        val currentSettings = state.settings
        val currentWeights = state.weights ?: return
        val existing = processor
        if (!currentSettings.enabled && existing == null) return

        val streamProcessor =
            if (existing != null && attachedWeights === currentWeights && existing.sampleRate == sampleRate) {
                existing
            } else {
                attachedWeights = currentWeights
                StreamingSpatializerProcessor(currentWeights, sampleRate).also { processor = it }
            }
        streamProcessor.applySettings(currentSettings)

        val numBuffers = bufferList.mNumberBuffers.toInt()
        if (isNonInterleaved && numBuffers >= 2) {
            val bufL = bufferList.mBuffers[0]
            val bufR = bufferList.mBuffers[1]
            val ptrL: CPointer<FloatVar> = bufL.mData?.reinterpret() ?: return
            val ptrR: CPointer<FloatVar> = bufR.mData?.reinterpret() ?: return
            if (leftScratch.size < frameCount) {
                leftScratch = FloatArray(frameCount)
                rightScratch = FloatArray(frameCount)
            }
            val lArr = leftScratch
            val rArr = rightScratch
            for (i in 0 until frameCount) {
                lArr[i] = ptrL[i]
                rArr[i] = ptrR[i]
            }
            streamProcessor.processPlanarFloat(lArr, rArr, frameCount, offset = 0)
            for (i in 0 until frameCount) {
                ptrL[i] = lArr[i]
                ptrR[i] = rArr[i]
            }
        } else if (!isNonInterleaved && numBuffers >= 1) {
            val buf = bufferList.mBuffers[0]
            val ptr: CPointer<FloatVar> = buf.mData?.reinterpret() ?: return
            val totalFloats = frameCount * 2
            if (interScratch.size < totalFloats) {
                interScratch = FloatArray(totalFloats)
            }
            val arr = interScratch
            for (i in 0 until totalFloats) {
                arr[i] = ptr[i]
            }
            streamProcessor.processInterleavedFloat(arr, frameCount, offsetFloats = 0)
            for (i in 0 until totalFloats) {
                ptr[i] = arr[i]
            }
        }
    }
}

/**
 * Attaches an Apple `MTAudioProcessingTap` directly to an [AVPlayerItem]'s live streaming audio
 * track so MobileSpatialNet v3 processes live HTTPS / local PCM buffers in place with zero
 * full-song download.
 */
internal object IosSpatialAudioTap {
    fun attachAsync(
        item: AVPlayerItem,
        state: IosSpatialTapState,
        isStillCurrent: () -> Boolean,
        onAttached: () -> Unit,
    ) {
        val asset = item.asset
        asset.loadValuesAsynchronouslyForKeys(listOf("tracks")) {
            dispatch_async(dispatch_get_main_queue()) {
                if (!isStillCurrent()) return@dispatch_async
                if (attachNow(item, state)) {
                    onAttached()
                }
            }
        }
    }

    private fun attachNow(item: AVPlayerItem, state: IosSpatialTapState): Boolean {
        val audioTrack = item.asset
            .tracksWithMediaType(AVMediaTypeAudio)
            .firstOrNull() as? AVAssetTrack ?: return false

        val tapContext = IosSpatialTapContext(state)
        val stableRef = StableRef.create(tapContext)
        memScoped {
            val callbacks = alloc<MTAudioProcessingTapCallbacks>().apply {
                version = kMTAudioProcessingTapCallbacksVersion_0
                clientInfo = stableRef.asCPointer()
                init = staticCFunction { _, clientInfo, tapStorageOut ->
                    tapStorageOut?.pointed?.value = clientInfo
                }
                finalize = staticCFunction { tap ->
                    val storage = MTAudioProcessingTapGetStorage(tap)
                    storage?.asStableRef<IosSpatialTapContext>()?.dispose()
                }
                prepare = staticCFunction { tap, _, processingFormat ->
                    val ctx = MTAudioProcessingTapGetStorage(tap)?.asStableRef<IosSpatialTapContext>()?.get()
                    if (ctx != null && processingFormat != null) {
                        ctx.configure(processingFormat.pointed)
                    }
                }
                unprepare = staticCFunction { tap ->
                    val ctx = MTAudioProcessingTapGetStorage(tap)?.asStableRef<IosSpatialTapContext>()?.get()
                    ctx?.reset()
                }
                process = staticCFunction { tap, numberFrames, _, bufferListInOut, numberFramesOut, flagsOut ->
                    val status = MTAudioProcessingTapGetSourceAudio(
                        tap,
                        numberFrames,
                        bufferListInOut,
                        flagsOut,
                        null,
                        numberFramesOut,
                    )
                    if (status == 0 && bufferListInOut != null) {
                        val ctx = MTAudioProcessingTapGetStorage(tap)?.asStableRef<IosSpatialTapContext>()?.get()
                        val frames = (numberFramesOut?.pointed?.value ?: numberFrames).toInt()
                        ctx?.processBuffers(bufferListInOut.pointed, frames)
                    }
                }
            }
            val tapOut = alloc<MTAudioProcessingTapRefVar>()
            val status = MTAudioProcessingTapCreate(
                kCFAllocatorDefault,
                callbacks.ptr,
                kMTAudioProcessingTapCreationFlag_PostEffects as MTAudioProcessingTapFlags,
                tapOut.ptr,
            )
            val tap = tapOut.value
            if (status != 0 || tap == null) {
                stableRef.dispose()
                return false
            }
            val inputParams = AVMutableAudioMixInputParameters.audioMixInputParametersWithTrack(audioTrack)
            inputParams.audioTapProcessor = tap
            val mix = AVMutableAudioMix.audioMix()
            mix.inputParameters = listOf(inputParams)
            item.audioMix = mix
            CFRelease(tap)
            return true
        }
    }
}
