/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package moe.rukamori.archivetune.shared

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.shared.resources.Res
import moe.rukamori.archivetune.shared.resources.share
import moe.rukamori.archivetune.shared.resources.stats
import org.jetbrains.compose.resources.painterResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

private const val SHARED_SLIDE_AUTO_ADVANCE_MS = 8_000L

@Composable
internal fun SharedWrappedLaunchBanner(
    totalMinutes: Long,
    topArtistName: String?,
    onOpenWrapped: () -> Unit,
    modifier: Modifier = Modifier,
    disableAnimations: Boolean = false,
) {
    val inBackground = LocalAppInBackground.current
    val animate = !disableAnimations && !inBackground
    val phase = if (animate) {
        val infinite = rememberInfiniteTransition(label = "sharedWrappedBanner")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart),
            label = "sharedBannerPhase",
        ).value
    } else {
        0f
    }
    val contourPath = remember { Path() }

    Surface(
        onClick = onOpenWrapped,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF0E1119),
        border = BorderStroke(1.2.dp, Color(0x55FF2D78)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF0B0E16), Color(0xFF1F1030), Color(0xFF102422)))),
        ) {
            Canvas(Modifier.matchParentSize()) {
                val cx = size.width * 0.88f
                val cy = size.height * 0.45f
                for (ring in 1..5) {
                    val baseR = 28f + ring * 26f
                    contourPath.reset()
                    val steps = 36
                    for (i in 0..steps) {
                        val theta = (i.toFloat() / steps) * 2f * PI.toFloat()
                        val wobble = sin(theta * 3f + phase + ring * 0.5f) * 8f
                        val x = cx + cos(theta) * (baseR + wobble)
                        val y = cy + sin(theta) * (baseR * 0.72f + wobble)
                        if (i == 0) contourPath.moveTo(x, y) else contourPath.lineTo(x, y)
                    }
                    contourPath.close()
                    drawPath(contourPath, if (ring % 2 == 0) Color(0x401ED760) else Color(0x45FF2D78), style = Stroke(1.6f))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFFFF2D78), Color(0xFF7C3AED), Color(0xFF1ED760)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(Res.drawable.stats), null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "ARCHIVETUNE WRAPPED",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.5.sp,
                        color = Color(0xFF1ED760),
                    )
                    Text(
                        text = "Your 2026 Wrapped is here",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = Color(0xFFFFF8F0),
                    )
                    val subtitle = if (totalMinutes > 0L) {
                        buildString {
                            append("${MusicWrappedEngine.formatNumber(totalMinutes)} min")
                            topArtistName?.takeIf(String::isNotBlank)?.let { append(" · Top artist: $it") }
                        }
                    } else {
                        "Trading cards, receipts, listening place & Post Story"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xCCFFF8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(shape = CircleShape, color = Color(0xFFFFF8F0)) {
                    Text(
                        text = "Open",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Black,
                        color = Color(0xFF0A0D12),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SharedWrappedScreen(
    controller: MusicController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val library = controller.library?.collectAsState()?.value
    val initialPlayback = controller.playback.value
    val playbackSummary by remember(controller) {
        controller.playback.map { it.track?.id to it.isPlaying }.distinctUntilChanged()
    }.collectAsState(initialPlayback.track?.id to initialPlayback.isPlaying)
    val (playbackTrackId, isPlaybackActive) = playbackSummary
    val disableAnimations = library?.settings?.disableAnimations ?: false
    val inBackground = LocalAppInBackground.current
    val statsData = library?.statistics ?: MusicStatisticsStoreData()
    val scope = rememberCoroutineScope()

    var selectedPeriod by remember { mutableStateOf(SharedWrappedPeriod.YEAR_2026) }
    val report = remember(statsData, selectedPeriod) {
        MusicWrappedEngine.build(statsData, selectedPeriod, currentEpochMillis())
    }

    val slides = report.slides.ifEmpty { listOf(SharedWrappedSlide.INTRO) }
    var slideIndex by remember(selectedPeriod) { mutableIntStateOf(0) }
    var slideDirection by remember { mutableIntStateOf(1) }
    var isManuallyPaused by remember { mutableStateOf(false) }
    var isHolding by remember { mutableStateOf(false) }
    var slideProgress by remember { mutableFloatStateOf(0f) }
    var selectedTheme by remember { mutableStateOf(SharedWrappedTheme.TOPOGRAPHIC_2026) }
    var selectedArtistCardIndex by remember(selectedPeriod) { mutableIntStateOf(0) }
    var quizChoiceId by remember(selectedPeriod) { mutableStateOf<String?>(null) }
    var showReceipts by remember { mutableStateOf(false) }
    var showPostStory by remember { mutableStateOf(false) }
    var periodMenuOpen by remember { mutableStateOf(false) }
    var storyStatus by remember { mutableStateOf<String?>(null) }
    var dragAccumulator by remember { mutableFloatStateOf(0f) }

    val safeIndex = slideIndex.coerceIn(0, slides.lastIndex)
    val currentSlide = slides[safeIndex]

    fun goNext() {
        if (safeIndex < slides.lastIndex) {
            slideDirection = 1
            slideIndex = safeIndex + 1
            slideProgress = 0f
        } else {
            slideProgress = 1f
        }
    }

    fun goPrev() {
        if (safeIndex > 0) {
            slideDirection = -1
            slideIndex = safeIndex - 1
            slideProgress = 0f
        } else {
            slideProgress = 0f
        }
    }

    fun playRankedTrack(item: MusicRankedItem) {
        val track = item.track ?: MusicTrack(
            id = item.id,
            title = item.title,
            artist = item.subtitle,
            artworkUrl = item.artworkUrl,
        )
        controller.playTrack(track)
    }

    val topSong = report.topSong
    val isSoundtrackPlaying = topSong != null && playbackTrackId == topSong.id && isPlaybackActive

    val quizBlocking = currentSlide == SharedWrappedSlide.TOP_SONG_QUIZ && quizChoiceId == null
    val timerPaused = isManuallyPaused || isHolding || inBackground || showReceipts || showPostStory || quizBlocking || !report.hasData || safeIndex == slides.lastIndex

    LaunchedEffect(safeIndex, timerPaused, selectedPeriod) {
        if (safeIndex == slides.lastIndex) {
            slideProgress = 1f
            return@LaunchedEffect
        }
        val tickMs = 40L
        val step = tickMs.toFloat() / SHARED_SLIDE_AUTO_ADVANCE_MS.toFloat()
        while (!timerPaused) {
            delay(tickMs)
            val next = slideProgress + step
            if (next >= 1f) {
                goNext()
                break
            } else {
                slideProgress = next
            }
        }
    }

    val palette = remember(currentSlide, selectedTheme) { sharedSlidePalette(currentSlide, selectedTheme) }

    Box(modifier.fillMaxSize().background(Color(0xFF080A10))) {
        SharedTopographicBackdrop(
            palette = palette,
            isAudioActive = isPlaybackActive,
            disableAnimations = disableAnimations,
            modifier = Modifier.fillMaxSize(),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(safeIndex, slides.size) {
                    detectTapGestures(
                        onPress = {
                            isHolding = true
                            tryAwaitRelease()
                            isHolding = false
                        },
                        onTap = { offset -> if (offset.x < size.width * 0.32f) goPrev() else goNext() },
                    )
                }
                .pointerInput(safeIndex, slides.size) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccumulator = 0f },
                        onHorizontalDrag = { _, delta -> dragAccumulator += delta },
                        onDragEnd = {
                            if (dragAccumulator < -72f) goNext() else if (dragAccumulator > 72f) goPrev()
                            dragAccumulator = 0f
                        },
                    )
                },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            // Segmented Story Progress Bars
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in slides.indices) {
                    val fill = when {
                        i < safeIndex -> 1f
                        i == safeIndex -> slideProgress.coerceIn(0f, 1f)
                        else -> 0f
                    }
                    Box(Modifier.weight(1f).height(3.5.dp).clip(CircleShape).background(Color(0x38FFFFFF))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(fill).clip(CircleShape).background(if (i == safeIndex) palette.accent else Color.White))
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Top Story Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    Surface(
                        onClick = { periodMenuOpen = true },
                        shape = CircleShape,
                        color = Color(0x28FFFFFF),
                        border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                    ) {
                        Text(
                            text = "${report.period.displayLabel} ▾",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                    DropdownMenu(expanded = periodMenuOpen, onDismissRequest = { periodMenuOpen = false }) {
                        SharedWrappedPeriod.entries.forEach { period ->
                            DropdownMenuItem(
                                text = { Text(period.displayLabel, fontWeight = if (period == selectedPeriod) FontWeight.Bold else FontWeight.Normal) },
                                onClick = {
                                    periodMenuOpen = false
                                    selectedPeriod = period
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                if (topSong != null) {
                    Surface(
                        onClick = {
                            if (playbackTrackId == topSong.id) controller.togglePlayback() else playRankedTrack(topSong)
                        },
                        shape = CircleShape,
                        color = Color(0x28FFFFFF),
                    ) {
                        Text(
                            text = if (isSoundtrackPlaying) "♫ ON" else "♫",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Black,
                            color = if (isSoundtrackPlaying) palette.accent else Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }

                Surface(
                    onClick = { isManuallyPaused = !isManuallyPaused },
                    shape = CircleShape,
                    color = Color(0x28FFFFFF),
                ) {
                    Text(
                        text = if (isManuallyPaused) "▶" else "❚❚",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }

                Surface(
                    onClick = onClose,
                    shape = CircleShape,
                    color = Color(0x28FFFFFF),
                ) {
                    Text(
                        text = "✕",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Animated Slide Deck
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = currentSlide,
                    transitionSpec = {
                        val dir = slideDirection
                        (slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 3 * dir } + fadeIn(tween(240))) togetherWith
                            (slideOutHorizontally(tween(240)) { -it / 4 * dir } + fadeOut(tween(180)))
                    },
                    label = "sharedWrappedSlide",
                ) { slide ->
                    if (!report.hasData) {
                        SharedEmptySlide(report.period, palette, onClose)
                    } else {
                        when (slide) {
                            SharedWrappedSlide.INTRO -> SharedIntroSlide(report, palette, onBegin = ::goNext, disableAnimations = disableAnimations)
                            SharedWrappedSlide.INTRO_TRACK -> SharedIntroTrackSlide(report, palette, onPlay = ::playRankedTrack)
                            SharedWrappedSlide.MINUTES_AND_STREAK -> SharedMinutesSlide(report, palette)
                            SharedWrappedSlide.SOUND_STATUS -> SharedSoundStatusSlide(report, palette)
                            SharedWrappedSlide.TOP_SONG_QUIZ -> SharedQuizSlide(report, palette, quizChoiceId, { quizChoiceId = it }, ::goNext)
                            SharedWrappedSlide.TOP_SONG_SPOTLIGHT -> SharedTopSongSlide(report, palette, onPlay = ::playRankedTrack, disableAnimations = disableAnimations)
                            SharedWrappedSlide.TOP_SONGS_LIST -> SharedTopSongsListSlide(report, palette, ::playRankedTrack) { showReceipts = true }
                            SharedWrappedSlide.ARTIST_TRADING_CARDS -> SharedArtistCardsSlide(report, palette, selectedArtistCardIndex) { selectedArtistCardIndex = it }
                            SharedWrappedSlide.LISTENING_PLACE -> SharedListeningPlaceSlide(report, palette)
                            SharedWrappedSlide.YEAR_AS_BOOK_AND_ALBUMS -> SharedYearBookSlide(report, palette)
                            SharedWrappedSlide.PERSONALITY_AND_SUMMARY -> SharedPersonalitySummarySlide(report, selectedTheme) { selectedTheme = it }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Bottom Action Bar: Post Story + 2026 Listening Receipt
            if (report.hasData) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            storyStatus = null
                            showPostStory = true
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0D12)),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 13.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(painterResource(Res.drawable.share), null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Post Story", fontWeight = FontWeight.Black)
                    }

                    Surface(
                        onClick = { showReceipts = true },
                        shape = CircleShape,
                        color = Color(0x2BFFFFFF),
                        border = BorderStroke(1.dp, Color(0x45FFFFFF)),
                    ) {
                        Text(
                            text = "Receipt",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }

        // 2026 Thermal Listening Receipts Overlay
        AnimatedVisibility(
            visible = showReceipts,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.94f),
            exit = fadeOut(tween(150)),
        ) {
            SharedReceiptsOverlay(report = report, onDismiss = { showReceipts = false })
        }

        // Post Story Modal Sheet (Instagram Story / System Share / Save 9:16 PNG / Copy Text)
        if (showPostStory) {
            val payload = remember(report, currentSlide, selectedTheme, selectedArtistCardIndex) {
                MusicWrappedEngine.buildStoryPayload(report, currentSlide, selectedTheme, selectedArtistCardIndex)
            }
            ModalBottomSheet(
                onDismissRequest = { showPostStory = false },
                containerColor = Color(0xFF12151E),
                contentColor = Color.White,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Post Story", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White)
                    Text("1080 × 1920 (9:16) · Ready for Instagram Stories & Photos", style = MaterialTheme.typography.bodySmall, color = Color(0xAAFFFFFF))

                    // Theme switcher
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SharedWrappedTheme.entries.forEach { theme ->
                            val active = theme == selectedTheme
                            Surface(
                                onClick = { selectedTheme = theme },
                                shape = RoundedCornerShape(12.dp),
                                color = if (active) Color(theme.accentHex).copy(alpha = 0.28f) else Color(0x1CFFFFFF),
                                border = BorderStroke(if (active) 2.dp else 1.dp, if (active) Color(theme.accentHex) else Color(0x30FFFFFF)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.size(18.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryHex)))))
                                    Text(theme.label, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                controller.platformBridge.postWrappedStory(payload, preferInstagram = true)
                                    .onSuccess { storyStatus = it }
                                    .onFailure { storyStatus = it.message ?: "Could not open Instagram Story" }
                            }
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2D78), contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Post to Instagram Story", fontWeight = FontWeight.Black)
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    controller.platformBridge.postWrappedStory(payload, preferInstagram = false)
                                        .onSuccess { storyStatus = it }
                                        .onFailure { storyStatus = it.message ?: "Share failed" }
                                }
                            },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Share Image", color = Color.White, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    controller.platformBridge.saveWrappedStory(payload)
                                        .onSuccess { storyStatus = it }
                                        .onFailure { storyStatus = it.message ?: "Save failed" }
                                }
                            },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Save PNG", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            controller.platformBridge.copyToClipboard(payload.fallbackShareText)
                            storyStatus = "Text recap copied to clipboard"
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Copy Text Recap", color = Color(0xDDFFFFFF), fontWeight = FontWeight.SemiBold)
                    }

                    storyStatus?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = Color(0xFF1ED760), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private data class SharedSlidePalette(
    val bgTop: Color,
    val bgBottom: Color,
    val accent: Color,
    val secondary: Color,
    val contour: Color,
)

private fun sharedSlidePalette(slide: SharedWrappedSlide, theme: SharedWrappedTheme): SharedSlidePalette = when (slide) {
    SharedWrappedSlide.INTRO -> SharedSlidePalette(Color(0xFF0A0D14), Color(0xFF1E102C), Color(0xFFFF2D78), Color(0xFF1ED760), Color(0xFF34D399))
    SharedWrappedSlide.INTRO_TRACK -> SharedSlidePalette(Color(0xFF10131C), Color(0xFF1F1635), Color(0xFF38BDF8), Color(0xFFF59E0B), Color(0xFF60A5FA))
    SharedWrappedSlide.MINUTES_AND_STREAK -> SharedSlidePalette(Color(0xFF0B140E), Color(0xFF102A1B), Color(0xFF1ED760), Color(0xFFD9FF3F), Color(0xFF4ADE80))
    SharedWrappedSlide.SOUND_STATUS -> SharedSlidePalette(Color(0xFF180B18), Color(0xFF2E1027), Color(0xFFFF2D78), Color(0xFFFF8A3D), Color(0xFFF472B6))
    SharedWrappedSlide.TOP_SONG_QUIZ -> SharedSlidePalette(Color(0xFF120E24), Color(0xFF26174A), Color(0xFFC084FC), Color(0xFF38BDF8), Color(0xFFA78BFA))
    SharedWrappedSlide.TOP_SONG_SPOTLIGHT -> SharedSlidePalette(Color(0xFF1B100A), Color(0xFF35170D), Color(0xFFFF8A3D), Color(0xFFFDE047), Color(0xFFFB923C))
    SharedWrappedSlide.TOP_SONGS_LIST -> SharedSlidePalette(Color(0xFF0A111D), Color(0xFF122645), Color(0xFF38BDF8), Color(0xFF1ED760), Color(0xFF60A5FA))
    SharedWrappedSlide.ARTIST_TRADING_CARDS -> SharedSlidePalette(Color(0xFF0B0B12), Color(0xFF1C142B), Color(0xFFF59E0B), Color(0xFFFF2D78), Color(0xFFEAB308))
    SharedWrappedSlide.LISTENING_PLACE -> SharedSlidePalette(Color(0xFF08141E), Color(0xFF161334), Color(0xFF22D3EE), Color(0xFFA855F7), Color(0xFF2DD4BF))
    SharedWrappedSlide.YEAR_AS_BOOK_AND_ALBUMS -> SharedSlidePalette(Color(0xFF17110C), Color(0xFF2C1B12), Color(0xFFF59E0B), Color(0xFFFB7185), Color(0xFFD97706))
    SharedWrappedSlide.PERSONALITY_AND_SUMMARY -> SharedSlidePalette(
        Color(theme.bgStartHex),
        Color(theme.bgEndHex),
        Color(theme.accentHex),
        Color(theme.secondaryHex),
        Color(theme.contourHex),
    )
}

@Composable
private fun SharedTopographicBackdrop(
    palette: SharedSlidePalette,
    isAudioActive: Boolean,
    disableAnimations: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val inBackground = LocalAppInBackground.current
    val animate = !disableAnimations && !inBackground
    val phase: Float
    val pulse: Float
    if (animate) {
        val infinite = rememberInfiniteTransition(label = "sharedTopo")
        phase = infinite.animateFloat(0f, (2.0 * PI).toFloat(), infiniteRepeatable(tween(13_000, easing = LinearEasing)), label = "sPhase").value
        pulse = infinite.animateFloat(0f, if (isAudioActive) 1f else 0.25f, infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "sPulse").value
    } else {
        phase = 0f
        pulse = 0f
    }
    val contourPath = remember { Path() }

    Canvas(modifier) {
        drawRect(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
        drawCircle(
            brush = Brush.radialGradient(listOf(palette.accent.copy(alpha = 0.24f + pulse * 0.10f), Color.Transparent), Offset(size.width * 0.85f, size.height * 0.18f), size.minDimension * 0.72f),
            radius = size.minDimension * 0.8f,
            center = Offset(size.width * 0.85f, size.height * 0.18f),
        )
        drawCircle(
            brush = Brush.radialGradient(listOf(palette.secondary.copy(alpha = 0.20f + pulse * 0.08f), Color.Transparent), Offset(size.width * 0.14f, size.height * 0.84f), size.minDimension * 0.75f),
            radius = size.minDimension * 0.85f,
            center = Offset(size.width * 0.14f, size.height * 0.84f),
        )
        val cx = size.width * 0.84f
        val cy = size.height * 0.20f
        val stepR = size.minDimension * 0.09f
        for (ring in 1..7) {
            val radius = stepR * (ring + 0.6f) * (1f + pulse * 0.03f)
            contourPath.reset()
            val steps = 44
            for (s in 0..steps) {
                val theta = (s.toFloat() / steps) * 2f * PI.toFloat()
                val wobble = sin(theta * 3f + phase + ring * 0.55f) * (11f + pulse * 6f)
                val x = cx + cos(theta) * (radius + wobble)
                val y = cy + sin(theta) * (radius * 0.8f + wobble)
                if (s == 0) contourPath.moveTo(x, y) else contourPath.lineTo(x, y)
            }
            contourPath.close()
            drawPath(contourPath, (if (ring % 2 == 0) palette.contour else palette.accent).copy(alpha = (0.22f - ring * 0.02f).coerceAtLeast(0.05f)), style = Stroke(1.5f))
        }
    }
}

@Composable
private fun SharedEmptySlide(period: SharedWrappedPeriod, palette: SharedSlidePalette, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("No ${period.displayLabel} data yet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text("Listen to music in ArchiveTune to unlock your 2026 Wrapped story, artist trading cards, and receipts.", style = MaterialTheme.typography.bodyMedium, color = Color(0xCCFFFFFF), textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))
        Button(onClick = onClose, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color(0xFF0A0D12))) {
            Text("Back to music", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SharedIntroSlide(report: SharedWrappedReport, palette: SharedSlidePalette, onBegin: () -> Unit, disableAnimations: Boolean = false) {
    val inBackground = LocalAppInBackground.current
    val spin = if (!disableAnimations && !inBackground) {
        val infinite = rememberInfiniteTransition(label = "sIntroSpin")
        infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(18_000, easing = LinearEasing)), label = "sIntroAngle").value
    } else {
        0f
    }
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.24f), border = BorderStroke(1.dp, palette.accent)) {
            Text("2026 TOPOGRAPHIC EDITION", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp, color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = spin }) {
                    drawCircle(Brush.sweepGradient(listOf(palette.accent, palette.secondary, Color(0xFF7C3AED), palette.accent)), style = Stroke(7f))
                }
                Text(report.period.shortBadge.take(4), fontSize = 24.sp, fontWeight = FontWeight.Black, color = Color.White)
            }
            Text("Your ${report.period.shortBadge}\nWrapped.", fontSize = 44.sp, lineHeight = 46.sp, fontWeight = FontWeight.Black, letterSpacing = (-1.2).sp, color = Color.White)
            Text("Every midnight loop, collectible artist card, listening place, and thermal receipt — built from your real listening time.", style = MaterialTheme.typography.bodyLarge, color = Color(0xD8FFF8F0))
        }
        Surface(onClick = onBegin, shape = RoundedCornerShape(18.dp), color = Color(0x1EFFFFFF), border = BorderStroke(1.dp, Color(0x36FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Tap right or swipe to begin", fontWeight = FontWeight.Bold, color = Color.White)
                    Text("${report.slides.size} chapters ready", style = MaterialTheme.typography.labelMedium, color = palette.secondary)
                }
                Text("→", fontSize = 20.sp, fontWeight = FontWeight.Black, color = palette.accent)
            }
        }
    }
}

@Composable
private fun SharedIntroTrackSlide(report: SharedWrappedReport, palette: SharedSlidePalette, onPlay: (MusicRankedItem) -> Unit) {
    val intro = report.introTrack ?: return
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("INTRO TRACK", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("Where your ${report.period.shortBadge} began.", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SharedWrappedArtwork(intro.artworkUrl, intro.title, palette.accent, Modifier.size(200.dp), 26.dp)
            Text(intro.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (intro.subtitle.isNotBlank()) Text(intro.subtitle, style = MaterialTheme.typography.titleMedium, color = palette.secondary)
        }
        OutlinedButton(onClick = { onPlay(intro) }, shape = CircleShape, border = BorderStroke(1.2.dp, palette.accent), modifier = Modifier.fillMaxWidth()) {
            Text("▶ Replay your opening track", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SharedMinutesSlide(report: SharedWrappedReport, palette: SharedSlidePalette) {
    var started by remember(report.period) { mutableStateOf(false) }
    LaunchedEffect(report.period) { started = true }
    val animated by animateFloatAsState(if (started) report.totalMinutes.toFloat() else 0f, tween(1_100, easing = FastOutSlowInEasing), label = "sMins")
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("MINUTES LISTENED", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text(MusicWrappedEngine.formatNumber(animated.roundToLong()), fontSize = 60.sp, lineHeight = 62.sp, fontWeight = FontWeight.Black, letterSpacing = (-2).sp, color = Color.White)
            Text("minutes of pure audible sound", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.secondary)
        }
        Surface(shape = RoundedCornerShape(22.dp), color = Color(0x22FFFFFF), border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.45f)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(report.comparisonHeadline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = Color.White)
                Text(report.comparisonDetail, style = MaterialTheme.typography.bodyMedium, color = Color(0xD5FFFFFF))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SharedMetricTile("LONGEST STREAK", "${report.longestStreakDays} days", "${report.activeDays} active days", palette.accent, Modifier.weight(1f))
            SharedMetricTile("PEAK DAY", "${report.peakDayMinutes} min", "${report.totalPlays} plays", palette.secondary, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SharedSoundStatusSlide(report: SharedWrappedReport, palette: SharedSlidePalette) {
    val st = report.soundStatus
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("2026 SOUND STATUS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.secondary)
            Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.28f), border = BorderStroke(1.dp, palette.accent)) {
                Text(st.badgeLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
            Text(st.statusTitle, fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.Black, color = Color.White)
            Text(st.tagline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.accent)
            Text(st.description, style = MaterialTheme.typography.bodyLarge, color = Color(0xDCFFFFFF))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SharedMetricTile("TOP ARTIST LOYALTY", "${st.loyaltyPercent}%", "of total time", palette.accent, Modifier.weight(1f))
            SharedMetricTile("REPLAY FACTOR", "${MusicWrappedEngine.formatTenths(st.replayRate)}x", "plays per track", palette.secondary, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SharedQuizSlide(
    report: SharedWrappedReport,
    palette: SharedSlidePalette,
    chosenId: String?,
    onChoose: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val quiz = report.topSongQuiz ?: return
    val answered = chosenId != null
    val isCorrect = chosenId == quiz.correctSongId
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("POP QUIZ", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.secondary)
            Text(quiz.prompt, fontSize = 25.sp, lineHeight = 29.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            quiz.options.forEach { option ->
                val isWinner = option.id == quiz.correctSongId
                val isSelected = option.id == chosenId
                val bg = when { !answered -> Color(0x22FFFFFF); isWinner -> Color(0x451ED760); isSelected -> Color(0x45FF2D78); else -> Color(0x14FFFFFF) }
                val border = when { !answered -> Color(0x38FFFFFF); isWinner -> Color(0xFF1ED760); isSelected -> Color(0xFFFF2D78); else -> Color(0x1EFFFFFF) }
                Surface(onClick = { if (!answered) onChoose(option.id) }, shape = RoundedCornerShape(18.dp), color = bg, border = BorderStroke(1.2.dp, border), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SharedWrappedArtwork(option.artworkUrl, option.title, palette.accent, Modifier.size(44.dp), 12.dp)
                        Column(Modifier.weight(1f)) {
                            Text(option.title, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(option.subtitle.ifBlank { "Track" }, style = MaterialTheme.typography.bodySmall, color = Color(0xBBFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (answered && isWinner) Text("✓", fontWeight = FontWeight.Black, color = Color(0xFF1ED760))
                    }
                }
            }
        }
        if (answered) {
            Surface(onClick = onContinue, shape = RoundedCornerShape(16.dp), color = if (isCorrect) Color(0x361ED760) else Color(0x36FF2D78), border = BorderStroke(1.dp, if (isCorrect) Color(0xFF1ED760) else Color(0xFFFF2D78)), modifier = Modifier.fillMaxWidth()) {
                Text(if (isCorrect) "Nailed it! See your #1 spotlight →" else "Plot twist! Meet your real #1 →", fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(14.dp))
            }
        } else {
            Text("Tap a song to lock in your guess", style = MaterialTheme.typography.labelMedium, color = Color(0xAAFFFFFF), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SharedTopSongSlide(report: SharedWrappedReport, palette: SharedSlidePalette, onPlay: (MusicRankedItem) -> Unit, disableAnimations: Boolean = false) {
    val song = report.topSong ?: return
    val inBackground = LocalAppInBackground.current
    val discAngle = if (!disableAnimations && !inBackground) {
        val infinite = rememberInfiniteTransition(label = "sVinyl")
        infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(9_000, easing = LinearEasing)), label = "sVinylA").value
    } else {
        0f
    }
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("YOUR #1 SONG", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("You couldn't stop hitting replay.", style = MaterialTheme.typography.titleMedium, color = Color(0xCCFFFFFF))
        }
        Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.padding(start = 100.dp).size(168.dp).graphicsLayer { rotationZ = discAngle }) {
                drawCircle(Color(0xFF14151B))
                drawCircle(Color(0x33FFFFFF), radius = size.minDimension * 0.44f, style = Stroke(2f))
                drawCircle(palette.accent, radius = size.minDimension * 0.16f)
            }
            SharedWrappedArtwork(song.artworkUrl, song.title, palette.accent, Modifier.padding(end = 52.dp).size(182.dp), 24.dp)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(song.title, fontSize = 28.sp, lineHeight = 31.sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (song.subtitle.isNotBlank()) Text(song.subtitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.secondary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SharedMetricTile("PLAYS", "${song.playCount}x", "counted plays", palette.accent, Modifier.weight(1f))
                SharedMetricTile("TIME", MusicStatisticsQuery.formatListeningTime(song.listeningMs), "listened", palette.secondary, Modifier.weight(1f))
            }
            OutlinedButton(onClick = { onPlay(song) }, shape = CircleShape, border = BorderStroke(1.2.dp, palette.accent), modifier = Modifier.fillMaxWidth()) {
                Text("▶ Play #1 Song", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SharedTopSongsListSlide(report: SharedWrappedReport, palette: SharedSlidePalette, onPlay: (MusicRankedItem) -> Unit, onOpenReceipts: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("YOUR TOP 5 SONGS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("The ${report.period.shortBadge} Mixtape", fontSize = 28.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            report.topSongs.take(5).forEachIndexed { idx, song ->
                Surface(
                    onClick = { onPlay(song) },
                    shape = RoundedCornerShape(16.dp),
                    color = if (idx == 0) palette.accent.copy(alpha = 0.24f) else Color(0x1EFFFFFF),
                    border = BorderStroke(1.dp, if (idx == 0) palette.accent else Color(0x28FFFFFF)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("0${idx + 1}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 16.sp, color = if (idx == 0) palette.secondary else palette.accent)
                        SharedWrappedArtwork(song.artworkUrl, song.title, palette.accent, Modifier.size(42.dp), 10.dp)
                        Column(Modifier.weight(1f)) {
                            Text(song.title, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.subtitle.ifBlank { "Artist" }, style = MaterialTheme.typography.bodySmall, color = Color(0xBBFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${song.playCount}x", fontWeight = FontWeight.Black, color = Color.White)
                    }
                }
            }
        }
        Surface(onClick = onOpenReceipts, shape = RoundedCornerShape(14.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, Color(0x36FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Text("View full 2026 Listening Receipt →", color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun SharedArtistCardsSlide(report: SharedWrappedReport, palette: SharedSlidePalette, selectedIndex: Int, onSelectIndex: (Int) -> Unit) {
    val cards = report.artistCards
    if (cards.isEmpty()) return
    val active = cards[selectedIndex.coerceIn(0, cards.lastIndex)]
    val rarityColor = Color(active.rarity.accentHex)
    Column(Modifier.fillMaxSize().padding(vertical = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("2026 ARTIST TRADING CARDS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp, color = rarityColor)
            Text("Tap a rank to inspect your foil deck", style = MaterialTheme.typography.bodySmall, color = Color(0xC2FFFFFF))
        }
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = Color(0xE812141E),
            border = BorderStroke(2.4.dp, Brush.linearGradient(listOf(rarityColor, palette.secondary, Color.White, rarityColor))),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = rarityColor.copy(alpha = 0.25f), border = BorderStroke(1.dp, rarityColor)) {
                        Text("#${active.rank} · ${active.rarity.label}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    Text(active.serialCode, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = Color(0xAAFFFFFF))
                }
                SharedWrappedArtwork(active.artist.artworkUrl, active.artist.title, rarityColor, Modifier.size(132.dp), 66.dp)
                Text(active.artist.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(active.devotionBadge, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = rarityColor)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SharedMetricTile("SHARE", "${active.sharePercent}%", "of year", rarityColor, Modifier.weight(1f), compact = true)
                    SharedMetricTile("TIME", MusicStatisticsQuery.formatListeningTime(active.artist.listeningMs), "listened", palette.secondary, Modifier.weight(1f), compact = true)
                    SharedMetricTile("PLAYS", "${active.artist.playCount}", "plays", palette.accent, Modifier.weight(1f), compact = true)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            cards.forEachIndexed { idx, card ->
                val selected = idx == selectedIndex
                val chipColor = Color(card.rarity.accentHex)
                Surface(onClick = { onSelectIndex(idx) }, shape = RoundedCornerShape(14.dp), color = if (selected) chipColor.copy(alpha = 0.30f) else Color(0x1CFFFFFF), border = BorderStroke(1.2.dp, if (selected) chipColor else Color(0x2AFFFFFF)), modifier = Modifier.weight(1f)) {
                    Column(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("#${card.rank}", fontWeight = FontWeight.Black, fontSize = 13.sp, color = if (selected) Color.White else chipColor)
                        Text(card.artist.title, style = MaterialTheme.typography.labelSmall, color = Color(0xCCFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedListeningPlaceSlide(report: SharedWrappedReport, palette: SharedSlidePalette) {
    val place = report.listeningPlace
    val maxHour = remember(report.hourlyMs) { report.hourlyMs.maxOrNull()?.coerceAtLeast(1L) ?: 1L }
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("2026 LISTENING PLACE", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.24f), border = BorderStroke(1.dp, palette.accent)) {
                Text(place.regionTag, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
            }
            Text(place.name, fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Black, color = Color.White)
            Text(place.description, style = MaterialTheme.typography.bodyMedium, color = Color(0xD5FFFFFF))
        }
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, Color(0x30FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("24-HOUR AUDIO CLOCK", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = palette.secondary)
                Canvas(Modifier.fillMaxWidth().height(86.dp)) {
                    val slotW = size.width / 24f
                    report.hourlyMs.forEachIndexed { idx, value ->
                        val ratio = (value.toFloat() / maxHour.toFloat()).coerceIn(0.08f, 1f)
                        val bh = size.height * ratio
                        drawRoundRect(
                            color = if (ratio > 0.72f) palette.accent else palette.secondary.copy(alpha = 0.72f),
                            topLeft = Offset(idx * slotW + 2f, size.height - bh),
                            size = Size((slotW - 4f).coerceAtLeast(2f), bh),
                            cornerRadius = CornerRadius(6f, 6f),
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SharedMetricTile("PEAK HOUR", place.peakHourLabel, place.peakTimeWindow, palette.accent, Modifier.weight(1f), compact = true)
            SharedMetricTile("PEAK DAY", place.peakDayLabel, "Weekly surge", palette.secondary, Modifier.weight(1f), compact = true)
        }
    }
}

@Composable
private fun SharedYearBookSlide(report: SharedWrappedReport, palette: SharedSlidePalette) {
    val book = report.yearBook
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("YOUR YEAR AS A BOOK", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
        Surface(
            shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp),
            color = Color(0xFF1A1422),
            border = BorderStroke(1.5.dp, palette.accent.copy(alpha = 0.7f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.width(18.dp).height(240.dp).background(Brush.verticalGradient(listOf(palette.accent, palette.secondary))))
                Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(book.editionLabel, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = Color(0xDDFFFFFF))
                    Text(book.title, fontFamily = FontFamily.Serif, fontSize = 26.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(book.subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF))
                    Spacer(Modifier.height(4.dp))
                    listOf(book.chapterOne, book.chapterTwo, book.chapterThree).forEach {
                        Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SharedMetricTile("SONGS", "${report.uniqueSongs}", "unique tracks", palette.accent, Modifier.weight(1f), compact = true)
            SharedMetricTile("ARTISTS", "${report.uniqueArtists}", "unique artists", palette.secondary, Modifier.weight(1f), compact = true)
        }
    }
}

@Composable
private fun SharedPersonalitySummarySlide(
    report: SharedWrappedReport,
    selectedTheme: SharedWrappedTheme,
    onSelectTheme: (SharedWrappedTheme) -> Unit,
) {
    val accent = Color(selectedTheme.accentHex)
    val secondary = Color(selectedTheme.secondaryHex)
    val fg = Color(selectedTheme.fgHex)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("LISTENING PERSONALITY", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp, color = accent)
                Text(report.personality.title, fontSize = 24.sp, fontWeight = FontWeight.Black, color = fg)
            }
            Surface(shape = RoundedCornerShape(12.dp), color = accent.copy(alpha = 0.25f), border = BorderStroke(1.2.dp, accent)) {
                Text(report.personality.code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 15.sp, color = fg, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            report.personality.traits.forEach { trait ->
                Surface(shape = CircleShape, color = Color(0x20FFFFFF), border = BorderStroke(1.dp, Color(0x32FFFFFF))) {
                    Text(trait, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = fg, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
            }
        }
        Surface(shape = RoundedCornerShape(22.dp), color = Color(0xC00B0E15), border = BorderStroke(1.2.dp, accent.copy(alpha = 0.55f)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SharedWrappedArtwork(report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl, report.topArtist?.title ?: "AT", accent, Modifier.size(62.dp), 16.dp)
                    Column(Modifier.weight(1f)) {
                        Text("${MusicWrappedEngine.formatNumber(report.totalMinutes)} MIN LISTENED", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, color = accent)
                        Text("${report.soundStatus.statusTitle} · ${report.listeningPlace.name}", style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP ARTISTS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = accent)
                        report.topArtists.take(5).forEachIndexed { idx, a ->
                            Text("${idx + 1}. ${a.title}", style = MaterialTheme.typography.bodySmall, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP SONGS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = secondary)
                        report.topSongs.take(5).forEachIndexed { idx, s ->
                            Text("${idx + 1}. ${s.title}", style = MaterialTheme.typography.bodySmall, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SharedWrappedTheme.entries.forEach { theme ->
                val chosen = theme == selectedTheme
                Surface(onClick = { onSelectTheme(theme) }, shape = RoundedCornerShape(14.dp), color = if (chosen) Color(theme.accentHex).copy(alpha = 0.25f) else Color(0x1CFFFFFF), border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) Color(theme.accentHex) else Color(0x2EFFFFFF)), modifier = Modifier.weight(1f)) {
                    Column(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(18.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryHex)))))
                        Text(theme.label, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedReceiptsOverlay(report: SharedWrappedReport, onDismiss: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("SONGS", "ARTISTS", "ALBUMS")
    val lines = when (tab) { 0 -> report.receiptSongs; 1 -> report.receiptArtists; else -> report.receiptAlbums }
    Box(Modifier.fillMaxSize().background(Color(0xC4000000)).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFFF6F1E5), modifier = Modifier.fillMaxWidth(0.92f).heightIn(max = 580.dp).clickable(enabled = false) {}) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("ARCHIVETUNE RECEIPT", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 17.sp, color = Color(0xFF151515))
                        Text("${report.period.displayLabel.uppercase()} · ITEMIZED LOG", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFF5A554A))
                    }
                    TextButton(onClick = onDismiss) { Text("Close", color = Color(0xFF151515), fontWeight = FontWeight.Bold) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tabs.forEachIndexed { idx, label ->
                        val active = idx == tab
                        Surface(onClick = { tab = idx }, shape = RoundedCornerShape(10.dp), color = if (active) Color(0xFF151515) else Color(0xFFE7DFCE), modifier = Modifier.weight(1f)) {
                            Text(label, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = if (active) Color(0xFFF6F1E5) else Color(0xFF2A2721), textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lines, key = { "${tab}_${it.index}" }) { line ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(line.index.toString().padStart(2, '0'), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF6A6357))
                            Column(Modifier.weight(1f)) {
                                Text(line.title.uppercase(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF151515), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(line.subtitle, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFF665F53), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("${line.playsLabel} · ${line.durationLabel}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF151515))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("TOTAL AUDIBLE TIME", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                    Text("${MusicWrappedEngine.formatNumber(report.totalMinutes)} MIN", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                }
            }
        }
    }
}

@Composable
private fun SharedMetricTile(label: String, value: String, sub: String, accent: Color, modifier: Modifier = Modifier, compact: Boolean = false) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, accent.copy(alpha = 0.40f)), modifier = modifier) {
        Column(Modifier.padding(if (compact) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = Color(0xB8FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SharedWrappedArtwork(artworkUrl: String?, fallbackText: String, accent: Color, modifier: Modifier = Modifier, cornerRadius: Dp = 16.dp) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(modifier.clip(shape).background(Brush.linearGradient(listOf(accent.copy(alpha = 0.65f), Color(0xFF181A24)))).border(1.2.dp, Color(0x44FFFFFF), shape), contentAlignment = Alignment.Center) {
        if (!artworkUrl.isNullOrBlank()) {
            AsyncImage(model = artworkUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(fallbackText.trim().take(2).uppercase().ifBlank { "AT" }, fontWeight = FontWeight.Black, fontSize = 20.sp, color = Color.White)
        }
    }
}
