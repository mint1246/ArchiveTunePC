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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.extensions.metadata
import moe.rukamori.archivetune.extensions.toMediaItem
import moe.rukamori.archivetune.extensions.togglePlayPause
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.playback.queues.ListQueue

/**
 * Bridges Android playback with Discord-authenticated ArchiveTune devices so this phone can
 * both publish live playback state / execute incoming remote commands and control other devices.
 */
class AndroidDeviceRemoteController(
    context: Context,
    private val scope: CoroutineScope,
    private val social: AndroidSocialManager,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val ownDeviceName: String = detectAndroidDeviceName(appContext)

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    @Volatile
    private var playerConnection: PlayerConnection? = null
    private var publishJob: Job? = null
    private val jobs = mutableListOf<Job>()

    init {
        jobs += scope.launch { observeIncomingCommands() }
        jobs += scope.launch { observeSelectedDeviceAvailability() }
    }

    fun attachPlayerConnection(connection: PlayerConnection?) {
        playerConnection = connection
        publishJob?.cancel()
        if (connection == null) {
            social.publishDeviceState(SocialDevicePlaybackState(updatedAt = System.currentTimeMillis()))
            return
        }
        publishJob = scope.launch { observeAndPublishLocalPlayback(connection) }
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
        val connection = playerConnection
            ?: return failStatus("Player is not ready")
        val snapshot = withContext(Dispatchers.Main.immediate) {
            val queue = buildSocialSharedQueue(
                title = connection.queueTitle.value,
                metadata = connection.queueWindows.value.map { it.mediaItem.metadata },
                currentIndex = connection.currentWindowIndex.value,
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

    private suspend fun observeAndPublishLocalPlayback(connection: PlayerConnection) {
        var lastPublished: SocialDevicePlaybackState? = null
        var lastPublishedAtMs = 0L

        suspend fun maybePublish() {
            val now = System.currentTimeMillis()
            val candidate = readLocalPlaybackState(connection, now)
            if (shouldPublishAndroidDeviceState(lastPublished, lastPublishedAtMs, candidate, now)) {
                lastPublished = candidate
                lastPublishedAtMs = now
                social.publishDeviceState(candidate)
            }
        }

        val stateTrigger = combine(
            connection.mediaMetadata,
            connection.isPlaying,
            connection.shuffleModeEnabled,
            connection.repeatMode,
            connection.playbackState,
        ) { _, _, _, _, _ -> Unit }

        val collectJob = scope.launch {
            stateTrigger.collect { maybePublish() }
        }
        try {
            maybePublish()
            while (scope.isActive) {
                delay(1_000L)
                maybePublish()
            }
        } finally {
            collectJob.cancel()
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
            updatedAt = nowMs,
        )
    }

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
            SocialDeviceCommandAction.TRANSFER_TO -> {
                val destination = command.destinationDeviceId?.takeIf(String::isNotBlank)
                    ?: command.fromDeviceId.takeIf(String::isNotBlank)
                    ?: return
                if (destination == social.ownDeviceId) return
                transferLocalPlaybackTo(destination)
            }
        }
        // Immediately publish updated state back to the controller device.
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
        publishJob?.cancel()
        publishJob = null
        jobs.forEach(Job::cancel)
        jobs.clear()
    }
}

internal fun shouldPublishAndroidDeviceState(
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
    if (prevVol != null && currVol != null && abs(prevVol - currVol) >= 0.02f) return true
    val elapsed = (nowMs - previousPublishedAtMs).coerceAtLeast(0L)
    if (current.isPlaying) {
        val expectedPos = previous.positionMs + elapsed
        if (abs(current.positionMs - expectedPos) >= 1_800L) return true
        if (elapsed >= 15_000L) return true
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
