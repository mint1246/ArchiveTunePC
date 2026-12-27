/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.audio

import android.media.audiofx.Visualizer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import moe.rukamori.archivetune.LocalPlayerConnection
import moe.rukamori.archivetune.constants.BeatSyncedVisualsEnabledKey
import moe.rukamori.archivetune.constants.BeatSyncedVisualsIntensityKey
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.sdk.audio.BeatEnergyDetector
import moe.rukamori.archivetune.sdk.audio.sampleBeatTimeline
import moe.rukamori.archivetune.utils.rememberPreference

private const val BEAT_PULSE_FRAME_INTERVAL_NANOS = 1_000_000_000L / 30L

internal class AndroidBeatSyncController private constructor(
    private val visualizer: Visualizer,
    private val detector: BeatEnergyDetector,
) : AutoCloseable {
    private val beatEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val beats = beatEvents.asSharedFlow()

    fun start() {
        val rate = Visualizer.getMaxCaptureRate().coerceAtMost(20_000)
        visualizer.captureSize = Visualizer.getCaptureSizeRange().last()
        visualizer.setDataCaptureListener(
            object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(
                    visualizer: Visualizer?,
                    waveform: ByteArray?,
                    samplingRate: Int,
                ) = Unit

                override fun onFftDataCapture(
                    visualizer: Visualizer?,
                    fft: ByteArray?,
                    samplingRate: Int,
                ) {
                    if (fft != null && detector.acceptFft(fft, samplingRate, android.os.SystemClock.elapsedRealtime())) {
                        beatEvents.tryEmit(Unit)
                    }
                }
            },
            rate,
            false,
            true,
        )
        visualizer.enabled = true
    }

    override fun close() {
        runCatching { visualizer.enabled = false }
        runCatching { visualizer.release() }
    }

    companion object {
        fun create(audioSessionId: Int): AndroidBeatSyncController? {
            if (audioSessionId <= 0) return null
            return runCatching {
                AndroidBeatSyncController(
                    visualizer = Visualizer(audioSessionId),
                    detector = BeatEnergyDetector(),
                )
            }.getOrNull()
        }
    }
}

val LocalAndroidBeatPulse = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

@Composable
private fun rememberBeatLifecycleStarted(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isStarted = true
                Lifecycle.Event.ON_STOP -> isStarted = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return isStarted
}

@Composable
fun rememberAndroidBeatPulseState(
    audioSessionId: Int,
    enabled: Boolean,
    intensity: Float,
): State<Float> {
    val isStarted = rememberBeatLifecycleStarted()
    val effectiveEnabled = enabled && isStarted
    val pulse = remember { Animatable(0f) }
    val controller =
        remember(audioSessionId, effectiveEnabled) {
            if (effectiveEnabled) AndroidBeatSyncController.create(audioSessionId) else null
        }

    DisposableEffect(controller) {
        if (controller != null) runCatching { controller.start() }
        onDispose { controller?.close() }
    }

    LaunchedEffect(controller, intensity) {
        if (controller == null) {
            pulse.snapTo(0f)
            return@LaunchedEffect
        }
        controller.beats.collectLatest {
            pulse.snapTo(intensity.coerceIn(0f, 1f))
            pulse.animateTo(0f, animationSpec = tween(durationMillis = 390))
        }
    }
    return pulse.asState()
}

@Composable
fun rememberAndroidBeatPulse(
    audioSessionId: Int,
    enabled: Boolean,
    intensity: Float,
): Float = rememberAndroidBeatPulseState(audioSessionId, enabled, intensity).value

@Composable
fun rememberPlayerBeatPulseState(
    isPlaying: Boolean,
    enabledOverride: Boolean = true,
    playerConnectionOverride: PlayerConnection? = null,
): State<Float> {
    val playerConnection = playerConnectionOverride ?: LocalPlayerConnection.current
    if (playerConnection == null) {
        return remember { mutableFloatStateOf(0f) }
    }
    val isStarted = rememberBeatLifecycleStarted()
    val enabled by rememberPreference(BeatSyncedVisualsEnabledKey, true)
    val intensity by rememberPreference(BeatSyncedVisualsIntensityKey, 0.75f)
    val effectiveEnabled = enabled && enabledOverride && isStarted
    val beatGrid by playerConnection.service.currentBeatAnalysis.collectAsState()
    val analyzedPulseState =
        produceState(
            initialValue = 0f,
            beatGrid,
            isPlaying,
            effectiveEnabled,
            intensity,
        ) {
            if (!effectiveEnabled || !isPlaying || beatGrid == null) {
                value = 0f
                return@produceState
            }
            val analysis = beatGrid?.analysis
            if (analysis == null) {
                value = 0f
                return@produceState
            }
            val clampedIntensity = intensity.coerceIn(0f, 1f)
            var lastSampledNanos = 0L
            while (isActive) {
                withFrameNanos { now ->
                    if (lastSampledNanos == 0L || now - lastSampledNanos >= BEAT_PULSE_FRAME_INTERVAL_NANOS) {
                        lastSampledNanos = now
                        value =
                            sampleBeatTimeline(
                                beatsSeconds = analysis.beatsSeconds,
                                positionMs = playerConnection.player.currentPosition.toDouble(),
                            ).pulse * clampedIntensity
                    }
                }
            }
        }
    val liveFallbackState = rememberAndroidBeatPulseState(
        audioSessionId = playerConnection.player.audioSessionId,
        enabled = effectiveEnabled && isPlaying && beatGrid == null,
        intensity = intensity,
    )
    return remember(beatGrid, analyzedPulseState, liveFallbackState) {
        derivedStateOf {
            if (beatGrid != null) analyzedPulseState.value else liveFallbackState.value
        }
    }
}

@Composable
fun rememberPlayerBeatPulse(
    isPlaying: Boolean,
    enabledOverride: Boolean = true,
    playerConnectionOverride: PlayerConnection? = null,
): Float =
    rememberPlayerBeatPulseState(
        isPlaying = isPlaying,
        enabledOverride = enabledOverride,
        playerConnectionOverride = playerConnectionOverride,
    ).value
