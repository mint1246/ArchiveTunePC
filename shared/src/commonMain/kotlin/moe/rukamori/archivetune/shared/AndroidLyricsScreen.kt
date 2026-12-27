/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.rukamori.archivetune.shared.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import kotlin.math.roundToInt

private data class LyricsTransportState(
    val track: MusicTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
)

/** Full-screen Android 16 Apple-Music-styled Lyrics surface matching Android LyricsScreen.kt. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AndroidLyricsScreen(
    controller: MusicController,
    onDismiss: () -> Unit,
    onQueueClick: () -> Unit,
    onFindVersions: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val initialPlayback = controller.playback.value
    val transport by remember(controller) {
        controller.playback
            .map { LyricsTransportState(it.track, it.isPlaying, it.isBuffering, it.durationMs) }
            .distinctUntilChanged()
    }.collectAsState(
        LyricsTransportState(
            initialPlayback.track,
            initialPlayback.isPlaying,
            initialPlayback.isBuffering,
            initialPlayback.durationMs,
        ),
    )
    // Position state is intentionally NOT dereferenced here; only leaf controls and draw-phase
    // lyrics observers read it so AndroidLyricsScreen never recomposes on position ticks.
    val playbackPositionState = remember(controller) {
        controller.playback.map { it.positionMs }.distinctUntilChanged()
    }.collectAsState(initialPlayback.positionMs)
    val uiState by controller.state.collectAsState()
    val options by controller.playbackOptions.collectAsState()
    val lyrics by controller.lyrics.collectAsState()
    val settings = controller.library?.collectAsState()?.value?.settings ?: MusicSettings()
    val track = transport.track ?: uiState.queue.getOrNull(uiState.queueIndex)
    val inBackground = LocalAppInBackground.current

    var showMenuSheet by remember { mutableStateOf(false) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showOffsetDialog by remember { mutableStateOf(false) }
    val scrubState = remember(track?.id) { mutableStateOf<Float?>(null) }
    val isScrubbing by remember(scrubState) { derivedStateOf { scrubState.value != null } }
    val activePositionProvider = remember(scrubState, playbackPositionState) {
        { scrubState.value?.toLong() ?: playbackPositionState.value }
    }

    val isSolidTheme = settings.lyricsBackgroundStyle == MusicLyricsBackgroundStyle.SOLID
    val foregroundColor = if (isSolidTheme) MaterialTheme.colorScheme.onSurface else Color.White
    val useDynamicLyricsBackdrop = !isSolidTheme &&
        settings.lyricsBackgroundStyle == MusicLyricsBackgroundStyle.DEFAULT &&
        settings.dynamicTheme &&
        !settings.disableBlur &&
        track?.artworkUrl != null

    val lyricsSourceLabel = when (lyrics.source) {
        LyricsSource.USER_EDITED -> "Edited"
        LyricsSource.LRCLIB_VERSION -> "Selected"
        LyricsSource.YOULY_PLUS -> if (lyrics.selectedVersion != null) "Selected" else null
        LyricsSource.DEFAULT -> null
    }

    // Ensure lyrics always load when Lyrics screen opens (even if track is buffering or restored paused).
    LaunchedEffect(track?.id) {
        if (track != null) controller.ensureLyricsLoaded(track)
    }

    // Keep screen awake only when user opted in, playback is active, and app is foregrounded.
    val keepAwake = settings.keepScreenAwake && transport.isPlaying && !inBackground
    DisposableEffect(controller, keepAwake, settings.keepScreenAwake) {
        controller.platformBridge.setKeepScreenAwake(keepAwake)
        onDispose { controller.platformBridge.setKeepScreenAwake(settings.keepScreenAwake) }
    }

    if (showMenuSheet) {
        AndroidLyricsMenuSheet(
            controller = controller,
            hasLyrics = lyrics.lines.isNotEmpty(),
            showPlayerControls = settings.showLyricsPlayerControls,
            onTogglePlayerControls = { enabled ->
                controller.updateSettings { it.copy(showLyricsPlayerControls = enabled) }
            },
            onEdit = { showMenuSheet = false; showEditDialog = true },
            onRefetch = { showMenuSheet = false; controller.retryLyrics() },
            onSyncOffset = { showMenuSheet = false; showOffsetDialog = true },
            onSearch = { showMenuSheet = false; showSearchDialog = true },
            onShare = {
                showMenuSheet = false
                if (lyrics.lines.isNotEmpty()) {
                    val header = track?.let { "${it.title} — ${it.artist}\n\n" }.orEmpty()
                    controller.shareText(header + lyrics.lines.joinToString("\n") { it.text })
                }
            },
            onQueue = { showMenuSheet = false; onQueueClick() },
            onDismiss = { showMenuSheet = false },
        )
    }

    if (showSearchDialog && track != null) {
        AndroidLyricsVersionSearchDialog(
            track = track,
            lyricsState = lyrics,
            onSearch = { title, artist, album ->
                controller.searchLyricsVersions(title, artist, album.takeIf(String::isNotBlank))
            },
            onSelectVersion = { version ->
                controller.selectLyricsVersion(version)
                showSearchDialog = false
            },
            onDismiss = { showSearchDialog = false },
        )
    }

    if (showEditDialog && track != null) {
        AndroidLyricsEditDialog(
            trackTitle = track.title,
            initialText = remember(lyrics.lines) {
                lyrics.lines.joinToString("\n") { line ->
                    val ts = line.startTimeMs
                    if (ts != null) {
                        val mins = (ts / 60_000L).toString().padStart(2, '0')
                        val secs = ((ts % 60_000L) / 1000L).toString().padStart(2, '0')
                        val centis = ((ts % 1000L) / 10L).toString().padStart(2, '0')
                        "[$mins:$secs.$centis]${line.text}"
                    } else line.text
                }
            },
            onSave = { edited ->
                controller.editLyrics(edited)
                showEditDialog = false
            },
            onDismiss = { showEditDialog = false },
        )
    }

    if (showOffsetDialog) {
        AndroidLyricsSyncOffsetDialog(
            offsetMs = settings.lyricsOffsetMs,
            onOffsetChange = { next ->
                controller.updateSettings { it.copy(lyricsOffsetMs = next.coerceIn(-5000L, 5000L)) }
            },
            onDismiss = { showOffsetDialog = false },
        )
    }

    Box(modifier.fillMaxSize().background(if (isSolidTheme) MaterialTheme.colorScheme.surface else Color.Black)) {
        // Background matching Android LyricsScreenBackground
        when {
            isSolidTheme -> Unit
            useDynamicLyricsBackdrop -> {
                AndroidDynamicBackdrop(
                    artworkUri = track?.artworkUrl,
                    isPlaying = transport.isPlaying,
                    animationsDisabled = settings.disableAnimations,
                    isVisible = true,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)))
            }
            else -> {
                AndroidLyricsBackdrop(
                    artworkUrl = track?.artworkUrl,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // 44dp invisible top grabber (matches Android AppleMusicGrabber)
            Box(
                Modifier.fillMaxWidth()
                    .height(44.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onDismiss,
                    ),
            )

            // Track header matching Android AppleMusicTrackHeader
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(58.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(foregroundColor.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (track?.artworkUrl != null) {
                        AsyncImage(
                            model = track.artworkUrl.androidSizedArtwork(256),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = painterResource(Res.drawable.music_note),
                            contentDescription = null,
                            tint = foregroundColor.copy(alpha = 0.72f),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    Text(
                        text = track?.title.orEmpty(),
                        color = foregroundColor,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track?.artist.orEmpty(),
                        color = foregroundColor.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(lyricsSourceLabel, "Find another version").joinToString("  ·  "),
                        color = foregroundColor.copy(alpha = 0.68f),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                showSearchDialog = true
                                onFindVersions()
                            },
                        ),
                    )
                }
                Spacer(Modifier.width(12.dp))
                AppleMusicHeaderCircleButton(
                    icon = Res.drawable.close,
                    contentDescription = "Close",
                    foregroundColor = foregroundColor,
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(4.dp))
                AppleMusicHeaderCircleButton(
                    icon = Res.drawable.more_horiz,
                    contentDescription = "More options",
                    foregroundColor = foregroundColor,
                    onClick = { showMenuSheet = true },
                )
            }

            // Responsive portrait / landscape body (matching Android LyricsScreen.kt:522-747)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp && settings.showLyricsPlayerControls
                if (isLandscape) {
                    Row(
                        Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LyricsBodyPane(
                            controller = controller,
                            lyrics = lyrics,
                            track = track,
                            positionProvider = activePositionProvider,
                            durationMs = transport.durationMs,
                            isPlaying = transport.isPlaying && !isScrubbing,
                            settings = settings,
                            foregroundColor = foregroundColor,
                            onSearchClick = { showSearchDialog = true },
                            modifier = Modifier.weight(1.15f).fillMaxHeight().padding(end = 32.dp),
                        )
                        Column(
                            Modifier.weight(0.85f).widthIn(max = 420.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            AppleMusicLyricsControls(
                                positionProvider = activePositionProvider,
                                durationMs = transport.durationMs,
                                isPlaying = transport.isPlaying,
                                isLoading = transport.isBuffering || uiState.resolvingTrackId != null || isScrubbing,
                                volume = options.volume,
                                canAdjustVolume = controller.canAdjustVolume,
                                foregroundColor = foregroundColor,
                                onPositionChange = { scrubState.value = it },
                                onPositionChangeFinished = {
                                    scrubState.value?.let { controller.seekTo(it.toLong()) }
                                    scrubState.value = null
                                },
                                onVolumeChange = controller::setVolume,
                                onPreviousClick = controller::previous,
                                onPlayPauseClick = controller::togglePlayback,
                                onNextClick = controller::next,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        LyricsBodyPane(
                            controller = controller,
                            lyrics = lyrics,
                            track = track,
                            positionProvider = activePositionProvider,
                            durationMs = transport.durationMs,
                            isPlaying = transport.isPlaying && !isScrubbing,
                            settings = settings,
                            foregroundColor = foregroundColor,
                            onSearchClick = { showSearchDialog = true },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        if (settings.showLyricsPlayerControls) {
                            AppleMusicLyricsControls(
                                positionProvider = activePositionProvider,
                                durationMs = transport.durationMs,
                                isPlaying = transport.isPlaying,
                                isLoading = transport.isBuffering || uiState.resolvingTrackId != null || isScrubbing,
                                volume = options.volume,
                                canAdjustVolume = controller.canAdjustVolume,
                                foregroundColor = foregroundColor,
                                onPositionChange = { scrubState.value = it },
                                onPositionChangeFinished = {
                                    scrubState.value?.let { controller.seekTo(it.toLong()) }
                                    scrubState.value = null
                                },
                                onVolumeChange = controller::setVolume,
                                onPreviousClick = controller::previous,
                                onPlayPauseClick = controller::togglePlayback,
                                onNextClick = controller::next,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsBodyPane(
    controller: MusicController,
    lyrics: LyricsState,
    track: MusicTrack?,
    positionProvider: () -> Long,
    durationMs: Long,
    isPlaying: Boolean,
    settings: MusicSettings,
    foregroundColor: Color,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val horizontalPadding = (maxWidth * 0.06f).coerceIn(20.dp, 48.dp)
        val awaitingTrack = track != null && lyrics.trackId != track.id
        val unavailable = !lyrics.loading && !awaitingTrack && (lyrics.error != null || lyrics.lines.isEmpty())
        AnimatedContent(
            targetState = when {
                lyrics.loading || awaitingTrack -> "loading"
                unavailable -> "unavailable"
                else -> "ready"
            },
            transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(240)) },
            label = "lyrics-body-state",
        ) { stateKey ->
            when (stateKey) {
                "loading" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = foregroundColor)
                }
                "unavailable" -> Column(
                    Modifier.fillMaxSize().padding(horizontal = horizontalPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = lyrics.error?.message ?: "Lyrics not found",
                        style = MaterialTheme.typography.titleMedium,
                        color = foregroundColor.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onSearchClick) {
                        Icon(painterResource(Res.drawable.search), null, Modifier.size(20.dp), tint = foregroundColor)
                        Spacer(Modifier.width(8.dp))
                        Text("Find another version", color = foregroundColor)
                    }
                }
                else -> AndroidTimedLyrics(
                    lines = lyrics.lines,
                    positionProvider = positionProvider,
                    isPlaying = isPlaying,
                    onSeek = controller::seekTo,
                    modifier = Modifier.fillMaxSize().padding(horizontal = horizontalPadding),
                    durationMs = durationMs,
                    textSizeSp = settings.lyricsTextSize,
                    lineSpacingMultiplier = settings.lyricsLineSpacing,
                    alignment = settings.lyricsAlignment,
                    lineBlurEnabled = settings.lyricsLineBlur && !settings.disableBlur,
                    clickToSeek = settings.lyricsClick,
                    autoScroll = settings.lyricsScroll,
                    offsetMs = settings.lyricsOffsetMs,
                    textColor = foregroundColor,
                    onShareSelectedLines = if (controller.canShare) {
                        { selectedText ->
                            val header = track?.let { "${it.title} — ${it.artist}\n\n" }.orEmpty()
                            controller.shareText(header + selectedText)
                        }
                    } else null,
                )
            }
        }
    }
}

@Composable
private fun AppleMusicHeaderCircleButton(
    icon: DrawableResource,
    contentDescription: String,
    foregroundColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(foregroundColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = contentDescription,
                tint = foregroundColor,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppleMusicLyricsControls(
    positionProvider: () -> Long,
    durationMs: Long,
    isPlaying: Boolean,
    isLoading: Boolean,
    volume: Float,
    canAdjustVolume: Boolean,
    foregroundColor: Color,
    onPositionChange: (Float) -> Unit,
    onPositionChangeFinished: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPreviousClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AppleMusicSeekSection(
            positionProvider = positionProvider,
            durationMs = durationMs,
            foregroundColor = foregroundColor,
            onPositionChange = onPositionChange,
            onPositionChangeFinished = onPositionChangeFinished,
        )

        Row(
            Modifier.fillMaxWidth().padding(top = 26.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPreviousClick, modifier = Modifier.size(68.dp)) {
                Icon(painterResource(Res.drawable.skip_previous), "Previous", Modifier.size(44.dp), tint = foregroundColor)
            }
            IconButton(onClick = onPlayPauseClick, modifier = Modifier.size(74.dp)) {
                if (isLoading) {
                    CircularWavyProgressIndicator(Modifier.size(42.dp), color = foregroundColor)
                } else {
                    Icon(
                        painterResource(if (isPlaying) Res.drawable.pause else Res.drawable.play),
                        if (isPlaying) "Pause" else "Play",
                        Modifier.size(54.dp),
                        tint = foregroundColor,
                    )
                }
            }
            IconButton(onClick = onNextClick, modifier = Modifier.size(68.dp)) {
                Icon(painterResource(Res.drawable.skip_next), "Next", Modifier.size(44.dp), tint = foregroundColor)
            }
        }

        if (canAdjustVolume) {
            Row(
                Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(Res.drawable.volume_off),
                    "Minimum Volume",
                    Modifier.size(17.dp),
                    tint = foregroundColor.copy(alpha = 0.66f),
                )
                AppleMusicPillSlider(
                    value = volume.coerceIn(0f, 1f),
                    valueRange = 0f..1f,
                    activeColor = foregroundColor.copy(alpha = 0.88f),
                    inactiveColor = foregroundColor.copy(alpha = 0.24f),
                    trackHeight = 8.dp,
                    enabled = true,
                    onValueChange = onVolumeChange,
                    onValueChangeFinished = {},
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                Icon(
                    painterResource(Res.drawable.volume_up),
                    "Maximum Volume",
                    Modifier.size(19.dp),
                    tint = foregroundColor.copy(alpha = 0.66f),
                )
            }
        } else {
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun AppleMusicSeekSection(
    positionProvider: () -> Long,
    durationMs: Long,
    foregroundColor: Color,
    onPositionChange: (Float) -> Unit,
    onPositionChangeFinished: () -> Unit,
) {
    val hasDuration = durationMs > 0L
    val safeDuration = if (hasDuration) durationMs else 1L
    val currentPos = positionProvider().coerceIn(0L, safeDuration)
    val remaining = (safeDuration - currentPos).coerceAtLeast(0L)
    AppleMusicPillSlider(
        value = currentPos.toFloat(),
        valueRange = 0f..safeDuration.toFloat(),
        activeColor = foregroundColor.copy(alpha = 0.94f),
        inactiveColor = foregroundColor.copy(alpha = 0.28f),
        trackHeight = 8.dp,
        enabled = hasDuration,
        onValueChange = onPositionChange,
        onValueChangeFinished = onPositionChangeFinished,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = lyricsTime(currentPos),
            style = MaterialTheme.typography.labelMedium,
            color = foregroundColor.copy(alpha = 0.54f),
        )
        Text(
            text = if (hasDuration) "-${lyricsTime(remaining)}" else "",
            style = MaterialTheme.typography.labelMedium,
            color = foregroundColor.copy(alpha = 0.54f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppleMusicPillSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    activeColor: Color,
    inactiveColor: Color,
    trackHeight: Dp,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeStart = valueRange.start
    val safeEnd = valueRange.endInclusive.coerceAtLeast(safeStart + 0.001f)
    val safeRange = safeStart..safeEnd
    Slider(
        value = value.coerceIn(safeRange),
        valueRange = safeRange,
        enabled = enabled,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Spacer(Modifier.size(0.dp)) },
        track = { sliderState ->
            val fraction = ((sliderState.value - sliderState.valueRange.start) /
                (sliderState.valueRange.endInclusive - sliderState.valueRange.start).coerceAtLeast(0.0001f))
                .coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(trackHeight)) {
                val r = size.height / 2f
                drawRoundRect(
                    color = inactiveColor,
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = CornerRadius(r, r),
                )
                val activeW = (size.width * fraction).coerceAtLeast(0f)
                if (activeW > 0f) {
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset.Zero,
                        size = Size(activeW, size.height),
                        cornerRadius = CornerRadius(r, r),
                    )
                }
            }
        },
        modifier = modifier.height(28.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AndroidLyricsMenuSheet(
    controller: MusicController,
    hasLyrics: Boolean,
    showPlayerControls: Boolean,
    onTogglePlayerControls: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRefetch: () -> Unit,
    onSyncOffset: () -> Unit,
    onSearch: () -> Unit,
    onShare: () -> Unit,
    onQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LyricsMenuTile(Res.drawable.edit, "Edit", onEdit, Modifier.weight(1f))
                LyricsMenuTile(Res.drawable.sync, "Refetch", onRefetch, Modifier.weight(1f))
                LyricsMenuTile(Res.drawable.search, "Search", onSearch, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LyricsMenuTile(Res.drawable.speed, "Sync offset", onSyncOffset, Modifier.weight(1f))
                LyricsMenuTile(Res.drawable.queue_music, "Queue", onQueue, Modifier.weight(1f))
                if (hasLyrics && controller.canShare) {
                    LyricsMenuTile(Res.drawable.share, "Share", onShare, Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onTogglePlayerControls(!showPlayerControls) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Show player controls", style = MaterialTheme.typography.titleMedium)
                Switch(checked = showPlayerControls, onCheckedChange = onTogglePlayerControls)
            }
        }
    }
}

@Composable
private fun LyricsMenuTile(
    icon: DrawableResource,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
        modifier = modifier.height(84.dp),
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(painterResource(icon), label, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AndroidLyricsVersionSearchDialog(
    track: MusicTrack,
    lyricsState: LyricsState,
    onSearch: (String, String, String) -> Unit,
    onSelectVersion: (LyricsVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.albumName.orEmpty()) }
    var searched by remember(track.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Find another version") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Song title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Song artists") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Album (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        searched = true
                        onSearch(title, artist, album)
                    },
                    enabled = title.isNotBlank() && artist.isNotBlank() && !lyricsState.versionsLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(painterResource(Res.drawable.search), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Search online")
                }
                if (lyricsState.versionsLoading) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    }
                } else if (lyricsState.versionError != null) {
                    Text(
                        lyricsState.versionError.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (lyricsState.versions.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                        items(lyricsState.versions) { version ->
                            Surface(
                                onClick = { onSelectVersion(version) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(version.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        val badge = when {
                                            version.wordTimed -> "Word-synced"
                                            version.isSynced -> "Synced"
                                            else -> "Plain"
                                        }
                                        Text(
                                            "${version.provider.label} · $badge",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    val sub = listOfNotNull(
                                        version.artist.takeIf(String::isNotBlank),
                                        version.durationSeconds?.let { lyricsTime((it * 1000).toLong()) },
                                    ).joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (version.preview.isNotBlank()) {
                                        Text(
                                            version.preview.replace('\n', ' '),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (searched) {
                    Text(
                        "No matching lyrics versions found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun AndroidLyricsEditDialog(
    trackTitle: String,
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit lyrics — $trackTitle", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("LRC or plain lyrics") },
                minLines = 8,
                maxLines = 14,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AndroidLyricsSyncOffsetDialog(
    offsetMs: Long,
    onOffsetChange: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var sliderVal by remember(offsetMs) { mutableFloatStateOf(offsetMs.toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lyrics sync offset") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                val rounded = (sliderVal / 100f).roundToInt() * 100L
                val sign = if (rounded > 0) "+" else ""
                Text("$sign$rounded ms", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Slider(
                    value = sliderVal,
                    onValueChange = {
                        sliderVal = it
                        onOffsetChange(((it / 100f).roundToInt() * 100L))
                    },
                    valueRange = -5000f..5000f,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(onClick = {
                        val next = (rounded - 200L).coerceIn(-5000L, 5000L)
                        sliderVal = next.toFloat()
                        onOffsetChange(next)
                    }) { Text("-200 ms") }
                    OutlinedButton(onClick = {
                        sliderVal = 0f
                        onOffsetChange(0L)
                    }) { Text("Reset") }
                    OutlinedButton(onClick = {
                        val next = (rounded + 200L).coerceIn(-5000L, 5000L)
                        sliderVal = next.toFloat()
                        onOffsetChange(next)
                    }) { Text("+200 ms") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}

private fun lyricsTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
