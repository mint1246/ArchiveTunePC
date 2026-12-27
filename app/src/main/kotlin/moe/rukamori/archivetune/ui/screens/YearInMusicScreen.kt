/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package moe.rukamori.archivetune.ui.screens

import android.graphics.Bitmap
import android.widget.Toast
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.LocalPlayerConnection
import moe.rukamori.archivetune.innertube.models.WatchEndpoint
import moe.rukamori.archivetune.playback.queues.YouTubeQueue
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedPeriod
import moe.rukamori.archivetune.statistics.wrapped.WrappedReceiptLine
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import moe.rukamori.archivetune.statistics.wrapped.WrappedSlideKind
import moe.rukamori.archivetune.LocalAnimationsDisabled
import moe.rukamori.archivetune.LocalIsActivityStarted
import moe.rukamori.archivetune.statistics.wrapped.WrappedStoryTheme
import moe.rukamori.archivetune.viewmodels.YearInMusicUiState
import moe.rukamori.archivetune.viewmodels.YearInMusicViewModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

private const val ANDROID_SLIDE_AUTO_ADVANCE_MS = 8_000L

@Composable
fun AndroidWrappedLaunchBanner(
    year: Int,
    totalMinutes: Long,
    topArtistName: String?,
    onOpenWrapped: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isStarted = LocalIsActivityStarted.current
    val animationsDisabled = LocalAnimationsDisabled.current
    val animate = isStarted && !animationsDisabled
    val phase =
        if (animate) {
            val infinite = rememberInfiniteTransition(label = "androidWrappedBanner")
            val animatedPhase by infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart),
                label = "androidBannerPhase",
            )
            animatedPhase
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
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF0B0E16), Color(0xFF1F1030), Color(0xFF102422)),
                        ),
                    ),
        ) {
            Canvas(Modifier.matchParentSize()) {
                val cx = size.width * 0.88f
                val cy = size.height * 0.45f
                for (ring in 1..5) {
                    val baseR = 28f + ring * 26f
                    contourPath.reset()
                    val steps = 40
                    for (i in 0..steps) {
                        val theta = (i.toFloat() / steps) * 2f * PI.toFloat()
                        val wobble = sin(theta * 3f + phase + ring * 0.5f) * 8f
                        val x = cx + cos(theta) * (baseR + wobble)
                        val y = cy + sin(theta) * (baseR * 0.72f + wobble)
                        if (i == 0) contourPath.moveTo(x, y) else contourPath.lineTo(x, y)
                    }
                    contourPath.close()
                    drawPath(
                        path = contourPath,
                        color = if (ring % 2 == 0) Color(0x401ED760) else Color(0x45FF2D78),
                        style = Stroke(width = 1.6f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFFFF2D78), Color(0xFF7C3AED), Color(0xFF1ED760)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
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
                        text = "Your $year Wrapped is here",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = Color(0xFFFFF8F0),
                    )
                    val sub =
                        if (totalMinutes > 0L) {
                            buildString {
                                append("${WrappedEngine.formatNumber(totalMinutes)} min")
                                topArtistName?.takeIf(String::isNotBlank)?.let { append(" · Top artist: $it") }
                            }
                        } else {
                            "Trading cards, receipts, listening place & Post Story"
                        }
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xCCFFF8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(shape = CircleShape, color = Color(0xFFFFF8F0)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Open Wrapped",
                        tint = Color(0xFF0A0D12),
                        modifier = Modifier.padding(10.dp).size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun YearInMusicScreen(
    navController: NavController,
    initialYear: Int? = null,
    viewModel: YearInMusicViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialYear) {
        if (initialYear != null) {
            viewModel.selectYear(initialYear)
        }
    }

    when (val state = uiState) {
        YearInMusicUiState.Loading -> {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xFF0A0D12)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = Color(0xFFFF2D78))
            }
        }

        is YearInMusicUiState.Content -> {
            AndroidWrappedStoryScreen(
                report = state.report,
                onSelectPeriod = viewModel::selectPeriod,
                navController = navController,
            )
        }
    }
}

