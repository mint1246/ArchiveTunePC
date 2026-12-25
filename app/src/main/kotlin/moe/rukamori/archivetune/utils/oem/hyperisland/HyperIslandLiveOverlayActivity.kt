/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.LocalDatabase
import moe.rukamori.archivetune.LocalPlayerConnection
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.audio.rememberPlayerBeatPulse
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.lyrics.LyricsHelper
import moe.rukamori.archivetune.lyrics.PrepareLyricsUseCase
import moe.rukamori.archivetune.lyrics.PreparedLyrics
import moe.rukamori.archivetune.playback.MusicService
import moe.rukamori.archivetune.playback.PlayerConnection
import moe.rukamori.archivetune.ui.component.LyricsV2
import moe.rukamori.archivetune.ui.theme.ArchiveTuneTheme
import moe.rukamori.archivetune.ui.theme.DynamicAppBackdrop
import moe.rukamori.archivetune.ui.theme.ThemeSeedPalette
import moe.rukamori.archivetune.ui.theme.extractThemeSeedPalette
import javax.inject.Inject

/**
 * Compact, punch-hole-anchored HyperIsland overlay activity running ArchiveTune's real
 * 120 FPS [LyricsV2] (full word/letter spring physics, fill sweep, bounce, glow, blur, interlude)
 * and real 60 FPS [DynamicAppBackdrop] (Kawarp AGSL shader with beat pulse).
 *
 * Defaults to an island-matched compact height (`248.dp`) and expands smoothly to `420.dp`
 * when dragged down (or when the bottom handle is tapped). Both entry and exit morph directly
 * out of and back into the top-center camera punch-hole (`TransformOrigin(0.5f, 0f)`).
 */
@AndroidEntryPoint
class HyperIslandLiveOverlayActivity : ComponentActivity() {
    @Inject
    lateinit var database: MusicDatabase

    @Inject
    lateinit var lyricsHelper: LyricsHelper

    @Inject
    lateinit var prepareLyricsUseCase: PrepareLyricsUseCase

