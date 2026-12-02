/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.desktop.ui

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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.statistics.wrapped.WrappedArtistCard
import moe.rukamori.archivetune.statistics.wrapped.WrappedEngine
import moe.rukamori.archivetune.statistics.wrapped.WrappedMediaItem
import moe.rukamori.archivetune.statistics.wrapped.WrappedPeriod
import moe.rukamori.archivetune.statistics.wrapped.WrappedReceiptLine
import moe.rukamori.archivetune.statistics.wrapped.WrappedReport
import moe.rukamori.archivetune.statistics.wrapped.WrappedSlideKind
import moe.rukamori.archivetune.statistics.wrapped.WrappedStoryTheme
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

private const val SLIDE_AUTO_ADVANCE_MS = 8_000L

/**
 * Eye-catching animated 2026 topographic launch banner for Statistics & Home.
 */
@Composable
internal fun DesktopWrappedBannerCard(
    periodLabel: String,
    totalMinutes: Long,
    topArtistName: String?,
    onOpenWrapped: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "wrappedBannerMotion")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart),
        label = "wrappedBannerPhase",
    )

    Surface(
        onClick = onOpenWrapped,
        shape = RoundedCornerShape(26.dp),
        color = Color(0xFF0E1119),
        border = BorderStroke(1.2.dp, Color(0x55FF2D78)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp)
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF0B0E16),
                            Color(0xFF1F1030),
                            Color(0xFF102422),
                        ),
                    ),
                ),
        ) {
            Canvas(Modifier.matchParentSize()) {
                val cx = size.width * 0.86f
                val cy = size.height * 0.45f
                for (ring in 1..6) {
                    val baseR = 34f + ring * 28f
                    val path = Path()
                    val steps = 48
                    for (i in 0..steps) {
                        val theta = (i.toFloat() / steps) * 2f * PI.toFloat()
                        val wobble = sin(theta * 3f + phase + ring * 0.5f) * 9f
                        val x = cx + cos(theta) * (baseR + wobble)
                        val y = cy + sin(theta) * (baseR * 0.72f + wobble)
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    drawPath(
                        path = path,
                        color = if (ring % 2 == 0) Color(0x401ED760) else Color(0x45FF2D78),
                        style = Stroke(width = 1.6f),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.linearGradient(listOf(Color(0xFFFF2D78), Color(0xFF7C3AED), Color(0xFF1ED760))),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "ARCHIVETUNE WRAPPED",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.8.sp,
                        color = Color(0xFF1ED760),
                    )
                    Text(
                        text = "Your $periodLabel is ready",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black,
                        color = Color(0xFFFFF8F0),
                    )
                    val subtitle = if (totalMinutes > 0L) {
                        buildString {
                            append("${WrappedEngine.formatNumber(totalMinutes)} min listened")
                            topArtistName?.takeIf(String::isNotBlank)?.let { append(" · Top artist: $it") }
                            append(" · Trading cards, Receipts & Story export")
                        }
                    } else {
                        "Play music to unlock your 2026 story, artist trading cards, listening receipts & more."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xCCFFF8F0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xFFFFF8F0),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Open Wrapped",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Black,
                            color = Color(0xFF0A0D12),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = Color(0xFF0A0D12),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-screen 2026 Spotify Wrapped–style Story surface for ArchiveTune Desktop.
 */
@Composable
internal fun DesktopWrappedSurface(
    report: WrappedReport,
    selectedPeriod: WrappedPeriod,
    onSelectPeriod: (WrappedPeriod) -> Unit,
    onPlaySong: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onClose: () -> Unit,
    isSoundtrackPlaying: Boolean = false,
    onToggleSoundtrack: () -> Unit = {},
    beatPulse: () -> Float = { 0f },
    modifier: Modifier = Modifier,
) {
    val slides = report.slides.ifEmpty { listOf(WrappedSlideKind.INTRO) }
    var slideIndex by remember(selectedPeriod) { mutableIntStateOf(0) }
    var slideDirection by remember { mutableIntStateOf(1) }
    var isManuallyPaused by remember { mutableStateOf(false) }
    var isHolding by remember { mutableStateOf(false) }
    var slideProgress by remember { mutableFloatStateOf(0f) }
    var selectedTheme by remember { mutableStateOf(WrappedStoryTheme.TOPOGRAPHIC_2026) }
    var selectedArtistCardIndex by remember(selectedPeriod) { mutableIntStateOf(0) }
    var quizChoiceId by remember(selectedPeriod) { mutableStateOf<String?>(null) }
    var showReceiptsModal by remember { mutableStateOf(false) }
    var showPostStoryModal by remember { mutableStateOf(false) }
    var periodMenuOpen by remember { mutableStateOf(false) }

    val safeIndex = slideIndex.coerceIn(0, slides.lastIndex)
    val currentSlide = slides[safeIndex]
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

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

    // Story auto-advance timer (pauses on Quiz until answered, on modals, on last slide, or when held/paused)
    val quizBlocking = currentSlide == WrappedSlideKind.TOP_SONG_QUIZ && quizChoiceId == null
    val timerPaused = isManuallyPaused || isHolding || showReceiptsModal || showPostStoryModal || quizBlocking || !report.hasData || safeIndex == slides.lastIndex
    LaunchedEffect(safeIndex, timerPaused, selectedPeriod) {
        if (safeIndex == slides.lastIndex) {
            slideProgress = 1f
            return@LaunchedEffect
        }
        val tickMs = 40L
        val step = tickMs.toFloat() / SLIDE_AUTO_ADVANCE_MS.toFloat()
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

    // Dynamic palette per slide (Summary slide uses the user's picked Story theme!)
    val activePalette = remember(currentSlide, selectedTheme) {
        slidePalette(currentSlide, selectedTheme)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF07090E))
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.Escape -> {
                        when {
                            showPostStoryModal -> showPostStoryModal = false
                            showReceiptsModal -> showReceiptsModal = false
                            else -> onClose()
                        }
                        true
                    }
                    Key.DirectionRight -> {
                        if (!showPostStoryModal && !showReceiptsModal) goNext()
                        true
                    }
                    Key.DirectionLeft -> {
                        if (!showPostStoryModal && !showReceiptsModal) goPrev()
                        true
                    }
                    Key.Spacebar -> {
                        if (!showPostStoryModal && !showReceiptsModal) isManuallyPaused = !isManuallyPaused
                        true
                    }
                    else -> false
                }
            },
    ) {
        // Full-bleed ambient 2026 Topographic Audio-Reactive backdrop
        TopographicWrappedBackdrop(
            palette = activePalette,
            beatPulse = beatPulse,
            modifier = Modifier.fillMaxSize(),
        )

        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            val wideDesktop = maxWidth >= 820.dp
            val stageWidth = (maxHeight * 0.57f).coerceIn(390.dp, 540.dp).coerceAtMost(maxWidth - if (wideDesktop) 144.dp else 16.dp)

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (wideDesktop) {
                    FilledIconButton(
                        onClick = ::goPrev,
                        enabled = safeIndex > 0,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color(0x33FFFFFF),
                            contentColor = Color.White,
                            disabledContainerColor = Color(0x14FFFFFF),
                            disabledContentColor = Color(0x55FFFFFF),
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Previous slide")
                    }
                    Spacer(Modifier.width(24.dp))
                }

                // 9:16 Editorial Story Frame
                Surface(
                    shape = RoundedCornerShape(32.dp),
                    color = Color(0xFF0A0D13),
                    border = BorderStroke(1.2.dp, activePalette.accent.copy(alpha = 0.42f)),
                    shadowElevation = 24.dp,
                    modifier = Modifier
                        .width(stageWidth)
                        .fillMaxHeight(),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        // Slide-scoped Topographic Canvas inside the card
                        TopographicWrappedBackdrop(
                            palette = activePalette,
                            beatPulse = beatPulse,
                            dense = true,
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Tap left/right & hold-to-pause gesture layer underneath interactive buttons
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
                                        onTap = { offset ->
                                            if (offset.x < size.width * 0.30f) goPrev() else goNext()
                                        },
                                    )
                                },
                        )

                        Column(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
                        ) {
                            // 1. Segmented Story Progress Bar
                            WrappedStoryProgressBars(
                                count = slides.size,
                                currentIndex = safeIndex,
                                currentProgress = slideProgress,
                                accentColor = activePalette.accent,
                            )

                            Spacer(Modifier.height(12.dp))

                            // 2. Story Header Bar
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
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = report.period.displayLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                            )
                                            Icon(
                                                Icons.Rounded.KeyboardArrowDown,
                                                contentDescription = "Choose period",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = periodMenuOpen,
                                        onDismissRequest = { periodMenuOpen = false },
                                    ) {
                                        report.availablePeriods.forEach { period ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = period.displayLabel,
                                                        fontWeight = if (period == selectedPeriod) FontWeight.Bold else FontWeight.Normal,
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

                                if (report.topSong != null) {
                                    IconButton(
                                        onClick = onToggleSoundtrack,
                                        modifier = Modifier.size(34.dp).clip(CircleShape).background(Color(0x26FFFFFF)),
                                    ) {
                                        Icon(
                                            imageVector = if (isSoundtrackPlaying) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                                            contentDescription = "Toggle Wrapped soundtrack",
                                            tint = if (isSoundtrackPlaying) activePalette.accent else Color.White,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = { isManuallyPaused = !isManuallyPaused },
                                    modifier = Modifier.size(34.dp).clip(CircleShape).background(Color(0x26FFFFFF)),
                                ) {
                                    Icon(
                                        imageVector = if (isManuallyPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = if (isManuallyPaused) "Resume story" else "Pause story",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                IconButton(
                                    onClick = onClose,
                                    modifier = Modifier.size(34.dp).clip(CircleShape).background(Color(0x26FFFFFF)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Close Wrapped",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            // 3. Animated Slide Content
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            ) {
                                AnimatedContent(
                                    targetState = currentSlide,
                                    transitionSpec = {
                                        val dir = slideDirection
                                        (slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { it / 3 * dir } +
                                            fadeIn(tween(260))) togetherWith
                                            (slideOutHorizontally(tween(260)) { -it / 4 * dir } + fadeOut(tween(180)))
                                    },
                                    label = "wrappedSlideContent",
                                ) { slide ->
                                    if (!report.hasData) {
                                        EmptyWrappedSlide(report.period, activePalette, onClose)
                                    } else {
                                        when (slide) {
                                            WrappedSlideKind.INTRO -> IntroWrappedSlide(report, activePalette, onBegin = ::goNext)
                                            WrappedSlideKind.INTRO_TRACK -> IntroTrackWrappedSlide(report, activePalette, onPlaySong)
                                            WrappedSlideKind.MINUTES_AND_STREAK -> MinutesAndStreakSlide(report, activePalette)
                                            WrappedSlideKind.SOUND_STATUS -> SoundStatusSlide(report, activePalette)
                                            WrappedSlideKind.TOP_SONG_QUIZ -> TopSongQuizSlide(
                                                report = report,
                                                palette = activePalette,
                                                chosenSongId = quizChoiceId,
                                                onChoose = { quizChoiceId = it },
                                                onContinue = ::goNext,
                                            )
                                            WrappedSlideKind.TOP_SONG_SPOTLIGHT -> TopSongSpotlightSlide(report, activePalette, onPlaySong)
                                            WrappedSlideKind.TOP_SONGS_LIST -> TopSongsMixtapeSlide(
                                                report = report,
                                                palette = activePalette,
                                                onPlaySong = onPlaySong,
                                                onOpenReceipts = { showReceiptsModal = true },
                                            )
                                            WrappedSlideKind.ARTIST_TRADING_CARDS -> ArtistTradingCardsSlide(
                                                report = report,
                                                palette = activePalette,
                                                selectedIndex = selectedArtistCardIndex,
                                                onSelectIndex = { selectedArtistCardIndex = it },
                                                onOpenArtist = onOpenArtist,
                                            )
                                            WrappedSlideKind.LISTENING_PLACE -> ListeningPlaceSlide(report, activePalette)
                                            WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS -> YearAsBookSlide(report, activePalette)
                                            WrappedSlideKind.PERSONALITY_AND_SUMMARY -> PersonalitySummaryPosterSlide(
                                                report = report,
                                                selectedTheme = selectedTheme,
                                                onSelectTheme = { selectedTheme = it },
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            // 4. Bottom Action Bar — Post Story CTA + 2026 Listening Receipts button
                            if (report.hasData) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Button(
                                        onClick = { showPostStoryModal = true },
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color.White,
                                            contentColor = Color(0xFF0A0D12),
                                        ),
                                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.IosShare, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Post Story",
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = 0.3.sp,
                                        )
                                    }

                                    // Iconic 2026 Wrapped bottom-right Listening Receipts icon button
                                    Surface(
                                        onClick = { showReceiptsModal = true },
                                        shape = CircleShape,
                                        color = Color(0x2BFFFFFF),
                                        border = BorderStroke(1.dp, Color(0x45FFFFFF)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.ReceiptLong,
                                                contentDescription = "Listening Receipts",
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "Receipt",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (wideDesktop) {
                    Spacer(Modifier.width(24.dp))
                    FilledIconButton(
                        onClick = ::goNext,
                        enabled = safeIndex < slides.lastIndex,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color(0x33FFFFFF),
                            contentColor = Color.White,
                            disabledContainerColor = Color(0x14FFFFFF),
                            disabledContentColor = Color(0x55FFFFFF),
                        ),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Next slide")
                    }
                }
            }
        }

        // 2026 Listening Receipts Thermal Paper Modal
        AnimatedVisibility(
            visible = showReceiptsModal,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.94f),
            exit = fadeOut(tween(150)),
        ) {
            ListeningReceiptsModal(
                report = report,
                onDismiss = { showReceiptsModal = false },
            )
        }

        // Post Story 9:16 Studio Export Modal
        AnimatedVisibility(
            visible = showPostStoryModal,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.94f),
            exit = fadeOut(tween(150)),
        ) {
            PostStoryStudioModal(
                report = report,
                slide = currentSlide,
                selectedTheme = selectedTheme,
                selectedArtistIndex = selectedArtistCardIndex,
                onSelectTheme = { selectedTheme = it },
                onDismiss = { showPostStoryModal = false },
            )
        }
    }
}

private data class SlidePalette(
    val bgTop: Color,
    val bgBottom: Color,
    val accent: Color,
    val secondary: Color,
    val contour: Color,
)

private fun slidePalette(slide: WrappedSlideKind, theme: WrappedStoryTheme): SlidePalette = when (slide) {
    WrappedSlideKind.INTRO -> SlidePalette(Color(0xFF0A0D14), Color(0xFF1E102C), Color(0xFFFF2D78), Color(0xFF1ED760), Color(0xFF34D399))
    WrappedSlideKind.INTRO_TRACK -> SlidePalette(Color(0xFF10131C), Color(0xFF1F1635), Color(0xFF38BDF8), Color(0xFFF59E0B), Color(0xFF60A5FA))
    WrappedSlideKind.MINUTES_AND_STREAK -> SlidePalette(Color(0xFF0B140E), Color(0xFF102A1B), Color(0xFF1ED760), Color(0xFFD9FF3F), Color(0xFF4ADE80))
    WrappedSlideKind.SOUND_STATUS -> SlidePalette(Color(0xFF180B18), Color(0xFF2E1027), Color(0xFFFF2D78), Color(0xFFFF8A3D), Color(0xFFF472B6))
    WrappedSlideKind.TOP_SONG_QUIZ -> SlidePalette(Color(0xFF120E24), Color(0xFF26174A), Color(0xFFC084FC), Color(0xFF38BDF8), Color(0xFFA78BFA))
    WrappedSlideKind.TOP_SONG_SPOTLIGHT -> SlidePalette(Color(0xFF1B100A), Color(0xFF35170D), Color(0xFFFF8A3D), Color(0xFFFDE047), Color(0xFFFB923C))
    WrappedSlideKind.TOP_SONGS_LIST -> SlidePalette(Color(0xFF0A111D), Color(0xFF122645), Color(0xFF38BDF8), Color(0xFF1ED760), Color(0xFF60A5FA))
    WrappedSlideKind.ARTIST_TRADING_CARDS -> SlidePalette(Color(0xFF0B0B12), Color(0xFF1C142B), Color(0xFFF59E0B), Color(0xFFFF2D78), Color(0xFFEAB308))
    WrappedSlideKind.LISTENING_PLACE -> SlidePalette(Color(0xFF08141E), Color(0xFF161334), Color(0xFF22D3EE), Color(0xFFA855F7), Color(0xFF2DD4BF))
    WrappedSlideKind.YEAR_AS_BOOK_AND_ALBUMS -> SlidePalette(Color(0xFF17110C), Color(0xFF2C1B12), Color(0xFFF59E0B), Color(0xFFFB7185), Color(0xFFD97706))
    WrappedSlideKind.PERSONALITY_AND_SUMMARY -> SlidePalette(
        bgTop = Color(theme.backgroundStartHex),
        bgBottom = Color(theme.backgroundEndHex),
        accent = Color(theme.accentHex),
        secondary = Color(theme.secondaryAccentHex),
        contour = Color(theme.contourHex),
    )
}

@Composable
private fun TopographicWrappedBackdrop(
    palette: SlidePalette,
    beatPulse: () -> Float,
    dense: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "topoMotion")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart),
        label = "topoPhase",
    )

    Canvas(modifier) {
        val pulse = beatPulse().coerceIn(0f, 1f)
        drawRect(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))

        // Radial audio-reactive ambient glows
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.accent.copy(alpha = 0.24f + pulse * 0.14f), Color.Transparent),
                center = Offset(size.width * 0.85f, size.height * 0.18f),
                radius = size.minDimension * (0.65f + pulse * 0.12f),
            ),
            radius = size.minDimension * 0.8f,
            center = Offset(size.width * 0.85f, size.height * 0.18f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.secondary.copy(alpha = 0.20f + pulse * 0.12f), Color.Transparent),
                center = Offset(size.width * 0.16f, size.height * 0.84f),
                radius = size.minDimension * (0.68f + pulse * 0.10f),
            ),
            radius = size.minDimension * 0.85f,
            center = Offset(size.width * 0.16f, size.height * 0.84f),
        )

        // 2026 Topographic elevation contour rings
        val ringCount = if (dense) 8 else 6
        val cx1 = size.width * 0.84f
        val cy1 = size.height * 0.20f
        val baseStep = size.minDimension * (if (dense) 0.085f else 0.11f)
        for (ring in 1..ringCount) {
            val radius = baseStep * (ring + 0.6f) * (1f + pulse * 0.045f)
            val path = Path()
            val steps = 56
            for (s in 0..steps) {
                val theta = (s.toFloat() / steps) * 2f * PI.toFloat()
                val wobble = sin(theta * 3f + phase + ring * 0.55f) * (12f + pulse * 8f) +
                    cos(theta * 5f - phase * 0.7f + ring) * 6f
                val x = cx1 + cos(theta) * (radius + wobble)
                val y = cy1 + sin(theta) * (radius * 0.78f + wobble)
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(
                path = path,
                color = (if (ring % 2 == 0) palette.contour else palette.accent).copy(
                    alpha = ((0.22f - ring * 0.018f).coerceAtLeast(0.05f) + pulse * 0.06f).coerceAtMost(0.4f),
                ),
                style = Stroke(width = if (dense) 1.5f else 1.2f),
            )
        }

        val cx2 = size.width * 0.12f
        val cy2 = size.height * 0.86f
        for (ring in 1..(ringCount - 2)) {
            val radius = baseStep * (ring + 0.8f)
            val path = Path()
            val steps = 48
            for (s in 0..steps) {
                val theta = (s.toFloat() / steps) * 2f * PI.toFloat()
                val wobble = cos(theta * 4f - phase + ring * 0.4f) * (10f + pulse * 6f)
                val x = cx2 + cos(theta) * (radius * 1.1f + wobble)
                val y = cy2 + sin(theta) * (radius * 0.76f + wobble)
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(
                path = path,
                color = palette.secondary.copy(alpha = (0.18f - ring * 0.02f).coerceAtLeast(0.04f)),
                style = Stroke(width = 1.3f),
            )
        }
    }
}

@Composable
private fun WrappedStoryProgressBars(
    count: Int,
    currentIndex: Int,
    currentProgress: Float,
    accentColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (i in 0 until count) {
            val fill = when {
                i < currentIndex -> 1f
                i == currentIndex -> currentProgress.coerceIn(0f, 1f)
                else -> 0f
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.5.dp)
                    .clip(CircleShape)
                    .background(Color(0x38FFFFFF)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fill)
                        .clip(CircleShape)
                        .background(if (i == currentIndex) accentColor else Color.White),
                )
            }
        }
    }
}