@Composable
private fun AndroidWrappedStoryScreen(
    report: WrappedReport,
    onSelectPeriod: (WrappedPeriod) -> Unit,
    navController: NavController,
) {
    val context = LocalContext.current
    val playerConnection = LocalPlayerConnection.current
    val isPlaying by remember(playerConnection) { playerConnection?.isPlaying ?: flowOf(false) }
        .collectAsStateWithLifecycle(initialValue = false)
    val playingMedia by remember(playerConnection) { playerConnection?.mediaMetadata ?: flowOf(null) }
        .collectAsStateWithLifecycle(initialValue = null)

    val slides = report.slides.ifEmpty { listOf(WrappedSlideKind.INTRO) }
    var slideIndex by remember(report.period) { mutableIntStateOf(0) }
    var slideDirection by remember { mutableIntStateOf(1) }
    var isManuallyPaused by remember { mutableStateOf(false) }
    var isHolding by remember { mutableStateOf(false) }
    var slideProgress by remember { mutableFloatStateOf(0f) }
    var selectedTheme by remember { mutableStateOf(WrappedStoryTheme.TOPOGRAPHIC_2026) }
    var selectedArtistCardIndex by remember(report.period) { mutableIntStateOf(0) }
    var quizChoiceId by remember(report.period) { mutableStateOf<String?>(null) }
    var showReceiptsSheet by remember { mutableStateOf(false) }
    var showPostStorySheet by remember { mutableStateOf(false) }
    var periodMenuOpen by remember { mutableStateOf(false) }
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

    fun playSong(songId: String) {
        playerConnection?.playQueue(YouTubeQueue(endpoint = WatchEndpoint(videoId = songId)))
    }

    val topSongId = report.topSong?.id
    val isSoundtrackPlaying = topSongId != null && playingMedia?.id == topSongId && isPlaying

    val isStarted = LocalIsActivityStarted.current
    val quizBlocking = currentSlide == WrappedSlideKind.TOP_SONG_QUIZ && quizChoiceId == null
    val timerPaused =
        !isStarted || isManuallyPaused || isHolding || showReceiptsSheet || showPostStorySheet || quizBlocking || !report.hasData || safeIndex == slides.lastIndex

    LaunchedEffect(safeIndex, timerPaused, report.period) {
        if (safeIndex == slides.lastIndex) {
            slideProgress = 1f
            return@LaunchedEffect
        }
        val tickMs = 40L
        val step = tickMs.toFloat() / ANDROID_SLIDE_AUTO_ADVANCE_MS.toFloat()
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

    val palette = remember(currentSlide, selectedTheme) { androidSlidePalette(currentSlide, selectedTheme) }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF080A10))) {
        AndroidTopographicBackdrop(
            palette = palette,
            isAudioActive = isPlaying,
            modifier = Modifier.fillMaxSize(),
        )

        // Tap left/right, hold to pause, and horizontal swipe gesture layer
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(safeIndex, slides.size) {
                        detectTapGestures(
                            onPress = {
                                isHolding = true
                                tryAwaitRelease()
                                isHolding = false
                            },
                            onTap = { offset ->
                                if (offset.x < size.width * 0.32f) goPrev() else goNext()
                            },
                        )
                    }.pointerInput(safeIndex, slides.size) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragAccumulator = 0f },
                            onHorizontalDrag = { _, dragAmount -> dragAccumulator += dragAmount },
                            onDragEnd = {
                                if (dragAccumulator < -72f) goNext() else if (dragAccumulator > 72f) goPrev()
                                dragAccumulator = 0f
                            },
                        )
                    },
        )

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            // Segmented Story Progress Bars
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in slides.indices) {
                    val fill =
                        when {
                            i < safeIndex -> 1f
                            i == safeIndex -> slideProgress.coerceIn(0f, 1f)
                            else -> 0f
                        }
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(Color(0x38FFFFFF)),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fill)
                                    .clip(CircleShape)
                                    .background(if (i == safeIndex) palette.accent else Color.White),
                        )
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
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = report.period.displayLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                    DropdownMenu(expanded = periodMenuOpen, onDismissRequest = { periodMenuOpen = false }) {
                        report.availablePeriods.forEach { period ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = period.displayLabel,
                                        fontWeight = if (period == report.period) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    periodMenuOpen = false
                                    onSelectPeriod(period)
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                if (topSongId != null) {
                    IconButton(
                        onClick = {
                            if (playingMedia?.id == topSongId) {
                                playerConnection?.player?.let { player ->
                                    if (player.isPlaying) player.pause() else player.play()
                                }
                            } else {
                                playSong(topSongId)
                            }
                        },
                        modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0x28FFFFFF)),
                    ) {
                        Icon(
                            imageVector = if (isSoundtrackPlaying) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                            contentDescription = "Soundtrack",
                            tint = if (isSoundtrackPlaying) palette.accent else Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                IconButton(
                    onClick = { isManuallyPaused = !isManuallyPaused },
                    modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0x28FFFFFF)),
                ) {
                    Icon(
                        imageVector = if (isManuallyPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = "Pause",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }

                IconButton(
                    onClick = { navController.navigateUp() },
                    modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0x28FFFFFF)),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(18.dp))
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
                    label = "androidWrappedSlide",
                ) { slide ->
                    if (!report.hasData) {
                        AndroidEmptyWrappedSlide(report.period, palette) { navController.navigateUp() }
                    } else {
                        when (slide) {
                            WrappedSlideKind.INTRO -> AndroidIntroSlide(report, palette, onBegin = ::goNext)
                            WrappedSlideKind.INTRO_TRACK -> AndroidIntroTrackSlide(report, palette, onPlaySong = ::playSong)
                            WrappedSlideKind.MINUTES_AND_STREAK -> AndroidMinutesSlide(report, palette)
                            WrappedSlideKind.SOUND_STATUS -> AndroidSoundStatusSlide(report, palette)
                            WrappedSlideKind.TOP_SONG_QUIZ -> AndroidQuizSlide(
                                report = report,
                                palette = palette,
                                chosenSongId = quizChoiceId,
                                onChoose = { quizChoiceId = it },
                                onContinue = ::goNext,
                            )
                            WrappedSlideKind.TOP_SONG_SPOTLIGHT -> AndroidTopSongSlide(report, palette, onPlaySong = ::playSong)
                            WrappedSlideKind.TOP_SONGS_LIST -> AndroidTopSongsListSlide(
                                report = report,
                                palette = palette,
                                onPlaySong = ::playSong,
                                onOpenReceipts = { showReceiptsSheet = true },
                            )
                            WrappedSlideKind.ARTIST_TRADING_CARDS -> AndroidArtistCardsSlide(
                                report = report,
                                palette = palette,
                                selectedIndex = selectedArtistCardIndex,
                                onSelectIndex = { selectedArtistCardIndex = it },
                                onOpenArtist = { artistId -> navController.navigate("artist/$artistId") },
                            )
                            WrappedSlideKind.LISTENING_PLACE -> AndroidListeningPlaceSlide(report, palette)
                            WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS -> AndroidYearBookSlide(report, palette)
                            WrappedSlideKind.PERSONALITY_AND_SUMMARY -> AndroidPersonalitySummarySlide(
                                report = report,
                                selectedTheme = selectedTheme,
                                onSelectTheme = { selectedTheme = it },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Bottom Action Bar: Post Story + 2026 Listening Receipts
            if (report.hasData) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { showPostStorySheet = true },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0D12)),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 13.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.IosShare, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Post Story", fontWeight = FontWeight.Black)
                    }

                    Surface(
                        onClick = { showReceiptsSheet = true },
                        shape = CircleShape,
                        color = Color(0x2BFFFFFF),
                        border = BorderStroke(1.dp, Color(0x45FFFFFF)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.ReceiptLong, contentDescription = "Receipt", tint = Color.White, modifier = Modifier.size(18.dp))
                            Text("Receipt", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        // 2026 Thermal Listening Receipts Modal
        AnimatedVisibility(
            visible = showReceiptsSheet,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.94f),
            exit = fadeOut(tween(150)),
        ) {
            AndroidReceiptsOverlay(report = report, onDismiss = { showReceiptsSheet = false })
        }

        // Post Story Bottom Sheet (Instagram Story / Share Sheet / Save to Gallery / Text Recap)
        if (showPostStorySheet) {
            AndroidPostStoryBottomSheet(
                report = report,
                slide = currentSlide,
                selectedTheme = selectedTheme,
                selectedArtistIndex = selectedArtistCardIndex,
                onSelectTheme = { selectedTheme = it },
                onDismiss = { showPostStorySheet = false },
                onToast = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() },
            )
        }
    }
}

