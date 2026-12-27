/* ArchiveTune (2026) — GPL-3.0 License | Contributors: see git history */
package moe.rukamori.archivetune.shared

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import moe.rukamori.archivetune.shared.resources.Res
import moe.rukamori.archivetune.shared.resources.close
import moe.rukamori.archivetune.shared.resources.sfprodisplaybold
import moe.rukamori.archivetune.shared.resources.share
import moe.rukamori.archivetune.shared.resources.sync
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.painterResource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val INSTRUMENTAL_BREAK_MIN_GAP_MS = 4_500L
private const val LYRIC_FOCAL_RATIO = 0.45f
private const val MAX_SELECTION_LIMIT = 5

private data class RenderableLyricItem(
    val line: LyricsLine,
    val startMs: Long,
    val endMs: Long,
    val isInstrumental: Boolean,
)

private fun buildRenderableLyrics(lines: List<LyricsLine>, durationMs: Long): List<RenderableLyricItem> {
    if (lines.isEmpty()) return emptyList()
    val synced = lines.any { it.startTimeMs != null }
    if (!synced) {
        return lines.map { RenderableLyricItem(it, -1L, -1L, false) }
    }
    val timed = lines.filter { it.startTimeMs != null }
    if (timed.isEmpty()) return emptyList()
    val result = mutableListOf<RenderableLyricItem>()
    val firstStart = timed.first().startTimeMs ?: 0L
    if (firstStart >= INSTRUMENTAL_BREAK_MIN_GAP_MS) {
        result += RenderableLyricItem(LyricsLine(0L, ""), 0L, firstStart, true)
    }
    for (i in timed.indices) {
        val current = timed[i]
        val start = current.startTimeMs ?: 0L
        val nextStart = timed.getOrNull(i + 1)?.startTimeMs
        val explicitEnd = current.words.maxOfOrNull { it.endTimeMs }
        val naturalEnd = when {
            explicitEnd != null && explicitEnd > start -> explicitEnd
            nextStart != null && nextStart > start -> nextStart
            durationMs > start -> durationMs
            else -> start + 5_000L
        }
        val end = if (nextStart != null) minOf(naturalEnd, nextStart).coerceAtLeast(start + 1L) else naturalEnd
        if (current.text.isBlank()) {
            val gapEnd = nextStart ?: end
            if (gapEnd - start >= 1_500L) {
                result += RenderableLyricItem(current, start, gapEnd, true)
            }
        } else {
            result += RenderableLyricItem(current, start, end, false)
            if (nextStart != null && explicitEnd != null && nextStart - explicitEnd >= INSTRUMENTAL_BREAK_MIN_GAP_MS) {
                result += RenderableLyricItem(LyricsLine(explicitEnd, ""), explicitEnd, nextStart, true)
            }
        }
    }
    return result
}

private fun Modifier.smoothLyricsFadingEdge(top: Dp = 80.dp, bottom: Dp = 80.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val topPx = top.toPx().coerceAtMost(size.height * 0.45f)
            if (topPx > 1f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.3f to Color.Black.copy(alpha = 0.15f),
                        0.5f to Color.Black.copy(alpha = 0.4f),
                        0.7f to Color.Black.copy(alpha = 0.7f),
                        0.85f to Color.Black.copy(alpha = 0.9f),
                        1.0f to Color.Black,
                        startY = 0f,
                        endY = topPx,
                    ),
                    size = Size(size.width, topPx),
                    blendMode = BlendMode.DstIn,
                )
            }
            val bottomPx = bottom.toPx().coerceAtMost(size.height * 0.45f)
            if (bottomPx > 1f) {
                val startY = size.height - bottomPx
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Black,
                        0.15f to Color.Black.copy(alpha = 0.9f),
                        0.3f to Color.Black.copy(alpha = 0.7f),
                        0.5f to Color.Black.copy(alpha = 0.4f),
                        0.7f to Color.Black.copy(alpha = 0.15f),
                        1.0f to Color.Transparent,
                        startY = startY,
                        endY = size.height,
                    ),
                    topLeft = Offset(0f, startY),
                    size = Size(size.width, bottomPx),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