@Composable
private fun EmptyWrappedSlide(
    period: WrappedPeriod,
    palette: SlidePalette,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "No ${period.displayLabel} data yet",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Black,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Listen to music in ArchiveTune and your audible playback will unlock your full Wrapped story, trading cards, and receipts.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xCCFFFFFF),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onClose,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color(0xFF0A0D12)),
        ) {
            Text("Back to music", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun IntroWrappedSlide(
    report: WrappedReport,
    palette: SlidePalette,
    onBegin: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "introSpin")
    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing)),
        label = "introAngle",
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(
            shape = CircleShape,
            color = palette.accent.copy(alpha = 0.22f),
            border = BorderStroke(1.dp, palette.accent),
        ) {
            Text(
                text = "2026 TOPOGRAPHIC EDITION",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.6.sp,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(116.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = spin }) {
                    drawCircle(
                        brush = Brush.sweepGradient(listOf(palette.accent, palette.secondary, Color(0xFF7C3AED), palette.accent)),
                        style = Stroke(width = 7f),
                    )
                    drawCircle(
                        color = Color(0x33FFFFFF),
                        radius = size.minDimension * 0.34f,
                        style = Stroke(width = 2.5f),
                    )
                }
                Text(
                    text = report.period.shortBadge.take(4),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                )
            }

            Text(
                text = "Your ${report.period.shortBadge}\nWrapped.",
                fontSize = 46.sp,
                lineHeight = 48.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1.2).sp,
                color = Color.White,
            )
            Text(
                text = "Every midnight loop, peak day, obsession track, and collectible artist card — mapped out from your real audible listening time.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xD8FFF8F0),
            )
        }

        Surface(
            onClick = onBegin,
            shape = RoundedCornerShape(18.dp),
            color = Color(0x1EFFFFFF),
            border = BorderStroke(1.dp, Color(0x36FFFFFF)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Tap anywhere or press →", fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "${report.slides.size} story chapters ready",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.secondary,
                    )
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = palette.accent)
            }
        }
    }
}