private data class AndroidSlidePalette(
    val bgTop: Color,
    val bgBottom: Color,
    val accent: Color,
    val secondary: Color,
    val contour: Color,
)

private fun androidSlidePalette(
    slide: WrappedSlideKind,
    theme: WrappedStoryTheme,
): AndroidSlidePalette =
    when (slide) {
        WrappedSlideKind.INTRO -> AndroidSlidePalette(Color(0xFF0A0D14), Color(0xFF1E102C), Color(0xFFFF2D78), Color(0xFF1ED760), Color(0xFF34D399))
        WrappedSlideKind.INTRO_TRACK -> AndroidSlidePalette(Color(0xFF10131C), Color(0xFF1F1635), Color(0xFF38BDF8), Color(0xFFF59E0B), Color(0xFF60A5FA))
        WrappedSlideKind.MINUTES_AND_STREAK -> AndroidSlidePalette(Color(0xFF0B140E), Color(0xFF102A1B), Color(0xFF1ED760), Color(0xFFD9FF3F), Color(0xFF4ADE80))
        WrappedSlideKind.SOUND_STATUS -> AndroidSlidePalette(Color(0xFF180B18), Color(0xFF2E1027), Color(0xFFFF2D78), Color(0xFFFF8A3D), Color(0xFFF472B6))
        WrappedSlideKind.TOP_SONG_QUIZ -> AndroidSlidePalette(Color(0xFF120E24), Color(0xFF26174A), Color(0xFFC084FC), Color(0xFF38BDF8), Color(0xFFA78BFA))
        WrappedSlideKind.TOP_SONG_SPOTLIGHT -> AndroidSlidePalette(Color(0xFF1B100A), Color(0xFF35170D), Color(0xFFFF8A3D), Color(0xFFFDE047), Color(0xFFFB923C))
        WrappedSlideKind.TOP_SONGS_LIST -> AndroidSlidePalette(Color(0xFF0A111D), Color(0xFF122645), Color(0xFF38BDF8), Color(0xFF1ED760), Color(0xFF60A5FA))
        WrappedSlideKind.ARTIST_TRADING_CARDS -> AndroidSlidePalette(Color(0xFF0B0B12), Color(0xFF1C142B), Color(0xFFF59E0B), Color(0xFFFF2D78), Color(0xFFEAB308))
        WrappedSlideKind.LISTENING_PLACE -> AndroidSlidePalette(Color(0xFF08141E), Color(0xFF161334), Color(0xFF22D3EE), Color(0xFFA855F7), Color(0xFF2DD4BF))
        WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS -> AndroidSlidePalette(Color(0xFF17110C), Color(0xFF2C1B12), Color(0xFFF59E0B), Color(0xFFFB7185), Color(0xFFD97706))
        WrappedSlideKind.PERSONALITY_AND_SUMMARY -> AndroidSlidePalette(
            Color(theme.backgroundStartHex),
            Color(theme.backgroundEndHex),
            Color(theme.accentHex),
            Color(theme.secondaryAccentHex),
            Color(theme.contourHex),
        )
    }

