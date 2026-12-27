/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.social

import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.extensions.metadata
import moe.rukamori.archivetune.extensions.toMediaItem
import moe.rukamori.archivetune.extensions.togglePlayPause
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.playback.queues.ListQueue
import moe.rukamori.archivetune.playback.queues.Queue

internal data class AndroidDeviceAutoSelectionState(
    val connectedDeviceId: String? = null,
    val userChoseLocalOverDeviceId: String? = null,
    val wasLocalPlaying: Boolean = false,
)

internal fun reduceActiveAndroidRemoteDeviceSelection(
    previous: AndroidDeviceAutoSelectionState,
    devices: List<SocialDevice>,
    ownDeviceId: String,
    localIsPlaying: Boolean,
): Pair<AndroidDeviceAutoSelectionState, SocialDevice?> {
    val otherDevices = devices.filter { it.deviceId != ownDeviceId }
    val localJustStartedPlaying = localIsPlaying && !previous.wasLocalPlaying

    var connectedId = previous.connectedDeviceId?.takeIf { id ->
        otherDevices.any { it.deviceId == id }
    }
    val suppressedId = previous.userChoseLocalOverDeviceId?.takeIf { id ->
        otherDevices.any { it.deviceId == id && it.playback.isPlaying && !it.playback.songId.isNullOrBlank() }
    }

    if (localJustStartedPlaying && connectedId != null) {
        connectedId = null
    }

    if (connectedId != null) {
        val active = otherDevices.firstOrNull { it.deviceId == connectedId }
        if (active != null) {
            return AndroidDeviceAutoSelectionState(
                connectedDeviceId = connectedId,
                userChoseLocalOverDeviceId = null,
                wasLocalPlaying = localIsPlaying,
            ) to active
        }
    }

    if (!localIsPlaying) {
        val activeCandidate = otherDevices
            .filter { it.playback.isPlaying && !it.playback.songId.isNullOrBlank() }
            .maxByOrNull { maxOf(it.playback.updatedAt, it.receivedAtLocalMs) }
        if (activeCandidate != null && activeCandidate.deviceId != suppressedId) {
            return AndroidDeviceAutoSelectionState(
                connectedDeviceId = activeCandidate.deviceId,
                userChoseLocalOverDeviceId = null,
                wasLocalPlaying = false,
            ) to activeCandidate
        }
    }

    return AndroidDeviceAutoSelectionState(
        connectedDeviceId = null,
        userChoseLocalOverDeviceId = suppressedId,
        wasLocalPlaying = localIsPlaying,
    ) to null
}

