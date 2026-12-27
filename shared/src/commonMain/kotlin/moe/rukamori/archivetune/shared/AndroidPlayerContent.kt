/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.exp
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import moe.rukamori.archivetune.shared.resources.*

private data class PlayerTransportState(
    val track: MusicTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val ended: Boolean = false,
)

@Composable
private fun PlayerIcon(resource: DrawableResource, description: String?, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Icon(painterResource(resource), description, modifier, tint)
}

@Composable
private fun PlayerArtwork(track: MusicTrack, modifier: Modifier, circular: Boolean = false) {
    Box(modifier.clip(if (circular) CircleShape else RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        PlayerIcon(Res.drawable.music_note, null, Modifier.size(28.dp), MaterialTheme.colorScheme.primary)
        track.artworkUrl?.let { AsyncImage(it.androidSizedArtwork(256), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MiniPlayerProgressRing(
    controller: MusicController,
    isPlaying: Boolean,
    isLoading: Boolean,
    indicatorColor: Color,
    trackColor: Color,
    disableAnimations: Boolean,
    modifier: Modifier = Modifier,
) {
    val initial = controller.playback.value
    val positionPair by remember(controller) {
        controller.playback.map { it.positionMs to it.durationMs }.distinctUntilChanged()
    }.collectAsState(initial.positionMs to initial.durationMs)
    val (positionMs, durationMs) = positionPair
    val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val inBackground = LocalAppInBackground.current
    val waveActive = isPlaying && !inBackground && !disableAnimations
    if (isLoading) {
        CircularWavyProgressIndicator(
            modifier = modifier,
            color = indicatorColor,
            trackColor = trackColor,
        )
    } else {
        CircularWavyProgressIndicator(
            progress = { progress },
            modifier = modifier,
            color = indicatorColor,
            trackColor = trackColor,
            amplitude = if (waveActive) WavyProgressIndicatorDefaults.indicatorAmplitude else { _ -> 0f },
            waveSpeed = if (waveActive) WavyProgressIndicatorDefaults.CircularWavelength else 0.dp,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AndroidMiniPlayer(controller: MusicController, onOpen: () -> Unit, modifier: Modifier = Modifier, navigationAttached: Boolean = true, navigationProximity: Float = if (navigationAttached) 1f else 0f) {
    val initialPlayback = controller.playback.value
    val transport by remember(controller) {
        controller.playback
            .map { PlayerTransportState(it.track, it.isPlaying, it.isBuffering, it.ended) }
            .distinctUntilChanged()
    }.collectAsState(
        PlayerTransportState(
            initialPlayback.track,
            initialPlayback.isPlaying,
            initialPlayback.isBuffering,
            initialPlayback.ended,
        ),
    )
    val state by controller.state.collectAsState()
    val settings = controller.library?.collectAsState()?.value?.settings ?: MusicSettings()
    val track = transport.track ?: state.queue.getOrNull(state.queueIndex) ?: return
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val direction = LocalLayoutDirection.current
    val swipeSpec = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow)
    val proximity = navigationProximity.coerceIn(0f, 1f)
    val miniShape = RoundedCornerShape(topStart = (32f - 4f * proximity).dp,
        topEnd = (32f - 4f * proximity).dp,
        bottomStart = (32f - 20f * proximity).dp,
        bottomEnd = (32f - 20f * proximity).dp)
    val haptics = LocalHapticFeedback.current
    val artworkPalette by rememberArtworkThemePalette(
        if (settings.miniPlayerBackgroundStyle != MusicMiniPlayerBackgroundStyle.THEME) track.artworkUrl else null,
    )
    val useDarkOverlayMini = settings.miniPlayerBackgroundStyle != MusicMiniPlayerBackgroundStyle.THEME
    val miniTitleColor = if (useDarkOverlayMini) Color.White else MaterialTheme.colorScheme.onSurface
    val miniSubColor = if (useDarkOverlayMini) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val miniButtonBg = if (useDarkOverlayMini) Color.White.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHighest
    val miniButtonTint = if (useDarkOverlayMini) Color.White else MaterialTheme.colorScheme.onSurface
    Box(modifier.fillMaxWidth().height(70.dp)) {
        // Swipe-to-skip directional indicator revealed behind MiniPlayer while dragging
        val swipeFraction = (abs(offset.value) / 140f).coerceIn(0f, 1f)
        if (swipeFraction > 0.08f) {
            Box(
                Modifier.fillMaxSize().clip(miniShape).background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f * swipeFraction)).padding(horizontal = 22.dp),
                contentAlignment = if (offset.value > 0f) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                PlayerIcon(
                    if (offset.value > 0f) Res.drawable.skip_previous else Res.drawable.skip_next,
                    null,
                    Modifier.size(26.dp),
                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = swipeFraction),
                )
            }
        }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(state.queueIndex, state.queue.size, direction, settings.swipeToSong, settings.swipeSensitivity, settings.enableHapticFeedback) {
                    if (!settings.swipeToSong) return@pointerInput
                    var started = TimeSource.Monotonic.markNow()
                    var distance = 0f
                    var dragOffset = 0f
                    val sensitivity = settings.swipeSensitivity.coerceIn(0.1f, 1f)
                    val threshold = (600 / (1f + exp(-(-11.44748f * sensitivity + 9.04945f)))).roundToInt()
                    detectHorizontalDragGestures(
                        onDragStart = { started = TimeSource.Monotonic.markNow(); distance = 0f; dragOffset = 0f },
                        onDragCancel = { scope.launch { offset.animateTo(0f, swipeSpec) } },
                        onDragEnd = {
                            val elapsed = started.elapsedNow().inWholeMilliseconds
                            val velocity = if (elapsed > 0) distance / elapsed else 0f
                            if ((abs(dragOffset) > 50f && velocity > sensitivity * -8.25f + 8.5f) || abs(dragOffset) > threshold) {
                                if (dragOffset > 0 && state.queueIndex > 0) {
                                    if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    controller.previous()
                                } else if (dragOffset < 0 && state.queueIndex < state.queue.lastIndex) {
                                    if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    controller.next()
                                }
                            }
                            scope.launch { offset.animateTo(0f, swipeSpec) }
                        },
                        onHorizontalDrag = { change, amount ->
                            val adjusted = if (direction == LayoutDirection.Rtl) -amount else amount
                            if ((adjusted > 0 && state.queueIndex > 0) || (adjusted < 0 && state.queueIndex < state.queue.lastIndex)) {
                                change.consume()
                                distance += abs(adjusted)
                                dragOffset += adjusted
                                scope.launch { offset.snapTo(dragOffset) }
                            }
                        },
                    )
                }
                .offset { IntOffset((if (direction == LayoutDirection.Rtl) -offset.value else offset.value).roundToInt(), 0) }
                .clip(miniShape)
                .background(
                    when (settings.miniPlayerBackgroundStyle) {
                        MusicMiniPlayerBackgroundStyle.THEME -> MaterialTheme.colorScheme.surfaceContainerHigh
                        MusicMiniPlayerBackgroundStyle.ARTWORK -> Color(0xFF141418)
                        MusicMiniPlayerBackgroundStyle.GRADIENT -> Color(0xFF141418)
                    },
                )
                .clickable(onClick = onOpen),
        ) {
            when (settings.miniPlayerBackgroundStyle) {
                MusicMiniPlayerBackgroundStyle.ARTWORK -> {
                    track.artworkUrl?.let { url ->
                        AsyncImage(
                            model = url.androidSizedArtwork(128, quality = 80),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().then(if (!settings.disableBlur) Modifier.blur(18.dp, BlurredEdgeTreatment.Rectangle) else Modifier),
                        )
                    }
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.50f)))
                }
                MusicMiniPlayerBackgroundStyle.GRADIENT -> {
                    val p = artworkPalette
                    val gradStart = p?.primary ?: MaterialTheme.colorScheme.primary
                    val gradMid = p?.secondary ?: MaterialTheme.colorScheme.secondary
                    val gradEnd = p?.neutral ?: Color(0xFF121218)
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.horizontalGradient(
                                listOf(
                                    lerp(gradStart, Color.Black, 0.35f),
                                    lerp(gradMid, Color.Black, 0.48f),
                                    lerp(gradEnd, Color.Black, 0.58f),
                                ),
                            ),
                        ),
                    )
                }
                MusicMiniPlayerBackgroundStyle.THEME -> Unit
            }
            Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    val indicatorColor = if (useDarkOverlayMini) Color.White else MaterialTheme.colorScheme.primary
                    val trackColor = if (useDarkOverlayMini) Color.White.copy(alpha = 0.24f) else MaterialTheme.colorScheme.outline.copy(alpha = .18f)
                    MiniPlayerProgressRing(
                        controller = controller,
                        isPlaying = transport.isPlaying,
                        isLoading = transport.isBuffering || state.resolvingTrackId != null,
                        indicatorColor = indicatorColor,
                        trackColor = trackColor,
                        disableAnimations = settings.disableAnimations,
                        modifier = Modifier.fillMaxSize(),
                    )
                    PlayerArtwork(track, Modifier.size(42.dp).border(1.dp, (if (useDarkOverlayMini) Color.White else MaterialTheme.colorScheme.outline).copy(alpha = .24f), CircleShape), circular = true)
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    AnimatedContent(track.title, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "title") { title ->
                        Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = miniTitleColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.basicMarquee())
                    }
                    AnimatedContent(track.artist, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "artist") { artist ->
                        Text(artist, style = MaterialTheme.typography.bodySmall, color = miniSubColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.basicMarquee())
                    }
                }
                IconButton(onClick = controller::previous, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.iconButtonColors(containerColor = miniButtonBg)) { PlayerIcon(Res.drawable.skip_previous, "Previous", Modifier.size(20.dp), miniButtonTint) }
                Spacer(Modifier.width(4.dp))
                FilledIconButton(onClick = controller::togglePlayback, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes()) {
                    PlayerIcon(when { transport.ended -> Res.drawable.replay; transport.isPlaying -> Res.drawable.pause; else -> Res.drawable.play },
                        if (transport.isPlaying) "Pause" else "Play", Modifier.size(24.dp), MaterialTheme.colorScheme.onPrimary)
                }
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = controller::next, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.iconButtonColors(containerColor = miniButtonBg)) { PlayerIcon(Res.drawable.skip_next, "Next", Modifier.size(20.dp), miniButtonTint) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun AndroidFullPlayer(
    controller: MusicController,
    onClose: () -> Unit,
    onOverlayVisibilityChange: (Boolean) -> Unit = {},
    onLyricsVisibilityChange: (Boolean) -> Unit = {},
) {
    val initialPlayback = controller.playback.value
    val transport by remember(controller) {
        controller.playback
            .map { PlayerTransportState(it.track, it.isPlaying, it.isBuffering, it.ended) }
            .distinctUntilChanged()
    }.collectAsState(
        PlayerTransportState(
            initialPlayback.track,
            initialPlayback.isPlaying,
            initialPlayback.isBuffering,
            initialPlayback.ended,
        ),
    )
    val state by controller.state.collectAsState()
    val options by controller.playbackOptions.collectAsState()
    val library = controller.library?.collectAsState()?.value
    val settings = library?.settings ?: MusicSettings()
    val track = transport.track ?: state.queue.getOrNull(state.queueIndex) ?: return
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var copiedNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedNotice) {
        if (copiedNotice != null) {
            kotlinx.coroutines.delay(1_800L)
            copiedNotice = null
        }
    }
    val artworkPalette by rememberArtworkThemePalette(
        if (settings.playerBackgroundStyle == MusicPlayerBackgroundStyle.GRADIENT) track.artworkUrl else null,
    )
    val usesDarkBackdrop = settings.playerBackgroundStyle == MusicPlayerBackgroundStyle.BLUR ||
        settings.playerBackgroundStyle == MusicPlayerBackgroundStyle.GRADIENT
    val fgColor = when (settings.playerBackgroundStyle) {
        MusicPlayerBackgroundStyle.BLUR, MusicPlayerBackgroundStyle.GRADIENT -> Color.White
        MusicPlayerBackgroundStyle.SOLID -> MaterialTheme.colorScheme.onSurface
        MusicPlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.onBackground
    }
    val design = settings.playerDesignStyle
    val targetPlayCorner = when (design) {
        MusicPlayerDesignStyle.V1_CLASSIC -> 44.dp
        MusicPlayerDesignStyle.V3_MINIMAL -> if (transport.isPlaying) 20.dp else 44.dp
        else -> if (transport.isPlaying) 28.dp else 44.dp
    }
    val playPauseCorner by animateDpAsState(targetPlayCorner,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "cinematicPlayPauseCorner")
    val playIconColor = if (fgColor.luminance() > .5f) Color.Black else Color.White
    var panel by rememberSaveable { mutableStateOf("player") }
    SideEffect {
        onOverlayVisibilityChange(panel != "player")
        onLyricsVisibilityChange(panel == "lyrics")
    }
    DisposableEffect(Unit) {
        onDispose {
            onOverlayVisibilityChange(false)
            onLyricsVisibilityChange(false)
        }
    }
    var menuExpanded by remember { mutableStateOf(false) }
    var timerExpanded by remember { mutableStateOf(false) }
    if (menuExpanded) {
        AndroidPlayerMenuSheet(
            track = track,
            controller = controller,
            onDismiss = { menuExpanded = false },
            onOpenSleepTimer = { timerExpanded = true },
            onCollapsePlayer = onClose,
        )
    }
    if (timerExpanded) {
        var minutes by remember { mutableFloatStateOf(30f) }
        AndroidActionPromptDialog(
            onDismiss = { timerExpanded = false },
            titleBar = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text("Sleep timer", style = MaterialTheme.typography.headlineSmall) } },
            onConfirm = { controller.setSleepTimer(minutes.roundToInt()); timerExpanded = false },
            onCancel = { timerExpanded = false }, onReset = { minutes = 30f },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${minutes.roundToInt()} minutes", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
                Slider(value = minutes, onValueChange = { minutes = it }, valueRange = 5f..120f, steps = 22, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { controller.setSleepAfterCurrent(); timerExpanded = false }) { Text("End of song") }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        // Player background style (matching Android PlayerBackgroundStyle)
        when (settings.playerBackgroundStyle) {
            MusicPlayerBackgroundStyle.SOLID -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
            MusicPlayerBackgroundStyle.BLUR -> {
                Box(Modifier.fillMaxSize().background(Color(0xFF0C0C10))) {
                    track.artworkUrl?.let { url ->
                        AsyncImage(
                            model = url.androidSizedArtwork(128, quality = 80),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().then(if (!settings.disableBlur) Modifier.blur(40.dp, BlurredEdgeTreatment.Rectangle) else Modifier),
                        )
                    }
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.44f)))
                }
            }
            MusicPlayerBackgroundStyle.GRADIENT -> {
                val p = artworkPalette
                val top = lerp(p?.primary ?: MaterialTheme.colorScheme.primary, Color.Black, 0.28f)
                val mid = lerp(p?.secondary ?: MaterialTheme.colorScheme.secondary, Color.Black, 0.52f)
                val bottom = Color(0xFF0A0A0F)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, mid, bottom))))
            }
            MusicPlayerBackgroundStyle.DEFAULT -> Unit
        }
        // Only the active page is interactive or exposed to accessibility. The lyrics and
        // queue keep the shared artwork backdrop, rather than layering over player controls.
        if (panel == "player") CompositionLocalProvider(LocalContentColor provides fgColor) {
        Column(Modifier.fillMaxWidth().fillMaxHeight().statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (design != MusicPlayerDesignStyle.V3_MINIMAL) {
                        Column(Modifier.padding(horizontal = 32.dp, vertical = if (design == MusicPlayerDesignStyle.V5_CINEMATIC) 10.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Now Playing", style = MaterialTheme.typography.titleMedium, color = fgColor)
                            state.queueTitle?.takeIf { it.isNotBlank() }?.let { title ->
                                Spacer(Modifier.height(4.dp))
                                Text(title, style = MaterialTheme.typography.titleMedium, color = fgColor.copy(alpha = .8f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.basicMarquee())
                            }
                        }
                    } else {
                        Spacer(Modifier.height(16.dp))
                    }
                    if (!settings.hidePlayerThumbnail) {
                        AndroidThumbnail(controller, Modifier.weight(1f).fillMaxWidth())
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
                if (design == MusicPlayerDesignStyle.V2_MODERN) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    track.albumId?.let { aid ->
                                        controller.openBrowse(MusicCatalogItem.Browse(aid, track.albumName ?: track.title, track.artist, track.artworkUrl, MusicBrowseKind.ALBUM))
                                        onClose()
                                    }
                                },
                                onLongClick = {
                                    clipboard.setText(AnnotatedString(track.title))
                                    if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    copiedNotice = "Copied title"
                                },
                            ),
                        ) {
                            Text(track.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = fgColor, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.basicMarquee())
                            if (track.explicit) PlayerIcon(Res.drawable.explicit, "Explicit", Modifier.size(18.dp), fgColor.copy(alpha = 0.85f))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            track.artist,
                            style = MaterialTheme.typography.titleMedium,
                            color = fgColor.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.basicMarquee().combinedClickable(
                                onClick = {
                                    track.artistId?.let { arid ->
                                        controller.openBrowse(MusicCatalogItem.Browse(arid, track.artist.ifBlank { "Artist" }, kind = MusicBrowseKind.ARTIST))
                                        onClose()
                                    }
                                },
                                onLongClick = {
                                    clipboard.setText(AnnotatedString(track.artist))
                                    if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    copiedNotice = "Copied artist"
                                },
                            ),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (controller.canShare) PlayerSquare(Res.drawable.share, "Share", 42, 20, action = controller::shareCurrentTrack, fgColor = fgColor)
                            if (library != null) PlayerSquare(if (library.favorites.any { it.id == track.id }) Res.drawable.favorite else Res.drawable.favorite_border, "Favorite", 42, 20, action = {
                                if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                controller.toggleFavorite(track)
                            }, fgColor = fgColor)
                            PlayerSquare(Res.drawable.more_horiz, "More", 42, 20, action = { menuExpanded = true }, fgColor = fgColor)
                        }
                    }
                } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        AnimatedContent(track.title, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "player title") { title ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        track.albumId?.let { aid ->
                                            controller.openBrowse(MusicCatalogItem.Browse(aid, track.albumName ?: title, track.artist, track.artworkUrl, MusicBrowseKind.ALBUM))
                                            onClose()
                                        }
                                    },
                                    onLongClick = {
                                        clipboard.setText(AnnotatedString(title))
                                        if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        copiedNotice = "Copied title"
                                    },
                                ),
                            ) {
                                Text(title, style = if (design == MusicPlayerDesignStyle.V5_CINEMATIC) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = fgColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).basicMarquee())
                                if (track.explicit) {
                                    PlayerIcon(Res.drawable.explicit, "Explicit", Modifier.size(18.dp), fgColor.copy(alpha = 0.85f))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            track.artist,
                            style = MaterialTheme.typography.titleMedium,
                            color = fgColor.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .basicMarquee()
                                .combinedClickable(
                                    onClick = {
                                        track.artistId?.let { arid ->
                                            controller.openBrowse(MusicCatalogItem.Browse(arid, track.artist.ifBlank { "Artist" }, kind = MusicBrowseKind.ARTIST))
                                            onClose()
                                        }
                                    },
                                    onLongClick = {
                                        clipboard.setText(AnnotatedString(track.artist))
                                        if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        copiedNotice = "Copied artist"
                                    },
                                ),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    if (controller.canShare) {
                        PlayerSquare(Res.drawable.share, "Share", 44, 22, action = controller::shareCurrentTrack, fgColor = fgColor)
                        Spacer(Modifier.width(10.dp))
                    }
                    if (library != null) PlayerSquare(if (library.favorites.any { it.id == track.id }) Res.drawable.favorite else Res.drawable.favorite_border, "Favorite", 44, 22, action = {
                        if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggleFavorite(track)
                    }, fgColor = fgColor)
                    Spacer(Modifier.width(10.dp))
                    PlayerSquare(Res.drawable.more_horiz, "More", 44, 22, action = { menuExpanded = true }, fgColor = fgColor)
                }
                }
                Spacer(Modifier.height(12.dp))
                FullPlayerSeekSection(
                    controller = controller,
                    trackId = track.id,
                    isPlaying = transport.isPlaying,
                    resolving = state.resolvingTrackId != null,
                    sliderStyle = settings.sliderStyle,
                    fgColor = fgColor,
                    hapticsEnabled = settings.enableHapticFeedback,
                )
                if (settings.showPlayerVolumeBar && controller.canAdjustVolume) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PlayerIcon(Res.drawable.volume_off, null, Modifier.size(16.dp), fgColor.copy(alpha = 0.7f))
                        Slider(
                            value = options.volume,
                            onValueChange = controller::setVolume,
                            valueRange = 0f..1f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = fgColor,
                                activeTrackColor = fgColor,
                                inactiveTrackColor = fgColor.copy(alpha = .24f),
                            ),
                        )
                        PlayerIcon(Res.drawable.volume_up, null, Modifier.size(16.dp), fgColor.copy(alpha = 0.7f))
                    }
                }
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
                    val scale = (((maxWidth - 128.dp) / 2f - 12.dp) / 102.dp).coerceIn(.6f, 1f)
                    val sideCorner = if (design == MusicPlayerDesignStyle.V1_CLASSIC) 28 else 18
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        if (design != MusicPlayerDesignStyle.V3_MINIMAL) {
                            PlayerSquare(Res.drawable.shuffle, "Shuffle", (46 * scale).toInt(), (22 * scale).toInt(), controller::toggleShuffle, active = options.shuffle, fgColor = fgColor, cornerDp = sideCorner)
                            Spacer(Modifier.width(12.dp * scale))
                        }
                        PlayerSquare(Res.drawable.skip_previous, "Previous", (56 * scale).toInt(), (28 * scale).toInt(), {
                            if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.previous()
                        }, fgColor = fgColor, cornerDp = sideCorner)
                        Spacer(Modifier.width(20.dp))
                        Surface(onClick = {
                            if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.togglePlayback()
                        }, modifier = Modifier.size(88.dp), shape = RoundedCornerShape(playPauseCorner), color = fgColor) {
                            Box(contentAlignment = Alignment.Center) {
                                if (transport.isBuffering || state.resolvingTrackId != null) CircularWavyProgressIndicator(Modifier.size(40.dp), color = playIconColor)
                                else PlayerIcon(when { transport.ended -> Res.drawable.replay; transport.isPlaying -> Res.drawable.pause; else -> Res.drawable.play }, if (transport.isPlaying) "Pause" else "Play", Modifier.size(44.dp), playIconColor)
                            }
                        }
                        Spacer(Modifier.width(20.dp))
                        PlayerSquare(Res.drawable.skip_next, "Next", (56 * scale).toInt(), (28 * scale).toInt(), {
                            if (settings.enableHapticFeedback) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.next()
                        }, fgColor = fgColor, cornerDp = sideCorner)
                        if (design != MusicPlayerDesignStyle.V3_MINIMAL) {
                            Spacer(Modifier.width(12.dp * scale))
                            PlayerSquare(if (options.repeatMode == MusicRepeatMode.ONE) Res.drawable.repeat_one else Res.drawable.repeat, "Repeat", (46 * scale).toInt(), (22 * scale).toInt(), controller::cycleRepeat, active = options.repeatMode != MusicRepeatMode.OFF, fgColor = fgColor, cornerDp = sideCorner)
                        }
                    }
                }
                Spacer(Modifier.height(30.dp))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerPill(Res.drawable.queue_music, "Queue", Modifier.weight(1f), fgColor = fgColor) { panel = if (panel == "queue") "player" else "queue" }
                Spacer(Modifier.width(10.dp))
                val sleepActive = options.sleepTimerMinutes != null || options.sleepAfterCurrent
                Box {
                    Row(
                        Modifier.height(48.dp)
                            .widthIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(fgColor.copy(alpha = if (sleepActive) .22f else .1f))
                            .clickable { if (sleepActive) controller.setSleepTimer(null) else timerExpanded = true }
                            .padding(horizontal = if (sleepActive) 12.dp else 0.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerIcon(Res.drawable.bedtime, "Sleep timer", Modifier.size(22.dp), fgColor)
                        if (options.sleepTimerMinutes != null) {
                            Spacer(Modifier.width(4.dp))
                            Text("${options.sleepTimerMinutes}m", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = fgColor)
                        } else if (options.sleepAfterCurrent) {
                            Spacer(Modifier.width(4.dp))
                            Text("End", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = fgColor)
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                PlayerPill(Res.drawable.lyrics, "Lyrics", Modifier.weight(1f), fgColor = fgColor) { panel = if (panel == "lyrics") "player" else "lyrics" }
            }
        }
        }
        copiedNotice?.let { msg ->
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 14.dp),
            ) {
                Text(msg, color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        AndroidPlayerPanels(controller, queueExpanded = panel == "queue", lyricsExpanded = panel == "lyrics",
            onQueueExpandedChange = { panel = if (it) "queue" else "player" },
            onLyricsExpandedChange = { panel = if (it) "lyrics" else "player" })
        }
}