@Composable
private fun AndroidTopographicBackdrop(
    palette: AndroidSlidePalette,
    isAudioActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val isStarted = LocalIsActivityStarted.current
    val animationsDisabled = LocalAnimationsDisabled.current
    val animate = isStarted && !animationsDisabled
    val phase: Float
    val pulse: Float
    if (animate) {
        val infinite = rememberInfiniteTransition(label = "androidTopo")
        val animatedPhase by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(13_000, easing = LinearEasing), RepeatMode.Restart),
            label = "androidTopoPhase",
        )
        val animatedPulse by infinite.animateFloat(
            initialValue = 0f,
            targetValue = if (isAudioActive) 1f else 0.25f,
            animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "androidAudioPulse",
        )
        phase = animatedPhase
        pulse = animatedPulse
    } else {
        phase = 0f
        pulse = 0f
    }
    val topoPath = remember { Path() }

    Canvas(modifier) {
        drawRect(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
        drawCircle(
            brush = Brush.radialGradient(
                listOf(palette.accent.copy(alpha = 0.24f + pulse * 0.10f), Color.Transparent),
                center = Offset(size.width * 0.85f, size.height * 0.18f),
                radius = size.minDimension * 0.72f,
            ),
            radius = size.minDimension * 0.8f,
            center = Offset(size.width * 0.85f, size.height * 0.18f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(palette.secondary.copy(alpha = 0.20f + pulse * 0.08f), Color.Transparent),
                center = Offset(size.width * 0.14f, size.height * 0.84f),
                radius = size.minDimension * 0.75f,
            ),
            radius = size.minDimension * 0.85f,
            center = Offset(size.width * 0.14f, size.height * 0.84f),
        )

        val cx = size.width * 0.84f
        val cy = size.height * 0.20f
        val stepR = size.minDimension * 0.09f
        for (ring in 1..7) {
            val radius = stepR * (ring + 0.6f) * (1f + pulse * 0.03f)
            topoPath.reset()
            val steps = 48
            for (s in 0..steps) {
                val theta = (s.toFloat() / steps) * 2f * PI.toFloat()
                val wobble = sin(theta * 3f + phase + ring * 0.55f) * (12f + pulse * 6f)
                val x = cx + cos(theta) * (radius + wobble)
                val y = cy + sin(theta) * (radius * 0.8f + wobble)
                if (s == 0) topoPath.moveTo(x, y) else topoPath.lineTo(x, y)
            }
            topoPath.close()
            drawPath(
                path = topoPath,
                color = (if (ring % 2 == 0) palette.contour else palette.accent).copy(alpha = (0.22f - ring * 0.02f).coerceAtLeast(0.05f)),
                style = Stroke(width = 1.5f),
            )
        }
    }
}

@Composable
private fun AndroidEmptyWrappedSlide(
    period: WrappedPeriod,
    palette: AndroidSlidePalette,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.accent, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text("No ${period.displayLabel} data yet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            "Play music in ArchiveTune and your audible listening time will unlock your 2026 Wrapped story, artist trading cards, and receipts.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xCCFFFFFF),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        Button(onClick = onClose, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color(0xFF0A0D12))) {
            Text("Back to music", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AndroidIntroSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    onBegin: () -> Unit,
) {
    val animate = LocalIsActivityStarted.current && !LocalAnimationsDisabled.current
    val spin =
        if (animate) {
            val infinite = rememberInfiniteTransition(label = "aIntroSpin")
            val animatedSpin by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(18_000, easing = LinearEasing)), label = "aIntroAngle")
            animatedSpin
        } else {
            0f
        }

    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.24f), border = BorderStroke(1.dp, palette.accent)) {
            Text("2026 TOPOGRAPHIC EDITION", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp, color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(116.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = spin }) {
                    drawCircle(Brush.sweepGradient(listOf(palette.accent, palette.secondary, Color(0xFF7C3AED), palette.accent)), style = Stroke(7f))
                    drawCircle(Color(0x33FFFFFF), radius = size.minDimension * 0.34f, style = Stroke(2.5f))
                }
                Text(report.period.shortBadge.take(4), fontSize = 26.sp, fontWeight = FontWeight.Black, color = Color.White)
            }
            Text("Your ${report.period.shortBadge}\nWrapped.", fontSize = 46.sp, lineHeight = 48.sp, fontWeight = FontWeight.Black, letterSpacing = (-1.2).sp, color = Color.White)
            Text("Every obsession track, collectible artist card, listening place, and thermal receipt — built from your real listening time.", style = MaterialTheme.typography.bodyLarge, color = Color(0xD8FFF8F0))
        }
        Surface(onClick = onBegin, shape = RoundedCornerShape(18.dp), color = Color(0x1EFFFFFF), border = BorderStroke(1.dp, Color(0x36FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Tap right or swipe to begin", fontWeight = FontWeight.Bold, color = Color.White)
                    Text("${report.slides.size} chapters ready", style = MaterialTheme.typography.labelMedium, color = palette.secondary)
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = palette.accent)
            }
        }
    }
}