@Composable
private fun IntroTrackWrappedSlide(
    report: WrappedReport,
    palette: SlidePalette,
    onPlaySong: (String) -> Unit,
) {
    val intro = report.introTrack ?: return
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "INTRO TRACK",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.accent,
            )
            Text(
                text = "Where your ${report.period.shortBadge} began.",
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
            Text(
                text = "First recorded on ${intro.playedDateLabel}",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xC8FFFFFF),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            WrappedArtworkBox(
                artworkUrl = intro.track.artworkUrl,
                fallbackText = intro.track.title,
                accent = palette.accent,
                modifier = Modifier.size(210.dp),
                cornerRadius = 28.dp,
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = intro.track.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (intro.track.subtitle.isNotBlank()) {
                    Text(
                        text = intro.track.subtitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        OutlinedButton(
            onClick = { onPlaySong(intro.track.id) },
            shape = CircleShape,
            border = BorderStroke(1.2.dp, palette.accent),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(6.dp))
            Text("Replay your opening track", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MinutesAndStreakSlide(
    report: WrappedReport,
    palette: SlidePalette,
) {
    var started by remember(report.period) { mutableStateOf(false) }
    LaunchedEffect(report.period) { started = true }
    val animatedMinutes by animateFloatAsState(
        targetValue = if (started) report.totalMinutes.toFloat() else 0f,
        animationSpec = tween(1_150, easing = FastOutSlowInEasing),
        label = "minutesCountUp",
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "MINUTES LISTENED",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.accent,
            )
            Text(
                text = WrappedEngine.formatNumber(animatedMinutes.roundToLong()),
                fontSize = 62.sp,
                lineHeight = 64.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-2).sp,
                color = Color.White,
            )
            Text(
                text = "minutes of pure audible sound",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.secondary,
            )
        }

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0x22FFFFFF),
            border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = report.comparison.headline,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                )
                Text(
                    text = report.comparison.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xD5FFFFFF),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WrappedMetricTile(
                label = "LONGEST STREAK",
                value = "${report.longestStreakDays} days",
                sub = "${report.activeDays} active days",
                accent = palette.accent,
                modifier = Modifier.weight(1f),
            )
            WrappedMetricTile(
                label = "PEAK DAY",
                value = report.peakDay?.dateLabel ?: "—",
                sub = report.peakDay?.let { "${it.minutes} min" } ?: "—",
                accent = palette.secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SoundStatusSlide(
    report: WrappedReport,
    palette: SlidePalette,
) {
    val status = report.soundStatus
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "2026 SOUND STATUS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.secondary,
            )
            Surface(
                shape = CircleShape,
                color = palette.accent.copy(alpha = 0.28f),
                border = BorderStroke(1.dp, palette.accent),
            ) {
                Text(
                    text = status.badgeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.4.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            Text(
                text = status.statusTitle,
                fontSize = 42.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1).sp,
                color = Color.White,
            )
            Text(
                text = status.tagline,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
            )
            Text(
                text = status.description,
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xDCFFFFFF),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WrappedMetricTile(
                label = "TOP ARTIST LOYALTY",
                value = "${status.loyaltyPercent}%",
                sub = "of total time",
                accent = palette.accent,
                modifier = Modifier.weight(1f),
            )
            WrappedMetricTile(
                label = "REPLAY FACTOR",
                value = "${"%.1f".format(status.replayRate)}x",
                sub = "plays per track",
                accent = palette.secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TopSongQuizSlide(
    report: WrappedReport,
    palette: SlidePalette,
    chosenSongId: String?,
    onChoose: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val quiz = report.topSongQuiz ?: return
    val answered = chosenSongId != null
    val isCorrect = chosenSongId == quiz.correctSongId

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "POP QUIZ",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.secondary,
            )
            Text(
                text = quiz.prompt,
                fontSize = 26.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            quiz.options.forEach { option ->
                val isWinner = option.id == quiz.correctSongId
                val isSelected = option.id == chosenSongId
                val bg = when {
                    !answered -> Color(0x22FFFFFF)
                    isWinner -> Color(0x451ED760)
                    isSelected -> Color(0x45FF2D78)
                    else -> Color(0x14FFFFFF)
                }
                val border = when {
                    !answered -> Color(0x38FFFFFF)
                    isWinner -> Color(0xFF1ED760)
                    isSelected -> Color(0xFFFF2D78)
                    else -> Color(0x1EFFFFFF)
                }
                Surface(
                    onClick = { if (!answered) onChoose(option.id) },
                    shape = RoundedCornerShape(18.dp),
                    color = bg,
                    border = BorderStroke(1.2.dp, border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WrappedArtworkBox(
                            artworkUrl = option.artworkUrl,
                            fallbackText = option.title,
                            accent = palette.accent,
                            modifier = Modifier.size(46.dp),
                            cornerRadius = 12.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = option.title,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = option.subtitle.ifBlank { "Track" },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xBBFFFFFF),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (answered && isWinner) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF1ED760))
                        }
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
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isCorrect) "Nailed it! See your #1 spotlight →" else "Plot twist! Meet your real #1 →",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = Color.White)
                }
            }
        } else {
            Text(
                text = "Pick a song to lock in your guess",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xAAFFFFFF),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun TopSongSpotlightSlide(
    report: WrappedReport,
    palette: SlidePalette,
    onPlaySong: (String) -> Unit,
) {
    val song = report.topSong ?: return
    val infinite = rememberInfiniteTransition(label = "vinylSpin")
    val discAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing)),
        label = "vinylAngle",
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "YOUR #1 SONG",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.accent,
            )
            Text(
                text = "You couldn't stop hitting replay.",
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xCCFFFFFF),
            )
        }

        // Album sleeve + spinning vinyl disc peeking out
        Box(
            modifier = Modifier.fillMaxWidth().height(210.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .padding(start = 104.dp)
                    .size(176.dp)
                    .graphicsLayer { rotationZ = discAngle },
            ) {
                drawCircle(Color(0xFF14151B))
                drawCircle(Color(0x33FFFFFF), radius = size.minDimension * 0.44f, style = Stroke(2f))
                drawCircle(Color(0x28FFFFFF), radius = size.minDimension * 0.34f, style = Stroke(2f))
                drawCircle(palette.accent, radius = size.minDimension * 0.16f)
                drawCircle(Color(0xFF0A0D12), radius = size.minDimension * 0.045f)
            }
            WrappedArtworkBox(
                artworkUrl = song.artworkUrl,
                fallbackText = song.title,
                accent = palette.accent,
                modifier = Modifier.padding(end = 56.dp).size(190.dp),
                cornerRadius = 24.dp,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = song.title,
                    fontSize = 30.sp,
                    lineHeight = 33.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (song.subtitle.isNotBlank()) {
                    Text(
                        text = song.subtitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                WrappedMetricTile("PLAYS", "${song.playCount}x", "counted plays", palette.accent, Modifier.weight(1f))
                WrappedMetricTile("TIME", WrappedEngine.formatDurationCompact(song.listeningMs), "listened", palette.secondary, Modifier.weight(1f))
            }

            OutlinedButton(
                onClick = { onPlaySong(song.id) },
                shape = CircleShape,
                border = BorderStroke(1.2.dp, palette.accent),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(6.dp))
                Text("Play #1 Song", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TopSongsMixtapeSlide(
    report: WrappedReport,
    palette: SlidePalette,
    onPlaySong: (String) -> Unit,
    onOpenReceipts: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "YOUR TOP 5 SONGS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.accent,
            )
            Text(
                text = "The ${report.period.shortBadge} Mixtape",
                fontSize = 30.sp,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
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
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "0${idx + 1}",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                            fontSize = 18.sp,
                            color = if (idx == 0) palette.secondary else palette.accent,
                        )
                        WrappedArtworkBox(
                            artworkUrl = song.artworkUrl,
                            fallbackText = song.title,
                            accent = palette.accent,
                            modifier = Modifier.size(44.dp),
                            cornerRadius = 10.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.subtitle.ifBlank { "Unknown Artist" },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xBBFFFFFF),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "${song.playCount}x",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                        )
                    }
                }
            }
        }

        Surface(
            onClick = onOpenReceipts,
            shape = RoundedCornerShape(14.dp),
            color = Color(0x20FFFFFF),
            border = BorderStroke(1.dp, Color(0x36FFFFFF)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.ReceiptLong, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("View full 2026 Listening Receipt", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ArtistTradingCardsSlide(
    report: WrappedReport,
    palette: SlidePalette,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    val cards = report.artistCards
    if (cards.isEmpty()) return
    val activeCard = cards[selectedIndex.coerceIn(0, cards.lastIndex)]
    val rarityColor = Color(activeCard.rarity.accentHex)

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "2026 ARTIST TRADING CARDS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.6.sp,
                color = rarityColor,
            )
            Text(
                text = "Tap a rank to inspect your foil deck",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xC2FFFFFF),
            )
        }

        // Collectible Foil Trading Card
        Surface(
            onClick = { activeCard.artist.targetId?.let(onOpenArtist) },
            shape = RoundedCornerShape(26.dp),
            color = Color(0xE812141E),
            border = BorderStroke(
                width = 2.4.dp,
                brush = Brush.linearGradient(listOf(rarityColor, palette.secondary, Color.White, rarityColor)),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = rarityColor.copy(alpha = 0.25f),
                        border = BorderStroke(1.dp, rarityColor),
                    ) {
                        Text(
                            text = "#${activeCard.rank} · ${activeCard.rarity.label}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.2.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        text = activeCard.serialCode,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xAAFFFFFF),
                    )
                }

                WrappedArtworkBox(
                    artworkUrl = activeCard.artist.artworkUrl,
                    fallbackText = activeCard.artist.title,
                    accent = rarityColor,
                    modifier = Modifier.size(142.dp),
                    cornerRadius = 71.dp,
                )

                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = activeCard.artist.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeCard.devotionBadge,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = rarityColor,
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WrappedMetricTile("SHARE", "${activeCard.sharePercent}%", "of year", rarityColor, Modifier.weight(1f), compact = true)
                    WrappedMetricTile("TIME", WrappedEngine.formatDurationCompact(activeCard.artist.listeningMs), "listened", palette.secondary, Modifier.weight(1f), compact = true)
                    WrappedMetricTile("PLAYS", "${activeCard.artist.playCount}", "${activeCard.artist.uniqueSongs} songs", palette.accent, Modifier.weight(1f), compact = true)
                }
            }
        }

        // Deck selector strip (#1 .. #5)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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
                    Column(
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "#${card.rank}",
                            fontWeight = FontWeight.Black,
                            fontSize = 13.sp,
                            color = if (selected) Color.White else chipColor,
                        )
                        Text(
                            text = card.artist.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xCCFFFFFF),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningPlaceSlide(
    report: WrappedReport,
    palette: SlidePalette,
) {
    val place = report.listeningPlace
    val maxHourMs = remember(report.hourlyBuckets) {
        report.hourlyBuckets.maxOfOrNull { it.listeningMs }?.coerceAtLeast(1L) ?: 1L
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "2026 LISTENING PLACE",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
                color = palette.accent,
            )
            Surface(
                shape = CircleShape,
                color = palette.accent.copy(alpha = 0.24f),
                border = BorderStroke(1.dp, palette.accent),
            ) {
                Text(
                    text = place.regionTag,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.3.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
            Text(
                text = place.name,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Black,
                color = Color.White,
            )
            Text(
                text = place.description,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xD5FFFFFF),
            )
        }

        // 24-hour audio clock waveform
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0x20FFFFFF),
            border = BorderStroke(1.dp, Color(0x30FFFFFF)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "24-HOUR AUDIO CLOCK",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    color = palette.secondary,
                )
                Canvas(Modifier.fillMaxWidth().height(92.dp)) {
                    val barCount = report.hourlyBuckets.size.coerceAtLeast(1)
                    val slotW = size.width / barCount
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
                    listOf("12 AM", "6 AM", "12 PM", "6 PM", "11 PM").forEach { lbl ->
                        Text(lbl, style = MaterialTheme.typography.labelSmall, color = Color(0x99FFFFFF))
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WrappedMetricTile("PEAK HOUR", place.peakHourLabel, place.peakTimeWindow, palette.accent, Modifier.weight(1f), compact = true)
            WrappedMetricTile("PEAK DAY", place.peakDayLabel, report.peakMonthLabel?.let { "Peak: $it" } ?: "Weekly rhythm", palette.secondary, Modifier.weight(1f), compact = true)
        }
    }
}

