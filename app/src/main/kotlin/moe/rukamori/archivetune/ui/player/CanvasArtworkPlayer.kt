/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.rukamori.archivetune.ui.player

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import moe.rukamori.archivetune.canvas.CanvasSource
import moe.rukamori.archivetune.canvas.CanvasNetworkAccess
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.utils.StreamClientUtils
import okhttp3.OkHttpClient
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.SocketAddress
import java.util.Locale

private const val CanvasPlaybackStallCheckIntervalMs = 1_000L
private const val CanvasPlaybackStallTimeoutMs = 5_000L
private const val CanvasHlsCacheMaxBytes = 64L * 1024L * 1024L

internal val LocalCanvasPlaybackAllowed = compositionLocalOf { true }

private object CanvasPlaybackSharedResources {
    val baseOkHttpClient: OkHttpClient by lazy { OkHttpClient() }

    @Volatile
    private var hlsCache: SimpleCache? = null

    fun getHlsCache(context: Context): SimpleCache? {
        hlsCache?.let { return it }
        return synchronized(this) {
            hlsCache ?: runCatching {
                val appContext = context.applicationContext
                val cacheDir = File(appContext.cacheDir, "canvas_hls_cache").apply { mkdirs() }
                SimpleCache(
                    cacheDir,
                    LeastRecentlyUsedCacheEvictor(CanvasHlsCacheMaxBytes),
                    StandaloneDatabaseProvider(appContext),
                )
            }.onFailure { error ->
                Timber.tag(CanvasPlaybackLogTag).w(error, "Failed to initialize canvas HLS cache")
            }.getOrNull()?.also { hlsCache = it }
        }
    }
}