/**
 * Bridges Android playback with Discord-authenticated ArchiveTune devices so the main player bar
 * and expanded player seamlessly reflect and control whichever device is active (auto-attaching
 * when another device is actively playing, or staying attached once connected).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidDeviceRemoteController(
    context: Context,
    private val scope: CoroutineScope,
    private val social: AndroidSocialManager,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val ownDeviceName: String = detectAndroidDeviceName(appContext)

    private val selectionLock = Any()
    private var selectionState = AndroidDeviceAutoSelectionState()
    private val playerConnectionFlow = MutableStateFlow<PlayerConnection?>(null)
    private val isForeground = MutableStateFlow(true)
    private val publishMutex = Mutex()
    private var cachedQueueKey: QueueCacheKey? = null
    private var cachedSharedQueue: SocialSharedQueue? = null

    fun setForegroundState(foreground: Boolean) {
        isForeground.value = foreground
    }

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    private val _activeRemoteDevice = MutableStateFlow<SocialDevice?>(null)
    val activeRemoteDevice: StateFlow<SocialDevice?> = _activeRemoteDevice.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    @Volatile
    private var playerConnection: PlayerConnection? = null
    private var publishJob: Job? = null
    private var pendingRemotePlayJob: Job? = null
    private val jobs = mutableListOf<Job>()

    init {
        jobs += scope.launch { observeIncomingCommands() }
        jobs += scope.launch { observeActiveDeviceSelection() }
    }

    fun attachPlayerConnection(connection: PlayerConnection?) {
        playerConnection?.remoteQueueInterceptor = null
        playerConnection = connection
        connection?.remoteQueueInterceptor = ::tryPlayQueueOnActiveRemote
        playerConnectionFlow.value = connection
        publishJob?.cancel()
        if (connection == null) {
            social.publishDeviceState(SocialDevicePlaybackState(updatedAt = System.currentTimeMillis()))
            return
        }
        publishJob = scope.launch { observeAndPublishLocalPlayback(connection) }
    }

    fun selectDevice(deviceId: String?) {
        val target = deviceId?.takeIf { it.isNotBlank() && it != social.ownDeviceId }
        if (target == null) {
            selectLocalDevice()
            return
        }
        val state = social.state.value
        val device = state.devices.firstOrNull { it.deviceId == target && it.deviceId != state.ownDeviceId }
        synchronized(selectionLock) {
            selectionState = selectionState.copy(
                connectedDeviceId = target,
                userChoseLocalOverDeviceId = null,
            )
        }
        _selectedDeviceId.value = target
        _activeRemoteDevice.value = device
        _statusMessage.value = null
    }

    fun selectLocalDevice() {
        val currentDevices = social.state.value.devices
        val ownId = social.ownDeviceId
        synchronized(selectionLock) {
            val activeId = selectionState.connectedDeviceId
                ?: currentDevices
                    .filter { it.deviceId != ownId && it.playback.isPlaying && !it.playback.songId.isNullOrBlank() }
                    .maxByOrNull { maxOf(it.playback.updatedAt, it.receivedAtLocalMs) }
                    ?.deviceId
            selectionState = selectionState.copy(
                connectedDeviceId = null,
                userChoseLocalOverDeviceId = activeId,
            )
        }
        _selectedDeviceId.value = null
        _activeRemoteDevice.value = null
        _statusMessage.value = null
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    suspend fun togglePlayPause(device: SocialDevice): Result<Unit> {
        val action = if (device.playback.isPlaying) {
            SocialDeviceCommandAction.PAUSE
        } else {
            SocialDeviceCommandAction.PLAY
        }
        return sendCommand(device.deviceId, action)
    }

    suspend fun skipNext(deviceId: String): Result<Unit> =
        sendCommand(deviceId, SocialDeviceCommandAction.NEXT)

    suspend fun skipPrevious(deviceId: String): Result<Unit> =
        sendCommand(deviceId, SocialDeviceCommandAction.PREVIOUS)

    suspend fun seekTo(deviceId: String, positionMs: Long): Result<Unit> =
        sendCommand(deviceId, SocialDeviceCommandAction.SEEK, positionMs = positionMs.coerceAtLeast(0L))

    suspend fun setVolume(deviceId: String, volume: Float): Result<Unit> =
        sendCommand(deviceId, SocialDeviceCommandAction.SET_VOLUME, volume = volume.coerceIn(0f, 1f))

    suspend fun setShuffle(deviceId: String, enabled: Boolean): Result<Unit> =
        sendCommand(deviceId, SocialDeviceCommandAction.SET_SHUFFLE, shuffleEnabled = enabled)

    suspend fun cycleRepeat(device: SocialDevice): Result<Unit> {
        val next = when (device.playback.repeatMode ?: SocialDeviceRepeatMode.OFF) {
            SocialDeviceRepeatMode.OFF -> SocialDeviceRepeatMode.ALL
            SocialDeviceRepeatMode.ALL -> SocialDeviceRepeatMode.ONE
            SocialDeviceRepeatMode.ONE -> SocialDeviceRepeatMode.OFF
        }
        return sendCommand(device.deviceId, SocialDeviceCommandAction.SET_REPEAT, repeatMode = next)
    }

    suspend fun jumpToQueueIndex(
        deviceId: String,
        queueIndex: Int,
        song: SocialSharedSong? = null,
    ): Result<Unit> = sendCommand(
        targetDeviceId = deviceId,
        action = SocialDeviceCommandAction.JUMP_TO_INDEX,
        queueIndex = queueIndex.coerceAtLeast(0),
        song = song,
    )

    fun launchJumpToQueueIndex(
        deviceId: String,
        queueIndex: Int,
        song: SocialSharedSong? = null,
    ) {
        scope.launch { jumpToQueueIndex(deviceId, queueIndex, song) }
    }

    /**
     * Spotify Connect style: when controlling another device, picking a song/album/playlist
     * sends the queue straight to that remote device instead of hijacking local playback.
     */
    private fun tryPlayQueueOnActiveRemote(queue: Queue): Boolean {
        val remote = _activeRemoteDevice.value ?: return false
        pendingRemotePlayJob?.cancel()
        pendingRemotePlayJob = scope.launch {
            val resolved = runCatching {
                withContext(Dispatchers.IO) { queue.getInitialStatus() }
            }.getOrNull()
            val sharedQueue = resolved?.let { status ->
                buildSocialSharedQueue(
                    title = status.title,
                    metadata = status.items.map { it.metadata },
                    currentIndex = status.mediaItemIndex,
                    maxSongs = MAX_DEVICE_SYNC_QUEUE_SONGS,
                )
            } ?: queue.preloadItem?.toSocialSharedSongOrNull()?.let { preload ->
                SocialSharedQueue(title = preload.title, songs = listOf(preload), currentIndex = 0)
            }
            if (sharedQueue == null) {
                // Purely local audio files cannot play on another device; switch cleanly to local.
                selectLocalDevice()
                withContext(Dispatchers.Main.immediate) {
                    playerConnection?.service?.playQueue(queue)
                }
                return@launch
            }
            sendCommand(
                targetDeviceId = remote.deviceId,
                action = SocialDeviceCommandAction.PLAY_QUEUE,
                positionMs = (resolved?.position ?: 0L).coerceAtLeast(0L),
                autoPlay = true,
                queue = sharedQueue,
            )
        }
        return true
    }

    fun launchTogglePlayPause(device: SocialDevice) {
        scope.launch { togglePlayPause(device) }
    }

    fun launchSkipNext(deviceId: String) {
        scope.launch { skipNext(deviceId) }
    }

    fun launchSkipPrevious(deviceId: String) {
        scope.launch { skipPrevious(deviceId) }
    }

    fun launchSeekTo(deviceId: String, positionMs: Long) {
        scope.launch { seekTo(deviceId, positionMs) }
    }

    fun launchSetVolume(deviceId: String, volume: Float) {
        scope.launch { setVolume(deviceId, volume) }
    }

    fun launchSetShuffle(deviceId: String, enabled: Boolean) {
        scope.launch { setShuffle(deviceId, enabled) }
    }

    fun launchCycleRepeat(device: SocialDevice) {
        scope.launch { cycleRepeat(device) }
    }

    suspend fun transferLocalPlaybackTo(targetDeviceId: String): Result<Unit> {
        val connection = playerConnection
            ?: return failStatus("Player is not ready")
        val snapshot = withContext(Dispatchers.Main.immediate) {
            val queue = buildSocialSharedQueue(
                title = connection.queueTitle.value,
                metadata = connection.queueWindows.value.map { it.mediaItem.metadata },
                currentIndex = connection.currentWindowIndex.value,
                maxSongs = MAX_DEVICE_SYNC_QUEUE_SONGS,
            )
            val fallbackSong = connection.mediaMetadata.value?.toSocialSharedSongOrNull()
            val effectiveQueue = queue ?: fallbackSong?.let {
                SocialSharedQueue(title = it.title, songs = listOf(it), currentIndex = 0)
            }
            Triple(
                effectiveQueue,
                connection.player.currentPosition.coerceAtLeast(0L),
                connection.player.isPlaying,
            )
        }
        val queueToSend = snapshot.first
            ?: return failStatus("Nothing transferable is currently playing on this phone")

        val result = sendCommand(
            targetDeviceId = targetDeviceId,
            action = SocialDeviceCommandAction.PLAY_QUEUE,
            positionMs = snapshot.second,
            autoPlay = snapshot.third,
            queue = queueToSend,
        )
        if (result.isSuccess && snapshot.third) {
            withContext(Dispatchers.Main.immediate) {
                runCatching { connection.player.pause() }
            }
        }
        if (result.isSuccess) {
            selectDevice(targetDeviceId)
            _statusMessage.value = "Transferred playback"
        }
        return result
    }

    suspend fun pullPlaybackFrom(targetDeviceId: String): Result<Unit> {
        val result = sendCommand(
            targetDeviceId = targetDeviceId,
            action = SocialDeviceCommandAction.TRANSFER_TO,
            destinationDeviceId = social.ownDeviceId,
        )
        if (result.isSuccess) {
            selectLocalDevice()
            _statusMessage.value = "Transferring playback to this phone…"
        }
        return result
    }

    private fun failStatus(message: String): Result<Unit> {
        _statusMessage.value = message
        return Result.failure(IllegalStateException(message))
    }

    private suspend fun sendCommand(
        targetDeviceId: String,
        action: SocialDeviceCommandAction,
        positionMs: Long? = null,
        volume: Float? = null,
        shuffleEnabled: Boolean? = null,
        repeatMode: SocialDeviceRepeatMode? = null,
        autoPlay: Boolean? = null,
        queueIndex: Int? = null,
        song: SocialSharedSong? = null,
        queue: SocialSharedQueue? = null,
        destinationDeviceId: String? = null,
    ): Result<Unit> {
        _statusMessage.value = null
        return social.sendDeviceCommand(
            targetDeviceId = targetDeviceId,
            action = action,
            positionMs = positionMs,
            volume = volume,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            autoPlay = autoPlay,
            queueIndex = queueIndex,
            song = song,
            queue = queue,
            destinationDeviceId = destinationDeviceId,
        ).onFailure { error ->
            _statusMessage.value = error.message ?: "Could not reach device"
        }
    }

    private suspend fun observeActiveDeviceSelection() {
        val localPlayingFlow = playerConnectionFlow
            .flatMapLatest { connection -> connection?.isPlaying ?: flowOf(false) }
            .distinctUntilChanged()
        combine(social.state, localPlayingFlow) { state, localIsPlaying ->
            Triple(state.devices, state.ownDeviceId, localIsPlaying)
        }.collect { (devices, ownDeviceId, localIsPlaying) ->
            val active = synchronized(selectionLock) {
                val (nextState, resolved) = reduceActiveAndroidRemoteDeviceSelection(
                    previous = selectionState,
                    devices = devices,
                    ownDeviceId = ownDeviceId,
                    localIsPlaying = localIsPlaying,
                )
                selectionState = nextState
                resolved
            }
            _selectedDeviceId.value = active?.deviceId
            _activeRemoteDevice.value = active
        }
    }

    private suspend fun observeAndPublishLocalPlayback(connection: PlayerConnection) {
        var lastPublished: SocialDevicePlaybackState? = null
        var lastPublishedAtMs = 0L

        suspend fun maybePublish(forceHeartbeat: Boolean = false) {
            if (social.state.value.account !is SocialAccountState.SignedIn) return
            publishMutex.withLock {
                val now = System.currentTimeMillis()
                val candidate = readLocalPlaybackState(connection, now)
                if (
                    forceHeartbeat ||
                    shouldPublishAndroidDeviceState(
                        previous = lastPublished,
                        previousPublishedAtMs = lastPublishedAtMs,
                        current = candidate,
                        nowMs = now,
                        heartbeatIntervalMs = DEVICE_STATE_HEARTBEAT_INTERVAL_MS,
                    )
                ) {
                    lastPublished = candidate
                    lastPublishedAtMs = now
                    social.publishDeviceState(candidate)
                }
            }
        }

        val seekTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val playerListener = object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                seekTriggers.tryEmit(Unit)
            }
        }
        withContext(Dispatchers.Main.immediate) {
            connection.player.addListener(playerListener)
        }

        val signedInFlow = social.state
            .map { it.account is SocialAccountState.SignedIn }
            .distinctUntilChanged()
        val hasOtherDevicesFlow = social.state
            .map { state -> state.devices.size > 1 }
            .distinctUntilChanged()

        val stateTrigger = combine(
            connection.mediaMetadata,
            connection.isPlaying,
            connection.shuffleModeEnabled,
            connection.repeatMode,
            connection.playbackState,
        ) { _, _, _, _, _ -> Unit }
        val queueTrigger = combine(
            connection.queueWindows,
            connection.currentWindowIndex,
            connection.queueTitle,
        ) { _, _, _ -> Unit }

        val collectJob = scope.launch {
            signedInFlow.collectLatest { signedIn ->
                if (!signedIn) {
                    lastPublished = null
                    lastPublishedAtMs = 0L
                    return@collectLatest
                }
                val stateAndQueueJob = launch {
                    combine(stateTrigger, queueTrigger) { _, _ -> Unit }.collect { maybePublish() }
                }
                val seekJob = launch {
                    seekTriggers.collect { maybePublish() }
                }
                val otherDeviceJob = launch {
                    hasOtherDevicesFlow.collect { hasOthers ->
                        if (hasOthers) maybePublish()
                    }
                }
                try {
                    maybePublish()
                    // Periodic heartbeat ONLY when signed in, actively playing, AND another device is online.
                    combine(
                        connection.isPlaying,
                        hasOtherDevicesFlow,
                        isForeground,
                    ) { playing, hasOthers, foreground ->
                        Triple(playing, hasOthers, foreground)
                    }.distinctUntilChanged().collectLatest { (playing, hasOthers, foreground) ->
                        if (foreground) maybePublish()
                        if (!playing || !hasOthers) return@collectLatest
                        while (isActive) {
                            delay(DEVICE_STATE_HEARTBEAT_INTERVAL_MS)
                            maybePublish()
                        }
                    }
                } finally {
                    stateAndQueueJob.cancel()
                    seekJob.cancel()
                    otherDeviceJob.cancel()
                }
            }
        }
        try {
            collectJob.join()
        } finally {
            collectJob.cancel()
            withContext(Dispatchers.Main.immediate) {
                runCatching { connection.player.removeListener(playerListener) }
            }
        }
    }

    private suspend fun readLocalPlaybackState(
        connection: PlayerConnection,
        nowMs: Long,
    ): SocialDevicePlaybackState = withContext(Dispatchers.Main.immediate) {
        val metadata = connection.mediaMetadata.value
        val shareable = metadata?.toSocialSharedSongOrNull()
        val rawDuration = connection.player.duration
        val durationMs = when {
            rawDuration > 0L -> rawDuration
            metadata != null && metadata.duration > 0 -> metadata.duration * 1_000L
            else -> 0L
        }
        val windows = connection.queueWindows.value
        val currentIdx = connection.currentWindowIndex.value
        val queueTitle = connection.queueTitle.value
        val windowIds = windows.map { it.mediaItem.metadata?.id ?: it.mediaItem.mediaId }
        val key = QueueCacheKey(windowIds, currentIdx, queueTitle)
        val syncedQueue = if (key == cachedQueueKey) {
            cachedSharedQueue
        } else {
            buildSocialSharedQueue(
                title = queueTitle,
                metadata = windows.map { it.mediaItem.metadata },
                currentIndex = currentIdx,
                maxSongs = MAX_DEVICE_SYNC_QUEUE_SONGS,
            ).also {
                cachedQueueKey = key
                cachedSharedQueue = it
            }
        }
        SocialDevicePlaybackState(
            isPlaying = connection.isPlaying.value,
            songId = shareable?.id ?: metadata?.id,
            title = shareable?.title ?: metadata?.title,
            artist = shareable?.artist ?: metadata?.artists?.joinToString { it.name }?.takeIf(String::isNotBlank),
            artworkUrl = (shareable?.artworkUrl ?: metadata?.thumbnailUrl)?.takeIf { it.startsWith("https://") },
            positionMs = connection.player.currentPosition.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            volume = readMusicVolumeFraction(),
            shuffleEnabled = connection.shuffleModeEnabled.value,
            repeatMode = connection.repeatMode.value.toSocialRepeatMode(),
            canSkipNext = connection.canSkipNext.value,
            canSkipPrevious = connection.canSkipPrevious.value,
            queue = syncedQueue,
            updatedAt = nowMs,
        )
    }

    private data class QueueCacheKey(
        val windowIds: List<String>,
        val currentWindowIndex: Int,
        val queueTitle: String?,
    )

    private suspend fun observeIncomingCommands() {
        social.events
            .filterIsInstance<SocialRealtimeEvent.DeviceCommand>()
            .collect { event ->
                runCatching { executeIncomingCommand(event.command) }
            }
    }

    private suspend fun executeIncomingCommand(command: SocialDeviceCommand) {
        val connection = playerConnection ?: return
        when (command.action) {
            SocialDeviceCommandAction.PLAY -> withContext(Dispatchers.Main.immediate) {
                if (connection.player.playbackState == Player.STATE_IDLE) {
                    connection.player.prepare()
                }
                connection.player.play()
            }
            SocialDeviceCommandAction.PAUSE -> withContext(Dispatchers.Main.immediate) {
                connection.player.pause()
            }
            SocialDeviceCommandAction.TOGGLE_PLAY_PAUSE -> withContext(Dispatchers.Main.immediate) {
                connection.player.togglePlayPause()
            }
            SocialDeviceCommandAction.NEXT -> withContext(Dispatchers.Main.immediate) {
                connection.seekToNext()
            }
            SocialDeviceCommandAction.PREVIOUS -> withContext(Dispatchers.Main.immediate) {
                connection.seekToPrevious()
            }
            SocialDeviceCommandAction.SEEK -> {
                val position = command.positionMs?.coerceAtLeast(0L) ?: return
                withContext(Dispatchers.Main.immediate) {
                    connection.player.seekTo(position)
                }
            }
            SocialDeviceCommandAction.SET_VOLUME -> {
                val fraction = command.volume?.coerceIn(0f, 1f) ?: return
                setMusicVolumeFraction(fraction)
            }
            SocialDeviceCommandAction.SET_SHUFFLE -> {
                val enabled = command.shuffleEnabled ?: return
                withContext(Dispatchers.Main.immediate) {
                    connection.player.shuffleModeEnabled = enabled
                }
            }
            SocialDeviceCommandAction.SET_REPEAT -> {
                val repeat = command.repeatMode ?: return
                withContext(Dispatchers.Main.immediate) {
                    connection.player.repeatMode = repeat.toAndroidRepeatMode()
                }
            }
            SocialDeviceCommandAction.PLAY_SONG -> {
                val song = command.song ?: return
                val position = (command.positionMs ?: 0L).coerceAtLeast(0L)
                val autoPlay = command.autoPlay ?: true
                withContext(Dispatchers.Main.immediate) {
                    connection.service.playQueue(
                        queue = ListQueue(
                            title = song.title,
                            items = listOf(song.toPlaybackMediaMetadata().toMediaItem()),
                            startIndex = 0,
                            position = position,
                        ),
                        playWhenReady = autoPlay,
                    )
                }
            }
            SocialDeviceCommandAction.PLAY_QUEUE -> {
                val queue = command.queue ?: return
                if (queue.songs.isEmpty()) return
                val position = (command.positionMs ?: 0L).coerceAtLeast(0L)
                val autoPlay = command.autoPlay ?: true
                withContext(Dispatchers.Main.immediate) {
                    connection.service.playQueue(
                        queue = ListQueue(
                            title = queue.title,
                            items = queue.songs.map { it.toPlaybackMediaMetadata().toMediaItem() },
                            startIndex = queue.currentIndex.coerceIn(queue.songs.indices),
                            position = position,
                        ),
                        playWhenReady = autoPlay,
                    )
                }
            }
            SocialDeviceCommandAction.JUMP_TO_INDEX -> {
                val requestedIndex = command.queueIndex ?: return
                withContext(Dispatchers.Main.immediate) {
                    val windows = connection.queueWindows.value
                    val queueIds = windows.map { it.mediaItem.metadata?.id ?: it.mediaItem.mediaId }
                    val targetWindowIndex = resolveAndroidJumpQueueIndex(
                        queueIds = queueIds,
                        currentIndex = connection.currentWindowIndex.value,
                        requestedIndex = requestedIndex,
                        requestedSongId = command.song?.id,
                    ) ?: return@withContext
                    val targetWindow = windows.getOrNull(targetWindowIndex) ?: return@withContext
                    connection.player.seekToDefaultPosition(targetWindow.firstPeriodIndex)
                    if (!connection.player.isPlaying) {
                        connection.player.play()
                    }
                }
            }
            SocialDeviceCommandAction.TRANSFER_TO -> {
                val destination = command.destinationDeviceId?.takeIf(String::isNotBlank)
                    ?: command.fromDeviceId.takeIf(String::isNotBlank)
                    ?: return
                if (destination == social.ownDeviceId) return
                transferLocalPlaybackTo(destination)
            }
        }
        delay(120L)
        social.publishDeviceState(readLocalPlaybackState(connection, System.currentTimeMillis()))
    }

    private fun readMusicVolumeFraction(): Float {
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((current - min).toFloat() / (max - min).toFloat()).coerceIn(0f, 1f)
    }

    private fun setMusicVolumeFraction(fraction: Float) {
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
        val target = (min + (fraction.coerceIn(0f, 1f) * (max - min)).roundToInt()).coerceIn(min, max)
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
    }

    override fun close() {
        playerConnection?.remoteQueueInterceptor = null
        pendingRemotePlayJob?.cancel()
        pendingRemotePlayJob = null
        publishJob?.cancel()
        publishJob = null
        jobs.forEach(Job::cancel)
        jobs.clear()
    }
}

