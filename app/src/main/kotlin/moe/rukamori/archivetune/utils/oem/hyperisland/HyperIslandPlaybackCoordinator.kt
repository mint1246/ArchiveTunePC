/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.db.entities.FormatEntity
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.lyrics.PrepareLyricsUseCase
import moe.rukamori.archivetune.lyrics.PreparedLyrics
import moe.rukamori.archivetune.lyrics.ai.AndroidLyricsAligner
import moe.rukamori.archivetune.lyrics.ai.AndroidLyricsAlignmentState
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.playback.MusicService
import moe.rukamori.archivetune.playback.SleepTimerSnapshot
import moe.rukamori.archivetune.together.TogetherRole
import moe.rukamori.archivetune.together.TogetherSessionState
import timber.log.Timber

/**
 * Coordinates all playback-scoped Xiaomi HyperIsland (HyperOS 3/4+) and Android 16/17 Live Update
 * surfaces owned by [MusicService]:
 *
 * - Feature 1 & 7: Now Playing + Expanded Live Synced Lyrics with Dynamic Artwork Background
 * - Feature 2: Sleep Timer native countdown island (+5m / End of track / Cancel)
 * - Feature 4: Music Together Party island (live listener count, sync status, transient events, Leave)
 * - Feature 6: On-Device AI Tasks island (CTC lyrics alignment + lyrics translation progress)
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class HyperIslandPlaybackCoordinator(
    private val service: MusicService,
    private val player: Player,
    private val scope: CoroutineScope,
    private val currentMediaMetadata: StateFlow<MediaMetadata?>,
    private val currentSong: StateFlow<Song?>,
    private val currentFormat: Flow<FormatEntity?>,
    private val sleepTimerState: StateFlow<SleepTimerSnapshot>,
    private val togetherSessionState: StateFlow<TogetherSessionState>,
    private val prepareLyricsUseCase: PrepareLyricsUseCase,
    private val androidLyricsAligner: AndroidLyricsAligner,
    private val aiTaskTracker: HyperIslandAiTaskTracker,
) : AutoCloseable {
    private val notificationManager = NotificationManagerCompat.from(service)
    private val powerManager = service.getSystemService(PowerManager::class.java)
    private val isSupportedDevice: Boolean =
        HyperIslandEnvironment.inspect(service).let { status ->
            status.supportsNativeHyperIsland || status.supportsAndroidLiveUpdates
        }
    private val prefsFlow = MutableStateFlow(HyperIslandPreferences())
    private val preparedLyricsFlow = MutableStateFlow<PreparedLyrics?>(null)
    private val currentFormatState = MutableStateFlow<FormatEntity?>(null)

    private var cachedArtworkTheme: HyperIslandArtworkTheme? = null
    private var artworkLoadJob: Job? = null
    private var lyricsSyncTickerJob: Job? = null
    private var lastPostedNowPlayingKey: String? = null
    private var lastPostedBroadcastLine: String? = null
    private var lastAlignerWasActive: Boolean = false
    private var lastAlignerMediaId: String? = null
    private var lastReplaceStockMediaMode: Boolean = false
    private var screenReceiverRegistered: Boolean = false

    private val screenStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (!isSupportedDevice) return
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        lyricsSyncTickerJob?.cancel()
                        lyricsSyncTickerJob = null
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        refreshNowPlaying(force = false)
                        restartLyricsTicker()
                    }
                }
            }
        }

    private val jobs = mutableListOf<Job>()

    fun start() {
        if (!isSupportedDevice) {
            Timber.tag(TAG).d("HyperIsland/Live Updates unsupported on this device; coordinator disabled")
            return
        }
        ensureNotificationChannel(service)
        registerScreenReceiver()

        // 1. Observe HyperIsland preferences
        jobs +=
            scope.launch {
                HyperIslandPreferences.observe(service).collect { prefs ->
                    val replaceModeChanged =
                        (prefs.enabled && prefs.nowPlayingEnabled && prefs.replaceStockMediaNotification) !=
                            lastReplaceStockMediaMode
                    prefsFlow.value = prefs
                    if (!prefs.enabled) {
                        HyperIslandMediaExtrasBridge.clear()
                        cancelAllIslands()
                        if (lastReplaceStockMediaMode) {
                            lastReplaceStockMediaMode = false
                            service.refreshMediaNotificationForHyperIsland()
                        }
                    } else {
                        val wantsReplace = prefs.nowPlayingEnabled && prefs.replaceStockMediaNotification
                        lastReplaceStockMediaMode = wantsReplace
                        if (!wantsReplace) {
                            HyperIslandMediaExtrasBridge.updateSingleIslandMode(false, null)
                        }
                        refreshNowPlaying(force = true)
                        if (replaceModeChanged) {
                            service.refreshMediaNotificationForHyperIsland()
                        }
                        restartLyricsTicker()
                        refreshSleepTimer(sleepTimerState.value)
                        refreshParty(togetherSessionState.value)
                        refreshAiTasks()
                    }
                }
            }

        // 2. Observe current track metadata -> load artwork theme + observe prepared lyrics
        jobs +=
            scope.launch {
                currentMediaMetadata
                    .distinctUntilChanged { a, b ->
                        a?.id == b?.id && a?.thumbnailUrl == b?.thumbnailUrl && a?.title == b?.title
                    }.collectLatest { metadata ->
                        if (metadata == null) {
                            preparedLyricsFlow.value = null
                            cancelNowPlayingIsland()
                            return@collectLatest
                        }
                        loadArtworkThemeAsync(metadata)
                        refreshNowPlaying(force = true)
                    }
            }

        // 3. Observe prepared lyrics for current track
        jobs +=
            scope.launch {
                currentMediaMetadata
                    .flatMapLatest { metadata ->
                        if (metadata == null) {
                            flowOf(Result.success<PreparedLyrics?>(null))
                        } else {
                            val durationMs =
                                (metadata.duration * 1000L).takeIf { it > 0L }
                                    ?: player.duration.takeIf { it > 0L }
                                    ?: 0L
                            prepareLyricsUseCase.observe(metadata.id, durationMs)
                        }
                    }.collect { result ->
                        preparedLyricsFlow.value = result.getOrNull()
                        refreshNowPlaying(force = true)
                        restartLyricsTicker()
                    }
            }

        // 4. Observe liked state & audio format changes
        jobs +=
            scope.launch {
                currentSong
                    .distinctUntilChanged { a, b -> a?.id == b?.id && a?.song?.liked == b?.song?.liked }
                    .collect {
                        refreshNowPlaying(force = false)
                    }
            }
        jobs +=
            scope.launch {
                currentFormat.collect { fmt ->
                    currentFormatState.value = fmt
                    refreshNowPlaying(force = false)
                }
            }

        // 5. Observe Sleep Timer (Feature 2)
        jobs +=
            scope.launch {
                sleepTimerState.collect { snapshot ->
                    refreshSleepTimer(snapshot)
                }
            }

        // 6. Observe Music Together Party (Feature 4)
        jobs +=
            scope.launch {
                togetherSessionState.collect { state ->
                    refreshParty(state)
                }
            }

        // 7. Observe On-Device AI Tasks (Feature 6: CTC Alignment + Lyrics Translation)
        jobs +=
            scope.launch {
                androidLyricsAligner.state.collect { state ->
                    handleAlignerState(state)
                }
            }
        jobs +=
            scope.launch {
                aiTaskTracker.state.collect {
                    refreshAiTasks()
                }
            }
    }

    fun onPlaybackStateOrPositionChanged() {
        if (!isSupportedDevice) return
        refreshNowPlaying(force = false)
        restartLyricsTicker()
    }

    fun showTransientPartyEvent(
        title: String,
        message: String,
    ) {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        if (!prefs.enabled || !prefs.partyEnabled) return
        val sessionState = togetherSessionState.value
        val activeMembers = countPartyMembers(sessionState)
        val payload =
            HyperIslandPayloadBuilder(
                business = "archivetune_party",
                ticker = "$title: $message",
            ).setEnableFloat(true)
                .setPriority(3)
                .setHighlightColor(IslandSemanticTone.SUCCESS.fallbackHex)
                .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                .setSmallIsland(
                    picKey = "party",
                    title = if (activeMembers > 0) "$activeMembers live" else title,
                ).setBigIsland(
                    left = IslandTextSlot(title = title, content = message, picKey = "party"),
                    right =
                        IslandTextSlot(
                            title = if (activeMembers > 0) "$activeMembers live" else "Party",
                            showHighlightColor = true,
                        ),
                ).setBaseInfo(
                    title = title,
                    content = message,
                    picKey = "party",
                ).addPicture(IslandPictureAsset.fromResource(service, "party", R.drawable.multi_user))
                .setLiveUpdateFallback(
                    shortText = if (activeMembers > 0) "$activeMembers live" else "Party",
                    tone = IslandSemanticTone.SUCCESS,
                )

        val builder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.multi_user)
                .setContentTitle(title)
                .setContentText(message)
                .setOngoing(activeMembers > 0)
                .setOnlyAlertOnce(false)
                .setSilent(true)
                .setContentIntent(openRoutePendingIntent("settings/music_together", REQUEST_CODE_OPEN_PARTY))

        payload.applyTo(builder, includeCustomRemoteViews = false)
        postSafely(NOTIFICATION_ID_PARTY, builder.build())
    }

    override fun close() {
        unregisterScreenReceiver()
        jobs.forEach { it.cancel() }
        jobs.clear()
        artworkLoadJob?.cancel()
        lyricsSyncTickerJob?.cancel()
        lyricsSyncTickerJob = null
        if (isSupportedDevice) {
            cancelAllIslands()
        }
        HyperIslandMediaExtrasBridge.clear()
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
        runCatching {
            ContextCompat.registerReceiver(
                service,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiverRegistered = true
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        runCatching { service.unregisterReceiver(screenStateReceiver) }
    }

    // ── Feature 1 & 7: Now Playing + Expanded Live Synced Lyrics + Dynamic Background ──

    private fun loadArtworkThemeAsync(metadata: MediaMetadata) {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        val artworkUrl = metadata.thumbnailUrl
        val cacheKey = "${metadata.id}|${artworkUrl.orEmpty()}|${prefs.playerBackgroundStyle.name}"
        if (cachedArtworkTheme?.cacheKey == cacheKey) return

        artworkLoadJob?.cancel()
        artworkLoadJob =
            scope.launch(Dispatchers.IO) {
                try {
                    if (artworkUrl.isNullOrBlank()) {
                        cachedArtworkTheme = null
                        return@launch
                    }
                    val request =
                        ImageRequest
                            .Builder(service)
                            .data(Uri.parse(artworkUrl))
                            .size(512)
                            .allowHardware(false)
                            .build()
                    val result = service.imageLoader.execute(request) as? SuccessResult ?: return@launch
                    val bitmap = result.image.toBitmap()
                    val theme =
                        HyperIslandDynamicBackdropRenderer.render(
                            cacheKey = cacheKey,
                            sourceBitmap = bitmap,
                            backgroundStyle = prefs.playerBackgroundStyle,
                        )
                    withContext(Dispatchers.Main) {
                        cachedArtworkTheme = theme
                        refreshNowPlaying(force = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Timber.tag(TAG).d(t, "Unable to render HyperIsland artwork theme")
                }
            }
    }

    private fun restartLyricsTicker() {
        lyricsSyncTickerJob?.cancel()
        lyricsSyncTickerJob = null
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        if (!prefs.enabled || (!prefs.nowPlayingEnabled && !prefs.statusBarLyricsBroadcast)) return
        if (!player.isPlaying) return
        if (runCatching { powerManager?.isInteractive == false }.getOrDefault(false)) return

        lyricsSyncTickerJob =
            scope.launch {
                while (isActive && player.isPlaying) {
                    val screenOn = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
                    if (!screenOn) break
                    val currentPrefs = prefsFlow.value
                    val prepared = preparedLyricsFlow.value
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    val matched =
                        HyperIslandLyricsMatcher.matchActiveLine(
                            preparedLyrics = prepared,
                            positionMs = posMs,
                            showTranslationOrNextLine = currentPrefs.showTranslationOrNextLine,
                            instrumentalPlaceholder = service.getString(R.string.hyper_island_instrumental),
                        )
                    val speed = player.playbackParameters.speed.coerceIn(0.25f, 4f)

                    // Zero refresh spam! Native Chronometer ticks elapsed time automatically;
                    // wake strictly on lyric line transitions (or gently every 10s when no synced lyrics).
                    val delayMs =
                        if (currentPrefs.expandedLyricsEnabled && matched?.nextTransitionMs != null) {
                            val rawUntilNext = ((matched.nextTransitionMs - posMs - 150L) / speed).toLong()
                            rawUntilNext.coerceIn(MIN_LYRIC_TICK_MS, MAX_LYRIC_WAIT_MS)
                        } else {
                            NO_LYRICS_PROGRESS_TICK_MS
                        }

                    delay(delayMs)
                    if (isActive && player.isPlaying) {
                        val stillOn = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
                        if (stillOn) {
                            refreshNowPlaying(force = false)
                        } else {
                            break
                        }
                    }
                }
            }
    }

    private fun refreshNowPlaying(force: Boolean) {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        val metadata = currentMediaMetadata.value
        if (!prefs.enabled || metadata == null) {
            cancelNowPlayingIsland()
            HyperIslandMediaExtrasBridge.clear()
            return
        }

        val isPlaying = player.isPlaying
        val durationMs =
            player.duration.takeIf { it > 0L }
                ?: (metadata.duration * 1000L).takeIf { it > 0L }
                ?: 0L
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val progressPercent =
            if (durationMs > 0L) {
                ((positionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
            } else {
                0
            }

        val lyricSnapshot =
            if (prefs.expandedLyricsEnabled || prefs.statusBarLyricsBroadcast) {
                HyperIslandLyricsMatcher.matchActiveLine(
                    preparedLyrics = preparedLyricsFlow.value,
                    positionMs = positionMs,
                    showTranslationOrNextLine = prefs.showTranslationOrNextLine,
                    instrumentalPlaceholder = service.getString(R.string.hyper_island_instrumental),
                )
            } else {
                null
            }

        // Optional Flyme / SuperLyric / HyperLyric status-bar lyrics compatibility broadcast
        if (prefs.statusBarLyricsBroadcast) {
            val lineToEmit = lyricSnapshot?.takeUnless { it.isInstrumental }?.primaryLine
            if (isPlaying && !lineToEmit.isNullOrBlank()) {
                emitStatusBarLyricTickerIfChanged(lineToEmit)
            } else if (!isPlaying) {
                cancelSafely(NOTIFICATION_ID_STATUSBAR_LYRIC)
                lastPostedBroadcastLine = null
            }
        } else if (lastPostedBroadcastLine != null) {
            cancelSafely(NOTIFICATION_ID_STATUSBAR_LYRIC)
            lastPostedBroadcastLine = null
        }

        if (!prefs.nowPlayingEnabled) {
            cancelNowPlayingIsland()
            HyperIslandMediaExtrasBridge.clear()
            return
        }

        val theme = cachedArtworkTheme?.takeIf { it.cacheKey.startsWith("${metadata.id}|") }
        val accentHex =
            if (prefs.dynamicBackgroundEnabled) {
                theme?.highlightColorHex ?: IslandSemanticTone.NEUTRAL.fallbackHex
            } else {
                IslandSemanticTone.NEUTRAL.fallbackHex
            }
        val artistText =
            metadata.artists
                .joinToString(", ") { it.name }
                .ifBlank { metadata.album?.title.orEmpty() }
                .ifBlank { service.getString(R.string.app_name) }
        val liked = currentSong.value?.song?.liked == true
        val badge =
            HyperIslandLyricsMatcher.buildPlaybackBadge(
                format = currentFormatState.value,
                speed = player.playbackParameters.speed,
                pitchMultiplier = player.playbackParameters.pitch,
            )

        val hasSyncedLyrics = prefs.expandedLyricsEnabled && lyricSnapshot != null && lyricSnapshot.nextTransitionMs != null
        // Avoid redundant notification posts: when synced lyrics are active, DO NOT re-post on progress% ticks!
        val visualKey =
            buildString {
                append(metadata.id).append('|')
                append(isPlaying).append('|')
                append(liked).append('|')
                if (!hasSyncedLyrics) {
                    append(progressPercent / 4).append('|')
                }
                append(badge.orEmpty()).append('|')
                append(lyricSnapshot?.lineIndex ?: -99).append('|')
                append(lyricSnapshot?.primaryLine.orEmpty()).append('|')
                append(lyricSnapshot?.secondaryLine.orEmpty()).append('|')
                append(theme?.cacheKey.orEmpty()).append('|')
                append(prefs.dynamicBackgroundEnabled).append('|')
                append(prefs.expandedLyricsEnabled)
            }
        if (!force && visualKey == lastPostedNowPlayingKey) return
        lastPostedNowPlayingKey = visualKey

        val expandedPrimary =
            if (prefs.expandedLyricsEnabled && lyricSnapshot != null) {
                lyricSnapshot.primaryLine
            } else {
                metadata.title
            }
        val expandedSecondary =
            if (prefs.expandedLyricsEnabled && lyricSnapshot != null) {
                lyricSnapshot.secondaryLine ?: "${metadata.title} · $artistText"
            } else {
                artistText
            }

        val playPauseAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, if (isPlaying) R.drawable.pause else R.drawable.play),
                    if (isPlaying) "Pause" else "Play",
                    serviceActionPendingIntent(ACTION_PLAY_PAUSE, REQUEST_CODE_PLAY_PAUSE),
                ).build()
        val prevAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.skip_previous),
                    "Previous",
                    serviceActionPendingIntent(ACTION_SKIP_PREV, REQUEST_CODE_SKIP_PREV),
                ).build()
        val nextAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.skip_next),
                    "Next",
                    serviceActionPendingIntent(ACTION_SKIP_NEXT, REQUEST_CODE_SKIP_NEXT),
                ).build()
        val likeAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(
                        service,
                        if (liked) R.drawable.favorite else R.drawable.favorite_border,
                    ),
                    "Like",
                    serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_TOGGLE_LIKE, REQUEST_CODE_LIKE),
                ).build()

        // Build compact, zero-clipping native HyperIsland RemoteViews (1:1 GPU Kawarp + crisp QHD+ lyrics + Chronometer)
        val liveOverlayIntent = openLiveOverlayPendingIntent(REQUEST_CODE_OPEN_LIVE_OVERLAY)
        val expandedRemoteViews =
            buildExpandedLyricsRemoteViews(
                context = service,
                title = metadata.title,
                artist = artistText,
                badge = badge,
                activeLyric = expandedPrimary,
                secondaryLyric = lyricSnapshot?.secondaryLine,
                isInstrumental = lyricSnapshot?.isInstrumental == true,
                showLyricsSection = prefs.expandedLyricsEnabled && lyricSnapshot != null,
                dynamicBackgroundEnabled = prefs.dynamicBackgroundEnabled,
                artworkTheme = theme,
                positionMs = positionMs,
                durationMs = durationMs,
                progressPercent = progressPercent,
                isPlaying = isPlaying,
                liked = liked,
                likeIntent = serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_TOGGLE_LIKE, REQUEST_CODE_LIKE),
                prevIntent = serviceActionPendingIntent(ACTION_SKIP_PREV, REQUEST_CODE_SKIP_PREV),
                playPauseIntent = serviceActionPendingIntent(ACTION_PLAY_PAUSE, REQUEST_CODE_PLAY_PAUSE),
                nextIntent = serviceActionPendingIntent(ACTION_SKIP_NEXT, REQUEST_CODE_SKIP_NEXT),
                liveOverlayIntent = liveOverlayIntent,
            )

        val nowEpochMs = System.currentTimeMillis()
        val bigPillTimer =
            if (isPlaying) {
                if (durationMs > 0L) {
                    val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
                    IslandTimerSpec.countDown(
                        targetEpochMs = nowEpochMs + remainingMs,
                        totalDurationMs = durationMs,
                    )
                } else {
                    IslandTimerSpec.countUp(startEpochMs = (nowEpochMs - positionMs).coerceAtLeast(0L))
                }
            } else {
                null
            }

        val payload =
            HyperIslandPayloadBuilder(
                business = "archivetune_music",
                ticker =
                    if (prefs.expandedLyricsEnabled && lyricSnapshot != null && !lyricSnapshot.isInstrumental) {
                        lyricSnapshot.primaryLine
                    } else {
                        "${metadata.title} - $artistText"
                    },
            ).setUpdatable(true)
                .setEnableFloat(false)
                .setPriority(2)
                .setHighlightColor(accentHex)
                .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                .setMediaShareData(title = metadata.title, content = artistText)
                .setTickerPic("artwork")
                .setAod(title = metadata.title, picKey = "artwork")
                // Split collapsed pill: rounded album art + circular progress ring in dynamic cover color
                .setSmallIsland(
                    picKey = "artwork",
                    progress =
                        IslandProgressSpec(
                            progress = progressPercent,
                            colorHex = accentHex,
                            bgColorHex = "#38FFFFFF",
                        ),
                )
                // Main minimized pill around punch-hole: album art + song title on left,
                // live native ticking remaining/elapsed timer on right (or "Paused" when paused)
                .setBigIsland(
                    left =
                        IslandTextSlot(
                            title = metadata.title,
                            content = artistText,
                            picKey = "artwork",
                        ),
                    right =
                        if (bigPillTimer == null) {
                            IslandTextSlot(
                                title = "Paused",
                                showHighlightColor = true,
                            )
                        } else {
                            null
                        },
                    rightTimer = bigPillTimer,
                )
                // Expanded Focus Card structured template (HyperOS 4+ native card + dynamic bgInfo)
                .setBaseInfo(
                    title = metadata.title,
                    content = artistText,
                    subContent = badge,
                    picKey = "artwork",
                ).setHighlightInfo(
                    title = expandedPrimary,
                    content = expandedSecondary,
                    subContent = badge,
                    picKey = "artwork",
                ).apply {
                    if (!expandedSecondary.isNullOrBlank()) {
                        setHintInfo(title = expandedSecondary)
                    }
                    setLinearProgress(
                        IslandProgressSpec(
                            progress = progressPercent,
                            colorHex = accentHex,
                            bgColorHex = "#38FFFFFF",
                        ),
                    )
                    if (prefs.dynamicBackgroundEnabled && theme != null) {
                        setBackground(
                            IslandBackgroundSpec(
                                bgColorHex = theme.bgColorHex,
                                bgColorDarkHex = theme.bgColorDarkHex,
                                picBgKey = "bg",
                                picBgDarkKey = "bg",
                            ),
                        )
                        addPicture(IslandPictureAsset.fromBitmap("bg", theme.dynamicBackdrop))
                    }
                    if (theme != null) {
                        addPicture(IslandPictureAsset.fromBitmap("artwork", theme.roundedArtwork))
                    } else {
                        addPicture(IslandPictureAsset.fromResource(service, "artwork", R.drawable.music_note))
                    }
                    addPicture(IslandPictureAsset.fromResource(service, "prev", R.drawable.skip_previous))
                    addPicture(
                        IslandPictureAsset.fromResource(
                            service,
                            "playpause",
                            if (isPlaying) R.drawable.pause else R.drawable.play,
                        ),
                    )
                    addPicture(IslandPictureAsset.fromResource(service, "next", R.drawable.skip_next))
                    addPicture(
                        IslandPictureAsset.fromResource(
                            service,
                            "like",
                            if (liked) R.drawable.favorite else R.drawable.favorite_border,
                        ),
                    )
                    addAction(IslandActionSpec(key = "like", notificationAction = likeAction, iconPicKey = "like"))
                    addAction(IslandActionSpec(key = "prev", notificationAction = prevAction, iconPicKey = "prev"))
                    addAction(
                        IslandActionSpec(
                            key = "playpause",
                            notificationAction = playPauseAction,
                            iconPicKey = "playpause",
                            bgColorHex = accentHex,
                        ),
                    )
                    addAction(IslandActionSpec(key = "next", notificationAction = nextAction, iconPicKey = "next"))
                    setCustomExpandedRemoteViews(expandedRemoteViews)
                    setLiveUpdateFallback(
                        shortText = if (isPlaying) "$progressPercent%" else "Paused",
                        tone = IslandSemanticTone.NEUTRAL,
                        promote = isPlaying,
                    )
                }

        val notifBuilder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.small_icon)
                .setContentTitle(expandedPrimary)
                .setContentText(expandedSecondary)
                .setSubText(badge ?: artistText)
                .setOngoing(isPlaying)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setContentIntent(openMainActivityPendingIntent(REQUEST_CODE_OPEN_PLAYER))
                .setCustomBigContentView(expandedRemoteViews)
                .apply {
                    theme?.roundedArtwork?.let { setLargeIcon(it) }
                }

        payload.applyTo(notifBuilder, includeHyperIslandExtras = true, includeCustomRemoteViews = true)
        val builtNotification = notifBuilder.build()

        if (prefs.replaceStockMediaNotification) {
            // Single-island mode: publish directly into Media3's slot (id=888) WITHOUT MediaStyle
            // so HyperOS never creates a duplicate stock media island!
            HyperIslandMediaExtrasBridge.updateMediaExtension(null)
            HyperIslandMediaExtrasBridge.updateSingleIslandMode(
                replaceStockMedia = true,
                replacementNotification = builtNotification,
            )
            cancelSafely(NOTIFICATION_ID_NOW_PLAYING)
            postSafely(MusicService.NOTIFICATION_ID, builtNotification)
        } else {
            // Dual mode: enrich stock MediaStyle notification with miui.focus.param.media + post companion island
            HyperIslandMediaExtrasBridge.updateSingleIslandMode(false, null)
            HyperIslandMediaExtrasBridge.updateMediaExtension(payload.buildMediaExtensionJson())
            postSafely(NOTIFICATION_ID_NOW_PLAYING, builtNotification)
        }
    }

    private fun emitStatusBarLyricTickerIfChanged(line: String) {
        if (line == lastPostedBroadcastLine) return
        lastPostedBroadcastLine = line

        val notification =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.lyrics)
                .setContentTitle(line)
                .setTicker(line)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
                .apply {
                    // Standard Flyme / SuperLyric / HyperLyric / CarWith ticker flags
                    flags = flags or FLAG_ALWAYS_SHOW_TICKER or FLAG_ONLY_UPDATE_TICKER
                    extras.putString("lyric", line)
                    extras.putBoolean("ticker_icon_switch", false)
                }
        postSafely(NOTIFICATION_ID_STATUSBAR_LYRIC, notification)
    }

    // ── Feature 2: Sleep Timer Native Countdown Island ──

    private fun refreshSleepTimer(snapshot: SleepTimerSnapshot) {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        if (!prefs.enabled || !prefs.sleepTimerEnabled || !snapshot.isActive) {
            cancelSafely(NOTIFICATION_ID_SLEEP_TIMER)
            return
        }

        val title = service.getString(R.string.hyper_island_sleep_timer_title)
        val isEndOfTrack = snapshot.pauseWhenSongEnd && snapshot.triggerTime <= 0L
        val endOfTrackLabel = service.getString(R.string.hyper_island_sleep_timer_end_of_track)
        val add5Label = service.getString(R.string.hyper_island_sleep_timer_add_5m)
        val cancelLabel = service.getString(R.string.cancel)
        val trackTitle = currentMediaMetadata.value?.title
        val subtitle =
            if (isEndOfTrack) {
                trackTitle?.let { "$endOfTrackLabel · $it" } ?: endOfTrackLabel
            } else {
                trackTitle ?: service.getString(R.string.app_name)
            }

        val timerSpec =
            if (!isEndOfTrack && snapshot.triggerTime > System.currentTimeMillis()) {
                IslandTimerSpec.countDown(snapshot.triggerTime)
            } else {
                null
            }

        val add5Action =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.add),
                    add5Label,
                    serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_SLEEP_ADD_5M, REQUEST_CODE_SLEEP_ADD_5M),
                ).build()
        val endTrackAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.skip_next),
                    endOfTrackLabel,
                    serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_SLEEP_END_TRACK, REQUEST_CODE_SLEEP_END_TRACK),
                ).build()
        val cancelAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.close),
                    cancelLabel,
                    serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_SLEEP_CANCEL, REQUEST_CODE_SLEEP_CANCEL),
                ).build()

        val payload =
            HyperIslandPayloadBuilder(
                business = "archivetune_sleep_timer",
                ticker = if (isEndOfTrack) "$title · $endOfTrackLabel" else title,
            ).setPriority(3)
                .setHighlightColor("#A78BFA")
                .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                .setSmallIsland(
                    picKey = "sleep",
                    title = if (isEndOfTrack) endOfTrackLabel else null,
                    timer = timerSpec,
                ).setBigIsland(
                    left = IslandTextSlot(title = title, content = subtitle, picKey = "sleep"),
                    right =
                        if (isEndOfTrack) {
                            IslandTextSlot(title = endOfTrackLabel, showHighlightColor = true)
                        } else {
                            null
                        },
                    rightTimer = timerSpec,
                ).setBaseInfo(
                    title = title,
                    content = subtitle,
                    picKey = "sleep",
                ).setHighlightInfo(
                    title = if (isEndOfTrack) endOfTrackLabel else title,
                    content = subtitle,
                    timer = timerSpec,
                ).addPicture(IslandPictureAsset.fromResource(service, "sleep", R.drawable.bedtime))
                .addAction(
                    IslandActionSpec(
                        key = "add5",
                        notificationAction = add5Action,
                        title = add5Label,
                        isTextButton = true,
                    ),
                ).addAction(
                    IslandActionSpec(
                        key = "endtrack",
                        notificationAction = endTrackAction,
                        title = endOfTrackLabel,
                        isTextButton = true,
                    ),
                ).addAction(
                    IslandActionSpec(
                        key = "cancel",
                        notificationAction = cancelAction,
                        title = cancelLabel,
                        isTextButton = true,
                    ),
                ).setLiveUpdateFallback(
                    shortText = if (isEndOfTrack) "End track" else "Sleep",
                    tone = IslandSemanticTone.NEUTRAL,
                )

        val builder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.bedtime)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(openMainActivityPendingIntent(REQUEST_CODE_OPEN_PLAYER))
                .addAction(R.drawable.add, add5Label, add5Action.actionIntent)
                .addAction(R.drawable.close, cancelLabel, cancelAction.actionIntent)
                .apply {
                    if (timerSpec != null) {
                        setWhen(snapshot.triggerTime)
                        setShowWhen(true)
                        setUsesChronometer(true)
                        setChronometerCountDown(true)
                    }
                }

        payload.applyTo(builder, includeCustomRemoteViews = false)
        postSafely(NOTIFICATION_ID_SLEEP_TIMER, builder.build())
    }

    // ── Feature 4: Music Together Party Island ──

    private fun refreshParty(state: TogetherSessionState) {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        if (!prefs.enabled || !prefs.partyEnabled || state is TogetherSessionState.Idle) {
            cancelSafely(NOTIFICATION_ID_PARTY)
            return
        }

        val partyTitle = service.getString(R.string.hyper_island_party_title)
        val leaveLabel = service.getString(R.string.hyper_island_party_leave)
        val members = countPartyMembers(state)
        val (statusText, shortBadge, tone) =
            when (state) {
                is TogetherSessionState.Hosting -> {
                    val count = state.roomState?.participants?.size ?: 1
                    Triple("Hosting · $count live", "$count live", IslandSemanticTone.SUCCESS)
                }

                is TogetherSessionState.HostingOnline -> {
                    val count = state.roomState?.participants?.size ?: 1
                    Triple("Hosting Online (${state.code}) · $count live", "$count live", IslandSemanticTone.SUCCESS)
                }

                is TogetherSessionState.Joined -> {
                    val roleLabel = if (state.role is TogetherRole.Host) "Host" else "Guest"
                    val count = state.roomState.participants.size.coerceAtLeast(1)
                    Triple("$roleLabel · $count live", "$count live", IslandSemanticTone.SUCCESS)
                }

                is TogetherSessionState.Joining,
                is TogetherSessionState.JoiningOnline,
                -> Triple("Connecting to party…", "Joining", IslandSemanticTone.WARNING)

                is TogetherSessionState.Error -> Triple(state.message, "Error", IslandSemanticTone.DANGER)

                TogetherSessionState.Idle -> return
            }

        val trackSummary = currentMediaMetadata.value?.title ?: statusText
        val leaveAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(service, R.drawable.close),
                    leaveLabel,
                    serviceActionPendingIntent(MusicService.ACTION_HYPER_ISLAND_LEAVE_PARTY, REQUEST_CODE_LEAVE_PARTY),
                ).build()

        val payload =
            HyperIslandPayloadBuilder(
                business = "archivetune_party",
                ticker = "$partyTitle · $statusText",
            ).setPriority(3)
                .setHighlightColor(tone.fallbackHex)
                .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                .setSmallIsland(
                    picKey = "party",
                    title = shortBadge,
                ).setBigIsland(
                    left = IslandTextSlot(title = partyTitle, content = trackSummary, picKey = "party"),
                    right = IslandTextSlot(title = shortBadge, content = statusText, showHighlightColor = true),
                ).setBaseInfo(
                    title = partyTitle,
                    content = statusText,
                    subContent = trackSummary,
                    picKey = "party",
                ).setHighlightInfo(
                    title = statusText,
                    content = trackSummary,
                ).addPicture(IslandPictureAsset.fromResource(service, "party", R.drawable.multi_user))
                .addAction(
                    IslandActionSpec(
                        key = "leave_party",
                        notificationAction = leaveAction,
                        title = leaveLabel,
                        isTextButton = true,
                    ),
                ).setLiveUpdateFallback(
                    shortText = shortBadge,
                    tone = tone,
                )

        val builder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.multi_user)
                .setContentTitle(partyTitle)
                .setContentText(statusText)
                .setSubText(if (members > 0) "$members live" else null)
                .setOngoing(state !is TogetherSessionState.Error)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setContentIntent(openRoutePendingIntent("settings/music_together", REQUEST_CODE_OPEN_PARTY))
                .addAction(R.drawable.close, leaveLabel, leaveAction.actionIntent)

        payload.applyTo(builder, includeCustomRemoteViews = false)
        postSafely(NOTIFICATION_ID_PARTY, builder.build())
    }

    // ── Feature 6: On-Device AI Tasks Island (CTC Alignment + Lyrics Translation) ──

    private fun handleAlignerState(state: AndroidLyricsAlignmentState) {
        when (state) {
            is AndroidLyricsAlignmentState.Aligning -> {
                lastAlignerWasActive = true
                lastAlignerMediaId = state.mediaId
                refreshAiTasks()
            }

            is AndroidLyricsAlignmentState.Error -> {
                lastAlignerWasActive = false
                postAiTaskNotification(
                    title = service.getString(R.string.hyper_island_ai_aligning_title),
                    subtitle = state.message,
                    progressPercent = null,
                    tone = IslandSemanticTone.DANGER,
                    autoDismissMs = AI_COMPLETION_TIMEOUT_MS,
                )
            }

            AndroidLyricsAlignmentState.Idle -> {
                if (lastAlignerWasActive) {
                    lastAlignerWasActive = false
                    postAiTaskNotification(
                        title = service.getString(R.string.hyper_island_ai_aligning_title),
                        subtitle = service.getString(R.string.hyper_island_ai_done),
                        progressPercent = 100,
                        tone = IslandSemanticTone.SUCCESS,
                        autoDismissMs = AI_COMPLETION_TIMEOUT_MS,
                    )
                } else {
                    refreshAiTasks()
                }
            }
        }
    }

    private fun refreshAiTasks() {
        if (!isSupportedDevice) return
        val prefs = prefsFlow.value
        if (!prefs.enabled || !prefs.aiTasksEnabled) {
            cancelSafely(NOTIFICATION_ID_AI_TASK)
            return
        }

        val alignState = androidLyricsAligner.state.value
        if (alignState is AndroidLyricsAlignmentState.Aligning) {
            val pct = (alignState.progress * 100f).toInt().coerceIn(0, 100)
            postAiTaskNotification(
                title = service.getString(R.string.hyper_island_ai_aligning_title),
                subtitle = alignState.stage.ifBlank { "$pct%" },
                progressPercent = pct,
                tone = IslandSemanticTone.NEUTRAL,
                autoDismissMs = null,
            )
            return
        }

        when (val taskState = aiTaskTracker.state.value) {
            is HyperIslandAiTaskState.Running -> {
                val pct = taskState.progress?.let { (it * 100f).toInt().coerceIn(0, 100) }
                postAiTaskNotification(
                    title = taskState.title,
                    subtitle = taskState.stage,
                    progressPercent = pct,
                    tone = IslandSemanticTone.NEUTRAL,
                    autoDismissMs = null,
                )
            }

            is HyperIslandAiTaskState.Completed -> {
                postAiTaskNotification(
                    title = taskState.title,
                    subtitle = taskState.summary,
                    progressPercent = 100,
                    tone = IslandSemanticTone.SUCCESS,
                    autoDismissMs = AI_COMPLETION_TIMEOUT_MS,
                )
            }

            is HyperIslandAiTaskState.Failed -> {
                postAiTaskNotification(
                    title = taskState.title,
                    subtitle = taskState.message,
                    progressPercent = null,
                    tone = IslandSemanticTone.DANGER,
                    autoDismissMs = AI_COMPLETION_TIMEOUT_MS,
                )
            }

            HyperIslandAiTaskState.Idle -> {
                if (!lastAlignerWasActive) {
                    cancelSafely(NOTIFICATION_ID_AI_TASK)
                }
            }
        }
    }

    private fun postAiTaskNotification(
        title: String,
        subtitle: String,
        progressPercent: Int?,
        tone: IslandSemanticTone,
        autoDismissMs: Long?,
    ) {
        val prefs = prefsFlow.value
        if (!prefs.enabled || !prefs.aiTasksEnabled) return

        val isOngoing = autoDismissMs == null
        val pctLabel = progressPercent?.let { "$it%" } ?: if (tone == IslandSemanticTone.SUCCESS) "Done" else "AI"
        val progressSpec =
            progressPercent?.let {
                IslandProgressSpec(
                    progress = it,
                    colorHex = tone.fallbackHex,
                    bgColorHex = "#33FFFFFF",
                )
            }

        val payload =
            HyperIslandPayloadBuilder(
                business = "archivetune_ai",
                ticker = "$title · $subtitle",
            ).setEnableFloat(autoDismissMs != null)
                .setPriority(2)
                .setHighlightColor(tone.fallbackHex)
                .setTimeout(autoDismissMs)
                .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                .setSmallIsland(
                    picKey = "ai",
                    title = if (progressSpec == null) pctLabel else null,
                    progress = progressSpec,
                ).setBigIsland(
                    left = IslandTextSlot(title = title, content = subtitle, picKey = "ai"),
                    right = IslandTextSlot(title = pctLabel, showHighlightColor = true),
                    rightProgress = progressSpec,
                ).setBaseInfo(
                    title = title,
                    content = subtitle,
                    picKey = "ai",
                ).setHighlightInfo(
                    title = subtitle,
                    content = title,
                ).setLinearProgress(progressSpec)
                .addPicture(IslandPictureAsset.fromResource(service, "ai", R.drawable.auto_awesome))
                .setLiveUpdateFallback(shortText = pctLabel, tone = tone, promote = isOngoing)

        val builder =
            NotificationCompat
                .Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.auto_awesome)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOngoing(isOngoing)
                .setOnlyAlertOnce(isOngoing)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(openMainActivityPendingIntent(REQUEST_CODE_OPEN_PLAYER))
                .apply {
                    if (progressPercent != null) {
                        setProgress(100, progressPercent, false)
                    } else if (isOngoing) {
                        setProgress(0, 0, true)
                    }
                    if (autoDismissMs != null) {
                        setTimeoutAfter(autoDismissMs)
                    }
                }

        payload.applyTo(builder, includeCustomRemoteViews = false)
        postSafely(NOTIFICATION_ID_AI_TASK, builder.build())
    }

    // ── Utilities & Intent Helpers ──

    private fun countPartyMembers(state: TogetherSessionState): Int =
        when (state) {
            is TogetherSessionState.Hosting -> state.roomState?.participants?.size ?: 1
            is TogetherSessionState.HostingOnline -> state.roomState?.participants?.size ?: 1
            is TogetherSessionState.Joined -> state.roomState.participants.size
            else -> 0
        }

    private fun cancelNowPlayingIsland() {
        lastPostedNowPlayingKey = null
        lastPostedBroadcastLine = null
        cancelSafely(NOTIFICATION_ID_NOW_PLAYING)
        cancelSafely(NOTIFICATION_ID_STATUSBAR_LYRIC)
    }

    private fun cancelAllIslands() {
        cancelNowPlayingIsland()
        cancelSafely(NOTIFICATION_ID_SLEEP_TIMER)
        cancelSafely(NOTIFICATION_ID_PARTY)
        cancelSafely(NOTIFICATION_ID_AI_TASK)
    }

    private fun postSafely(id: Int, notification: Notification) {
        runCatching { notificationManager.notify(id, notification) }
            .onFailure { Timber.tag(TAG).d(it, "Unable to post HyperIsland notification $id") }
    }

    private fun cancelSafely(id: Int) {
        runCatching { notificationManager.cancel(id) }
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            service,
            requestCode,
            Intent(service, MusicService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openLiveOverlayPendingIntent(requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            service,
            requestCode,
            Intent(service, HyperIslandLiveOverlayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openMainActivityPendingIntent(requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            service,
            requestCode,
            Intent(service, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openRoutePendingIntent(route: String, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            service,
            requestCode,
            Intent(service, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("navigate_to", route)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        private const val TAG = "HyperIsland"
        const val CHANNEL_ID = "hyper_island_live"

        const val NOTIFICATION_ID_NOW_PLAYING = 9_701
        const val NOTIFICATION_ID_SLEEP_TIMER = 9_702
        const val NOTIFICATION_ID_PARTY = 9_703
        const val NOTIFICATION_ID_AI_TASK = 9_704
        const val NOTIFICATION_ID_STATUSBAR_LYRIC = 9_705
        const val NOTIFICATION_ID_TEST = 9_709

        private const val ACTION_PLAY_PAUSE = "moe.rukamori.archivetune.WIDGET_PLAY_PAUSE"
        private const val ACTION_SKIP_NEXT = "moe.rukamori.archivetune.WIDGET_SKIP_NEXT"
        private const val ACTION_SKIP_PREV = "moe.rukamori.archivetune.WIDGET_SKIP_PREV"

        private const val REQUEST_CODE_OPEN_PLAYER = 9_710
        private const val REQUEST_CODE_OPEN_PARTY = 9_711
        private const val REQUEST_CODE_PLAY_PAUSE = 9_712
        private const val REQUEST_CODE_SKIP_PREV = 9_713
        private const val REQUEST_CODE_SKIP_NEXT = 9_714
        private const val REQUEST_CODE_LIKE = 9_715
        private const val REQUEST_CODE_SLEEP_ADD_5M = 9_716
        private const val REQUEST_CODE_SLEEP_END_TRACK = 9_717
        private const val REQUEST_CODE_SLEEP_CANCEL = 9_718
        private const val REQUEST_CODE_LEAVE_PARTY = 9_719
        private const val REQUEST_CODE_OPEN_LIVE_OVERLAY = 9_720

        private const val MIN_LYRIC_TICK_MS = 350L
        private const val MAX_LYRIC_WAIT_MS = 15_000L
        private const val NO_LYRICS_PROGRESS_TICK_MS = 10_000L
        private const val AI_COMPLETION_TIMEOUT_MS = 4_000L

        private const val FLAG_ALWAYS_SHOW_TICKER = 0x01000000
        private const val FLAG_ONLY_UPDATE_TICKER = 0x02000000

        fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.hyper_island_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.hyper_island_channel_desc)
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            manager.createNotificationChannel(channel)
        }

        internal fun buildExpandedLyricsRemoteViews(
            context: Context,
            title: String,
            artist: String,
            badge: String?,
            activeLyric: CharSequence,
            secondaryLyric: String?,
            isInstrumental: Boolean,
            showLyricsSection: Boolean,
            dynamicBackgroundEnabled: Boolean,
            artworkTheme: HyperIslandArtworkTheme?,
            positionMs: Long,
            durationMs: Long,
            progressPercent: Int,
            isPlaying: Boolean,
            liked: Boolean,
            likeIntent: PendingIntent?,
            prevIntent: PendingIntent?,
            playPauseIntent: PendingIntent?,
            nextIntent: PendingIntent?,
            liveOverlayIntent: PendingIntent? = null,
        ): RemoteViews =
            RemoteViews(context.packageName, R.layout.hyper_island_lyrics_expanded).apply {
                setTextViewText(R.id.hyper_island_title, title)
                setTextViewText(R.id.hyper_island_subtitle, artist)

                if (!badge.isNullOrBlank()) {
                    setTextViewText(R.id.hyper_island_badge, badge)
                    setViewVisibility(R.id.hyper_island_badge, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.hyper_island_badge, View.GONE)
                }

                if (artworkTheme != null) {
                    setImageViewBitmap(R.id.hyper_island_artwork, artworkTheme.roundedArtwork)
                } else {
                    setImageViewResource(R.id.hyper_island_artwork, R.drawable.music_note)
                }

                if (dynamicBackgroundEnabled && artworkTheme != null) {
                    setImageViewBitmap(R.id.hyper_island_dynamic_bg, artworkTheme.dynamicBackdrop)
                    setViewVisibility(R.id.hyper_island_dynamic_bg, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.hyper_island_dynamic_bg, View.GONE)
                }

                if (showLyricsSection) {
                    setViewVisibility(R.id.hyper_island_lyrics_container, View.VISIBLE)
                    if (isInstrumental) {
                        setViewVisibility(R.id.hyper_island_lyric_active, View.GONE)
                        setViewVisibility(R.id.hyper_island_interlude, View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.hyper_island_interlude, View.GONE)
                        setTextViewText(R.id.hyper_island_lyric_active, activeLyric)
                        setViewVisibility(R.id.hyper_island_lyric_active, View.VISIBLE)
                    }

                    if (!secondaryLyric.isNullOrBlank()) {
                        setTextViewText(R.id.hyper_island_lyric_next, secondaryLyric)
                        setViewVisibility(R.id.hyper_island_lyric_next, View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.hyper_island_lyric_next, View.GONE)
                    }

                    liveOverlayIntent?.let {
                        setOnClickPendingIntent(R.id.hyper_island_lyrics_container, it)
                    }
                } else {
                    setViewVisibility(R.id.hyper_island_lyrics_container, View.GONE)
                }

                val elapsedBase = SystemClock.elapsedRealtime() - positionMs.coerceAtLeast(0L)
                setChronometer(R.id.hyper_island_elapsed, elapsedBase, "%s", isPlaying)
                setTextViewText(
                    R.id.hyper_island_duration,
                    if (durationMs > 0L) HyperIslandLyricsMatcher.formatDurationMs(durationMs) else "--:--",
                )
                setProgressBar(R.id.hyper_island_progress, 100, progressPercent.coerceIn(0, 100), false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dynamicBackgroundEnabled && artworkTheme != null) {
                    setColorStateList(
                        R.id.hyper_island_progress,
                        "setProgressTintList",
                        ColorStateList.valueOf(artworkTheme.accentArgb),
                    )
                }

                setImageViewResource(
                    R.id.hyper_island_btn_like,
                    if (liked) R.drawable.favorite else R.drawable.favorite_border,
                )
                setImageViewResource(R.id.hyper_island_btn_prev, R.drawable.skip_previous)
                setImageViewResource(
                    R.id.hyper_island_btn_play_pause,
                    if (isPlaying) R.drawable.pause else R.drawable.play,
                )
                setImageViewResource(R.id.hyper_island_btn_next, R.drawable.skip_next)
                setImageViewResource(R.id.hyper_island_btn_live_overlay, R.drawable.lyrics)

                likeIntent?.let { setOnClickPendingIntent(R.id.hyper_island_btn_like, it) }
                prevIntent?.let { setOnClickPendingIntent(R.id.hyper_island_btn_prev, it) }
                playPauseIntent?.let { setOnClickPendingIntent(R.id.hyper_island_btn_play_pause, it) }
                nextIntent?.let { setOnClickPendingIntent(R.id.hyper_island_btn_next, it) }
                liveOverlayIntent?.let { setOnClickPendingIntent(R.id.hyper_island_btn_live_overlay, it) }
            }

        /**
         * Fires an interactive 12-second preview island from Settings so the user can immediately
         * inspect collapsed pill, expanded live lyrics, and dynamic mesh artwork background.
         */
        suspend fun sendTestIsland(
            context: Context,
            prefs: HyperIslandPreferences,
        ) {
            ensureNotificationChannel(context)
            val syntheticArt = createPreviewArtworkBitmap()
            val theme =
                HyperIslandDynamicBackdropRenderer.render(
                    cacheKey = "preview|${prefs.playerBackgroundStyle.name}",
                    sourceBitmap = syntheticArt,
                    backgroundStyle = prefs.playerBackgroundStyle,
                )
            syntheticArt.recycle()

            val openIntent =
                PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID_TEST,
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val overlayIntent =
                PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID_TEST + 1,
                    Intent(context, HyperIslandLiveOverlayActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val remoteViews =
                buildExpandedLyricsRemoteViews(
                    context = context,
                    title = "Midnight City (Preview)",
                    artist = "ArchiveTune HyperIsland",
                    badge = "FLAC · 1.0x",
                    activeLyric = "Waiting in a car, waiting for a ride in the dark",
                    secondaryLyric = "The city is my church, it wraps me in its blinding twilight",
                    isInstrumental = false,
                    showLyricsSection = prefs.expandedLyricsEnabled,
                    dynamicBackgroundEnabled = prefs.dynamicBackgroundEnabled,
                    artworkTheme = theme,
                    positionMs = 156_000L,
                    durationMs = 244_000L,
                    progressPercent = 64,
                    isPlaying = true,
                    liked = true,
                    likeIntent = openIntent,
                    prevIntent = openIntent,
                    playPauseIntent = openIntent,
                    nextIntent = openIntent,
                    liveOverlayIntent = overlayIntent,
                )

            val payload =
                HyperIslandPayloadBuilder(
                    business = "archivetune_preview",
                    ticker = "Waiting in a car, waiting for a ride in the dark",
                ).setEnableFloat(true)
                    .setPriority(3)
                    .setTimeout(12_000L)
                    .setHighlightColor(theme.highlightColorHex)
                    .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                    .setSmallIsland(
                        picKey = "artwork",
                        progress =
                            IslandProgressSpec(
                                progress = 64,
                                colorHex = theme.highlightColorHex,
                                bgColorHex = "#38FFFFFF",
                            ),
                    ).setBigIsland(
                        left = IslandTextSlot(title = "Midnight City", content = "ArchiveTune", picKey = "artwork"),
                        right =
                            IslandTextSlot(
                                title = "Waiting in a car…",
                                content = "FLAC",
                                showHighlightColor = true,
                            ),
                        rightProgress = IslandProgressSpec(progress = 64, colorHex = theme.highlightColorHex),
                    ).setBaseInfo(
                        title = "Midnight City (Preview)",
                        content = "ArchiveTune HyperIsland",
                        subContent = "FLAC",
                        picKey = "artwork",
                    ).setHighlightInfo(
                        title = "Waiting in a car, waiting for a ride in the dark",
                        content = "Next: The night city grows, look and see her eyes glow",
                        picKey = "artwork",
                    ).setLinearProgress(IslandProgressSpec(progress = 64, colorHex = theme.highlightColorHex))
                    .addPicture(IslandPictureAsset.fromBitmap("artwork", theme.roundedArtwork))
                    .apply {
                        if (prefs.dynamicBackgroundEnabled) {
                            setBackground(
                                IslandBackgroundSpec(
                                    bgColorHex = theme.bgColorHex,
                                    bgColorDarkHex = theme.bgColorDarkHex,
                                    picBgKey = "bg",
                                    picBgDarkKey = "bg",
                                ),
                            )
                            addPicture(IslandPictureAsset.fromBitmap("bg", theme.dynamicBackdrop))
                        }
                    }.setCustomExpandedRemoteViews(remoteViews)
                    .setLiveUpdateFallback(shortText = "64%", tone = IslandSemanticTone.NEUTRAL)

            val builder =
                NotificationCompat
                    .Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.small_icon)
                    .setContentTitle("Waiting in a car, waiting for a ride in the dark")
                    .setContentText("Midnight City · ArchiveTune HyperIsland")
                    .setLargeIcon(theme.roundedArtwork)
                    .setCustomBigContentView(remoteViews)
                    .setContentIntent(openIntent)
                    .setTimeoutAfter(12_000L)
                    .setAutoCancel(true)
                    .setSilent(true)

            payload.applyTo(builder, includeHyperIslandExtras = true, includeCustomRemoteViews = true)
            runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_TEST, builder.build()) }
        }

        private fun createPreviewArtworkBitmap(): Bitmap {
            val bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        160f,
                        160f,
                        intArrayOf(
                            Color.parseColor("#7C3AED"),
                            Color.parseColor("#EC4899"),
                            Color.parseColor("#0EA5E9"),
                        ),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
            canvas.drawRect(0f, 0f, 160f, 160f, paint)
            return bmp
        }
    }
}
