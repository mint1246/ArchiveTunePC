/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback.ios

import kotlin.math.abs
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.playback.api.PlaybackFailure
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.ResolvedPlaybackSource
import moe.rukamori.archivetune.spatial.SpatializerModelWeights
import moe.rukamori.archivetune.spatial.SpatializerSettings
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.setActive
import platform.AVFoundation.*
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSData
import platform.Foundation.NSLog
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimer
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * AVFoundation implementation of [IosPlaybackEngine].
 *
 * Owns `AVPlayer`, `AVAudioSession`, `MPNowPlayingInfoCenter`, and `MPRemoteCommandCenter`.
 * All transport commands and notification observers execute on the iOS main thread.
 * Signed URLs, request headers, and `NSError.userInfo` are never logged.
 */
@OptIn(ExperimentalForeignApi::class)
class AvFoundationPlaybackEngine : IosPlaybackEngine {
    override val canAdjustVolume: Boolean = true
    private val mutableState = MutableStateFlow(IosEngineState())
    override val state: StateFlow<IosEngineState> = mutableState.asStateFlow()

    private val player = AVPlayer()
    private val audioSession = AVAudioSession.sharedInstance()
    private val notificationCenter = NSNotificationCenter.defaultCenter
    private val remoteCenter = MPRemoteCommandCenter.sharedCommandCenter()
    private val nowPlaying = MPNowPlayingInfoCenter.defaultCenter()
    private val remoteScope = MainScope()

    private val globalObservers = mutableListOf<Any>()
    private val itemObservers = mutableListOf<Any>()
    private val remoteTargets = mutableListOf<Pair<MPRemoteCommand, Any>>()
    private var timeObserver: Any? = null
    private var heartbeat: NSTimer? = null
    private var currentItem: AVPlayerItem? = null
    private var currentPlaybackItem: PlaybackItem? = null
    private var generation = 0L
    private var seekGeneration = 0L
    private var pendingSeekMs: Long? = null
    private var wantsPlayback = false
    private var playbackSpeed = 1f
    private var resumeAfterInterruption = false
    private var closed = false
    private var reportedFailureGeneration = -1L
    private var reportedTimelineGeneration = -1L
    private var remoteHandlers: IosRemoteCommandHandlers? = null
    private var hasPreviousTrack = false
    private var hasNextTrack = false
    private var inBackground = false
    private var lastRemoteEnabled: Boolean? = null
    private var lastRemoteCanPrevious: Boolean? = null
    private var lastRemoteCanNext: Boolean? = null

    private var lastNowPlayingItemId: String? = null
    private var lastNowPlayingTitle: String? = null
    private var lastNowPlayingArtist: String? = null
    private var lastNowPlayingDuration = -1L
    private var lastNowPlayingRate = -1.0
    private var nowPlayingArtworkItemId: String? = null
    private var nowPlayingArtwork: MPMediaItemArtwork? = null
    private val artworkCache = LinkedHashMap<String, MPMediaItemArtwork>()
    private var pendingArtworkItem: PlaybackItem? = null
    private var pendingArtworkGeneration: Long = -1L
    private var artworkGraceTimer: NSTimer? = null
    private var expandedBufferGeneration: Long = -1L
    private var disabledVideoTracksGeneration: Long = -1L
    private val spatialTapState = IosSpatialTapState()
    private var spatialTapAttachedGeneration: Long = -1L

