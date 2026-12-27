/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.ui.screens.social

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.social.AndroidDeviceRemoteController
import moe.rukamori.archivetune.social.AndroidSocialManager
import moe.rukamori.archivetune.social.SocialAccountState
import moe.rukamori.archivetune.social.SocialDevicePlatform
import moe.rukamori.archivetune.ui.utils.resize

val LocalOpenDevicesSheet = staticCompositionLocalOf<(() -> Unit)?> { null }
val LocalDeviceRemoteController = staticCompositionLocalOf<AndroidDeviceRemoteController?> { null }

/**
 * Clean device picker sheet — playback controls live directly in the main player bar and full player.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidDevicesBottomSheet(
    social: AndroidSocialManager,
    remote: AndroidDeviceRemoteController,
    playerConnection: PlayerConnection?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val socialState by social.state.collectAsState()
    val activeRemote by remote.activeRemoteDevice.collectAsState()
    val statusMessage by remote.statusMessage.collectAsState()
    val localMetadata = playerConnection?.mediaMetadata?.collectAsState()?.value
    val localPlaying = playerConnection?.isPlaying?.collectAsState()?.value ?: false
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.devices),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(Modifier.weight(1f)) {
                    Text("Devices", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Select which device the player controls",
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
                        Icon(
                            painter = painterResource(R.drawable.sync),
                            contentDescription = "Refresh devices",
                        )
                    }
                }
            }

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
                                text = "Sign in with the same Discord account on your phone and PC to control playback right from your player bar.",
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
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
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

                    Text(
                        text = "This device",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val localActive = activeRemote == null
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                remote.selectLocalDevice()
                                onDismiss()
                            },
                        colors = CardDefaults.cardColors(
                            containerColor = if (localActive) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ),
                        border = if (localActive) {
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
                                painter = painterResource(R.drawable.smartphone),
                                contentDescription = null,
                                tint = if (localActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = remote.ownDeviceName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = localMetadata?.let { meta ->
                                        val status = if (localPlaying) "Playing" else "Paused"
                                        "$status • ${meta.title}"
                                    } ?: "Signed in as ${account.user.name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val currentRemote = activeRemote
                            if (currentRemote != null && currentRemote.playback.songId != null) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            remote.pullPlaybackFrom(currentRemote.deviceId)
                                            onDismiss()
                                        }
                                    },
                                ) {
                                    Text("Move here")
                                }
                            } else if (localActive) {
                                Text(
                                    text = "Active",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    Text(
                        text = "Other devices (${otherDevices.size})",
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
                                    text = "Open ArchiveTune on your PC or another phone signed in as @${account.user.username}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        otherDevices.forEach { device ->
                            val isSelected = device.deviceId == activeRemote?.deviceId
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        remote.selectDevice(device.deviceId)
                                        onDismiss()
                                    },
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
                                        AndroidDeviceArtwork(
                                            url = device.playback.artworkUrl,
                                            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)),
                                        )
                                    } else {
                                        Icon(
                                            painter = painterResource(device.platform.drawableRes()),
                                            contentDescription = null,
                                            tint = if (isSelected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                painter = painterResource(device.platform.drawableRes()),
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = if (isSelected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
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
                                    if (localMetadata != null && !isSelected) {
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    remote.transferLocalPlaybackTo(device.deviceId)
                                                    onDismiss()
                                                }
                                            },
                                        ) {
                                            Text("Send")
                                        }
                                    } else if (isSelected) {
                                        Text(
                                            text = "Active",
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

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AndroidDeviceArtwork(
    url: String?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.music_note),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url.resize(160, 160),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@DrawableRes
internal fun SocialDevicePlatform.drawableRes(): Int = when (this) {
    SocialDevicePlatform.ANDROID, SocialDevicePlatform.IOS -> R.drawable.smartphone
    SocialDevicePlatform.WINDOWS, SocialDevicePlatform.LINUX, SocialDevicePlatform.MACOS -> R.drawable.computer
    SocialDevicePlatform.UNKNOWN -> R.drawable.devices
}
