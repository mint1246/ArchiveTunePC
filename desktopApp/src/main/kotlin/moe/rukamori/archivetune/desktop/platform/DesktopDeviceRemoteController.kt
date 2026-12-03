package moe.rukamori.archivetune.desktop.platform

import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.desktop.party.PartyMode
import moe.rukamori.archivetune.desktop.party.PartyPhase
import moe.rukamori.archivetune.desktop.party.PlayTogetherManager
import moe.rukamori.archivetune.desktop.social.DesktopSocialManager
import moe.rukamori.archivetune.desktop.social.SocialDevice
import moe.rukamori.archivetune.desktop.social.SocialDeviceCommand
import moe.rukamori.archivetune.desktop.social.SocialDeviceCommandAction
import moe.rukamori.archivetune.desktop.social.SocialDevicePlaybackState
import moe.rukamori.archivetune.desktop.social.SocialDeviceRepeatMode
import moe.rukamori.archivetune.desktop.social.SocialRealtimeEvent
import moe.rukamori.archivetune.desktop.social.SocialSharedQueue
import moe.rukamori.archivetune.desktop.social.SocialSharedSong
import moe.rukamori.archivetune.playback.api.PlaybackArtist
import moe.rukamori.archivetune.playback.api.PlaybackItem
import moe.rukamori.archivetune.playback.api.PlaybackMetadata
import moe.rukamori.archivetune.playback.api.PlaybackQueueEntry
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot
import moe.rukamori.archivetune.playback.api.PlaybackSource
import moe.rukamori.archivetune.playback.api.PlaybackStatus
import moe.rukamori.archivetune.playback.api.RepeatMode

internal data class DeviceAutoSelectionState(
    val connectedDeviceId: String? = null,
    val userChoseLocalOverDeviceId: String? = null,
    val wasLocalPlaying: Boolean = false,
)

internal fun reduceActiveRemoteDeviceSelection(
    previous: DeviceAutoSelectionState,
    devices: List<SocialDevice>,
    ownDeviceId: String,
    localIsPlaying: Boolean,
): Pair<DeviceAutoSelectionState, SocialDevice?> {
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
            return DeviceAutoSelectionState(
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
            return DeviceAutoSelectionState(
                connectedDeviceId = activeCandidate.deviceId,
                userChoseLocalOverDeviceId = null,
                wasLocalPlaying = false,
            ) to activeCandidate
        }
    }

    return DeviceAutoSelectionState(
        connectedDeviceId = null,
        userChoseLocalOverDeviceId = suppressedId,
        wasLocalPlaying = localIsPlaying,
    ) to null
}

/**
 * Bridges Desktop playback with Discord-authenticated ArchiveTune devices so the main player bar
 * seamlessly reflects and controls whichever device is active (auto-attaching when another device
 * is actively playing, or staying attached once connected).
 */