    init {
        inBackground = platform.UIKit.UIApplication.sharedApplication.applicationState ==
            UIApplicationState.UIApplicationStateBackground
        if (!inBackground) {
            installTimeObserver()
        }

        globalObservers += observe(AVAudioSessionInterruptionNotification, audioSession) { notice ->
            val type = number(notice, AVAudioSessionInterruptionTypeKey)?.toULong()
            when (type) {
                AVAudioSessionInterruptionTypeBegan.toULong() -> {
                    resumeAfterInterruption = wantsPlayback
                    wantsPlayback = false
                    player.pause()
                    refresh()
                }
                AVAudioSessionInterruptionTypeEnded.toULong() -> {
                    val options = number(notice, AVAudioSessionInterruptionOptionKey)?.toULong() ?: 0UL
                    val shouldResume = options and AVAudioSessionInterruptionOptionShouldResume.toULong() != 0UL
                    val resume = resumeAfterInterruption && shouldResume
                    resumeAfterInterruption = false
                    if (resume) play() else refresh()
                }
            }
        }
        globalObservers += observe(AVAudioSessionRouteChangeNotification, audioSession) { notice ->
            val reason = number(notice, AVAudioSessionRouteChangeReasonKey)?.toULong()
            if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable.toULong()) {
                resumeAfterInterruption = false
                pause()
            }
        }
        globalObservers += observe(UIApplicationDidEnterBackgroundNotification, null) {
            inBackground = true
            removeTimeObserver()
            invalidateHeartbeat()
        }
        globalObservers += observe(UIApplicationWillEnterForegroundNotification, null) {
            inBackground = false
            installTimeObserver()
            refresh()
            updateNowPlaying(force = true)
        }
        globalObservers += observe(UIApplicationDidBecomeActiveNotification, null) {
            if (inBackground) {
                inBackground = false
                installTimeObserver()
            }
            refresh()
        }
        installRemoteCommands()
        updateRemoteAvailability()
    }

    override fun bindRemoteCommands(handlers: IosRemoteCommandHandlers?) {
        if (closed) return
        remoteHandlers = handlers
        updateRemoteAvailability()
    }

    override fun updateNavigationAvailability(hasPrevious: Boolean, hasNext: Boolean) {
        if (closed) return
        if (hasPreviousTrack == hasPrevious && hasNextTrack == hasNext) return
        hasPreviousTrack = hasPrevious
        hasNextTrack = hasNext
        updateRemoteAvailability()
    }

    override fun load(item: PlaybackItem, source: ResolvedPlaybackSource, startPositionMs: Long) {
        checkOpen()
        validateIosPlaybackSource(source)?.let { throw IosPlaybackException(it) }
        val isLocalFile = source.uri.startsWith("file://", ignoreCase = true)
        val url = if (isLocalFile) {
            NSURL(string = source.uri)?.takeIf { it.isFileURL() && !it.path.isNullOrBlank() }
        } else {
            NSURL(string = source.uri)?.takeIf {
                it.scheme?.lowercase() == "https" &&
                    !it.host.isNullOrBlank() &&
                    it.user == null &&
                    it.password == null
            }
        }
        if (url == null) {
            throw IosPlaybackException(
                PlaybackFailure(
                    message = "The player requires a direct HTTPS or local file media URL.",
                    kind = PlaybackFailure.Kind.UNSUPPORTED_FORMAT,
                    recoverable = false,
                ),
            )
        }

        ++generation
        ++seekGeneration
        pendingSeekMs = null
        clearItemObservers()
        wantsPlayback = false
        resumeAfterInterruption = false
        player.pause()

        val avItem = AVPlayerItem(uRL = url).apply {
            audioTimePitchAlgorithm = pitchAlgorithmFor(playbackSpeed)
            // Start playback with a compact initial forward buffer (~1.5s / first HLS segment)
            // instead of AVFoundation's default ~5-10s buffer, then expand once audible.
            preferredForwardBufferDuration = STARTUP_FORWARD_BUFFER_SECONDS
            canUseNetworkResourcesForLiveStreamingWhilePaused = false
        }
        currentItem = avItem
        currentPlaybackItem = item
        nowPlayingArtworkItemId = null
        nowPlayingArtwork = null
        expandedBufferGeneration = -1L
        disabledVideoTracksGeneration = -1L
        artworkGraceTimer?.invalidate()
        artworkGraceTimer = null
        pendingArtworkItem = item
        pendingArtworkGeneration = generation
        spatialTapAttachedGeneration = -1L
        player.replaceCurrentItemWithPlayerItem(avItem)
        scheduleDeferredNowPlayingArtwork(expectedGeneration = generation)
        if (spatialTapState.isReadyAndEnabled()) {
            attachSpatialTapIfNeeded(avItem, expectedGeneration = generation)
        }

        val clampedStart = startPositionMs.coerceAtLeast(0L)
        val initialDuration = item.metadata.durationHintMs?.coerceAtLeast(0L) ?: 0L
        mutableState.value = IosEngineState(
            itemId = item.metadata.id,
            isPlaying = false,
            isBuffering = false,
            positionMs = clampedStart,
            bufferedPositionMs = clampedStart,
            durationMs = initialDuration,
            ended = false,
            error = null,
        )

        val expectedGeneration = generation
        itemObservers += observe(AVPlayerItemDidPlayToEndTimeNotification, avItem) {
            if (isCurrent(expectedGeneration, avItem)) {
                wantsPlayback = false
                val endPos = durationOrPosition()
                mutableState.value = mutableState.value.copy(
                    isPlaying = false,
                    isBuffering = false,
                    ended = true,
                    positionMs = endPos,
                    bufferedPositionMs = endPos,
                    error = null,
                )
                syncHeartbeat()
                updateNowPlaying(force = true)
            }
        }
        itemObservers += observe(AVPlayerItemFailedToPlayToEndTimeNotification, avItem) {
            if (isCurrent(expectedGeneration, avItem)) {
                fail(
                    PlaybackFailure(
                        message = "Playback failed. The stream may have expired or become unavailable.",
                        kind = PlaybackFailure.Kind.NETWORK,
                        recoverable = true,
                    ),
                )
            }
        }
        itemObservers += observe(AVPlayerItemPlaybackStalledNotification, avItem) {
            if (isCurrent(expectedGeneration, avItem) && wantsPlayback) {
                mutableState.value = mutableState.value.copy(isPlaying = false, isBuffering = true)
                syncHeartbeat()
                updateNowPlaying()
            }
        }

        if (clampedStart > 0L) {
            seekTo(clampedStart)
        }
        updateRemoteAvailability()
        updateNowPlaying(force = true)
        refresh()
    }

    override fun play() {
        if (closed || currentItem == null) return
        if (mutableState.value.ended) seekTo(0L)
        if (!audioSession.setCategory(AVAudioSessionCategoryPlayback, error = null) ||
            !audioSession.setActive(true, error = null)
        ) {
            fail(
                PlaybackFailure(
                    message = "Audio output could not be activated.",
                    kind = PlaybackFailure.Kind.ENGINE_UNAVAILABLE,
                    recoverable = true,
                ),
            )
            return
        }
        wantsPlayback = true
        player.play()
        player.rate = playbackSpeed
        refresh()
    }

    override fun setSpeed(speed: Float) {
        if (closed || !speed.isFinite()) return
        val nextSpeed = speed.coerceIn(IosPlaybackController.MIN_IOS_SPEED, IosPlaybackController.MAX_IOS_SPEED)
        val algorithmChanged = pitchAlgorithmFor(nextSpeed) != pitchAlgorithmFor(playbackSpeed)
        playbackSpeed = nextSpeed
        if (algorithmChanged) {
            currentItem?.audioTimePitchAlgorithm = pitchAlgorithmFor(playbackSpeed)
        }
        if (wantsPlayback) player.rate = playbackSpeed
        refresh()
    }

    override fun setVolume(volume: Float) {
        if (!closed && volume.isFinite()) player.volume = volume.coerceIn(0f, 1f)
    }

    override fun setSpatialAudio(settings: SpatializerSettings, weights: SpatializerModelWeights?) {
        if (closed) return
        spatialTapState.update(settings, weights)
        val activeItem = currentItem
        if (activeItem != null && spatialTapState.isReadyAndEnabled() && spatialTapAttachedGeneration != generation) {
            attachSpatialTapIfNeeded(activeItem, expectedGeneration = generation)
        }
    }

    private fun attachSpatialTapIfNeeded(avItem: AVPlayerItem, expectedGeneration: Long) {
        if (spatialTapAttachedGeneration == expectedGeneration) return
        IosSpatialAudioTap.attachAsync(
            item = avItem,
            state = spatialTapState,
            isStillCurrent = { !closed && isCurrent(expectedGeneration, avItem) },
            onAttached = { spatialTapAttachedGeneration = expectedGeneration },
        )
    }

    override fun pause() {
        if (closed) return
        wantsPlayback = false
        resumeAfterInterruption = false
        player.pause()
        refresh()
    }

    override fun seekTo(positionMs: Long) {
        if (closed || currentItem == null) return
        val duration = mutableState.value.durationMs
        val target = positionMs.coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        mutableState.value = mutableState.value.copy(
            ended = false,
            positionMs = target,
            bufferedPositionMs = target,
            error = null,
        )
        val expectedGeneration = generation
        val expectedSeek = ++seekGeneration
        pendingSeekMs = target
        player.seekToTime(CMTimeMakeWithSeconds(target / 1000.0, 600)) { _ ->
            if (!closed && expectedGeneration == generation && expectedSeek == seekGeneration) {
                pendingSeekMs = null
                refresh()
            }
        }
        updateNowPlaying(force = true)
    }

    override fun stop() {
        if (closed) return
        ++generation
        ++seekGeneration
        pendingSeekMs = null
        wantsPlayback = false
        resumeAfterInterruption = false
        clearItemObservers()
        artworkGraceTimer?.invalidate()
        artworkGraceTimer = null
        pendingArtworkItem = null
        pendingArtworkGeneration = -1L
        expandedBufferGeneration = -1L
        disabledVideoTracksGeneration = -1L
        invalidateHeartbeat()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        currentItem = null
        currentPlaybackItem = null
        mutableState.value = IosEngineState()
        updateRemoteAvailability()
        clearNowPlaying()
    }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        invalidateHeartbeat()
        removeTimeObserver()
        globalObservers.forEach { notificationCenter.removeObserver(it) }
        globalObservers.clear()
        remoteTargets.forEach { (command, target) -> command.removeTarget(target) }
        remoteTargets.clear()
        remoteHandlers = null
        artworkCache.clear()
        remoteScope.cancel()
        audioSession.setActive(false, error = null)
    }

    private fun checkOpen() {
        check(!closed) { "The iOS player is closed." }
    }

    private fun isCurrent(expected: Long, item: AVPlayerItem): Boolean =
        !closed && generation == expected && currentItem == item

    private fun clearItemObservers() {
        itemObservers.forEach { notificationCenter.removeObserver(it) }
        itemObservers.clear()
    }

    private fun observe(name: String?, owner: Any?, block: (NSNotification) -> Unit): Any =
        notificationCenter.addObserverForName(name, `object` = owner, queue = NSOperationQueue.mainQueue) { notice ->
            notice?.let(block)
        }

    private fun number(notice: NSNotification, key: String?): ULong? =
        (notice.userInfo?.get(key) as? NSNumber)?.unsignedLongLongValue

    private fun durationOrPosition(): Long =
        mutableState.value.durationMs.takeIf { it > 0L } ?: mutableState.value.positionMs

    private fun fail(failure: PlaybackFailure) {
        wantsPlayback = false
        player.pause()
        mutableState.value = mutableState.value.copy(
            isPlaying = false,
            isBuffering = false,
            error = failure,
        )
        syncHeartbeat()
        updateNowPlaying(force = true)
    }

    private fun installTimeObserver() {
        if (closed || inBackground || timeObserver != null) return
        timeObserver = player.addPeriodicTimeObserverForInterval(
            CMTimeMake(1, 2),
            queue = null,
        ) { time -> refresh(observedTime = time) }
    }

    private fun removeTimeObserver() {
        timeObserver?.let { player.removeTimeObserver(it) }
        timeObserver = null
    }

    private fun invalidateHeartbeat() {
        heartbeat?.invalidate()
        heartbeat = null
    }

    private fun syncHeartbeat() {
        val current = mutableState.value
        val needsHeartbeat = !closed &&
            !inBackground &&
            currentItem != null &&
            wantsPlayback &&
            !current.isPlaying &&
            !current.ended &&
            current.error == null
        if (needsHeartbeat) {
            if (heartbeat == null) {
                heartbeat = NSTimer.scheduledTimerWithTimeInterval(
                    STARTUP_HEARTBEAT_INTERVAL_SECONDS,
                    repeats = true,
                ) { _ ->
                    if (!closed && currentItem != null) refresh() else invalidateHeartbeat()
                }
            }
        } else {
            invalidateHeartbeat()
        }
    }

    private fun pitchAlgorithmFor(speed: Float): AVAudioTimePitchAlgorithm =
        if (abs(speed - 1f) > 0.01f) AVAudioTimePitchAlgorithmSpectral
        else AVAudioTimePitchAlgorithmTimeDomain

    private fun refresh(observedTime: CValue<CMTime>? = null) {
        if (closed) return
        val item = currentItem ?: return
        val itemStatus = item.status
        if (itemStatus == AVPlayerItemStatusFailed || player.status == AVPlayerStatusFailed) {
            if (reportedFailureGeneration != generation) {
                reportedFailureGeneration = generation
                val failure = item.error ?: player.error
                // Deliberately exclude userInfo/description: those can contain signed URLs.
                println("ArchiveTune AVPlayer failure: domain=${failure?.domain}, code=${failure?.code}")
            }
            fail(
                PlaybackFailure(
                    message = "Playback failed. Try resolving this song again.",
                    kind = PlaybackFailure.Kind.ENGINE,
                    recoverable = true,
                ),
            )
            return
        }
        val old = mutableState.value
        val itemReady = itemStatus == AVPlayerItemStatusReadyToPlay
        val audible = wantsPlayback && !old.ended && old.error == null &&
            player.timeControlStatus == AVPlayerTimeControlStatusPlaying && player.rate > 0f

        // Avoid calling synchronous FigPlaybackItem CMTime getters on the main thread while
        // AVPlayerItem is still loading/stalling, as MediaToolbox can hold its internal mutex
        // during audio-queue startup and block the UI run loop.
        val duration = if (itemReady && (reportedTimelineGeneration != generation || old.durationMs <= 0L)) {
            val measuredDuration = CMTimeGetSeconds(item.duration)
            if (measuredDuration.isFinite() && measuredDuration > 0) {
                if (reportedTimelineGeneration != generation) {
                    reportedTimelineGeneration = generation
                    val raw = item.duration.useContents { "value=$value timescale=$timescale flags=$flags" }
                    // Use %s (not %@): Kotlin/Native bridges varargs String to C char*, not NSString*.
                    NSLog(
                        "%s",
                        "ArchiveTune media timeline: $raw seconds=$measuredDuration metadataMs=${currentPlaybackItem?.metadata?.durationHintMs}",
                    )
                }
                (measuredDuration * 1000).toLong()
            } else {
                old.durationMs
            }
        } else {
            old.durationMs
        }

        val position = when {
            pendingSeekMs != null -> pendingSeekMs!!
            observedTime != null -> {
                val sec = CMTimeGetSeconds(observedTime)
                if (sec.isFinite() && sec >= 0) (sec * 1000).toLong() else old.positionMs
            }
            itemReady && audible -> {
                val sec = CMTimeGetSeconds(player.currentTime())
                if (sec.isFinite() && sec >= 0) (sec * 1000).toLong() else old.positionMs
            }
            else -> old.positionMs
        }

        if (itemReady && disabledVideoTracksGeneration != generation) {
            disabledVideoTracksGeneration = generation
            // Defense-in-depth: never decode video tracks even if a muxed stream slips through.
            item.tracks.forEach { rawTrack ->
                val playerTrack = rawTrack as? AVPlayerItemTrack ?: return@forEach
                if (playerTrack.assetTrack?.mediaType == AVMediaTypeVideo && playerTrack.enabled) {
                    playerTrack.enabled = false
                }
            }
        }

        if (audible) {
            if (expandedBufferGeneration != generation) {
                expandedBufferGeneration = generation
                item.preferredForwardBufferDuration = STEADY_FORWARD_BUFFER_SECONDS
            }
            flushDeferredNowPlayingArtwork()
        }
        val safePosition = position.coerceAtLeast(0L)
        mutableState.value = old.copy(
            positionMs = safePosition,
            bufferedPositionMs = safePosition,
            durationMs = duration.coerceAtLeast(0L),
            isPlaying = audible,
            isBuffering = wantsPlayback && !old.ended && old.error == null && !audible,
        )
        syncHeartbeat()
        updateNowPlaying()
    }

    private fun installRemoteCommands() {
        install(remoteCenter.playCommand) { _ ->
            remoteHandlers?.onPlay?.invoke() ?: play()
        }
        install(remoteCenter.pauseCommand) { _ ->
            remoteHandlers?.onPause?.invoke() ?: pause()
        }
        install(remoteCenter.togglePlayPauseCommand) { _ ->
            remoteHandlers?.onTogglePlayPause?.invoke() ?: if (wantsPlayback) pause() else play()
        }
        install(remoteCenter.nextTrackCommand) { _ ->
            remoteHandlers?.onNext?.invoke()
        }
        install(remoteCenter.previousTrackCommand) { _ ->
            remoteHandlers?.onPrevious?.invoke()
        }
        install(remoteCenter.changePlaybackPositionCommand) { event ->
            (event as? MPChangePlaybackPositionCommandEvent)?.let {
                if (it.positionTime.isFinite()) {
                    val targetMs = (it.positionTime * 1000).toLong()
                    remoteHandlers?.onSeekTo?.invoke(targetMs) ?: seekTo(targetMs)
                }
            }
        }
    }

    private fun install(command: MPRemoteCommand, operation: (MPRemoteCommandEvent) -> Unit) {
        val token = command.addTargetWithHandler { event ->
            if (closed || currentItem == null || event == null) {
                MPRemoteCommandHandlerStatusCommandFailed
            } else {
                remoteScope.launch {
                    if (!closed && currentItem != null) operation(event)
                }
                MPRemoteCommandHandlerStatusSuccess
            }
        }
        remoteTargets += command to token
    }

    private fun updateRemoteAvailability() {
        val enabled = !closed && currentItem != null
        val canNext = enabled && remoteHandlers != null && hasNextTrack
        val canPrevious = enabled && remoteHandlers != null && hasPreviousTrack
        if (lastRemoteEnabled == enabled && lastRemoteCanPrevious == canPrevious && lastRemoteCanNext == canNext) {
            return
        }
        lastRemoteEnabled = enabled
        lastRemoteCanPrevious = canPrevious
        lastRemoteCanNext = canNext
        remoteCenter.playCommand.enabled = enabled
        remoteCenter.pauseCommand.enabled = enabled
        remoteCenter.togglePlayPauseCommand.enabled = enabled
        remoteCenter.changePlaybackPositionCommand.enabled = enabled
        remoteCenter.nextTrackCommand.enabled = canNext
        remoteCenter.previousTrackCommand.enabled = canPrevious
    }

    private fun clearNowPlaying() {
        nowPlaying.nowPlayingInfo = null
        lastNowPlayingItemId = null
        lastNowPlayingTitle = null
        lastNowPlayingArtist = null
        lastNowPlayingDuration = -1L
        lastNowPlayingRate = -1.0
        nowPlayingArtworkItemId = null
        nowPlayingArtwork = null
    }

    private fun scheduleDeferredNowPlayingArtwork(expectedGeneration: Long) {
        artworkGraceTimer?.invalidate()
        artworkGraceTimer = NSTimer.scheduledTimerWithTimeInterval(
            ARTWORK_DEFER_GRACE_SECONDS,
            repeats = false,
        ) { _ ->
            if (!closed && generation == expectedGeneration) {
                flushDeferredNowPlayingArtwork()
            }
        }
    }

    private fun flushDeferredNowPlayingArtwork() {
        val item = pendingArtworkItem ?: return
        val expectedGeneration = pendingArtworkGeneration
        pendingArtworkItem = null
        pendingArtworkGeneration = -1L
        artworkGraceTimer?.invalidate()
        artworkGraceTimer = null
        if (!closed && generation == expectedGeneration) {
            loadNowPlayingArtwork(expectedGeneration = expectedGeneration, item = item)
        }
    }

    private fun loadNowPlayingArtwork(expectedGeneration: Long, item: PlaybackItem) {
        val rawArtUri = item.metadata.artworkUri?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return
        val artUri = sizedArtworkUrl(rawArtUri)
        val itemId = item.metadata.id
        artworkCache.remove(artUri)?.let { cached ->
            artworkCache[artUri] = cached
            if (!closed && generation == expectedGeneration && currentPlaybackItem?.metadata?.id == itemId) {
                nowPlayingArtworkItemId = itemId
                nowPlayingArtwork = cached
                updateNowPlaying(force = true)
            }
            return
        }
        val url = NSURL(string = artUri) ?: return
        NSURLSession.sharedSession.dataTaskWithURL(
            url = url,
            completionHandler = { data, _, _ ->
                val image = data?.let { UIImage.imageWithData(it) } ?: return@dataTaskWithURL
                val artwork = MPMediaItemArtwork(boundsSize = image.size, requestHandler = { _ -> image })
                dispatch_async(dispatch_get_main_queue()) {
                    if (closed) return@dispatch_async
                    artworkCache.remove(artUri)
                    artworkCache[artUri] = artwork
                    while (artworkCache.size > MAX_ARTWORK_CACHE_ENTRIES) {
                        val oldest = artworkCache.entries.firstOrNull()?.key ?: break
                        artworkCache.remove(oldest)
                    }
                    if (generation == expectedGeneration && currentPlaybackItem?.metadata?.id == itemId) {
                        nowPlayingArtworkItemId = itemId
                        nowPlayingArtwork = artwork
                        updateNowPlaying(force = true)
                    }
                }
            },
        ).resume()
    }

    private fun sizedArtworkUrl(rawUrl: String): String {
        val lower = rawUrl.lowercase()
        if (!lower.contains("googleusercontent.com") && !lower.contains("ggpht.com")) return rawUrl
        val whMatch = GOOGLE_ART_WH_REGEX.find(rawUrl)
        if (whMatch != null) {
            val w = whMatch.groupValues[1].toIntOrNull() ?: return rawUrl
            val h = whMatch.groupValues[2].toIntOrNull() ?: return rawUrl
            if (w > NOW_PLAYING_ARTWORK_PX || h > NOW_PLAYING_ARTWORK_PX) {
                return rawUrl.replaceRange(whMatch.range, "=w$NOW_PLAYING_ARTWORK_PX-h$NOW_PLAYING_ARTWORK_PX")
            }
            return rawUrl
        }
        val sMatch = GOOGLE_ART_S_REGEX.find(rawUrl)
        if (sMatch != null) {
            val s = sMatch.groupValues[1].toIntOrNull() ?: return rawUrl
            if (s > NOW_PLAYING_ARTWORK_PX) {
                return rawUrl.replaceRange(sMatch.range, "=w$NOW_PLAYING_ARTWORK_PX-h$NOW_PLAYING_ARTWORK_PX")
            }
        }
        return rawUrl
    }

    private fun updateNowPlaying(force: Boolean = false) {
        val current = state.value
        val metadata = currentPlaybackItem?.metadata ?: return clearNowPlaying()
        val playbackRate = if (current.isPlaying) playbackSpeed.toDouble() else 0.0
        val artist = metadata.artistText
        // Omit elapsed seconds from the guard: iOS extrapolates time from elapsed + rate.
        if (!force &&
            lastNowPlayingItemId == metadata.id &&
            lastNowPlayingTitle == metadata.title &&
            lastNowPlayingArtist == artist &&
            lastNowPlayingDuration == current.durationMs &&
            lastNowPlayingRate == playbackRate
        ) {
            return
        }
        val info = mutableMapOf<Any?, Any>(
            MPMediaItemPropertyTitle to metadata.title,
            MPMediaItemPropertyArtist to artist,
            MPNowPlayingInfoPropertyElapsedPlaybackTime to (current.positionMs / 1000.0),
            MPNowPlayingInfoPropertyPlaybackRate to playbackRate,
            MPNowPlayingInfoPropertyDefaultPlaybackRate to 1.0,
        )
        metadata.album?.title?.takeIf(String::isNotBlank)?.let {
            info[MPMediaItemPropertyAlbumTitle] = it
        }
        if (nowPlayingArtworkItemId == metadata.id) {
            nowPlayingArtwork?.let { info[MPMediaItemPropertyArtwork] = it }
        }
        if (current.durationMs > 0L) {
            info[MPMediaItemPropertyPlaybackDuration] = current.durationMs / 1000.0
        }
        nowPlaying.nowPlayingInfo = info
        lastNowPlayingItemId = metadata.id
        lastNowPlayingTitle = metadata.title
        lastNowPlayingArtist = artist
        lastNowPlayingDuration = current.durationMs
        lastNowPlayingRate = playbackRate
    }

    private companion object {
        const val STARTUP_FORWARD_BUFFER_SECONDS: Double = 1.5
        const val STEADY_FORWARD_BUFFER_SECONDS: Double = 90.0
        const val ARTWORK_DEFER_GRACE_SECONDS: Double = 2.5
        const val STARTUP_HEARTBEAT_INTERVAL_SECONDS: Double = 0.2
        const val MAX_ARTWORK_CACHE_ENTRIES: Int = 8
        const val NOW_PLAYING_ARTWORK_PX: Int = 360
        val GOOGLE_ART_WH_REGEX = Regex("=w(\\d+)-h(\\d+)")
        val GOOGLE_ART_S_REGEX = Regex("=s(\\d+)(?=[-a-zA-Z0-9]*$)")
    }
}