@Composable
private fun FullPlayerSeekSection(
    controller: MusicController,
    trackId: String,
    isPlaying: Boolean,
    resolving: Boolean,
    sliderStyle: MusicSliderStyle,
    fgColor: Color,
    hapticsEnabled: Boolean,
) {
    val initial = controller.playback.value
    val positionPair by remember(controller) {
        controller.playback.map { it.positionMs to it.durationMs }.distinctUntilChanged()
    }.collectAsState(initial.positionMs to initial.durationMs)
    val (positionMs, durationMs) = positionPair
    var seeking by remember(trackId) { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1).toFloat()
    AndroidStyledPlaybackSlider(
        value = seeking ?: positionMs.toFloat().coerceIn(0f, duration),
        valueRange = 0f..duration,
        onValueChange = { seeking = it },
        onValueChangeFinished = { seeking?.let { controller.seekTo(it.toLong()) }; seeking = null },
        style = sliderStyle,
        isPlaying = isPlaying,
        enabled = durationMs > 0 && !resolving,
        activeColor = fgColor,
        inactiveColor = fgColor.copy(alpha = .24f),
        thumbColor = fgColor,
        hapticsEnabled = hapticsEnabled,
        modifier = Modifier.padding(horizontal = 32.dp),
    )
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 36.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime((seeking ?: positionMs.toFloat()).toLong()), style = MaterialTheme.typography.labelMedium, color = fgColor)
        Text(formatTime(durationMs), style = MaterialTheme.typography.labelMedium, color = fgColor)
    }
}

@Composable
private fun PlayerSquare(resource: DrawableResource, description: String, size: Int, iconSize: Int, action: () -> Unit, active: Boolean = false, fgColor: Color = MaterialTheme.colorScheme.onSurface, cornerDp: Int? = null) {
    val radius = cornerDp ?: if (size == 44) 14 else 18
    Surface(onClick = action, modifier = Modifier.size(size.dp), shape = RoundedCornerShape(radius.dp), color = fgColor.copy(alpha = if (active) .2f else if (size == 46) .08f else .12f)) {
        Box(contentAlignment = Alignment.Center) { PlayerIcon(resource, description, Modifier.size(iconSize.dp), fgColor.copy(alpha = if (size == 46 && !active) .6f else 1f)) }
    }
}

@Composable
private fun PlayerPill(resource: DrawableResource, label: String, modifier: Modifier = Modifier, fgColor: Color = MaterialTheme.colorScheme.onSurface, action: () -> Unit) {
    Row(modifier.height(48.dp).clip(RoundedCornerShape(16.dp)).background(fgColor.copy(alpha = .1f)).clickable(onClick = action), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        PlayerIcon(resource, null, Modifier.size(22.dp), fgColor)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = fgColor, maxLines = 1)
    }
}