/** Android V2 lyrics scene. Timings are always supplied by the lyrics provider. */
@Composable
fun AndroidTimedLyrics(
    lines: List<LyricsLine>,
    positionMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    durationMs: Long = 0L,
    textSizeSp: Float = 26f,
    lineSpacingMultiplier: Float = 1.3f,
    alignment: MusicLyricsAlignment = MusicLyricsAlignment.CENTER,
    lineBlurEnabled: Boolean = true,
    clickToSeek: Boolean = true,
    autoScroll: Boolean = true,
    offsetMs: Long = 0L,
    textColor: Color = Color.Unspecified,
    onShareSelectedLines: ((String) -> Unit)? = null,
) {
    val latestPosition by rememberUpdatedState(positionMs)
    AndroidTimedLyrics(
        lines = lines,
        positionProvider = { latestPosition },
        isPlaying = isPlaying,
        onSeek = onSeek,
        modifier = modifier,
        durationMs = durationMs,
        textSizeSp = textSizeSp,
        lineSpacingMultiplier = lineSpacingMultiplier,
        alignment = alignment,
        lineBlurEnabled = lineBlurEnabled,
        clickToSeek = clickToSeek,
        autoScroll = autoScroll,
        offsetMs = offsetMs,
        textColor = textColor,
        onShareSelectedLines = onShareSelectedLines,
    )
}

