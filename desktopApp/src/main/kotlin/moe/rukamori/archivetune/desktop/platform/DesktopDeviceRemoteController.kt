package moe.rukamori.archivetune.desktop.platform

import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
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
import moe.rukamori.archivetune.playback.api.PlaybackSnapshot
import moe.rukamori.archivetune.playback.api.PlaybackSource
import moe.rukamori.archivetune.playback.api.RepeatMode

/**
 * Bridges Desktop playback with Discord-authenticated ArchiveTune devices so this PC can
 * both publish its live state / accept remote commands and control other connected devices.
 */
class DesktopDeviceRemoteController(
    private val scope: CoroutineScope,
    private val social: DesktopSocialManager,
    private val services: DesktopMusicServices,
    private val playTogether: PlayTogetherManager,
) : AutoCloseable {
    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val jobs = mutableListOf<Job>()

    init {
        jobs += scope.launch { observeAndPublishLocalPlayback() }
        jobs += scope.launch { observeIncomingCommands() }
        jobs += scope.launch { observeSelectedDeviceAvailability() }
    }

    fun selectDevice(deviceId: String?) {
        val target = deviceId?.takeIf { it.isNotBlank() && it != social.ownDeviceId }
        _selectedDeviceId.value = target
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
            _selectedDeviceId.value = targetDeviceId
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
            _selectedDeviceId.value = null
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
            song = song,
            queue = queue,
            destinationDeviceId = destinationDeviceId,
        ).onFailure { error ->
            _statusMessage.value = error.message ?: "Could not reach device"
        }
    }

    private suspend fun observeSelectedDeviceAvailability() {
        social.state.collect { state ->
            val selected = _selectedDeviceId.value ?: return@collect
            if (state.devices.none { it.deviceId == selected && it.deviceId != state.ownDeviceId }) {
                _selectedDeviceId.value = null
            }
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
        durationMs = durationMs.coerceAtLeast(0L),
        volume = volume.coerceIn(0f, 1f),
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode.toSocialRepeatMode(),
        canSkipNext = canSkipNext,
        canSkipPrevious = canSkipPrevious,
        updatedAt = nowMs,
    )
}

internal fun buildTransferQueue(snapshot: PlaybackSnapshot): SocialSharedQueue? {
    val shareablePairs = snapshot.queue.mapIndexedNotNull { index, item ->
        if (!item.isTransferableRemotely()) return@mapIndexedNotNull null
        index to SocialSharedSong(
            id = item.metadata.id,
            title = item.metadata.title,
            artist = item.metadata.artistText.takeIf(String::isNotBlank),
            artworkUrl = item.metadata.artworkUri?.takeIf { it.startsWith("https://") },
        )
    }
    if (shareablePairs.isEmpty()) return null
    val currentPosInShareable = shareablePairs.indexOfFirst { it.first == snapshot.currentIndex }
        .takeIf { it >= 0 }
        ?: 0
    val windowStart = (currentPosInShareable - 10).coerceAtLeast(0)
    val window = shareablePairs.drop(windowStart).take(50)
    val adjustedIndex = (currentPosInShareable - windowStart).coerceIn(0, window.lastIndex)
    return SocialSharedQueue(
        title = snapshot.queueTitle,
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