class DesktopDeviceRemoteController(
    private val scope: CoroutineScope,
    private val social: DesktopSocialManager,
    private val services: DesktopMusicServices,
    private val playTogether: PlayTogetherManager,
) : AutoCloseable {
    private val selectionLock = Any()
    private var selectionState = DeviceAutoSelectionState()

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    private val _activeRemoteDevice = MutableStateFlow<SocialDevice?>(null)
    val activeRemoteDevice: StateFlow<SocialDevice?> = _activeRemoteDevice.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val jobs = mutableListOf<Job>()

    init {
        jobs += scope.launch { observeAndPublishLocalPlayback() }
        jobs += scope.launch { observeIncomingCommands() }
        jobs += scope.launch { observeActiveDeviceSelection() }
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
        val currentlyPlayingRemoteId = synchronized(selectionLock) {
            val activeId = selectionState.connectedDeviceId
                ?: currentDevices
                    .filter { it.deviceId != ownId && it.playback.isPlaying && !it.playback.songId.isNullOrBlank() }
                    .maxByOrNull { maxOf(it.playback.updatedAt, it.receivedAtLocalMs) }
                    ?.deviceId
            selectionState = selectionState.copy(
                connectedDeviceId = null,
                userChoseLocalOverDeviceId = activeId,
            )
            activeId
        }
        _selectedDeviceId.value = null
        _activeRemoteDevice.value = null
        if (currentlyPlayingRemoteId != null) {
            _statusMessage.value = null
        }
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

    /**
     * Spotify Connect style: when controlling a remote device, selecting any song/album/playlist
     * sends the queue to the active remote device instead of hijacking local playback.
     */
    suspend fun playQueueOnActiveRemote(
        items: List<PlaybackItem>,
        startIndex: Int = 0,
        title: String? = null,
    ): Boolean {
        val remote = _activeRemoteDevice.value ?: return false
        val queue = buildTransferQueue(items, startIndex, title) ?: return false
        sendCommand(
            targetDeviceId = remote.deviceId,
            action = SocialDeviceCommandAction.PLAY_QUEUE,
            positionMs = 0L,
            autoPlay = true,
            queue = queue,
        )
        return true
    }

    suspend fun transferLocalPlaybackTo(targetDeviceId: String): Result<Unit> {
        val snapshot = services.playback.state.value
        val queue = buildTransferQueue(snapshot)
        if (queue == null) {
            val error = IllegalStateException("Nothing transferable is currently playing on this PC")
            _statusMessage.value = error.message
            return Result.failure(error)
        }
        val wasPlaying = snapshot.isPlaying
        val result = sendCommand(
            targetDeviceId = targetDeviceId,
            action = SocialDeviceCommandAction.PLAY_QUEUE,
            positionMs = snapshot.positionMs.coerceAtLeast(0L),
            autoPlay = wasPlaying,
            queue = queue,
        )
        if (result.isSuccess && wasPlaying) {
            runCatching { services.playback.pause() }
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
            _statusMessage.value = "Transferring playback to this PC…"
        }
        return result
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
        val localPlayingFlow = services.playback.state
            .map { it.isPlaying }
            .distinctUntilChanged()
        combine(social.state, localPlayingFlow) { state, localIsPlaying ->
            Triple(state.devices, state.ownDeviceId, localIsPlaying)
        }.collect { (devices, ownDeviceId, localIsPlaying) ->
            val active = synchronized(selectionLock) {
                val (nextState, resolved) = reduceActiveRemoteDeviceSelection(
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

    private suspend fun observeAndPublishLocalPlayback() {
        var lastPublished: SocialDevicePlaybackState? = null
        var lastPublishedAtMs = 0L
        services.playback.state.collect { snapshot ->
            val now = System.currentTimeMillis()
            val candidate = snapshot.toDevicePlaybackState(now)
            if (shouldPublishDevicePlaybackState(lastPublished, lastPublishedAtMs, candidate, now)) {
                lastPublished = candidate
                lastPublishedAtMs = now
                social.publishDeviceState(candidate)
            }
        }
    }

    private suspend fun observeIncomingCommands() {
        social.events
            .filterIsInstance<SocialRealtimeEvent.DeviceCommand>()
            .collect { event ->
                runCatching { executeIncomingCommand(event.command) }
            }
    }

    internal suspend fun executeIncomingCommand(command: SocialDeviceCommand) {
        val party = playTogether.state.value
        val guestInParty = party.mode == PartyMode.GUEST && party.phase == PartyPhase.CONNECTED
        when (command.action) {
            SocialDeviceCommandAction.PLAY -> {
                if (!services.playback.state.value.isPlaying) {
                    playTogether.togglePlayback()
                }
            }
            SocialDeviceCommandAction.PAUSE -> {
                if (services.playback.state.value.isPlaying) {
                    playTogether.togglePlayback()
                }
            }
            SocialDeviceCommandAction.TOGGLE_PLAY_PAUSE -> {
                playTogether.togglePlayback()
            }
            SocialDeviceCommandAction.NEXT -> {
                playTogether.skipNext()
            }
            SocialDeviceCommandAction.PREVIOUS -> {
                playTogether.skipPrevious()
            }
            SocialDeviceCommandAction.SEEK -> {
                val position = command.positionMs ?: return
                playTogether.seekTo(position.coerceAtLeast(0L))
            }
            SocialDeviceCommandAction.SET_VOLUME -> {
                val volume = command.volume ?: return
                services.playback.setVolume(volume.coerceIn(0f, 1f))
            }
            SocialDeviceCommandAction.SET_SHUFFLE -> {
                if (party.mode != PartyMode.NONE) return
                val enabled = command.shuffleEnabled ?: return
                services.playback.setShuffleEnabled(enabled)
            }
            SocialDeviceCommandAction.SET_REPEAT -> {
                if (guestInParty) return
                val repeat = command.repeatMode ?: return
                services.playback.setRepeatMode(repeat.toPlaybackRepeatMode())
            }
            SocialDeviceCommandAction.PLAY_SONG -> {
                val song = command.song ?: return
                val position = (command.positionMs ?: 0L).coerceAtLeast(0L)
                val autoPlay = command.autoPlay ?: true
                services.playback.replaceQueue(
                    items = listOf(song.toRemotePlaybackItem()),
                    startIndex = 0,
                    startPositionMs = position,
                    title = song.title,
                    playWhenReady = autoPlay,
                )
            }
            SocialDeviceCommandAction.PLAY_QUEUE -> {
                val queue = command.queue ?: return
                if (queue.songs.isEmpty()) return
                val items = queue.songs.map(SocialSharedSong::toRemotePlaybackItem)
                val startIndex = queue.currentIndex.coerceIn(0, items.lastIndex)
                val position = (command.positionMs ?: 0L).coerceAtLeast(0L)
                val autoPlay = command.autoPlay ?: true
                services.playback.replaceQueue(
                    items = items,
                    startIndex = startIndex,
                    startPositionMs = position,
                    title = queue.title,
                    playWhenReady = autoPlay,
                )
            }
            SocialDeviceCommandAction.JUMP_TO_INDEX -> {
                val requestedIndex = command.queueIndex ?: return
                val snapshot = services.playback.state.value
                val targetIndex = resolveJumpQueueIndex(
                    queueIds = snapshot.queue.map { it.metadata.id },
                    currentIndex = snapshot.currentIndex,
                    requestedIndex = requestedIndex,
                    requestedSongId = command.song?.id,
                ) ?: return
                playTogether.selectQueueItem(targetIndex)
            }
            SocialDeviceCommandAction.TRANSFER_TO -> {
                val destination = command.destinationDeviceId?.takeIf(String::isNotBlank)
                    ?: command.fromDeviceId.takeIf(String::isNotBlank)
                    ?: return
                if (destination == social.ownDeviceId) return
                val snapshot = services.playback.state.value
                val queue = buildTransferQueue(snapshot) ?: return
                val wasPlaying = snapshot.isPlaying
                val sent = social.sendDeviceCommand(
                    targetDeviceId = destination,
                    action = SocialDeviceCommandAction.PLAY_QUEUE,
                    positionMs = snapshot.positionMs.coerceAtLeast(0L),
                    autoPlay = wasPlaying,
                    queue = queue,
                )
                if (sent.isSuccess && wasPlaying) {
                    services.playback.pause()
                }
            }
        }
    }

    override fun close() {
        jobs.forEach(Job::cancel)
        jobs.clear()
    }
}

internal fun shouldPublishDevicePlaybackState(
    previous: SocialDevicePlaybackState?,
    previousPublishedAtMs: Long,
    current: SocialDevicePlaybackState,
    nowMs: Long,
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
    if (prevVol != null && currVol != null && abs(prevVol - currVol) >= 0.02f && nowMs - previousPublishedAtMs >= 120L) {
        return true
    }
    val elapsedSincePublish = (nowMs - previousPublishedAtMs).coerceAtLeast(0L)
    if (current.isPlaying) {
        val expectedPos = previous.positionMs + elapsedSincePublish
        if (abs(current.positionMs - expectedPos) >= 1_500L && elapsedSincePublish >= 200L) return true
        if (elapsedSincePublish >= 15_000L) return true
    } else if (abs(current.positionMs - previous.positionMs) >= 1_000L && elapsedSincePublish >= 200L) {
        return true
    }
    return false
}

internal fun PlaybackSnapshot.toDevicePlaybackState(nowMs: Long = System.currentTimeMillis()): SocialDevicePlaybackState {
    val item = currentItem?.metadata
    return SocialDevicePlaybackState(
        isPlaying = isPlaying,
        songId = item?.id?.takeIf(String::isNotBlank),
        title = item?.title?.takeIf(String::isNotBlank),
        artist = item?.artistText?.takeIf(String::isNotBlank),
        artworkUrl = item?.artworkUri?.takeIf { it.startsWith("https://") },
        positionMs = positionMs.coerceAtLeast(0L),
        durationMs = durationMs.takeIf { it > 0L } ?: item?.durationHintMs?.coerceAtLeast(0L) ?: 0L,
        volume = volume.coerceIn(0f, 1f),
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode.toSocialRepeatMode(),
        canSkipNext = canSkipNext,
        canSkipPrevious = canSkipPrevious,
        queue = buildTransferQueue(this),
        updatedAt = nowMs,
    )
}

internal fun SocialDevice.toRemotePlaybackSnapshot(
    nowMs: Long = System.currentTimeMillis(),
    fallbackVolume: Float = 1f,
): PlaybackSnapshot {
    val livePos = playback.estimatedPositionMs(receivedAtLocalMs, nowMs)
    val syncedQueue = playback.queue
    val fallbackItem = if (!playback.songId.isNullOrBlank() || !playback.title.isNullOrBlank()) {
        PlaybackItem(
            PlaybackMetadata(
                id = playback.songId ?: "remote:$deviceId",
                title = playback.title ?: "Connected to $name",
                artists = playback.artist?.takeIf(String::isNotBlank)?.let { listOf(PlaybackArtist(name = it)) }.orEmpty(),
                artworkUri = playback.artworkUrl,
                durationHintMs = playback.durationMs.takeIf { it > 0L },
            ),
        )
    } else {
        null
    }
    val items: List<PlaybackItem>
    val currentIndex: Int
    if (syncedQueue != null && syncedQueue.songs.isNotEmpty()) {
        val rawIndex = syncedQueue.currentIndex.coerceIn(0, syncedQueue.songs.lastIndex)
        items = syncedQueue.songs.mapIndexed { idx, song ->
            val base = song.toRemotePlaybackItem()
            if (idx == rawIndex && fallbackItem != null && (playback.songId == null || playback.songId == song.id)) {
                base.copy(
                    metadata = base.metadata.copy(
                        title = playback.title?.takeIf(String::isNotBlank) ?: base.metadata.title,
                        artists = playback.artist?.takeIf(String::isNotBlank)
                            ?.let { listOf(PlaybackArtist(name = it)) }
                            ?: base.metadata.artists,
                        artworkUri = playback.artworkUrl ?: base.metadata.artworkUri,
                        durationHintMs = playback.durationMs.takeIf { it > 0L } ?: base.metadata.durationHintMs,
                    ),
                )
            } else {
                base
            }
        }
        currentIndex = rawIndex
    } else {
        items = listOfNotNull(fallbackItem)
        currentIndex = if (items.isNotEmpty()) 0 else -1
    }
    val queueEntries = items.mapIndexed { idx, item ->
        PlaybackQueueEntry(
            id = idx.toLong(),
            item = item,
            logicalIndex = idx,
            isCurrent = idx == currentIndex,
        )
    }
    val repeat = when (playback.repeatMode) {
        SocialDeviceRepeatMode.ALL -> RepeatMode.ALL
        SocialDeviceRepeatMode.ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }
    return PlaybackSnapshot(
        status = PlaybackStatus.READY,
        playWhenReady = playback.isPlaying,
        queue = items,
        queueEntries = queueEntries,
        currentIndex = currentIndex,
        queueTitle = syncedQueue?.title?.takeIf(String::isNotBlank) ?: "Playing on $name",
        positionMs = livePos,
        bufferedPositionMs = livePos,
        durationMs = playback.durationMs.coerceAtLeast(0L),
        volume = playback.volume ?: fallbackVolume,
        repeatMode = repeat,
        shuffleEnabled = playback.shuffleEnabled ?: false,
        hasNextItem = playback.canSkipNext,
        hasPreviousItem = playback.canSkipPrevious,
    )
}

internal const val MAX_DEVICE_SYNC_QUEUE_SONGS = 500

internal fun computeDesktopQueueWindowStart(
    totalSize: Int,
    currentIndex: Int,
    maxSongs: Int = MAX_DEVICE_SYNC_QUEUE_SONGS,
): Int {
    if (totalSize <= maxSongs || maxSongs <= 0) return 0
    val clampedCurrent = currentIndex.coerceIn(0, totalSize - 1)
    val leadBehind = maxSongs / 4
    return (clampedCurrent - leadBehind).coerceIn(0, totalSize - maxSongs)
}

internal fun resolveJumpQueueIndex(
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
        val windowStart = computeDesktopQueueWindowStart(queueIds.size, currentIndex, MAX_DEVICE_SYNC_QUEUE_SONGS)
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

internal fun buildTransferQueue(snapshot: PlaybackSnapshot): SocialSharedQueue? =
    buildTransferQueue(
        items = snapshot.queue,
        currentIndex = snapshot.currentIndex,
        title = snapshot.queueTitle,
        currentDurationMs = snapshot.durationMs.takeIf { it > 0L },
    )

internal fun buildTransferQueue(
    items: List<PlaybackItem>,
    currentIndex: Int,
    title: String?,
    maxSongs: Int = MAX_DEVICE_SYNC_QUEUE_SONGS,
    currentDurationMs: Long? = null,
): SocialSharedQueue? {
    val shareablePairs = items.mapIndexedNotNull { index, item ->
        if (!item.isTransferableRemotely()) return@mapIndexedNotNull null
        val songDurationMs = item.metadata.durationHintMs?.takeIf { it > 0L }
            ?: if (index == currentIndex) currentDurationMs?.takeIf { it > 0L } else null
        index to SocialSharedSong(
            id = item.metadata.id,
            title = item.metadata.title,
            artist = item.metadata.artistText.takeIf(String::isNotBlank),
            artworkUrl = item.metadata.artworkUri?.takeIf { it.startsWith("https://") },
            durationMs = songDurationMs,
        )
    }
    if (shareablePairs.isEmpty()) return null
    val currentPosInShareable = shareablePairs.indexOfFirst { it.first == currentIndex }
        .takeIf { it >= 0 }
        ?: 0
    val windowStart = computeDesktopQueueWindowStart(shareablePairs.size, currentPosInShareable, maxSongs)
    val window = shareablePairs.drop(windowStart).take(maxSongs)
    val adjustedIndex = (currentPosInShareable - windowStart).coerceIn(0, window.lastIndex)
    return SocialSharedQueue(
        title = title,
        songs = window.map { it.second },
        currentIndex = adjustedIndex,
    )
}

private fun PlaybackItem.isTransferableRemotely(): Boolean {
    val id = metadata.id.trim()
    if (id.isEmpty()) return false
    if (id.startsWith("local:", ignoreCase = true)) return false
    if (id.contains('/') || id.contains('\\')) return false
    return source !is PlaybackSource.LocalFile || REMOTE_VIDEO_ID_PATTERN.matches(id)
}

private fun SocialSharedSong.toRemotePlaybackItem(): PlaybackItem =
    PlaybackItem(
        PlaybackMetadata(
            id = id,
            title = title,
            artists = artist?.takeIf(String::isNotBlank)?.let { listOf(PlaybackArtist(name = it)) }.orEmpty(),
            artworkUri = artworkUrl,
            durationHintMs = durationMs?.takeIf { it > 0L },
        ),
    )

private fun RepeatMode.toSocialRepeatMode(): SocialDeviceRepeatMode = when (this) {
    RepeatMode.OFF -> SocialDeviceRepeatMode.OFF
    RepeatMode.ALL -> SocialDeviceRepeatMode.ALL
    RepeatMode.ONE -> SocialDeviceRepeatMode.ONE
}

private fun SocialDeviceRepeatMode.toPlaybackRepeatMode(): RepeatMode = when (this) {
    SocialDeviceRepeatMode.OFF -> RepeatMode.OFF
    SocialDeviceRepeatMode.ALL -> RepeatMode.ALL
    SocialDeviceRepeatMode.ONE -> RepeatMode.ONE
}

private val REMOTE_VIDEO_ID_PATTERN = Regex("^[A-Za-z0-9_-]{8,32}$")