    private var playerConnection by mutableStateOf<PlayerConnection?>(null)
    private var isBound = false

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                isBound = true
                if (service is MusicService.MusicBinder) {
                    playerConnection = PlayerConnection(this@HyperIslandLiveOverlayActivity, service, database, lifecycleScope)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                isBound = false
                playerConnection?.dispose()
                playerConnection = null
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableSystemWindowTransitions()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        bindService(
            Intent(this, MusicService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE,
        )

        setContent {
            ArchiveTuneTheme(darkTheme = true, dynamicBackdropActive = true) {
                val connection = playerConnection
                CompositionLocalProvider(
                    LocalDatabase provides database,
                    LocalPlayerConnection provides connection,
                ) {
                    HyperIslandLiveOverlayContent(
                        playerConnection = connection,
                        database = database,
                        lyricsHelper = lyricsHelper,
                        prepareLyricsUseCase = prepareLyricsUseCase,
                        onDismissFinished = { finishWithoutTransition() },
                        onOpenFullApp = {
                            startActivity(
                                Intent(this@HyperIslandLiveOverlayActivity, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                },
                            )
                            finishWithoutTransition()
                        },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        if (isBound) {
            runCatching { unbindService(serviceConnection) }
            isBound = false
        }
        playerConnection?.dispose()
        playerConnection = null
        super.onDestroy()
    }

    private fun disableSystemWindowTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun finishWithoutTransition() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

private val COMPACT_ISLAND_HEIGHT = 248.dp
private val EXPANDED_ISLAND_HEIGHT = 420.dp

@Composable
private fun HyperIslandLiveOverlayContent(
    playerConnection: PlayerConnection?,
    database: MusicDatabase,
    lyricsHelper: LyricsHelper,
    prepareLyricsUseCase: PrepareLyricsUseCase,
    onDismissFinished: () -> Unit,
    onOpenFullApp: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 0f = collapsed inside the top-center punch-hole pill, 1f = fully morphed open
    val morphProgress = remember { Animatable(0f) }
    val dragOffsetY = remember { Animatable(0f) }
    var isDismissing by remember { mutableStateOf(false) }
    var isExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        morphProgress.animateTo(
            targetValue = 1f,
            animationSpec =
                spring(
                    dampingRatio = 0.78f,
                    stiffness = 430f,
                ),
        )
    }

    fun requestDismiss() {
        if (isDismissing) return
        isDismissing = true
        scope.launch {
            launch {
                dragOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.95f, stiffness = 700f),
                )
            }
            morphProgress.animateTo(
                targetValue = 0f,
                animationSpec =
                    spring(
                        dampingRatio = 0.96f,
                        stiffness = 720f,
                        visibilityThreshold = 0.015f,
                    ),
            )
            onDismissFinished()
        }
    }

    BackHandler(enabled = !isDismissing) {
        requestDismiss()
    }

    val cardHeight by animateDpAsState(
        targetValue = if (isExpanded) EXPANDED_ISLAND_HEIGHT else COMPACT_ISLAND_HEIGHT,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 420f),
        label = "islandHeight",
    )

    val mediaMetadata by (playerConnection?.mediaMetadata?.collectAsState() ?: remember { mutableStateOf(null) })
    val isPlaying by (playerConnection?.isPlaying?.collectAsState() ?: remember { mutableStateOf(false) })
    val currentSong by (playerConnection?.currentSong?.collectAsState(initial = null) ?: remember { mutableStateOf(null) })

    var artworkBitmap by remember(mediaMetadata?.thumbnailUrl) { mutableStateOf<Bitmap?>(null) }
    var seedPalette by remember(mediaMetadata?.thumbnailUrl) { mutableStateOf<ThemeSeedPalette?>(null) }
    var preparedLyrics by remember(mediaMetadata?.id) { mutableStateOf<PreparedLyrics?>(null) }
    var progressFraction by remember { mutableFloatStateOf(0f) }
    var currentDurationMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(mediaMetadata?.thumbnailUrl) {
        val url = mediaMetadata?.thumbnailUrl ?: return@LaunchedEffect
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching {
                    val req =
                        ImageRequest
                            .Builder(context)
                            .data(Uri.parse(url))
                            .size(256)
                            .allowHardware(false)
                            .build()
                    (context.imageLoader.execute(req) as? SuccessResult)?.image?.toBitmap()
                }.getOrNull()
            }
        if (loaded != null) {
            artworkBitmap = loaded
            seedPalette = withContext(Dispatchers.Default) { loaded.extractThemeSeedPalette() }
        }
    }

    LaunchedEffect(mediaMetadata?.id) {
        val meta = mediaMetadata ?: return@LaunchedEffect
        if (meta.isPodcast) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                if (database.lyrics(meta.id).first() == null) {
                    val fetched = lyricsHelper.getLyrics(meta)
                    database.query {
                        insertLyricsIfAbsent(
                            id = meta.id,
                            lyrics = fetched,
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(mediaMetadata?.id, currentDurationMs) {
        val id = mediaMetadata?.id ?: return@LaunchedEffect
        val dur =
            currentDurationMs.takeIf { it > 0L }
                ?: ((mediaMetadata?.duration ?: 0) * 1000L)
        prepareLyricsUseCase.observe(id, dur).collect { result ->
            preparedLyrics = result.getOrNull()
        }
    }

    LaunchedEffect(playerConnection, isPlaying) {
        while (isActive && playerConnection != null) {
            val dur = playerConnection.player.duration.coerceAtLeast(0L)
            val pos = playerConnection.player.currentPosition.coerceAtLeast(0L)
            currentDurationMs = dur
            progressFraction = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
            delay(250L)
        }
    }

    val beatPulse =
        if (playerConnection != null) {
            rememberPlayerBeatPulse(
                isPlaying = isPlaying,
                enabledOverride = true,
                playerConnectionOverride = playerConnection,
            )
        } else {
            0f
        }

    val p = morphProgress.value
    val pClamped = p.coerceIn(0f, 1f)
    val pullUpCompress = (-dragOffsetY.value).coerceIn(0f, 140f) / 140f

    // Transparent full-screen scrim: tapping anywhere outside morphs the island smoothly back in
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { requestDismiss() },
                ),
    ) {
        val cardShape = RoundedCornerShape(30.dp)
        Box(
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .fillMaxWidth()
                    .height(cardHeight)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        scaleX = lerpFloat(0.34f, 1f, p) * (1f - pullUpCompress * 0.08f)
                        scaleY = lerpFloat(0.14f, 1f, p) * (1f - pullUpCompress * 0.14f)
                        translationY = lerpFloat(-26f, 0f, pClamped) + (dragOffsetY.value * 0.35f)
                        alpha = (pClamped * 1.65f).coerceIn(0f, 1f)
                    }.clip(cardShape)
                    .background(Color(0xFF0A0712))
                    .pointerInput(isExpanded, isDismissing) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (isDismissing) return@detectVerticalDragGestures
                                val offset = dragOffsetY.value
                                when {
                                    offset > 44f && !isExpanded -> {
                                        isExpanded = true
                                        scope.launch {
                                            dragOffsetY.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f))
                                        }
                                    }
                                    offset < -44f && isExpanded -> {
                                        isExpanded = false
                                        scope.launch {
                                            dragOffsetY.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f))
                                        }
                                    }
                                    offset < -52f && !isExpanded -> {
                                        requestDismiss()
                                    }
                                    else -> {
                                        scope.launch {
                                            dragOffsetY.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 520f))
                                        }
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch {
                                    dragOffsetY.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f))
                                }
                            },
                            onVerticalDrag = { _, dragAmount ->
                                if (!isDismissing) {
                                    val next = (dragOffsetY.value + dragAmount).coerceIn(-160f, 120f)
                                    scope.launch { dragOffsetY.snapTo(next) }
                                }
                            },
                        )
                    }.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
        ) {
            // 1. REAL 60fps Kawarp AGSL DynamicAppBackdrop
            DynamicAppBackdrop(
                artwork = artworkBitmap,
                palette = seedPalette,
                enabled = true,
                isPlaying = isPlaying,
                animationsDisabled = false,
                beatPulse = beatPulse,
                modifier = Modifier.fillMaxSize(),
            )

            // Subtle top-to-bottom contrast veil matching the native HyperIsland snapshot
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops =
                                    arrayOf(
                                        0.0f to Color(0x10000000),
                                        0.55f to Color(0x1A000000),
                                        1.0f to Color(0x5A000000),
                                    ),
                            ),
                        ),
            )

            // 2. Compact island layout: Header + REAL 120fps LyricsV2 + Scrubber + Transport + Handle
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 7.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(
                        model = mediaMetadata?.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Color(0x26FFFFFF)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mediaMetadata?.title ?: "ArchiveTune",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text =
                                mediaMetadata?.artists
                                    ?.joinToString(", ") { it.name }
                                    .orEmpty(),
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = onOpenFullApp,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.queue_music),
                            contentDescription = "Open ArchiveTune",
                            tint = Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { requestDismiss() },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.close),
                            contentDescription = "Close",
                            tint = Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                // REAL 120fps LyricsV2 composable with full spring/word/letter/blur/interlude animations
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                ) {
                    if (playerConnection != null) {
                        LyricsV2(
                            sliderPositionProvider = { null },
                            lyricsSyncOffset = 0,
                            preparedLyrics = preparedLyrics,
                            textColorOverride = Color.White,
                            lyricsTextSizeOverride = if (isExpanded) 20f else 15.5f,
                            lyricsLineSpacingOverride = if (isExpanded) 0.9f else 0.55f,
                            fadingEdgeVerticalOverride = if (isExpanded) 28.dp else 14.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                LinearProgressIndicator(
                    progress = { progressFraction },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.28f),
                )

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val liked = currentSong?.song?.liked == true
                    IconButton(
                        onClick = { playerConnection?.toggleLike() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            painter = painterResource(if (liked) R.drawable.favorite else R.drawable.favorite_border),
                            contentDescription = "Like",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = { playerConnection?.seekToPrevious() },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.skip_previous),
                            contentDescription = "Previous",
                            tint = Color.White,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            playerConnection?.player?.let { p ->
                                if (p.isPlaying) p.pause() else p.play()
                            }
                        },
                        modifier =
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.20f)),
                    ) {
                        Icon(
                            painter = painterResource(if (isPlaying) R.drawable.pause else R.drawable.play),
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                    IconButton(
                        onClick = { playerConnection?.seekToNext() },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.skip_next),
                            contentDescription = "Next",
                            tint = Color.White,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                }

                // Tappable / draggable bottom pill handle (toggles compact 248dp <-> expanded 420dp)
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { isExpanded = !isExpanded },
                            ).padding(top = 3.dp, bottom = 1.dp, start = 24.dp, end = 24.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .width(36.dp)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.36f)),
                    )
                }
            }
        }
    }
}