internal fun resolveAndroidJumpQueueIndex(
    queueIds: List<String>,
    currentIndex: Int,
    requestedIndex: Int,
    requestedSongId: String?,
): Int? {
    if (queueIds.isEmpty()) return null
    val songId = requestedSongId?.takeIf(String::isNotBlank)
    if (songId != null) {
        if (requestedIndex in queueIds.indices && queueIds[requestedIndex] == songId) {
            return requestedIndex
        }
        val windowStart = computeAndroidQueueWindowStart(queueIds.size, currentIndex, MAX_DEVICE_SYNC_QUEUE_SONGS)
        val windowedIndex = windowStart + requestedIndex
        if (windowedIndex in queueIds.indices && queueIds[windowedIndex] == songId) {
            return windowedIndex
        }
        val closestMatch = queueIds.indices
            .filter { queueIds[it] == songId }
            .minByOrNull { abs(it - currentIndex.coerceAtLeast(0)) }
        if (closestMatch != null) return closestMatch
    }
    return requestedIndex.takeIf { it in queueIds.indices }
}

fun SocialDevice.toRemoteMediaMetadata(): MediaMetadata =
    MediaMetadata(
        id = playback.songId?.takeIf(String::isNotBlank) ?: "remote:$deviceId",
        title = playback.title?.takeIf(String::isNotBlank) ?: name,
        artists = playback.artist?.takeIf(String::isNotBlank)?.let {
            listOf(MediaMetadata.Artist(id = null, name = it))
        }.orEmpty(),
        duration = if (playback.durationMs > 0L) (playback.durationMs / 1_000L).toInt() else -1,
        thumbnailUrl = playback.artworkUrl,
    )

