package moe.rukamori.archivetune.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.desktop.platform.DesktopDeviceRemoteController
import moe.rukamori.archivetune.desktop.platform.DesktopMusicServices
import moe.rukamori.archivetune.desktop.social.DesktopSocialManager
import moe.rukamori.archivetune.desktop.social.SocialAccountState
import moe.rukamori.archivetune.desktop.social.SocialDevice
import moe.rukamori.archivetune.desktop.social.SocialDevicePlatform
import moe.rukamori.archivetune.desktop.social.SocialDeviceRepeatMode

@Composable
internal fun DesktopActiveRemoteControlBar(
    device: SocialDevice,
    remote: DesktopDeviceRemoteController,
    onOpenDevices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val trackLine = buildString {
        append(device.playback.title ?: "Ready to play")
        device.playback.artist?.takeIf(String::isNotBlank)?.let {
            append(" • ")
            append(it)
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clickable(onClick = onOpenDevices),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = device.platform.icon(),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Controlling ${device.name}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = trackLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = { scope.launch { remote.skipPrevious(device.deviceId) } },
                enabled = device.playback.canSkipPrevious,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Rounded.SkipPrevious, "Previous on ${device.name}", modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = { scope.launch { remote.togglePlayPause(device) } },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    if (device.playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (device.playback.isPlaying) "Pause ${device.name}" else "Play ${device.name}",
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = { scope.launch { remote.skipNext(device.deviceId) } },
                enabled = device.playback.canSkipNext,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Rounded.SkipNext, "Next on ${device.name}", modifier = Modifier.size(18.dp))
            }
            TextButton(onClick = onOpenDevices) {
                Text("Controls")
            }
            IconButton(
                onClick = { remote.selectDevice(null) },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(Icons.Rounded.Close, "Stop controlling ${device.name}", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun DesktopDevicesDialog(
    social: DesktopSocialManager,
    remote: DesktopDeviceRemoteController,
    services: DesktopMusicServices,
    onDismiss: () -> Unit,
) {
    val socialState by social.state.collectAsState()
    val selectedDeviceId by remote.selectedDeviceId.collectAsState()
    val statusMessage by remote.statusMessage.collectAsState()
    val localSnapshot by services.playback.state.collectAsState()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(socialState.account) {
        if (socialState.account is SocialAccountState.SignedIn) {
            social.refreshDevices()
        }
    }

    val otherDevices = remember(socialState.devices, socialState.ownDeviceId) {
        socialState.devices.filter { it.deviceId != socialState.ownDeviceId }
    }
    val selectedDevice = remember(otherDevices, selectedDeviceId) {
        otherDevices.firstOrNull { it.deviceId == selectedDeviceId }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.width(560.dp).heightIn(max = 680.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Rounded.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text("Devices", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Control ArchiveTune across your Discord-linked devices",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (socialState.account is SocialAccountState.SignedIn) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    refreshing = true
                                    social.refreshDevices()
                                    refreshing = false
                                }
                            },
                            enabled = !refreshing,
                        ) {
                            Icon(Icons.Rounded.Refresh, "Refresh devices")
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, "Close")
                    }
                }

                Spacer(Modifier.height(12.dp))

                when (val account = socialState.account) {
                    SocialAccountState.SignedOut -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("Sign in with Discord", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Sign in with the same Discord account on your phone and PC to remotely control playback and transfer queues between devices.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                socialState.error?.let {
                                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                                Button(onClick = { scope.launch { social.signIn() } }) {
                                    Text("Sign in with Discord")
                                }
                            }
                        }
                    }

                    SocialAccountState.SigningIn -> {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator()
                                Text("Finish signing in with Discord in your browser")
                            }
                        }
                    }

                    is SocialAccountState.SignedIn -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            statusMessage?.let { message ->
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }

                            if (selectedDevice != null) {
                                RemoteDeviceDeck(
                                    device = selectedDevice,
                                    remote = remote,
                                    hasLocalPlayback = localSnapshot.currentItem != null,
                                )
                            }

                            Text(
                                text = "This device",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { remote.selectDevice(null) },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (selectedDevice == null) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                ),
                                border = if (selectedDevice == null) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                                } else {
                                    null
                                },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        social.ownDevicePlatform.icon(),
                                        contentDescription = null,
                                        tint = if (selectedDevice == null) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = social.ownDeviceName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = localSnapshot.currentItem?.metadata?.let { meta ->
                                                val stateLabel = if (localSnapshot.isPlaying) "Playing" else "Paused"
                                                "$stateLabel • ${meta.title}"
                                            } ?: "Idle • Signed in as ${account.user.name}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (selectedDevice != null) {
                                        TextButton(onClick = { remote.selectDevice(null) }) {
                                            Text("Use this PC")
                                        }
                                    } else {
                                        Text(
                                            text = "Active",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }

                            Text(
                                text = "Your other devices (${otherDevices.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            if (otherDevices.isEmpty()) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("No other devices online", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Open ArchiveTune on your phone or another computer signed in as @${account.user.username} to control it from here.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                otherDevices.forEach { device ->
                                    val isSelected = device.deviceId == selectedDeviceId
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { remote.selectDevice(device.deviceId) },
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainer
                                            },
                                        ),
                                        border = if (isSelected) {
                                            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                                        } else {
                                            null
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            if (device.playback.artworkUrl != null) {
                                                DeviceArtwork(
                                                    url = device.playback.artworkUrl,
                                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                                                )
                                            } else {
                                                Icon(
                                                    device.platform.icon(),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(28.dp),
                                                )
                                            }
                                            Column(Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Icon(
                                                        device.platform.icon(),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(14.dp),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    Text(
                                                        text = device.name,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                val subtitle = device.playback.title?.let { title ->
                                                    val status = if (device.playback.isPlaying) "Playing" else "Paused"
                                                    val artist = device.playback.artist?.let { " — $it" }.orEmpty()
                                                    "$status • $title$artist"
                                                } ?: "Online • Idle"
                                                Text(
                                                    text = subtitle,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (!isSelected) {
                                                FilledTonalButton(onClick = { remote.selectDevice(device.deviceId) }) {
                                                    Text("Control")
                                                }
                                            } else {
                                                Text(
                                                    text = "Controlling",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteDeviceDeck(
    device: SocialDevice,
    remote: DesktopDeviceRemoteController,
    hasLocalPlayback: Boolean,
) {
    val scope = rememberCoroutineScope()
    val playback = device.playback
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(device.deviceId, playback.isPlaying, device.receivedAtLocalMs) {
        nowMs = System.currentTimeMillis()
        while (playback.isPlaying) {
            delay(500L)
            nowMs = System.currentTimeMillis()
        }
    }

    val livePositionMs = playback.estimatedPositionMs(device.receivedAtLocalMs, nowMs)
    var draggingSeek by remember(device.deviceId) { mutableStateOf(false) }
    var seekFraction by remember(device.deviceId) { mutableFloatStateOf(0f) }
    val displaySeekFraction = if (draggingSeek) {
        seekFraction
    } else if (playback.durationMs > 0L) {
        (livePositionMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    var draggingVolume by remember(device.deviceId) { mutableStateOf(false) }
    var volumeValue by remember(device.deviceId, playback.volume) {
        mutableFloatStateOf(playback.volume ?: 0.7f)
    }
    val displayVolume = if (draggingVolume) volumeValue else (playback.volume ?: volumeValue)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DeviceArtwork(
                    url = playback.artworkUrl,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = playback.title ?: "Nothing playing",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = playback.artist ?: device.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Remote • ${device.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (playback.durationMs > 0L) {
                Column {
                    Slider(
                        value = displaySeekFraction,
                        onValueChange = {
                            draggingSeek = true
                            seekFraction = it
                        },
                        onValueChangeFinished = {
                            val targetMs = (seekFraction * playback.durationMs).roundToLong()
                            draggingSeek = false
                            scope.launch { remote.seekTo(device.deviceId, targetMs) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        val shownPos = if (draggingSeek) {
                            (seekFraction * playback.durationMs).roundToLong()
                        } else {
                            livePositionMs
                        }
                        Text(formatDeviceMillis(shownPos), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatDeviceMillis(playback.durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                val shuffleOn = playback.shuffleEnabled == true
                IconButton(onClick = { scope.launch { remote.setShuffle(device.deviceId, !shuffleOn) } }) {
                    Icon(
                        Icons.Rounded.Shuffle,
                        "Shuffle",
                        tint = if (shuffleOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { scope.launch { remote.skipPrevious(device.deviceId) } },
                    enabled = playback.canSkipPrevious,
                ) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous")
                }
                FilledIconButton(onClick = { scope.launch { remote.togglePlayPause(device) } }) {
                    Icon(
                        if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (playback.isPlaying) "Pause" else "Play",
                    )
                }
                IconButton(
                    onClick = { scope.launch { remote.skipNext(device.deviceId) } },
                    enabled = playback.canSkipNext,
                ) {
                    Icon(Icons.Rounded.SkipNext, "Next")
                }
                val repeatMode = playback.repeatMode ?: SocialDeviceRepeatMode.OFF
                IconButton(onClick = { scope.launch { remote.cycleRepeat(device) } }) {
                    Icon(
                        if (repeatMode == SocialDeviceRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        "Repeat",
                        tint = if (repeatMode != SocialDeviceRepeatMode.OFF) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                Slider(
                    value = displayVolume,
                    onValueChange = {
                        draggingVolume = true
                        volumeValue = it
                    },
                    onValueChangeFinished = {
                        val target = volumeValue
                        draggingVolume = false
                        scope.launch { remote.setVolume(device.deviceId, target) }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { scope.launch { remote.transferLocalPlaybackTo(device.deviceId) } },
                    enabled = hasLocalPlayback,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.SwapHoriz, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Send to device", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = { scope.launch { remote.pullPlaybackFrom(device.deviceId) } },
                    enabled = playback.songId != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Computer, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Play on this PC", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun DeviceArtwork(
    url: String?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun SocialDevicePlatform.icon(): ImageVector = when (this) {
    SocialDevicePlatform.ANDROID, SocialDevicePlatform.IOS -> Icons.Rounded.Smartphone
    SocialDevicePlatform.WINDOWS, SocialDevicePlatform.LINUX, SocialDevicePlatform.MACOS -> Icons.Rounded.Computer
    SocialDevicePlatform.UNKNOWN -> Icons.Rounded.Devices
}

private fun formatDeviceMillis(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSeconds = safe / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