/** Position-provider overload that avoids recomposing callers or the LazyColumn on every frame tick. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AndroidTimedLyrics(
    lines: List<LyricsLine>,
    positionProvider: () -> Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    durationMs: Long = 0L,
    textSizeSp: Float = 26f,
    lineSpacingMultiplier: Float = 1.3f,
    alignment: MusicLyricsAlignment = MusicLyricsAlignment.CENTER,
    lineBlurEnabled: Boolean = true,
    clickToSeek: Boolean = true,
    autoScroll: Boolean = true,
    offsetMs: Long = 0L,
    textColor: Color = Color.Unspecified,
    onShareSelectedLines: ((String) -> Unit)? = null,
) {
    val synced = remember(lines) { lines.any { it.startTimeMs != null } }
    val hasWordTimings = remember(lines) { lines.any { it.words.isNotEmpty() } }
    val items = remember(lines, durationMs) { buildRenderableLyrics(lines, durationMs) }
    val state = rememberLazyListState()
    val inBackground = LocalAppInBackground.current
    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestOffset by rememberUpdatedState(offsetMs)
    var visualPosition by remember(lines) {
        mutableLongStateOf((positionProvider() + offsetMs).coerceAtLeast(0L))
    }

    // Clock policy:
    // - Paused or backgrounded: zero withFrameNanos callbacks; update only if position changes while paused (scrub).
    // - Synced without word timings: sleep dynamically until the next line boundary (wake on seek/transport sample).
    // - Synced with word timings while playing in foreground: phase-locked frame clock.
    LaunchedEffect(items, synced, isPlaying, hasWordTimings, inBackground) {
        visualPosition = (latestPositionProvider() + latestOffset).coerceAtLeast(0L)
        if (!synced || inBackground) return@LaunchedEffect
        if (!isPlaying) {
            snapshotFlow { (latestPositionProvider() + latestOffset).coerceAtLeast(0L) }
                .collect { sample -> visualPosition = sample }
            return@LaunchedEffect
        }
        if (!hasWordTimings) {
            snapshotFlow { (latestPositionProvider() + latestOffset).coerceAtLeast(0L) }
                .collectLatest { sample ->
                    visualPosition = sample
                    var pos = sample
                    while (isActive) {
                        val currentItem = items.lastOrNull { it.startMs <= pos }
                        if (currentItem?.isInstrumental == true && pos < currentItem.endMs) {
                            delay(33L)
                            pos += 33L
                            visualPosition = pos
                        } else {
                            val nextStart = items.firstOrNull { it.startMs > pos }?.startMs ?: break
                            val waitMs = (nextStart - pos).coerceAtLeast(16L)
                            delay(waitMs)
                            pos = nextStart
                            visualPosition = pos
                        }
                    }
                }
            return@LaunchedEffect
        }
        var anchorPos = visualPosition
        var anchorNanos = 0L
        var lastSample = visualPosition
        while (isActive) {
            withFrameNanos { now ->
                val sample = (latestPositionProvider() + latestOffset).coerceAtLeast(0L)
                if (sample != lastSample) {
                    val drift = abs(sample - visualPosition)
                    // Snap on seek or large drift; otherwise smoothly lock onto transport clock.
                    if (drift > 350L || anchorNanos == 0L) {
                        anchorPos = sample
                        anchorNanos = now
                        visualPosition = sample
                    } else {
                        anchorPos = (visualPosition * 3L + sample) / 4L
                        anchorNanos = now
                    }
                    lastSample = sample
                } else {
                    if (anchorNanos == 0L) anchorNanos = now
                    val elapsedMs = ((now - anchorNanos) / 1_000_000L).coerceIn(0L, 600L)
                    visualPosition = anchorPos + elapsedMs
                }
            }
        }
    }

    val active by remember(items, synced) {
        derivedStateOf {
            if (!synced) -1
            else items.indexOfLast { it.startMs <= visualPosition }
        }
    }
    val activeStartMs = if (active in items.indices) items[active].startMs else Long.MIN_VALUE

    var manual by remember(lines) { mutableStateOf(false) }
    var manualGeneration by remember(lines) { mutableIntStateOf(0) }
    var selectionMode by remember(lines) { mutableStateOf(false) }
    val selectedIndices = remember(lines) { mutableStateListOf<Int>() }

    val nested = remember(lines) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) { manual = true; manualGeneration++ }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(manual, manualGeneration) { if (manual) { delay(3000); manual = false } }

    var anchor by remember(lines) { mutableIntStateOf(-1) }
    LaunchedEffect(active, manual, items, autoScroll) {
        if (!synced || !autoScroll || manual || active < 0) return@LaunchedEffect
        if (anchor < 0 || active < anchor || active - anchor >= 2 || items.getOrNull(active)?.isInstrumental == true) {
            anchor = active
        }
        val target = anchor + 1 // leading spacer
        var velocity = 0f
        var previous = 0L
        var settled = 0
        while (isActive) {
            val delta = withFrameNanos { now ->
                val info = state.layoutInfo
                val visible = info.visibleItemsInfo
                if (visible.isEmpty()) return@withFrameNanos 0f
                val item = visible.minBy { abs(it.index - target) }
                val extent = visible.map { it.size.toFloat() }.average().toFloat().coerceAtLeast(1f)
                val error = item.offset + item.size / 2f + (target - item.index) * extent - info.viewportSize.height * LYRIC_FOCAL_RATIO
                val dt = if (previous == 0L) 1f / 60f else ((now - previous) / 1e9f).coerceIn(0f, .05f)
                previous = now
                velocity += (error * 80f - velocity * 18f) * dt
                if (abs(error) < .5f && abs(velocity) < 1f) settled++ else settled = 0
                velocity * dt
            }
            if (abs(delta) > .01f) state.scrollBy(delta)
            if (settled >= 2) break
        }
    }

    val sfProFont = Font(Res.font.sfprodisplaybold)
    val font = remember(sfProFont) { FontFamily(sfProFont) }
    val color = if (textColor != Color.Unspecified) textColor else MaterialTheme.colorScheme.onBackground
    val textAlign = when (alignment) {
        MusicLyricsAlignment.LEFT -> TextAlign.Start
        MusicLyricsAlignment.CENTER -> TextAlign.Center
        MusicLyricsAlignment.RIGHT -> TextAlign.End
    }
    val horizontalAlign = when (alignment) {
        MusicLyricsAlignment.LEFT -> Alignment.Start
        MusicLyricsAlignment.CENTER -> Alignment.CenterHorizontally
        MusicLyricsAlignment.RIGHT -> Alignment.End
    }
    val clampedSize = textSizeSp.coerceIn(16f, 40f)
    val clampedSpacing = lineSpacingMultiplier.coerceIn(1.0f, 2.0f)

    Box(modifier.fillMaxSize().padding(bottom = 8.dp)) {
        LazyColumn(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(nested)
                .smoothLyricsFadingEdge(top = 72.dp, bottom = 72.dp),
            horizontalAlignment = horizontalAlign,
        ) {
            if (synced) item(key = "head-spacer") { Spacer(Modifier.height(120.dp)) }
            itemsIndexed(items, key = { index, item -> "${index}_${item.startMs}_${item.isInstrumental}" }) { index, item ->
                val isActiveLine = synced && index == active
                val isPastLine = synced && active >= 0 && index < active
                val isSelected = selectionMode && index in selectedIndices
                val distance = if (synced && active >= 0) abs(index - active) else 0
                val alpha by animateFloatAsState(
                    if (!synced) .92f else (1f / (1f + distance * .75f)).coerceIn(.24f, 1f),
                    spring(dampingRatio = .92f, stiffness = 180f),
                    label = "lyric alpha",
                )
                val scale by animateFloatAsState(
                    (1.04f - distance * .05f).coerceIn(.96f, 1.04f),
                    spring(dampingRatio = .88f, stiffness = 180f),
                    label = "lyric scale",
                )
                val blur by animateFloatAsState(
                    if (!synced || !lineBlurEnabled || manual || isActiveLine || isSelected) 0f
                    else (1.15f * distance).coerceAtMost(3.5f),
                    spring(dampingRatio = 1f, stiffness = 220f),
                    label = "lyric blur",
                )

                if (item.isInstrumental && synced) {
                    if (isActiveLine) {
                        InstrumentalBreakDots(
                            startMs = item.startMs,
                            endMs = item.endMs,
                            positionProvider = { visualPosition },
                            color = color,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = (clampedSpacing * 6).dp)
                                .clickable(enabled = clickToSeek) {
                                    onSeek((item.startMs - offsetMs).coerceAtLeast(0L))
                                },
                        )
                    } else {
                        Spacer(Modifier.height(0.dp))
                    }
                } else {
                    Box(
                        Modifier.fillMaxWidth()
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f) else Color.Transparent,
                                RoundedCornerShape(10.dp),
                            )
                            .padding(
                                start = 12.dp,
                                end = 12.dp,
                                top = if (index == 0) 0.dp else (clampedSpacing * 8).dp,
                                bottom = (clampedSpacing * 8).dp,
                            )
                            .then(if (blur > 0.05f) Modifier.blur(blur.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle) else Modifier)
                            .graphicsLayer { this.alpha = alpha; scaleX = scale; scaleY = scale }
                            .combinedClickable(
                                enabled = true,
                                onClick = {
                                    if (selectionMode) {
                                        if (index in selectedIndices) {
                                            selectedIndices.remove(index)
                                            if (selectedIndices.isEmpty()) selectionMode = false
                                        } else if (selectedIndices.size < MAX_SELECTION_LIMIT) {
                                            selectedIndices.add(index)
                                        }
                                    } else if (clickToSeek) {
                                        item.line.startTimeMs?.let { ts -> onSeek((ts - offsetMs).coerceAtLeast(0L)) }
                                    }
                                },
                                onLongClick = {
                                    if (onShareSelectedLines != null) {
                                        if (!selectionMode) {
                                            selectionMode = true
                                            selectedIndices.clear()
                                            selectedIndices.add(index)
                                        } else if (index !in selectedIndices && selectedIndices.size < MAX_SELECTION_LIMIT) {
                                            selectedIndices.add(index)
                                        }
                                    }
                                },
                            ),
                    ) {
                        TimedParagraph(
                            line = item.line,
                            positionProvider = { visualPosition },
                            isActive = isActiveLine,
                            isPastLine = isPastLine,
                            activeStartMs = activeStartMs,
                            font = font,
                            color = color,
                            synced = synced,
                            textSizeSp = clampedSize,
                            lineSpacingMultiplier = clampedSpacing,
                            textAlign = textAlign,
                        )
                    }
                }
            }
            if (synced) item(key = "tail-spacer") { Spacer(Modifier.height(300.dp)) }
        }

        if (manual && synced && autoScroll && !selectionMode) {
            FilledTonalButton(
                onClick = { manual = false },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            ) { Text("Resume") }
        }

        if (selectionMode && onShareSelectedLines != null) {
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        .clickable { selectionMode = false; selectedIndices.clear() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(Res.drawable.close), "Cancel", Modifier.size(20.dp), tint = Color.White)
                }
                Row(
                    modifier = Modifier
                        .background(Color.White.copy(alpha = if (selectedIndices.isNotEmpty()) 0.92f else 0.5f), RoundedCornerShape(24.dp))
                        .clickable(enabled = selectedIndices.isNotEmpty()) {
                            val text = selectedIndices.sorted()
                                .mapNotNull { items.getOrNull(it)?.line?.text?.takeIf(String::isNotBlank) }
                                .joinToString("\n")
                            if (text.isNotBlank()) onShareSelectedLines(text)
                            selectionMode = false
                            selectedIndices.clear()
                        }
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(painterResource(Res.drawable.share), "Share selected", Modifier.size(20.dp), tint = Color.Black)
                    Text("Share (${selectedIndices.size})", color = Color.Black, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
            }
        } else if (synced && autoScroll && manual) {
            Row(
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .background(Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable {
                        manual = false
                        anchor = -1
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(painterResource(Res.drawable.sync), "Sync lyrics", Modifier.size(16.dp), tint = color)
                Text("Sync", color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun InstrumentalBreakDots(
    startMs: Long,
    endMs: Long,
    positionProvider: () -> Long,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val effectiveEnd = (endMs - 550L).coerceAtLeast(startMs + 3L)
    val activeDuration = (effectiveEnd - startMs).coerceAtLeast(3L)
    Canvas(modifier.height(64.dp)) {
        val positionMs = positionProvider()
        if (positionMs !in startMs until endMs) return@Canvas
        val groupScale = when {
            positionMs < endMs - 500L -> 1f
            positionMs >= endMs -> 0f
            else -> ((endMs - positionMs).toFloat() / 500f).coerceIn(0f, 1f)
        }
        val baseRadius = 7.5.dp.toPx()
        val gap = 9.dp.toPx()
        val step = baseRadius * 2f + gap
        val yUnit = 42.dp.toPx()
        repeat(3) { index ->
            val dotStart = startMs + activeDuration * index / 3L
            val dotEnd = (startMs + activeDuration * (index + 1L) / 3L).coerceAtLeast(dotStart + 1L)
            val progress = ((positionMs - dotStart).toFloat() / (dotEnd - dotStart).toFloat()).coerceIn(0f, 1f)
            val wave = sin(progress * PI).toFloat()
            val scale = (0.75f + 0.30f * progress + 0.08f * wave) * groupScale
            val opacity = (0.35f + 0.65f * progress) * groupScale
            val yOffset = -0.14f * wave * yUnit
            val glow = progress * groupScale
            val radius = baseRadius * scale
            if (radius > 0.2f && opacity > 0.01f) {
                val center = Offset(size.width / 2f + (index - 1) * step, size.height / 2f + yOffset)
                if (glow > 0.02f) {
                    drawCircle(color.copy(alpha = (0.10f * glow * opacity).coerceIn(0f, 0.18f)), radius * 2.5f, center)
                    drawCircle(color.copy(alpha = (0.18f * glow * opacity).coerceIn(0f, 0.30f)), radius * 1.7f, center)
                }
                drawCircle(color.copy(alpha = (0.92f * opacity).coerceIn(0f, 1f)), radius, center)
            }
        }
    }
}

private data class TimedRange(val start: Int, val end: Int, val word: LyricsWord)

private data class CachedWordRow(
    val rect: androidx.compose.ui.geometry.Rect,
    val segStart: Float,
    val segEnd: Float,
)

private data class CachedWordGeometry(
    val word: LyricsWord,
    val isRtl: Boolean,
    val rows: List<CachedWordRow>,
)

private fun buildCachedWordGeometries(
    measured: TextLayoutResult,
    ranges: List<TimedRange>,
    textLength: Int,
): List<CachedWordGeometry> {
    if (textLength <= 0 || ranges.isEmpty()) return emptyList()
    return ranges.mapNotNull { range ->
        val safeStart = range.start.coerceIn(0, (textLength - 1).coerceAtLeast(0))
        val safeEnd = range.end.coerceIn(safeStart + 1, textLength)
        val firstLine = measured.getLineForOffset(safeStart)
        val lastLine = measured.getLineForOffset((safeEnd - 1).coerceAtLeast(safeStart))
        val isRtl = measured.getBidiRunDirection(safeStart) == ResolvedTextDirection.Rtl

        val rawRects = ArrayList<androidx.compose.ui.geometry.Rect>(lastLine - firstLine + 1)
        for (lineIdx in firstLine..lastLine) {
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            val top = measured.getLineTop(lineIdx)
            val bottom = measured.getLineBottom(lineIdx)
            for (ch in safeStart until safeEnd) {
                if (measured.getLineForOffset(ch) == lineIdx) {
                    val box = measured.getBoundingBox(ch)
                    if (box.left < left) left = box.left
                    if (box.right > right) right = box.right
                }
            }
            if (left < right && top < bottom) {
                rawRects += androidx.compose.ui.geometry.Rect(left, top, right, bottom)
            }
        }
        if (rawRects.isEmpty()) return@mapNotNull null
        val totalWidth = rawRects.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
        var consumedWidth = 0f
        val rows = rawRects.map { rect ->
            val segStart = consumedWidth / totalWidth
            val segEnd = (consumedWidth + rect.width) / totalWidth
            consumedWidth += rect.width
            CachedWordRow(rect, segStart, segEnd)
        }
        CachedWordGeometry(range.word, isRtl, rows)
    }
}

@Composable
private fun TimedParagraph(
    line: LyricsLine,
    positionProvider: () -> Long,
    isActive: Boolean,
    isPastLine: Boolean,
    activeStartMs: Long,
    font: FontFamily,
    color: Color,
    synced: Boolean,
    textSizeSp: Float,
    lineSpacingMultiplier: Float,
    textAlign: TextAlign,
) {
    val ranges = remember(line) {
        var cursor = 0
        line.words.mapNotNull { word ->
            if (word.background || word.text.isEmpty()) return@mapNotNull null
            val start = line.text.indexOf(word.text, cursor)
            if (start < 0) null else { cursor = start + word.text.length; TimedRange(start, cursor, word) }
        }
    }
    val maxWordEndMs = remember(ranges) { ranges.maxOfOrNull { it.word.endTimeMs } ?: Long.MIN_VALUE }
    val backgroundText = remember(line) {
        line.words.filter { it.background && it.text.isNotBlank() }
            .joinToString(" ") { it.text.trim() }
            .takeIf { it.isNotBlank() && it != line.text.trim() }
    }
    var layout by remember(line.text) { mutableStateOf<TextLayoutResult?>(null) }
    val wordGeometries = remember(layout, ranges, line.text.length) {
        val measured = layout ?: return@remember emptyList()
        buildCachedWordGeometries(measured, ranges, line.text.length)
    }
    val glowCompletedPath = remember { Path() }
    val foregroundCompletedPath = remember { Path() }
    val density = LocalDensity.current
    val glowRadiusPx = with(density) { 12.dp.toPx() }
    val glowEffect = remember(glowRadiusPx) {
        BlurEffect(glowRadiusPx, glowRadiusPx, TileMode.Decal)
    }

    val effectiveLineHeight = (textSizeSp * if (ranges.isEmpty()) lineSpacingMultiplier else (lineSpacingMultiplier + 0.05f)).sp
    val style = MaterialTheme.typography.headlineMedium.copy(
        fontSize = textSizeSp.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = effectiveLineHeight,
        fontFamily = font,
        letterSpacing = 0.sp,
        textAlign = textAlign,
        textDirection = TextDirection.Content,
    )
    val textModifier = Modifier.fillMaxWidth().padding(horizontal = if (ranges.isEmpty()) 4.dp else 16.dp)
    val fullyCompletedPastLine = synced && ranges.isNotEmpty() && isPastLine && maxWordEndMs <= activeStartMs
    val needsLiveWordSweep = synced && ranges.isNotEmpty() && (isActive || (isPastLine && !fullyCompletedPastLine))

    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            // Soft active bloom glow behind active line / sung words (matching Android LyricsV2)
            if (synced && isActive) {
                if (ranges.isNotEmpty()) {
                    Text(
                        line.text,
                        style = style,
                        color = color.copy(alpha = 0.72f),
                        modifier = textModifier
                            .graphicsLayer {
                                renderEffect = glowEffect
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                            .drawWithContent {
                                if (wordGeometries.isEmpty()) return@drawWithContent
                                drawWordMaskedSweep(wordGeometries, glowCompletedPath, positionProvider()) {
                                    this@drawWithContent.drawContent()
                                }
                            },
                    )
                } else {
                    Text(
                        line.text,
                        style = style,
                        color = color.copy(alpha = 0.45f),
                        modifier = textModifier.graphicsLayer { renderEffect = glowEffect },
                    )
                }
            }

            // Base dim/un-sung paragraph (or bright directly for fully-sung past lines without offscreen sweep)
            Text(
                line.text,
                modifier = textModifier,
                style = style,
                color = color.copy(alpha = if (synced && ranges.isNotEmpty() && !fullyCompletedPastLine) .38f else 1f),
                onTextLayout = { layout = it },
            )

            // Crisp bright foreground sweep for word-by-word timed lyrics (only for active / overlapping lines)
            if (needsLiveWordSweep) {
                Text(
                    line.text,
                    style = style,
                    color = color,
                    modifier = textModifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            if (wordGeometries.isEmpty()) return@drawWithContent
                            drawWordMaskedSweep(wordGeometries, foregroundCompletedPath, positionProvider()) {
                                this@drawWithContent.drawContent()
                            }
                        },
                )
            }
        }

        if (backgroundText != null) {
            Text(
                text = backgroundText,
                style = style.copy(
                    fontSize = (textSizeSp * 0.62f).sp,
                    lineHeight = (textSizeSp * 0.85f).sp,
                    fontWeight = FontWeight.Medium,
                    fontStyle = FontStyle.Italic,
                ),
                color = color.copy(alpha = if (isActive) 0.72f else 0.45f),
                modifier = textModifier.padding(top = 4.dp),
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWordMaskedSweep(
    geometries: List<CachedWordGeometry>,
    completedPath: Path,
    position: Long,
    drawTextLayer: () -> Unit,
) {
    // Batch all fully-sung words into ONE clipPath+draw call and only draw individual masked sweeps
    // for actively progressing words (typically 1 draw for completed words + 1 for the active word).
    completedPath.reset()
    var hasCompleted = false
    val padY = 4f

    for (geom in geometries) {
        val word = geom.word
        val duration = (word.endTimeMs - word.startTimeMs).coerceAtLeast(1L)
        val progress = ((position - word.startTimeMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        if (progress <= 0f) continue

        for (row in geom.rows) {
            val localProgress = ((progress - row.segStart) / (row.segEnd - row.segStart).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
            if (localProgress <= 0f) continue
            val rect = row.rect
            if (localProgress >= 0.999f) {
                completedPath.addRect(
                    androidx.compose.ui.geometry.Rect(
                        rect.left - 1f,
                        rect.top - padY,
                        rect.right + 1f,
                        rect.bottom + padY,
                    ),
                )
                hasCompleted = true
            } else {
                val sweepPx = rect.width * localProgress
                val featherPx = (rect.width * 0.22f).coerceIn(6f, 28f)
                clipRect(rect.left - 1f, rect.top - padY, rect.right + 1f, rect.bottom + padY) {
                    drawTextLayer()
                    if (!geom.isRtl) {
                        val edge = rect.left + sweepPx
                        val fadeStart = (edge - featherPx).coerceAtLeast(rect.left)
                        val fadeEnd = (edge + featherPx * 0.4f).coerceAtMost(rect.right)
                        if (fadeEnd > fadeStart) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Black,
                                    1f to Color.Transparent,
                                    startX = fadeStart,
                                    endX = fadeEnd,
                                ),
                                topLeft = Offset(fadeStart, rect.top - padY),
                                size = Size(fadeEnd - fadeStart, rect.height + padY * 2f),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                        if (fadeEnd < rect.right + 1f) {
                            drawRect(
                                color = Color.Transparent,
                                topLeft = Offset(fadeEnd, rect.top - padY),
                                size = Size(rect.right + 1f - fadeEnd, rect.height + padY * 2f),
                                blendMode = BlendMode.Clear,
                            )
                        }
                    } else {
                        val edge = rect.right - sweepPx
                        val fadeStart = (edge - featherPx * 0.4f).coerceAtLeast(rect.left)
                        val fadeEnd = (edge + featherPx).coerceAtMost(rect.right)
                        if (fadeEnd > fadeStart) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    1f to Color.Black,
                                    startX = fadeStart,
                                    endX = fadeEnd,
                                ),
                                topLeft = Offset(fadeStart, rect.top - padY),
                                size = Size(fadeEnd - fadeStart, rect.height + padY * 2f),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                        if (fadeStart > rect.left - 1f) {
                            drawRect(
                                color = Color.Transparent,
                                topLeft = Offset(rect.left - 1f, rect.top - padY),
                                size = Size(fadeStart - (rect.left - 1f), rect.height + padY * 2f),
                                blendMode = BlendMode.Clear,
                            )
                        }
                    }
                }
            }
        }
    }

    if (hasCompleted) {
        clipPath(completedPath) {
            drawTextLayer()
        }
    }
}
