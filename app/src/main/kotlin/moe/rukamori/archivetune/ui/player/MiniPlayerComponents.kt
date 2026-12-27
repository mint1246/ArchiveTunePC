/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package moe.rukamori.archivetune.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.LocalIsActivityStarted
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.constants.EnableHapticFeedbackKey
import moe.rukamori.archivetune.constants.MiniPlayerHeight
import moe.rukamori.archivetune.constants.NavigationBarHorizontalPadding
import moe.rukamori.archivetune.extensions.togglePlayPause
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.social.toRemoteMediaMetadata
import moe.rukamori.archivetune.together.isConnectedToSession
import moe.rukamori.archivetune.ui.utils.resize
import moe.rukamori.archivetune.utils.rememberPreference
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

private val MiniPlayerTransportButtonSpacing = 4.dp

@Immutable
data class MiniPlayerContentColors(
    val title: Color,
    val secondary: Color,
    val progress: Color,
    val progressTrack: Color,
    val artworkContainer: Color,
    val artworkBorder: Color,
    val primaryButtonContainer: Color,
    val primaryButtonIcon: Color,
    val secondaryButtonContainer: Color,
    val buttonIcon: Color,
    val disabledButtonIcon: Color,
    val togetherContainer: Color,
    val togetherContent: Color,
)

