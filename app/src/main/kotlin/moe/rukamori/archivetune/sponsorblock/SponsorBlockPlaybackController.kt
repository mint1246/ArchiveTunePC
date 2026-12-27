/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.sponsorblock

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.sponsorblock.core.SponsorBlockRange
import moe.rukamori.archivetune.sponsorblock.core.SponsorBlockSkipPlanner
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SponsorBlockPlaybackController
    @Inject
    constructor(
        private val observeSettings: ObserveSponsorBlockSettingsUseCase,
        private val getSegments: GetSponsorBlockSegmentsUseCase,
    ) {
        private val currentMediaId = MutableStateFlow<String?>(null)
        private val playbackWakeup = Channel<Unit>(Channel.CONFLATED)
        private var attachedPlayer: Player? = null
        private var observationJob: Job? = null

        private val playerListener =
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) {
                    currentMediaId.value = mediaItem.normalizedMediaId()
                    playbackWakeup.trySend(Unit)
                }

                override fun onTimelineChanged(
                    timeline: androidx.media3.common.Timeline,
                    reason: Int,
                ) {
                    currentMediaId.value = attachedPlayer?.currentMediaItem.normalizedMediaId()
                    playbackWakeup.trySend(Unit)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playbackWakeup.trySend(Unit)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    playbackWakeup.trySend(Unit)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    playbackWakeup.trySend(Unit)
                }

                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    playbackWakeup.trySend(Unit)
                }
            }

        fun attach(
            player: Player,
            scope: CoroutineScope,
        ) {
            if (attachedPlayer === player && observationJob?.isActive == true) return
            detach()

            attachedPlayer = player
            currentMediaId.value = player.currentMediaItem.normalizedMediaId()
            player.addListener(playerListener)
            observationJob =
                scope.launch {
                    try {
                        combine(
                            observeSettings(),
                            currentMediaId,
                        ) { settings, mediaId -> settings to mediaId }
                            .collectLatest { (settings, mediaId) ->
                                val activeMediaId = mediaId ?: return@collectLatest
                                if (!settings.enabled || settings.categories.isEmpty()) return@collectLatest

                                val segments =
                                    try {
                                        getSegments(activeMediaId, settings)
                                    } catch (cancellation: CancellationException) {
                                        throw cancellation
                                    } catch (throwable: Throwable) {
                                        Timber
                                            .tag(TAG)
                                            .w(throwable, "SponsorBlock segment lookup failed")
                                        return@collectLatest
                                    }
                                if (segments.isEmpty() || currentMediaId.value != activeMediaId) {
                                    return@collectLatest
                                }

                                monitorPlayback(
                                    player = player,
                                    mediaId = activeMediaId,
                                    segments = segments,
                                )
                            }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (throwable: Throwable) {
                        Timber.tag(TAG).w(throwable, "SponsorBlock settings observation failed")
                    }
                }
        }

        fun detach() {
            observationJob?.cancel()
            observationJob = null
            attachedPlayer?.removeListener(playerListener)
            attachedPlayer = null
            currentMediaId.value = null
        }

        private suspend fun monitorPlayback(
            player: Player,
            mediaId: String,
            segments: List<SponsorBlockSegment>,
        ) {
            val orderedSegments = segments.sortedBy { it.startMs }
            val planner = SponsorBlockSkipPlanner(orderedSegments.map { SponsorBlockRange(it.startMs, it.endMs) })
            while (
                currentCoroutineContext().isActive &&
                attachedPlayer === player &&
                player.currentMediaItem.normalizedMediaId() == mediaId
            ) {
                if (!player.isPlaying || player.playbackState != Player.STATE_READY) {
                    playbackWakeup.receive()
                    continue
                }

                val positionMs = player.currentPosition.coerceAtLeast(0L)
                val knownDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                val target = planner.targetPosition(positionMs, knownDuration)
                if (target != null) {
                    player.seekTo(target)
                    withTimeoutOrNull(MIN_WATCH_DELAY_MILLIS) { playbackWakeup.receive() }
                    continue
                }

                val nextSegment = orderedSegments.firstOrNull { it.startMs > positionMs }
                if (nextSegment == null) {
                    // No further segments ahead on this track; wait until seek/media/state change.
                    playbackWakeup.receive()
                    continue
                }

                val speed = player.playbackParameters.speed.coerceIn(0.25f, 4f)
                val delayMs =
                    (((nextSegment.startMs - positionMs) / speed).toLong())
                        .coerceIn(MIN_WATCH_DELAY_MILLIS, MAX_WATCH_DELAY_MILLIS)
                withTimeoutOrNull(delayMs) { playbackWakeup.receive() }
            }
        }

        private fun MediaItem?.normalizedMediaId(): String? =
            this
                ?.mediaId
                ?.trim()
                ?.takeIf(String::isNotEmpty)

        private companion object {
            const val TAG = "SponsorBlock"
            const val MIN_WATCH_DELAY_MILLIS = 150L
            const val MAX_WATCH_DELAY_MILLIS = 5_000L
        }
    }