@Composable
private fun YearAsBookSlide(
    report: WrappedReport,
    palette: SlidePalette,
) {
    val book = report.yearBook
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "YOUR YEAR AS A BOOK",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.8.sp,
            color = palette.accent,
        )

        // Hardcover Book Graphic
        Surface(
            shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp),
            color = Color(0xFF1A1422),
            border = BorderStroke(1.5.dp, Color(book.coverPrimaryHex).copy(alpha = 0.75f)),
            shadowElevation = 14.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxWidth()) {
                // Spine
                Box(
                    modifier = Modifier
                        .width(20.dp)
                        .height(250.dp)
                        .background(
                            Brush.verticalGradient(listOf(Color(book.coverPrimaryHex), Color(book.coverAccentHex))),
                        ),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    Color(book.coverPrimaryHex).copy(alpha = 0.34f),
                                    Color(0xFF12101A),
                                ),
                            ),
                        )
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = book.editionLabel,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xDDFFFFFF),
                    )
                    Text(
                        text = book.title,
                        fontFamily = FontFamily.Serif,
                        fontSize = 28.sp,
                        lineHeight = 31.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = book.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xCCFFFFFF),
                    )
                    Spacer(Modifier.height(4.dp))
                    listOf(book.chapterOne, book.chapterTwo, book.chapterThree).forEach { chapter ->
                        Text(
                            text = chapter,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Top Albums strip
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (report.topAlbums.isNotEmpty()) "TOP ALBUMS" else "DISCOVERY DEPTH",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.4.sp,
                color = palette.secondary,
            )
            if (report.topAlbums.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    report.topAlbums.take(4).forEachIndexed { idx, album ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0x1EFFFFFF),
                            border = BorderStroke(1.dp, Color(0x2EFFFFFF)),
                            modifier = Modifier.width(156.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WrappedArtworkBox(album.artworkUrl, album.title, palette.accent, Modifier.size(40.dp), 8.dp)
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
                    WrappedMetricTile("SONGS", "${report.uniqueSongs}", "unique tracks", palette.accent, Modifier.weight(1f), compact = true)
                    WrappedMetricTile("ARTISTS", "${report.uniqueArtists}", "unique artists", palette.secondary, Modifier.weight(1f), compact = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonalitySummaryPosterSlide(
    report: WrappedReport,
    selectedTheme: WrappedStoryTheme,
    onSelectTheme: (WrappedStoryTheme) -> Unit,
) {
    val accent = Color(selectedTheme.accentHex)
    val secondary = Color(selectedTheme.secondaryAccentHex)
    val fg = Color(selectedTheme.onBackgroundHex)

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Personality header badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "LISTENING PERSONALITY",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp,
                    color = accent,
                )
                Text(
                    text = report.personality.title,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Black,
                    color = fg,
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.25f),
                border = BorderStroke(1.2.dp, accent),
            ) {
                Text(
                    text = report.personality.code,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                    fontSize = 15.sp,
                    color = fg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            report.personality.traits.forEach { trait ->
                Surface(
                    shape = CircleShape,
                    color = Color(0x20FFFFFF),
                    border = BorderStroke(1.dp, Color(0x32FFFFFF)),
                ) {
                    Text(
                        text = trait,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = fg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Iconic All-in-One Wrapped Summary Card
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xC00B0E15),
            border = BorderStroke(1.2.dp, accent.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WrappedArtworkBox(
                        artworkUrl = report.topArtist?.artworkUrl ?: report.topSong?.artworkUrl,
                        fallbackText = report.topArtist?.title ?: "AT",
                        accent = accent,
                        modifier = Modifier.size(64.dp),
                        cornerRadius = 16.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "${WrappedEngine.formatNumber(report.totalMinutes)} MIN LISTENED",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Black,
                            color = accent,
                        )
                        Text(
                            text = "${report.soundStatus.statusTitle} · ${report.listeningPlace.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = fg.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP ARTISTS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = accent)
                        report.topArtists.take(5).forEachIndexed { idx, a ->
                            Text(
                                text = "${idx + 1}. ${a.title}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal,
                                color = fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("TOP SONGS", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = secondary)
                        report.topSongs.take(5).forEachIndexed { idx, s ->
                            Text(
                                text = "${idx + 1}. ${s.title}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal,
                                color = fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // 5 Selectable Story Theme Swatches
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "STORY CARD THEME",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                color = fg.copy(alpha = 0.72f),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WrappedStoryTheme.entries.forEach { theme ->
                    val chosen = theme == selectedTheme
                    Surface(
                        onClick = { onSelectTheme(theme) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (chosen) Color(theme.accentHex).copy(alpha = 0.25f) else Color(0x1CFFFFFF),
                        border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) Color(theme.accentHex) else Color(0x2EFFFFFF)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryAccentHex))),
                                    ),
                            )
                            Text(
                                text = theme.label,
                                fontSize = 10.sp,
                                fontWeight = if (chosen) FontWeight.Black else FontWeight.Medium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 2026 Wrapped iconic thermal-paper Listening Receipts modal.
 */
@Composable
private fun ListeningReceiptsModal(
    report: WrappedReport,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("SONGS", "ARTISTS", "ALBUMS")
    val lines: List<WrappedReceiptLine> = when (tab) {
        0 -> report.receiptSongs
        1 -> report.receiptArtists
        else -> report.receiptAlbums
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFFF6F1E5),
            shadowElevation = 24.dp,
            modifier = Modifier
                .widthIn(max = 430.dp)
                .fillMaxWidth(0.92f)
                .heightIn(max = 640.dp)
                .clickable(enabled = false) {},
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "ARCHIVETUNE RECEIPT",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                            fontSize = 18.sp,
                            color = Color(0xFF151515),
                        )
                        Text(
                            text = "${report.period.displayLabel.uppercase()} · ITEMIZED LOG",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = Color(0xFF5A554A),
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close receipt", tint = Color(0xFF151515))
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tabs.forEachIndexed { idx, label ->
                        val active = idx == tab
                        Surface(
                            onClick = { tab = idx },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) Color(0xFF151515) else Color(0xFFE7DFCE),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = label,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = if (active) Color(0xFFF6F1E5) else Color(0xFF2A2721),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "----------------------------------------",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFF7B7467),
                    maxLines = 1,
                )

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    if (lines.isEmpty()) {
                        item {
                            Text(
                                text = "NO ITEMS IN THIS SECTION YET",
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF5A554A),
                                modifier = Modifier.padding(vertical = 24.dp),
                            )
                        }
                    } else {
                        items(lines, key = { "${tab}_${it.index}" }) { line ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = line.index.toString().padStart(2, '0'),
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = Color(0xFF6A6357),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = line.title.uppercase(),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = Color(0xFF151515),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = line.subtitle,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = Color(0xFF665F53),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${line.playsLabel} · ${line.durationLabel}",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = Color(0xFF151515),
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "----------------------------------------",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFF7B7467),
                    maxLines = 1,
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("TOTAL AUDIBLE TIME", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                    Text("${WrappedEngine.formatNumber(report.totalMinutes)} MIN", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 13.sp, color = Color(0xFF151515))
                }
                Spacer(Modifier.height(10.dp))
                // Thermal barcode flourish
                Canvas(Modifier.fillMaxWidth().height(32.dp)) {
                    val bars = 46
                    val step = size.width / bars
                    for (i in 0 until bars) {
                        val w = if ((i * 7 + report.totalPlays.toInt()) % 3 == 0) step * 0.72f else step * 0.34f
                        drawRect(
                            color = Color(0xFF1B1916),
                            topLeft = Offset(i * step, 0f),
                            size = Size(w, size.height),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Post Story Studio Modal — live 1080x1920 9:16 card preview + Theme switcher + Copy Image / Save PNG / Copy Text.
 */
@Composable
private fun PostStoryStudioModal(
    report: WrappedReport,
    slide: WrappedSlideKind,
    selectedTheme: WrappedStoryTheme,
    selectedArtistIndex: Int,
    onSelectTheme: (WrappedStoryTheme) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var renderedImage by remember { mutableStateOf<BufferedImage?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var rendering by remember { mutableStateOf(true) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(report, slide, selectedTheme, selectedArtistIndex) {
        rendering = true
        statusMessage = null
        val img = DesktopWrappedStoryExporter.renderStoryCard(report, slide, selectedTheme, selectedArtistIndex)
        renderedImage = img
        previewBitmap = img.toComposeImageBitmap()
        rendering = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC8000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF12151E),
            border = BorderStroke(1.dp, Color(0x38FFFFFF)),
            shadowElevation = 28.dp,
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth(0.92f)
                .clickable(enabled = false) {},
        ) {
            Row(
                modifier = Modifier.padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Live 9:16 Story Preview
                Box(
                    modifier = Modifier
                        .width(240.dp)
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF0A0D12))
                        .border(1.2.dp, Color(selectedTheme.accentHex).copy(alpha = 0.65f), RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = previewBitmap
                    if (bmp != null && !rendering) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "9:16 Story card preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        CircularProgressIndicator(color = Color(selectedTheme.accentHex))
                    }
                }

                // Controls column
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                text = "Post Story",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                            )
                            Text(
                                text = "1080 × 1920 (9:16) · Ready for Instagram, TikTok & Discord",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xAAFFFFFF),
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                        }
                    }

                    // Theme switcher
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
                                Column(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(Brush.linearGradient(listOf(Color(theme.accentHex), Color(theme.secondaryAccentHex)))),
                                    )
                                    Text(theme.label, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val img = renderedImage ?: return@Button
                            DesktopWrappedStoryExporter.copyStoryImageToClipboard(img)
                                .onSuccess { statusMessage = "Story image copied to clipboard — paste straight into Discord, X, or Instagram!" }
                                .onFailure { statusMessage = "Clipboard copy failed: ${it.message}" }
                        },
                        enabled = !rendering && renderedImage != null,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0D12)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copy Story Image (9:16)", fontWeight = FontWeight.Black)
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val img = renderedImage ?: return@OutlinedButton
                                scope.launch {
                                    DesktopWrappedStoryExporter.quickSaveStoryImage(img, report, slide)
                                        .onSuccess { file ->
                                            lastSavedFile = file
                                            statusMessage = "Saved to ${file.name}"
                                        }
                                        .onFailure { statusMessage = "Save failed: ${it.message}" }
                                }
                            },
                            enabled = !rendering && renderedImage != null,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Quick Save PNG", color = Color.White, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                val img = renderedImage ?: return@OutlinedButton
                                scope.launch {
                                    DesktopWrappedStoryExporter.saveStoryImageWithDialog(img, report, slide)
                                        .onSuccess { file ->
                                            if (file != null) {
                                                lastSavedFile = file
                                                statusMessage = "Saved to ${file.name}"
                                            }
                                        }
                                        .onFailure { statusMessage = "Save failed: ${it.message}" }
                                }
                            },
                            enabled = !rendering && renderedImage != null,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save As…", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            DesktopWrappedStoryExporter.copyRecapTextToClipboard(report)
                                .onSuccess { statusMessage = "Text recap copied to clipboard!" }
                                .onFailure { statusMessage = "Could not copy text: ${it.message}" }
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Copy Text Recap", color = Color(0xDDFFFFFF), fontWeight = FontWeight.SemiBold)
                    }

                    statusMessage?.let { msg ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0x241ED760),
                            border = BorderStroke(1.dp, Color(0x661ED760)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White,
                                    modifier = Modifier.weight(1f),
                                )
                                lastSavedFile?.let { file ->
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Open folder",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Black,
                                        color = Color(0xFF1ED760),
                                        modifier = Modifier.clickable { DesktopWrappedStoryExporter.openFolder(file) },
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

@Composable
private fun WrappedMetricTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0x20FFFFFF),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.40f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 11.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.8.sp,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xB8FFFFFF),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WrappedArtworkBox(
    artworkUrl: String?,
    fallbackText: String,
    accent: Color,
    modifier: Modifier = Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp = 16.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.65f), Color(0xFF181A24))))
            .border(1.2.dp, Color(0x44FFFFFF), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (!artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = fallbackText.trim().take(2).uppercase().ifBlank { "AT" },
                fontWeight = FontWeight.Black,
                fontSize = 22.sp,
                color = Color.White,
            )
        }
    }
}