fun SocialDeviceRepeatMode?.toAndroidPlayerRepeatMode(): Int = when (this) {
    SocialDeviceRepeatMode.ALL -> Player.REPEAT_MODE_ALL
    SocialDeviceRepeatMode.ONE -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}

private const val DEVICE_STATE_HEARTBEAT_INTERVAL_MS = 45_000L

internal fun shouldPublishAndroidDeviceState(
    previous: SocialDevicePlaybackState?,
    previousPublishedAtMs: Long,
    current: SocialDevicePlaybackState,
    nowMs: Long,
    heartbeatIntervalMs: Long = 15_000L,
): Boolean {
    if (previous == null) return true
    if (previous.isPlaying != current.isPlaying) return true
    if (previous.songId != current.songId) return true
    if (previous.title != current.title) return true
    if (previous.artist != current.artist) return true
    if (previous.artworkUrl != current.artworkUrl) return true
    if (previous.shuffleEnabled != current.shuffleEnabled) return true
    if (previous.repeatMode != current.repeatMode) return true
    if (previous.canSkipNext != current.canSkipNext) return true
    if (previous.canSkipPrevious != current.canSkipPrevious) return true
    if (previous.queue != current.queue) return true
    if (abs(previous.durationMs - current.durationMs) >= 1_000L) return true
    val prevVol = previous.volume
    val currVol = current.volume
    if ((prevVol == null) != (currVol == null)) return true
    if (prevVol != null && currVol != null && abs(prevVol - currVol) >= 0.02f) return true
    val elapsed = (nowMs - previousPublishedAtMs).coerceAtLeast(0L)
    if (current.isPlaying) {
        val expectedPos = previous.positionMs + elapsed
        if (abs(current.positionMs - expectedPos) >= 1_800L) return true
        if (elapsed >= heartbeatIntervalMs) return true
    } else if (abs(current.positionMs - previous.positionMs) >= 1_000L) {
        return true
    }
    return false
}

private fun Int.toSocialRepeatMode(): SocialDeviceRepeatMode = when (this) {
    Player.REPEAT_MODE_ALL -> SocialDeviceRepeatMode.ALL
    Player.REPEAT_MODE_ONE -> SocialDeviceRepeatMode.ONE
    else -> SocialDeviceRepeatMode.OFF
}

private fun SocialDeviceRepeatMode.toAndroidRepeatMode(): Int = when (this) {
    SocialDeviceRepeatMode.OFF -> Player.REPEAT_MODE_OFF
    SocialDeviceRepeatMode.ALL -> Player.REPEAT_MODE_ALL
    SocialDeviceRepeatMode.ONE -> Player.REPEAT_MODE_ONE
}