@Composable
private fun AndroidIntroTrackSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    onPlaySong: (String) -> Unit,
) {
    val intro = report.introTrack ?: return
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("INTRO TRACK", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("Where your ${report.period.shortBadge} began.", fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black, color = Color.White)
            Text("First recorded on ${intro.playedDateLabel}", style = MaterialTheme.typography.bodyMedium, color = Color(0xC8FFFFFF))
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AndroidWrappedArtwork(intro.track.artworkUrl, intro.track.title, palette.accent, Modifier.size(210.dp), 28.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(intro.track.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (intro.track.subtitle.isNotBlank()) {
                    Text(intro.track.subtitle, style = MaterialTheme.typography.titleMedium, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        OutlinedButton(onClick = { onPlaySong(intro.track.id) }, shape = CircleShape, border = BorderStroke(1.2.dp, palette.accent), modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(6.dp))
            Text("Replay your opening track", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AndroidMinutesSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
) {
    var started by remember(report.period) { mutableStateOf(false) }
    LaunchedEffect(report.period) { started = true }
    val animatedMinutes by animateFloatAsState(if (started) report.totalMinutes.toFloat() else 0f, tween(1_150, easing = FastOutSlowInEasing), label = "aMins")

    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("MINUTES LISTENED", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text(WrappedEngine.formatNumber(animatedMinutes.roundToLong()), fontSize = 62.sp, lineHeight = 64.sp, fontWeight = FontWeight.Black, letterSpacing = (-2).sp, color = Color.White)
            Text("minutes of pure audible sound", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.secondary)
        }
        Surface(shape = RoundedCornerShape(22.dp), color = Color(0x22FFFFFF), border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.45f)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(report.comparison.headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = Color.White)
                Text(report.comparison.detail, style = MaterialTheme.typography.bodyMedium, color = Color(0xD5FFFFFF))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AndroidMetricTile("LONGEST STREAK", "${report.longestStreakDays} days", "${report.activeDays} active days", palette.accent, Modifier.weight(1f))
            AndroidMetricTile("PEAK DAY", report.peakDay?.dateLabel ?: "—", report.peakDay?.let { "${it.minutes} min" } ?: "—", palette.secondary, Modifier.weight(1f))
        }
    }
}

@Composable
private fun AndroidSoundStatusSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
) {
    val status = report.soundStatus
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("2026 SOUND STATUS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.secondary)
            Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.28f), border = BorderStroke(1.dp, palette.accent)) {
                Text(status.badgeLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.4.sp, color = Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
            Text(status.statusTitle, fontSize = 42.sp, lineHeight = 44.sp, fontWeight = FontWeight.Black, letterSpacing = (-1).sp, color = Color.White)
            Text(status.tagline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.accent)
            Text(status.description, style = MaterialTheme.typography.bodyLarge, color = Color(0xDCFFFFFF))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AndroidMetricTile("TOP ARTIST LOYALTY", "${status.loyaltyPercent}%", "of total time", palette.accent, Modifier.weight(1f))
            AndroidMetricTile("REPLAY FACTOR", "${"%.1f".format(status.replayRate)}x", "plays per track", palette.secondary, Modifier.weight(1f))
        }
    }
}

@Composable
private fun AndroidQuizSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    chosenSongId: String?,
    onChoose: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val quiz = report.topSongQuiz ?: return
    val answered = chosenSongId != null
    val isCorrect = chosenSongId == quiz.correctSongId

    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("POP QUIZ", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.secondary)
            Text(quiz.prompt, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            quiz.options.forEach { option ->
                val isWinner = option.id == quiz.correctSongId
                val isSelected = option.id == chosenSongId
                val bg =
                    when {
                        !answered -> Color(0x22FFFFFF)
                        isWinner -> Color(0x451ED760)
                        isSelected -> Color(0x45FF2D78)
                        else -> Color(0x14FFFFFF)
                    }
                val border =
                    when {
                        !answered -> Color(0x38FFFFFF)
                        isWinner -> Color(0xFF1ED760)
                        isSelected -> Color(0xFFFF2D78)
                        else -> Color(0x1EFFFFFF)
                    }
                Surface(onClick = { if (!answered) onChoose(option.id) }, shape = RoundedCornerShape(18.dp), color = bg, border = BorderStroke(1.2.dp, border), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AndroidWrappedArtwork(option.artworkUrl, option.title, palette.accent, Modifier.size(46.dp), 12.dp)
                        Column(Modifier.weight(1f)) {
                            Text(option.title, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(option.subtitle.ifBlank { "Track" }, style = MaterialTheme.typography.bodySmall, color = Color(0xBBFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (answered && isWinner) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF1ED760))
                    }
                }
            }
        }
        if (answered) {
            Surface(
                onClick = onContinue,
                shape = RoundedCornerShape(16.dp),
                color = if (isCorrect) Color(0x361ED760) else Color(0x36FF2D78),
                border = BorderStroke(1.dp, if (isCorrect) Color(0xFF1ED760) else Color(0xFFFF2D78)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (isCorrect) "Nailed it! See your #1 spotlight →" else "Plot twist! Meet your real #1 →", fontWeight = FontWeight.Bold, color = Color.White)
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = Color.White)
                }
            }
        } else {
            Text("Tap a song to lock in your guess", style = MaterialTheme.typography.labelMedium, color = Color(0xAAFFFFFF), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun AndroidTopSongSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    onPlaySong: (String) -> Unit,
) {
    val song = report.topSong ?: return
    val animate = LocalIsActivityStarted.current && !LocalAnimationsDisabled.current
    val discAngle =
        if (animate) {
            val infinite = rememberInfiniteTransition(label = "aVinyl")
            val animatedAngle by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(9_000, easing = LinearEasing)), label = "aVinylA")
            animatedAngle
        } else {
            0f
        }

    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("YOUR #1 SONG", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("You couldn't stop hitting replay.", style = MaterialTheme.typography.titleMedium, color = Color(0xCCFFFFFF))
        }
        Box(Modifier.fillMaxWidth().height(210.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.padding(start = 104.dp).size(176.dp).graphicsLayer { rotationZ = discAngle }) {
                drawCircle(Color(0xFF14151B))
                drawCircle(Color(0x33FFFFFF), radius = size.minDimension * 0.44f, style = Stroke(2f))
                drawCircle(Color(0x28FFFFFF), radius = size.minDimension * 0.34f, style = Stroke(2f))
                drawCircle(palette.accent, radius = size.minDimension * 0.16f)
                drawCircle(Color(0xFF0A0D12), radius = size.minDimension * 0.045f)
            }
            AndroidWrappedArtwork(song.artworkUrl, song.title, palette.accent, Modifier.padding(end = 56.dp).size(190.dp), 24.dp)
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(song.title, fontSize = 30.sp, lineHeight = 33.sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (song.subtitle.isNotBlank()) Text(song.subtitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AndroidMetricTile("PLAYS", "${song.playCount}x", "counted plays", palette.accent, Modifier.weight(1f))
                AndroidMetricTile("TIME", WrappedEngine.formatDurationCompact(song.listeningMs), "listened", palette.secondary, Modifier.weight(1f))
            }
            OutlinedButton(onClick = { onPlaySong(song.id) }, shape = CircleShape, border = BorderStroke(1.2.dp, palette.accent), modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(6.dp))
                Text("Play #1 Song", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AndroidTopSongsListSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    onPlaySong: (String) -> Unit,
    onOpenReceipts: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("YOUR TOP 5 SONGS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Text("The ${report.period.shortBadge} Mixtape", fontSize = 30.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            report.topSongs.take(5).forEachIndexed { idx, song ->
                Surface(
                    onClick = { onPlaySong(song.id) },
                    shape = RoundedCornerShape(16.dp),
                    color = if (idx == 0) palette.accent.copy(alpha = 0.24f) else Color(0x1EFFFFFF),
                    border = BorderStroke(1.dp, if (idx == 0) palette.accent else Color(0x28FFFFFF)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("0${idx + 1}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 18.sp, color = if (idx == 0) palette.secondary else palette.accent)
                        AndroidWrappedArtwork(song.artworkUrl, song.title, palette.accent, Modifier.size(44.dp), 10.dp)
                        Column(Modifier.weight(1f)) {
                            Text(song.title, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.subtitle.ifBlank { "Unknown Artist" }, style = MaterialTheme.typography.bodySmall, color = Color(0xBBFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${song.playCount}x", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black, color = Color.White)
                    }
                }
            }
        }
        Surface(onClick = onOpenReceipts, shape = RoundedCornerShape(14.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, Color(0x36FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Icon(Icons.Rounded.ReceiptLong, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("View full 2026 Listening Receipt", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AndroidArtistCardsSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    val cards = report.artistCards
    if (cards.isEmpty()) return
    val activeCard = cards[selectedIndex.coerceIn(0, cards.lastIndex)]
    val rarityColor = Color(activeCard.rarity.accentHex)

    Column(Modifier.fillMaxSize().padding(vertical = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("2026 ARTIST TRADING CARDS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.6.sp, color = rarityColor)
            Text("Tap a rank to inspect your collectible foil deck", style = MaterialTheme.typography.bodySmall, color = Color(0xC2FFFFFF))
        }
        Surface(
            onClick = { activeCard.artist.targetId?.let(onOpenArtist) },
            shape = RoundedCornerShape(26.dp),
            color = Color(0xE812141E),
            border = BorderStroke(2.4.dp, Brush.linearGradient(listOf(rarityColor, palette.secondary, Color.White, rarityColor))),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = rarityColor.copy(alpha = 0.25f), border = BorderStroke(1.dp, rarityColor)) {
                        Text("#${activeCard.rank} · ${activeCard.rarity.label}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.2.sp, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    Text(activeCard.serialCode, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = Color(0xAAFFFFFF))
                }
                AndroidWrappedArtwork(activeCard.artist.artworkUrl, activeCard.artist.title, rarityColor, Modifier.size(142.dp), 71.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(activeCard.artist.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(activeCard.devotionBadge, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = rarityColor)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AndroidMetricTile("SHARE", "${activeCard.sharePercent}%", "of year", rarityColor, Modifier.weight(1f), compact = true)
                    AndroidMetricTile("TIME", WrappedEngine.formatDurationCompact(activeCard.artist.listeningMs), "listened", palette.secondary, Modifier.weight(1f), compact = true)
                    AndroidMetricTile("PLAYS", "${activeCard.artist.playCount}", "${activeCard.artist.uniqueSongs} songs", palette.accent, Modifier.weight(1f), compact = true)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            cards.forEachIndexed { idx, card ->
                val selected = idx == selectedIndex
                val chipColor = Color(card.rarity.accentHex)
                Surface(
                    onClick = { onSelectIndex(idx) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) chipColor.copy(alpha = 0.30f) else Color(0x1CFFFFFF),
                    border = BorderStroke(1.2.dp, if (selected) chipColor else Color(0x2AFFFFFF)),
                    modifier = Modifier.weight(1f),
                ) {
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
private fun AndroidListeningPlaceSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
) {
    val place = report.listeningPlace
    val maxHourMs = remember(report.hourlyBuckets) { report.hourlyBuckets.maxOfOrNull { it.listeningMs }?.coerceAtLeast(1L) ?: 1L }

    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("2026 LISTENING PLACE", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
            Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.24f), border = BorderStroke(1.dp, palette.accent)) {
                Text(place.regionTag, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp, color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
            }
            Text(place.name, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black, color = Color.White)
            Text(place.description, style = MaterialTheme.typography.bodyMedium, color = Color(0xD5FFFFFF))
        }
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, Color(0x30FFFFFF)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("24-HOUR AUDIO CLOCK", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, color = palette.secondary)
                Canvas(Modifier.fillMaxWidth().height(92.dp)) {
                    val count = report.hourlyBuckets.size.coerceAtLeast(1)
                    val slotW = size.width / count
                    report.hourlyBuckets.forEachIndexed { idx, bucket ->
                        val ratio = (bucket.listeningMs.toFloat() / maxHourMs.toFloat()).coerceIn(0.08f, 1f)
                        val barH = size.height * ratio
                        drawRoundRect(
                            color = if (ratio > 0.72f) palette.accent else palette.secondary.copy(alpha = 0.72f),
                            topLeft = Offset(idx * slotW + 2f, size.height - barH),
                            size = Size((slotW - 4f).coerceAtLeast(2f), barH),
                            cornerRadius = CornerRadius(6f, 6f),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("12 AM", "6 AM", "12 PM", "6 PM", "11 PM").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Color(0x99FFFFFF)) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AndroidMetricTile("PEAK HOUR", place.peakHourLabel, place.peakTimeWindow, palette.accent, Modifier.weight(1f), compact = true)
            AndroidMetricTile("PEAK DAY", place.peakDayLabel, report.peakMonthLabel?.let { "Peak: $it" } ?: "Weekly rhythm", palette.secondary, Modifier.weight(1f), compact = true)
        }
    }
}

@Composable
private fun AndroidYearBookSlide(
    report: WrappedReport,
    palette: AndroidSlidePalette,
) {
    val book = report.yearBook
    Column(Modifier.fillMaxSize().padding(vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("YOUR YEAR AS A BOOK", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp, color = palette.accent)
        Surface(
            shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp),
            color = Color(0xFF1A1422),
            border = BorderStroke(1.5.dp, Color(book.coverPrimaryHex).copy(alpha = 0.75f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.width(20.dp).height(250.dp).background(Brush.verticalGradient(listOf(Color(book.coverPrimaryHex), Color(book.coverAccentHex)))))
                Column(
                    modifier = Modifier.weight(1f).background(Brush.linearGradient(listOf(Color(book.coverPrimaryHex).copy(alpha = 0.34f), Color(0xFF12101A)))).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(book.editionLabel, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = Color(0xDDFFFFFF))
                    Text(book.title, fontFamily = FontFamily.Serif, fontSize = 28.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(book.subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF))
                    Spacer(Modifier.height(4.dp))
                    listOf(book.chapterOne, book.chapterTwo, book.chapterThree).forEach {
                        Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (report.topAlbums.isNotEmpty()) "TOP ALBUMS" else "DISCOVERY DEPTH", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 1.4.sp, color = palette.secondary)
            if (report.topAlbums.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    report.topAlbums.take(4).forEachIndexed { idx, album ->
                        Surface(shape = RoundedCornerShape(16.dp), color = Color(0x1EFFFFFF), border = BorderStroke(1.dp, Color(0x2EFFFFFF)), modifier = Modifier.width(156.dp)) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AndroidWrappedArtwork(album.artworkUrl, album.title, palette.accent, Modifier.size(40.dp), 8.dp)
                                Column(Modifier.weight(1f)) {
                                    Text("#${idx + 1} ${album.title}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(WrappedEngine.formatDurationCompact(album.listeningMs), style = MaterialTheme.typography.labelSmall, color = Color(0xAAFFFFFF))
                                }
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AndroidMetricTile("SONGS", "${report.uniqueSongs}", "unique tracks", palette.accent, Modifier.weight(1f), compact = true)
                    AndroidMetricTile("ARTISTS", "${report.uniqueArtists}", "unique artists", palette.secondary, Modifier.weight(1f), compact = true)
                }
            }
        }
    }
}

@Composable
private fun AndroidPersonalitySummarySlide(
    report: WrappedReport,
    selectedTheme: WrappedStoryTheme,
    onSelectTheme: (WrappedStoryTheme) -> Unit,
) {
    val accent = Color(selectedTheme.accentHex)
    val secondary = Color(selectedTheme.secondaryAccentHex)
    val fg = Color(selectedTheme.onBackgroundHex)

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
                    AndroidWrappedArtwork(report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl, report.topArtist?.title ?: "AT", accent, Modifier.size(64.dp), 16.dp)
                    Column(Modifier.weight(1f)) {
                        Text("${WrappedEngine.formatNumber(report.totalMinutes)} MIN LISTENED", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, color = accent)
                        Text("${report.soundStatus.statusTitle} · ${report.listeningPlace.name}", style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP ARTISTS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = accent)
                        report.topArtists.take(5).forEachIndexed { idx, a ->
                            Text("${idx + 1}. ${a.title}", style = MaterialTheme.typography.bodySmall, fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP SONGS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = secondary)
                        report.topSongs.take(5).forEachIndexed { idx, s ->
                            Text("${idx + 1}. ${s.title}", style = MaterialTheme.typography.bodySmall, fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("STORY CARD THEME", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, color = fg.copy(alpha = 0.72f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WrappedStoryTheme.entries.forEach { theme ->
                    val chosen = theme == selectedTheme
                    Surface(
                        onClick = { onSelectTheme(theme) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (chosen) Color(theme.accentHex).copy(alpha = 0.25f) else Color(0x1CFFFFFF),
                        border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) Color(theme.accentHex) else Color(0x2EFFFFFF)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(20.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryAccentHex)))))
                            Text(theme.label, fontSize = 10.sp, fontWeight = if (chosen) FontWeight.Black else FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidReceiptsOverlay(
    report: WrappedReport,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("SONGS", "ARTISTS", "ALBUMS")
    val lines: List<WrappedReceiptLine> = when (tab) { 0 -> report.receiptSongs; 1 -> report.receiptArtists; else -> report.receiptAlbums }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xC4000000)).clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFFF6F1E5),
            shadowElevation = 24.dp,
            modifier = Modifier.fillMaxWidth(0.92f).heightIn(max = 600.dp).clickable(enabled = false) {},
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("ARCHIVETUNE RECEIPT", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 17.sp, color = Color(0xFF151515))
                        Text("${report.period.displayLabel.uppercase()} · ITEMIZED LOG", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFF5A554A))
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color(0xFF151515)) }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tabs.forEachIndexed { idx, label ->
                        val active = idx == tab
                        Surface(onClick = { tab = idx }, shape = RoundedCornerShape(10.dp), color = if (active) Color(0xFF151515) else Color(0xFFE7DFCE), modifier = Modifier.weight(1f)) {
                            Text(label, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = if (active) Color(0xFFF6F1E5) else Color(0xFF2A2721), textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("------------------------------------", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFF7B7467), maxLines = 1)
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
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
                Text("------------------------------------", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFF7B7467), maxLines = 1)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("TOTAL AUDIBLE TIME", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                    Text("${WrappedEngine.formatNumber(report.totalMinutes)} MIN", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                }
            }
        }
    }
}

@Composable
private fun AndroidPostStoryBottomSheet(
    report: WrappedReport,
    slide: WrappedSlideKind,
    selectedTheme: WrappedStoryTheme,
    selectedArtistIndex: Int,
    onSelectTheme: (WrappedStoryTheme) -> Unit,
    onDismiss: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var rendering by remember { mutableStateOf(true) }
    val instagramReady = remember(context) { AndroidWrappedStoryExporter.isInstagramStoryAvailable(context) }

    LaunchedEffect(report, slide, selectedTheme, selectedArtistIndex) {
        rendering = true
        renderedBitmap =
            AndroidWrappedStoryExporter.renderStoryBitmap(
                context = context,
                report = report,
                slide = slide,
                theme = selectedTheme,
                selectedArtistIndex = selectedArtistIndex,
            )
        rendering = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF12151E),
        contentColor = Color.White,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Post Story", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White)
            Text("1080 × 1920 (9:16) · Styled for Stories", style = MaterialTheme.typography.bodySmall, color = Color(0xAAFFFFFF))

            Box(
                modifier =
                    Modifier
                        .width(170.dp)
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0A0D12))
                        .border(1.2.dp, Color(selectedTheme.accentHex).copy(alpha = 0.65f), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = renderedBitmap
                if (bmp != null && !rendering) {
                    Image(bitmap = bmp.asImageBitmap(), contentDescription = "Story preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    CircularProgressIndicator(color = Color(selectedTheme.accentHex))
                }
            }

            // Theme swatches
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WrappedStoryTheme.entries.forEach { theme ->
                    val active = theme == selectedTheme
                    Surface(
                        onClick = { onSelectTheme(theme) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) Color(theme.accentHex).copy(alpha = 0.28f) else Color(0x1CFFFFFF),
                        border = BorderStroke(if (active) 2.dp else 1.dp, if (active) Color(theme.accentHex) else Color(0x30FFFFFF)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(18.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryAccentHex)))))
                            Text(theme.label, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            val baseFileName = "ArchiveTune_Wrapped_${report.period.shortBadge.replace(" ", "_")}_${slide.name.lowercase()}"

            Button(
                onClick = {
                    val bmp = renderedBitmap ?: return@Button
                    scope.launch {
                        runCatching {
                            AndroidWrappedStoryExporter.postToInstagramStory(context, bmp, selectedTheme, baseFileName)
                        }.onFailure {
                            onToast("Could not open Instagram Stories: ${it.message}")
                        }
                    }
                },
                enabled = !rendering && renderedBitmap != null,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2D78), contentColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.IosShare, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (instagramReady) "Post to Instagram Story" else "Post Story via Apps", fontWeight = FontWeight.Black)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        val bmp = renderedBitmap ?: return@OutlinedButton
                        scope.launch {
                            runCatching {
                                AndroidWrappedStoryExporter.shareStoryImage(context, bmp, baseFileName)
                            }.onFailure { onToast("Share failed: ${it.message}") }
                        }
                    },
                    enabled = !rendering && renderedBitmap != null,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share Image", color = Color.White, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        val bmp = renderedBitmap ?: return@OutlinedButton
                        scope.launch {
                            runCatching {
                                AndroidWrappedStoryExporter.saveStoryToGallery(context, bmp, baseFileName)
                            }.onSuccess { onToast("Saved 9:16 Story to Pictures/ArchiveTune") }
                                .onFailure { onToast("Save failed: ${it.message}") }
                        }
                    },
                    enabled = !rendering && renderedBitmap != null,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save PNG", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            OutlinedButton(
                onClick = { AndroidWrappedStoryExporter.shareRecapText(context, report) },
                shape = CircleShape,
                border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share Text Recap", color = Color(0xDDFFFFFF), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun AndroidMetricTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color(0x20FFFFFF), border = BorderStroke(1.dp, accent.copy(alpha = 0.40f)), modifier = modifier) {
        Column(Modifier.padding(if (compact) 11.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, letterSpacing = 0.8.sp, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = Color(0xB8FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AndroidWrappedArtwork(
    artworkUrl: String?,
    fallbackText: String,
    accent: Color,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier.clip(shape).background(Brush.linearGradient(listOf(accent.copy(alpha = 0.65f), Color(0xFF181A24)))).border(1.2.dp, Color(0x44FFFFFF), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (!artworkUrl.isNullOrBlank()) {
            AsyncImage(model = artworkUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(fallbackText.trim().take(2).uppercase().ifBlank { "AT" }, fontWeight = FontWeight.Black, fontSize = 22.sp, color = Color.White)
        }
    }
}