@Composable
internal fun CanvasArtworkPlayer(
    source: CanvasSource?,
    primaryUrl: String?,
    fallbackUrl: String?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    onFrameCaptured: ((Bitmap?) -> Unit)? = null,
) {
    val frameCallback by rememberUpdatedState(onFrameCaptured)
    val provider = source ?: return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val primary = primaryUrl?.trim()?.takeIf { it.isNotBlank() }
    val fallback =
        fallbackUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.takeUnless { it == primary }
    val initial = primary ?: fallback ?: return
    var currentUrl by remember(initial) { mutableStateOf(initial) }
    var isVideoReady by remember(initial) { mutableStateOf(false) }
    var hasPlaybackFailed by remember(initial) { mutableStateOf(false) }
    val canvasPlaybackAllowed = LocalCanvasPlaybackAllowed.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val effectivePlay = isPlaying && canvasPlaybackAllowed && isStarted
    val shouldPlay by rememberUpdatedState(effectivePlay)

    val okHttpClient =
        remember(provider) {
            val streamProxy = YouTube.streamOkHttpProxy
            CanvasPlaybackSharedResources.baseOkHttpClient
                .newBuilder()
                .proxySelector(CanvasPlaybackProxySelector(streamProxy))
                .addInterceptor { chain -> CanvasNetworkAccess.intercept(chain, provider) }
                .addInterceptor { chain ->
                    val request = chain.request()
                    val host = request.url.host
                    val isYouTubeMediaHost = host.isYouTubeMediaHost()

                    if (!isYouTubeMediaHost) {
                        return@addInterceptor chain.proceed(
                            request
                                .newBuilder()
                                .header("User-Agent", CanvasPlaybackUserAgent)
                                .build(),
                        )
                    }

                    val requestProfile = StreamClientUtils.resolveRequestProfile(request.url)
                    chain.proceed(
                        StreamClientUtils
                            .applyRequestProfile(
                                request.newBuilder(),
                                requestProfile,
                            ).build(),
                    )
                }.build()
        }
    val mediaSourceFactory =
        remember(context, okHttpClient) {
            val upstreamFactory =
                DefaultDataSource.Factory(
                    context,
                    OkHttpDataSource.Factory(okHttpClient),
                )
            val cache = CanvasPlaybackSharedResources.getHlsCache(context)
            val dataSourceFactory =
                if (cache != null) {
                    CacheDataSource
                        .Factory()
                        .setCache(cache)
                        .setUpstreamDataSourceFactory(upstreamFactory)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                } else {
                    upstreamFactory
                }
            DefaultMediaSourceFactory(dataSourceFactory)
        }
    val renderersFactory =
        remember(context) {
            DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        }
    val exoPlayer =
        remember(initial, mediaSourceFactory, renderersFactory) {
            ExoPlayer
                .Builder(context)
                .setMediaSourceFactory(mediaSourceFactory)
                .setRenderersFactory(renderersFactory)
                .build()
                .apply {
                    trackSelectionParameters =
                        trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ONE
                    playWhenReady = effectivePlay
                }
        }

    LaunchedEffect(effectivePlay, exoPlayer) {
        if (hasPlaybackFailed || !effectivePlay) {
            exoPlayer.pause()
        } else {
            exoPlayer.setCanvasPlayback(true)
        }
    }

    LaunchedEffect(currentUrl, effectivePlay, primary, fallback, exoPlayer) {
        if (!effectivePlay || fallback.isNullOrBlank() || currentUrl != primary) return@LaunchedEffect

        var lastPosition = exoPlayer.currentPosition
        var stalledForMs = 0L

        while (isActive && effectivePlay && currentUrl == primary) {
            delay(CanvasPlaybackStallCheckIntervalMs)

            val currentPosition = exoPlayer.currentPosition
            val playbackState = exoPlayer.playbackState
            val positionAdvanced = currentPosition != lastPosition
            val isActivelyRendering =
                playbackState == Player.STATE_READY &&
                    exoPlayer.isPlaying &&
                    positionAdvanced

            stalledForMs =
                if (isActivelyRendering) {
                    0L
                } else {
                    stalledForMs + CanvasPlaybackStallCheckIntervalMs
                }

            if (stalledForMs >= CanvasPlaybackStallTimeoutMs) {
                currentUrl = fallback
                isVideoReady = false
                return@LaunchedEffect
            }

            lastPosition = currentPosition
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isStarted = true
                    if (!hasPlaybackFailed && exoPlayer.playerError == null) {
                        exoPlayer.prepare()
                        exoPlayer.setCanvasPlayback(shouldPlay)
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    isStarted = false
                    exoPlayer.stop()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(exoPlayer, primary, fallback) {
        val listener =
            object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    Timber.tag(CanvasPlaybackLogTag).w(error, "Canvas playback failed")
                    hasPlaybackFailed = true
                    isVideoReady = false
                    frameCallback?.invoke(null)
                    val next =
                        when (currentUrl) {
                            primary -> fallback?.takeIf { it != currentUrl }
                            else -> null
                        }
                    if (!next.isNullOrBlank()) {
                        currentUrl = next
                    } else {
                        exoPlayer.stop()
                    }
                }

                override fun onRenderedFirstFrame() {
                    isVideoReady = true
                    if (isStarted && shouldPlay && !hasPlaybackFailed && exoPlayer.playerError == null) {
                        exoPlayer.setCanvasPlayback(isPlaying = true)
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!isStarted || !shouldPlay || hasPlaybackFailed || exoPlayer.playerError != null) return
                    exoPlayer.setCanvasPlayback(isPlaying = true)
                }

                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) {
                    if (isStarted && shouldPlay && !playWhenReady && !hasPlaybackFailed && exoPlayer.playerError == null) {
                        exoPlayer.setCanvasPlayback(isPlaying = true)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isStarted && shouldPlay && !isPlaying && !hasPlaybackFailed && exoPlayer.playerError == null) {
                        exoPlayer.setCanvasPlayback(isPlaying = true)
                    }
                }
            }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    LaunchedEffect(currentUrl, exoPlayer) {
        val normalized = currentUrl.trim()
        isVideoReady = false
        hasPlaybackFailed = false
        frameCallback?.invoke(null)
        val lowercaseUrl = normalized.lowercase(Locale.ROOT)
        val mimeType =
            when {
                lowercaseUrl.contains("m3u8") -> MimeTypes.APPLICATION_M3U8
                lowercaseUrl.contains("mp4") -> MimeTypes.VIDEO_MP4
                primary != null && currentUrl == primary -> MimeTypes.APPLICATION_M3U8
                fallback != null && currentUrl == fallback -> MimeTypes.VIDEO_MP4
                else -> MimeTypes.APPLICATION_M3U8
            }

        val mediaItem =
            MediaItem
                .Builder()
                .setUri(normalized)
                .setMimeType(mimeType)
                .build()

        exoPlayer.stop()
        exoPlayer.setMediaItem(mediaItem)
        if (isStarted) {
            exoPlayer.prepare()
            exoPlayer.setCanvasPlayback(shouldPlay)
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (isVideoReady) 1f else 0f,
        animationSpec = tween(durationMillis = 300),
        label = "canvasAlpha",
    )

    if (onFrameCaptured != null) {
        key(exoPlayer, currentUrl) {
            AndroidView(
                factory = { viewContext ->
                    CanvasSnapshotView(viewContext).apply {
                        bind(exoPlayer) { bitmap ->
                            if (!hasPlaybackFailed) frameCallback?.invoke(bitmap)
                        }
                    }
                },
                onRelease = { it.release() },
                modifier = modifier.alpha(alpha),
            )
        }
    } else ContentFrame(
        player = exoPlayer,
        surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
        contentScale = resizeMode.toContentScale(),
        keepContentOnReset = false,
        shutter = {},
        modifier = modifier.alpha(alpha),
    )
}

private fun Int.toContentScale(): ContentScale =
    when (this) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> ContentScale.Crop

        AspectRatioFrameLayout.RESIZE_MODE_FILL -> ContentScale.FillBounds

        AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH,
        AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT,
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        -> ContentScale.Fit

        else -> ContentScale.Fit
    }

private fun ExoPlayer.setCanvasPlayback(isPlaying: Boolean) {
    if (isPlaying) {
        if (playbackState == Player.STATE_ENDED) seekTo(0)
        if (playbackState == Player.STATE_IDLE && mediaItemCount > 0) prepare()
        play()
    } else {
        pause()
    }
}

private class CanvasPlaybackProxySelector(streamProxy: Proxy) : ProxySelector() {
    private val directRoute = listOf(Proxy.NO_PROXY)
    private val streamRoute = listOf(streamProxy)

    override fun select(uri: URI): List<Proxy> =
        if (uri.host.orEmpty().isYouTubeMediaHost()) streamRoute else directRoute

    override fun connectFailed(uri: URI, socketAddress: SocketAddress, error: IOException) {
        Timber.tag(CanvasPlaybackLogTag).w(error, "Canvas proxy connection failed for %s", uri.host)
    }
}

private fun String.isYouTubeMediaHost(): Boolean =
    isHostOrSubdomainOf("googlevideo.com") ||
        isHostOrSubdomainOf("googleusercontent.com") ||
        isHostOrSubdomainOf("youtube.com") ||
        isHostOrSubdomainOf("youtube-nocookie.com") ||
        isHostOrSubdomainOf("ytimg.com")

private fun String.isHostOrSubdomainOf(domain: String): Boolean = this == domain || endsWith(".$domain")

private const val CanvasPlaybackLogTag = "CanvasPlayback"
private const val CanvasPlaybackUserAgent =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0 Mobile Safari/537.36"