@Composable
fun SwipeableMiniPlayerBox(
    modifier: Modifier = Modifier,
    contentMaxWidth: Dp? = null,
    swipeSensitivity: Float,
    swipeThumbnail: Boolean,
    playerConnection: PlayerConnection,
    layoutDirection: LayoutDirection,
    coroutineScope: CoroutineScope,
    pureBlack: Boolean = false,
    useLegacyBackground: Boolean = false,
    content: @Composable (Float) -> Unit,
) {
    val offsetXAnimatable = remember { Animatable(0f) }
    var dragStartTime by remember { mutableStateOf(0L) }
    var totalDragDistance by remember { mutableFloatStateOf(0f) }

    val view = LocalView.current
    val (enableHapticFeedback) = rememberPreference(EnableHapticFeedbackKey, true)

    val animationSpec =
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow,
        )

    fun calculateAutoSwipeThreshold(swipeSensitivity: Float): Int =
        (600 / (1f + kotlin.math.exp(-(-11.44748 * swipeSensitivity + 9.04945)))).roundToInt()
    val autoSwipeThreshold = calculateAutoSwipeThreshold(swipeSensitivity)
    val containerMaxWidth =
        if (useLegacyBackground) {
            null
        } else {
            contentMaxWidth?.let {
                it + NavigationBarHorizontalPadding + NavigationBarHorizontalPadding
            }
        }

    val deviceRemote = moe.rukamori.archivetune.ui.screens.social.LocalDeviceRemoteController.current
    val activeRemoteDevice = deviceRemote?.activeRemoteDevice?.collectAsStateWithLifecycle()?.value
    val activeRemoteState = androidx.compose.runtime.rememberUpdatedState(activeRemoteDevice)
    val deviceRemoteState = androidx.compose.runtime.rememberUpdatedState(deviceRemote)

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(MiniPlayerHeight)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .let { baseModifier ->
                        if (containerMaxWidth == null) {
                            baseModifier.fillMaxWidth()
                        } else {
                            baseModifier
                                .widthIn(max = containerMaxWidth)
                                .fillMaxWidth()
                        }
                    }.height(MiniPlayerHeight)
                    .let { baseModifier ->
                        if (useLegacyBackground) {
                            baseModifier.background(
                                if (pureBlack) {
                                    Color.Black
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                            )
                        } else {
                            baseModifier.padding(horizontal = NavigationBarHorizontalPadding)
                        }
                    }.let { baseModifier ->
                        if (swipeThumbnail) {
                            baseModifier.pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        dragStartTime = System.currentTimeMillis()
                                        totalDragDistance = 0f
                                    },
                                    onDragCancel = {
                                        coroutineScope.launch {
                                            offsetXAnimatable.animateTo(
                                                targetValue = 0f,
                                                animationSpec = animationSpec,
                                            )
                                        }
                                    },
                                    onHorizontalDrag = { _, dragAmount ->
                                        val adjustedDragAmount =
                                            if (layoutDirection == LayoutDirection.Rtl) -dragAmount else dragAmount
                                        val remote = activeRemoteState.value
                                        val canSkipPrevious = remote?.playback?.canSkipPrevious
                                            ?: (playerConnection.player.previousMediaItemIndex != -1)
                                        val canSkipNext = remote?.playback?.canSkipNext
                                            ?: (playerConnection.player.nextMediaItemIndex != -1)
                                        val allowLeft = adjustedDragAmount < 0 && canSkipNext
                                        val allowRight = adjustedDragAmount > 0 && canSkipPrevious
                                        if (allowLeft || allowRight) {
                                            totalDragDistance += kotlin.math.abs(adjustedDragAmount)
                                            coroutineScope.launch {
                                                offsetXAnimatable.snapTo(offsetXAnimatable.value + adjustedDragAmount)
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        val dragDuration = System.currentTimeMillis() - dragStartTime
                                        val velocity = if (dragDuration > 0) totalDragDistance / dragDuration else 0f
                                        val currentOffset = offsetXAnimatable.value

                                        val minDistanceThreshold = 50f
                                        val velocityThreshold = (swipeSensitivity * -8.25f) + 8.5f

                                        val shouldChangeSong =
                                            (
                                                kotlin.math.abs(currentOffset) > minDistanceThreshold &&
                                                    velocity > velocityThreshold
                                            ) || (kotlin.math.abs(currentOffset) > autoSwipeThreshold)

                                        if (shouldChangeSong) {
                                            val isRightSwipe = currentOffset > 0
                                            val remote = activeRemoteState.value
                                            val remoteCtrl = deviceRemoteState.value
                                            val canSkipPrevious = remote?.playback?.canSkipPrevious
                                                ?: (playerConnection.player.previousMediaItemIndex != -1)
                                            val canSkipNext = remote?.playback?.canSkipNext
                                                ?: (playerConnection.player.nextMediaItemIndex != -1)

                                            if (isRightSwipe && canSkipPrevious) {
                                                if (enableHapticFeedback) {
                                                    view.performHapticFeedback(
                                                        android.view.HapticFeedbackConstants.CONTEXT_CLICK,
                                                        android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
                                                    )
                                                }
                                                if (remote != null && remoteCtrl != null) {
                                                    remoteCtrl.launchSkipPrevious(remote.deviceId)
                                                } else {
                                                    playerConnection.player.seekToPreviousMediaItem()
                                                }
                                            } else if (!isRightSwipe && canSkipNext) {
                                                if (enableHapticFeedback) {
                                                    view.performHapticFeedback(
                                                        android.view.HapticFeedbackConstants.CONTEXT_CLICK,
                                                        android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
                                                    )
                                                }
                                                if (remote != null && remoteCtrl != null) {
                                                    remoteCtrl.launchSkipNext(remote.deviceId)
                                                } else {
                                                    playerConnection.player.seekToNext()
                                                }
                                            }
                                        }

                                        coroutineScope.launch {
                                            offsetXAnimatable.animateTo(
                                                targetValue = 0f,
                                                animationSpec = animationSpec,
                                            )
                                        }
                                    },
                                )
                            }
                        } else {
                            baseModifier
                        }
                    },
        ) {
            content(offsetXAnimatable.value)

            if (offsetXAnimatable.value.absoluteValue > 50f) {
                Box(
                    modifier =
                        Modifier
                            .align(if (offsetXAnimatable.value > 0) Alignment.CenterStart else Alignment.CenterEnd)
                            .padding(horizontal = 16.dp),
                ) {
                    Icon(
                        painter =
                            painterResource(
                                if (offsetXAnimatable.value > 0) R.drawable.skip_previous else R.drawable.skip_next,
                            ),
                        contentDescription = null,
                        tint =
                            MaterialTheme.colorScheme.primary.copy(
                                alpha = (offsetXAnimatable.value.absoluteValue / autoSwipeThreshold).coerceIn(0f, 1f),
                            ),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun RowScope.MiniPlayerInfo(
    mediaMetadata: MediaMetadata,
    colors: MiniPlayerContentColors,
) {
    Column(
        modifier =
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        AnimatedContent(
            targetState = mediaMetadata.title,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "title",
        ) { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = colors.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.basicMarquee(),
            )
        }

        AnimatedContent(
            targetState = mediaMetadata.artists,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "artist",
        ) { artists ->
            Text(
                text = artists.joinToString { it.name },
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.basicMarquee(),
            )
        }
    }
}

@Composable
private fun MiniPlayerArtwork(
    mediaMetadata: MediaMetadata?,
    progress: () -> Float,
    isPlaying: Boolean,
    isLoading: Boolean,
    colors: MiniPlayerContentColors,
    modifier: Modifier = Modifier,
) {
    val isStarted = LocalIsActivityStarted.current
    val waveActive = isPlaying && isStarted
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(52.dp),
    ) {
        if (isLoading && isStarted) {
            CircularWavyProgressIndicator(
                modifier = Modifier.fillMaxSize(),
                color = colors.progress,
                trackColor = colors.progressTrack,
            )
        } else {
            CircularWavyProgressIndicator(
                progress = progress,
                modifier = Modifier.fillMaxSize(),
                color = colors.progress,
                trackColor = colors.progressTrack,
                amplitude = { if (waveActive) 1f else 0f },
                waveSpeed = if (waveActive) WavyProgressIndicatorDefaults.CircularWavelength else 0.dp,
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(colors.artworkContainer)
                    .border(
                        width = 1.dp,
                        color = colors.artworkBorder,
                        shape = CircleShape,
                    ),
        ) {
            val baseThumbnailUrl = mediaMetadata?.thumbnailUrl
            if (baseThumbnailUrl != null) {
                AsyncImage(
                    model = baseThumbnailUrl.resize(160, 160),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Image(
                    painter = painterResource(R.drawable.about_splash),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerTransportButton(
    iconResId: Int,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isPrimary: Boolean = false,
    colors: MiniPlayerContentColors,
) {
    val view = LocalView.current
    val (enableHapticFeedback) = rememberPreference(EnableHapticFeedbackKey, true)

    val containerColor =
        if (isPrimary) colors.primaryButtonContainer else colors.secondaryButtonContainer
    val buttonColors =
        IconButtonDefaults.iconButtonColors(
            containerColor = containerColor,
            contentColor = if (isPrimary) colors.primaryButtonIcon else colors.buttonIcon,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = colors.disabledButtonIcon,
        )
    val handleClick =
        remember(enableHapticFeedback, onClick, view) {
            {
                if (enableHapticFeedback) {
                    view.performHapticFeedback(
                        android.view.HapticFeedbackConstants.CONTEXT_CLICK,
                        android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
                    )
                }
                onClick()
            }
        }
    val content: @Composable () -> Unit =
        remember(iconResId, contentDescription, isPrimary) {
            @Composable {
                Icon(
                    painter = painterResource(iconResId),
                    contentDescription = contentDescription,
                    modifier = Modifier.size(if (isPrimary) 24.dp else 20.dp),
                )
            }
        }

    if (isPrimary) {
        FilledIconButton(
            onClick = handleClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier.size(48.dp),
            enabled = enabled,
            colors = buttonColors,
            content = content,
        )
    } else {
        IconButton(
            onClick = handleClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier.size(48.dp),
            enabled = enabled,
            colors = buttonColors,
            content = content,
        )
    }
}

@Composable
private fun MiniPlayerTransportControls(
    isPlaying: Boolean,
    playbackState: Int,
    canSkipPrevious: Boolean,
    canSkipNext: Boolean,
    playerConnection: PlayerConnection,
    colors: MiniPlayerContentColors,
    activeRemoteDevice: moe.rukamori.archivetune.social.SocialDevice? = null,
    deviceRemote: moe.rukamori.archivetune.social.AndroidDeviceRemoteController? = null,
) {
    val onPrevious = remember(playerConnection, activeRemoteDevice, deviceRemote) {
        {
            if (activeRemoteDevice != null && deviceRemote != null) {
                deviceRemote.launchSkipPrevious(activeRemoteDevice.deviceId)
            } else {
                playerConnection.seekToPrevious()
            }
        }
    }
    val onNext = remember(playerConnection, activeRemoteDevice, deviceRemote) {
        {
            if (activeRemoteDevice != null && deviceRemote != null) {
                deviceRemote.launchSkipNext(activeRemoteDevice.deviceId)
            } else {
                playerConnection.seekToNext()
            }
        }
    }
    val onPlayPause =
        remember(playbackState, playerConnection, activeRemoteDevice, deviceRemote) {
            {
                if (activeRemoteDevice != null && deviceRemote != null) {
                    deviceRemote.launchTogglePlayPause(activeRemoteDevice)
                } else if (playbackState == Player.STATE_ENDED) {
                    playerConnection.player.seekTo(0, 0)
                    playerConnection.player.playWhenReady = true
                } else {
                    playerConnection.player.togglePlayPause()
                }
            }
        }

    Row(
        horizontalArrangement = Arrangement.spacedBy(MiniPlayerTransportButtonSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPlayerTransportButton(
            iconResId = R.drawable.skip_previous,
            contentDescription = stringResource(R.string.widget_previous),
            onClick = onPrevious,
            enabled = canSkipPrevious,
            colors = colors,
        )

        MiniPlayerTransportButton(
            iconResId =
                when {
                    playbackState == Player.STATE_ENDED -> R.drawable.replay
                    isPlaying -> R.drawable.pause
                    else -> R.drawable.play
                },
            contentDescription =
                stringResource(
                    if (playbackState == Player.STATE_ENDED || !isPlaying) R.string.play else R.string.widget_pause,
                ),
            onClick = onPlayPause,
            isPrimary = true,
            colors = colors,
        )

        MiniPlayerTransportButton(
            iconResId = R.drawable.skip_next,
            contentDescription = stringResource(R.string.next),
            onClick = onNext,
            enabled = canSkipNext,
            colors = colors,
        )
    }
}

@Composable
fun NewMiniPlayerContent(
    position: Long,
    duration: Long,
    playerConnection: PlayerConnection,
    colors: MiniPlayerContentColors,
) {
    val localIsPlaying by playerConnection.isPlaying.collectAsStateWithLifecycle()
    val localPlaybackState by playerConnection.playbackState.collectAsStateWithLifecycle()
    val localMediaMetadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()
    val togetherSessionState by playerConnection.service.togetherSessionState.collectAsStateWithLifecycle()
    val localCanSkipPrevious by playerConnection.canSkipPrevious.collectAsStateWithLifecycle()
    val localCanSkipNext by playerConnection.canSkipNext.collectAsStateWithLifecycle()
    val deviceRemote = moe.rukamori.archivetune.ui.screens.social.LocalDeviceRemoteController.current
    val openDevicesSheet = moe.rukamori.archivetune.ui.screens.social.LocalOpenDevicesSheet.current
    val activeRemoteDevice = deviceRemote?.activeRemoteDevice?.collectAsStateWithLifecycle()?.value

    val isPlaying = activeRemoteDevice?.playback?.isPlaying ?: localIsPlaying
    val playbackState = if (activeRemoteDevice != null) Player.STATE_READY else localPlaybackState
    val mediaMetadata = remember(localMediaMetadata, activeRemoteDevice) {
        activeRemoteDevice?.toRemoteMediaMetadata() ?: localMediaMetadata
    }
    val canSkipPrevious = activeRemoteDevice?.playback?.canSkipPrevious ?: localCanSkipPrevious
    val canSkipNext = activeRemoteDevice?.playback?.canSkipNext ?: localCanSkipNext

    val isLoading = activeRemoteDevice == null && playbackState == Player.STATE_BUFFERING
    val progressProvider =
        remember(position, duration) {
            { if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f }
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        MiniPlayerArtwork(
            mediaMetadata = mediaMetadata,
            progress = progressProvider,
            isPlaying = isPlaying,
            isLoading = isLoading,
            colors = colors,
        )

        mediaMetadata?.let {
            MiniPlayerInfo(
                mediaMetadata = it,
                colors = colors,
            )
        } ?: Spacer(Modifier.weight(1f))

        if (activeRemoteDevice != null) {
            Surface(
                shape = CircleShape,
                color = colors.togetherContainer,
                onClick = { openDevicesSheet?.invoke() },
            ) {
                Icon(
                    painter = painterResource(
                        when (activeRemoteDevice.platform) {
                            moe.rukamori.archivetune.social.SocialDevicePlatform.ANDROID,
                            moe.rukamori.archivetune.social.SocialDevicePlatform.IOS,
                            -> R.drawable.smartphone
                            moe.rukamori.archivetune.social.SocialDevicePlatform.WINDOWS,
                            moe.rukamori.archivetune.social.SocialDevicePlatform.LINUX,
                            moe.rukamori.archivetune.social.SocialDevicePlatform.MACOS,
                            -> R.drawable.computer
                            moe.rukamori.archivetune.social.SocialDevicePlatform.UNKNOWN -> R.drawable.devices
                        },
                    ),
                    contentDescription = activeRemoteDevice.name,
                    tint = colors.togetherContent,
                    modifier =
                        Modifier
                            .padding(7.dp)
                            .size(14.dp),
                )
            }
        } else if (togetherSessionState.isConnectedToSession) {
            Surface(
                shape = CircleShape,
                color = colors.togetherContainer,
            ) {
                Icon(
                    painter = painterResource(R.drawable.all_inclusive),
                    contentDescription = stringResource(R.string.music_together),
                    tint = colors.togetherContent,
                    modifier =
                        Modifier
                            .padding(7.dp)
                            .size(14.dp),
                )
            }
        }

        MiniPlayerTransportControls(
            isPlaying = isPlaying,
            playbackState = playbackState,
            canSkipPrevious = canSkipPrevious,
            canSkipNext = canSkipNext,
            playerConnection = playerConnection,
            colors = colors,
            activeRemoteDevice = activeRemoteDevice,
            deviceRemote = deviceRemote,
        )
    }
}
