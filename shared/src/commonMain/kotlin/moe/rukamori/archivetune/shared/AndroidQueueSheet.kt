/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource
import moe.rukamori.archivetune.shared.resources.*
import kotlin.math.roundToInt

@Composable
internal fun AndroidPlayerPanels(controller: MusicController, queueExpanded: Boolean, lyricsExpanded: Boolean, onQueueExpandedChange: (Boolean) -> Unit, onLyricsExpandedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        AndroidQueueSheet(controller, queueExpanded, onQueueExpandedChange)
        AndroidLyricsOverlay(controller, lyricsExpanded, onLyricsExpandedChange, {
            onLyricsExpandedChange(false)
            onQueueExpandedChange(true)
        })
    }
}

@Composable
internal fun AndroidQueueSheet(controller: MusicController, expanded: Boolean, onExpandedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    val options by controller.playbackOptions.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(expanded) {
        if (expanded && state.queueIndex in state.queue.indices) listState.scrollToItem(state.queueIndex)
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
        val offset = remember { Animatable(heightPx) }
        val scope = rememberCoroutineScope()
        var draggingSheet by remember { mutableStateOf(false) }
        fun settleSheet(velocity: Float = 0f) {
            val close = velocity > 250f || (velocity >= -250f && offset.value > heightPx / 2f)
            draggingSheet = false
            if (close) onExpandedChange(false)
            scope.launch { offset.animateTo(if (close) heightPx else 0f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) }
        }
        fun dragSheet(delta: Float): Float {
            val next = (offset.value + delta).coerceIn(0f, heightPx)
            val consumed = next - offset.value
            draggingSheet = true
            scope.launch { offset.snapTo(next) }
            return consumed
        }
        LaunchedEffect(expanded, heightPx) {
            if (!draggingSheet) offset.animateTo(if (expanded) 0f else heightPx, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))
        }
        val nested = remember(heightPx) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && available.y < 0 && offset.value > 0) Offset(0f, dragSheet(available.y)) else Offset.Zero
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && available.y > 0) Offset(0f, dragSheet(available.y)) else Offset.Zero
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!draggingSheet) return Velocity.Zero
                    settleSheet(available.y)
                    return available
                }
            }
        }
        if (expanded || offset.value < heightPx) Column(
            Modifier.fillMaxSize()
                .offset { IntOffset(0, offset.value.roundToInt()) }
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.86f))
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val library = controller.library?.collectAsState()?.value
            val initialPlayback = controller.playback.value
            val playbackSummary by remember(controller) {
                controller.playback.map { it.track to it.isPlaying }.distinctUntilChanged()
            }.collectAsState(initialPlayback.track to initialPlayback.isPlaying)
            val (playbackTrack, isPlaying) = playbackSummary
            val settings = library?.settings ?: MusicSettings()
            val queueLocked = settings.queueEditLock
            val activeTrack = playbackTrack ?: state.queue.getOrNull(state.queueIndex)
            val isActiveFavorite = activeTrack != null && library?.favorites?.any { it.id == activeTrack.id } == true
            var saveDialog by remember { mutableStateOf(false) }
            var menuTrack by remember { mutableStateOf<Pair<Int, MusicTrack>?>(null) }
            var undoRemoval by remember { mutableStateOf<Pair<Int, MusicTrack>?>(null) }
            LaunchedEffect(undoRemoval) {
                if (undoRemoval != null) {
                    kotlinx.coroutines.delay(4_500L)
                    undoRemoval = null
                }
            }
            if (saveDialog) {
                var playlistName by remember { mutableStateOf(state.queueTitle?.takeIf(String::isNotBlank) ?: "Saved Queue") }
                AlertDialog(
                    onDismissRequest = { saveDialog = false },
                    title = { Text("Save queue as playlist") },
                    text = { OutlinedTextField(playlistName, { playlistName = it }, singleLine = true, label = { Text("Playlist name") }) },
                    confirmButton = {
                        TextButton(enabled = playlistName.isNotBlank(), onClick = {
                            controller.saveQueueAsPlaylist(playlistName)
                            saveDialog = false
                        }) { Text("Save") }
                    },
                    dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("Cancel") } },
                )
            }
            menuTrack?.let { (idx, tr) ->
                AndroidSongMenuSheet(
                    track = tr,
                    controller = controller,
                    onDismiss = { menuTrack = null },
                    extraActionLabel = "Remove from queue",
                    extraActionIcon = Res.drawable.close,
                    onExtraAction = { controller.removeQueueItem(idx) },
                )
            }
            val totalDurationMs = remember(state.queue) { state.queue.sumOf { it.durationMs ?: 0L } }
            Column(
                Modifier.fillMaxWidth()
                    .pointerInput(heightPx) {
                        detectVerticalDragGestures(
                            onDragEnd = { settleSheet() },
                            onDragCancel = { settleSheet() },
                            onVerticalDrag = { change, amount -> change.consume(); dragSheet(amount) },
                        )
                    }
                    .padding(horizontal = 16.dp),
            ) {
                // Top grabber pill (matching Android Queue.kt)
                Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp).clickable { onExpandedChange(false) }, contentAlignment = Alignment.Center) {
                    Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
                }
                // Now Playing summary header row
                if (activeTrack != null) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                            Icon(painterResource(Res.drawable.music_note), null)
                            activeTrack.artworkUrl?.let { AsyncImage(it.androidSizedArtwork(256), null, Modifier.fillMaxSize()) }
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(activeTrack.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (activeTrack.artist.isNotBlank()) {
                                Text(activeTrack.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (library != null) {
                            IconButton(onClick = { controller.toggleFavorite(activeTrack) }) {
                                Icon(
                                    painterResource(if (isActiveFavorite) Res.drawable.favorite else Res.drawable.favorite_border),
                                    "Like",
                                    tint = if (isActiveFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
                // Pill toolbar: Lock, Save, Clear, song count & duration
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { controller.updateSettings { it.copy(queueEditLock = !it.queueEditLock) } }) {
                            Icon(painterResource(if (queueLocked) Res.drawable.lock else Res.drawable.lock_open), if (queueLocked) "Unlock queue" else "Lock queue", Modifier.size(20.dp))
                        }
                        if (state.queue.isNotEmpty()) {
                            IconButton(onClick = { saveDialog = true }) { Icon(painterResource(Res.drawable.playlist_add), "Save queue", Modifier.size(20.dp)) }
                            IconButton(onClick = controller::clearQueue) {
                                Icon(painterResource(Res.drawable.delete), "Clear queue", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        val subtitle = buildString {
                            append("${state.queue.size} songs")
                            if (totalDurationMs > 0L) append(" • ${formatTime(totalDurationMs)}")
                        }
                        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
                    }
                }
                // Expressive 3-segment Shuffle / Repeat / Infinite Autoplay pill bar (matching Android Queue.kt)
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = controller::toggleShuffle,
                        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 8.dp, bottomEnd = 8.dp),
                        color = if (options.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(Res.drawable.shuffle),
                                "Shuffle",
                                tint = if (options.shuffle) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Surface(
                        onClick = controller::cycleRepeat,
                        shape = RoundedCornerShape(8.dp),
                        color = if (options.repeatMode != MusicRepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(if (options.repeatMode == MusicRepeatMode.ONE) Res.drawable.repeat_one else Res.drawable.repeat),
                                "Repeat",
                                tint = if (options.repeatMode != MusicRepeatMode.OFF) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Surface(
                        onClick = { controller.updateSettings { it.copy(autoLoadMore = !it.autoLoadMore) } },
                        shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 24.dp, bottomEnd = 24.dp),
                        color = if (settings.autoLoadMore) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(Res.drawable.all_inclusive),
                                "Autoplay similar music",
                                tint = if (settings.autoLoadMore) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                if (settings.autoLoadMore) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Text("Continue Playing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Autoplaying similar music", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (state.queue.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(state.error ?: "Queue is empty") }
            else {
                // Keys identify queue occurrences, not media IDs (duplicates are valid).
                val keys = remember { mutableStateListOf<Long>() }
                var nextKey by remember { mutableLongStateOf(0L) }
                var draggedIndex by remember { mutableIntStateOf(-1) }
                var dragOffset by remember { mutableFloatStateOf(0f) }
                val rowHeight = with(LocalDensity.current) { 72.dp.toPx() }
                LaunchedEffect(state.queue.size, draggedIndex) {
                    if (draggedIndex < 0) {
                        while (keys.size < state.queue.size) keys.add(nextKey++)
                        while (keys.size > state.queue.size) keys.removeAt(keys.lastIndex)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().nestedScroll(nested), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 72.dp)) {
                    itemsIndexed(state.queue, key = { index, _ -> keys.getOrNull(index) ?: "pending-$index" }) { index, item ->
                        val isCurrent = index == state.queueIndex
                        val rowSub = listOfNotNull(
                            item.artist.takeIf(String::isNotBlank),
                            item.durationMs?.takeIf { it > 0L }?.let(::formatTime),
                        ).joinToString(" • ")
                        val dismissState = rememberSwipeToDismissBoxState()
                        LaunchedEffect(dismissState.currentValue) {
                            if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart && !queueLocked) {
                                undoRemoval = index to item
                                controller.removeQueueItem(index)
                            }
                        }
                        val rowContent: @Composable () -> Unit = {
                        Row(
                            Modifier.fillMaxWidth()
                                .height(72.dp)
                                .graphicsLayer { if (draggedIndex == index) translationY = dragOffset }
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f) else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { controller.playAt(index) }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                                Icon(painterResource(Res.drawable.music_note), null)
                                item.artworkUrl?.let { AsyncImage(it.androidSizedArtwork(256), null, Modifier.fillMaxSize()) }
                                if (isCurrent) {
                                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.36f)), contentAlignment = Alignment.Center) {
                                        Icon(
                                            painterResource(if (isPlaying) Res.drawable.pause else Res.drawable.play),
                                            null,
                                            Modifier.size(22.dp),
                                            tint = androidx.compose.ui.graphics.Color.White,
                                        )
                                    }
                                }
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(
                                    item.title,
                                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (rowSub.isNotEmpty()) {
                                    Text(
                                        rowSub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(onClick = { menuTrack = index to item }) { Icon(painterResource(Res.drawable.more_vert), "Track options", Modifier.size(20.dp)) }
                            if (!queueLocked) {
                                val handleColor = MaterialTheme.colorScheme.onSurfaceVariant
                                val currentIndex by rememberUpdatedState(index)
                                Box(Modifier.size(44.dp).pointerInput(keys.getOrNull(index)) {
                                    detectVerticalDragGestures(onDragStart = { draggedIndex = currentIndex; dragOffset = 0f }, onDragEnd = { draggedIndex = -1; dragOffset = 0f }, onDragCancel = { draggedIndex = -1; dragOffset = 0f }, onVerticalDrag = { change, amount ->
                                        change.consume()
                                        dragOffset += amount
                                        val from = draggedIndex
                                        val to = (from + (dragOffset / rowHeight).roundToInt()).coerceIn(0, keys.lastIndex)
                                        if (from in keys.indices && to != from) {
                                            keys.add(to, keys.removeAt(from))
                                            draggedIndex = to
                                            dragOffset -= (to - from) * rowHeight
                                            controller.moveQueueItem(from, to)
                                        }
                                        val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == draggedIndex }
                                        if (itemInfo != null) {
                                            val center = itemInfo.offset + itemInfo.size / 2f + dragOffset
                                            val layout = listState.layoutInfo
                                            val edge = rowHeight
                                            val scroll = when {
                                                center < layout.viewportStartOffset + edge -> -rowHeight / 5f
                                                center > layout.viewportEndOffset - edge -> rowHeight / 5f
                                                else -> 0f
                                            }
                                            if (scroll != 0f) scope.launch { listState.scrollBy(scroll) }
                                        }
                                    })
                                }, contentAlignment = Alignment.Center) {
                                    // Android's drag_handle vector: two horizontal 16 x 2 dp bars.
                                    Canvas(Modifier.size(24.dp)) {
                                        drawRect(handleColor, topLeft = Offset(size.width / 6f, size.height * 0.375f), size = androidx.compose.ui.geometry.Size(size.width * 2f / 3f, size.height / 12f))
                                        drawRect(handleColor, topLeft = Offset(size.width / 6f, size.height * 0.542f), size = androidx.compose.ui.geometry.Size(size.width * 2f / 3f, size.height / 12f))
                                    }
                                }
                            }
                        }
                        }
                        if (!queueLocked) {
                            SwipeToDismissBox(
                                state = dismissState,
                                enableDismissFromStartToEnd = false,
                                enableDismissFromEndToStart = true,
                                modifier = Modifier.animateItem(),
                                backgroundContent = {
                                    val swiping = dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart && dismissState.progress > 0.02f
                                    if (swiping) {
                                        Box(
                                            Modifier.fillMaxSize()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(MaterialTheme.colorScheme.errorContainer)
                                                .padding(horizontal = 20.dp),
                                            contentAlignment = Alignment.CenterEnd,
                                        ) {
                                            Icon(painterResource(Res.drawable.delete), "Remove", tint = MaterialTheme.colorScheme.onErrorContainer)
                                        }
                                    }
                                },
                                content = { rowContent() },
                            )
                        } else {
                            Box(Modifier.animateItem()) { rowContent() }
                        }
                    }
                }
                undoRemoval?.let { (removedIdx, removedTrack) ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.inverseSurface,
                        tonalElevation = 6.dp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Removed \"${removedTrack.title}\"",
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                controller.insertQueueItem(removedIdx, removedTrack)
                                undoRemoval = null
                            }) {
                                Text("Undo", color = MaterialTheme.colorScheme.inversePrimary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                }
            }
        }
    }
}
