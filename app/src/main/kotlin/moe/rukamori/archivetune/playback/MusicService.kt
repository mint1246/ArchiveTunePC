/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:Suppress("DEPRECATION")

package moe.rukamori.archivetune.playback

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.database.SQLException
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.MediaRouter2
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.util.LruCache
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY
import androidx.media3.common.Player.EVENT_TIMELINE_CHANGED
import androidx.media3.common.Player.REPEAT_MODE_ALL
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.media3.common.Player.REPEAT_MODE_ONE
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Timeline
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlaybackStats
import androidx.media3.exoplayer.analytics.PlaybackStatsListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.BuildConfig
import moe.rukamori.archivetune.androidauto.AndroidAutoConfiguration
import moe.rukamori.archivetune.androidauto.AndroidAutoCustomAction
import moe.rukamori.archivetune.androidauto.AndroidAutoSettingsUseCases
import moe.rukamori.archivetune.cast.CastMediaItemResolver
import moe.rukamori.archivetune.cast.CastPlaybackRepository
import moe.rukamori.archivetune.cast.CastPlaybackRepositoryLocator
import moe.rukamori.archivetune.cast.CastScreenState
import moe.rukamori.archivetune.constants.AudioNormalizationKey
import moe.rukamori.archivetune.constants.AudioOffload
import moe.rukamori.archivetune.constants.AudioQuality
import moe.rukamori.archivetune.constants.AudioQualityKey
import moe.rukamori.archivetune.constants.AutoDownloadOnLikeKey
import moe.rukamori.archivetune.constants.AutoLoadMoreKey
import moe.rukamori.archivetune.constants.AutoSkipNextOnErrorKey
import moe.rukamori.archivetune.constants.AutoStartOnBluetoothKey
import moe.rukamori.archivetune.constants.CrossfadeDurationKey
import moe.rukamori.archivetune.constants.CrossfadeEnabledKey
import moe.rukamori.archivetune.constants.CrossfadeGaplessKey
import moe.rukamori.archivetune.constants.DeviceMutePlaybackRecoveryVolumeKey
import moe.rukamori.archivetune.constants.DiscordShowWhenPausedKey
import moe.rukamori.archivetune.constants.DiscordTokenKey
import moe.rukamori.archivetune.constants.EnableDiscordRPCKey
import moe.rukamori.archivetune.constants.EnableLastFMScrobblingKey
import moe.rukamori.archivetune.constants.EqualizerAutoHeadroomEnabledKey
import moe.rukamori.archivetune.constants.EqualizerBandLevelsMbKey
import moe.rukamori.archivetune.constants.EqualizerBassBoostEnabledKey
import moe.rukamori.archivetune.constants.EqualizerBassBoostStrengthKey
import moe.rukamori.archivetune.constants.EqualizerEnabledKey
import moe.rukamori.archivetune.constants.EqualizerOutputGainEnabledKey
import moe.rukamori.archivetune.constants.EqualizerOutputGainMbKey
import moe.rukamori.archivetune.constants.EqualizerSelectedProfileIdKey
import moe.rukamori.archivetune.constants.EqualizerVirtualizerEnabledKey
import moe.rukamori.archivetune.constants.EqualizerVirtualizerStrengthKey
import moe.rukamori.archivetune.constants.HISTORY_DURATION_DEFAULT
import moe.rukamori.archivetune.constants.HISTORY_DURATION_MAX
import moe.rukamori.archivetune.constants.HISTORY_DURATION_MIN
import moe.rukamori.archivetune.constants.HideExplicitKey
import moe.rukamori.archivetune.constants.HideVideoKey
import moe.rukamori.archivetune.constants.HistoryDuration
import moe.rukamori.archivetune.constants.LastFMSessionKey
import moe.rukamori.archivetune.constants.LastFMUseNowPlaying
import moe.rukamori.archivetune.constants.ListenBrainzEnabledKey
import moe.rukamori.archivetune.constants.ListenBrainzTokenKey
import moe.rukamori.archivetune.constants.MaxSongCacheSizeKey
import moe.rukamori.archivetune.constants.CountPartyListeningInStatisticsKey
import moe.rukamori.archivetune.constants.MediaSessionConstants.CommandToggleLike
import moe.rukamori.archivetune.constants.MediaSessionConstants.CommandToggleRepeatMode
import moe.rukamori.archivetune.constants.MediaSessionConstants.CommandToggleShuffle
import moe.rukamori.archivetune.constants.MediaSessionConstants.CommandToggleStartRadio
import moe.rukamori.archivetune.constants.PauseListenHistoryKey
import moe.rukamori.archivetune.constants.PauseOnDeviceMuteKey
import moe.rukamori.archivetune.constants.PermanentShuffleKey
import moe.rukamori.archivetune.constants.PersistentQueueKey
import moe.rukamori.archivetune.constants.PlaybackPitchSemitonesKey
import moe.rukamori.archivetune.constants.PlaybackSpeedKey
import moe.rukamori.archivetune.constants.PlayerStreamClient
import moe.rukamori.archivetune.constants.PlayerStreamClientKey
import moe.rukamori.archivetune.constants.PlayerVolumeKey
import moe.rukamori.archivetune.constants.PreferredAudioOutputKey
import moe.rukamori.archivetune.constants.RepeatModeKey
import moe.rukamori.archivetune.constants.ScrobbleDelayPercentKey
import moe.rukamori.archivetune.constants.ScrobbleDelaySecondsKey
import moe.rukamori.archivetune.constants.ScrobbleMinSongDurationKey
import moe.rukamori.archivetune.constants.ShowLyricsKey
import moe.rukamori.archivetune.constants.SkipSilenceKey
import moe.rukamori.archivetune.constants.SmartTrimmerKey
import moe.rukamori.archivetune.constants.SpatialAudioAutoModeKey
import moe.rukamori.archivetune.constants.SpatialAudioEnabledKey
import moe.rukamori.archivetune.constants.SpatialAudioStrengthKey
import moe.rukamori.archivetune.spatial.SpatializerSettings
import moe.rukamori.archivetune.constants.StopMusicOnTaskClearKey
import moe.rukamori.archivetune.constants.TogetherClientIdKey
import moe.rukamori.archivetune.constants.WakelockKey
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.db.entities.AlbumEntity
import moe.rukamori.archivetune.db.entities.ArtistEntity
import moe.rukamori.archivetune.db.entities.Event
import moe.rukamori.archivetune.db.entities.FormatEntity
import moe.rukamori.archivetune.db.entities.RelatedSongMap
import moe.rukamori.archivetune.db.entities.Song
import moe.rukamori.archivetune.db.entities.SongEntity
import moe.rukamori.archivetune.di.DownloadCache
import moe.rukamori.archivetune.di.PlayerCache
import moe.rukamori.archivetune.extensions.SilentHandler
import moe.rukamori.archivetune.extensions.collect
import moe.rukamori.archivetune.extensions.collectLatest
import moe.rukamori.archivetune.extensions.currentMetadata
import moe.rukamori.archivetune.extensions.directorySizeBytes
import moe.rukamori.archivetune.extensions.findNextMediaItemById
import moe.rukamori.archivetune.extensions.getQueueWindows
import moe.rukamori.archivetune.extensions.mediaItems
import moe.rukamori.archivetune.extensions.metadata
import moe.rukamori.archivetune.extensions.move
import moe.rukamori.archivetune.extensions.setOffloadEnabled
import moe.rukamori.archivetune.extensions.toContinuationQueue
import moe.rukamori.archivetune.extensions.toMediaItem
import moe.rukamori.archivetune.extensions.toPersistQueue
import moe.rukamori.archivetune.extensions.toQueue
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.YouTubeClient
import moe.rukamori.archivetune.innertube.utils.youtubeLoginCookieValue
import moe.rukamori.archivetune.playback.api.YouTubeListenEndpoints
import moe.rukamori.archivetune.playback.api.YouTubeListenReporter
import moe.rukamori.archivetune.playback.api.YouTubeListenTransport
import moe.rukamori.archivetune.playback.api.sendYouTubeListenPing
import moe.rukamori.archivetune.playback.api.youtubeListenHeaders
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.models.WatchEndpoint
import moe.rukamori.archivetune.innertube.models.response.PlayerResponse
import moe.rukamori.archivetune.lastfm.LastFM
import moe.rukamori.archivetune.lyrics.LyricsHelper
import moe.rukamori.archivetune.lyrics.LyricsPreloadManager
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.models.PersistPlayerState
import moe.rukamori.archivetune.models.PersistQueue
import moe.rukamori.archivetune.models.toMediaMetadata
import moe.rukamori.archivetune.morideobfuscator.youtubei.YoutubeiException
import moe.rukamori.archivetune.morideobfuscator.youtubei.YoutubeiFailureKind
import moe.rukamori.archivetune.playback.preload.NextStreamPreloader
import moe.rukamori.archivetune.playback.android.bypassesDeferredPlaybackResolution
import moe.rukamori.archivetune.playback.android.bypassesPlaybackCache
import moe.rukamori.archivetune.playback.android.cachedPlaybackDataSourceFactory
import moe.rukamori.archivetune.playback.android.createCrossfadePlaybackLoadControl
import moe.rukamori.archivetune.playback.android.createLowLatencyPlaybackLoadControl
import moe.rukamori.archivetune.playback.android.isFullyCached
import moe.rukamori.archivetune.playback.android.resolvingPlaybackUpstream
import moe.rukamori.archivetune.playback.preload.ObservePlaybackPreloadConfigurationUseCase
import moe.rukamori.archivetune.playback.preload.PlaybackPreloadConfiguration
import moe.rukamori.archivetune.playback.stream.AudioStreamRequest
import moe.rukamori.archivetune.playback.stream.ResolveAudioStreamUseCase
import moe.rukamori.archivetune.playback.stream.ResolvedAudioStream
import moe.rukamori.archivetune.playback.stream.StreamPurpose
import moe.rukamori.archivetune.moriextractor.InMemoryBearerTokenRepository
import moe.rukamori.archivetune.moriextractor.StreamingExtractionManager
import moe.rukamori.archivetune.playback.queues.EmptyQueue
import moe.rukamori.archivetune.playback.queues.ListQueue
import moe.rukamori.archivetune.playback.queues.Queue
import moe.rukamori.archivetune.playback.queues.YouTubeQueue
import moe.rukamori.archivetune.playback.queues.filterBlockedArtists
import moe.rukamori.archivetune.playback.queues.filterExplicit
import moe.rukamori.archivetune.playback.queues.filterVideo
import moe.rukamori.archivetune.playback.queues.hasBlockedArtist
import moe.rukamori.archivetune.scrobbling.LastFmServiceConfig
import moe.rukamori.archivetune.sponsorblock.SponsorBlockPlaybackController
import moe.rukamori.archivetune.storage.StorageFolderKind
import moe.rukamori.archivetune.storage.StorageLocationRepository
import moe.rukamori.archivetune.stems.AndroidStemCache
import moe.rukamori.archivetune.stems.AndroidStemInput
import moe.rukamori.archivetune.stems.AndroidStemMixStore
import moe.rukamori.archivetune.stems.AndroidStemPlaybackCoordinator
import moe.rukamori.archivetune.playback.api.equalPowerGains
import moe.rukamori.archivetune.playback.api.hasPlaybackPositionAdvanced
import moe.rukamori.archivetune.playback.api.needsCorrectiveCrossfadeSeek
import moe.rukamori.archivetune.playback.api.playbackLoudnessNormalizationFactor
import moe.rukamori.archivetune.playback.api.PlaybackParameterPersistence
import moe.rukamori.archivetune.playback.api.PlaybackRedirectCache
import moe.rukamori.archivetune.playback.api.PlaybackStartupContentionGate
import moe.rukamori.archivetune.playback.api.PersistedPlaybackParameters
import moe.rukamori.archivetune.playback.api.sharedCrossfadeAudioSessionId
import moe.rukamori.archivetune.playback.api.computeCrossfadeRendezvousPositionMs
import moe.rukamori.archivetune.playback.api.shouldDoubleSkipDuringCrossfade
import moe.rukamori.archivetune.playback.api.shouldReleaseParkedCrossfadePrimary
import okhttp3.ConnectionPool
import moe.rukamori.archivetune.playback.session.AudioFocusCoordinator
import moe.rukamori.archivetune.playback.session.CrossfadeTriggerPlanner
import moe.rukamori.archivetune.playback.session.FocusPlaybackAction
import moe.rukamori.archivetune.playback.session.MediaFocusType
import moe.rukamori.archivetune.playback.session.PlaybackPersistenceCoordinator
import moe.rukamori.archivetune.playback.session.effectiveCrossfadeDuration as effectiveCrossfadeDurationFor
import moe.rukamori.archivetune.statistics.AndroidStatisticsAlbum
import moe.rukamori.archivetune.statistics.AndroidStatisticsArtist
import moe.rukamori.archivetune.statistics.AndroidStatisticsPlaybackSnapshot
import moe.rukamori.archivetune.statistics.AndroidStatisticsSink
import moe.rukamori.archivetune.statistics.AndroidStatisticsSong
import moe.rukamori.archivetune.statistics.AndroidStatisticsStore
import moe.rukamori.archivetune.statistics.AndroidStatisticsTracker
import moe.rukamori.archivetune.statistics.SystemAndroidStatisticsClock
import moe.rukamori.archivetune.together.TogetherPlaybackSync
import moe.rukamori.archivetune.together.allows
import moe.rukamori.archivetune.together.permissionsFor
import moe.rukamori.archivetune.together.permissionsForKnownParticipant
import moe.rukamori.archivetune.ui.screens.settings.DiscordPresenceManager
import moe.rukamori.archivetune.ui.screens.settings.ListenBrainzManager
import moe.rukamori.archivetune.utils.CoilBitmapLoader
import moe.rukamori.archivetune.utils.AuthScopedCacheValue
import moe.rukamori.archivetune.utils.NetworkConnectivityObserver
import moe.rukamori.archivetune.utils.StreamClientUtils
import moe.rukamori.archivetune.utils.SyncUtils
import moe.rukamori.archivetune.utils.YTPlayerUtils
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.enumPreference
import moe.rukamori.archivetune.utils.get
import moe.rukamori.archivetune.utils.getAsync
import moe.rukamori.archivetune.utils.isLocalMediaId
import moe.rukamori.archivetune.utils.isLowDataModeActive
import moe.rukamori.archivetune.utils.reportException
import moe.rukamori.archivetune.utils.retryWithoutPlaybackLoginContext
import moe.rukamori.archivetune.widget.LoadWidgetInsightsUseCase
import okhttp3.OkHttpClient
import timber.log.Timber
import java.io.EOFException
import java.io.FileOutputStream
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class, UnstableApi::class)
@AndroidEntryPoint
class MusicService :
    MediaLibraryService(),
    Player.Listener,
    PlaybackStatsListener.Callback {
    @Inject
    lateinit var canvasPlaybackUseCase: moe.rukamori.archivetune.canvas.CanvasPlaybackUseCase

    @Inject
    lateinit var database: MusicDatabase

    @Inject
    lateinit var lyricsHelper: LyricsHelper

    @Inject
    lateinit var syncUtils: SyncUtils

    @Inject
    lateinit var mediaLibrarySessionCallback: MediaLibrarySessionCallback

    @Inject
    lateinit var androidAutoSettings: AndroidAutoSettingsUseCases

    @Inject
    internal lateinit var loadWidgetInsightsUseCase: LoadWidgetInsightsUseCase

    @Inject
    lateinit var equalizerPlaybackController: EqualizerPlaybackController

    @Inject
    lateinit var sponsorBlockPlaybackController: SponsorBlockPlaybackController

    @Inject
    lateinit var resolveAudioStream: ResolveAudioStreamUseCase

    @Inject
    lateinit var observePlaybackPreloadConfiguration: ObservePlaybackPreloadConfigurationUseCase

    @Inject
    lateinit var nextStreamPreloader: NextStreamPreloader

    @Inject
    lateinit var prepareLyricsUseCase: moe.rukamori.archivetune.lyrics.PrepareLyricsUseCase

    @Inject
    lateinit var androidLyricsAligner: moe.rukamori.archivetune.lyrics.ai.AndroidLyricsAligner

    @Inject
    lateinit var hyperIslandAiTaskTracker: moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandAiTaskTracker

    private var hyperIslandCoordinator: moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPlaybackCoordinator? = null

    private var playbackPreloadConfiguration: PlaybackPreloadConfiguration? = null
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    // Focus ownership, resume-after-loss and ducking state are owned by the headless SDK
    // coordinator. The platform adapter only supplies the AudioManager calls and player actions.
    private val audioFocusCoordinator =
        AudioFocusCoordinator(
            requestFocus = {
                val request = audioFocusRequest
                if (request != null) {
                    audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                } else {
                    false
                }
            },
            abandonFocus = {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            },
        )

    private var pauseOnDeviceMuteEnabled = false
    private var deviceMutePlaybackRecoveryVolumePercent = 0
    private var wasAutoPausedByDeviceMute = false
    private var muteRecoveryObserver: ContentObserver? = null
    private var lastDeviceMutePlaybackNoticeAtElapsedMs = 0L
    private var autoStartOnBluetoothEnabled = false
    private var bluetoothReceiverRegistered = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakelockEnabled = false
    private var audioDeviceCallbackRegistered = false
    private var mediaRouter2CallbackRegistration: AutoCloseable? = null
    private var audioRouteRecoveryJob: Job? = null
    private var audiblePlaybackRecoveryJob: Job? = null
    private var lastAudioOutputDeviceSignature: String? = null
    private var lastAudioRouteRecoveryRealtimeMs = 0L
    private lateinit var audioOutputResolver: AudioOutputResolver
    private var preferredAudioDevice: AudioDeviceInfo? = null

    val activeAudioDevice get() = audioOutputResolver.activeAudioDevice
    val audioOutputState get() = audioOutputResolver.audioOutputState

    fun refreshActiveDevice() = refreshAudioOutputDevices()

    fun refreshAudioOutputDevices(): AudioOutputState {
        val resolution = audioOutputResolver.refresh()
        applyPreferredAudioDevice(resolution.preferredDevice)
        if (resolution.selectionDropped) {
            ioScope.launch {
                dataStore.edit { it.remove(PreferredAudioOutputKey) }
            }
        }
        return resolution.state
    }

    fun selectAudioOutputDevice(deviceId: String?): AudioOutputState {
        val resolution = audioOutputResolver.selectPreferredDevice(deviceId)
        applyPreferredAudioDevice(resolution.preferredDevice)
        scope.launch {
            delay(250L)
            audioOutputResolver.refresh()
        }
        ioScope.launch {
            dataStore.edit { preferences ->
                val selectedId = resolution.state.selectedDeviceId
                if (selectedId == null) {
                    preferences.remove(PreferredAudioOutputKey)
                } else {
                    preferences[PreferredAudioOutputKey] = selectedId
                }
            }
        }
        return resolution.state
    }

    private fun applyPreferredAudioDevice(device: AudioDeviceInfo?) {
        preferredAudioDevice = device
        if (::localPlayer.isInitialized) {
            runCatching { localPlayer.setPreferredAudioDevice(device) }
                .onFailure { error -> Timber.tag("AudioOutput").w(error, "Could not set preferred audio device") }
        }
        secondaryCrossfadePlayer?.let { secondary ->
            runCatching { secondary.setPreferredAudioDevice(device) }
                .onFailure { error -> Timber.tag("AudioOutput").w(error, "Could not route crossfade player") }
        }
        if (::stemPlayback.isInitialized) {
            runCatching { stemPlayback.setPreferredAudioDevice(device) }
                .onFailure { error -> Timber.tag("AudioOutput").w(error, "Could not route stem players") }
        }
    }

    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                if (addedDevices.any { it.isSink }) onAudioOutputDeviceChanged()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                if (removedDevices.any { it.isSink }) onAudioOutputDeviceChanged()
            }
        }

    private var scopeJob = SupervisorJob()
    private var scope = CoroutineScope(Dispatchers.Main + scopeJob)
    private var ioScope = CoroutineScope(Dispatchers.IO + scopeJob)
    private val binder = MusicBinder(this)
    private var hasBoundClients = false
    private var idleStopJob: Job? = null

    private lateinit var connectivityManager: ConnectivityManager
    lateinit var connectivityObserver: NetworkConnectivityObserver
    val waitingForNetworkConnection = MutableStateFlow(false)
    private val isNetworkConnected = MutableStateFlow(false)

    private val audioQuality by enumPreference(
        this,
        AudioQualityKey,
        moe.rukamori.archivetune.constants.AudioQuality.AUTO,
    )
    private val preferredStreamClient by enumPreference(
        this,
        PlayerStreamClientKey,
        PlayerStreamClient.WEB_REMIX,
    )
    private val playbackUrlCache = ConcurrentHashMap<String, AuthScopedCacheValue>()
    private val extractorPlaybackUrlCache = ConcurrentHashMap<String, AuthScopedCacheValue>()
    private val contentLengthCache = ConcurrentHashMap<String, Long>()
    private val castMimeTypeCache = LruCache<String, String>(128)
    private val extractorTokenRepository by lazy {
        InMemoryBearerTokenRepository(moe.rukamori.archivetune.BuildConfig.EXTRACTOR_BEARER)
    }
    private val _extractorAuthenticationEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val extractorAuthenticationEvents = _extractorAuthenticationEvents.asSharedFlow()
    private val streamingExtractionManagerDelegate =
        lazy {
            StreamingExtractionManager(
                tokenRepository = extractorTokenRepository,
                authenticationCallback = { notifyExtractorAuthenticationRequired() },
            )
        }
    private val streamingExtractionManager by streamingExtractionManagerDelegate
    private val cacheBypassMediaIds = ConcurrentHashMap.newKeySet<String>()
    private val mediaRedirectCache = PlaybackRedirectCache()
    private val startupContentionGate = PlaybackStartupContentionGate()
    private val mediaOkHttpClient: OkHttpClient by lazy {
        OkHttpClient
            .Builder()
            .proxy(YouTube.streamOkHttpProxy)
            .dns(YouTube.dns)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                val host = request.url.host
                val isYouTubeMediaHost =
                    host.endsWith("googlevideo.com") ||
                        host.endsWith("googleusercontent.com") ||
                        host.endsWith("youtube.com") ||
                        host.endsWith("youtube-nocookie.com") ||
                        host.endsWith("ytimg.com")

                if (!isYouTubeMediaHost) return@addInterceptor chain.proceed(request)

                val requestProfile = StreamClientUtils.resolveRequestProfile(request.url)
                val requestBuilder = request.newBuilder()
                if (request.header("User-Agent") == null) {
                    requestBuilder.header("User-Agent", requestProfile.userAgent)
                }
                if (request.header("Origin") == null && requestProfile.origin != null) {
                    requestBuilder.header("Origin", requestProfile.origin)
                }
                if (request.header("Referer") == null && requestProfile.referer != null) {
                    requestBuilder.header("Referer", requestProfile.referer)
                }
                chain.proceed(
                    requestBuilder.build(),
                )
            }.build()
    }

    private var currentQueue: Queue = EmptyQueue
    var queueTitle: String? = null
    private var blockedArtistIds: Set<String> = emptySet()
    private var hideMusicVideos = false
    private var infiniteQueueJob: Job? = null
    private var infiniteQueueGeneration = 0L
    private val persistentStateLock = Any()
    // Save/restore/hydration generations are owned by playback-core so the race rules are tested
    // headlessly; this service still owns the file lock, files and Media3 mutations.
    private val persistenceCoordinator = PlaybackPersistenceCoordinator()
    private var restoredQueueBackfillJob: Job? = null

    @Volatile
    private var suppressAutoPlayback = false
    private var lastPresenceToken: String? = null

    @Volatile
    private var pausedPresenceGate = PausedPresenceGate.FollowPreference

    @Volatile
    private var discordServiceStopping = false

    @Volatile
    private var lastDiscordPresenceDecision: DiscordPresenceDecision? = null

    @Volatile
    private var activeDiscordHoldState: ActiveHoldState? = null

    private var activeDiscordHoldTimeoutJob: Job? = null

    @Volatile
    private var lastAppliedVisiblePresence: LastAppliedVisiblePresence? = null

    private val discordSyncEpoch = AtomicLong(0L)
    private val discordSyncRequests = Channel<DiscordSyncRequest>(Channel.CONFLATED)
    private var discordSyncWorkerJob: Job? = null
    private val pendingDiscordRefreshWaiters = mutableListOf<CompletableDeferred<Boolean>>()
    private val discordRefreshWaitersMutex = Mutex()
    private val toggleLikeMutex = Mutex()

    @Volatile
    private var lastLoginRecoveryPrompt: Pair<String, Long>? = null
    private val playbackStreamRecoveryTracker = PlaybackStreamRecoveryTracker()
    private var playbackErrorRecoveryJob: Job? = null
    private var nextHistorySessionToken = 0L
    private var currentHistorySessionToken = 0L
    private var currentHistoryMediaId: String? = null
    private var currentHistoryAccumulatedPlayMs = 0L
    private var currentHistoryStartedAtElapsedMs: Long? = null
    private var currentHistoryEventId: Long? = null
    private var currentHistoryImmediateAttempted = false
    private var currentHistorySessionQueued = false
    private var historyThresholdJob: Job? = null
    private val pendingHistoryFinalizations = mutableMapOf<String, MutableList<PendingHistoryFinalization>>()
    private val historyRecordingJobs = ConcurrentHashMap<Long, kotlinx.coroutines.Deferred<ImmediateHistoryResult>>()
    private lateinit var authoritativeStatisticsTracker: AndroidStatisticsTracker
    @Volatile
    private var authoritativeStatisticsEligible = true

    val currentMediaMetadata = MutableStateFlow<moe.rukamori.archivetune.models.MediaMetadata?>(null)
    val queueRestoreCompleted = MutableStateFlow(false)
    val infiniteQueueLoading = MutableStateFlow(false)
    private val playerInitialized = MutableStateFlow(false)
    private val currentSong =
        currentMediaMetadata
            .flatMapLatest { mediaMetadata ->
                database.song(mediaMetadata?.id)
            }.flowOn(Dispatchers.IO)
            .stateIn(scope, SharingStarted.Lazily, null)
    private val currentFormat =
        currentMediaMetadata
            .flatMapLatest { mediaMetadata ->
                database.format(mediaMetadata?.id)
            }.flowOn(Dispatchers.IO)

    private val normalizeFactor = MutableStateFlow(1f)
    private val playbackParametersToPersist = MutableStateFlow<PersistedPlaybackParameters?>(null)
    private var playbackParametersRestored = false
    private val audioNormalizationFactorCache = ConcurrentHashMap<String, Float>()
    private var audioNormalizationEnabled = true
    var playerVolume = MutableStateFlow(1f)
    private val audioFocusVolumeFactor: StateFlow<Float>
        get() = audioFocusCoordinator.volumeFactor
    private var effectiveVolumeRampJob: Job? = null
    private var crossfadeEnabled = false
    private var crossfadeDurationMs = 0L
    private var crossfadeGapless = false
    private var crossfadeTriggerJob: Job? = null
    private var crossfadeJob: Job? = null
    private var secondaryCrossfadePlayer: ExoPlayer? = null
    private var secondaryCrossfadeTarget: CrossfadeTarget? = null
    private var isCrossfading = false
    private var isCrossfadeTransitionAudible = false
    private var crossfadeHandoffInProgress = false
    private var crossfadeHandoffParkingPrimary = false
    private var crossfadeBaseVolume = 1f
    private var crossfadeIncomingBaseVolume = 1f
    private var crossfadeProgress = 0f
    private var crossfadeHandoffProgress = 0f
    private var crossfadePlaybackRequested = false
    private var crossfadeSuppressedMediaId: String? = null
    private val nextTrackPreResolutionPolicy = NextTrackPreResolutionPolicy()
    private var nextTrackPreResolutionJob: Job? = null
    private var lyricsPreloadManager: LyricsPreloadManager? = null

    private val secondaryCrossfadeListener =
        object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Timber.tag(TAG).w(error, "Secondary crossfade player failed")
                scope.launch {
                    abortCrossfadeAndResumePrimary("secondary_player_error")
                }
            }
        }

    private data class CrossfadeConfig(
        val enabled: Boolean,
        val durationSeconds: Float,
        val gapless: Boolean,
    )

    private data class DiscordSyncRequest(
        val epoch: Long,
        val reason: String,
        val force: Boolean,
    )

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    private class StaleDiscordSyncException : CancellationException("Stale Discord sync request")

    private data class CrossfadeTarget(
        val index: Int,
        val mediaId: String,
    )

    private data class PlaybackRecoverySnapshot(
        val mediaId: String,
        val positionMs: Long,
        val playWhenReady: Boolean,
    )

    private data class PendingHistoryFinalization(
        val sessionToken: Long,
        val eventId: Long?,
    )

    private data class ImmediateHistoryResult(
        val eventId: Long?,
    )

    private fun ResolvedAudioStream.toPlaybackData(mediaId: String): YTPlayerUtils.PlaybackData {
        val resolvedMimeType =
            if (codecs.isBlank()) {
                mimeType
            } else {
                "$mimeType; codecs=\"$codecs\""
            }
        val tracking =
            playbackTrackingUrl?.let { url ->
                PlayerResponse.PlaybackTracking(
                    videostatsPlaybackUrl = PlayerResponse.PlaybackTracking.VideostatsPlaybackUrl(url),
                    videostatsWatchtimeUrl = null,
                    atrUrl = null,
                )
            }
        return YTPlayerUtils.PlaybackData(
            audioConfig =
                PlayerResponse.PlayerConfig.AudioConfig(
                    loudnessDb = loudnessDb,
                    perceptualLoudnessDb = perceptualLoudnessDb,
                ),
            videoDetails =
                PlayerResponse.VideoDetails(
                    videoId = mediaId,
                    title = title,
                    lengthSeconds = durationSeconds?.toString(),
                ),
            playbackTracking = tracking,
            format =
                PlayerResponse.StreamingData.Format(
                    itag = formatId,
                    url = url,
                    mimeType = resolvedMimeType,
                    bitrate = bitrate,
                    width = null,
                    height = null,
                    contentLength = contentLength.takeIf { it > 0L },
                    quality = "",
                    fps = null,
                    qualityLabel = null,
                    averageBitrate = bitrate,
                    audioQuality = null,
                    approxDurationMs = durationSeconds?.times(1_000L)?.toString(),
                    audioSampleRate = sampleRate,
                    audioChannels = null,
                    loudnessDb = loudnessDb,
                    lastModified = null,
                    signatureCipher = null,
                    cipher = null,
                ),
            streamUrl = url,
            streamExpiresInSeconds =
                ((expiresAtMs - System.currentTimeMillis()) / 1_000L)
                    .coerceIn(1L, Int.MAX_VALUE.toLong())
                    .toInt(),
            authFingerprint = authFingerprint,
        )
    }

    private fun isAppInForeground(): Boolean {
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val appProcesses = activityManager.runningAppProcesses ?: return false
        return appProcesses.any { processInfo ->
            processInfo.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
                processInfo.processName == packageName
        }
    }

    private fun promptLoginRecovery(
        mediaId: String,
        targetUrl: String,
    ) {
        if (!isAppInForeground()) return

        val now = System.currentTimeMillis()
        val lastPrompt = lastLoginRecoveryPrompt
        if (lastPrompt?.first == mediaId && now - lastPrompt.second < 10000L) return
        lastLoginRecoveryPrompt = mediaId to now

        val deepLink = Uri.parse("archivetune://login?url=${Uri.encode(targetUrl)}")
        val intent =
            Intent(Intent.ACTION_VIEW, deepLink, this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

        runCatching {
            startActivity(intent)
        }.onFailure {
            Timber.e(it, "Failed to open login recovery for %s", mediaId)
        }
    }

    private fun Throwable.isRequestTimeout(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (current is SocketTimeoutException) return true
            if (current is YoutubeiException && current.kind == YoutubeiFailureKind.TIMEOUT) return true
            if (current.message?.contains("Request timeout has expired", ignoreCase = true) == true) return true
            current = current.cause
        }
        return false
    }

    private fun Throwable.isNetworkConnectionFailure(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (current is ConnectException || current is UnknownHostException) return true
            current = current.cause
        }
        return false
    }

    private fun isNetworkCurrentlyConnected(): Boolean =
        isNetworkConnected.value ||
            (::connectivityObserver.isInitialized && connectivityObserver.isCurrentlyConnected())

    private fun Throwable.isTransientNetworkFailure(): Boolean =
        isRequestTimeout() || isNetworkConnectionFailure()

    lateinit var sleepTimer: SleepTimer

    @Inject
    @PlayerCache
    lateinit var playerCache: Cache

    @Inject
    @DownloadCache
    lateinit var downloadCache: Cache

    lateinit var localPlayer: ExoPlayer
        private set
    lateinit var player: Player
        private set
    lateinit var stemPlayback: AndroidStemPlaybackCoordinator
        private set
    internal lateinit var beatAnalysis: moe.rukamori.archivetune.audio.AndroidBeatAnalysisCoordinator
        private set
    internal val currentBeatAnalysis: kotlinx.coroutines.flow.StateFlow<moe.rukamori.archivetune.audio.AndroidBeatGrid?>
        get() = beatAnalysis.currentAnalysis
    private lateinit var castPlaybackRepository: CastPlaybackRepository
    private lateinit var mediaSession: MediaLibrarySession

    private var isAudioEffectSessionOpened = false
    private var openedAudioSessionId: Int? = null
    val eqCapabilities = MutableStateFlow<EqCapabilities?>(null)
    private val desiredEqSettings =
        MutableStateFlow(
            EqSettings(
                enabled = false,
                bandLevelsMb = emptyList(),
                outputGainEnabled = false,
                outputGainMb = 0,
                bassBoostEnabled = false,
                bassBoostStrength = 0,
                virtualizerEnabled = false,
                virtualizerStrength = 0,
                autoHeadroomEnabled = false,
            ),
        )

    private var audioEffectsSessionId: Int? = null
    private var audioEffectsInitializationJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private val audioEffectPlayerListener =
        object : Player.Listener {
            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                if (events.containsAny(
                        Player.EVENT_AUDIO_SESSION_ID,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) {
                    reconcileAudioEffectSession()
                }
            }
        }

    private var lastDiscordUpdateTime = 0L

    private var scrobbleManager: moe.rukamori.archivetune.utils.ScrobbleManager? = null

    private lateinit var widgetUpdater: MusicServiceWidgetUpdater

    val autoAddedMediaIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    private var consecutivePlaybackErr = 0

    val maxSafeGainFactor = MAX_AUDIO_NORMALIZATION_FACTOR

    @Volatile
    private var hasCalledStartForeground = false

    val togetherSessionState =
        MutableStateFlow<moe.rukamori.archivetune.together.TogetherSessionState>(
            moe.rukamori.archivetune.together.TogetherSessionState.Idle,
        )
    private var togetherServer: moe.rukamori.archivetune.together.TogetherServer? = null
    private var togetherOnlineHost: moe.rukamori.archivetune.together.TogetherOnlineHost? = null
    private var togetherQuickTunnel: moe.rukamori.archivetune.together.AndroidCloudflaredQuickTunnel? = null
    private var togetherClient: moe.rukamori.archivetune.together.TogetherClient? = null
    private var togetherBroadcastJob: Job? = null
    private var togetherOnlineConnectJob: Job? = null
    private var togetherClientEventsJob: Job? = null
    private var togetherHeartbeatJob: Job? = null
    private var togetherHostInactivityJob: Job? = null
    private var togetherHostInactivityEndSession: (suspend () -> Unit)? = null
    private var togetherClock: moe.rukamori.archivetune.together.TogetherClock? = null
    private var togetherSelfParticipantId: String? = null
    private var togetherAuthorityParticipantId: String? = null
    private var togetherLastAppliedQueueHash: String? = null
    private var togetherIsOnlineSession: Boolean = false

    @Volatile
    private var togetherApplyingRemote: Boolean = false

    @Volatile
    private var togetherSuppressEchoUntilElapsedMs: Long = 0L

    @Volatile
    private var togetherLastAppliedRoomStateSentAtElapsedMs: Long = 0L

    @Volatile
    private var togetherLastRemoteAppliedPlayWhenReady: Boolean? = null

    @Volatile
    private var togetherLastRemoteAppliedIndex: Int = -1

    @Volatile
    private var togetherLastSentControlAtElapsedMs: Long = 0L

    @Volatile
    private var togetherLastSentControlAction: moe.rukamori.archivetune.together.ControlAction? = null

    @Volatile
    private var togetherPendingGuestControl: TogetherPendingGuestControl? = null

    private fun isTogetherApplyingRemote(): Boolean = togetherApplyingRemote

    private val togetherHostId: String = "host"
    private val togetherParticipantNames = ConcurrentHashMap<String, String>()
    private var lastTogetherNoticeAtElapsedMs: Long = 0L
    private var lastTogetherNoticeKey: String? = null

    private data class TogetherPendingGuestControl(
        val desiredIsPlaying: Boolean? = null,
        val desiredIndex: Int? = null,
        val desiredTrackId: String? = null,
        val requestedAtElapsedMs: Long,
        val expiresAtElapsedMs: Long,
    )

    private fun showTogetherNotice(
        message: String,
        key: String? = null,
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        val normalizedKey = key ?: message
        if (normalizedKey == lastTogetherNoticeKey && now - lastTogetherNoticeAtElapsedMs < 1200L) return
        lastTogetherNoticeKey = normalizedKey
        lastTogetherNoticeAtElapsedMs = now
        scope.launch(SilentHandler) {
            Toast.makeText(this@MusicService, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTogetherParticipantNotification(
        participantName: String,
        joined: Boolean,
    ) {
        val normalizedName = participantName.trim().ifBlank { getString(R.string.together_unknown_participant) }
        val contentText =
            getString(
                if (joined) {
                    R.string.together_participant_joined_notification
                } else {
                    R.string.together_participant_left_notification
                },
                normalizedName,
            )
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat
                .Builder(this, TOGETHER_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.small_icon)
                .setContentTitle(getString(R.string.music_together))
                .setContentText(contentText)
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()

        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(TOGETHER_PARTICIPANT_NOTIFICATION_ID, notification)
        }.onFailure { error ->
            Timber.tag("Together").v(error, "Unable to show participant notification")
        }
        hyperIslandCoordinator?.showTransientPartyEvent(
            title = getString(R.string.music_together),
            message = contentText,
        )
    }

    private fun showTogetherInactivityNotification() {
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            NotificationCompat
                .Builder(this, TOGETHER_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.small_icon)
                .setContentTitle(getString(R.string.music_together))
                .setContentText(getString(R.string.together_room_closed_inactivity_notification))
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()

        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(TOGETHER_INACTIVITY_NOTIFICATION_ID, notification)
        }.onFailure { error ->
            Timber.tag("Together").v(error, "Unable to show inactivity notification")
        }
    }

    private fun cancelTogetherHostInactivityTimeout() {
        togetherHostInactivityJob?.cancel()
        togetherHostInactivityJob = null
    }

    private fun scheduleTogetherHostInactivityTimeout(
        sessionId: String,
        endOnlineSession: (suspend () -> Unit)? = togetherHostInactivityEndSession,
    ) {
        cancelTogetherHostInactivityTimeout()
        togetherHostInactivityEndSession = endOnlineSession
        togetherHostInactivityJob =
            ioScope.launch(SilentHandler) {
                delay(TOGETHER_HOST_INACTIVITY_TIMEOUT_MS)

                val currentState = togetherSessionState.value
                val isCurrentHostSession =
                    when (currentState) {
                        is moe.rukamori.archivetune.together.TogetherSessionState.Hosting -> {
                            currentState.sessionId == sessionId
                        }

                        is moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline -> {
                            currentState.sessionId == sessionId
                        }

                        is moe.rukamori.archivetune.together.TogetherSessionState.Joined -> {
                            currentState.sessionId == sessionId &&
                                currentState.role is moe.rukamori.archivetune.together.TogetherRole.Host
                        }

                        else -> {
                            false
                        }
                    }
                val isLocalAuthority =
                    togetherAuthorityParticipantId == null ||
                        togetherAuthorityParticipantId == togetherHostId
                val participants =
                    togetherServer?.currentParticipants()
                        ?: togetherOnlineHost?.currentParticipants()
                        ?: emptyList()
                val hasConnectedGuest =
                    participants.any { participant ->
                        participant.id != togetherHostId &&
                            participant.isConnected &&
                            !participant.isPending
                    }
                if (!isCurrentHostSession ||
                    !isLocalAuthority ||
                    togetherParticipantNames.isNotEmpty() ||
                    hasConnectedGuest
                ) {
                    togetherHostInactivityJob = null
                    return@launch
                }

                togetherHostInactivityJob = null
                runCatching { endOnlineSession?.invoke() }
                    .onFailure { error ->
                        Timber.tag("Together").w(error, "Unable to end inactive online room")
                    }
                stopTogetherInternal()
                togetherSessionState.value = moe.rukamori.archivetune.together.TogetherSessionState.Idle
                showTogetherInactivityNotification()
                scheduleStopIfIdle()
            }
    }

    private suspend fun getOrCreateTogetherClientId(): String {
        val existing = dataStore.getAsync(TogetherClientIdKey)?.trim().orEmpty()
        if (existing.isNotBlank()) return existing
        val generated =
            java.util.UUID
                .randomUUID()
                .toString()
        dataStore.edit { prefs -> prefs[TogetherClientIdKey] = generated }
        return generated
    }

    private fun ensureStartedAsForeground() {
        if (hasCalledStartForeground) return

        val notification =
            try {
                val contentIntent =
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )

                NotificationCompat
                    .Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.drawable.small_icon)
                    .setContentTitle(getString(R.string.music_player))
                    .setContentText(getString(R.string.app_name))
                    .setContentIntent(contentIntent)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .build()
            } catch (e: Exception) {
                reportException(e)
                return
            }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            hasCalledStartForeground = true
        } catch (e: Exception) {
            reportException(e)
        }
    }

    private fun promoteToStartedService() {
        runCatching { startService(Intent(this, MusicService::class.java)) }
            .onFailure { reportException(it) }
    }

    private fun keepTogetherServiceAlive() {
        cancelIdleStop()
        promoteToStartedService()
        ensureStartedAsForeground()
    }

    private fun cancelIdleStop() {
        idleStopJob?.cancel()
        idleStopJob = null
    }

    private fun hasResumablePlaybackNotification(): Boolean {
        val state = player.playbackState
        return player.mediaItemCount > 0 &&
            player.currentMediaItem != null &&
            state != Player.STATE_IDLE &&
            state != Player.STATE_ENDED
    }

    private fun stopForegroundAndSelf() {
        cancelIdleStop()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                stopForeground(true)
            }
        }
        hasCalledStartForeground = false
        stopSelf()
    }

    private val inFlightRecoverSongs: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val togetherBroadcastWakeup = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    var isUiForeground: Boolean = false

    @Volatile
    private var isScreenInteractive: Boolean = true

    private var uiLifecycleObserver: LifecycleEventObserver? = null
    private var beatAnalysisScreenReceiverRegistered = false
    private var lastWakeMode: Int = C.WAKE_MODE_NETWORK

    @Volatile
    private var lastSavedQueueFingerprint: QueuePersistenceFingerprint? = null

    private val beatAnalysisScreenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenInteractive = false
                        if (::beatAnalysis.isInitialized) {
                            beatAnalysis.suspendAnalysis()
                        }
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        isScreenInteractive = true
                        if (::beatAnalysis.isInitialized && dataStore.get(moe.rukamori.archivetune.constants.BeatSyncedVisualsEnabledKey, true)) {
                            updateBeatAnalysisQueue()
                        }
                    }
                }
            }
        }

    private fun isActiveNetworkMeteredSafe(): Boolean =
        if (::connectivityManager.isInitialized) {
            runCatching { connectivityManager.isActiveNetworkMetered }.getOrDefault(false)
        } else {
            runCatching { getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true }.getOrDefault(false)
        }

    private fun isScreenCurrentlyInteractive(): Boolean {
        val pm = getSystemService(PowerManager::class.java) ?: return isScreenInteractive
        return runCatching { pm.isInteractive }.getOrDefault(isScreenInteractive).also {
            isScreenInteractive = it
        }
    }

    private fun isBeatAnalysisExecutionAllowed(): Boolean =
        isUiForeground && isScreenCurrentlyInteractive()

    private fun requestImmediateTogetherBroadcast() {
        togetherBroadcastWakeup.trySend(Unit)
    }

    private fun isMediaItemLocalOrFullyCached(mediaItem: MediaItem): Boolean {
        val localConfig = mediaItem.localConfiguration ?: return false
        val uri = localConfig.uri
        val mediaId = (localConfig.customCacheKey ?: mediaItem.mediaId).trim()
        if (mediaId.isLocalMediaId() || uri.bypassesPlaybackCache()) return true
        if (mediaId.isBlank() || mediaId in cacheBypassMediaIds) return false
        return runCatching {
            downloadCache.isFullyCached(mediaId) ||
                playerCache.isFullyCached(mediaId) ||
                isFullyCachedWithKnownFormatLength(mediaId)
        }.getOrDefault(false)
    }

    private fun resolveKnownContentLength(mediaId: String): Long =
        runCatching { ContentMetadata.getContentLength(downloadCache.getContentMetadata(mediaId)) }
            .getOrDefault(C.LENGTH_UNSET.toLong())
            .takeIf { it > 0L }
            ?: runCatching { ContentMetadata.getContentLength(playerCache.getContentMetadata(mediaId)) }
                .getOrDefault(C.LENGTH_UNSET.toLong())
                .takeIf { it > 0L }
            ?: database.getFormatByIdBlocking(mediaId)?.contentLength?.takeIf { it > 0L }
            ?: C.LENGTH_UNSET.toLong()

    private fun isFullyCachedWithKnownFormatLength(mediaId: String): Boolean {
        val length = database.getFormatByIdBlocking(mediaId)?.contentLength?.takeIf { it > 0L } ?: return false
        return downloadCache.isCached(mediaId, 0L, length) || playerCache.isCached(mediaId, 0L, length)
    }

    private fun updatePlayerWakeMode() {
        if (!::localPlayer.isInitialized || !::player.isInitialized) return
        val mediaItem = player.currentMediaItem ?: return
        val mediaId = mediaItem.mediaId
        ioScope.launch {
            val isLocalOrCached = isMediaItemLocalOrFullyCached(mediaItem)
            val targetMode = if (isLocalOrCached) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
            withContext(Dispatchers.Main) {
                if (!::localPlayer.isInitialized || !::player.isInitialized) return@withContext
                if (player.currentMediaItem?.mediaId != mediaId) return@withContext
                if (targetMode != lastWakeMode) {
                    lastWakeMode = targetMode
                    localPlayer.setWakeMode(targetMode)
                }
            }
        }
    }

    private data class QueuePersistenceFingerprint(
        val queueTitle: String?,
        val itemCount: Int,
        val itemIdsHash: Long,
        val currentMediaItemIndex: Int,
        val currentPositionMs: Long,
        val playWhenReady: Boolean,
        val repeatMode: Int,
        val shuffleModeEnabled: Boolean,
        val volume: Float,
        val playbackState: Int,
    )

    private fun computeQueuePersistenceFingerprint(
        queueTitle: String?,
        items: List<MediaMetadata>,
        currentMediaItemIndex: Int,
        currentPositionMs: Long,
        playWhenReady: Boolean,
        repeatMode: Int,
        shuffleModeEnabled: Boolean,
        volume: Float,
        playbackState: Int,
    ): QueuePersistenceFingerprint {
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        for (item in items) {
            for (ch in item.id) {
                hash = (hash xor ch.code.toLong()) * 1099511628211L
            }
            hash = (hash xor 0x1FL) * 1099511628211L
        }
        return QueuePersistenceFingerprint(
            queueTitle = queueTitle,
            itemCount = items.size,
            itemIdsHash = hash,
            currentMediaItemIndex = currentMediaItemIndex,
            currentPositionMs = currentPositionMs,
            playWhenReady = playWhenReady,
            repeatMode = repeatMode,
            shuffleModeEnabled = shuffleModeEnabled,
            volume = volume,
            playbackState = playbackState,
        )
    }

    private fun detachForegroundPreservingNotification() {
        cancelIdleStop()
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        }
        hasCalledStartForeground = false
    }

    private fun scheduleStopIfIdle() {
        if (hasBoundClients) return
        val togetherIdle = togetherSessionState.value is moe.rukamori.archivetune.together.TogetherSessionState.Idle
        if (!togetherIdle) {
            cancelIdleStop()
            return
        }

        if (hasResumablePlaybackNotification()) {
            val activelyPlayingOrBuffering =
                player.isPlaying ||
                    player.playWhenReady ||
                    player.playbackState == Player.STATE_BUFFERING
            if (activelyPlayingOrBuffering) {
                cancelIdleStop()
                promoteToStartedService()
                ensureStartedAsForeground()
                return
            }

            // Paused while backgrounded: detach from foreground after a short grace period so Android
            // can place the service in standby while preserving the resumable Media3 notification.
            cancelIdleStop()
            idleStopJob =
                scope.launch {
                    delay(PAUSED_DETACH_GRACE_MS)
                    if (hasBoundClients) return@launch
                    if (!hasResumablePlaybackNotification()) return@launch
                    if (player.isPlaying || player.playWhenReady || player.playbackState == Player.STATE_BUFFERING) return@launch
                    if (togetherSessionState.value !is moe.rukamori.archivetune.together.TogetherSessionState.Idle) return@launch
                    detachForegroundPreservingNotification()
                }
            return
        }

        val state = player.playbackState
        val delayMs =
            when (state) {
                Player.STATE_ENDED, Player.STATE_IDLE -> 30_000L
                else -> 60_000L
            }

        cancelIdleStop()
        idleStopJob =
            scope.launch {
                delay(delayMs)
                if (hasBoundClients) return@launch
                if (hasResumablePlaybackNotification()) return@launch
                if (togetherSessionState.value !is moe.rukamori.archivetune.together.TogetherSessionState.Idle) return@launch
                stopForegroundAndSelf()
            }
    }

    override fun onCreate() {
        super.onCreate()
        equalizerPlaybackController.attach(this)
        ensureScopesActive()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = getSystemService(NotificationManager::class.java)
                nm?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.music_player),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
                nm?.createNotificationChannel(
                    NotificationChannel(
                        TOGETHER_NOTIFICATION_CHANNEL_ID,
                        getString(R.string.music_together),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
        } catch (e: Exception) {
            reportException(e)
        }

        localPlayer =
            ExoPlayer
                .Builder(this)
                .setMediaSourceFactory(createMediaSourceFactory())
                .setRenderersFactory(createRenderersFactory())
                .setLoadControl(createPrimaryLoadControl())
                .setTrackSelector(DefaultTrackSelector(this, SafeTrackSelectionFactory()))
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setAudioAttributes(
                    playbackAudioAttributes(),
                    false,
                ).setSeekBackIncrementMs(5000)
                .setSeekForwardIncrementMs(5000)
                .setDeviceVolumeControlEnabled(true)
                .build()
                .apply {
                    addAnalyticsListener(PlaybackStatsListener(false, this@MusicService))
                    addListener(audioEffectPlayerListener)
                    setOffloadEnabled(false)
                }
        castPlaybackRepository = CastPlaybackRepositoryLocator.get(this)
        val basePlayer =
            castPlaybackRepository
                .createPlayer(
                    context = this,
                    localPlayer = localPlayer,
                    mediaItemResolver =
                        object : CastMediaItemResolver {
                            override fun resolveForCast(mediaItem: MediaItem): MediaItem =
                                resolveMediaItemForCast(mediaItem)

                            override fun mimeTypeForCast(mediaItem: MediaItem): String? =
                                mediaItem.localConfiguration?.mimeType
                                    ?.toCastMimeType()
                                    ?: mediaItem.localConfiguration
                                        ?.customCacheKey
                                        ?.let(castMimeTypeCache::get)
                                    ?: castMimeTypeCache.get(mediaItem.mediaId)
                        },
                )
        player =
            object : ForwardingPlayer(basePlayer) {
                override fun getPlayWhenReady(): Boolean =
                    if (crossfadeHandoffParkingPrimary && crossfadePlaybackRequested) {
                        true
                    } else {
                        super.getPlayWhenReady()
                    }

                override fun seekToNext() {
                    if (!handleCrossfadeSkipNext(wrappedPlayer)) {
                        super.seekToNext()
                    }
                }

                override fun seekToNextMediaItem() {
                    if (!handleCrossfadeSkipNext(wrappedPlayer)) {
                        super.seekToNextMediaItem()
                    }
                }
            }.apply {
                    addListener(this@MusicService)
                    sleepTimer = SleepTimer(scope, this, this@MusicService)
                    addListener(sleepTimer)
                }
        stemPlayback =
            AndroidStemPlaybackCoordinator(
                context = this,
                primaryPlayer = localPlayer,
                cache = AndroidStemCache(java.io.File(cacheDir, "stems")),
                mixStore = AndroidStemMixStore(java.io.File(filesDir, "stems/mixes.properties")),
                scope = scope,
                audioAttributes = playbackAudioAttributes(),
                masterVolumeProvider = ::currentEffectivePlayerVolume,
                onRendererActiveChanged = ::onStemRendererActiveChanged,
                castConnectedProvider = ::isCastConnected,
                sourceResolver = ::resolveStemInput,
            )
        isScreenInteractive = getSystemService(PowerManager::class.java)?.isInteractive != false
        val processLifecycle = ProcessLifecycleOwner.get().lifecycle
        isUiForeground = processLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        uiLifecycleObserver =
            LifecycleEventObserver { _, _ ->
                val foreground = processLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (isUiForeground != foreground) {
                    isUiForeground = foreground
                    if (::beatAnalysis.isInitialized) {
                        if (foreground && isScreenCurrentlyInteractive() &&
                            dataStore.get(moe.rukamori.archivetune.constants.BeatSyncedVisualsEnabledKey, true)
                        ) {
                            updateBeatAnalysisQueue()
                        } else if (!foreground) {
                            beatAnalysis.suspendAnalysis()
                        }
                    }
                }
            }.also { processLifecycle.addObserver(it) }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                beatAnalysisScreenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            beatAnalysisScreenReceiverRegistered = true
        }

        beatAnalysis =
            moe.rukamori.archivetune.audio.AndroidBeatAnalysisCoordinator(
                context = this,
                scope = ioScope,
                resolveInput = ::resolveBeatAnalysisInput,
            )
        dataStore.data
            .map { preferences -> preferences[moe.rukamori.archivetune.constants.BeatSyncedVisualsEnabledKey] ?: true }
            .distinctUntilChanged()
            .collect(scope) { enabled ->
                if (enabled) updateBeatAnalysisQueue() else beatAnalysis.update(null, null)
            }
        val authoritativeStatisticsStore = AndroidStatisticsStore(database)
        authoritativeStatisticsTracker =
            AndroidStatisticsTracker(
                sink =
                    object : AndroidStatisticsSink {
                        override fun recordAudible(
                            song: AndroidStatisticsSong,
                            startEpochMs: Long,
                            durationMs: Long,
                            playAtEpochMs: Long?,
                        ) {
                            ioScope.launch(SilentHandler) {
                                authoritativeStatisticsStore.recordAudible(
                                    song = song,
                                    startEpochMs = startEpochMs,
                                    durationMs = durationMs,
                                    playAtEpochMs = playAtEpochMs,
                                )
                            }
                        }
                    },
                clock = SystemAndroidStatisticsClock,
            )
        castPlaybackRepository.screenState.collect(scope) { castState ->
            stemPlayback.onCastConnectionChanged(
                (castState as? CastScreenState.Success)?.uiState?.isConnected == true,
            )
        }
        sponsorBlockPlaybackController.attach(player, scope)
        playerInitialized.value = true
        observePlaybackPreloadConfiguration()
            .collect(scope) { configuration ->
                playbackPreloadConfiguration = configuration
                updateNextStreamPreload()
            }
        database
            .blockedArtistIds()
            .map { ids -> ids.toSet() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .collect(scope) { updatedBlockedArtistIds ->
                blockedArtistIds = updatedBlockedArtistIds
                removeBlockedArtistItems(updatedBlockedArtistIds)
            }
        dataStore.data
            .map { preferences -> preferences[HideVideoKey] ?: false }
            .distinctUntilChanged()
            .collect(scope) { shouldHideMusicVideos ->
                hideMusicVideos = shouldHideMusicVideos
                if (shouldHideMusicVideos) {
                    removeMusicVideoItems()
                }
            }
        widgetUpdater =
            MusicServiceWidgetUpdater(
                service = this,
                player = player,
                scope = scope,
                loadWidgetInsights = loadWidgetInsightsUseCase,
            )
        hyperIslandCoordinator =
            moe.rukamori.archivetune.utils.oem.hyperisland
                .HyperIslandPlaybackCoordinator(
                    service = this,
                    player = player,
                    scope = scope,
                    currentMediaMetadata = currentMediaMetadata,
                    currentSong = currentSong,
                    currentFormat = currentFormat,
                    sleepTimerState = sleepTimer.stateFlow,
                    togetherSessionState = togetherSessionState,
                    prepareLyricsUseCase = prepareLyricsUseCase,
                    androidLyricsAligner = androidLyricsAligner,
                    aiTaskTracker = hyperIslandAiTaskTracker,
                ).also { it.start() }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioOutputResolver = AudioOutputResolver(audioManager)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            audioManager.setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL)
        }
        wakeLock =
            (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ArchiveTune:Playback")
                .also { it.setReferenceCounted(false) }
        setupAudioFocusRequest()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, android.os.Handler(mainLooper))
        audioDeviceCallbackRegistered = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            registerMediaRouter2Callback()
        }
        lastAudioOutputDeviceSignature = currentAudioOutputDeviceSignature()
        refreshAudioOutputDevices()

        mediaLibrarySessionCallback.apply {
            toggleLike = ::toggleLike
            toggleStartRadio = ::toggleStartRadio
            toggleLibrary = ::toggleLibrary
            carMediaButtonPreferences = ::buildAndroidAutoButtons
        }
        val mediaSessionBuilder = MediaLibrarySession.Builder(this, player, mediaLibrarySessionCallback)
            .setBitmapLoader(CoilBitmapLoader(this, scope))
        if (BuildConfig.DEVICE != "automotive") {
            mediaSessionBuilder.setSessionActivity(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
        }
        mediaSession = mediaSessionBuilder.build()
        setMediaNotificationProvider(
            ArchiveTuneMediaNotificationProvider(
                context = this,
                smallIconResId = R.drawable.small_icon,
            ),
        )
        addSession(mediaSession)

        updateNotification()
        scope.launch {
            combine(
                androidAutoSettings.configuration,
                androidAutoSettings.networkState,
            ) { configuration, networkState -> configuration to networkState }
                .collect { (configuration, networkState) ->
                    updateAndroidAutoButtons(configuration)
                    mediaSession.notifyChildrenChanged(ROOT, 4, null)
                    val homeItemCount = if (
                        configuration.onlineRecommendations &&
                        networkState.online &&
                        (configuration.meteredPlayback || !networkState.metered)
                    ) 5 else 4
                    mediaSession.notifyChildrenChanged(HOME, homeItemCount, null)
                    mediaSession.notifyChildrenChanged(LIBRARY, 5, null)
                }
        }
        player.repeatMode = REPEAT_MODE_OFF

        scope.launch(Dispatchers.IO) {
            val prefs = dataStore.data.first()
            val repeatMode = prefs[RepeatModeKey] ?: REPEAT_MODE_OFF
            val volume = (prefs[PlayerVolumeKey] ?: 1f).coerceIn(0f, 1f)
            val offload = prefs[AudioOffload] ?: false
            val crossfadePrefEnabled = prefs[CrossfadeEnabledKey] ?: false
            val spatialPrefEnabled = prefs[SpatialAudioEnabledKey] ?: false
            val spatialPrefAutoMode = prefs[SpatialAudioAutoModeKey] ?: true
            val spatialPrefStrength = prefs[SpatialAudioStrengthKey] ?: 0.70f
            spatializerRuntime.updateSettings(
                SpatializerSettings(
                    enabled = spatialPrefEnabled,
                    autoMode = spatialPrefAutoMode,
                    strength = spatialPrefStrength,
                ),
                scope,
            )
            val preferredOutputId = prefs[PreferredAudioOutputKey]
            val persistedPlaybackParameters =
                PlaybackParameterPersistence.sanitize(
                    speed = prefs[PlaybackSpeedKey],
                    pitchSemitones = prefs[PlaybackPitchSemitonesKey],
                )
            withContext(Dispatchers.Main) {
                player.repeatMode = repeatMode
                playerVolume.value = volume
                updateAudioOffload(offload && !crossfadePrefEnabled && !spatialPrefEnabled)
                val outputResolution = audioOutputResolver.selectPreferredDevice(preferredOutputId)
                applyPreferredAudioDevice(outputResolution.preferredDevice)
                if (outputResolution.selectionDropped) {
                    ioScope.launch {
                        dataStore.edit { it.remove(PreferredAudioOutputKey) }
                    }
                }
                player.playbackParameters =
                    PlaybackParameters(
                        persistedPlaybackParameters.speed,
                        PlaybackParameterPersistence.semitonesToPitchMultiplier(
                            persistedPlaybackParameters.pitchSemitones,
                        ),
                    )
                playbackParametersRestored = true
            }
        }

        connectivityManager = getSystemService()!!
        connectivityObserver = NetworkConnectivityObserver(this)

        scope.launch {
            connectivityObserver.networkStatus.collect { isConnected ->
                isNetworkConnected.value = isConnected
                if (isConnected && waitingForNetworkConnection.value) {
                    waitingForNetworkConnection.value = false
                    if (player.currentMediaItem != null && player.playWhenReady &&
                        player.playbackState == Player.STATE_IDLE
                    ) {
                        if (!preparePlaybackFromSnapshot(capturePlaybackRecoverySnapshot())) {
                            player.prepare()
                        }
                        player.play()
                    }
                }
            }
        }

        combine(playerVolume, normalizeFactor, audioFocusVolumeFactor) { playerVolume, normalizeFactor, audioFocusVolumeFactor ->
            calculateEffectivePlayerVolume(playerVolume, normalizeFactor, audioFocusVolumeFactor)
        }.collectLatest(scope) { finalVolume ->
            updateEffectiveVolume(finalVolume)
        }

        playerVolume.debounce(1000).collect(ioScope) { volume ->
            dataStore.edit { settings ->
                settings[PlayerVolumeKey] = volume
            }
        }

        playbackParametersToPersist.debounce(300).collect(ioScope) { parameters ->
            parameters ?: return@collect
            dataStore.edit { settings ->
                settings[PlaybackSpeedKey] = parameters.speed
                settings[PlaybackPitchSemitonesKey] = parameters.pitchSemitones
            }
        }

        currentSong.debounce(300).collect(scope) { song ->
            updateNotification()
            requestDiscordSync(
                reason =
                    if (song == null) {
                        "current_song_cleared"
                    } else {
                        "current_song_changed"
                    },
            )
            if (song != null && player.playWhenReady && player.playbackState == Player.STATE_READY) {
                ensurePresenceManager()
            }
        }

        val supportsIslandAutoLyrics =
            moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandEnvironment
                .inspect(this)
                .let { it.supportsNativeHyperIsland || it.supportsAndroidLiveUpdates }

        combine(
            currentMediaMetadata.distinctUntilChangedBy { it?.id },
            dataStore.data.map { prefs ->
                val showLyrics = prefs[ShowLyricsKey] ?: false
                val hyperPrefs =
                    moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPreferences
                        .fromPreferences(prefs)
                val islandWantsLyrics =
                    supportsIslandAutoLyrics &&
                        hyperPrefs.enabled &&
                        (
                            (hyperPrefs.nowPlayingEnabled && hyperPrefs.expandedLyricsEnabled) ||
                                hyperPrefs.statusBarLyricsBroadcast
                        )
                showLyrics to islandWantsLyrics
            }.distinctUntilChanged(),
        ) { mediaMetadata, flags ->
            Triple(mediaMetadata, flags.first, flags.second)
        }.collectLatest(ioScope) { (mediaMetadata, showLyrics, islandWantsLyrics) ->
            val shouldFetchForIsland =
                islandWantsLyrics &&
                    isScreenCurrentlyInteractive() &&
                    !isLowDataModeActive() &&
                    isNetworkCurrentlyConnected()
            if ((showLyrics || shouldFetchForIsland) && mediaMetadata != null && !mediaMetadata.isPodcast && database
                    .lyrics(mediaMetadata.id)
                    .first() == null
            ) {
                val lyrics = lyricsHelper.getLyrics(mediaMetadata)
                database.query {
                    insertLyricsIfAbsent(
                        id = mediaMetadata.id,
                        lyrics = lyrics,
                    )
                }
            }
        }

        dataStore.data
            .map { it[SkipSilenceKey] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) {
                localPlayer.skipSilenceEnabled = it
                secondaryCrossfadePlayer?.skipSilenceEnabled = it
            }

        dataStore.data
            .map { it[PauseOnDeviceMuteKey] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) { enabled ->
                pauseOnDeviceMuteEnabled = enabled
                if (!enabled) {
                    wasAutoPausedByDeviceMute = false
                    unregisterMuteRecoveryObserver()
                } else {
                    handleDeviceMuteStateChanged()
                }
            }

        dataStore.data
            .map { (it[DeviceMutePlaybackRecoveryVolumeKey] ?: 0).coerceIn(0, 100) }
            .distinctUntilChanged()
            .collectLatest(scope) { percent ->
                deviceMutePlaybackRecoveryVolumePercent = percent
            }

        dataStore.data
            .map { it[AutoStartOnBluetoothKey] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) { enabled ->
                autoStartOnBluetoothEnabled = enabled
                if (enabled) {
                    registerBluetoothReceiver()
                } else {
                    unregisterBluetoothReceiver()
                }
            }

        combine(
            dataStore.data.map { it[AudioOffload] ?: false },
            dataStore.data.map { it[CrossfadeEnabledKey] ?: false },
            dataStore.data.map { it[SpatialAudioEnabledKey] ?: false },
        ) { offloadEnabled, crossfadeEnabled, spatialEnabled ->
            Triple(offloadEnabled, crossfadeEnabled, spatialEnabled)
        }.distinctUntilChanged()
            .collectLatest(scope) { (offloadEnabled, crossfadeEnabled, spatialEnabled) ->
                val effectiveOffload = offloadEnabled && !crossfadeEnabled && !spatialEnabled
                updateAudioOffload(effectiveOffload)
                if (effectiveOffload) {
                    val skipSilenceEnabled = dataStore.get(SkipSilenceKey, false)
                    if (skipSilenceEnabled) {
                        dataStore.edit { it[SkipSilenceKey] = false }
                        localPlayer.skipSilenceEnabled = false
                    }
                }
            }

        combine(
            dataStore.data.map { it[SpatialAudioEnabledKey] ?: false },
            dataStore.data.map { it[SpatialAudioAutoModeKey] ?: true },
            dataStore.data.map { it[SpatialAudioStrengthKey] ?: 0.70f },
        ) { enabled, autoMode, strength ->
            SpatializerSettings(enabled = enabled, autoMode = autoMode, strength = strength).normalized()
        }.distinctUntilChanged()
            .collectLatest(scope) { spatialSettings ->
                spatializerRuntime.updateSettings(spatialSettings, scope)
            }

        combine(dataStore.data, togetherSessionState) { prefs, togetherState ->
            val enabled = prefs[CrossfadeEnabledKey] ?: false
            val durationSeconds = prefs[CrossfadeDurationKey] ?: 5f
            val gapless = prefs[CrossfadeGaplessKey] ?: true
            CrossfadeConfig(
                enabled = enabled && togetherState is moe.rukamori.archivetune.together.TogetherSessionState.Idle,
                durationSeconds = durationSeconds,
                gapless = gapless,
            )
        }.distinctUntilChanged()
            .collectLatest(scope) { config ->
                crossfadeEnabled = config.enabled
                if (!config.enabled) {
                    crossfadeSuppressedMediaId = null
                }
                crossfadeDurationMs =
                    (config.durationSeconds.coerceIn(0f, 10f) * 1000f)
                        .roundToLong()
                        .coerceAtLeast(0L)
                crossfadeGapless = config.gapless
                if (crossfadeEnabled && crossfadeDurationMs > 0L) {
                    scheduleCrossfade()
                } else {
                    cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                }
            }

        combine(
            dataStore.data
                .map { it[CountPartyListeningInStatisticsKey] ?: true }
                .distinctUntilChanged(),
            togetherSessionState,
        ) { countPartyListening, togetherState ->
            countPartyListening || togetherState is moe.rukamori.archivetune.together.TogetherSessionState.Idle
        }.distinctUntilChanged()
            .collectLatest(scope) { eligible ->
                authoritativeStatisticsEligible = eligible
                sampleAuthoritativeStatistics()
            }

        dataStore.data
            .map { it[WakelockKey] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) { enabled ->
                wakelockEnabled = enabled
                updateWakeLock()
            }

        dataStore.data
            .map(::readEqSettingsFromPrefs)
            .distinctUntilChanged()
            .collectLatest(scope) { settings ->
                desiredEqSettings.value = settings
                applyEqSettingsToEffects(settings)
            }

        combine(
            currentMediaMetadata
                .map { it?.id }
                .distinctUntilChanged(),
            currentFormat,
            dataStore.data
                .map { it[AudioNormalizationKey] ?: true }
                .distinctUntilChanged(),
        ) { mediaId, format, normalizeAudio ->
            normalizeAudio to resolveAudioNormalizationFactor(mediaId, format, normalizeAudio)
        }.distinctUntilChanged()
            .collectLatest(scope) { (normalizeAudio, factor) ->
                audioNormalizationEnabled = normalizeAudio
                normalizeFactor.value = factor
            }

        dataStore.data
            .map { it[DiscordTokenKey] to (it[EnableDiscordRPCKey] ?: true) }
            .debounce(300)
            .distinctUntilChanged()
            .collectLatest(scope) { (key, enabled) ->
                requestDiscordSync(
                    reason =
                        when {
                            !enabled -> "discord_rpc_disabled"
                            key.isNullOrBlank() -> "discord_token_missing"
                            else -> "discord_token_or_toggle_changed"
                        },
                    force = !enabled || key.isNullOrBlank(),
                )
                if (!key.isNullOrBlank() && enabled) {
                    if (player.playbackState == Player.STATE_READY && player.playWhenReady) {
                        currentSong.value?.let {
                            ensurePresenceManager()
                        }
                    }
                }
            }

        dataStore.data
            .map { prefs ->
                (prefs[SmartTrimmerKey] ?: false) to (prefs[MaxSongCacheSizeKey] ?: 1024)
            }.debounce(300)
            .distinctUntilChanged()
            .collectLatest(ioScope) { (enabled, maxSongCacheSizeMb) ->
                if (!enabled) return@collectLatest
                if (maxSongCacheSizeMb <= 0 || maxSongCacheSizeMb == -1) return@collectLatest
                val bytesPerMb = 1024L * 1024L
                val safeSizeMb = maxSongCacheSizeMb.toLong().coerceAtMost(Long.MAX_VALUE / bytesPerMb)
                val limitBytes = safeSizeMb * bytesPerMb
                trimPlayerCacheToBytes(limitBytes)
            }

        dataStore.data
            .map { preferences ->
                val serviceConfig = LastFmServiceConfig.fromPreferences(preferences)
                val enabled = preferences[EnableLastFMScrobblingKey] ?: false
                val hasSession = !preferences[LastFMSessionKey].isNullOrBlank()
                val serviceConfigured = serviceConfig.initialized
                val historyPaused = preferences[PauseListenHistoryKey] ?: false
                enabled && hasSession && serviceConfigured && !historyPaused
            }.debounce(300)
            .distinctUntilChanged()
            .collect(scope) { shouldEnable ->
                if (shouldEnable && scrobbleManager == null) {
                    val delayPercent = dataStore.get(ScrobbleDelayPercentKey, LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT)
                    val minSongDuration = dataStore.get(ScrobbleMinSongDurationKey, LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION)
                    val delaySeconds = dataStore.get(ScrobbleDelaySecondsKey, LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS)

                    scrobbleManager =
                        moe.rukamori.archivetune.utils.ScrobbleManager(
                            ioScope,
                            minSongDuration = minSongDuration,
                            scrobbleDelayPercent = delayPercent,
                            scrobbleDelaySeconds = delaySeconds,
                        )
                    scrobbleManager?.useNowPlaying = dataStore.get(LastFMUseNowPlaying, false)
                } else if (!shouldEnable && scrobbleManager != null) {
                    scrobbleManager?.destroy()
                    scrobbleManager = null
                }
            }

        dataStore.data
            .map { it[LastFMUseNowPlaying] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) {
                scrobbleManager?.useNowPlaying = it
            }

        dataStore.data
            .map { prefs ->
                Triple(
                    prefs[ScrobbleDelayPercentKey] ?: LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT,
                    prefs[ScrobbleMinSongDurationKey] ?: LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION,
                    prefs[ScrobbleDelaySecondsKey] ?: LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS,
                )
            }.distinctUntilChanged()
            .collect(scope) { (delayPercent, minSongDuration, delaySeconds) ->
                scrobbleManager?.let {
                    it.scrobbleDelayPercent = delayPercent
                    it.minSongDuration = minSongDuration
                    it.scrobbleDelaySeconds = delaySeconds
                }
            }

        scope.launch(Dispatchers.IO) {
            runCatching {
                if (dataStore.get(PersistentQueueKey, true)) {
                    playerInitialized.first { it }
                    val persistedQueue = readPersistentObject<PersistQueue>(PERSISTENT_QUEUE_FILE)
                    val persistedPlayerState = readPersistentObject<PersistPlayerState>(PERSISTENT_PLAYER_STATE_FILE)

                    if (persistedQueue != null || persistedPlayerState != null) {
                        persistenceCoordinator.beginRestore()
                    }

                    var restoredQueue = false
                    try {
                        persistedQueue?.let { queue ->
                            restorePersistentQueue(queue)
                            restoredQueue = true
                        }
                        persistedPlayerState?.let { playerState ->
                            restorePersistentPlayerState(playerState, restoredQueue)
                        }
                    } finally {
                        persistenceCoordinator.endRestore()
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Timber.tag(TAG).w(error, "Failed to restore persisted queue, clearing data")
                persistenceCoordinator.endRestore()
                cancelRestoredQueueHydration()
                clearPersistedQueueFiles()
            }
            withContext(Dispatchers.Main) {
                queueRestoreCompleted.value = true
            }
        }

        scope.launch {
            while (isActive) {
                delay(30.seconds)
                if (!player.isPlaying) continue
                val shouldSave = withContext(Dispatchers.IO) { dataStore.get(PersistentQueueKey, true) }
                if (shouldSave && player.mediaItemCount > 0) {
                    saveQueueToDisk()
                }
            }
        }
    }

    private fun ensureScopesActive() {
        if (!scopeJob.isActive) {
            scopeJob = SupervisorJob()
        }
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.Main + scopeJob)
        }
        if (!ioScope.isActive) {
            ioScope = CoroutineScope(Dispatchers.IO + scopeJob)
        }
        startDiscordSyncWorker()
    }

    private fun startDiscordSyncWorker() {
        if (discordSyncWorkerJob?.isActive == true) return
        discordSyncWorkerJob =
            scope.launch(Dispatchers.IO) {
                for (request in discordSyncRequests) {
                    try {
                        syncDiscordStateInternal(request)
                    } catch (_: StaleDiscordSyncException) {
                        Timber.tag(DISCORD_SYNC_TAG).d(
                            "stale sync aborted epoch=%d reason=%s",
                            request.epoch,
                            request.reason,
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Timber.tag(DISCORD_SYNC_TAG).e(
                            error,
                            "sync failed epoch=%d reason=%s",
                            request.epoch,
                            request.reason,
                        )
                    }
                }
            }
    }

    private fun requestDiscordSync(
        reason: String,
        force: Boolean = false,
    ) {
        val request =
            DiscordSyncRequest(
                epoch = discordSyncEpoch.incrementAndGet(),
                reason = reason,
                force = force,
            )
        if (discordSyncRequests.trySend(request).isFailure) {
            Timber.tag(DISCORD_SYNC_TAG).w(
                "failed to enqueue sync epoch=%d reason=%s",
                request.epoch,
                request.reason,
            )
        }
    }

    fun forceDiscordSync(reason: String) {
        requestDiscordSync(
            reason = reason,
            force = true,
        )
    }

    private fun ensureDiscordSyncFresh(epoch: Long) {
        if (epoch != discordSyncEpoch.get()) {
            throw StaleDiscordSyncException()
        }
    }

    private fun updateActiveDiscordHoldState(nextHoldState: ActiveHoldState?) {
        val previousHoldState = activeDiscordHoldState
        activeDiscordHoldState = nextHoldState
        Timber.tag(DISCORD_SYNC_TAG).d(
            "hold state transition previous=%s next=%s",
            previousHoldState,
            nextHoldState,
        )
        reconcileDiscordHoldTimeoutJob(previousHoldState, nextHoldState)
    }

    private fun reconcileDiscordHoldTimeoutJob(
        previousHoldState: ActiveHoldState?,
        nextHoldState: ActiveHoldState?,
    ) {
        if (previousHoldState === nextHoldState) {
            Timber.tag(DISCORD_SYNC_TAG).v("hold timeout job unchanged for holdState=%s", nextHoldState)
            return
        }

        activeDiscordHoldTimeoutJob?.cancel()
        activeDiscordHoldTimeoutJob = null

        if (nextHoldState == null) {
            Timber.tag(DISCORD_SYNC_TAG).d("no active hold state, no timeout job scheduled")
            return
        }

        Timber.tag(DISCORD_SYNC_TAG).d(
            "scheduling hold timeout job state=%s timeoutMs=%d",
            nextHoldState,
            DISCORD_HOLD_TIMEOUT_MS,
        )
        activeDiscordHoldTimeoutJob =
            scope.launch {
                delay(DISCORD_HOLD_TIMEOUT_MS)
                Timber.tag(DISCORD_SYNC_TAG).d(
                    "hold timeout fired state=%s -> enqueue resync",
                    nextHoldState,
                )
                requestDiscordSync(
                    reason = "hold_timeout_check",
                    force = true,
                )
            }
    }

    private fun clearDiscordHoldState() {
        if (activeDiscordHoldState != null) {
            Timber.tag(DISCORD_SYNC_TAG).d("clearing active hold state=%s", activeDiscordHoldState)
        }
        updateActiveDiscordHoldState(null)
    }

    private fun markLastAppliedVisiblePresence(visibleDecision: DiscordPresenceDecision.Visible) {
        lastAppliedVisiblePresence =
            LastAppliedVisiblePresence(
                songId = visibleDecision.songId,
                mode = visibleDecision.mode,
                appliedAtMs = System.currentTimeMillis(),
            )
        Timber.tag(DISCORD_SYNC_TAG).d(
            "marked last applied visible presence songId=%s mode=%s",
            visibleDecision.songId,
            visibleDecision.mode,
        )
    }

    private suspend fun addPendingDiscordRefreshWaiter(waiter: CompletableDeferred<Boolean>) {
        discordRefreshWaitersMutex.withLock {
            pendingDiscordRefreshWaiters += waiter
        }
    }

    private suspend fun takePendingDiscordRefreshWaiters(): List<CompletableDeferred<Boolean>> =
        discordRefreshWaitersMutex.withLock {
            val snapshot = pendingDiscordRefreshWaiters.toList()
            pendingDiscordRefreshWaiters.removeAll(snapshot)
            snapshot
        }

    private suspend fun requeueDiscordRefreshWaiters(waiters: List<CompletableDeferred<Boolean>>) {
        if (waiters.isEmpty()) return
        discordRefreshWaitersMutex.withLock {
            waiters.forEach { waiter ->
                if (!waiter.isCompleted && !waiter.isCancelled) {
                    pendingDiscordRefreshWaiters += waiter
                }
            }
        }
    }

    private fun completeDiscordRefreshWaiters(
        waiters: List<CompletableDeferred<Boolean>>,
        result: Boolean,
    ) {
        waiters.forEach { waiter ->
            if (!waiter.isCompleted && !waiter.isCancelled) {
                waiter.complete(result)
            }
        }
    }

    suspend fun refreshDiscordNow(): Boolean {
        val waiter = CompletableDeferred<Boolean>()
        addPendingDiscordRefreshWaiter(waiter)
        requestDiscordSync(
            reason = "manual_refresh",
            force = true,
        )
        return try {
            withTimeout(15_000L) { waiter.await() }
        } catch (error: CancellationException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun syncDiscordStateInternal(request: DiscordSyncRequest) {
        val refreshWaiters = takePendingDiscordRefreshWaiters()
        try {
            ensureDiscordSyncFresh(request.epoch)

            val enabled = dataStore.get(EnableDiscordRPCKey, true)
            val token = dataStore.get(DiscordTokenKey, "")
            val hasToken = token.isNotBlank()
            val showWhenPaused = dataStore.get(DiscordShowWhenPausedKey, false)
            val (song, isPlaying, playWhenReady, playbackState) =
                withContext(Dispatchers.Main.immediate) {
                    Quadruple(
                        currentPresenceSong(),
                        player.isPlaying,
                        player.playWhenReady,
                        player.playbackState,
                    )
                }

            if (playWhenReady && pausedPresenceGate != PausedPresenceGate.FollowPreference) {
                pausedPresenceGate = PausedPresenceGate.FollowPreference
                Timber.tag(DISCORD_SYNC_TAG).d(
                    "sync epoch=%d reason=%s reset paused gate because playback intent resumed",
                    request.epoch,
                    request.reason,
                )
            }

            val inputs =
                DiscordPresenceInputs(
                    enabled = enabled,
                    hasToken = hasToken,
                    song = song,
                    isPlaying = isPlaying,
                    showWhenPaused = showWhenPaused,
                    pausedPresenceGate = pausedPresenceGate,
                    serviceStopping = discordServiceStopping,
                    playWhenReady = playWhenReady,
                    playbackState = playbackState,
                )
            val holdContext =
                DiscordHoldContext(
                    nowMs = System.currentTimeMillis(),
                    activeHoldState = activeDiscordHoldState,
                    lastAppliedVisiblePresence = lastAppliedVisiblePresence,
                    holdTimeoutMs = DISCORD_HOLD_TIMEOUT_MS,
                )
            val semanticState = derivePlaybackSemanticState(inputs)
            val rawDecision = deriveRawDiscordPresenceDecision(inputs, semanticState)
            val resolution = resolveDiscordPresenceDecision(rawDecision, holdContext)

            val decision = resolution.decision
            ensureDiscordSyncFresh(request.epoch)

            val effectiveForce = request.force || refreshWaiters.isNotEmpty()
            if (!effectiveForce && decision == lastDiscordPresenceDecision) {
                Timber.tag(DISCORD_SYNC_TAG).v(
                    "sync epoch=%d reason=%s unchanged decision=%s",
                    request.epoch,
                    request.reason,
                    decision,
                )
                completeDiscordRefreshWaiters(refreshWaiters, true)
                return
            }

            Timber.tag(DISCORD_SYNC_TAG).d(
                "sync epoch=%d reason=%s force=%s effectiveForce=%s songId=%s playWhenReady=%s playbackState=%d isPlaying=%s semantic=%s raw=%s decision=%s holdState=%s lastAppliedVisible=%s refreshWaiters=%d",
                request.epoch,
                request.reason,
                request.force,
                effectiveForce,
                song?.song?.id,
                playWhenReady,
                playbackState,
                isPlaying,
                semanticState,
                rawDecision,
                decision,
                resolution.nextHoldState,
                lastAppliedVisiblePresence,
                refreshWaiters.size,
            )

            val applied =
                applyDiscordPresenceDecision(
                    request = request,
                    resolution = resolution,
                    token = token,
                    song = song,
                )

            if (applied) {
                lastDiscordPresenceDecision = decision
            }
            if (decision is DiscordPresenceDecision.Hold) {
                requeueDiscordRefreshWaiters(refreshWaiters)
                Timber.tag(DISCORD_SYNC_TAG).d(
                    "refresh waiters requeued because decision is Hold count=%d",
                    refreshWaiters.size,
                )
            } else {
                completeDiscordRefreshWaiters(refreshWaiters, applied)
            }
        } catch (_: StaleDiscordSyncException) {
            requeueDiscordRefreshWaiters(refreshWaiters)
            Timber.tag(DISCORD_SYNC_TAG).d(
                "stale sync aborted epoch=%d reason=%s and refresh waiters requeued=%d",
                request.epoch,
                request.reason,
                refreshWaiters.size,
            )
        } catch (error: CancellationException) {
            completeDiscordRefreshWaiters(refreshWaiters, false)
            throw error
        } catch (error: Exception) {
            Timber.tag(DISCORD_SYNC_TAG).e(error, "syncDiscordStateInternal failed epoch=%d reason=%s", request.epoch, request.reason)
            completeDiscordRefreshWaiters(refreshWaiters, false)
            throw error
        }
    }

    private suspend fun applyDiscordPresenceDecision(
        request: DiscordSyncRequest,
        resolution: DiscordPresenceResolution,
        token: String,
        song: Song?,
    ): Boolean {
        ensureDiscordSyncFresh(request.epoch)

        val decision = resolution.decision
        Timber.tag(DISCORD_SYNC_TAG).d(
            "apply decision epoch=%d decision=%s tokenPresent=%s songId=%s",
            request.epoch,
            decision,
            token.isNotBlank() || !lastPresenceToken.isNullOrBlank(),
            song?.song?.id,
        )
        return when (decision) {
            is DiscordPresenceDecision.Hidden -> {
                clearDiscordHoldState()
                when (decision.reason) {
                    HiddenReason.NoSong,
                    HiddenReason.PausedByPreference,
                    HiddenReason.PausedByNotificationDismiss,
                    HiddenReason.NoStablePlaybackYet,
                    HiddenReason.PlaybackStalled,
                    -> {
                        ensureDiscordSyncFresh(request.epoch)
                        val cleared =
                            DiscordPresenceManager.clearNow(
                                context = this@MusicService,
                                token = token.takeIf { it.isNotBlank() } ?: lastPresenceToken,
                            )
                        if (!cleared) {
                            Timber.tag(DISCORD_SYNC_TAG).d(
                                "clear skipped or failed for hidden reason=%s",
                                decision.reason,
                            )
                        }
                        cleared
                    }

                    HiddenReason.Disabled -> {
                        ensureDiscordSyncFresh(request.epoch)
                        DiscordPresenceManager.stop(clearActivity = false)
                        lastPresenceToken = null
                        true
                    }

                    HiddenReason.ServiceStopping -> {
                        val clearToken = token.takeIf { it.isNotBlank() } ?: lastPresenceToken
                        ensureDiscordSyncFresh(request.epoch)
                        val cleared =
                            DiscordPresenceManager.clearNow(
                                context = this@MusicService,
                                token = clearToken,
                            )
                        if (!cleared) {
                            Timber.tag(DISCORD_SYNC_TAG).d(
                                "terminal clear skipped or failed for hidden reason=%s",
                                decision.reason,
                            )
                        }
                        ensureDiscordSyncFresh(request.epoch)
                        DiscordPresenceManager.stop()
                        lastPresenceToken = null
                        true
                    }

                    HiddenReason.NoToken -> {
                        val clearToken = token.takeIf { it.isNotBlank() } ?: lastPresenceToken
                        ensureDiscordSyncFresh(request.epoch)
                        if (clearToken.isNullOrBlank()) {
                            Timber.tag(DISCORD_SYNC_TAG).v(
                                "no token available for terminal clear; stopping manager only",
                            )
                        } else {
                            val cleared =
                                DiscordPresenceManager.clearNow(
                                    context = this@MusicService,
                                    token = clearToken,
                                )
                            if (!cleared) {
                                Timber.tag(DISCORD_SYNC_TAG).d(
                                    "terminal clear skipped or failed for hidden reason=%s",
                                    decision.reason,
                                )
                            }
                        }
                        ensureDiscordSyncFresh(request.epoch)
                        DiscordPresenceManager.stop()
                        lastPresenceToken = null
                        true
                    }
                }
            }

            is DiscordPresenceDecision.Visible -> {
                clearDiscordHoldState()
                ensureDiscordSyncFresh(request.epoch)
                val snapshot =
                    buildDiscordPresenceSnapshot(
                        song = song,
                        mode = decision.mode,
                    ) ?: run {
                        requestDiscordSync(
                            reason = "playback_changed_before_presence_apply",
                            force = true,
                        )
                        return false
                    }
                ensureDiscordSyncFresh(request.epoch)
                val updated =
                    DiscordPresenceManager.updateNow(
                        context = this@MusicService,
                        token = token,
                        song = snapshot.song,
                        positionMs = snapshot.positionMs,
                        isPaused = snapshot.isPaused,
                        isMusicVideo = currentMediaMetadata.value?.isMusicVideo ?: false,
                    )
                if (!updated) {
                    Timber.tag(DISCORD_SYNC_TAG).d(
                        "visible update failed songId=%s paused=%s",
                        decision.songId,
                        decision.isPaused,
                    )
                    false
                } else {
                    if (token.isNotBlank()) {
                        lastPresenceToken = token
                    }
                    markLastAppliedVisiblePresence(decision)
                    true
                }
            }

            is DiscordPresenceDecision.Hold -> {
                updateActiveDiscordHoldState(resolution.nextHoldState)
                true
            }
        }
    }

    private suspend fun buildDiscordPresenceSnapshot(
        song: Song?,
        mode: PresenceMode,
    ): DiscordPresenceSnapshot? {
        val expectedSong = song ?: return null
        return withContext(Dispatchers.Main.immediate) {
            val currentSong = currentPresenceSong() ?: return@withContext null
            if (currentSong.song.id != expectedSong.song.id) {
                return@withContext null
            }

            val isPaused =
                when {
                    !player.playWhenReady -> true
                    player.isPlaying -> false
                    else -> return@withContext null
                }
            if (isPaused != (mode == PresenceMode.Paused)) {
                return@withContext null
            }

            DiscordPresenceSnapshot(
                song = currentSong,
                positionMs = player.currentPosition,
                isPaused = isPaused,
            )
        }
    }

    private fun cancelRestoredQueueHydration() {
        persistenceCoordinator.cancelHydration()
        restoredQueueBackfillJob?.cancel()
        restoredQueueBackfillJob = null
    }

    private suspend fun Queue.Status.filterPlaybackContent(
        hideExplicit: Boolean,
        hideVideo: Boolean,
    ): Queue.Status =
        filterExplicit(hideExplicit)
            .filterVideo(hideVideo)
            .filterBlockedArtists(loadBlockedArtistIds())

    private suspend fun List<MediaItem>.filterPlaybackContent(
        hideExplicit: Boolean,
        hideVideo: Boolean,
    ): List<MediaItem> =
        filterExplicit(hideExplicit)
            .filterVideo(hideVideo)
            .filterBlockedArtists(loadBlockedArtistIds())

    private suspend fun loadBlockedArtistIds(): Set<String> =
        withContext(Dispatchers.IO) {
            database.getBlockedArtistIds().toSet()
        }

    private fun removeBlockedArtistItems(updatedBlockedArtistIds: Set<String>) {
        if (updatedBlockedArtistIds.isEmpty() || player.mediaItemCount == 0) return

        removeQueueItems { item -> item.hasBlockedArtist(updatedBlockedArtistIds) }
    }

    private fun removeMusicVideoItems() {
        removeQueueItems { item -> item.metadata?.isMusicVideo == true }
    }

    private inline fun removeQueueItems(shouldRemove: (MediaItem) -> Boolean) {
        if (player.mediaItemCount == 0) return

        var blockedRangeEnd = C.INDEX_UNSET
        for (index in player.mediaItemCount - 1 downTo 0) {
            val item = player.getMediaItemAt(index)
            if (shouldRemove(item)) {
                autoAddedMediaIds.remove(item.mediaId)
                if (blockedRangeEnd == C.INDEX_UNSET) {
                    blockedRangeEnd = index + 1
                }
            } else if (blockedRangeEnd != C.INDEX_UNSET) {
                player.removeMediaItems(index + 1, blockedRangeEnd)
                blockedRangeEnd = C.INDEX_UNSET
            }
        }
        if (blockedRangeEnd != C.INDEX_UNSET) {
            player.removeMediaItems(0, blockedRangeEnd)
        }
        if (player.mediaItemCount == 0) {
            cancelInfiniteQueueBootstrap()
            currentQueue = EmptyQueue
            queueTitle = null
        }
    }

    private suspend fun restorePersistentQueue(persistedQueue: PersistQueue) {
        cancelRestoredQueueHydration()
        val hydrationGeneration = persistenceCoordinator.beginHydration()

        val itemQueue = persistedQueue.toQueue()
        val continuationQueue = persistedQueue.toContinuationQueue()
        val hideExplicit = dataStore.get(HideExplicitKey, false)
        val hideVideo = dataStore.get(HideVideoKey, false)
        val initialStatus =
            itemQueue
                .getInitialStatus()
                .filterPlaybackContent(hideExplicit, hideVideo)

        withContext(Dispatchers.Main) {
            currentQueue = continuationQueue
            queueTitle = initialStatus.title

            val items = initialStatus.items
            if (items.isEmpty()) {
                persistenceCoordinator.finishHydration(hydrationGeneration)
                return@withContext
            }

            val fullIndex = initialStatus.mediaItemIndex.coerceIn(0, items.lastIndex)
            val windowStart = (fullIndex - 20).coerceAtLeast(0)
            val windowEnd = (fullIndex + 50).coerceAtMost(items.size)

            val initialChunk = items.subList(windowStart, windowEnd)
            val relativeIndex = (fullIndex - windowStart).coerceIn(0, initialChunk.lastIndex)

            player.setMediaItems(
                initialChunk,
                relativeIndex,
                initialStatus.position,
            )
            player.prepare()
            player.playWhenReady = false
            currentMediaMetadata.value = player.currentMetadata
            updateNotification()

            if (items.size > initialChunk.size) {
                restoredQueueBackfillJob =
                    scope.launch(SilentHandler) {
                        try {
                            delay(2000)
                            if (!isActive || player.mediaItemCount == 0) return@launch
                            if (windowStart > 0) {
                                player.addMediaItems(0, items.subList(0, windowStart))
                            }
                            if (windowEnd < items.size) {
                                player.addMediaItems(items.subList(windowEnd, items.size))
                            }
                        } finally {
                            if (persistenceCoordinator.finishHydration(hydrationGeneration)) {
                                restoredQueueBackfillJob = null
                                if (isActive && dataStore.get(PersistentQueueKey, true) && player.mediaItemCount > 0) {
                                    saveQueueToDisk()
                                }
                            }
                        }
                    }
            } else {
                persistenceCoordinator.finishHydration(hydrationGeneration)
            }
        }
    }

    private suspend fun restorePersistentPlayerState(
        playerState: PersistPlayerState,
        restoredQueue: Boolean,
    ) {
        withContext(Dispatchers.Main) {
            player.repeatMode = playerState.repeatMode
            player.shuffleModeEnabled = playerState.shuffleModeEnabled
            playerVolume.value = playerState.volume.coerceIn(0f, 1f)

            if (player.mediaItemCount > 0) {
                val index =
                    when {
                        restoredQueue -> {
                            player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
                        }

                        playerState.currentMediaItemIndex in 0 until player.mediaItemCount -> {
                            playerState.currentMediaItemIndex
                        }

                        else -> {
                            player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
                        }
                    }
                player.seekTo(index, playerState.currentPosition.coerceAtLeast(0L))
            }

            player.playWhenReady = false
            abandonAudioFocus()

            currentMediaMetadata.value = player.currentMetadata.takeIf { player.mediaItemCount > 0 }
            updateNotification()
        }
    }

    private fun ensurePresenceManager() {
        if (currentMediaMetadata.value?.isPodcast == true) {
            requestDiscordSync(reason = "podcast_playback", force = true)
            return
        }
        if (DiscordPresenceManager.isRunning() && lastPresenceToken != null) return

        // Launch in scope to avoid blocking
        scope.launch {
            // Don't start if Discord RPC is disabled in settings
            if (!dataStore.get(EnableDiscordRPCKey, true)) {
                if (DiscordPresenceManager.isRunning()) {
                    Timber.tag("MusicService").d("Discord RPC disabled → stopping presence manager")
                    try {
                        DiscordPresenceManager.stop()
                    } catch (_: Exception) {
                    }
                    lastPresenceToken = null
                }
                return@launch
            }

            val key: String = dataStore.get(DiscordTokenKey, "")
            if (key.isNullOrBlank()) {
                if (DiscordPresenceManager.isRunning()) {
                    Timber.tag("MusicService").d("No Discord OAuth session -> stopping presence manager")
                    try {
                        DiscordPresenceManager.stop()
                    } catch (_: Exception) {
                    }
                    lastPresenceToken = null
                }
                return@launch
            }

            if (DiscordPresenceManager.isRunning() && lastPresenceToken == key) {
                return@launch
            }

            try {
                DiscordPresenceManager.stop()
                DiscordPresenceManager.start(
                    context = this@MusicService,
                    token = key,
                )
                DiscordPresenceManager.setOnTransportInvalidated { reason ->
                    Timber.tag(DISCORD_SYNC_TAG).w(
                        "transport invalidated reason=%s; requesting forced sync",
                        reason,
                    )
                    requestDiscordSync(
                        reason = "transport_invalidated:$reason",
                        force = true,
                    )
                }
                Timber.tag("MusicService").d("Presence manager started")
                lastPresenceToken = key
                requestDiscordSync(
                    reason = "presence_manager_started",
                    force = true,
                )
            } catch (ex: Exception) {
                Timber.tag("MusicService").e(ex, "Failed to start presence manager")
            }
        }
    }

    private fun setupAudioFocusRequest() {
        audioFocusRequest =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes
                        .Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                ).setOnAudioFocusChangeListener { focusChange ->
                    handleAudioFocusChange(focusChange)
                }.setAcceptsDelayedFocusGain(true)
                .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun registerMediaRouter2Callback() {
        val router = MediaRouter2.getInstance(this)
        val callback =
            object : MediaRouter2.ControllerCallback() {
                override fun onControllerUpdated(controller: MediaRouter2.RoutingController) {
                    if (!::player.isInitialized) return
                    audioOutputResolver.refresh()
                }
            }
        router.registerControllerCallback(mainExecutor, callback)
        mediaRouter2CallbackRegistration =
            AutoCloseable {
                runCatching { router.unregisterControllerCallback(callback) }
            }
    }

    private fun onAudioOutputDeviceChanged() {
        if (!::player.isInitialized) return
        val outputSignature = currentAudioOutputDeviceSignature()
        if (outputSignature == lastAudioOutputDeviceSignature) return
        lastAudioOutputDeviceSignature = outputSignature
        refreshAudioOutputDevices()
        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
        player.setAudioAttributes(playbackAudioAttributes(), false)
        audioRouteRecoveryJob?.cancel()
        audioRouteRecoveryJob =
            scope.launch {
                delay(AUDIO_ROUTE_CHANGE_DEBOUNCE_MS)
                recoverAudioRouteAfterDeviceChange()
            }
    }

    private suspend fun recoverAudioRouteAfterDeviceChange() {
        if (!::player.isInitialized) return

        rebindAudioEffectsAfterRouteChange()

        if (!shouldRebuildPlaybackForAudioRouteChange()) return

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAudioRouteRecoveryRealtimeMs < AUDIO_ROUTE_RECOVERY_MIN_INTERVAL_MS) return
        lastAudioRouteRecoveryRealtimeMs = now

        val mediaItemIndex = player.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return
        val playbackPosition = player.currentPosition.coerceAtLeast(0L)
        val shouldResumePlayback = player.playWhenReady

        Timber.tag("MusicService").i(
            "Recovering audio route after output change at index=$mediaItemIndex position=$playbackPosition resume=$shouldResumePlayback",
        )

        if (shouldResumePlayback && !requestAudioFocus()) {
            audioFocusCoordinator.notePlayingBeforeLoss()
            player.playWhenReady = false
            return
        }

        player.playWhenReady = false
        player.prepare()
        player.seekTo(mediaItemIndex, playbackPosition)
        delay(AUDIO_ROUTE_RECOVERY_RESUME_DELAY_MS)

        if (
            shouldResumePlayback &&
            player.currentMediaItem != null &&
            player.playbackState != Player.STATE_ENDED &&
            requestAudioFocus()
        ) {
            player.playWhenReady = true
        }
    }

    private suspend fun rebindAudioEffectsAfterRouteChange() {
        if (!isAudioEffectSessionOpened) return
        closeAudioEffectSession()
        if (!player.playWhenReady) return
        delay(AUDIO_EFFECT_ROUTE_REBIND_DELAY_MS)
        openAudioEffectSession()
    }

    private fun shouldRebuildPlaybackForAudioRouteChange(): Boolean {
        if (player.currentMediaItem == null) return false
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return false
        return player.playWhenReady || player.playbackState == Player.STATE_BUFFERING
    }

    private fun currentAudioOutputDeviceSignature(): String =
        runCatching {
            audioManager
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .asSequence()
                .filter { it.isSink }
                .sortedWith(
                    compareBy<AudioDeviceInfo>(
                        { it.type },
                        { it.id },
                        { it.productName?.toString().orEmpty() },
                    ),
                ).joinToString(separator = "|") { device ->
                    "${device.type}:${device.id}:${device.productName?.toString().orEmpty()}"
                }
        }.getOrDefault("")

    private fun playbackAudioAttributes(): AudioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_ALL)
            .build()

    private fun calculateEffectivePlayerVolume(
        playerVolume: Float,
        normalizeFactor: Float,
        audioFocusVolumeFactor: Float,
    ): Float {
        val safePlayerVolume = playerVolume.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        val safeNormalizeFactor =
            normalizeFactor.takeIf { it.isFinite() }?.coerceIn(MIN_AUDIO_NORMALIZATION_FACTOR, MAX_AUDIO_NORMALIZATION_FACTOR) ?: 1f
        val safeAudioFocusVolumeFactor =
            audioFocusVolumeFactor.takeIf { it.isFinite() }?.coerceIn(MIN_AUDIO_FOCUS_VOLUME_FACTOR, 1f) ?: 1f
        return (safePlayerVolume * safeNormalizeFactor * safeAudioFocusVolumeFactor).coerceIn(0f, maxSafeGainFactor)
    }

    private fun currentEffectivePlayerVolume(): Float =
        calculateEffectivePlayerVolume(playerVolume.value, normalizeFactor.value, audioFocusVolumeFactor.value)

    private fun currentEffectivePlayerVolumeForMediaId(mediaId: String): Float {
        val targetNormalizeFactor =
            if (audioNormalizationEnabled) {
                audioNormalizationFactorCache[mediaId] ?: 1f
            } else {
                1f
            }
        return calculateEffectivePlayerVolume(playerVolume.value, targetNormalizeFactor, audioFocusVolumeFactor.value)
    }

    private fun updateEffectiveVolume(finalVolume: Float) {
        if (!::player.isInitialized || !shouldRampEffectiveVolume(finalVolume)) {
            applyEffectiveVolumeImmediately(finalVolume)
            return
        }

        val startVolume = player.volume.takeIf { it.isFinite() }?.coerceIn(0f, maxSafeGainFactor) ?: finalVolume
        val targetVolume = finalVolume.coerceIn(0f, maxSafeGainFactor)
        if (abs(targetVolume - startVolume) <= EFFECTIVE_VOLUME_RAMP_MIN_DELTA) {
            applyEffectiveVolumeImmediately(targetVolume)
            return
        }

        effectiveVolumeRampJob?.cancel()
        effectiveVolumeRampJob =
            scope.launch {
                val durationMs =
                    if (targetVolume > startVolume) {
                        EFFECTIVE_VOLUME_RAMP_UP_MS
                    } else {
                        EFFECTIVE_VOLUME_RAMP_DOWN_MS
                    }
                val startedAtMs = android.os.SystemClock.elapsedRealtime()
                while (isActive) {
                    val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedAtMs
                    val progress = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val easedProgress = progress * progress * (3f - (2f * progress))
                    val interpolatedVolume = startVolume + ((targetVolume - startVolume) * easedProgress)
                    applyEffectiveVolume(interpolatedVolume)
                    if (progress >= 1f) break
                    delay(EFFECTIVE_VOLUME_RAMP_FRAME_MS)
                }
                applyEffectiveVolume(targetVolume)
                effectiveVolumeRampJob = null
            }
    }

    private fun shouldRampEffectiveVolume(finalVolume: Float): Boolean {
        if (isCrossfading || crossfadeHandoffInProgress) return false
        if (!shouldKeepPlaybackAudible()) return false
        if (!finalVolume.isFinite()) return false
        if (player.volume <= STUCK_MUTED_VOLUME_EPSILON) return false
        return true
    }

    private fun applyEffectiveVolumeImmediately(finalVolume: Float = currentEffectivePlayerVolume()) {
        effectiveVolumeRampJob?.cancel()
        effectiveVolumeRampJob = null
        applyEffectiveVolume(finalVolume)
    }

    private fun applyEffectiveVolume(finalVolume: Float = currentEffectivePlayerVolume()) {
        crossfadeBaseVolume = finalVolume
        val incomingPlayer = secondaryCrossfadePlayer
        if (::stemPlayback.isInitialized && stemPlayback.rendererActive) {
            localPlayer.volume = 0f
            if (::player.isInitialized) player.volume = 0f
            incomingPlayer?.volume = 0f
            stemPlayback.updateMasterVolume(finalVolume)
            return
        }
        if (crossfadeHandoffInProgress && incomingPlayer != null) {
            val handoffBaseVolume =
                secondaryCrossfadeTarget?.let { currentEffectivePlayerVolumeForMediaId(it.mediaId) }
                    ?: finalVolume
            crossfadeIncomingBaseVolume = handoffBaseVolume
            applyCrossfadeVolumes(
                crossfadeHandoffProgress,
                handoffBaseVolume,
                handoffBaseVolume,
                incomingPlayer,
                localPlayer,
            )
            return
        }
        if (isCrossfading && incomingPlayer != null) {
            val incomingBaseVolume =
                secondaryCrossfadeTarget?.let { currentEffectivePlayerVolumeForMediaId(it.mediaId) }
                    ?: finalVolume
            crossfadeIncomingBaseVolume = incomingBaseVolume
            applyCrossfadeVolumes(crossfadeProgress, finalVolume, incomingBaseVolume, localPlayer, incomingPlayer)
            return
        }
        if (::player.isInitialized) {
            player.volume = finalVolume
        }
        incomingPlayer?.volume = 0f
    }

    private fun isCastConnected(): Boolean =
        (castPlaybackRepository.screenState.value as? CastScreenState.Success)?.uiState?.isConnected == true

    private suspend fun resolveStemInput(mediaItem: MediaItem): AndroidStemInput? =
        withContext(Dispatchers.IO) {
            val configuration = mediaItem.localConfiguration ?: return@withContext null
            val mediaId = configuration.customCacheKey ?: mediaItem.mediaId
            // Download cache metadata is authoritative for the bytes actually stored. The format
            // row can be refreshed by later playback resolution and point at a different YouTube
            // representation (and therefore a different content length) than the completed download.
            val downloadedLength =
                runCatching {
                    downloadCache
                        .getContentMetadata(mediaId)
                        .get(ContentMetadata.KEY_CONTENT_LENGTH, -1L)
                }.getOrNull()?.takeIf { it > 0L }
            val formatLength = database.format(mediaId).first()?.contentLength?.takeIf { it > 0L }
            val cachedLength = downloadedLength ?: formatLength
            val fullyDownloaded = cachedLength != null && downloadCache.isCached(mediaId, 0L, cachedLength)
            Timber.tag("StemInput").i(
                "resolve stem input mediaId=%s downloadLength=%s formatLength=%s fullyDownloaded=%s spans=%d",
                mediaId,
                downloadedLength,
                formatLength,
                fullyDownloaded,
                runCatching { downloadCache.getCachedSpans(mediaId).size }.getOrDefault(0),
            )
            if (fullyDownloaded) {
                return@withContext AndroidStemInput(
                    uri = configuration.uri,
                    cache = downloadCache,
                    cacheKey = mediaId,
                    cachedContentLength = cachedLength,
                )
            }
            val dataSpec =
                DataSpec.Builder()
                    .setUri(configuration.uri)
                    .setKey(mediaId.takeIf(String::isNotBlank))
                    .build()
            val resolved =
                resolvePlaybackDataSpec(
                    dataSpec = dataSpec,
                    allowCacheShortCircuit = false,
                )
            AndroidStemInput(
                uri = resolved.uri,
                requestHeaders = resolved.httpRequestHeaders,
            )
        }

    private suspend fun resolveBeatAnalysisInput(mediaItem: MediaItem): moe.rukamori.archivetune.audio.AndroidBeatAnalysisInput? =
        withContext(Dispatchers.IO) {
            if (!isBeatAnalysisExecutionAllowed()) return@withContext null
            val configuration = mediaItem.localConfiguration ?: return@withContext null
            val uri = configuration.uri
            val mediaId = (configuration.customCacheKey ?: mediaItem.mediaId).trim()
            if (mediaId.isLocalMediaId() || uri.bypassesPlaybackCache()) {
                return@withContext moe.rukamori.archivetune.audio.AndroidBeatAnalysisInput(uri = uri)
            }

            if (mediaId.isNotBlank() && mediaId !in cacheBypassMediaIds) {
                val knownLength = resolveKnownContentLength(mediaId)
                val cachedSource =
                    when {
                        downloadCache.isFullyCached(mediaId) -> downloadCache
                        playerCache.isFullyCached(mediaId) -> playerCache
                        knownLength > 0L && downloadCache.isCached(mediaId, 0L, knownLength) -> downloadCache
                        knownLength > 0L && playerCache.isCached(mediaId, 0L, knownLength) -> playerCache
                        else -> null
                    }
                if (cachedSource != null) {
                    return@withContext moe.rukamori.archivetune.audio.AndroidBeatAnalysisInput(
                        uri = uri,
                        dataSourceFactory = {
                            moe.rukamori.archivetune.audio.CachedSpanMediaDataSource(
                                cache = cachedSource,
                                mediaId = mediaId,
                                uri = uri,
                                knownSize = knownLength,
                            )
                        },
                    )
                }
            }

            // Never re-download uncached remote audio over metered cellular, low data mode, or offline.
            if (isLowDataModeActive() || isActiveNetworkMeteredSafe() || !isNetworkCurrentlyConnected()) {
                return@withContext null
            }

            val dataSpec =
                DataSpec.Builder()
                    .setUri(uri)
                    .setKey(mediaId.takeIf(String::isNotBlank))
                    .build()
            val resolved =
                resolvePlaybackDataSpec(
                    dataSpec = dataSpec,
                    allowCacheShortCircuit = true,
                )
            moe.rukamori.archivetune.audio.AndroidBeatAnalysisInput(
                uri = resolved.uri,
                requestHeaders = resolved.httpRequestHeaders,
            )
        }

    private fun updateBeatAnalysisQueue() {
        if (!::beatAnalysis.isInitialized) return
        if (!::player.isInitialized || player.mediaItemCount <= 0) {
            beatAnalysis.update(null, null)
            return
        }
        if (!isBeatAnalysisExecutionAllowed()) {
            beatAnalysis.suspendAnalysis()
            return
        }
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex !in 0 until player.mediaItemCount) {
            beatAnalysis.update(null, null)
            return
        }
        val currentItem = player.getMediaItemAt(currentIndex)
        val currentDurationMs =
            player.duration
                .takeIf { it != C.TIME_UNSET && it > 0L }
                ?: currentItem.metadata?.duration?.takeIf { it > 0 }?.toLong()?.times(1_000L)
        val nextIndex =
            player.currentTimeline
                .takeUnless { it.isEmpty }
                ?.getNextWindowIndex(currentIndex, REPEAT_MODE_OFF, player.shuffleModeEnabled)
                ?: C.INDEX_UNSET
        val nextItem = nextIndex.takeIf { it in 0 until player.mediaItemCount }?.let(player::getMediaItemAt)
        // Skip eager next-track beat analysis download unless the next track is already local/cached.
        val nextTrack =
            nextItem?.let { item ->
                val nextDurationMs = item.metadata?.duration?.takeIf { it > 0 }?.toLong()?.times(1_000L)
                moe.rukamori.archivetune.audio.AndroidBeatTrack(item, nextDurationMs)
            }
        if (nextTrack != null) {
            ioScope.launch {
                val allowedNext = if (isMediaItemLocalOrFullyCached(nextTrack.mediaItem)) nextTrack else null
                withContext(Dispatchers.Main) {
                    if (!::beatAnalysis.isInitialized || !isBeatAnalysisExecutionAllowed()) return@withContext
                    if (player.currentMediaItemIndex != currentIndex) return@withContext
                    beatAnalysis.update(
                        current = moe.rukamori.archivetune.audio.AndroidBeatTrack(currentItem, currentDurationMs),
                        next = allowedNext,
                    )
                }
            }
        } else {
            beatAnalysis.update(
                current = moe.rukamori.archivetune.audio.AndroidBeatTrack(currentItem, currentDurationMs),
                next = null,
            )
        }
    }

    private fun onStemRendererActiveChanged(active: Boolean) {
        if (!::player.isInitialized) return
        if (active) {
            cancelCrossfade(resetVolume = false, resetPauseAtEnd = true)
        }
        val offloadEnabled = dataStore.get(AudioOffload, false)
        updateAudioOffload(offloadEnabled)
        applyEffectiveVolumeImmediately()
        updateAudiblePlaybackRecovery()
    }

    private fun ensureAudiblePlaybackVolume(reason: String) {
        if (!::player.isInitialized) return
        if (::stemPlayback.isInitialized && stemPlayback.rendererActive) return
        if (isCrossfading || crossfadeHandoffInProgress) return
        if (!shouldKeepPlaybackAudible()) return
        if (playerVolume.value <= 0f) return

        val expectedVolume = currentEffectivePlayerVolume()
        if (expectedVolume <= MIN_AUDIBLE_EFFECTIVE_VOLUME) return
        if (player.volume > STUCK_MUTED_VOLUME_EPSILON) return

        Timber.tag(TAG).w(
            "Restoring muted primary player volume during active playback: reason=%s expected=%s actual=%s",
            reason,
            expectedVolume,
            player.volume,
        )
        applyEffectiveVolumeImmediately(expectedVolume)
    }

    private fun updateAudiblePlaybackRecovery() {
        if (!::player.isInitialized || !shouldKeepPlaybackAudible()) {
            audiblePlaybackRecoveryJob?.cancel()
            audiblePlaybackRecoveryJob = null
            return
        }

        if (audiblePlaybackRecoveryJob?.isActive == true) return
        audiblePlaybackRecoveryJob =
            scope.launch {
                try {
                    repeat(AUDIBLE_PLAYBACK_MAX_CHECKS) {
                        if (!isActive || !shouldKeepPlaybackAudible()) return@launch
                        ensureAudiblePlaybackVolume("watchdog")
                        val expectedVolume = currentEffectivePlayerVolume()
                        val volumeHealthy =
                            playerVolume.value <= 0f ||
                                expectedVolume <= MIN_AUDIBLE_EFFECTIVE_VOLUME ||
                                player.volume > STUCK_MUTED_VOLUME_EPSILON
                        if (volumeHealthy && !isCrossfading && !crossfadeHandoffInProgress) return@launch
                        delay(AUDIBLE_PLAYBACK_VOLUME_CHECK_MS)
                    }
                } finally {
                    audiblePlaybackRecoveryJob = null
                }
            }
    }

    private fun applyCrossfadeVolumes(
        progress: Float,
        outgoingBaseVolume: Float,
        incomingBaseVolume: Float,
        outgoingPlayer: ExoPlayer,
        incomingPlayer: ExoPlayer,
    ) {
        val gains = equalPowerGains(progress)
        outgoingPlayer.volume = (outgoingBaseVolume * gains.outgoing).coerceIn(0f, maxSafeGainFactor)
        incomingPlayer.volume = (incomingBaseVolume * gains.incoming).coerceIn(0f, maxSafeGainFactor)
    }

    fun pauseFromSleepTimer() {
        sleepTimer.clear()
        crossfadeTriggerJob?.cancel()
        crossfadeTriggerJob = null
        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
        releaseSecondaryCrossfadePlayer()
        player.pause()
        player.playWhenReady = false
        localPlayer.pause()
        localPlayer.playWhenReady = false
    }

    private fun scheduleCrossfade() {
        if (!::player.isInitialized) return
        crossfadeTriggerJob?.cancel()
        crossfadeTriggerJob = null

if ((::stemPlayback.isInitialized && stemPlayback.rendererActive) || player.currentMetadata?.isPodcast == true) {            localPlayer.pauseAtEndOfMediaItems = false
            releaseSecondaryCrossfadePlayer()
            return
        }

        if (isCrossfading) return
        if (!player.playWhenReady || sleepTimer.pauseWhenSongEnd) {
            localPlayer.pauseAtEndOfMediaItems = false
            releaseSecondaryCrossfadePlayer()
            return
        }

        val currentMediaId = player.currentMediaItem?.mediaId ?: return
        if (crossfadeSuppressedMediaId == currentMediaId) {
            localPlayer.pauseAtEndOfMediaItems = false
            releaseSecondaryCrossfadePlayer()
            return
        }
        if (crossfadeSuppressedMediaId != null) {
            crossfadeSuppressedMediaId = null
        }

        val target = resolveCrossfadeTarget()
        val duration = player.duration
        val effectiveDuration = effectiveCrossfadeDuration(duration)
        if (target == null || effectiveDuration == null) {
            localPlayer.pauseAtEndOfMediaItems = false
            releaseSecondaryCrossfadePlayer()
            return
        }

        val currentIndex = player.currentMediaItemIndex
        // Timing rules live in playback-core; Media3 only owns the polling job and player calls.
        val triggerPlanner = CrossfadeTriggerPlanner(effectiveDuration)

        crossfadeTriggerJob =
            scope.launch {
                var hasPreparedSecondaryPlayer = false
                while (isActive) {
                    if (!crossfadeEnabled || isCrossfading) return@launch
                    if (player.currentMediaItem?.mediaId != currentMediaId || player.currentMediaItemIndex != currentIndex) {
                        return@launch
                    }
                    if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                        return@launch
                    }

                    val decision =
                        triggerPlanner.plan(
                            trackDurationMs = duration,
                            positionMs = player.currentPosition,
                            alreadyPrepared = hasPreparedSecondaryPlayer,
                        )
                    if (decision.prepareIncoming) {
                        prepareSecondaryCrossfadePlayer(target)
                        hasPreparedSecondaryPlayer = true
                    }
                    if (decision.triggerReached) {
                        triggerPlanner.adjustedDuration(duration, player.currentPosition)
                            ?.let { startCrossfade(target, it) }
                        return@launch
                    }
                    delay(decision.sleepMs)
                }
            }
    }

    private fun resolveCrossfadeTarget(): CrossfadeTarget? {
        if (!crossfadeEnabled || crossfadeDurationMs <= 0L) return null
        if (player.mediaItemCount == 0 || player.currentTimeline.isEmpty) return null
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return null

        val currentIndex = player.currentMediaItemIndex
        if (currentIndex !in 0 until player.mediaItemCount) return null

        val repeatCurrent = player.repeatMode == REPEAT_MODE_ONE
        val targetIndex = if (repeatCurrent) currentIndex else player.nextMediaItemIndex
        if (targetIndex == C.INDEX_UNSET || targetIndex !in 0 until player.mediaItemCount) return null
        if (!repeatCurrent && targetIndex == currentIndex) return null

        val currentItem = player.getMediaItemAt(currentIndex)
        val targetItem = player.getMediaItemAt(targetIndex)
        if (currentItem.metadata?.isPodcast == true || targetItem.metadata?.isPodcast == true) return null
        if (!repeatCurrent && crossfadeGapless && isGaplessAlbumTransition(currentItem, targetItem)) return null

        return CrossfadeTarget(
            index = targetIndex,
            mediaId = targetItem.mediaId,
        )
    }

    private fun effectiveCrossfadeDuration(duration: Long): Long? =
        effectiveCrossfadeDurationFor(crossfadeDurationMs, duration)

    private fun isGaplessAlbumTransition(
        currentItem: MediaItem,
        targetItem: MediaItem,
    ): Boolean {
        val currentAlbum =
            currentItem.metadata
                ?.album
                ?.id
                ?.takeIf { it.isNotBlank() }
                ?: currentItem.metadata
                    ?.album
                    ?.title
                    ?.takeIf { it.isNotBlank() }
                ?: currentItem.mediaMetadata.albumTitle
                    ?.toString()
                    ?.takeIf { it.isNotBlank() }
        val targetAlbum =
            targetItem.metadata
                ?.album
                ?.id
                ?.takeIf { it.isNotBlank() }
                ?: targetItem.metadata
                    ?.album
                    ?.title
                    ?.takeIf { it.isNotBlank() }
                ?: targetItem.mediaMetadata.albumTitle
                    ?.toString()
                    ?.takeIf { it.isNotBlank() }
        return currentAlbum != null && currentAlbum == targetAlbum
    }

    private fun prepareSecondaryCrossfadePlayer(target: CrossfadeTarget): ExoPlayer? {
        val existingPlayer = secondaryCrossfadePlayer
        if (existingPlayer != null && secondaryCrossfadeTarget == target) {
            return existingPlayer
        }

        releaseSecondaryCrossfadePlayer()

        val targetItem =
            runCatching { player.getMediaItemAt(target.index) }
                .getOrNull()
                ?.takeIf { it.mediaId == target.mediaId }
                ?: return null

        return runCatching {
            createSecondaryCrossfadePlayer().also { secondaryPlayer ->
                secondaryCrossfadePlayer = secondaryPlayer
                secondaryCrossfadeTarget = target
                sharedCrossfadeAudioSessionId(localPlayer.audioSessionId)?.let(secondaryPlayer::setAudioSessionId)
                secondaryPlayer.setMediaItem(targetItem)
                secondaryPlayer.playbackParameters = player.playbackParameters
                secondaryPlayer.volume = 0f
                secondaryPlayer.prepare()
            }
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Failed to prepare crossfade player")
            releaseSecondaryCrossfadePlayer()
        }.getOrNull()
    }

    private fun createSecondaryCrossfadePlayer(): ExoPlayer =
        ExoPlayer
            .Builder(this)
            .setMediaSourceFactory(createMediaSourceFactory())
            .setRenderersFactory(createRenderersFactory())
            .setLoadControl(createCrossfadeLoadControl())
            .setTrackSelector(DefaultTrackSelector(this, SafeTrackSelectionFactory()))
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(playbackAudioAttributes(), false)
            .setSeekBackIncrementMs(5000)
            .setSeekForwardIncrementMs(5000)
            .build()
            .apply {
                addListener(secondaryCrossfadeListener)
                setOffloadEnabled(false)
                skipSilenceEnabled = localPlayer.skipSilenceEnabled
                setPreferredAudioDevice(preferredAudioDevice)
            }

    private fun startCrossfade(
        target: CrossfadeTarget,
        durationMs: Long,
    ) {
        if (isCrossfading || !crossfadeEnabled) return

        val incomingPlayer = prepareSecondaryCrossfadePlayer(target) ?: return
        val outgoingMediaId = player.currentMediaItem?.mediaId ?: return

        crossfadeTriggerJob?.cancel()
        crossfadeTriggerJob = null
        crossfadeJob?.cancel()
        crossfadeJob =
            scope.launch {
                isCrossfading = true
                crossfadeProgress = 0f
                crossfadeBaseVolume = currentEffectivePlayerVolume()
                crossfadeIncomingBaseVolume = currentEffectivePlayerVolumeForMediaId(target.mediaId)
                crossfadePlaybackRequested = player.playWhenReady

                try {
                    val requiredBufferedMs = requiredCrossfadeStartBufferMs(durationMs)
                    if (!awaitCrossfadePlayerReady(incomingPlayer, CROSSFADE_READY_TIMEOUT_MS, requiredBufferedMs)) {
                        abortCrossfadeAndResumePrimary("secondary_player_not_ready")
                        return@launch
                    }

                    val hasMovedToAnotherMediaItem = player.currentMediaItem?.mediaId != outgoingMediaId
                    if (!crossfadePlaybackRequested) {
                        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                        return@launch
                    }
                    if (hasMovedToAnotherMediaItem) {
                        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                        scheduleCrossfade()
                        return@launch
                    }
                    if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                        abortCrossfadeAndResumePrimary("primary_ended_before_crossfade_start")
                        return@launch
                    }

                    val currentDuration = player.duration
                    val remainingDurationMs =
                        (
                            if (currentDuration != C.TIME_UNSET) {
                                (currentDuration - player.currentPosition).coerceAtLeast(0L)
                            } else {
                                durationMs
                            }
                        ).coerceAtMost(durationMs)
                    if (remainingDurationMs < MIN_CROSSFADE_DURATION_MS) {
                        abortCrossfadeAndResumePrimary("secondary_player_ready_too_late")
                        return@launch
                    }

                    localPlayer.pauseAtEndOfMediaItems = true

                    incomingPlayer.playbackParameters = player.playbackParameters
                    incomingPlayer.playWhenReady = crossfadePlaybackRequested
                    if (crossfadePlaybackRequested) {
                        isCrossfadeTransitionAudible = true
                        incomingPlayer.play()
                    }

                    var elapsedMs = 0L
                    var lastTickMs = android.os.SystemClock.elapsedRealtime()
                    while (isActive && elapsedMs < remainingDurationMs) {
                        if (player.currentMediaItem?.mediaId != outgoingMediaId) {
                            cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                            scheduleCrossfade()
                            return@launch
                        }

                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        if (crossfadePlaybackRequested) {
                            incomingPlayer.playWhenReady = true
                            elapsedMs = (elapsedMs + (nowMs - lastTickMs)).coerceAtMost(remainingDurationMs)
                            crossfadeProgress =
                                (elapsedMs.toFloat() / remainingDurationMs.toFloat()).coerceIn(0f, 1f)
                            applyCrossfadeVolumes(
                                crossfadeProgress,
                                crossfadeBaseVolume,
                                crossfadeIncomingBaseVolume,
                                localPlayer,
                                incomingPlayer,
                            )
                        } else {
                            incomingPlayer.pause()
                        }
                        lastTickMs = nowMs
                        delay(CROSSFADE_FRAME_MS)
                    }

                    finishCrossfade(target, incomingPlayer)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Crossfade failed")
                    abortCrossfadeAndResumePrimary("crossfade_exception")
                }
            }
    }

    private suspend fun awaitCrossfadePlayerReady(
        crossfadePlayer: ExoPlayer,
        timeoutMs: Long,
        minimumBufferedMs: Long,
    ): Boolean {
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (kotlinx.coroutines.currentCoroutineContext().isActive && android.os.SystemClock.elapsedRealtime() < deadlineMs) {
            when (crossfadePlayer.playbackState) {
                Player.STATE_READY -> {
                    if (hasBufferedForSmoothStart(crossfadePlayer, minimumBufferedMs)) {
                        return true
                    }
                }

                Player.STATE_IDLE -> {
                    crossfadePlayer.prepare()
                }

                Player.STATE_ENDED -> {
                    return false
                }
            }
            delay(50L)
        }
        return crossfadePlayer.playbackState == Player.STATE_READY &&
            hasBufferedForSmoothStart(crossfadePlayer, minimumBufferedMs)
    }

    private suspend fun finishCrossfade(
        target: CrossfadeTarget,
        incomingPlayer: ExoPlayer,
    ) {
        val targetIndex = resolveCrossfadeTargetIndex(target)
        if (targetIndex == C.INDEX_UNSET) {
            cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
            return
        }

        val incomingPosition = incomingPlayer.currentPosition.coerceAtLeast(0L)
        val incomingDurationMs = incomingPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val shouldContinuePlayback = crossfadePlaybackRequested

        var handoffCompleted = false
        try {
            crossfadeHandoffInProgress = true
            crossfadeHandoffProgress = 0f
            localPlayer.pauseAtEndOfMediaItems = false
            player.volume = 0f
            val initialRendezvousMs =
                if (shouldContinuePlayback) {
                    computeCrossfadeRendezvousPositionMs(
                        incomingPositionMs = incomingPosition,
                        leadMs = CROSSFADE_HANDOFF_INITIAL_RENDEZVOUS_LEAD_MS,
                        trackDurationMs = incomingDurationMs,
                    )
                } else {
                    null
                }
            if (shouldContinuePlayback && initialRendezvousMs != null) {
                crossfadeHandoffParkingPrimary = true
                localPlayer.playWhenReady = false
                player.seekTo(targetIndex, initialRendezvousMs)
                if (!awaitPrimaryCrossfadeHandoffReady(incomingPlayer)) {
                    crossfadeHandoffParkingPrimary = false
                    abortCrossfadeAndResumePrimary("primary_handoff_not_ready")
                    handoffCompleted = true
                    return
                }

                var parkedPrimaryPos = localPlayer.currentPosition.coerceAtLeast(0L)
                val secondaryAfterReady = incomingPlayer.currentPosition.coerceAtLeast(0L)
                if (shouldReleaseParkedCrossfadePrimary(
                        incomingPositionMs = secondaryAfterReady,
                        parkedPrimaryPositionMs = parkedPrimaryPos,
                        audioStartLeadMs = CROSSFADE_HANDOFF_AUDIO_START_LEAD_MS,
                    )
                ) {
                    val retryRendezvousMs =
                        computeCrossfadeRendezvousPositionMs(
                            incomingPositionMs = secondaryAfterReady,
                            leadMs = CROSSFADE_HANDOFF_RETRY_RENDEZVOUS_LEAD_MS,
                            trackDurationMs = incomingDurationMs,
                        )
                    if (retryRendezvousMs != null) {
                        player.seekTo(targetIndex, retryRendezvousMs)
                        awaitPrimarySeekReady(targetIndex, 1_500L)
                        parkedPrimaryPos = localPlayer.currentPosition.coerceAtLeast(0L)
                    }
                }

                if (!awaitIncomingRendezvous(targetIndex, incomingPlayer, parkedPrimaryPos)) {
                    crossfadeHandoffParkingPrimary = false
                    cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                    handoffCompleted = true
                    return
                }

                crossfadeHandoffParkingPrimary = false
                localPlayer.playWhenReady = true
                if (!awaitPrimaryPositionAdvance(targetIndex, parkedPrimaryPos)) {
                    abortCrossfadeAndResumePrimary("primary_handoff_not_advancing")
                    handoffCompleted = true
                    return
                }

                if (!performCrossfadeHandoff(targetIndex, incomingPlayer)) {
                    if (crossfadePlaybackRequested && player.currentMediaItemIndex == targetIndex) {
                        abortCrossfadeAndResumePrimary("primary_handoff_failed")
                    } else {
                        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                    }
                    handoffCompleted = true
                    return
                }
            } else if (shouldContinuePlayback) {
                player.seekTo(targetIndex, incomingPosition)
                player.playWhenReady = true
                if (!awaitPrimaryCrossfadeHandoffReady(incomingPlayer)) {
                    abortCrossfadeAndResumePrimary("primary_handoff_not_ready")
                    handoffCompleted = true
                    return
                }
                val primaryPosition = player.currentPosition.coerceAtLeast(0L)
                val secondaryPosition = incomingPlayer.currentPosition.coerceAtLeast(0L)
                if (needsCorrectiveCrossfadeSeek(
                        primaryPositionMs = primaryPosition,
                        secondaryPositionMs = secondaryPosition,
                        maximumDriftMs = CROSSFADE_HANDOFF_MAX_DRIFT_MS,
                    )
                ) {
                    player.seekTo(targetIndex, secondaryPosition)
                }
                if (!performCrossfadeHandoff(targetIndex, incomingPlayer)) {
                    if (crossfadePlaybackRequested && player.currentMediaItemIndex == targetIndex) {
                        abortCrossfadeAndResumePrimary("primary_handoff_failed")
                    } else {
                        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
                    }
                    handoffCompleted = true
                    return
                }
            } else {
                player.seekTo(targetIndex, incomingPosition)
                player.playWhenReady = false
                incomingPlayer.pause()
            }
            currentMediaMetadata.value = player.getMediaItemAt(targetIndex).metadata
            handoffCompleted = true
        } finally {
            if (!handoffCompleted) {
                crossfadeHandoffInProgress = false
                crossfadeHandoffParkingPrimary = false
                crossfadeHandoffProgress = 0f
                isCrossfading = false
                isCrossfadeTransitionAudible = false
                crossfadeProgress = 0f
                crossfadePlaybackRequested = false
                releaseSecondaryCrossfadePlayer()
                applyEffectiveVolumeImmediately()
            }
        }

        isCrossfading = false
        isCrossfadeTransitionAudible = false
        crossfadeHandoffInProgress = false
        crossfadeHandoffParkingPrimary = false
        crossfadeHandoffProgress = 0f
        crossfadeProgress = 0f
        crossfadeIncomingBaseVolume = 1f
        crossfadePlaybackRequested = false
        releaseSecondaryCrossfadePlayer()
        applyEffectiveVolumeImmediately()
        updateAudiblePlaybackRecovery()
        scheduleCrossfade()
    }

    private suspend fun awaitPrimaryCrossfadeHandoffReady(incomingPlayer: ExoPlayer): Boolean {
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + CROSSFADE_HANDOFF_READY_TIMEOUT_MS
        while (kotlinx.coroutines.currentCoroutineContext().isActive && android.os.SystemClock.elapsedRealtime() < deadlineMs) {
            if (player.playbackState == Player.STATE_READY && canHandoffWithoutRebuffer(incomingPlayer)) {
                return true
            }
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                return false
            }
            delay(10L)
        }
        return player.playbackState == Player.STATE_READY && canHandoffWithoutRebuffer(incomingPlayer)
    }

    private suspend fun awaitPrimarySeekReady(
        targetIndex: Int,
        timeoutMs: Long,
    ): Boolean {
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (kotlinx.coroutines.currentCoroutineContext().isActive && android.os.SystemClock.elapsedRealtime() < deadlineMs) {
            if (player.currentMediaItemIndex != targetIndex) return false
            if (localPlayer.playbackState == Player.STATE_READY) return true
            if (localPlayer.playbackState == Player.STATE_IDLE || localPlayer.playbackState == Player.STATE_ENDED) {
                return false
            }
            delay(CROSSFADE_HANDOFF_POLL_MS)
        }
        return player.currentMediaItemIndex == targetIndex && localPlayer.playbackState == Player.STATE_READY
    }

    private suspend fun awaitIncomingRendezvous(
        targetIndex: Int,
        incomingPlayer: ExoPlayer,
        parkedPrimaryPosMs: Long,
    ): Boolean {
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + CROSSFADE_HANDOFF_READY_TIMEOUT_MS
        while (kotlinx.coroutines.currentCoroutineContext().isActive && android.os.SystemClock.elapsedRealtime() < deadlineMs) {
            if (!crossfadePlaybackRequested) return false
            if (player.currentMediaItemIndex != targetIndex) return false
            if (incomingPlayer.playbackState == Player.STATE_IDLE || incomingPlayer.playbackState == Player.STATE_ENDED) {
                return true
            }
            val incomingPos = incomingPlayer.currentPosition.coerceAtLeast(0L)
            if (shouldReleaseParkedCrossfadePrimary(
                    incomingPositionMs = incomingPos,
                    parkedPrimaryPositionMs = parkedPrimaryPosMs,
                    audioStartLeadMs = CROSSFADE_HANDOFF_AUDIO_START_LEAD_MS,
                )
            ) {
                return true
            }
            delay(CROSSFADE_HANDOFF_POLL_MS)
        }
        return crossfadePlaybackRequested && player.currentMediaItemIndex == targetIndex
    }

    private suspend fun awaitPrimaryPositionAdvance(
        targetIndex: Int,
        positionAfterSeekMs: Long,
    ): Boolean {
        val deadlineMs = android.os.SystemClock.elapsedRealtime() + CROSSFADE_HANDOFF_READY_TIMEOUT_MS
        while (kotlinx.coroutines.currentCoroutineContext().isActive && android.os.SystemClock.elapsedRealtime() < deadlineMs) {
            if (!crossfadePlaybackRequested || !player.playWhenReady) return false
            if (player.currentMediaItemIndex != targetIndex) return false
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return false
            if (player.playbackState == Player.STATE_READY &&
                player.isPlaying &&
                hasPlaybackPositionAdvanced(positionAfterSeekMs, player.currentPosition)
            ) {
                return true
            }
            delay(CROSSFADE_HANDOFF_POLL_MS)
        }
        return player.currentMediaItemIndex == targetIndex &&
            player.playbackState == Player.STATE_READY &&
            player.isPlaying &&
            hasPlaybackPositionAdvanced(positionAfterSeekMs, player.currentPosition)
    }

    private suspend fun performCrossfadeHandoff(
        targetIndex: Int,
        incomingPlayer: ExoPlayer,
    ): Boolean {
        var startedAtMs = android.os.SystemClock.elapsedRealtime()
        var lastConfirmedPrimaryPositionMs = player.currentPosition.coerceAtLeast(0L)
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            if (!crossfadePlaybackRequested || !player.playWhenReady) {
                incomingPlayer.pause()
                return false
            }
            if (player.currentMediaItemIndex != targetIndex) return false
            if (player.playbackState != Player.STATE_READY || !player.isPlaying) {
                crossfadeHandoffProgress = 0f
                applyEffectiveVolume()
                if (!awaitPrimaryPositionAdvance(targetIndex, lastConfirmedPrimaryPositionMs)) return false
                lastConfirmedPrimaryPositionMs = player.currentPosition.coerceAtLeast(0L)
                startedAtMs = android.os.SystemClock.elapsedRealtime()
                continue
            }

            val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedAtMs
            crossfadeHandoffProgress =
                (elapsedMs.toFloat() / CROSSFADE_HANDOFF_DURATION_MS.toFloat()).coerceIn(0f, 1f)
            val handoffBaseVolume =
                secondaryCrossfadeTarget?.let { currentEffectivePlayerVolumeForMediaId(it.mediaId) }
                    ?: crossfadeIncomingBaseVolume
            applyCrossfadeVolumes(
                crossfadeHandoffProgress,
                handoffBaseVolume,
                handoffBaseVolume,
                incomingPlayer,
                localPlayer,
            )
            if (crossfadeHandoffProgress >= 1f) return true
            delay(CROSSFADE_HANDOFF_FRAME_MS)
        }
        return false
    }

    private fun canHandoffWithoutRebuffer(incomingPlayer: ExoPlayer): Boolean {
        if (player.currentMediaItem
                ?.localConfiguration
                ?.uri
                ?.bypassesPlaybackCache() == true
        ) {
            return true
        }
        if (hasBufferedForSmoothStart(localPlayer, CROSSFADE_HANDOFF_BUFFER_MS)) {
            val bufferedPosition = localPlayer.bufferedPosition
            val incomingPosition = incomingPlayer.currentPosition.coerceAtLeast(0L)
            return bufferedPosition == C.TIME_UNSET ||
                incomingPosition + CROSSFADE_HANDOFF_SEEK_GUARD_MS <= bufferedPosition
        }
        return false
    }

    private fun requiredCrossfadeStartBufferMs(durationMs: Long): Long =
        (durationMs + CROSSFADE_HANDOFF_BUFFER_MS)
            .coerceAtLeast(CROSSFADE_MIN_BUFFER_BEFORE_START_MS)
            .coerceAtMost(CROSSFADE_MAX_BUFFER_BEFORE_START_MS)

    private fun hasBufferedForSmoothStart(
        targetPlayer: ExoPlayer,
        minimumBufferedMs: Long,
    ): Boolean {
        if (minimumBufferedMs <= 0L) return true
        if (targetPlayer.currentMediaItem
                ?.localConfiguration
                ?.uri
                ?.bypassesPlaybackCache() == true
        ) {
            return true
        }

        val duration = targetPlayer.duration
        val currentPosition = targetPlayer.currentPosition.coerceAtLeast(0L)
        val remainingDuration =
            if (duration != C.TIME_UNSET && duration > currentPosition) {
                duration - currentPosition
            } else {
                Long.MAX_VALUE
            }
        val requiredBufferedMs = minimumBufferedMs.coerceAtMost(remainingDuration)
        if (requiredBufferedMs <= 0L) return true

        val bufferedDuration = targetPlayer.totalBufferedDuration.coerceAtLeast(0L)
        if (bufferedDuration >= requiredBufferedMs) return true

        return duration != C.TIME_UNSET &&
            targetPlayer.bufferedPosition >= duration - CROSSFADE_END_GUARD_MS
    }

    private fun handleCrossfadeSkipNext(targetPlayer: Player): Boolean {
        val targetIndex = secondaryCrossfadeTarget?.let(::resolveCrossfadeTargetIndex) ?: C.INDEX_UNSET
        val shouldDoubleSkip =
            targetIndex != C.INDEX_UNSET &&
                shouldDoubleSkipDuringCrossfade(
                    isAudibleCrossfadeActive = isCrossfadeTransitionAudible,
                    isHandoffCompletedOrMovedToIncoming = crossfadeHandoffInProgress,
                    isRepeatingSameTrack = targetIndex == targetPlayer.currentMediaItemIndex,
                )
        if (shouldDoubleSkip) {
            val timeline = targetPlayer.currentTimeline
            val effectiveRepeatMode =
                if (targetPlayer.repeatMode == REPEAT_MODE_ONE) REPEAT_MODE_OFF else targetPlayer.repeatMode
            val nextAfterTarget =
                if (!timeline.isEmpty && targetIndex in 0 until timeline.windowCount) {
                    timeline.getNextWindowIndex(targetIndex, effectiveRepeatMode, targetPlayer.shuffleModeEnabled)
                } else {
                    C.INDEX_UNSET
                }
            cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
            if (nextAfterTarget != C.INDEX_UNSET) {
                targetPlayer.seekToDefaultPosition(nextAfterTarget)
                return true
            }
            return false
        }
        if (isCrossfading || crossfadeHandoffInProgress) {
            cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
        }
        return false
    }

    private fun resolveCrossfadeTargetIndex(target: CrossfadeTarget): Int {
        if (target.index in 0 until player.mediaItemCount &&
            player.getMediaItemAt(target.index).mediaId == target.mediaId
        ) {
            return target.index
        }

        for (index in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(index).mediaId == target.mediaId) {
                return index
            }
        }
        return C.INDEX_UNSET
    }

    private fun cancelCrossfade(
        resetVolume: Boolean,
        resetPauseAtEnd: Boolean,
    ) {
        crossfadeTriggerJob?.cancel()
        crossfadeTriggerJob = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        isCrossfading = false
        isCrossfadeTransitionAudible = false
        crossfadeHandoffInProgress = false
        crossfadeHandoffParkingPrimary = false
        crossfadeHandoffProgress = 0f
        crossfadeProgress = 0f
        crossfadeIncomingBaseVolume = 1f
        crossfadePlaybackRequested = false
        if (::player.isInitialized && resetPauseAtEnd) {
            localPlayer.pauseAtEndOfMediaItems = false
        }
        releaseSecondaryCrossfadePlayer()
        if (resetVolume && ::player.isInitialized) {
            applyEffectiveVolumeImmediately()
        }
    }

    private fun abortCrossfadeAndResumePrimary(reason: String) {
        if (!::player.isInitialized) return

        val currentMediaId = player.currentMediaItem?.mediaId
        val targetIndex = secondaryCrossfadeTarget?.let(::resolveCrossfadeTargetIndex) ?: C.INDEX_UNSET
        val shouldResumePlayback = crossfadePlaybackRequested || player.playWhenReady
        val primaryAtEnd =
            player.playbackState == Player.STATE_ENDED ||
                (player.duration != C.TIME_UNSET && player.currentPosition >= player.duration)

        crossfadeSuppressedMediaId = currentMediaId

        Timber.tag(TAG).w("Falling back to primary playback after crossfade failure: reason=%s", reason)
        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)

        if (!shouldResumePlayback || player.currentMediaItem == null) return

        if (primaryAtEnd && targetIndex != C.INDEX_UNSET) {
            player.seekTo(targetIndex, 0L)
        }
        player.play()
    }

    private fun releaseSecondaryCrossfadePlayer() {
        val playerToRelease = secondaryCrossfadePlayer ?: return
        secondaryCrossfadePlayer = null
        secondaryCrossfadeTarget = null
        runCatching { playerToRelease.removeListener(secondaryCrossfadeListener) }
        runCatching { playerToRelease.stop() }
        runCatching { playerToRelease.clearMediaItems() }
        runCatching { playerToRelease.release() }
    }

    private fun calculateAudioNormalizationFactor(
        format: FormatEntity?,
        normalizeAudio: Boolean,
    ): Float {
        Timber.tag("AudioNormalization").d("Audio normalization enabled: $normalizeAudio")
        Timber
            .tag(
                "AudioNormalization",
            ).d("Format loudnessDb: ${format?.loudnessDb}, perceptualLoudnessDb: ${format?.perceptualLoudnessDb}")

        val factor =
            playbackLoudnessNormalizationFactor(
                enabled = normalizeAudio,
                perceptualLoudnessDb = format?.perceptualLoudnessDb,
                loudnessDb = format?.loudnessDb,
            )
        Timber.tag("AudioNormalization").i("Applying normalization factor: $factor")
        return factor
    }

    private fun resolveAudioNormalizationFactor(
        mediaId: String?,
        format: FormatEntity?,
        normalizeAudio: Boolean,
    ): Float {
        val currentMediaId = mediaId?.takeIf { it.isNotBlank() } ?: return 1f
        if (!normalizeAudio) {
            return 1f
        }

        if (format?.id == currentMediaId) {
            val factor = calculateAudioNormalizationFactor(format, normalizeAudio = true)
            audioNormalizationFactorCache[currentMediaId] = factor
            return factor
        }

        return audioNormalizationFactorCache[currentMediaId] ?: 1f
    }

    private fun shouldKeepPlaybackAudible(): Boolean {
        if (!::player.isInitialized) return false
        if (player.currentMediaItem == null || !player.playWhenReady) return false
        return player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
    }

    private fun ensureAudioFocusForActivePlayback(): Boolean {
        if (audioFocusCoordinator.ensureForPlayback(player.playWhenReady)) return true
        // Focus was denied; the coordinator recorded the resume flag, the service pauses Media3.
        if (player.playWhenReady) player.pause()
        return false
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        val transition =
            audioFocusCoordinator.onFocusChange(
                type = focusChange.toMediaFocusType(),
                playWhenReady = player.playWhenReady,
            )
        when (transition.playbackAction) {
            FocusPlaybackAction.PAUSE -> player.pause()
            FocusPlaybackAction.RESUME -> player.play()
            FocusPlaybackAction.NONE -> Unit
        }
    }

    private fun Int.toMediaFocusType(): MediaFocusType =
        when (this) {
            AudioManager.AUDIOFOCUS_GAIN -> MediaFocusType.GAIN
            AudioManager.AUDIOFOCUS_LOSS -> MediaFocusType.LOSS
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> MediaFocusType.LOSS_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> MediaFocusType.LOSS_TRANSIENT_CAN_DUCK
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> MediaFocusType.GAIN_TRANSIENT
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> MediaFocusType.GAIN_TRANSIENT_MAY_DUCK
            else -> MediaFocusType.NONE
        }

    private fun requestAudioFocus(): Boolean = audioFocusCoordinator.request()

    private fun abandonAudioFocus() = audioFocusCoordinator.abandon()

    fun hasAudioFocusForPlayback(): Boolean = audioFocusCoordinator.hasFocus

    private fun isDeviceMutedNow(): Boolean {
        val streamVolume =
            runCatching {
                audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }.getOrElse { error ->
                reportException(error)
                return player.isDeviceMuted || player.deviceVolume <= 0
            }
        val isStreamMuted =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                runCatching {
                    audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
                }.getOrElse { error ->
                    reportException(error)
                    false
                }

        return isStreamMuted || streamVolume <= 0
    }

    private fun isTogetherGuestSession(): Boolean {
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        return joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest
    }

    private fun registerMuteRecoveryObserver() {
        if (muteRecoveryObserver != null) return
        val observer =
            object : ContentObserver(Handler(mainLooper)) {
                override fun onChange(selfChange: Boolean) {
                    if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) {
                        handleDeviceMuteStateChanged()
                    }
                }
            }
        contentResolver.registerContentObserver(
            android.provider.Settings.System.CONTENT_URI,
            true,
            observer,
        )
        muteRecoveryObserver = observer
    }

    private fun unregisterMuteRecoveryObserver() {
        muteRecoveryObserver?.let { contentResolver.unregisterContentObserver(it) }
        muteRecoveryObserver = null
    }

    private fun handleDeviceMuteStateChanged(playbackRequestedWhileMuted: Boolean = false) {
        if (!pauseOnDeviceMuteEnabled || isTogetherGuestSession()) {
            wasAutoPausedByDeviceMute = false
            unregisterMuteRecoveryObserver()
            return
        }

        if (isDeviceMutedNow()) {
            if (playbackRequestedWhileMuted && restoreDeviceMusicVolumeForPlayback()) {
                wasAutoPausedByDeviceMute = false
                unregisterMuteRecoveryObserver()
                return
            }

            val canPauseNow =
                player.currentMediaItem != null &&
                    player.playWhenReady &&
                    player.playbackState != Player.STATE_IDLE &&
                    player.playbackState != Player.STATE_ENDED

            if (canPauseNow) {
                player.pause()
                wasAutoPausedByDeviceMute = true
                registerMuteRecoveryObserver()
                if (playbackRequestedWhileMuted) {
                    showDeviceMutePlaybackNotice()
                }
            }
            return
        }

        unregisterMuteRecoveryObserver()

        if (!wasAutoPausedByDeviceMute) return

        wasAutoPausedByDeviceMute = false
        val canResumeNow =
            player.currentMediaItem != null &&
                player.playbackState != Player.STATE_IDLE &&
                player.playbackState != Player.STATE_ENDED
        if (canResumeNow) {
            player.play()
        }
    }

    private fun restoreDeviceMusicVolumeForPlayback(): Boolean {
        val recoveryPercent = deviceMutePlaybackRecoveryVolumePercent.coerceIn(0, 100)
        if (recoveryPercent <= 0) return false

        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVolume <= 0) return false

        val targetVolume =
            ceil(maxVolume * (recoveryPercent / 100.0))
                .toInt()
                .coerceIn(1, maxVolume)

        return runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVolume, 0)
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
        }.getOrElse {
            reportException(it)
            false
        }
    }

    private fun showDeviceMutePlaybackNotice() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDeviceMutePlaybackNoticeAtElapsedMs < DEVICE_MUTE_PLAYBACK_NOTICE_INTERVAL_MS) return
        lastDeviceMutePlaybackNoticeAtElapsedMs = now
        scope.launch(SilentHandler) {
            Toast
                .makeText(
                    this@MusicService,
                    R.string.device_volume_zero_playback_paused,
                    Toast.LENGTH_SHORT,
                ).show()
        }
    }

    private val bluetoothReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
                if (!autoStartOnBluetoothEnabled) return

                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return

                val isAudioDevice =
                    try {
                        val majorClass = device.bluetoothClass?.majorDeviceClass
                        majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                            majorClass == BluetoothClass.Device.Major.WEARABLE
                    } catch (_: SecurityException) {
                        true
                    }

                if (!isAudioDevice) return

                scope.launch {
                    delay(1500)
                    handleBluetoothAutoStart()
                }
            }
        }

    private fun handleBluetoothAutoStart() {
        if (isTogetherGuestSession()) return

        if (player.currentMediaItem != null &&
            player.playbackState != Player.STATE_IDLE &&
            player.playbackState != Player.STATE_ENDED
        ) {
            if (!player.playWhenReady) {
                player.play()
            }
            return
        }

        if (player.mediaItemCount > 0) {
            player.prepare()
            player.play()
        }
    }

    @Suppress("DEPRECATION")
    private fun registerBluetoothReceiver() {
        if (bluetoothReceiverRegistered) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(bluetoothReceiver, filter)
        }
        bluetoothReceiverRegistered = true
    }

    private fun unregisterBluetoothReceiver() {
        if (!bluetoothReceiverRegistered) return
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (_: Exception) {
        }
        bluetoothReceiverRegistered = false
    }

    private fun waitOnNetworkError() {
        waitingForNetworkConnection.value = true
    }

    private fun skipOnError() {
        /**
         * Auto skip to the next media item on error.
         *
         * To prevent a "runaway diesel engine" scenario, force the user to take action after
         * too many errors come up too quickly. Pause to show player "stopped" state
         */
        consecutivePlaybackErr += 2
        val nextWindowIndex = player.nextMediaItemIndex

        if (consecutivePlaybackErr <= MAX_CONSECUTIVE_ERR && nextWindowIndex != C.INDEX_UNSET) {
            player.seekTo(nextWindowIndex, C.TIME_UNSET)
            player.prepare()
            player.play()
            return
        }

        player.pause()
        consecutivePlaybackErr = 0
    }

    private fun stopOnError() {
        player.pause()
    }

    private fun findStreamHttpFailure(
        error: PlaybackException,
    ): androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException? {
        var throwable: Throwable? = error.cause
        while (throwable != null) {
            if (throwable is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return throwable
            }
            throwable = throwable.cause
        }
        return null
    }

    private fun isRetryableRemoteParserFailure(error: PlaybackException): Boolean {
        if (
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        ) {
            return true
        }

        var throwable: Throwable? = error.cause
        while (throwable != null) {
            if (
                throwable.message?.contains("Skipping atom with length", ignoreCase = true) == true ||
                    throwable.isMedia3ExtractorBoundsFailure()
            ) {
                return true
            }
            throwable = throwable.cause
        }
        return false
    }

    private fun isCacheCorruptionError(
        error: PlaybackException,
        isContentCached: Boolean,
    ): Boolean {
        val isContainerParseError =
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            (isContentCached && error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        ) {
            return true
        }

        var throwable: Throwable? = error.cause
        while (throwable != null) {
            when {
                throwable is EOFException || throwable is Cache.CacheException -> {
                    return true
                }

                throwable is IOException &&
                    throwable.message?.contains("unexpected end of stream", ignoreCase = true) == true -> {
                    return true
                }

                throwable is IllegalStateException || throwable is IllegalArgumentException -> {
                    if (throwable.stackTrace.any { it.className.startsWith("androidx.media3.extractor") }) {
                        return true
                    }
                }

                isContentCached && throwable.isMedia3ExtractorBoundsFailure() -> {
                    return true
                }

                isContainerParseError && isContentCached && throwable is ParserException -> {
                    return true
                }

                isContainerParseError && isContentCached &&
                    throwable.message?.let {
                        it.contains("Invalid integer size", ignoreCase = true) ||
                            it.contains("Skipping atom with length", ignoreCase = true) ||
                            it.contains("contentIsMalformed=true", ignoreCase = true)
                    } == true -> {
                    return true
                }
            }
            throwable = throwable.cause
        }
        return false
    }

    private fun Throwable.isMedia3ExtractorBoundsFailure(): Boolean =
        this is ArrayIndexOutOfBoundsException &&
            stackTrace.any { it.className.startsWith("androidx.media3.extractor") }

    private fun retryPlaybackAfterStreamFailure(
        mediaId: String,
        isFullyDownloadedMedia: Boolean,
        responseException: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException,
    ): Boolean {
        if (isFullyDownloadedMedia) return false

        val recoverySnapshot = capturePlaybackRecoverySnapshot()

        val failedUrl = responseException.dataSpec.uri.toString()
        val requestProfile = StreamClientUtils.resolveRequestProfile(failedUrl)
        val cachedFailedUrl = playbackUrlCache[mediaId]?.takeIf { it.url == failedUrl }
        val cachedExtractorFailedUrl = extractorPlaybackUrlCache[mediaId]?.takeIf { it.url == failedUrl }
        val failedExpiredUrl = YTPlayerUtils.isExpiredOrNearExpiredStreamUrl(failedUrl)

        resolveAudioStream.invalidate(mediaId)
        YTPlayerUtils.invalidateCachedStreamUrls(mediaId)
if (
            !failedExpiredUrl &&
                requestProfile.clientKey.isNotEmpty() &&
                shouldRetireYouTubeMediaClient(
                    failedUrl = failedUrl,
                    cachedFailedUrl = cachedFailedUrl,
                    cachedExtractorFailedUrl = cachedExtractorFailedUrl,
                )
        ) {
            YTPlayerUtils.markMediaStreamClientFailed(mediaId, requestProfile.clientKey, responseException.responseCode)
        }

        if (!playbackStreamRecoveryTracker.registerRetryAttempt(mediaId)) {
            return false
        }

        Timber.tag("MusicService").i(
            "Retrying playback for %s after stream HTTP %d from %s failed",
            mediaId,
            responseException.responseCode,
            requestProfile.variantLabel,
        )
        return preparePlaybackFromSnapshot(recoverySnapshot)
    }

    private fun retryPlaybackAfterNetworkFailure(
        mediaId: String,
        isFullyDownloadedMedia: Boolean,
    ): Boolean {
        if (isFullyDownloadedMedia) return false

        val recoverySnapshot = capturePlaybackRecoverySnapshot()

        resolveAudioStream.invalidate(mediaId)
        YTPlayerUtils.invalidateCachedStreamUrls(mediaId)

        if (!playbackStreamRecoveryTracker.registerRetryAttempt(mediaId)) {
            return false
        }

        Timber.tag("MusicService").i("Retrying playback for %s after a transient network failure", mediaId)
        return preparePlaybackFromSnapshot(recoverySnapshot)
    }

    private fun capturePlaybackRecoverySnapshot(): PlaybackRecoverySnapshot? {
        val mediaItem = player.currentMediaItem ?: return null
        val mediaItemIndex = player.currentMediaItemIndex
        if (mediaItemIndex == C.INDEX_UNSET) return null

        val duration = player.duration
        val positionMs =
            player.currentPosition
                .coerceAtLeast(0L)
                .let { position ->
                    if (duration > 0L && duration != C.TIME_UNSET) {
                        position.coerceAtMost(duration)
                    } else {
                        position
                    }
                }

        return PlaybackRecoverySnapshot(
            mediaId = mediaItem.mediaId,
            positionMs = positionMs,
            playWhenReady = player.playWhenReady,
        )
    }

    private fun preparePlaybackFromSnapshot(snapshot: PlaybackRecoverySnapshot?): Boolean {
        if (snapshot == null) {
            player.prepare()
            return true
        }
        if (player.currentMediaItem?.mediaId != snapshot.mediaId) return false

        val currentIndex = player.currentMediaItemIndex
        val targetIndex =
            if (currentIndex in 0 until player.mediaItemCount &&
                player.getMediaItemAt(currentIndex).mediaId == snapshot.mediaId
            ) {
                currentIndex
            } else {
                (0 until player.mediaItemCount)
                    .firstOrNull { index -> player.getMediaItemAt(index).mediaId == snapshot.mediaId }
                    ?: return false
            }
        player.seekTo(targetIndex, snapshot.positionMs)
        player.prepare()
        player.playWhenReady = snapshot.playWhenReady
        return true
    }

    private fun updateNotification() {
        try {
            val customLayout =
                listOf(
                    CommandButton
                        .Builder()
                        .setDisplayName(
                            getString(
                                if (currentSong.value?.song?.liked == true) {
                                    R.string.action_remove_like
                                } else {
                                    R.string.action_like
                                },
                            ),
                        ).setIconResId(if (currentSong.value?.song?.liked == true) R.drawable.favorite else R.drawable.favorite_border)
                        .setSessionCommand(CommandToggleLike)
                        .setEnabled(currentSong.value != null)
                        .build(),
                    CommandButton
                        .Builder()
                        .setDisplayName(
                            getString(
                                when (player.repeatMode) {
                                    REPEAT_MODE_OFF -> R.string.repeat_mode_off
                                    REPEAT_MODE_ONE -> R.string.repeat_mode_one
                                    REPEAT_MODE_ALL -> R.string.repeat_mode_all
                                    else -> R.string.repeat_mode_off
                                },
                            ),
                        ).setIconResId(
                            when (player.repeatMode) {
                                REPEAT_MODE_OFF -> R.drawable.repeat
                                REPEAT_MODE_ONE -> R.drawable.repeat_one_on
                                REPEAT_MODE_ALL -> R.drawable.repeat_on
                                else -> R.drawable.repeat
                            },
                        ).setSessionCommand(CommandToggleRepeatMode)
                        .build(),
                    CommandButton
                        .Builder()
                        .setDisplayName(
                            getString(if (player.shuffleModeEnabled) R.string.action_shuffle_off else R.string.action_shuffle_on),
                        ).setIconResId(if (player.shuffleModeEnabled) R.drawable.shuffle_on else R.drawable.shuffle)
                        .setSessionCommand(CommandToggleShuffle)
                        .build(),
                    CommandButton
                        .Builder()
                        .setDisplayName(getString(R.string.start_radio))
                        .setIconResId(R.drawable.radio)
                        .setSessionCommand(CommandToggleStartRadio)
                        .setEnabled(currentSong.value != null && currentMediaMetadata.value?.isPodcast != true)
                        .build(),
                )
            mediaSession.setCustomLayout(customLayout)
            updateAndroidAutoButtons()
        } catch (e: Exception) {
            reportException(e)
        }
    }

    private fun updateAndroidAutoButtons(
        configuration: AndroidAutoConfiguration = androidAutoSettings.currentConfiguration(),
    ) {
        val buttons = buildAndroidAutoButtons(configuration)
        mediaSession.connectedControllers
            .filter { mediaLibrarySessionCallback.isCarController(mediaSession, it) }
            .forEach { controller ->
                mediaSession.setMediaButtonPreferences(controller, buttons)
                mediaSession.setCustomLayout(controller, buttons)
            }
    }

    private fun buildAndroidAutoButtons(configuration: AndroidAutoConfiguration): List<CommandButton> =
        listOf(configuration.primaryAction, configuration.secondaryAction)
            .filter { it != AndroidAutoCustomAction.NONE }
            .distinct()
            .map { action ->
                when (action) {
                    AndroidAutoCustomAction.LIKE -> CommandButton.Builder()
                        .setDisplayName(
                            getString(if (currentSong.value?.song?.liked == true) R.string.action_remove_like else R.string.action_like),
                        )
                        .setIconResId(
                            if (currentSong.value?.song?.liked == true) R.drawable.favorite else R.drawable.favorite_border,
                        )
                        .setSessionCommand(CommandToggleLike)
                        .setEnabled(currentSong.value != null)
                        .build()
                    AndroidAutoCustomAction.START_RADIO -> CommandButton.Builder()
                        .setDisplayName(getString(R.string.start_radio))
                        .setIconResId(R.drawable.radio)
                        .setSessionCommand(CommandToggleStartRadio)
                        .setEnabled(currentSong.value != null && currentMediaMetadata.value?.isPodcast != true)
                        .build()
                    AndroidAutoCustomAction.SHUFFLE -> CommandButton.Builder()
                        .setDisplayName(
                            getString(if (player.shuffleModeEnabled) R.string.action_shuffle_off else R.string.action_shuffle_on),
                        )
                        .setIconResId(if (player.shuffleModeEnabled) R.drawable.shuffle_on else R.drawable.shuffle)
                        .setSessionCommand(CommandToggleShuffle)
                        .build()
                    AndroidAutoCustomAction.REPEAT -> CommandButton.Builder()
                        .setDisplayName(
                            getString(
                                when (player.repeatMode) {
                                    REPEAT_MODE_ONE -> R.string.repeat_mode_one
                                    REPEAT_MODE_ALL -> R.string.repeat_mode_all
                                    else -> R.string.repeat_mode_off
                                },
                            ),
                        )
                        .setIconResId(
                            when (player.repeatMode) {
                                REPEAT_MODE_ONE -> R.drawable.repeat_one_on
                                REPEAT_MODE_ALL -> R.drawable.repeat_on
                                else -> R.drawable.repeat
                            },
                        )
                        .setSessionCommand(CommandToggleRepeatMode)
                        .build()
                    AndroidAutoCustomAction.NONE -> error("None is not a media button")
                }
            }

    fun refreshPlaybackNotification() {
        updateNotification()
        onUpdateNotification(mediaSession, hasResumablePlaybackNotification())
    }

    private suspend fun recoverSong(
        mediaId: String,
        playbackData: YTPlayerUtils.PlaybackData? = null,
    ) {
        if (!inFlightRecoverSongs.add(mediaId)) return
        try {
            val song = database.song(mediaId).first()
            val mediaMetadata =
                withContext(Dispatchers.Main) {
                    player.findNextMediaItemById(mediaId)?.metadata
                } ?: return
            val canUseNetwork = !isLowDataModeActive() && isNetworkCurrentlyConnected()
            val duration =
                song?.song?.duration?.takeIf { it != -1 }
                    ?: mediaMetadata.duration.takeIf { it != -1 }
                    ?: playbackData?.videoDetails?.lengthSeconds?.toInt()
                    ?: if (canUseNetwork) {
                        YTPlayerUtils
                            .playerResponseForMetadata(mediaId)
                            .getOrNull()
                            ?.videoDetails
                            ?.lengthSeconds
                            ?.toInt()
                    } else {
                        null
                    }
                    ?: -1
            database.query {
                if (song == null) {
                    insert(mediaMetadata.copy(duration = duration))
                } else if (song.song.duration == -1 && duration != -1) {
                    update(song.song.copy(duration = duration))
                }
            }
            if (mediaMetadata.isPodcast || !canUseNetwork) return
            if (!database.hasRelatedSongs(mediaId)) {
                startupContentionGate.awaitStartupClear()
                if (isLowDataModeActive() || !isNetworkCurrentlyConnected()) return
                val relatedEndpoint =
                    YouTube.next(WatchEndpoint(videoId = mediaId)).getOrNull()?.relatedEndpoint
                        ?: return
                val relatedPage = YouTube.related(relatedEndpoint).getOrNull() ?: return
                database.query {
                    relatedPage.songs
                        .map(SongItem::toMediaMetadata)
                        .onEach(::insert)
                        .map {
                            RelatedSongMap(
                                songId = mediaId,
                                relatedSongId = it.id,
                            )
                        }.forEach(::insert)
                }
            }
        } finally {
            inFlightRecoverSongs.remove(mediaId)
        }
    }

    fun playQueue(
        queue: Queue,
        playWhenReady: Boolean = true,
    ) {
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (!isTogetherApplyingRemote() && joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canChangeSong) {
                showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_PLAYQUEUE_DISABLED")
                return
            }
            ensureScopesActive()
            scope.launch(SilentHandler) {
                val initialStatus =
                    withContext(Dispatchers.IO) {
                        queue
                            .getInitialStatus()
                            .filterPlaybackContent(
                                hideExplicit = dataStore.get(HideExplicitKey, false),
                                hideVideo = dataStore.get(HideVideoKey, false),
                            )
                    }

                val targetItem =
                    initialStatus.items.getOrNull(initialStatus.mediaItemIndex)
                        ?: queue.preloadItem
                            ?.toMediaItem()
                            ?.takeUnless { item ->
                                item.hasBlockedArtist(loadBlockedArtistIds())
                            }

                val meta = targetItem?.metadata
                val trackId =
                    meta?.id?.trim().orEmpty().ifBlank {
                        targetItem?.mediaId?.trim().orEmpty()
                    }
                if (trackId.isBlank()) {
                    showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_PLAYQUEUE_NO_TRACK")
                    return@launch
                }

                val track =
                    moe.rukamori.archivetune.together.TogetherTrack(
                        id = trackId,
                        title = meta?.title ?: trackId,
                        artists = meta?.artists?.map { it.name }.orEmpty(),
                        durationSec = meta?.duration ?: -1,
                        thumbnailUrl = meta?.thumbnailUrl,
                    )

                val ops =
                    moe.rukamori.archivetune.together.TogetherGuestPlaybackPlanner.planPlayTrackNow(
                        roomState = joined.roomState,
                        participantId = joined.selfParticipantId,
                        track = track,
                        positionMs = initialStatus.position,
                        playWhenReady = playWhenReady,
                    )

                if (ops.isEmpty()) {
                    showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_PLAYQUEUE_BLOCKED")
                    return@launch
                }

                showTogetherNotice(getString(R.string.together_requesting_song_change), key = "GUEST_PLAYQUEUE_REQUEST")
                ops.forEach { op ->
                    when (op) {
                        is moe.rukamori.archivetune.together.TogetherGuestOp.Control -> requestTogetherControl(op.action)
                        is moe.rukamori.archivetune.together.TogetherGuestOp.AddTrack ->
                            requestTogetherAddTrack(op.track, op.mode, playNow = op.playNow)
                    }
                }
            }
            return
        }
        if (playWhenReady) {
            cancelIdleStop()
            promoteToStartedService()
            ensureStartedAsForeground()
        }
        cancelRestoredQueueHydration()
        ensureScopesActive()
        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
        cancelInfiniteQueueBootstrap()
        suppressAutoPlayback = false
        currentQueue = queue
        queueTitle = null
        val permanentShuffle = dataStore.get(PermanentShuffleKey, false)
        if (!permanentShuffle) {
            player.shuffleModeEnabled = false
        }

        clearAutomix()
        autoAddedMediaIds.clear()
        scope.launch(SilentHandler) {
            val hideExplicit = dataStore.get(HideExplicitKey, false)
            val hideVideo = dataStore.get(HideVideoKey, false)
            val autoLoadMoreEnabled = dataStore.get(AutoLoadMoreKey, true)
            val preloadItem =
                queue.preloadItem
                    ?.toMediaItem()
                    ?.takeUnless { item ->
                        item.hasBlockedArtist(loadBlockedArtistIds())
                    }
            if (preloadItem != null) {
                player.setMediaItem(preloadItem)
                player.prepare()
                player.playWhenReady = playWhenReady
            }
            var initialStatus =
                withContext(Dispatchers.IO) {
                    queue
                        .getInitialStatus()
                        .filterPlaybackContent(hideExplicit, hideVideo)
                }
            if (!autoLoadMoreEnabled && queue.shouldExpandToFullQueueWhenAutoLoadMoreDisabled() && queue.hasNextPage()) {
                val expandedItems = initialStatus.items.toMutableList()
                var pagesLoaded = 0
                while (queue.hasNextPage() && pagesLoaded < 200) {
                    pagesLoaded++
                    val nextItems =
                        withContext(Dispatchers.IO) {
                            queue
                                .nextPage()
                                .filterPlaybackContent(hideExplicit, hideVideo)
                        }
                    if (nextItems.isNotEmpty()) {
                        expandedItems += nextItems
                    }
                }
                initialStatus = initialStatus.copy(items = expandedItems)
            }
            if (initialStatus.title != null) {
                queueTitle = initialStatus.title
            }
            if (initialStatus.items.isEmpty()) return@launch
            if (preloadItem != null) {
                val preloadMediaId = preloadItem.mediaId.trim()
                val insertionIndex =
                    initialStatus.mediaItemIndex.coerceIn(0, initialStatus.items.size)
                val itemsBeforeCurrent =
                    initialStatus.items
                        .subList(0, insertionIndex)
                        .filterNot { preloadMediaId.isNotEmpty() && it.mediaId.trim() == preloadMediaId }
                val itemsAfterCurrent =
                    initialStatus.items
                        .subList(insertionIndex, initialStatus.items.size)
                        .filterNot { preloadMediaId.isNotEmpty() && it.mediaId.trim() == preloadMediaId }

                player.addMediaItems(0, itemsBeforeCurrent)
                player.addMediaItems(itemsAfterCurrent)
                if (player.shuffleModeEnabled) {
                    applyCurrentFirstShuffleOrder()
                }
            } else {
                val items = initialStatus.items
                val index = initialStatus.mediaItemIndex

                player.setMediaItems(items, index, initialStatus.position)
                player.prepare()
                player.playWhenReady = playWhenReady
                if (player.shuffleModeEnabled) {
                    applyCurrentFirstShuffleOrder()
                }
            }

            if (
                autoLoadMoreEnabled &&
                player.currentMetadata?.isPodcast != true &&
                !queue.hasNextPage() &&
                player.mediaItemCount - player.currentMediaItemIndex <= 3
            ) {
                onInfiniteQueueEnabled()
            }
        }
    }

    private fun applyCurrentFirstShuffleOrder() {
        val count = player.mediaItemCount
        if (count <= 1) return
        val currentIndex = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val shuffledIndices = IntArray(count) { it }
        shuffledIndices.shuffle()
        val currentPos = shuffledIndices.indexOf(currentIndex)
        if (currentPos >= 0) {
            shuffledIndices[currentPos] = shuffledIndices[0]
        }
        shuffledIndices[0] = currentIndex
        localPlayer.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
    }

    private fun buildPlayNextShuffleOrder(
        currentIndex: Int,
        insertionIndex: Int,
        insertionCount: Int,
    ): DefaultShuffleOrder? {
        if (insertionCount <= 0 || player.currentTimeline.isEmpty) return null

        fun adjustedIndex(index: Int): Int =
            if (index >= insertionIndex) {
                index + insertionCount
            } else {
                index
            }

        val timeline = player.currentTimeline
        val previousIndices = ArrayDeque<Int>()
        var traversalIndex = currentIndex
        while (true) {
            traversalIndex = timeline.getPreviousWindowIndex(traversalIndex, REPEAT_MODE_OFF, true)
            if (traversalIndex == C.INDEX_UNSET) {
                break
            }
            previousIndices.addFirst(adjustedIndex(traversalIndex))
        }

        val nextIndices = mutableListOf<Int>()
        traversalIndex = currentIndex
        while (true) {
            traversalIndex = timeline.getNextWindowIndex(traversalIndex, REPEAT_MODE_OFF, true)
            if (traversalIndex == C.INDEX_UNSET) {
                break
            }
            nextIndices += adjustedIndex(traversalIndex)
        }

        val shuffledIndices =
            buildList(player.mediaItemCount + insertionCount) {
                addAll(previousIndices)
                add(currentIndex)
                repeat(insertionCount) { offset ->
                    add(insertionIndex + offset)
                }
                addAll(nextIndices)
            }.toIntArray()

        return DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis())
    }

    fun startRadioSeamlessly() {
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (!isTogetherApplyingRemote() && joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canChangeSong) {
                showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_RADIO_DISABLED")
                return
            }
            showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_RADIO_UNSUPPORTED")
            return
        }
        cancelInfiniteQueueBootstrap()
        suppressAutoPlayback = false
        val currentMediaMetadata = player.currentMetadata ?: return

        val currentIndex = player.currentMediaItemIndex
        val currentMediaId = currentMediaMetadata.id
        if (currentSong.value?.song?.isLocal == true || currentMediaId.isLocalMediaId()) {
            return
        }

        scope.launch(SilentHandler) {
            val radioQueue =
                YouTubeQueue(
                    endpoint = WatchEndpoint(videoId = currentMediaId),
                    followAutomixPreview = true,
                )
            val initialStatus =
                withContext(Dispatchers.IO) {
                    radioQueue
                        .getInitialStatus()
                        .filterPlaybackContent(
                            hideExplicit = dataStore.get(HideExplicitKey, false),
                            hideVideo = dataStore.get(HideVideoKey, false),
                        )
                }

            if (initialStatus.title != null) {
                queueTitle = initialStatus.title
            }

            val radioItems =
                initialStatus.items.filter { item ->
                    item.mediaId != currentMediaId
                }

            if (radioItems.isNotEmpty()) {
                val itemCount = player.mediaItemCount

                if (itemCount > currentIndex + 1) {
                    player.removeMediaItems(currentIndex + 1, itemCount)
                }

                player.addMediaItems(currentIndex + 1, radioItems)
            }

            currentQueue = radioQueue
        }
    }

    fun clearAutomix() {
        autoAddedMediaIds.clear()
    }

    fun onInfiniteQueueDisabled() {
        cancelInfiniteQueueBootstrap()
        val currentIndex = player.currentMediaItemIndex
        val idsToRemove = synchronized(autoAddedMediaIds) { autoAddedMediaIds.toSet() }
        if (idsToRemove.isEmpty()) {
            return
        }
        for (i in player.mediaItemCount - 1 downTo 0) {
            if (i == currentIndex) continue
            val item = player.getMediaItemAt(i)
            if (item.mediaId in idsToRemove) {
                player.removeMediaItem(i)
            }
        }
        autoAddedMediaIds.clear()
        currentQueue = EmptyQueue
    }

    fun onInfiniteQueueEnabled() {
        val currentMeta = player.currentMetadata ?: return
        if (currentMeta.isPodcast) return
        if (isCurrentPlaybackItemLocal(currentMeta)) return
        if (infiniteQueueJob?.isActive == true) return

        val seedMediaId = currentMeta.id.trim().ifBlank { return }
        val generation = ++infiniteQueueGeneration
        infiniteQueueLoading.value = true

        infiniteQueueJob =
            scope.launch(SilentHandler) {
                try {
                    val hideExplicit = dataStore.get(HideExplicitKey, false)
                    val hideVideo = dataStore.get(HideVideoKey, false)
                    val radioQueue = YouTubeQueue(WatchEndpoint(videoId = seedMediaId), followAutomixPreview = true)
                    val status =
                        withContext(Dispatchers.IO) {
                            radioQueue
                                .getInitialStatus()
                                .filterPlaybackContent(hideExplicit, hideVideo)
                        }
                    val knownIds =
                        (0 until player.mediaItemCount)
                            .mapTo(mutableSetOf()) { player.getMediaItemAt(it).mediaId }
                    val newItems = status.items.filter { knownIds.add(it.mediaId) }.toMutableList()
                    var loadedPageCount = 1

                    while (
                        newItems.isEmpty() &&
                        radioQueue.hasNextPage() &&
                        loadedPageCount < INFINITE_QUEUE_MAX_BOOTSTRAP_PAGES
                    ) {
                        loadedPageCount++
                        val page =
                            withContext(Dispatchers.IO) {
                                radioQueue
                                    .nextPage()
                                    .filterPlaybackContent(hideExplicit, hideVideo)
                            }
                        newItems += page.filter { knownIds.add(it.mediaId) }
                    }

                    if (generation != infiniteQueueGeneration) return@launch

                    if (newItems.isNotEmpty()) {
                        player.addMediaItems(newItems)
                        newItems.forEach { autoAddedMediaIds.add(it.mediaId) }
                    }

                    currentQueue = radioQueue

                    if (player.playbackState == Player.STATE_ENDED ||
                        player.mediaItemCount == player.currentMediaItemIndex + 1
                    ) {
                        player.seekToNext()
                        player.play()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to bootstrap auto-queue")
                } finally {
                    if (generation == infiniteQueueGeneration) {
                        infiniteQueueJob = null
                        infiniteQueueLoading.value = false
                    }
                }
            }
    }

    private fun cancelInfiniteQueueBootstrap() {
        infiniteQueueGeneration++
        infiniteQueueJob?.cancel()
        infiniteQueueJob = null
        infiniteQueueLoading.value = false
    }

    fun stopAndClearPlayback(clearPersistentState: Boolean = false) {
        cancelRestoredQueueHydration()
        cancelInfiniteQueueBootstrap()
        suppressAutoPlayback = true
        cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
        clearAutomix()
        currentQueue = EmptyQueue
        queueTitle = null
        waitingForNetworkConnection.value = false
        currentMediaMetadata.value = null
        player.playWhenReady = false
        player.stop()
        player.clearMediaItems()
        abandonAudioFocus()
        closeAudioEffectSession()
        consecutivePlaybackErr = 0
        if (clearPersistentState) {
            clearPersistedQueueFiles()
        }
    }

    fun playNext(items: List<MediaItem>) {
        val allowedItems =
            items
                .filterBlockedArtists(blockedArtistIds)
                .filterVideo(hideMusicVideos)
        if (allowedItems.isEmpty()) return
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canEditQueue) {
                return
            }
            val tracks =
                allowedItems.mapNotNull { it.metadata }.map { meta ->
                    moe.rukamori.archivetune.together.TogetherTrack(
                        id = meta.id,
                        title = meta.title,
                        artists = meta.artists.map { it.name },
                        durationSec = meta.duration,
                        thumbnailUrl = meta.thumbnailUrl,
                    )
                }
            tracks.asReversed().forEach { track ->
                requestTogetherAddTrack(track, moe.rukamori.archivetune.together.AddTrackMode.PLAY_NEXT)
            }
            return
        }
        suppressAutoPlayback = false
        val insertionIndex = if (player.mediaItemCount == 0) 0 else player.currentMediaItemIndex + 1
        val playNextShuffleOrder =
            if (player.shuffleModeEnabled && player.mediaItemCount > 0) {
                buildPlayNextShuffleOrder(
                    currentIndex = player.currentMediaItemIndex,
                    insertionIndex = insertionIndex,
                    insertionCount = allowedItems.size,
                )
            } else {
                null
            }

        player.addMediaItems(insertionIndex, allowedItems)
        playNextShuffleOrder?.let(localPlayer::setShuffleOrder)
        player.prepare()
    }

    fun moveQueueItemToNext(mediaItemIndex: Int) {
        val currentIndex = player.currentMediaItemIndex
        if (
            player.mediaItemCount < 2 ||
            currentIndex == C.INDEX_UNSET ||
            mediaItemIndex !in 0 until player.mediaItemCount ||
            mediaItemIndex == currentIndex
        ) {
            return
        }

        if (player.shuffleModeEnabled) {
            val shuffledIndices = player.getQueueWindows().map { it.firstPeriodIndex }.toMutableList()
            val sourcePosition = shuffledIndices.indexOf(mediaItemIndex)
            val currentPosition = shuffledIndices.indexOf(currentIndex)
            if (sourcePosition == -1 || currentPosition == -1) return

            val destinationPosition = (currentPosition + 1).coerceAtMost(shuffledIndices.lastIndex)
            if (sourcePosition == destinationPosition) return

            shuffledIndices.move(sourcePosition, destinationPosition)
            localPlayer.setShuffleOrder(
                DefaultShuffleOrder(
                    shuffledIndices.toIntArray(),
                    System.currentTimeMillis(),
                ),
            )
            return
        }

        val destinationIndex = (currentIndex + 1).coerceAtMost(player.mediaItemCount - 1)
        if (mediaItemIndex != destinationIndex) {
            player.moveMediaItem(mediaItemIndex, destinationIndex)
        }
    }

    fun addToQueue(items: List<MediaItem>) {
        val allowedItems =
            items
                .filterBlockedArtists(blockedArtistIds)
                .filterVideo(hideMusicVideos)
        if (allowedItems.isEmpty()) return
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canEditQueue) {
                return
            }
            val tracks =
                allowedItems.mapNotNull { it.metadata }.map { meta ->
                    moe.rukamori.archivetune.together.TogetherTrack(
                        id = meta.id,
                        title = meta.title,
                        artists = meta.artists.map { it.name },
                        durationSec = meta.duration,
                        thumbnailUrl = meta.thumbnailUrl,
                    )
                }
            tracks.forEach { track ->
                requestTogetherAddTrack(track, moe.rukamori.archivetune.together.AddTrackMode.ADD_TO_QUEUE)
            }
            return
        }
        suppressAutoPlayback = false
        player.addMediaItems(allowedItems)
        player.prepare()
    }

    fun playFromVoiceSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        ensureScopesActive()
        scope.launch(SilentHandler) {
            val mediaItems =
                withContext(Dispatchers.IO) {
                    mediaLibrarySessionCallback.resolveVoiceMediaItems(trimmed)
                }
            if (mediaItems.isEmpty()) return@launch
            playQueue(ListQueue(items = mediaItems))
        }
    }

    fun startTogetherHost(
        port: Int,
        displayName: String,
        settings: moe.rukamori.archivetune.together.TogetherRoomSettings,
    ) {
        ensureScopesActive()
        keepTogetherServiceAlive()
        scope.launch(SilentHandler) {
            togetherSessionState.value = moe.rukamori.archivetune.together.TogetherSessionState.Idle
        }

        ioScope.launch(SilentHandler) {
            stopTogetherInternal()
            togetherIsOnlineSession = false
            val compatibleSettings =
                settings.copy(
                    allowGuestsToAddTracks = true,
                    allowGuestsToControlPlayback = true,
                )

            val localIp = getLocalIpv4Address()
            val sessionId =
                java.util.UUID
                    .randomUUID()
                    .toString()
            val sessionKey =
                java.util.UUID
                    .randomUUID()
                    .toString()
            val joinInfo =
                moe.rukamori.archivetune.together.TogetherJoinInfo(
                    host = localIp ?: "127.0.0.1",
                    port = port,
                    sessionId = sessionId,
                    sessionKey = sessionKey,
                )
            val joinLink =
                moe.rukamori.archivetune.together.TogetherLink
                    .encode(joinInfo)

            val server =
                moe.rukamori.archivetune.together.TogetherServer(
                    scope = ioScope,
                    sessionId = sessionId,
                    sessionKey = sessionKey,
                    hostDisplayName = displayName.trim().ifBlank { getString(R.string.app_name) },
                    initialSettings = compatibleSettings,
                    hostParticipantId = togetherHostId,
                    elapsedRealtimeMs = android.os.SystemClock::elapsedRealtime,
                )

            server.onEvent = { event ->
                ioScope.launch(SilentHandler) {
                    handleTogetherHostEvent(event) { server.currentSettings() }
                }
            }

            server.start(port)
            togetherServer = server
            scheduleTogetherHostInactivityTimeout(sessionId)

            scope.launch(SilentHandler) {
                togetherSessionState.value =
                    moe.rukamori.archivetune.together.TogetherSessionState.Hosting(
                        sessionId = sessionId,
                        joinLink = joinLink,
                        localAddressHint = localIp,
                        port = port,
                        settings = compatibleSettings,
                        roomState = null,
                    )
            }

            togetherBroadcastJob =
                ioScope.launch(SilentHandler) {
                    while (togetherServer === server) {
                        if (togetherAuthorityParticipantId == null || togetherAuthorityParticipantId == togetherHostId) {
                            val state = buildTogetherRoomState(sessionId = sessionId, hostId = togetherHostId)
                            server.broadcastRoomState(state)
                            scope.launch(SilentHandler) {
                                val hosting = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Hosting
                                if (hosting?.sessionId == sessionId) {
                                    togetherSessionState.value =
                                        hosting.copy(
                                            settings = server.currentSettings(),
                                            roomState =
                                                state.copy(
                                                    participants = server.currentParticipants(),
                                                    settings = server.currentSettings(),
                                                ),
                                        )
                                }
                            }
                            withTimeoutOrNull(TogetherPlaybackSync.broadcastIntervalMs(state.isPlaying)) {
                                togetherBroadcastWakeup.receive()
                            }
                        } else {
                            withTimeoutOrNull(TogetherPlaybackSync.PausedBroadcastIntervalMs) {
                                togetherBroadcastWakeup.receive()
                            }
                        }
                    }
                }
        }
    }

    private fun togetherOnlineErrorMessage(t: Throwable): String {
        if (t is moe.rukamori.archivetune.together.TogetherOnlineApiException) {
            val code = t.statusCode
            return when {
                code == 404 -> getString(R.string.together_session_not_found)
                code != null && code in 500..599 -> getString(R.string.together_server_error)
                else -> t.message ?: getString(R.string.network_unavailable)
            }
        }
        val root = generateSequence(t) { it.cause }.lastOrNull() ?: t
        return when (root) {
            is UnknownHostException -> getString(R.string.together_server_unreachable)
            is ConnectException -> getString(R.string.together_server_unreachable)
            is SocketTimeoutException -> getString(R.string.together_connection_timed_out)
            is javax.net.ssl.SSLHandshakeException -> getString(R.string.together_server_unreachable)
            else -> getString(R.string.network_unavailable)
        }
    }

    fun startTogetherOnlineHost(
        displayName: String,
        settings: moe.rukamori.archivetune.together.TogetherRoomSettings,
    ) {
        ensureScopesActive()
        keepTogetherServiceAlive()
        scope.launch(SilentHandler) {
            togetherSessionState.value = moe.rukamori.archivetune.together.TogetherSessionState.Idle
        }

        ioScope.launch(SilentHandler) {
            stopTogetherInternal()
            togetherIsOnlineSession = true
            val compatibleSettings =
                settings.copy(
                    allowGuestsToAddTracks = true,
                    allowGuestsToControlPlayback = true,
                )
            val hostName = displayName.trim().ifBlank { getString(R.string.app_name) }
            val sessionKey = moe.rukamori.archivetune.together.TogetherQuickTunnelInvite.randomSessionKey()
            val sessionId =
                moe.rukamori.archivetune.together.TogetherQuickTunnelInvite.sessionIdForKey(sessionKey)
            val originPort =
                runCatching {
                    java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
                }.getOrElse { t ->
                    scope.launch(SilentHandler) {
                        togetherSessionState.value =
                            moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                message = togetherOnlineErrorMessage(t),
                                recoverable = true,
                            )
                    }
                    reportException(t)
                    return@launch
                }

            val server =
                moe.rukamori.archivetune.together.TogetherServer(
                    scope = ioScope,
                    sessionId = sessionId,
                    sessionKey = sessionKey,
                    hostDisplayName = hostName,
                    initialSettings = compatibleSettings,
                    hostParticipantId = togetherHostId,
                    allowDesktopProtocol = true,
                    elapsedRealtimeMs = android.os.SystemClock::elapsedRealtime,
                )
            server.onEvent = { event ->
                ioScope.launch(SilentHandler) {
                    handleTogetherHostEvent(event) { server.currentSettings() }
                }
            }

            try {
                server.start(
                    port = originPort,
                    host = "127.0.0.1",
                    webSocketPath = "/party",
                    accessToken = sessionKey,
                )
                togetherServer = server
                scope.launch(SilentHandler) {
                    togetherSessionState.value =
                        moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline(
                            sessionId = sessionId,
                            code = "",
                            settings = compatibleSettings,
                            roomState = null,
                        )
                }

                val tunnel =
                    moe.rukamori.archivetune.together.AndroidCloudflaredQuickTunnel.start(
                        context = this@MusicService,
                        port = originPort,
                        scope = ioScope,
                    )
                if (togetherServer !== server) {
                    tunnel.close()
                    return@launch
                }
                togetherQuickTunnel = tunnel
                val inviteUrl =
                    moe.rukamori.archivetune.together.TogetherQuickTunnelInvite.encode(
                        publicBaseUrl = tunnel.publicBaseUrl,
                        sessionKey = sessionKey,
                    )
                scheduleTogetherHostInactivityTimeout(sessionId)

                scope.launch(SilentHandler) {
                    val current =
                        togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline
                    if (current?.sessionId == sessionId) {
                        togetherSessionState.value = current.copy(code = inviteUrl)
                    }
                }

                togetherBroadcastJob =
                    ioScope.launch(SilentHandler) {
                        while (togetherServer === server && togetherQuickTunnel === tunnel) {
                            val state =
                                if (togetherAuthorityParticipantId == null || togetherAuthorityParticipantId == togetherHostId) {
                                    buildTogetherRoomState(
                                        sessionId = sessionId,
                                        hostId = togetherHostId,
                                    )
                                } else {
                                    null
                                }
                            if (state != null) {
                                server.broadcastRoomState(state)
                                scope.launch(SilentHandler) {
                                    val hosting =
                                        togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline
                                    if (hosting?.sessionId == sessionId) {
                                        val currentSettings = server.currentSettings()
                                        togetherSessionState.value =
                                            hosting.copy(
                                                settings = currentSettings,
                                                roomState =
                                                    state.copy(
                                                        participants = server.currentParticipants(),
                                                        settings = currentSettings,
                                                    ),
                                            )
                                    }
                                }
                            }
                            withTimeoutOrNull(TogetherPlaybackSync.broadcastIntervalMs(state?.isPlaying == true)) {
                                togetherBroadcastWakeup.receive()
                            }
                        }
                    }
            } catch (t: Throwable) {
                reportException(t)
                scope.launch(SilentHandler) {
                    togetherSessionState.value =
                        moe.rukamori.archivetune.together.TogetherSessionState.Error(
                            message = t.message?.takeIf { it.isNotBlank() } ?: togetherOnlineErrorMessage(t),
                            recoverable = true,
                        )
                }
                stopTogetherInternal()
            }
        }
    }

    fun joinTogether(
        rawLink: String,
        displayName: String,
    ) {
        ensureScopesActive()
        keepTogetherServiceAlive()
        val joinInfo =
            moe.rukamori.archivetune.together.TogetherLink
                .decode(rawLink)
        if (joinInfo == null) {
            scope.launch(SilentHandler) {
                togetherSessionState.value =
                    moe.rukamori.archivetune.together.TogetherSessionState.Error(
                        message = getString(R.string.invalid_link),
                        recoverable = true,
                    )
            }
            return
        }

        scope.launch(SilentHandler) {
            togetherSessionState.value =
                moe.rukamori.archivetune.together.TogetherSessionState
                    .Joining(joinInfo.toDeepLink())
        }

        ioScope.launch(SilentHandler) {
            stopTogetherInternal()
            togetherIsOnlineSession = false
            val client =
                moe.rukamori.archivetune.together.TogetherClient(
                    ioScope,
                    clientId = getOrCreateTogetherClientId(),
                    elapsedRealtimeMs = android.os.SystemClock::elapsedRealtime,
                )
            togetherClient = client
            togetherClock =
                moe.rukamori.archivetune.together
                    .TogetherClock()
            togetherSelfParticipantId = null
            togetherLastAppliedQueueHash = null

            togetherClientEventsJob?.cancel()
            togetherClientEventsJob =
                ioScope.launch(SilentHandler) {
                    client.events.collect { event ->
                        when (event) {
                            is moe.rukamori.archivetune.together.TogetherClientEvent.Welcome -> {
                                togetherSelfParticipantId = event.welcome.participantId
                                scope.launch(SilentHandler) {
                                    val state = togetherSessionState.value
                                    if (state is moe.rukamori.archivetune.together.TogetherSessionState.Joining) {
                                        val selfName = displayName.trim().ifBlank { getString(R.string.together_role_guest) }
                                        val initial =
                                            moe.rukamori.archivetune.together.TogetherRoomState(
                                                sessionId = joinInfo.sessionId,
                                                hostId = togetherHostId,
                                                participants =
                                                    listOf(
                                                        moe.rukamori.archivetune.together.TogetherParticipant(
                                                            id = event.welcome.participantId,
                                                            name = selfName,
                                                            isHost = false,
                                                            isPending = event.welcome.isPending,
                                                            isConnected = true,
                                                            permissions = event.welcome.permissions ?: moe.rukamori.archivetune.together.TogetherGuestPermissions(),
                                                        ),
                                                    ),
                                                settings = event.welcome.settings,
                                                queue = emptyList(),
                                                queueHash = "",
                                                currentIndex = 0,
                                                isPlaying = false,
                                                positionMs = 0L,
                                                repeatMode = 0,
                                                shuffleEnabled = false,
                                                sentAtElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime(),
                                            )
                                        togetherSessionState.value =
                                            moe.rukamori.archivetune.together.TogetherSessionState.Joined(
                                                role = moe.rukamori.archivetune.together.TogetherRole.Guest,
                                                sessionId = joinInfo.sessionId,
                                                selfParticipantId = event.welcome.participantId,
                                                roomState = initial,
                                            )
                                    }
                                }
                                startTogetherHeartbeat(joinInfo.sessionId, client)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.RoomState -> {
                                applyRemoteRoomState(event.state)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.HostTransferred -> {
                                handleTogetherClientHostTransferred(event.transfer)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.ControlRequested -> {
                                val joined =
                                    togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                if (togetherAuthorityParticipantId == togetherSelfParticipantId &&
                                    joined?.roomState?.permissionsForKnownParticipant(event.request.participantId)?.allows(event.request.action) == true
                                ) {
                                    applyHostControl(event.request.action)
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.AddTrackRequested -> {
                                val joined =
                                    togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                if (togetherAuthorityParticipantId == togetherSelfParticipantId &&
                                    joined?.roomState?.permissionsForKnownParticipant(event.request.participantId)?.allows(event.request) == true
                                ) {
                                    applyHostAddTrack(event.request.track, event.request.mode, event.request.playNow)
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.JoinDecision -> {
                                if (!event.decision.approved) {
                                    scope.launch(SilentHandler) {
                                        togetherSessionState.value =
                                            moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                                message = getString(R.string.not_allowed),
                                                recoverable = true,
                                            )
                                    }
                                    ioScope.launch(SilentHandler) { stopTogetherInternal() }
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.ServerIssue -> {
                                Timber.tag("Together").w("server issue (lan) code=${event.code.orEmpty()} message=${event.message}")
                                when (event.code) {
                                    "GUEST_CONTROL_DISABLED" -> {
                                        showTogetherNotice(event.message, key = "GUEST_CONTROL_DISABLED")
                                        val joined =
                                            togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
                                            togetherPendingGuestControl = null
                                            togetherLastSentControlAction = null
                                            scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
                                        }
                                    }

                                    "GUEST_ADD_DISABLED" -> {
                                        showTogetherNotice(event.message, key = "GUEST_ADD_DISABLED")
                                    }

                                    "HOST_OFFLINE" -> {
                                        showTogetherNotice(event.message, key = "HOST_OFFLINE")
                                    }

                                    else -> {
                                        scope.launch(SilentHandler) {
                                            togetherSessionState.value =
                                                moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                                    message = event.message,
                                                    recoverable = true,
                                                )
                                        }
                                        ioScope.launch(SilentHandler) { stopTogetherInternal() }
                                    }
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.HeartbeatPong -> {
                                val clock = togetherClock ?: return@collect
                                clock.onPong(
                                    sentAtElapsedMs = event.pong.clientElapsedRealtimeMs,
                                    receivedAtElapsedMs = event.receivedAtElapsedRealtimeMs,
                                    serverElapsedMs = event.pong.serverElapsedRealtimeMs,
                                )
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.Error -> {
                                scope.launch(SilentHandler) {
                                    togetherSessionState.value =
                                        moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                            message = event.message,
                                            recoverable = true,
                                        )
                                }
                                ioScope.launch(SilentHandler) { stopTogetherInternal() }
                            }

                            moe.rukamori.archivetune.together.TogetherClientEvent.Disconnected -> {
                                val current = togetherSessionState.value
                                if (current is moe.rukamori.archivetune.together.TogetherSessionState.Idle) return@collect
                                scope.launch(SilentHandler) {
                                    val currentState = togetherSessionState.value
                                    togetherSessionState.value =
                                        moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                            message =
                                                if (currentState is moe.rukamori.archivetune.together.TogetherSessionState.Joined &&
                                                    currentState.role is moe.rukamori.archivetune.together.TogetherRole.Guest
                                                ) {
                                                    getString(R.string.together_host_left_session)
                                                } else {
                                                    getString(R.string.network_unavailable)
                                                },
                                            recoverable = true,
                                        )
                                }
                                ioScope.launch(SilentHandler) { stopTogetherInternal() }
                            }
                        }
                    }
                }

            client.connect(joinInfo, displayName.trim().ifBlank { getString(R.string.together_role_guest) })
        }
    }

    fun joinTogetherOnline(
        rawInvite: String,
        displayName: String,
    ) {
        ensureScopesActive()
        keepTogetherServiceAlive()
        val resolved =
            moe.rukamori.archivetune.together.TogetherQuickTunnelInvite
                .decode(rawInvite)
        if (resolved == null) {
            scope.launch(SilentHandler) {
                togetherSessionState.value =
                    moe.rukamori.archivetune.together.TogetherSessionState.Error(
                        message = getString(R.string.invalid_link),
                        recoverable = true,
                    )
            }
            return
        }

        scope.launch(SilentHandler) {
            togetherSessionState.value =
                moe.rukamori.archivetune.together.TogetherSessionState
                    .JoiningOnline(resolved.inviteUrl)
        }

        ioScope.launch(SilentHandler) {
            stopTogetherInternal()
            togetherIsOnlineSession = true

            val client =
                moe.rukamori.archivetune.together.TogetherClient(
                    ioScope,
                    clientId = getOrCreateTogetherClientId(),
                    elapsedRealtimeMs = android.os.SystemClock::elapsedRealtime,
                )
            togetherClient = client
            togetherClock =
                moe.rukamori.archivetune.together
                    .TogetherClock()
            togetherSelfParticipantId = null
            togetherLastAppliedQueueHash = null

            togetherClientEventsJob?.cancel()
            togetherClientEventsJob =
                ioScope.launch(SilentHandler) {
                    client.events.collect { event ->
                        when (event) {
                            is moe.rukamori.archivetune.together.TogetherClientEvent.Welcome -> {
                                togetherSelfParticipantId = event.welcome.participantId
                                scope.launch(SilentHandler) {
                                    val state = togetherSessionState.value
                                    if (state is moe.rukamori.archivetune.together.TogetherSessionState.JoiningOnline) {
                                        val selfName = displayName.trim().ifBlank { getString(R.string.together_role_guest) }
                                        val initial =
                                            moe.rukamori.archivetune.together.TogetherRoomState(
                                                sessionId = resolved.sessionId,
                                                hostId = togetherHostId,
                                                participants =
                                                    listOf(
                                                        moe.rukamori.archivetune.together.TogetherParticipant(
                                                            id = event.welcome.participantId,
                                                            name = selfName,
                                                            isHost = false,
                                                            isPending = event.welcome.isPending,
                                                            isConnected = true,
                                                            permissions = event.welcome.permissions ?: moe.rukamori.archivetune.together.TogetherGuestPermissions(),
                                                        ),
                                                    ),
                                                settings = event.welcome.settings,
                                                queue = emptyList(),
                                                queueHash = "",
                                                currentIndex = 0,
                                                isPlaying = false,
                                                positionMs = 0L,
                                                repeatMode = 0,
                                                shuffleEnabled = false,
                                                sentAtElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime(),
                                            )
                                        togetherSessionState.value =
                                            moe.rukamori.archivetune.together.TogetherSessionState.Joined(
                                                role = moe.rukamori.archivetune.together.TogetherRole.Guest,
                                                sessionId = resolved.sessionId,
                                                selfParticipantId = event.welcome.participantId,
                                                roomState = initial,
                                            )
                                    }
                                }
                                startTogetherHeartbeat(resolved.sessionId, client)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.RoomState -> {
                                applyRemoteRoomState(event.state)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.HostTransferred -> {
                                handleTogetherClientHostTransferred(event.transfer)
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.ControlRequested -> {
                                val joined =
                                    togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                if (togetherAuthorityParticipantId == togetherSelfParticipantId &&
                                    joined?.roomState?.permissionsForKnownParticipant(event.request.participantId)?.allows(event.request.action) == true
                                ) {
                                    applyHostControl(event.request.action)
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.AddTrackRequested -> {
                                val joined =
                                    togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                if (togetherAuthorityParticipantId == togetherSelfParticipantId &&
                                    joined?.roomState?.permissionsForKnownParticipant(event.request.participantId)?.allows(event.request) == true
                                ) {
                                    applyHostAddTrack(event.request.track, event.request.mode, event.request.playNow)
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.JoinDecision -> {
                                if (!event.decision.approved) {
                                    scope.launch(SilentHandler) {
                                        togetherSessionState.value =
                                            moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                                message = getString(R.string.not_allowed),
                                                recoverable = true,
                                            )
                                    }
                                    ioScope.launch(SilentHandler) { stopTogetherInternal() }
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.ServerIssue -> {
                                Timber.tag("Together").w("server issue (online) code=${event.code.orEmpty()} message=${event.message}")
                                when (event.code) {
                                    "GUEST_CONTROL_DISABLED" -> {
                                        showTogetherNotice(event.message, key = "GUEST_CONTROL_DISABLED")
                                        val joined =
                                            togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
                                        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
                                            togetherPendingGuestControl = null
                                            togetherLastSentControlAction = null
                                            scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
                                        }
                                    }

                                    "GUEST_ADD_DISABLED" -> {
                                        showTogetherNotice(event.message, key = "GUEST_ADD_DISABLED")
                                    }

                                    "HOST_OFFLINE" -> {
                                        showTogetherNotice(event.message, key = "HOST_OFFLINE")
                                    }

                                    else -> {
                                        scope.launch(SilentHandler) {
                                            togetherSessionState.value =
                                                moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                                    message = event.message,
                                                    recoverable = true,
                                                )
                                        }
                                        ioScope.launch(SilentHandler) { stopTogetherInternal() }
                                    }
                                }
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.HeartbeatPong -> {
                                val clock = togetherClock ?: return@collect
                                clock.onPong(
                                    sentAtElapsedMs = event.pong.clientElapsedRealtimeMs,
                                    receivedAtElapsedMs = event.receivedAtElapsedRealtimeMs,
                                    serverElapsedMs = event.pong.serverElapsedRealtimeMs,
                                )
                            }

                            is moe.rukamori.archivetune.together.TogetherClientEvent.Error -> {
                                scope.launch(SilentHandler) {
                                    togetherSessionState.value =
                                        moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                            message = event.message,
                                            recoverable = true,
                                        )
                                }
                                ioScope.launch(SilentHandler) { stopTogetherInternal() }
                            }

                            moe.rukamori.archivetune.together.TogetherClientEvent.Disconnected -> {
                                val current = togetherSessionState.value
                                if (current is moe.rukamori.archivetune.together.TogetherSessionState.Idle) return@collect
                                scope.launch(SilentHandler) {
                                    val currentState = togetherSessionState.value
                                    togetherSessionState.value =
                                        moe.rukamori.archivetune.together.TogetherSessionState.Error(
                                            message =
                                                if (currentState is moe.rukamori.archivetune.together.TogetherSessionState.Joined &&
                                                    currentState.role is moe.rukamori.archivetune.together.TogetherRole.Guest
                                                ) {
                                                    getString(R.string.together_host_left_session)
                                                } else {
                                                    getString(R.string.network_unavailable)
                                                },
                                            recoverable = true,
                                        )
                                }
                                ioScope.launch(SilentHandler) { stopTogetherInternal() }
                            }
                        }
                    }
                }

            client.connect(
                wsUrl = resolved.wsUrl,
                sessionId = resolved.sessionId,
                sessionKey = resolved.sessionKey,
                displayName = displayName.trim().ifBlank { getString(R.string.together_role_guest) },
            )
        }
    }

    fun leaveTogether() {
        ensureScopesActive()
        scope.launch(SilentHandler) {
            togetherSessionState.value = moe.rukamori.archivetune.together.TogetherSessionState.Idle
            scheduleStopIfIdle()
        }
        ioScope.launch(SilentHandler) { stopTogetherInternal() }
    }

    fun updateTogetherSettings(settings: moe.rukamori.archivetune.together.TogetherRoomSettings) {
        val server = togetherServer
        val onlineHost = togetherOnlineHost
        if (server == null && onlineHost == null) return
        val compatibleSettings =
            settings.copy(
                allowGuestsToAddTracks = true,
                allowGuestsToControlPlayback = true,
            )
        ioScope.launch(SilentHandler) {
            server?.updateSettings(compatibleSettings)
            onlineHost?.updateSettings(compatibleSettings)
        }
    }

    fun updateTogetherParticipantPermissions(
        participantId: String,
        permissions: moe.rukamori.archivetune.together.TogetherGuestPermissions,
    ) {
        val targetId = participantId.trim()
        if (targetId.isBlank()) return
        val server = togetherServer
        val onlineHost = togetherOnlineHost
        if (server == null && onlineHost == null) return
        ioScope.launch(SilentHandler) {
            server?.updateParticipantPermissions(targetId, permissions)
            onlineHost?.updateParticipantPermissions(targetId, permissions)
        }
    }

    fun approveTogetherParticipant(
        participantId: String,
        approved: Boolean,
    ) {
        val server = togetherServer
        val onlineHost = togetherOnlineHost
        if (server == null && onlineHost == null) return
        ioScope.launch(SilentHandler) {
            server?.approveParticipant(participantId, approved)
            onlineHost?.approveParticipant(participantId, approved)
        }
    }

    fun kickTogetherParticipant(
        participantId: String,
        reason: String? = null,
    ) {
        val onlineHost = togetherOnlineHost ?: return
        ioScope.launch(SilentHandler) {
            onlineHost.kickParticipant(participantId, reason)
        }
    }

    fun banTogetherParticipant(
        participantId: String,
        reason: String? = null,
    ) {
        val onlineHost = togetherOnlineHost ?: return
        ioScope.launch(SilentHandler) {
            onlineHost.banParticipant(participantId, reason)
        }
    }

    fun transferTogetherHostOwnership(participantId: String) {
        val targetId = participantId.trim()
        if (targetId.isBlank() || targetId == togetherHostId || targetId == togetherSelfParticipantId) return
        val server = togetherServer
        val onlineHost = togetherOnlineHost
        val client = togetherClient
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        ioScope.launch(SilentHandler) {
            when {
                server != null -> {
                    server.transferHostOwnership(targetId)
                }

                onlineHost != null -> {
                    onlineHost.transferHostOwnership(targetId)
                }

                joined?.role is moe.rukamori.archivetune.together.TogetherRole.Host && client != null -> {
                    client.transferHostOwnership(joined.sessionId, targetId)
                }
            }
        }
    }

    fun requestTogetherControl(action: moe.rukamori.archivetune.together.ControlAction) {
        val client =
            togetherClient ?: run {
                showTogetherNotice(getString(R.string.network_unavailable), key = "TOGETHER_CLIENT_MISSING")
                return
            }
        val state = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined ?: return
        if (state.role !is moe.rukamori.archivetune.together.TogetherRole.Guest) return
        if (!state.roomState.permissionsFor(state.selfParticipantId).allows(action)) {
            Timber.tag("Together").i("control blocked locally (disabled) action=${action::class.java.simpleName}")
            showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_CONTROL_DISABLED_LOCAL")
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val lastAction = togetherLastSentControlAction
        val lastAt = togetherLastSentControlAtElapsedMs
        if (lastAction == action && now - lastAt < 350L) return
        togetherLastSentControlAction = action
        togetherLastSentControlAtElapsedMs = now

        val timeout = if (togetherIsOnlineSession) 5000L else 2000L
        togetherPendingGuestControl =
            when (action) {
                moe.rukamori.archivetune.together.ControlAction.Play -> {
                    TogetherPendingGuestControl(desiredIsPlaying = true, requestedAtElapsedMs = now, expiresAtElapsedMs = now + timeout)
                }

                moe.rukamori.archivetune.together.ControlAction.Pause -> {
                    TogetherPendingGuestControl(desiredIsPlaying = false, requestedAtElapsedMs = now, expiresAtElapsedMs = now + timeout)
                }

                is moe.rukamori.archivetune.together.ControlAction.SeekToIndex -> {
                    TogetherPendingGuestControl(
                        desiredIndex = action.index.coerceAtLeast(0),
                        requestedAtElapsedMs = now,
                        expiresAtElapsedMs =
                            now + timeout,
                    )
                }

                is moe.rukamori.archivetune.together.ControlAction.SeekToTrack -> {
                    TogetherPendingGuestControl(
                        desiredTrackId = action.trackId.trim().ifBlank { null },
                        requestedAtElapsedMs = now,
                        expiresAtElapsedMs = now + timeout,
                    )
                }

                else -> {
                    togetherPendingGuestControl
                }
            }
        client.requestControl(state.sessionId, action)
    }

    fun requestTogetherAddTrack(
        track: moe.rukamori.archivetune.together.TogetherTrack,
        mode: moe.rukamori.archivetune.together.AddTrackMode,
        playNow: Boolean = false,
    ) {
        val client = togetherClient ?: return
        val state = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined ?: return
        if (state.role !is moe.rukamori.archivetune.together.TogetherRole.Guest) return
        val request =
            moe.rukamori.archivetune.together.AddTrackRequest(
                sessionId = state.sessionId,
                participantId = state.selfParticipantId,
                track = track,
                mode = mode,
                playNow = playNow,
            )
        if (!state.roomState.permissionsFor(state.selfParticipantId).allows(request)) {
            Timber.tag("Together").i("add blocked locally (disabled) mode=$mode trackId=${track.id}")
            showTogetherNotice(getString(R.string.not_allowed), key = "GUEST_ADD_DISABLED_LOCAL")
            return
        }
        client.requestAddTrack(state.sessionId, track, mode, playNow = playNow)
    }

    private suspend fun handleTogetherHostEvent(
        event: moe.rukamori.archivetune.together.TogetherServerEvent,
        currentSettings: suspend () -> moe.rukamori.archivetune.together.TogetherRoomSettings,
    ) {
        when (event) {
            is moe.rukamori.archivetune.together.TogetherServerEvent.ControlRequested -> {
                applyHostControl(event.request.action)
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.AddTrackRequested -> {
                applyHostAddTrack(event.request.track, event.request.mode, event.request.playNow)
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.ReplaceQueueRequested -> {
                applyHostReplaceQueue(event.tracks, event.startIndex)
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.RemoveTrackRequested -> {
                applyHostRemoveTrack(event.index, event.expectedId)
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.ParticipantJoined -> {
                val participant = event.participant
                if (!participant.isHost && !participant.isPending) {
                    togetherParticipantNames[participant.id] = participant.name
                    cancelTogetherHostInactivityTimeout()
                    showTogetherParticipantNotification(participant.name, joined = true)
                }
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.ParticipantLeft -> {
                val participantName =
                    togetherParticipantNames.remove(event.participantId)
                        ?: return
                showTogetherParticipantNotification(participantName, joined = false)
                if (togetherParticipantNames.isEmpty()) {
                    val sessionId =
                        when (val state = togetherSessionState.value) {
                            is moe.rukamori.archivetune.together.TogetherSessionState.Hosting -> {
                                state.sessionId
                            }

                            is moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline -> {
                                state.sessionId
                            }

                            is moe.rukamori.archivetune.together.TogetherSessionState.Joined -> {
                                state.sessionId.takeIf {
                                    state.role is moe.rukamori.archivetune.together.TogetherRole.Host
                                }
                            }

                            else -> {
                                null
                            }
                        }
                    if (sessionId != null) {
                        scheduleTogetherHostInactivityTimeout(sessionId)
                    }
                }
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.HostTransferred -> {
                val currentState = togetherSessionState.value
                val sessionId =
                    when (currentState) {
                        is moe.rukamori.archivetune.together.TogetherSessionState.Hosting -> currentState.sessionId
                        is moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline -> currentState.sessionId
                        is moe.rukamori.archivetune.together.TogetherSessionState.Joined -> currentState.sessionId
                        else -> null
                    }
                if (event.participantId == togetherHostId &&
                    togetherParticipantNames.isEmpty() &&
                    sessionId != null
                ) {
                    scheduleTogetherHostInactivityTimeout(sessionId)
                } else {
                    cancelTogetherHostInactivityTimeout()
                    togetherHostInactivityEndSession = null
                }
                handleTogetherHostTransferred(event.participantId)
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.RoomStateReceived -> {
                if (event.state.hostId != togetherHostId) {
                    togetherSelfParticipantId = togetherHostId
                    applyRemoteRoomState(event.state, force = true)
                }
            }

            is moe.rukamori.archivetune.together.TogetherServerEvent.Error -> {
                val current = togetherSessionState.value
                if (current is moe.rukamori.archivetune.together.TogetherSessionState.Idle) return
                togetherSessionState.value =
                    moe.rukamori.archivetune.together.TogetherSessionState.Error(
                        message = event.message,
                        recoverable = true,
                    )
                ioScope.launch(SilentHandler) { stopTogetherInternal() }
            }

            else -> {
                Unit
            }
        }
    }

    private suspend fun applyHostControl(action: moe.rukamori.archivetune.together.ControlAction) {
        withContext(Dispatchers.Main) {
            when (action) {
                moe.rukamori.archivetune.together.ControlAction.Play -> {
                    if (!player.playWhenReady) {
                        player.prepare()
                        player.playWhenReady = true
                    }
                }

                moe.rukamori.archivetune.together.ControlAction.Pause -> {
                    if (player.playWhenReady) {
                        player.playWhenReady = false
                    }
                }

                is moe.rukamori.archivetune.together.ControlAction.SeekTo -> {
                    player.seekTo(action.positionMs.coerceAtLeast(0L))
                    player.prepare()
                }

                moe.rukamori.archivetune.together.ControlAction.SkipNext -> {
                    if (player.hasNextMediaItem()) {
                        player.seekToNext()
                        player.prepare()
                        player.playWhenReady = true
                    }
                }

                moe.rukamori.archivetune.together.ControlAction.SkipPrevious -> {
                    if (player.hasPreviousMediaItem()) {
                        player.seekToPrevious()
                        player.prepare()
                        player.playWhenReady = true
                    }
                }

                is moe.rukamori.archivetune.together.ControlAction.SeekToTrack -> {
                    val trackId = action.trackId.trim()
                    if (trackId.isNotBlank()) {
                        val idx =
                            player.mediaItems.indexOfFirst {
                                val metaId = it.metadata?.id
                                it.mediaId == trackId || metaId == trackId
                            }
                        if (idx >= 0 && idx < player.mediaItemCount) {
                            player.seekTo(idx, action.positionMs.coerceAtLeast(0L))
                            player.prepare()
                            player.playWhenReady = true
                        }
                    }
                }

                is moe.rukamori.archivetune.together.ControlAction.SeekToIndex -> {
                    val idx = action.index.coerceAtLeast(0)
                    if (idx < player.mediaItemCount) {
                        player.seekTo(idx, action.positionMs.coerceAtLeast(0L))
                        player.prepare()
                        player.playWhenReady = true
                    }
                }

                is moe.rukamori.archivetune.together.ControlAction.SetRepeatMode -> {
                    if (player.repeatMode != action.repeatMode) {
                        player.repeatMode = action.repeatMode
                    }
                }

                is moe.rukamori.archivetune.together.ControlAction.SetShuffleEnabled -> {
                    if (player.shuffleModeEnabled != action.shuffleEnabled) {
                        player.shuffleModeEnabled = action.shuffleEnabled
                    }
                }
            }
        }
    }

    private suspend fun applyHostAddTrack(
        track: moe.rukamori.archivetune.together.TogetherTrack,
        mode: moe.rukamori.archivetune.together.AddTrackMode,
        playNow: Boolean = false,
    ) {
        val mediaItem = track.toMediaMetadata().toMediaItem()
        withContext(Dispatchers.Main) {
            if (playNow) {
                val insertionIndex = if (player.mediaItemCount == 0) 0 else player.currentMediaItemIndex.coerceAtLeast(0) + 1
                player.addMediaItem(insertionIndex.coerceAtMost(player.mediaItemCount), mediaItem)
                player.seekTo(insertionIndex.coerceAtMost(player.mediaItemCount - 1), 0L)
                player.prepare()
                player.playWhenReady = true
                return@withContext
            }
            when (mode) {
                moe.rukamori.archivetune.together.AddTrackMode.PLAY_NEXT -> playNext(listOf(mediaItem))
                moe.rukamori.archivetune.together.AddTrackMode.ADD_TO_QUEUE -> addToQueue(listOf(mediaItem))
            }
        }
    }

    private suspend fun applyHostReplaceQueue(
        tracks: List<moe.rukamori.archivetune.together.TogetherTrack>,
        startIndex: Int,
    ) {
        val items = tracks.map { it.toMediaMetadata().toMediaItem() }
        if (items.isEmpty()) return
        withContext(Dispatchers.Main) {
            val index = startIndex.coerceIn(0, items.lastIndex)
            suppressAutoPlayback = false
            currentQueue =
                moe.rukamori.archivetune.playback.queues.ListQueue(
                    title = getString(R.string.music_player),
                    items = items,
                    startIndex = index,
                    position = 0L,
                )
            queueTitle = null
            player.setMediaItems(items, index, 0L)
            player.prepare()
            player.playWhenReady = true
        }
    }

    private suspend fun applyHostRemoveTrack(
        index: Int,
        expectedId: String,
    ) {
        withContext(Dispatchers.Main) {
            if (index !in 0 until player.mediaItemCount || index == player.currentMediaItemIndex) return@withContext
            val item = player.getMediaItemAt(index)
            val id = item.metadata?.id?.takeIf { it.isNotBlank() } ?: item.mediaId
            if (id != expectedId) return@withContext
            player.removeMediaItem(index)
        }
    }

    private suspend fun buildTogetherRoomState(
        sessionId: String,
        hostId: String,
    ): moe.rukamori.archivetune.together.TogetherRoomState =
        withContext(Dispatchers.Main) {
            val tracks =
                player.mediaItems.mapNotNull { it.metadata }.map { meta ->
                    moe.rukamori.archivetune.together.TogetherTrack(
                        id = meta.id,
                        title = meta.title,
                        artists = meta.artists.map { it.name },
                        durationSec = meta.duration,
                        thumbnailUrl = meta.thumbnailUrl,
                    )
                }

            val queueHash =
                moe.rukamori.archivetune.utils
                    .md5(tracks.joinToString(separator = "|") { it.id })

            moe.rukamori.archivetune.together.TogetherRoomState(
                sessionId = sessionId,
                hostId = hostId,
                settings =
                    moe.rukamori.archivetune.together
                        .TogetherRoomSettings(),
                participants = emptyList(),
                queue = tracks,
                queueHash = queueHash,
                currentIndex = player.currentMediaItemIndex.coerceAtLeast(0),
                isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                repeatMode = player.repeatMode,
                shuffleEnabled = player.shuffleModeEnabled,
                sentAtElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime(),
            )
        }

    private fun markTogetherHostParticipant(
        state: moe.rukamori.archivetune.together.TogetherRoomState,
        hostId: String,
    ): moe.rukamori.archivetune.together.TogetherRoomState =
        state.copy(
            hostId = hostId,
            participants =
                state.participants.map { participant ->
                    participant.copy(isHost = participant.id == hostId)
                },
        )

    private fun handleTogetherHostTransferred(participantId: String) {
        togetherAuthorityParticipantId = participantId
        if (participantId != togetherHostId) {
            togetherSelfParticipantId = togetherHostId
        }
        scope.launch(SilentHandler) {
            when (val current = togetherSessionState.value) {
                is moe.rukamori.archivetune.together.TogetherSessionState.Hosting -> {
                    val roomState = current.roomState?.let { markTogetherHostParticipant(it, participantId) }
                    togetherSessionState.value =
                        moe.rukamori.archivetune.together.TogetherSessionState.Joined(
                            role =
                                if (participantId == togetherHostId) {
                                    moe.rukamori.archivetune.together.TogetherRole.Host
                                } else {
                                    moe.rukamori.archivetune.together.TogetherRole.Guest
                                },
                            sessionId = current.sessionId,
                            selfParticipantId = togetherHostId,
                            roomState =
                                roomState
                                    ?: moe.rukamori.archivetune.together.TogetherRoomState(
                                        sessionId = current.sessionId,
                                        hostId = participantId,
                                    ),
                        )
                }

                is moe.rukamori.archivetune.together.TogetherSessionState.HostingOnline -> {
                    val roomState = current.roomState?.let { markTogetherHostParticipant(it, participantId) }
                    togetherSessionState.value =
                        moe.rukamori.archivetune.together.TogetherSessionState.Joined(
                            role =
                                if (participantId == togetherHostId) {
                                    moe.rukamori.archivetune.together.TogetherRole.Host
                                } else {
                                    moe.rukamori.archivetune.together.TogetherRole.Guest
                                },
                            sessionId = current.sessionId,
                            selfParticipantId = togetherHostId,
                            roomState =
                                roomState
                                    ?: moe.rukamori.archivetune.together.TogetherRoomState(
                                        sessionId = current.sessionId,
                                        hostId = participantId,
                                    ),
                        )
                }

                is moe.rukamori.archivetune.together.TogetherSessionState.Joined -> {
                    togetherSessionState.value =
                        current.copy(
                            role =
                                if (current.selfParticipantId == participantId) {
                                    moe.rukamori.archivetune.together.TogetherRole.Host
                                } else {
                                    moe.rukamori.archivetune.together.TogetherRole.Guest
                                },
                            roomState = markTogetherHostParticipant(current.roomState, participantId),
                        )
                }

                else -> {
                    Unit
                }
            }
        }
    }

    private fun handleTogetherClientHostTransferred(transfer: moe.rukamori.archivetune.together.HostTransferred) {
        val participantId = transfer.participantId
        handleTogetherHostTransferred(participantId)
        val client = togetherClient ?: return
        if (participantId != togetherSelfParticipantId) return
        startTogetherAuthorityBroadcast(transfer.sessionId, participantId, client)
    }

    private fun startTogetherAuthorityBroadcast(
        sessionId: String,
        participantId: String,
        client: moe.rukamori.archivetune.together.TogetherClient,
    ) {
        togetherBroadcastJob?.cancel()
        togetherBroadcastJob =
            ioScope.launch(SilentHandler) {
                while (togetherClient === client && togetherAuthorityParticipantId == participantId) {
                    val state = buildTogetherRoomState(sessionId = sessionId, hostId = participantId)
                    client.sendRoomState(state)
                    withTimeoutOrNull(TogetherPlaybackSync.broadcastIntervalMs(state.isPlaying)) {
                        togetherBroadcastWakeup.receive()
                    }
                }
            }
    }

    private suspend fun applyRemoteRoomState(
        state: moe.rukamori.archivetune.together.TogetherRoomState,
        force: Boolean = false,
    ) {
        val pid = togetherSelfParticipantId ?: return
        val now = android.os.SystemClock.elapsedRealtime()

        val pending = togetherPendingGuestControl
        if (force) {
            togetherPendingGuestControl = null
        } else if (pending != null) {
            val currentTrackId = state.queue.getOrNull(state.currentIndex.coerceAtLeast(0))?.id
            val mismatch =
                (pending.desiredIsPlaying != null && state.isPlaying != pending.desiredIsPlaying) ||
                    (pending.desiredIndex != null && state.currentIndex != pending.desiredIndex) ||
                    (pending.desiredTrackId != null && currentTrackId != pending.desiredTrackId)
            if (now >= pending.expiresAtElapsedMs) {
                if ((pending.desiredIndex != null || pending.desiredTrackId != null) &&
                    now - pending.requestedAtElapsedMs >= 1200L &&
                    mismatch
                ) {
                    showTogetherNotice(getString(R.string.together_song_change_failed), key = "GUEST_SEEK_TIMEOUT")
                }
                togetherPendingGuestControl = null
            } else {
                if (mismatch) return
                togetherPendingGuestControl = null
            }
        }

        val sentAt = state.sentAtElapsedRealtimeMs
        if (TogetherPlaybackSync.isStaleRoomState(
                sentAtElapsedRealtimeMs = sentAt,
                lastAppliedSentAtElapsedRealtimeMs = togetherLastAppliedRoomStateSentAtElapsedMs,
                force = force,
            )
        ) {
            return
        }

        val targetPos =
            TogetherPlaybackSync.targetPositionMs(
                state = state,
                isOnlineSession = togetherIsOnlineSession,
                clockSnapshot = if (togetherIsOnlineSession) null else togetherClock?.snapshot(),
                nowElapsedRealtimeMs = now,
            )

        withContext(Dispatchers.Main) {
            togetherApplyingRemote = true
            togetherSuppressEchoUntilElapsedMs =
                TogetherPlaybackSync.echoSuppressionUntil(
                    android.os.SystemClock.elapsedRealtime(),
                )
            try {
                val desiredItems = state.queue.map { it.toMediaMetadata().toMediaItem() }
                val desiredIds = state.queue.map { it.id }
                val desiredHash = state.queueHash
                val localIds = player.mediaItems.mapNotNull { it.metadata?.id ?: it.mediaId }.filter { it.isNotBlank() }
                val localHash =
                    if (localIds.isEmpty()) {
                        ""
                    } else {
                        moe.rukamori.archivetune.utils
                            .md5(localIds.joinToString(separator = "|"))
                    }
                val needsRebuild =
                    TogetherPlaybackSync.needsQueueRebuild(
                        desiredHash = desiredHash,
                        desiredIds = desiredIds,
                        localHash = localHash,
                        localIds = localIds,
                    )

                if (desiredItems.isEmpty() && needsRebuild && player.mediaItemCount > 0) {
                    togetherLastAppliedQueueHash = desiredHash
                    suppressAutoPlayback = true
                    currentQueue = EmptyQueue
                    queueTitle = null
                    player.playWhenReady = false
                    player.stop()
                    player.clearMediaItems()
                    togetherLastRemoteAppliedIndex = -1
                } else if (desiredItems.isNotEmpty() && needsRebuild) {
                    togetherLastAppliedQueueHash = desiredHash.ifBlank { localHash }
                    val startIndex = state.currentIndex.coerceIn(0, desiredItems.lastIndex)
                    suppressAutoPlayback = false
                    currentQueue =
                        moe.rukamori.archivetune.playback.queues.ListQueue(
                            title = getString(R.string.music_player),
                            items = desiredItems,
                            startIndex = startIndex,
                            position = targetPos,
                        )
                    queueTitle = null
                    player.setMediaItems(desiredItems, startIndex, targetPos)
                    player.prepare()
                    player.repeatMode = state.repeatMode
                    player.shuffleModeEnabled = state.shuffleEnabled
                    player.playWhenReady = state.isPlaying
                    togetherLastRemoteAppliedIndex = startIndex
                } else {
                    val index =
                        if (player.mediaItemCount > 0) {
                            state.currentIndex.coerceIn(0, player.mediaItemCount - 1)
                        } else {
                            0
                        }
                    val indexChanged = player.mediaItemCount > 0 && index != player.currentMediaItemIndex

                    if (indexChanged) {
                        if (player.repeatMode != state.repeatMode) player.repeatMode = state.repeatMode
                        if (player.shuffleModeEnabled != state.shuffleEnabled) player.shuffleModeEnabled = state.shuffleEnabled
                        player.seekTo(index, targetPos)
                        player.prepare()
                        player.playWhenReady = state.isPlaying
                    } else {
                        val playbackStateChanged = player.playWhenReady != state.isPlaying
                        if (player.repeatMode != state.repeatMode) player.repeatMode = state.repeatMode
                        if (player.shuffleModeEnabled != state.shuffleEnabled) player.shuffleModeEnabled = state.shuffleEnabled
                        if (playbackStateChanged) player.playWhenReady = state.isPlaying
                        val shouldSeekForDrift =
                            TogetherPlaybackSync.shouldSeekForDrift(
                                currentPositionMs = player.currentPosition,
                                targetPositionMs = targetPos,
                                isPlaying = state.isPlaying,
                                isOnlineSession = togetherIsOnlineSession,
                            )
                        if (shouldSeekForDrift || (playbackStateChanged && !state.isPlaying)) {
                            player.seekTo(targetPos)
                            player.prepare()
                        }
                    }
                    togetherLastRemoteAppliedIndex = index
                }
                togetherLastRemoteAppliedPlayWhenReady = state.isPlaying
                togetherLastAppliedRoomStateSentAtElapsedMs = sentAt

                togetherSessionState.value =
                    moe.rukamori.archivetune.together.TogetherSessionState.Joined(
                        role = moe.rukamori.archivetune.together.TogetherRole.Guest,
                        sessionId = state.sessionId,
                        selfParticipantId = pid,
                        roomState = state,
                    )
            } finally {
                togetherApplyingRemote = false
            }
        }
    }

    private fun startTogetherHeartbeat(
        sessionId: String,
        client: moe.rukamori.archivetune.together.TogetherClient,
    ) {
        togetherHeartbeatJob?.cancel()
        togetherHeartbeatJob =
            ioScope.launch(SilentHandler) {
                var pingId = 0L
                while (togetherClient === client) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    client.sendHeartbeat(sessionId = sessionId, pingId = pingId++, clientElapsedRealtimeMs = now)
                    kotlinx.coroutines.delay(TogetherPlaybackSync.GuestHeartbeatIntervalMs)
                }
            }
    }

    private suspend fun stopTogetherInternal() {
        cancelTogetherHostInactivityTimeout()
        togetherHostInactivityEndSession = null

        togetherBroadcastJob?.cancel()
        togetherBroadcastJob = null

        togetherOnlineConnectJob?.cancel()
        togetherOnlineConnectJob = null

        togetherClientEventsJob?.cancel()
        togetherClientEventsJob = null

        togetherHeartbeatJob?.cancel()
        togetherHeartbeatJob = null

        togetherClock = null
        togetherSelfParticipantId = null
        togetherAuthorityParticipantId = null
        togetherParticipantNames.clear()
        togetherLastAppliedQueueHash = null
        togetherIsOnlineSession = false
        togetherApplyingRemote = false
        togetherSuppressEchoUntilElapsedMs = 0L
        togetherLastAppliedRoomStateSentAtElapsedMs = 0L
        togetherLastRemoteAppliedPlayWhenReady = null
        togetherLastRemoteAppliedIndex = -1
        togetherLastSentControlAtElapsedMs = 0L
        togetherLastSentControlAction = null
        togetherPendingGuestControl = null

        try {
            togetherClient?.close()
        } catch (_: Exception) {
        }
        togetherClient = null

        try {
            togetherOnlineHost?.close()
        } catch (_: Exception) {
        }
        togetherOnlineHost = null

        try {
            togetherQuickTunnel?.close()
        } catch (_: Exception) {
        }
        togetherQuickTunnel = null

        try {
            togetherServer?.stop()
        } catch (_: Exception) {
        }
        togetherServer = null
    }

    private fun moe.rukamori.archivetune.together.TogetherTrack.toMediaMetadata(): moe.rukamori.archivetune.models.MediaMetadata =
        moe.rukamori.archivetune.models.MediaMetadata(
            id = id,
            title = title,
            artists =
                artists.map { name ->
                    moe.rukamori.archivetune.models.MediaMetadata
                        .Artist(id = null, name = name)
                },
            duration = durationSec,
            thumbnailUrl = thumbnailUrl,
            album = null,
            setVideoId = null,
            explicit = false,
            liked = false,
            likedDate = null,
            inLibrary = null,
        )

    private fun getLocalIpv4Address(): String? =
        runCatching {
            java.net.NetworkInterface
                .getNetworkInterfaces()
                .toList()
                .asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList().asSequence() }
                .filterIsInstance<java.net.Inet4Address>()
                .map { it.hostAddress }
                .firstOrNull { it.isNotBlank() && it != "127.0.0.1" }
        }.getOrNull()

    private fun toggleLibrary() {
        database.query {
            currentSong.value?.let {
                update(it.song.toggleLibrary())
            }
        }
    }

    fun toggleLike() {
        val mediaMetadata = currentMediaMetadata.value ?: return
        ioScope.launch {
            try {
                val result =
                    toggleLikeMutex.withLock {
                        val requestedSong =
                            database.withTransaction {
                                val currentSongEntity =
                                    getSongById(mediaMetadata.id)
                                        ?: run {
                                            insert(mediaMetadata) {
                                                it.copy(isLocal = mediaMetadata.id.isLocalMediaId())
                                            }
                                            getSongById(mediaMetadata.id)
                                        }
                                        ?: return@withTransaction null
                                currentSongEntity.song.toggleLike()
                            } ?: return@withLock null
                        syncUtils.likeSong(requestedSong)
                    } ?: return@launch
                val song =
                    result.getOrElse { error ->
                        reportException(error)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MusicService, R.string.error_unknown, Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }

                // Check if auto-download on like is enabled and the song is now liked
                if (!song.isLocal && dataStore.get(AutoDownloadOnLikeKey, false) && song.liked) {
                    // Trigger download for the liked song
                    val downloadRequest =
                        androidx.media3.exoplayer.offline.DownloadRequest
                            .Builder(song.id, song.id.toUri())
                            .setCustomCacheKey(song.id)
                            .setData(song.title.toByteArray())
                            .build()
                    androidx.media3.exoplayer.offline.DownloadService.sendAddDownload(
                        this@MusicService,
                        ExoDownloadService::class.java,
                        downloadRequest,
                        false,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reportException(error)
            }
        }
    }

    fun toggleStartRadio() {
        startRadioSeamlessly()
    }

    private fun decodeBandLevelsMb(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { EqualizerJson.json.decodeFromString<List<Int>>(raw) }.getOrNull() ?: emptyList()
    }

    private fun encodeBandLevelsMb(levelsMb: List<Int>): String =
        runCatching {
            EqualizerJson.json.encodeToString(levelsMb)
        }.getOrNull().orEmpty()

    private fun readEqSettingsFromPrefs(prefs: Preferences): EqSettings {
        val levels = decodeBandLevelsMb(prefs[EqualizerBandLevelsMbKey])
        return EqSettings(
            enabled = prefs[EqualizerEnabledKey] ?: false,
            bandLevelsMb = levels,
            outputGainEnabled = prefs[EqualizerOutputGainEnabledKey] ?: false,
            outputGainMb = prefs[EqualizerOutputGainMbKey] ?: 0,
            bassBoostEnabled = prefs[EqualizerBassBoostEnabledKey] ?: false,
            bassBoostStrength = (prefs[EqualizerBassBoostStrengthKey] ?: 0).coerceIn(0, 1000),
            virtualizerEnabled = prefs[EqualizerVirtualizerEnabledKey] ?: false,
            virtualizerStrength = (prefs[EqualizerVirtualizerStrengthKey] ?: 0).coerceIn(0, 1000),
            autoHeadroomEnabled = prefs[EqualizerAutoHeadroomEnabledKey] ?: false,
        )
    }

    fun applyEqFlatPreset() {
        ioScope.launch {
            val caps = eqCapabilities.value
            val bandCount =
                caps?.bandCount ?: equalizer?.let { readAudioEffectValue("equalizer band count") { it.numberOfBands.toInt() } } ?: 0
            val encoded = encodeBandLevelsMb(List(bandCount.coerceAtLeast(0)) { 0 })
            dataStore.edit { prefs ->
                prefs[EqualizerEnabledKey] = true
                prefs[EqualizerBandLevelsMbKey] = encoded
                prefs[EqualizerSelectedProfileIdKey] = "flat"
            }
        }
    }

    fun applySystemEqPreset(presetIndex: Int) {
        scope.launch {
            ensureAudioEffects(localPlayer.audioSessionId)
            val eq = equalizer ?: return@launch
            val maxPreset = readAudioEffectValue("equalizer preset count") { eq.numberOfPresets.toInt() } ?: 0
            if (presetIndex !in 0 until maxPreset) return@launch

            runCatching { eq.usePreset(presetIndex.toShort()) }.getOrNull() ?: return@launch

            val bandCount = readAudioEffectValue("equalizer band count") { eq.numberOfBands.toInt() } ?: 0
            val levels =
                (0 until bandCount).map { band ->
                    readAudioEffectValue("equalizer band level for band $band") {
                        eq.getBandLevel(band.toShort()).toInt()
                    } ?: 0
                }

            val encoded = encodeBandLevelsMb(levels)
            if (encoded.isBlank()) return@launch

            ioScope.launch {
                dataStore.edit { prefs ->
                    prefs[EqualizerEnabledKey] = true
                    prefs[EqualizerBandLevelsMbKey] = encoded
                    prefs[EqualizerSelectedProfileIdKey] = "system:$presetIndex"
                }
            }
        }
    }

    private fun resampleLevelsByIndex(
        levelsMb: List<Int>,
        targetCount: Int,
    ): List<Int> {
        if (targetCount <= 0) return emptyList()
        if (levelsMb.isEmpty()) return List(targetCount) { 0 }
        if (levelsMb.size == targetCount) return levelsMb
        if (targetCount == 1) return listOf(levelsMb.sum() / levelsMb.size)

        val lastIndex = levelsMb.lastIndex.toFloat().coerceAtLeast(1f)
        return List(targetCount) { i ->
            val pos = i.toFloat() * lastIndex / (targetCount - 1).toFloat()
            val lo =
                kotlin.math
                    .floor(pos)
                    .toInt()
                    .coerceIn(0, levelsMb.lastIndex)
            val hi =
                kotlin.math
                    .ceil(pos)
                    .toInt()
                    .coerceIn(0, levelsMb.lastIndex)
            val t = (pos - lo.toFloat()).coerceIn(0f, 1f)
            val a = levelsMb[lo]
            val b = levelsMb[hi]
            (a + ((b - a) * t)).toInt()
        }
    }

    private inline fun <T> readAudioEffectValue(
        operation: String,
        block: () -> T,
    ): T? =
        runCatching(block)
            .onFailure { error ->
                Timber.tag("MusicService").w(error, "Audio effect query failed: %s", operation)
            }.getOrNull()

    private fun updateEqCapabilitiesFromEffect(eq: Equalizer) {
        val bandCount = readAudioEffectValue("equalizer band count") { eq.numberOfBands.toInt().coerceAtLeast(0) } ?: 0
        val range = readAudioEffectValue("equalizer band range") { eq.bandLevelRange }
        val minMb = range?.getOrNull(0)?.toInt() ?: -1500
        val maxMb = range?.getOrNull(1)?.toInt() ?: 1500
        val center =
            (0 until bandCount).map { band ->
                (
                    readAudioEffectValue("equalizer center frequency for band $band") {
                        eq.getCenterFreq(band.toShort())
                    } ?: 0
                ) / 1000
            }
        val presetCount = readAudioEffectValue("equalizer preset count") { eq.numberOfPresets.toInt().coerceAtLeast(0) } ?: 0
        val presets =
            (0 until presetCount).map { idx ->
                readAudioEffectValue("equalizer preset name for preset $idx") {
                    eq.getPresetName(idx.toShort()).toString()
                } ?: "Preset ${idx + 1}"
            }
        val capabilities =
            EqCapabilities(
                bandCount = bandCount,
                minBandLevelMb = minMb,
                maxBandLevelMb = maxMb,
                centerFreqHz = center,
                systemPresets = presets,
            )
        eqCapabilities.value = capabilities
        equalizerPlaybackController.updateCapabilities(capabilities)
    }

    private fun releaseAudioEffectInstances() {
        audioEffectsSessionId = null
        try {
            equalizer?.release()
        } catch (_: Exception) {
        }
        try {
            bassBoost?.release()
        } catch (_: Exception) {
        }
        try {
            virtualizer?.release()
        } catch (_: Exception) {
        }
        try {
            loudnessEnhancer?.release()
        } catch (_: Exception) {
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
        loudnessEnhancer = null
        eqCapabilities.value = null
        equalizerPlaybackController.updateCapabilities(null)
    }

    private fun releaseAudioEffects() {
        audioEffectsInitializationJob?.cancel()
        audioEffectsInitializationJob = null
        releaseAudioEffectInstances()
    }

    private fun ensureAudioEffects(sessionId: Int) {
        if (sessionId <= 0) return
        if (audioEffectsSessionId == sessionId && equalizer != null) return

        audioEffectsInitializationJob?.cancel()
        audioEffectsInitializationJob = null
        if (initializeAudioEffects(sessionId)) return

        audioEffectsInitializationJob =
            scope.launch {
                repeat(AUDIO_EFFECT_INITIALIZATION_MAX_ATTEMPTS - 1) {
                    delay(AUDIO_EFFECT_INITIALIZATION_RETRY_DELAY_MS)
                    if (localPlayer.audioSessionId != sessionId || !shouldKeepAudioEffectSessionOpen()) {
                        return@launch
                    }
                    if (initializeAudioEffects(sessionId)) return@launch
                }
            }
    }

    private fun initializeAudioEffects(sessionId: Int): Boolean {
        releaseAudioEffectInstances()
        audioEffectsSessionId = sessionId

        equalizer = createAudioEffect("Equalizer", sessionId) { Equalizer(0, sessionId) }
        bassBoost = createAudioEffect("BassBoost", sessionId) { BassBoost(0, sessionId) }
        virtualizer = createAudioEffect("Virtualizer", sessionId) { Virtualizer(0, sessionId) }
        loudnessEnhancer = createAudioEffect("LoudnessEnhancer", sessionId) { LoudnessEnhancer(sessionId) }

        equalizer?.let(::updateEqCapabilitiesFromEffect)
        applyEqSettingsToEffects(desiredEqSettings.value)
        return equalizer != null
    }

    private inline fun <T> createAudioEffect(
        name: String,
        sessionId: Int,
        factory: () -> T,
    ): T? =
        runCatching(factory)
            .onFailure { error ->
                Timber.tag(TAG).w(error, "%s initialization failed for audio session %d", name, sessionId)
            }.getOrNull()

    private fun applyEqSettingsToEffects(settings: EqSettings) {
        val eq = equalizer ?: return
        val caps = eqCapabilities.value
        val bandCount = caps?.bandCount ?: readAudioEffectValue("equalizer band count") { eq.numberOfBands.toInt() } ?: 0
        val minMb =
            caps?.minBandLevelMb ?: readAudioEffectValue("equalizer minimum band level") { eq.bandLevelRange.getOrNull(0)?.toInt() }
                ?: -1500
        val maxMb =
            caps?.maxBandLevelMb ?: readAudioEffectValue("equalizer maximum band level") { eq.bandLevelRange.getOrNull(1)?.toInt() } ?: 1500

        val levels = resampleLevelsByIndex(settings.bandLevelsMb, bandCount)
        runCatching { eq.enabled = settings.enabled }

        for (band in 0 until bandCount) {
            val levelMb = levels.getOrNull(band)?.coerceIn(minMb, maxMb) ?: 0
            runCatching { eq.setBandLevel(band.toShort(), levelMb.toShort()) }
        }

        bassBoost?.let { bb ->
            runCatching { bb.enabled = settings.enabled && settings.bassBoostEnabled }
            runCatching { bb.setStrength(settings.bassBoostStrength.toShort()) }
        }

        virtualizer?.let { v ->
            runCatching { v.enabled = settings.enabled && settings.virtualizerEnabled }
            runCatching { v.setStrength(settings.virtualizerStrength.toShort()) }
        }

        loudnessEnhancer?.let { le ->
            val automaticHeadroomMb = -(levels.maxOrNull()?.coerceAtLeast(0) ?: 0)
            val gainMb =
                when {
                    settings.autoHeadroomEnabled -> automaticHeadroomMb
                    settings.outputGainEnabled -> settings.outputGainMb.coerceIn(-1500, 1500)
                    else -> 0
                }
            runCatching { le.setTargetGain(gainMb) }
            runCatching { le.enabled = settings.enabled && (settings.autoHeadroomEnabled || settings.outputGainEnabled) }
        }
    }

    private fun shouldKeepAudioEffectSessionOpen(): Boolean {
        val playbackState = localPlayer.playbackState
        return playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY
    }

    private fun reconcileAudioEffectSession() {
        if (!shouldKeepAudioEffectSessionOpen()) {
            closeAudioEffectSession()
            return
        }

        val sessionId = localPlayer.audioSessionId
        if (sessionId > 0) {
            rebindAudioEffectSession(sessionId)
        }
    }

    private fun openAudioEffectSession() {
        if (isAudioEffectSessionOpened) return
        val sessionId = localPlayer.audioSessionId
        if (sessionId <= 0) return
        isAudioEffectSessionOpened = true
        openedAudioSessionId = sessionId
        ensureAudioEffects(sessionId)
        sendOpenAudioEffectSessionBroadcast(sessionId)
    }

    private fun closeAudioEffectSession() {
        if (!isAudioEffectSessionOpened) return
        isAudioEffectSessionOpened = false
        val sessionId = openedAudioSessionId ?: localPlayer.audioSessionId
        openedAudioSessionId = null
        releaseAudioEffects()
        if (sessionId <= 0) return
        sendCloseAudioEffectSessionBroadcast(sessionId)
    }

    private fun rebindAudioEffectSession(newSessionId: Int) {
        if (newSessionId <= 0 || !shouldKeepAudioEffectSessionOpen()) return
        val oldSessionId = openedAudioSessionId
        if (!isAudioEffectSessionOpened) {
            openAudioEffectSession()
            return
        }
        if (oldSessionId == newSessionId) {
            ensureAudioEffects(newSessionId)
            return
        }

        if (oldSessionId != null && oldSessionId > 0) {
            sendCloseAudioEffectSessionBroadcast(oldSessionId)
        }
        openedAudioSessionId = newSessionId
        ensureAudioEffects(newSessionId)
        sendOpenAudioEffectSessionBroadcast(newSessionId)
    }

    private fun sendOpenAudioEffectSessionBroadcast(sessionId: Int) {
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun sendCloseAudioEffectSessionBroadcast(sessionId: Int) {
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            },
        )
    }

    private fun historyThresholdMs(): Long =
        (runCatching { dataStore[HistoryDuration] }.getOrNull() ?: HISTORY_DURATION_DEFAULT)
            .coerceIn(HISTORY_DURATION_MIN, HISTORY_DURATION_MAX)
            .toLong() * 1000L

    private fun currentHistoryPlayedMs(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()): Long {
        val runningPlayMs =
            currentHistoryStartedAtElapsedMs
                ?.let { (nowElapsedMs - it).coerceAtLeast(0L) }
                ?: 0L
        return currentHistoryAccumulatedPlayMs + runningPlayMs
    }

    private fun flushCurrentHistoryPlayedTime(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()) {
        currentHistoryAccumulatedPlayMs = currentHistoryPlayedMs(nowElapsedMs)
        currentHistoryStartedAtElapsedMs = null
    }

    private fun updatePendingHistoryFinalization(
        mediaId: String,
        sessionToken: Long,
        result: ImmediateHistoryResult,
    ) {
        val pendingSessions = pendingHistoryFinalizations[mediaId] ?: return
        val index = pendingSessions.indexOfFirst { it.sessionToken == sessionToken }
        if (index == -1) return

        val existing = pendingSessions[index]
        pendingSessions[index] =
            existing.copy(
                eventId = result.eventId ?: existing.eventId,
            )
    }

    private fun enqueueCurrentHistorySessionForFinalization() {
        val mediaId = currentHistoryMediaId ?: return
        if (currentHistorySessionQueued) return

        pendingHistoryFinalizations
            .getOrPut(mediaId) { mutableListOf() }
            .add(
                PendingHistoryFinalization(
                    sessionToken = currentHistorySessionToken,
                    eventId = currentHistoryEventId,
                ),
            )
        currentHistorySessionQueued = true
    }

    private fun popPendingHistoryFinalization(mediaId: String): PendingHistoryFinalization? {
        val pendingSessions = pendingHistoryFinalizations[mediaId] ?: return null
        val pending = pendingSessions.firstOrNull() ?: return null
        pendingSessions.removeAt(0)
        if (pendingSessions.isEmpty()) {
            pendingHistoryFinalizations.remove(mediaId)
        }
        return pending
    }

    private fun beginHistorySession(
        mediaId: String?,
        forceNew: Boolean = false,
    ) {
        val normalizedMediaId = mediaId?.trim()?.takeIf { it.isNotEmpty() }
        if (!forceNew && currentHistoryMediaId == normalizedMediaId && currentHistorySessionToken != 0L) {
            updateHistoryTrackingPlaybackState()
            return
        }

        historyThresholdJob?.cancel()
        historyThresholdJob = null
        flushCurrentHistoryPlayedTime()
        enqueueCurrentHistorySessionForFinalization()

        currentHistorySessionToken = ++nextHistorySessionToken
        currentHistoryMediaId = normalizedMediaId
        currentHistoryAccumulatedPlayMs = 0L
        currentHistoryStartedAtElapsedMs = null
        currentHistoryEventId = null
        currentHistoryImmediateAttempted = false
        currentHistorySessionQueued = false

        updateHistoryTrackingPlaybackState()
    }

    private fun currentAuthoritativeStatisticsSong(): AndroidStatisticsSong? {
        if (!::player.isInitialized) return null
        val metadata = player.currentMetadata ?: return null
        val durationMs =
            player.duration
                .takeIf { it != C.TIME_UNSET && it > 0L }
                ?: metadata.duration.takeIf { it > 0 }?.toLong()?.times(1_000L)
        return AndroidStatisticsSong(
            id = metadata.id,
            title = metadata.title,
            artists =
                metadata.artists.map { artist ->
                    AndroidStatisticsArtist(id = artist.id, name = artist.name)
                },
            album = metadata.album?.let { album -> AndroidStatisticsAlbum(id = album.id, title = album.title) },
            artworkUrl = metadata.thumbnailUrl,
            durationMs = durationMs,
        )
    }

    private fun sampleAuthoritativeStatistics() {
        if (!::authoritativeStatisticsTracker.isInitialized || !::player.isInitialized) return
        authoritativeStatisticsTracker.onSnapshot(
            snapshot =
                AndroidStatisticsPlaybackSnapshot(
                    song = currentAuthoritativeStatisticsSong(),
                    playWhenReady = player.playWhenReady,
                    ready = player.playbackState == Player.STATE_READY,
                ),
            eligible = authoritativeStatisticsEligible,
        )
    }

    private fun updateHistoryTrackingPlaybackState() {
        val mediaId = currentHistoryMediaId
        if (mediaId == null || currentHistorySessionQueued) {
            historyThresholdJob?.cancel()
            historyThresholdJob = null
            currentHistoryStartedAtElapsedMs = null
            return
        }

        if (player.isPlaying) {
            if (currentHistoryStartedAtElapsedMs == null) {
                currentHistoryStartedAtElapsedMs = android.os.SystemClock.elapsedRealtime()
            }
        } else {
            flushCurrentHistoryPlayedTime()
        }

        syncHistoryThresholdJob()
    }

    private fun syncHistoryThresholdJob() {
        historyThresholdJob?.cancel()
        historyThresholdJob = null

        val mediaId = currentHistoryMediaId ?: return
        if (currentHistorySessionQueued) return
        if (dataStore.get(PauseListenHistoryKey, false)) return
        if (currentHistoryEventId != null) return

        val thresholdMs = historyThresholdMs()
        val playedMs = currentHistoryPlayedMs()
        if (playedMs >= thresholdMs) {
            if (!currentHistoryImmediateAttempted) {
                maybeRecordCurrentPlaybackHistory()
            }
            return
        }
        if (!player.isPlaying) return

        historyThresholdJob =
            scope.launch {
                delay((thresholdMs - playedMs).coerceAtLeast(0L))
                maybeRecordCurrentPlaybackHistory()
            }
    }

    private fun maybeRecordCurrentPlaybackHistory() {
        val mediaId = currentHistoryMediaId ?: return
        if (currentHistorySessionQueued) return
        if (dataStore.get(PauseListenHistoryKey, false)) return

        val thresholdMs = historyThresholdMs()
        val playedMs = currentHistoryPlayedMs()
        if (playedMs < thresholdMs) {
            syncHistoryThresholdJob()
            return
        }

        val sessionToken = currentHistorySessionToken
        if (historyRecordingJobs.containsKey(sessionToken)) return
        currentHistoryImmediateAttempted = true

        val eventIdSnapshot = currentHistoryEventId
        val mediaMetadataSnapshot = player.currentMetadata?.takeIf { it.id == mediaId }

        val deferred =
            scope.async {
                withContext(Dispatchers.IO) {
                    val resolvedEventId =
                        eventIdSnapshot
                            ?: insertPlaybackHistoryEvent(
                                mediaId = mediaId,
                                playTimeMs = playedMs,
                                mediaMetadata = mediaMetadataSnapshot,
                            )
                    ImmediateHistoryResult(
                        eventId = resolvedEventId,
                    )
                }
            }

        historyRecordingJobs[sessionToken] = deferred
        scope.launch {
            val result =
                runCatching { deferred.await() }
                    .onFailure(::reportException)
                    .getOrNull()

            historyRecordingJobs.remove(sessionToken)

            if (result != null) {
                if (currentHistorySessionToken == sessionToken &&
                    !currentHistorySessionQueued &&
                    currentHistoryMediaId == mediaId
                ) {
                    currentHistoryEventId = result.eventId ?: currentHistoryEventId
                } else {
                    updatePendingHistoryFinalization(mediaId, sessionToken, result)
                }
            }

            syncHistoryThresholdJob()
        }
    }

    private suspend fun insertPlaybackHistoryEvent(
        mediaId: String,
        playTimeMs: Long,
        mediaMetadata: moe.rukamori.archivetune.models.MediaMetadata?,
    ): Long? =
        try {
            database.withTransaction {
                if (song(mediaId).first() == null && mediaMetadata != null) {
                    insert(mediaMetadata)
                }

                insert(
                    Event(
                        songId = mediaId,
                        timestamp = LocalDateTime.now(),
                        playTime = playTimeMs,
                    ),
                ).takeIf { it > 0L }
            }
        } catch (_: SQLException) {
            null
        } catch (throwable: Throwable) {
            reportException(throwable)
            null
        }

    private val youtubeListenClient = lazy {
        io.ktor.client.HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
            followRedirects = false
            install(io.ktor.client.plugins.HttpTimeout) { requestTimeoutMillis = 10_000 }
            engine {
                config {
                    proxy(YouTube.proxy)
                    addInterceptor(moe.rukamori.archivetune.innertube.NetworkGatekeeper)
                }
            }
        }
    }

    private fun youtubeListenEnabled() = !dataStore.get(PauseListenHistoryKey, false)

    private val youtubeListenReporter by lazy {
        YouTubeListenReporter(scope, minimumListenMs = ::historyThresholdMs) {
            val initial = YouTube.currentPlaybackAuthState()
            val cookie = initial.cookie ?: return@YouTubeListenReporter null
            val sapisid = youtubeLoginCookieValue(cookie) ?: return@YouTubeListenReporter null
            val profile = YouTubeClient.WEB_REMIX
            fun active(): Boolean {
                val current = YouTube.currentPlaybackAuthState()
                return youtubeListenEnabled() && current.cookie == cookie && current.dataSyncId == initial.dataSyncId
            }
            object : YouTubeListenTransport {
                override suspend fun endpoints(videoId: String): YouTubeListenEndpoints? {
                    if (!active()) return null
                    val tracking = YTPlayerUtils.playerResponseForMetadata(videoId, authState = initial)
                        .getOrNull()?.playbackTracking ?: return null
                    return YouTubeListenEndpoints(tracking.videostatsPlaybackUrl?.baseUrl, tracking.videostatsWatchtimeUrl?.baseUrl)
                }

                override suspend fun ping(url: String, parameters: Map<String, String>): Boolean {
                    if (!active()) return false
                    val sent = sendYouTubeListenPing(youtubeListenClient.value, url, parameters, youtubeListenHeaders(
                        cookie, sapisid, profile.clientId, profile.clientVersion, profile.userAgent,
                        initial.visitorData, initial.dataSyncId?.substringBefore("||")?.takeIf { "||" in initial.dataSyncId.orEmpty() && it.isNotBlank() },
                    ))
                    if (sent && parameters["st"] == null) YouTube.notifyHistorySynced()
                    return sent
                }
            }
        }
    }

    private var youtubeListenSamplingJob: Job? = null

    private fun sampleYouTubeListening(playing: Boolean = player.isPlaying) {
        val mediaId = player.currentMediaItem?.mediaId
        youtubeListenReporter.sample(
            sessionKey = currentHistorySessionToken,
            videoId = mediaId?.takeUnless { it.isLocalMediaId() },
            positionMs = player.currentPosition,
            nowMs = android.os.SystemClock.elapsedRealtime(),
            playing = playing && player.volume > 0f,
            eligible = youtubeListenEnabled(),
            speed = player.playbackParameters.speed,
        )
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        super.onMediaItemTransition(mediaItem, reason)
        requestImmediateTogetherBroadcast()
        updatePlayerWakeMode()

        if (::authoritativeStatisticsTracker.isInitialized) {
            authoritativeStatisticsTracker.onMediaTransition()
        }

        if (sleepTimer.pauseWhenSongEnd) {
            pauseFromSleepTimer()
            return
        }

        crossfadeSuppressedMediaId = null

        beginHistorySession(mediaItem?.mediaId, forceNew = true)

        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest &&
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
        ) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canChangeSong) {
                scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val index = player.currentMediaItemIndex.coerceAtLeast(0)
            val isEcho =
                isTogetherApplyingRemote() ||
                    (now < togetherSuppressEchoUntilElapsedMs && togetherLastRemoteAppliedIndex == index)
            if (!isEcho) {
                val trackId = (mediaItem?.metadata ?: player.currentMetadata)?.id?.trim().orEmpty()
                val requestedPosition =
                    if (joined.roomState.permissionsFor(joined.selfParticipantId).canSeek) {
                        player.currentPosition.coerceAtLeast(0L)
                    } else {
                        0L
                    }
                requestTogetherControl(
                    if (trackId.isBlank()) {
                        moe.rukamori.archivetune.together.ControlAction.SeekToIndex(
                            index = index,
                            positionMs = requestedPosition,
                        )
                    } else {
                        moe.rukamori.archivetune.together.ControlAction.SeekToTrack(
                            trackId = trackId,
                            positionMs = requestedPosition,
                        )
                    },
                )
            }
        }

        val timelineEmpty = player.currentTimeline.isEmpty || player.mediaItemCount == 0 || player.currentMediaItem == null
        currentMediaMetadata.value = if (timelineEmpty) null else (mediaItem?.metadata ?: player.currentMetadata)

        widgetUpdater.update()

        scrobbleManager?.onSongStop()

        if (!timelineEmpty &&
            dataStore.get(AutoLoadMoreKey, true) &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
            player.repeatMode == REPEAT_MODE_OFF
        ) {
            // No redundant seeding update check.
        }

        // Auto-load more from queue if available
        if (!suppressAutoPlayback &&
            !timelineEmpty &&
            currentMediaMetadata.value?.isPodcast != true &&
            dataStore.get(AutoLoadMoreKey, true) &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
            player.mediaItemCount - player.currentMediaItemIndex <= 5 &&
            currentQueue.hasNextPage() &&
            player.repeatMode == REPEAT_MODE_OFF
        ) {
            scope.launch(SilentHandler) {
                val mediaItems =
                    currentQueue
                        .nextPage()
                        .filterPlaybackContent(
                            hideExplicit = dataStore.get(HideExplicitKey, false),
                            hideVideo = dataStore.get(HideVideoKey, false),
                        )
                if (player.playbackState != STATE_IDLE) {
                    player.addMediaItems(mediaItems.drop(1))
                } else {
                    requestDiscordSync(
                        reason = "player_idle_after_queue_extension",
                        force = true,
                    )
                }
            }
        }

        if (!suppressAutoPlayback &&
            !timelineEmpty &&
            dataStore.get(AutoLoadMoreKey, true) &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
            player.repeatMode == REPEAT_MODE_OFF &&
            player.mediaItemCount - player.currentMediaItemIndex <= 3 &&
            !currentQueue.hasNextPage()
        ) {
            onInfiniteQueueEnabled()
        }

        if (player.playWhenReady && player.playbackState == Player.STATE_READY && player.currentMetadata?.isPodcast != true) {
            scrobbleManager?.onSongStart(player.currentMetadata, duration = player.duration)
        }

        scope.launch {
            val shouldSave = withContext(Dispatchers.IO) { dataStore.get(PersistentQueueKey, true) }
            if (shouldSave) {
                saveQueueToDisk()
            }
        }
        ensurePresenceManager()
        if (!isCrossfading) {
            scheduleCrossfade()
        }
    }

    private fun isCurrentPlaybackItemLocal(currentMediaMetadata: MediaMetadata): Boolean =
        currentSong.value?.song?.isLocal == true ||
            currentMediaMetadata.id.trim().isLocalMediaId() ||
            player.currentMediaItem
                ?.localConfiguration
                ?.uri
                ?.bypassesPlaybackCache() == true

    override fun onPlaybackStateChanged(
        @Player.State playbackState: Int,
    ) {
        super.onPlaybackStateChanged(playbackState)

        updateHistoryTrackingPlaybackState()
        if (playbackState == Player.STATE_BUFFERING && player.playWhenReady && player.currentPosition <= 500L) {
            startupContentionGate.beginStartup()
        } else if (playbackState == Player.STATE_READY || playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            startupContentionGate.markReady()
        }
        if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
            enqueueCurrentHistorySessionForFinalization()
            if (!isCrossfading || playbackState == Player.STATE_IDLE) {
                cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
            }
            if (playbackState == Player.STATE_ENDED &&
                !suppressAutoPlayback &&
                player.currentMetadata?.isPodcast != true &&
                dataStore.get(AutoLoadMoreKey, true) &&
                player.repeatMode == REPEAT_MODE_OFF &&
                player.currentMediaItem != null
            ) {
                onInfiniteQueueEnabled()
            }
        } else if (playbackState == Player.STATE_READY) {
            updatePlayerWakeMode()
            scheduleCrossfade()
        }

        widgetUpdater.update()
        widgetUpdater.updateProgressTracking()

        scope.launch {
            val shouldSave = withContext(Dispatchers.IO) { dataStore.get(PersistentQueueKey, true) }
            if (shouldSave) {
                saveQueueToDisk()
            }
        }
    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        super.onPlayWhenReadyChanged(playWhenReady, reason)
        secondaryCrossfadePlayer?.let { secondaryPlayer ->
            if (isCrossfading) {
                val isEndOfOutgoingItemPause =
                    !playWhenReady &&
                        crossfadePlaybackRequested &&
                        (
                            crossfadeHandoffParkingPrimary ||
                                (
                                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                                        (localPlayer.pauseAtEndOfMediaItems || crossfadeHandoffInProgress)
                                )
                        )
                if (!isEndOfOutgoingItemPause) {
                    crossfadePlaybackRequested = playWhenReady
                    secondaryPlayer.playWhenReady = crossfadePlaybackRequested
                    if (crossfadePlaybackRequested) {
                        secondaryPlayer.play()
                    } else {
                        secondaryPlayer.pause()
                    }
                } else if (!crossfadeHandoffInProgress) {
                    secondaryPlayer.playWhenReady = crossfadePlaybackRequested
                    if (crossfadePlaybackRequested) {
                        secondaryPlayer.play()
                    }
                }
            }
        }
        if (playWhenReady && !isCrossfading) {
            scheduleCrossfade()
        } else if (!playWhenReady && !isCrossfading) {
            crossfadeTriggerJob?.cancel()
            crossfadeTriggerJob = null
            localPlayer.pauseAtEndOfMediaItems = false
            releaseSecondaryCrossfadePlayer()
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        super.onPlaybackParametersChanged(playbackParameters)
        secondaryCrossfadePlayer?.playbackParameters = playbackParameters
        if (playbackParametersRestored) {
            playbackParametersToPersist.value =
                PlaybackParameterPersistence.sanitize(
                    speed = playbackParameters.speed,
                    pitchSemitones =
                        PlaybackParameterPersistence.pitchMultiplierToSemitones(
                            playbackParameters.pitch,
                        ),
                )
        }
        hyperIslandCoordinator?.onPlaybackStateOrPositionChanged()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        super.onIsPlayingChanged(isPlaying)
        updateWakeLock()
        if (isPlaying) {
            updatePlayerWakeMode()
        }
        requestImmediateTogetherBroadcast()
        hyperIslandCoordinator?.onPlaybackStateOrPositionChanged()
        sampleYouTubeListening(isPlaying)
        youtubeListenSamplingJob?.cancel()
        youtubeListenSamplingJob = if (!isPlaying) null else scope.launch {
            while (true) {
                delay(5_000)
                sampleYouTubeListening()
            }
        }
        secondaryCrossfadePlayer?.let { secondaryPlayer ->
            if (isCrossfading && !crossfadeHandoffInProgress) {
                val isEndOfOutgoingItemPause =
                    !isPlaying &&
                        !player.playWhenReady &&
                        crossfadePlaybackRequested &&
                        localPlayer.pauseAtEndOfMediaItems
                if (isPlaying || isEndOfOutgoingItemPause) {
                    secondaryPlayer.play()
                } else {
                    secondaryPlayer.pause()
                }
            }
        }
        if (isPlaying && !isCrossfading) {
            scheduleCrossfade()
        }
        updateAudiblePlaybackRecovery()

        widgetUpdater.update()
        widgetUpdater.updateProgressTracking()
    }

    private fun updateNextStreamPreload() {
        val configuration = playbackPreloadConfiguration
        if (configuration == null || !configuration.enabled || player.playbackState != Player.STATE_READY) {
            nextStreamPreloader.cancel()
            return
        }

        val nextMediaItemIndex = player.nextMediaItemIndex
        if (nextMediaItemIndex == C.INDEX_UNSET ||
            nextMediaItemIndex == player.currentMediaItemIndex ||
            nextMediaItemIndex !in 0 until player.mediaItemCount
        ) {
            nextStreamPreloader.cancel()
            return
        }

        val nextMediaItem = player.getMediaItemAt(nextMediaItemIndex)
        val nextMediaId =
            (nextMediaItem.localConfiguration?.customCacheKey ?: nextMediaItem.mediaId)
                .trim()
                .takeIf(String::isNotEmpty)
        val currentMediaId =
            player.currentMediaItem
                ?.let { mediaItem -> mediaItem.localConfiguration?.customCacheKey ?: mediaItem.mediaId }
                ?.trim()
                ?.takeIf(String::isNotEmpty)
        val nextUri = nextMediaItem.localConfiguration?.uri
        if (nextMediaId == null ||
            nextMediaId == currentMediaId ||
            nextMediaId.isLocalMediaId() ||
            nextUri == null ||
            nextUri.bypassesDeferredPlaybackResolution()
        ) {
            nextStreamPreloader.cancel()
            return
        }

        nextStreamPreloader.updateTarget(
            request =
                AudioStreamRequest(
                    mediaId = nextMediaId,
                    playlistId = null,
                    quality = configuration.quality,
                    networkMetered = isActiveNetworkMeteredSafe(),
                    purpose = StreamPurpose.PLAYBACK,
                    authState = configuration.authState,
                    pinnedFormatId = null,
                ),
        )
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        updateNextTrackPreResolution()
        if (::beatAnalysis.isInitialized && dataStore.get(moe.rukamori.archivetune.constants.BeatSyncedVisualsEnabledKey, true)) {
            if (player.mediaItemCount <= 0 || player.playbackState == Player.STATE_READY) {
                updateBeatAnalysisQueue()
            }
        }
        sampleAuthoritativeStatistics()
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
        ) {
            updateNextStreamPreload()
        }
        val currentMediaId = player.currentMediaItem?.mediaId
        if (currentMediaId == null && currentHistoryMediaId != null) {
            beginHistorySession(null, forceNew = true)
        } else if (currentHistoryMediaId == null && currentMediaId != null) {
            beginHistorySession(currentMediaId)
        }
        if (player.playerError == null &&
            events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY)
        ) {
            playbackErrorRecoveryJob?.cancel()
            playbackErrorRecoveryJob = null
        }
        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            playbackStreamRecoveryTracker.onMediaItemChanged(currentMediaId)
        }
        if (
            (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_READY) ||
            (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying)
        ) {
            if (player.isPlaying || (player.playbackState == Player.STATE_READY && !player.playWhenReady)) {
                playbackStreamRecoveryTracker.onPlaybackRecovered(currentMediaId)
            }
            ensureAudiblePlaybackVolume("player_event")
        }
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
            )
        ) {
            updateAudiblePlaybackRecovery()
        }
        if (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)) {
            currentMediaMetadata.value = player.currentMetadata
        }
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
            )
        ) {
            updateHistoryTrackingPlaybackState()
        }
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest &&
            events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
        ) {
            if (!joined.roomState.permissionsFor(joined.selfParticipantId).canControlPlayback) {
                scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
            } else {
                val now = android.os.SystemClock.elapsedRealtime()
                val playWhenReady = this.player.playWhenReady
                val isEcho =
                    isTogetherApplyingRemote() ||
                        (
                            now < togetherSuppressEchoUntilElapsedMs &&
                                togetherLastRemoteAppliedPlayWhenReady != null &&
                                togetherLastRemoteAppliedPlayWhenReady == playWhenReady
                        )
                if (!isEcho) {
                    val action =
                        if (playWhenReady) {
                            moe.rukamori.archivetune.together.ControlAction.Play
                        } else {
                            moe.rukamori.archivetune.together.ControlAction.Pause
                        }
                    requestTogetherControl(action)
                }
            }
        }
        if (events.contains(Player.EVENT_DEVICE_VOLUME_CHANGED)) {
            handleDeviceMuteStateChanged()
        }
        if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && isDeviceMutedNow() && this.player.playWhenReady) {
            handleDeviceMuteStateChanged(playbackRequestedWhileMuted = true)
        }
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
            (this.player.playbackState == Player.STATE_IDLE || this.player.playbackState == Player.STATE_ENDED)
        ) {
            wasAutoPausedByDeviceMute = false
            unregisterMuteRecoveryObserver()
            updateAudiblePlaybackRecovery()
        }
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
            isDeviceMutedNow() &&
            this.player.playWhenReady
        ) {
            handleDeviceMuteStateChanged(playbackRequestedWhileMuted = true)
        }
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
            )
        ) {
            if (player.playWhenReady && shouldKeepAudioEffectSessionOpen()) {
                ensureAudioFocusForActivePlayback()
            }
            updateWakeLock()
            scheduleStopIfIdle()
        }

        if (events.containsAny(EVENT_TIMELINE_CHANGED, EVENT_POSITION_DISCONTINUITY)) {
            currentMediaMetadata.value = player.currentMetadata
            requestDiscordSync(
                reason = "timeline_or_position_discontinuity",
                force = true,
            )
            val currentMediaId = player.currentMediaItem?.mediaId
            val currentMetadata = player.currentMetadata
            val currentDuration = player.duration
            val currentPosition = player.currentPosition
            scope.launch {
                try {
                    if (currentMetadata?.isPodcast == true) return@launch
                    val song = if (currentMediaId != null) withContext(Dispatchers.IO) { database.song(currentMediaId).first() } else null
                    val finalSong =
                        resolvePresenceSong(
                            dbSong = song,
                            mediaMetadata = currentMetadata,
                            durationMs = currentDuration,
                        ) ?: return@launch
                    try {
                        val lbEnabled = dataStore.get(ListenBrainzEnabledKey, false)
                        val lbToken = dataStore.get(ListenBrainzTokenKey, "")
                        val historyPaused = dataStore.get(PauseListenHistoryKey, false)
                        if (lbEnabled && !lbToken.isNullOrBlank() && !historyPaused) {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    ListenBrainzManager.submitPlayingNow(
                                        this@MusicService,
                                        lbToken,
                                        finalSong,
                                        currentPosition,
                                    )
                                } catch (ie: Exception) {
                                    Timber.tag("MusicService").v(ie, "ListenBrainz playing_now submit failed on transition")
                                }
                            }
                        }

                        // Last.fm now playing - handled by ScrobbleManager
                    } catch (_: Exception) {
                    }
                } catch (e: Exception) {
                    Timber.tag("MusicService").v(e, "timeline/position follow-up work failed")
                }
            }
        }
        if (events.contains(EVENT_TIMELINE_CHANGED) && !isCrossfading) {
            scheduleCrossfade()
        }

        // Also handle immediate update for play state and media item transition events explicitly
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
            )
        ) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                currentMediaMetadata.value = player.currentMetadata
            }
            requestDiscordSync(
                reason = "is_playing_or_media_item_transition",
                force = true,
            )
            // Capture player state on Main thread
            val currentMediaId = player.currentMediaItem?.mediaId
            val currentMetadata = player.currentMetadata
            val currentPosition = player.currentPosition
            val currentDuration = player.duration
            val isPlaying = player.isPlaying

            scope.launch {
                try {
                    if (currentMetadata?.isPodcast == true) return@launch
                    val song =
                        if (currentMediaId !=
                            null
                        ) {
                            withContext(Dispatchers.IO) { database.song(currentMediaId).first() }
                        } else {
                            null
                        }
                    val finalSong =
                        resolvePresenceSong(
                            dbSong = song,
                            mediaMetadata = currentMetadata,
                            durationMs = currentDuration,
                        ) ?: return@launch
                    try {
                        val lbEnabled = withContext(Dispatchers.IO) { dataStore.get(ListenBrainzEnabledKey, false) }
                        val lbToken = withContext(Dispatchers.IO) { dataStore.get(ListenBrainzTokenKey, "") }
                        val historyPaused = withContext(Dispatchers.IO) { dataStore.get(PauseListenHistoryKey, false) }
                        if (lbEnabled && !lbToken.isNullOrBlank() && !historyPaused) {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    ListenBrainzManager.submitPlayingNow(this@MusicService, lbToken, finalSong, currentPosition)
                                } catch (ie: Exception) {
                                    Timber
                                        .tag(
                                            "MusicService",
                                        ).v(ie, "ListenBrainz playing_now submit failed for isPlaying/mediaTransition")
                                }
                            }
                        }

                        // Last.fm now playing - handled by ScrobbleManager
                    } catch (_: Exception) {
                    }
                } catch (e: Exception) {
                    Timber.tag("MusicService").v(e, "isPlaying/mediaTransition follow-up work failed")
                }
            }
        }

        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED)) {
            // Scrobble: Track play/pause state
            if (player.currentMetadata?.isPodcast != true) {
                scrobbleManager?.onPlayerStateChanged(player.isPlaying, player.currentMetadata, duration = player.duration)
            }
        }

        // Persist queue on play/pause so a force-stop right after pausing still restores the correct position
        if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && player.mediaItemCount > 0) {
            scope.launch(SilentHandler) {
                if (withContext(Dispatchers.IO) { dataStore.get(PersistentQueueKey, true) }) {
                    saveQueueToDisk()
                }
            }
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        super.onPositionDiscontinuity(oldPosition, newPosition, reason)
        val isSeekDiscontinuity =
            reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
        if (isSeekDiscontinuity) {
            requestImmediateTogetherBroadcast()
            youtubeListenReporter.discontinuity()
            if (!crossfadeHandoffInProgress) {
                cancelCrossfade(resetVolume = true, resetPauseAtEnd = true)
            }
            val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
            if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest &&
                !isTogetherApplyingRemote() &&
                oldPosition.mediaItemIndex == newPosition.mediaItemIndex
            ) {
                val permissions = joined.roomState.permissionsFor(joined.selfParticipantId)
                if (!permissions.canSeek) {
                    scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
                } else {
                    requestTogetherControl(
                        moe.rukamori.archivetune.together.ControlAction.SeekTo(
                            positionMs = newPosition.positionMs.coerceAtLeast(0L),
                        ),
                    )
                }
            }
        }
        if (!isCrossfading && !crossfadeHandoffInProgress) {
            scheduleCrossfade()
        }
        hyperIslandCoordinator?.onPlaybackStateOrPositionChanged()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        updateNotification()
        requestImmediateTogetherBroadcast()
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!isTogetherApplyingRemote()) {
                scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
            }
            return
        }
        if (shuffleModeEnabled) {
            applyCurrentFirstShuffleOrder()
        }

        // Save state when shuffle mode changes - must be on Main thread to access player
        scope.launch {
            if (dataStore.get(PersistentQueueKey, true)) {
                saveQueueToDisk()
            }
        }
        if (!isCrossfading) {
            scheduleCrossfade()
        }
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        updateNotification()
        requestImmediateTogetherBroadcast()
        val joined = togetherSessionState.value as? moe.rukamori.archivetune.together.TogetherSessionState.Joined
        if (joined?.role is moe.rukamori.archivetune.together.TogetherRole.Guest) {
            if (!isTogetherApplyingRemote()) {
                scope.launch(SilentHandler) { applyRemoteRoomState(joined.roomState, force = true) }
            }
            return
        }
        scope.launch {
            dataStore.edit { settings ->
                settings[RepeatModeKey] = repeatMode
            }
        }

        // Save state when repeat mode changes - must be on Main thread to access player
        scope.launch {
            if (dataStore.get(PersistentQueueKey, true)) {
                saveQueueToDisk()
            }
        }
        if (!isCrossfading) {
            scheduleCrossfade()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        super.onPlayerError(error)
        val snapshot = capturePlaybackRecoverySnapshot() ?: return
        playbackErrorRecoveryJob?.cancel()
        playbackErrorRecoveryJob = scope.launch {
            handlePlaybackError(error, snapshot)
        }
    }

    private suspend fun handlePlaybackError(
        error: PlaybackException,
        recoverySnapshot: PlaybackRecoverySnapshot,
    ) {
        val currentMediaId = recoverySnapshot.mediaId
        val isLocalMedia = currentMediaId.isLocalMediaId() ||
            player.currentMediaItem?.localConfiguration?.uri?.bypassesPlaybackCache() == true
        val (isFullyDownloadedMedia, hasAnyCachedData) = withContext(Dispatchers.IO) {
            if (isLocalMedia || currentMediaId in cacheBypassMediaIds) {
                false to false
            } else {
                try {
                    downloadCache.isFullyCached(currentMediaId) to
                        (downloadCache.getCachedSpans(currentMediaId).isNotEmpty() ||
                            playerCache.getCachedSpans(currentMediaId).isNotEmpty())
                } catch (failure: IOException) {
                    Timber.tag("MusicService").w(failure, "Failed to inspect playback cache for %s", currentMediaId)
                    false to true
                }
            }
        }
        if (player.currentMediaItem?.mediaId != currentMediaId || player.playerError !== error) return

        if (!isLocalMedia && isCacheCorruptionError(error, hasAnyCachedData)) {
            if (!isNetworkCurrentlyConnected()) {
                waitOnNetworkError()
                return
            }
            if (cacheBypassMediaIds.add(currentMediaId)) {
                Timber.tag("MusicService").w(
                    error,
                    "Retrying %s from the network after a cache or truncated stream failure",
                    currentMediaId,
                )
                resolveAudioStream.invalidate(currentMediaId)
                YTPlayerUtils.invalidateCachedStreamUrls(currentMediaId)
                withContext(Dispatchers.IO) {
                    try {
                        playerCache.removeResource(currentMediaId)
                    } catch (failure: IOException) {
                        Timber.tag("MusicService").w(failure, "Failed to remove damaged streaming cache for %s", currentMediaId)
                    }
                }
                if (player.currentMediaItem?.mediaId != currentMediaId || player.playerError !== error) return
                val retrySnapshot = capturePlaybackRecoverySnapshot() ?: return
                player.stop()
                if (preparePlaybackFromSnapshot(retrySnapshot)) return
            }
            if (dataStore.get(AutoSkipNextOnErrorKey, false)) skipOnError() else stopOnError()
            return
        }

        if (!isLocalMedia && !isFullyDownloadedMedia && !isNetworkCurrentlyConnected()) {
            waitOnNetworkError()
            return
        }

        if (!isLocalMedia &&
            !isFullyDownloadedMedia &&
            error.isTransientNetworkFailure() &&
            retryPlaybackAfterNetworkFailure(currentMediaId, isFullyDownloadedMedia)
        ) {
            return
        }

        val streamHttpFailure = findStreamHttpFailure(error)
        if (streamHttpFailure != null) {
            if (streamHttpFailure.responseCode in RETRYABLE_STREAM_RESPONSE_CODES &&
                retryPlaybackAfterStreamFailure(currentMediaId, isFullyDownloadedMedia, streamHttpFailure)
            ) {
                return
            }
        }

        if (!isLocalMedia && !isFullyDownloadedMedia && YTPlayerUtils.isBotDetectionException(error)) {
            val recoverySnapshot = capturePlaybackRecoverySnapshot()
            resolveAudioStream.invalidate(currentMediaId)
            YTPlayerUtils.invalidateCachedStreamUrls(currentMediaId)
            YTPlayerUtils.clearPlaybackAuthCaches()
            if (playbackStreamRecoveryTracker.registerRetryAttempt(currentMediaId)) {
                Timber.tag("MusicService").i("Retrying playback for %s after bot-detection source error", currentMediaId)
                if (preparePlaybackFromSnapshot(recoverySnapshot)) return
            }
        }

        if (!isLocalMedia && !isFullyDownloadedMedia && YTPlayerUtils.isBadStreamPlayerResponseException(error)) {
            resolveAudioStream.invalidate(currentMediaId)
            YTPlayerUtils.invalidateCachedStreamUrls(currentMediaId)
            if (playbackStreamRecoveryTracker.registerRetryAttempt(currentMediaId)) {
                withContext(Dispatchers.IO) {
                    try {
                        YTPlayerUtils.recoverFromBadStreamPlayerResponse(currentMediaId)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        Timber.tag("MusicService").w(
                            failure,
                            "Failed to refresh stream session for %s after all stream clients failed",
                            currentMediaId,
                        )
                        reportException(failure)
                    }
                }
                if (player.currentMediaItem?.mediaId != currentMediaId || player.playerError !== error) return
                Timber.tag("MusicService").i(
                    "Retrying playback for %s after refreshing stream session",
                    currentMediaId,
                )
                if (preparePlaybackFromSnapshot(capturePlaybackRecoverySnapshot())) return
            }
        }

        if (!isLocalMedia && !isFullyDownloadedMedia && isRetryableRemoteParserFailure(error)) {
            val recoverySnapshot = capturePlaybackRecoverySnapshot()
            resolveAudioStream.invalidate(currentMediaId)
            YTPlayerUtils.invalidateCachedStreamUrls(currentMediaId)
            if (playbackStreamRecoveryTracker.registerRetryAttempt(currentMediaId)) {
                Timber.tag("MusicService").i(
                    "Retrying playback for %s after parser source error %d",
                    currentMediaId,
                    error.errorCode,
                )
                if (preparePlaybackFromSnapshot(recoverySnapshot)) return
            }
        }

        if (dataStore.get(AutoSkipNextOnErrorKey, false)) {
            skipOnError()
        } else {
            stopOnError()
        }
    }

    private suspend fun trimPlayerCacheToBytes(limitBytes: Long) {
        if (limitBytes <= 0L) return

        withContext(Dispatchers.IO) {
            val cacheDir = StorageLocationRepository.cacheDirectory(this@MusicService, StorageFolderKind.SONG_CACHE)
            val currentSpace = runCatching { playerCache.cacheSpace }.getOrNull() ?: 0L
            var totalBytes = if (currentSpace > 0L) currentSpace else cacheDir.directorySizeBytes()
            if (totalBytes <= limitBytes) return@withContext

            data class Candidate(
                val key: String,
                val lastTouchTimestamp: Long,
                val sizeBytes: Long,
            )

            val candidates =
                runCatching {
                    playerCache.keys
                        .mapNotNull { key ->
                            runCatching {
                                val spans = playerCache.getCachedSpans(key)
                                if (spans.isEmpty()) return@runCatching null
                                val oldestTouch = spans.minOf { it.lastTouchTimestamp }
                                val sizeBytes = spans.sumOf { it.length }
                                Candidate(key = key, lastTouchTimestamp = oldestTouch, sizeBytes = sizeBytes)
                            }.getOrNull()
                        }.sortedBy { it.lastTouchTimestamp }
                }.getOrNull().orEmpty()

            for (candidate in candidates) {
                if (totalBytes <= limitBytes) break
                val removedSize = candidate.sizeBytes.coerceAtLeast(0L)
                runCatching { playerCache.removeResource(candidate.key) }
                totalBytes -= removedSize
            }
        }
    }

    private fun updateNextTrackPreResolution() {
        val candidate = nextTrackPreResolutionCandidate()
        val decision =
            nextTrackPreResolutionPolicy.update(
                candidate = candidate,
                isPlaying = ::player.isInitialized && player.isPlaying,
            )
        if (decision.candidateChanged) {
            nextTrackPreResolutionJob?.cancel()
            nextTrackPreResolutionJob = null
        }

        val attempt = decision.attempt ?: return
        nextTrackPreResolutionJob =
            ioScope.launch {
                runCatching {
                    resolvePlaybackDataSpec(
                        dataSpec =
                            DataSpec
                                .Builder()
                                .setUri(attempt.candidate.nextUri.toUri())
                                .setKey(attempt.candidate.nextMediaId)
                                .build(),
                        allowCacheShortCircuit = false,
                        cacheAllowed = { nextTrackPreResolutionPolicy.isCurrent(attempt) },
                        speculative = true,
                    )
                }.onFailure { error ->
                    if (error !is CancellationException) {
                        Timber.tag(TAG).d(error, "Next-track URL pre-resolution failed for %s", attempt.candidate.nextMediaId)
                    }
                }
            }
    }

    private fun nextTrackPreResolutionCandidate(): NextTrackPreResolutionCandidate? {
        if (!::player.isInitialized || player.playbackState != Player.STATE_READY || preferredStreamClient != PlayerStreamClient.WEB_REMIX || isLowDataModeActive()) return null
        if (player.mediaItemCount <= 1 || player.currentTimeline.isEmpty) return null
        val currentIndex = player.currentMediaItemIndex
        val nextIndex = player.nextMediaItemIndex
        if (currentIndex !in 0 until player.mediaItemCount || nextIndex !in 0 until player.mediaItemCount) return null
        if (nextIndex == currentIndex) return null

        val currentItem = player.getMediaItemAt(currentIndex)
        val nextItem = player.getMediaItemAt(nextIndex)
        val nextUri = nextItem.localConfiguration?.uri ?: return null
        if (nextUri.bypassesDeferredPlaybackResolution()) return null
        return NextTrackPreResolutionCandidate(
            currentIndex = currentIndex,
            currentMediaId = currentItem.mediaId,
            nextIndex = nextIndex,
            nextMediaId = nextItem.mediaId,
            nextUri = nextUri.toString(),
        )
    }

    private fun createDataSourceFactory() =
        cachedPlaybackDataSourceFactory(
            upstream = resolvingPlaybackUpstream(
                context = this,
                httpFactory = OkHttpDataSource.Factory(mediaOkHttpClient),
                chunkLength = CHUNK_LENGTH,
                redirectCache = mediaRedirectCache,
            ) { request, mediaId ->
                resolveDeferredPlaybackDataSpec(request, mediaId, allowCacheShortCircuit = true)
            },
            playerCache = playerCache,
            downloadCache = downloadCache,
            bypassCache = { it in cacheBypassMediaIds },
            cacheWritesEnabled = { true },
            onCacheableRequest = { mediaId ->
                database.getFormatByIdBlocking(mediaId)?.let { format ->
                    format.toCastMimeType()?.let { castMimeTypeCache.put(mediaId, it) }
                    audioNormalizationFactorCache[mediaId] =
                        calculateAudioNormalizationFactor(format, normalizeAudio = true)
                }
                scope.launch(Dispatchers.IO) { recoverSong(mediaId) }
            },
        )

    private fun String?.toCastMimeType(): String? {
        val normalized = this?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val baseType = normalized.substringBefore(';').trim()
        return normalized.takeIf {
            baseType.contains('/') && !baseType.endsWith("/*")
        }
    }

    private fun FormatEntity.toCastMimeType(): String? {
        val normalizedMimeType = mimeType.toCastMimeType() ?: return null
        val normalizedCodecs = codecs.trim()
        return if (normalizedCodecs.isEmpty() || normalizedMimeType.contains("codecs=", ignoreCase = true)) {
            normalizedMimeType
        } else {
            "$normalizedMimeType; codecs=\"$normalizedCodecs\""
        }
    }

    private fun resolveMediaItemForCast(mediaItem: MediaItem): MediaItem {
        val localConfiguration = mediaItem.localConfiguration ?: return mediaItem
        val uri = localConfiguration.uri
        if (uri.bypassesDeferredPlaybackResolution()) return mediaItem
        val mediaId = localConfiguration.customCacheKey ?: mediaItem.mediaId
        val lowDataModeActive = isLowDataModeActive()
        val resolved =
            resolveAudioStream.peek(
                AudioStreamRequest(
                    mediaId = mediaId,
                    quality = if (lowDataModeActive) AudioQuality.LOW else audioQuality,
                    networkMetered = lowDataModeActive,
                    purpose = StreamPurpose.PLAYBACK,
                    authState = YouTube.currentPlaybackAuthState(),
                ),
            ) ?: return mediaItem
        val resolvedMimeType =
            localConfiguration.mimeType.toCastMimeType()
                ?: castMimeTypeCache.get(mediaId)
        return mediaItem
            .buildUpon()
            .setUri(resolved.url)
            .apply { resolvedMimeType?.let(::setMimeType) }
            .build()
    }

    private fun notifyExtractorAuthenticationRequired() {
        _extractorAuthenticationEvents.tryEmit(Unit)
    }

    private fun resolvePlaybackDataSpec(
        dataSpec: DataSpec,
        allowCacheShortCircuit: Boolean,
        cacheAllowed: () -> Boolean = { true },
        speculative: Boolean = false,
    ): DataSpec {
        if (dataSpec.uri.bypassesDeferredPlaybackResolution()) {
            return dataSpec
        }
        val mediaId = dataSpec.key ?: return dataSpec
        return resolveDeferredPlaybackDataSpec(dataSpec, mediaId, allowCacheShortCircuit, cacheAllowed, speculative)
    }

    private fun resolveDeferredPlaybackDataSpec(
        dataSpec: DataSpec,
        mediaId: String,
        allowCacheShortCircuit: Boolean,
        cacheAllowed: () -> Boolean = { true },
        speculative: Boolean = false,
    ): DataSpec {
        val storedFormat = database.getFormatByIdBlocking(mediaId)
        storedFormat?.let { format ->
            format.toCastMimeType()?.let { castMimeTypeCache.put(mediaId, it) }
            audioNormalizationFactorCache[mediaId] = calculateAudioNormalizationFactor(format, normalizeAudio = true)
        }
        val cachedMetadata =
            if (mediaId !in cacheBypassMediaIds && playerCache.getCachedSpans(mediaId).isNotEmpty()) {
                playerCache.getContentMetadata(mediaId)
            } else {
                null
            }
        val pinnedFormatId = cachedMetadata?.let { metadata ->
            metadata.get(PLAYBACK_FORMAT_ID_METADATA_KEY, -1L).toInt().takeIf { it > 0 }
                ?: storedFormat?.itag?.takeIf { it > 0 }
        }
        val knownContentLength =
            storedFormat?.contentLength?.takeIf { it > 0L }
                ?: runCatching { ContentMetadata.getContentLength(playerCache.getContentMetadata(mediaId)) }
                    .getOrNull()
                    ?.takeIf { it > 0L }
                ?: runCatching { ContentMetadata.getContentLength(downloadCache.getContentMetadata(mediaId)) }
                    .getOrNull()
                    ?.takeIf { it > 0L }
        if (allowCacheShortCircuit && knownContentLength != null) {
            val requestedLength =
                if (dataSpec.length > 0L) dataSpec.length
                else (knownContentLength - dataSpec.position).takeIf { it > 0L } ?: 0L
            if (requestedLength > 0L &&
                (playerCache.isCached(mediaId, dataSpec.position, requestedLength) ||
                    downloadCache.isCached(mediaId, dataSpec.position, requestedLength))
            ) {
                scope.launch(Dispatchers.IO) { recoverSong(mediaId) }
                return dataSpec
            }
        }

        val lowDataModeActive = isLowDataModeActive()
        if (!speculative) {
            startupContentionGate.beginStartup()
        }
        var resolvedRequestHeaders: Map<String, String> = emptyMap()
        val playbackData =
            runCatching {
                resolveAudioStream
                    .resolveBlocking(
                        AudioStreamRequest(
                            mediaId = mediaId,
                            quality = if (lowDataModeActive) AudioQuality.LOW else audioQuality,
                            networkMetered = lowDataModeActive,
                            purpose = StreamPurpose.PLAYBACK,
                            authState = YouTube.currentPlaybackAuthState(),
                            pinnedFormatId = pinnedFormatId,
                        ),
                    ).also { resolved ->
                        resolvedRequestHeaders = resolved.requestHeaders
                    }.toPlaybackData(mediaId)
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                when {
                    throwable is YTPlayerUtils.InvalidPlaybackLoginContextException -> {
                        if (!speculative) {
                            promptLoginRecovery(mediaId, throwable.targetUrl)
                        }
                        throw IOException(
                            getString(R.string.playback_requires_youtube_music_login_refresh),
                            throwable,
                        )
                    }

                    throwable is YTPlayerUtils.LoginRequiredForPlaybackException -> {
                        throw IOException(
                            getString(R.string.playback_requires_youtube_music_confirmation),
                            throwable,
                        )
                    }

                    throwable is YTPlayerUtils.BotDetectionPlaybackException -> {
                        throw IOException(
                            getString(R.string.error_no_stream),
                            throwable,
                        )
                    }

                    throwable is YTPlayerUtils.BadStreamPlayerResponseException -> {
                        throw DataSourceException(
                            getString(R.string.error_no_stream),
                            throwable,
                            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        )
                    }

                    throwable is PlaybackException -> {
                        throw DataSourceException(
                            throwable.message,
                            throwable,
                            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        )
                    }

                    throwable.isNetworkConnectionFailure() -> {
                        throw DataSourceException(
                            getString(R.string.playback_error_no_internet),
                            throwable,
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        )
                    }

                    throwable.isRequestTimeout() -> {
                        throw DataSourceException(
                            getString(R.string.error_timeout),
                            throwable,
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                        )
                    }

                    throwable is IOException -> throw throwable

                    else -> {
                        throw DataSourceException(
                            getString(R.string.playback_error_unknown),
                            throwable,
                            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        )
                    }
                }
            }

        val nonNullPlayback =
            requireNotNull(playbackData) {
                getString(R.string.playback_error_unknown)
            }
        if (cacheAllowed()) {
        }
        val format = nonNullPlayback.format
        format.mimeType.toCastMimeType()?.let { castMimeTypeCache.put(mediaId, it) }
        val loudnessDb = nonNullPlayback.audioConfig?.loudnessDb ?: storedFormat?.loudnessDb
        val perceptualLoudnessDb =
            nonNullPlayback.audioConfig?.perceptualLoudnessDb ?: storedFormat?.perceptualLoudnessDb
        val resolvedContentLength =
            format.contentLength?.takeIf { it > 0L } ?: 0L
        val resolvedCodecs =
            format.mimeType
                .substringAfter("codecs=", "")
                .removeSurrounding("\"")
                .substringBefore("\"")
                .ifBlank { storedFormat?.codecs.orEmpty() }
        val cachedContentLength = cachedMetadata?.let(ContentMetadata::getContentLength)
        if (cachedMetadata != null &&
            ((pinnedFormatId != null && format.itag != pinnedFormatId) ||
                (cachedContentLength != null && cachedContentLength > 0L &&
                    resolvedContentLength > 0L && cachedContentLength != resolvedContentLength))
        ) {
            throw Cache.CacheException("Cached audio does not match the resolved stream")
        }
        if (mediaId !in cacheBypassMediaIds) {
            val mutations = ContentMetadataMutations()
                .set(PLAYBACK_FORMAT_ID_METADATA_KEY, format.itag.toLong())
            if (resolvedContentLength > 0L) {
                ContentMetadataMutations.setContentLength(mutations, resolvedContentLength)
            }
            playerCache.applyContentMetadataMutations(mediaId, mutations)
        }

        Timber
            .tag(
                "AudioNormalization",
            ).d("Storing format for $mediaId with loudnessDb: $loudnessDb, perceptualLoudnessDb: $perceptualLoudnessDb")
        if (loudnessDb == null && perceptualLoudnessDb == null) {
            Timber.tag("AudioNormalization").w("No loudness data available from YouTube for video: $mediaId")
        }

        val formatEntity =
            FormatEntity(
                id = mediaId,
                itag = format.itag.takeIf { it > 0 } ?: storedFormat?.itag ?: -1,
                mimeType = format.mimeType.split(";")[0],
                codecs = resolvedCodecs,
                bitrate = format.bitrate.takeIf { it > 0 } ?: storedFormat?.bitrate ?: 0,
                sampleRate = format.audioSampleRate ?: storedFormat?.sampleRate,
                contentLength = resolvedContentLength,
                loudnessDb = loudnessDb,
                perceptualLoudnessDb = perceptualLoudnessDb,
                playbackUrl =
                    nonNullPlayback.playbackTracking?.videostatsPlaybackUrl?.baseUrl
                        ?: storedFormat?.playbackUrl,
            )
        val resolvedNormalizationFactor = calculateAudioNormalizationFactor(formatEntity, normalizeAudio = true)
        audioNormalizationFactorCache[mediaId] = resolvedNormalizationFactor
        scope.launch {
            if (currentMediaMetadata.value?.id == mediaId &&
                dataStore.get(AudioNormalizationKey, true)
            ) {
                normalizeFactor.value = resolvedNormalizationFactor
            }
        }

        ioScope.launch {
            database.query {
                upsert(
                    formatEntity,
                )
            }
            recoverSong(mediaId, nonNullPlayback)
        }

        val streamUrl = nonNullPlayback.streamUrl

        val trackingExpiryMs = System.currentTimeMillis() + (nonNullPlayback.streamExpiresInSeconds * 1000L)

        if (!lowDataModeActive && cacheAllowed()) {
            playbackUrlCache[mediaId] =
                AuthScopedCacheValue(
                    url = streamUrl,
                    expiresAtMs = trackingExpiryMs,
                    authFingerprint = nonNullPlayback.authFingerprint,
                )
        }

        val resolvedDataSpec =
            dataSpec
                .buildUpon()
                .setUri(streamUrl.toUri())
                .setHttpRequestHeaders(dataSpec.httpRequestHeaders + resolvedRequestHeaders)
                .build()
        if (resolvedContentLength > 0L && dataSpec.position == resolvedContentLength) {
            return resolvedDataSpec.buildUpon().setLength(C.LENGTH_UNSET.toLong()).build()
        }
        val remainingLength = (resolvedContentLength - dataSpec.position).takeIf { it > 0L }
        val length = remainingLength?.let { remaining ->
            if (dataSpec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(dataSpec.length, remaining)
        }
        return length?.let { resolvedDataSpec.subrange(0L, it) } ?: resolvedDataSpec
    }

    private fun deviceSupportsMimeType(mimeType: String): Boolean =
        runCatching {
            val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
            codecList.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            }
        }.getOrDefault(false)

    private fun createMediaSourceFactory() =
        DefaultMediaSourceFactory(
            createDataSourceFactory(),
            DefaultExtractorsFactory(),
        )

    private fun updateAudioOffload(enabled: Boolean) {
        val effectiveEnabled =
            enabled &&
                !crossfadeEnabled &&
                !(::stemPlayback.isInitialized && stemPlayback.rendererActive)
        runCatching {
            val builder = localPlayer.trackSelectionParameters.buildUpon()
            val audioOffloadPrefsClass = Class.forName("androidx.media3.common.AudioOffloadPreferences")
            val audioOffloadPrefsBuilderClass = Class.forName("androidx.media3.common.AudioOffloadPreferences\$Builder")

            val modeFieldName = if (effectiveEnabled) "AUDIO_OFFLOAD_MODE_ENABLED" else "AUDIO_OFFLOAD_MODE_DISABLED"
            val mode = audioOffloadPrefsClass.getField(modeFieldName).getInt(null)

            val prefsBuilder = audioOffloadPrefsBuilderClass.getDeclaredConstructor().newInstance()
            audioOffloadPrefsBuilderClass.getMethod("setAudioOffloadMode", Int::class.javaPrimitiveType).invoke(prefsBuilder, mode)
            val prefs = audioOffloadPrefsBuilderClass.getMethod("build").invoke(prefsBuilder)

            val setMethod =
                builder.javaClass.methods.firstOrNull { method ->
                    method.name == "setAudioOffloadPreferences" && method.parameterTypes.size == 1
                }
            if (setMethod != null) {
                setMethod.invoke(builder, prefs)
                localPlayer.trackSelectionParameters = builder.build()
            }
        }
        localPlayer.setOffloadEnabled(effectiveEnabled)
    }

    private fun updateWakeLock() {
        val wl = wakeLock ?: return
        val shouldHold = wakelockEnabled && player.isPlaying
        if (shouldHold && !wl.isHeld) {
            wl.acquire()
        } else if (!shouldHold && wl.isHeld) {
            wl.release()
        }
    }

    private fun createPrimaryLoadControl(): DefaultLoadControl =
        createLowLatencyPlaybackLoadControl(
            minBufferMs = PRIMARY_MIN_BUFFER_MS,
            maxBufferMs = PRIMARY_MAX_BUFFER_MS,
            bufferForPlaybackMs = PRIMARY_BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = PRIMARY_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )

    private fun createCrossfadeLoadControl(): DefaultLoadControl =
        createCrossfadePlaybackLoadControl(
            minBufferMs = CROSSFADE_MIN_BUFFER_MS,
            maxBufferMs = CROSSFADE_MAX_BUFFER_MS,
            bufferForPlaybackMs = CROSSFADE_MIN_BUFFER_BEFORE_START_MS.toInt(),
            bufferForPlaybackAfterRebufferMs = CROSSFADE_MIN_BUFFER_BEFORE_START_MS.toInt(),
        )

    private val spatializerRuntime: AndroidSpatializerRuntime by lazy {
        AndroidSpatializerRuntime(applicationContext)
    }

    private fun createRenderersFactory() =
        object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ) = DefaultAudioSink
                .Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        arrayOf(NeuralSpatializerAudioProcessor(spatializerRuntime)),
                        SilenceSkippingAudioProcessor(
                            1_500_000L,
                            0.35f,
                            500_000L,
                            10,
                            150.toShort(),
                        ),
                        SonicAudioProcessor(),
                    ),
                ).build()
        }

    override fun onPlaybackStatsReady(
        eventTime: AnalyticsListener.EventTime,
        playbackStats: PlaybackStats,
    ) {
        val mediaItem = eventTime.timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem
        val mediaId = mediaItem.mediaId
        val thresholdMs = historyThresholdMs()
        val pendingSession = popPendingHistoryFinalization(mediaId)
        val alreadyPersistedForSession = pendingSession?.eventId != null
        val reachedHistoryThreshold =
            playbackStats.totalPlayTimeMs >= thresholdMs &&
                !dataStore.get(PauseListenHistoryKey, false)
        val shouldPersistHistory = alreadyPersistedForSession || reachedHistoryThreshold
        val fallbackMetadata = mediaItem.metadata

        if (shouldPersistHistory) {
            ioScope.launch {
                val pendingResult =
                    pendingSession?.let { session ->
                        historyRecordingJobs[session.sessionToken]
                            ?.let { deferred ->
                                runCatching { deferred.await() }
                                    .onFailure(::reportException)
                                    .getOrNull()
                            }?.let { result ->
                                session.copy(
                                    eventId = result.eventId ?: session.eventId,
                                )
                            }
                            ?: session
                    }

                val eventId =
                    pendingResult?.eventId ?: insertPlaybackHistoryEvent(
                        mediaId = mediaId,
                        playTimeMs = playbackStats.totalPlayTimeMs,
                        mediaMetadata = fallbackMetadata,
                    )

                if (eventId != null) {
                    runCatching {
                        database.updateEventPlayTime(eventId, playbackStats.totalPlayTimeMs)
                    }.onFailure(::reportException)
                }

                try {
                    database.withTransaction {
                        incrementTotalPlayTime(mediaId, playbackStats.totalPlayTimeMs)
                    }
                } catch (_: SQLException) {
                } catch (throwable: Throwable) {
                    reportException(throwable)
                }

            }

            if (fallbackMetadata?.isPodcast != true) {
                ioScope.launch {
                    try {
                        val song =
                            database.song(mediaId).first()
                                ?: return@launch
                        if (song.song.isPodcast) return@launch

                        val lbEnabled = dataStore.get(ListenBrainzEnabledKey, false)
                        val lbToken = dataStore.get(ListenBrainzTokenKey, "")
                        val historyPaused = dataStore.get(PauseListenHistoryKey, false)
                        if (lbEnabled && !lbToken.isNullOrBlank() && !historyPaused) {
                            val endMs = System.currentTimeMillis()
                            val startMs = endMs - playbackStats.totalPlayTimeMs
                            try {
                                ListenBrainzManager.submitFinished(this@MusicService, lbToken, song, startMs, endMs)
                            } catch (ie: Exception) {
                                Timber.tag("MusicService").v(ie, "ListenBrainz finished submit failed")
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun currentPresenceSong(): Song? =
        resolvePresenceSong(
            dbSong = currentSong.value,
            mediaMetadata = player.currentMetadata,
            durationMs = player.duration,
        )

    private fun resolvePresenceSong(
        dbSong: Song?,
        mediaMetadata: MediaMetadata?,
        durationMs: Long,
    ): Song? {
        if (mediaMetadata?.isPodcast == true || dbSong?.song?.isPodcast == true) return null
        val metadataSong = mediaMetadata?.let { createTransientSongFromMedia(it) }
        val song =
            when {
                dbSong == null -> metadataSong
                metadataSong == null -> dbSong
                else -> dbSong.withPresenceMetadata(metadataSong)
            }

        return song.withResolvedPresenceDuration(durationMs)
    }

    private fun Song.withPresenceMetadata(metadataSong: Song): Song {
        val resolvedArtists =
            metadataSong.artists
                .takeIf { metadataArtists ->
                    metadataArtists.any { it.hasRemotePresenceId() }
                }?.map { metadataArtist ->
                    val persistedArtist =
                        artists.firstOrNull { artist ->
                            artist.id == metadataArtist.id || artist.channelId == metadataArtist.id
                        }
                    metadataArtist.copy(
                        thumbnailUrl = metadataArtist.thumbnailUrl ?: persistedArtist?.thumbnailUrl,
                        channelId = metadataArtist.channelId ?: persistedArtist?.channelId,
                    )
                } ?: artists

        return copy(
            song =
                song.copy(
                    thumbnailUrl = song.thumbnailUrl ?: metadataSong.song.thumbnailUrl,
                    albumId = song.albumId ?: metadataSong.song.albumId,
                    albumName = song.albumName ?: metadataSong.song.albumName,
                ),
            artists = resolvedArtists,
            album = album ?: metadataSong.album,
        )
    }

    private fun Song?.withResolvedPresenceDuration(durationMs: Long): Song? {
        val song = this ?: return null
        if (song.song.duration > 0 || durationMs <= 0) return song
        val durationSeconds =
            (durationMs / 1000L)
                .coerceAtLeast(1L)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        return song.copy(song = song.song.copy(duration = durationSeconds))
    }

    private fun ArtistEntity.hasRemotePresenceId(): Boolean = channelId.isRemotePresenceId() || id.isRemotePresenceId()

    private fun String?.isRemotePresenceId(): Boolean {
        val id = this?.trim()?.takeIf { it.isNotBlank() } ?: return false
        return !id.isLocalMediaId() &&
            !id.startsWith("LOCAL_ARTIST_") &&
            !id.startsWith("LA") &&
            !id.contains("privately_owned_artist", ignoreCase = true)
    }

    // Create a transient Song object from current Player MediaMetadata when the DB doesn't have it.
    private fun createTransientSongFromMedia(media: MediaMetadata): Song {
        val songEntity =
            SongEntity(
                id = media.id,
                title = media.title,
                duration = media.duration,
                thumbnailUrl = media.thumbnailUrl,
                albumId = media.album?.id,
                albumName = media.album?.title,
                explicit = media.explicit,
                isMusicVideo = media.isMusicVideo,
                isPodcast = media.isPodcast,
                isLocal = media.id.isLocalMediaId(),
            )

        val artists =
            media.artists.map { artist ->
                ArtistEntity(
                    id = artist.id ?: "LA_unknown_${artist.name}",
                    name = artist.name,
                    thumbnailUrl = artist.thumbnailUrl,
                    isLocal = artist.id == null || artist.id.isLocalMediaId(),
                )
            }

        val album =
            media.album?.let { alb ->
                AlbumEntity(
                    id = alb.id,
                    playlistId = null,
                    title = alb.title,
                    year = null,
                    thumbnailUrl = media.thumbnailUrl,
                    themeColor = null,
                    songCount = 1,
                    duration = media.duration,
                    isLocal = media.id.isLocalMediaId(),
                )
            }

        return Song(
            song = songEntity,
            artists = artists,
            album = album,
            format = null,
        )
    }

    private inline fun <reified T> readPersistentObject(fileName: String): T? {
        val persistentFile = filesDir.resolve(fileName)
        if (!persistentFile.exists() || !persistentFile.isFile) return null

        return synchronized(persistentStateLock) {
            runCatching {
                persistentFile.inputStream().use { fis ->
                    ObjectInputStream(fis).use { input ->
                        val payload = input.readObject()
                        check(payload is T) { "Unexpected persistent payload type for $fileName" }
                        payload
                    }
                }
            }.onFailure {
                Timber.tag(TAG).w(it, "Failed to read persistent file: $fileName")
            }.getOrNull()
        }
    }

    private fun clearPersistedQueueFiles() {
        persistenceCoordinator.invalidateSaves()
        synchronized(persistentStateLock) {
            listOf(
                PERSISTENT_QUEUE_FILE,
                PERSISTENT_PLAYER_STATE_FILE,
                PERSISTENT_AUTOMIX_FILE,
            ).forEach { fileName ->
                val persistentFile = filesDir.resolve(fileName)
                val tempFile = filesDir.resolve("$fileName.tmp")
                runCatching {
                    if (persistentFile.exists() && !persistentFile.delete()) {
                        Timber.tag(TAG).w("Failed to delete persistent file: $fileName")
                    }
                    if (tempFile.exists() && !tempFile.delete()) {
                        Timber.tag(TAG).w("Failed to delete temporary persistent file: $fileName")
                    }
                }.onFailure {
                    Timber.tag(TAG).w(it, "Failed to clear persistent file: $fileName")
                }
            }
        }
    }

    private fun writePersistentObject(
        fileName: String,
        payload: Serializable,
    ) {
        val persistentFile = filesDir.resolve(fileName)
        val tempFile = filesDir.resolve("$fileName.tmp")

        synchronized(persistentStateLock) {
            runCatching {
                FileOutputStream(tempFile).use { fos ->
                    ObjectOutputStream(fos).use { output ->
                        output.writeObject(payload)
                        output.flush()
                    }
                }

                if (!tempFile.renameTo(persistentFile)) {
                    if (persistentFile.exists() && !persistentFile.delete()) {
                        error("Could not replace $fileName")
                    }
                    if (!tempFile.renameTo(persistentFile)) {
                        error("Could not atomically move $fileName")
                    }
                }
            }.onFailure {
                runCatching { tempFile.delete() }
                reportException(it)
            }
        }
    }

    private fun MediaItem.toPersistableMetadata(): moe.rukamori.archivetune.models.MediaMetadata? {
        val tagged = metadata
        if (tagged != null) return tagged

        val id =
            mediaId
                .trim()
                .ifBlank {
                    localConfiguration
                        ?.uri
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                }.takeIf { it.isNotBlank() } ?: return null

        val title =
            mediaMetadata.title
                ?.toString()
                ?.trim()
                .takeIf { !it.isNullOrBlank() }
                ?: id

        val artistText =
            mediaMetadata.artist
                ?.toString()
                ?.trim()
                .takeIf { !it.isNullOrBlank() }
                ?: mediaMetadata.subtitle
                    ?.toString()
                    ?.trim()
                    .takeIf { !it.isNullOrBlank() }

        val artists =
            artistText
                ?.split(",")
                ?.mapNotNull { it.trim().takeIf(String::isNotBlank) }
                ?.map { name ->
                    moe.rukamori.archivetune.models.MediaMetadata
                        .Artist(id = null, name = name)
                }.orEmpty()

        val thumbnailUrl = mediaMetadata.artworkUri?.toString()
        val albumTitle =
            mediaMetadata.albumTitle
                ?.toString()
                ?.trim()
                .takeIf { !it.isNullOrBlank() }
        val album =
            albumTitle?.let { titleValue ->
                moe.rukamori.archivetune.models.MediaMetadata
                    .Album(id = titleValue, title = titleValue)
            }

        return moe.rukamori.archivetune.models.MediaMetadata(
            id = id,
            title = title,
            artists = artists,
            duration = -1,
            thumbnailUrl = thumbnailUrl,
            album = album,
            explicit = false,
            liked = false,
            likedDate = null,
            inLibrary = null,
        )
    }

    private suspend fun saveQueueToDisk() {
        val saveGeneration = persistenceCoordinator.saveToken()
        val snapshot =
            withContext(Dispatchers.Main.immediate) {
                if (!persistenceCoordinator.canSave(saveGeneration)) {
                    return@withContext null
                }

                val mediaItemsSnapshot = player.mediaItems.mapNotNull { it.toPersistableMetadata() }
                if (mediaItemsSnapshot.isEmpty()) return@withContext null

                val currentMediaItemIndex = player.currentMediaItemIndex
                val currentPosition = player.currentPosition
                val playWhenReady = player.playWhenReady
                val repeatMode = player.repeatMode
                val shuffleModeEnabled = player.shuffleModeEnabled
                val volume = playerVolume.value
                val playbackState = player.playbackState
                val fingerprint =
                    computeQueuePersistenceFingerprint(
                        queueTitle = queueTitle,
                        items = mediaItemsSnapshot,
                        currentMediaItemIndex = currentMediaItemIndex,
                        currentPositionMs = currentPosition,
                        playWhenReady = playWhenReady,
                        repeatMode = repeatMode,
                        shuffleModeEnabled = shuffleModeEnabled,
                        volume = volume,
                        playbackState = playbackState,
                    )
                if (fingerprint == lastSavedQueueFingerprint) {
                    return@withContext null
                }
                val persistQueue =
                    currentQueue.toPersistQueue(
                        title = queueTitle,
                        items = mediaItemsSnapshot,
                        mediaItemIndex = currentMediaItemIndex,
                        position = currentPosition,
                    )
                val persistPlayerState =
                    PersistPlayerState(
                        playWhenReady = playWhenReady,
                        repeatMode = repeatMode,
                        shuffleModeEnabled = shuffleModeEnabled,
                        volume = volume,
                        currentPosition = currentPosition,
                        currentMediaItemIndex = currentMediaItemIndex,
                        playbackState = playbackState,
                    )

                Triple(persistQueue, persistPlayerState, fingerprint)
            } ?: return

        withContext(Dispatchers.IO) {
            if (!persistenceCoordinator.isSaveTokenCurrent(saveGeneration)) return@withContext
            writePersistentObject(PERSISTENT_QUEUE_FILE, snapshot.first)
            if (!persistenceCoordinator.isSaveTokenCurrent(saveGeneration)) return@withContext
            writePersistentObject(PERSISTENT_PLAYER_STATE_FILE, snapshot.second)
            lastSavedQueueFingerprint = snapshot.third
        }
    }

    override fun onDestroy() {
        binder.release()
        equalizerPlaybackController.detach(this)
        if (::authoritativeStatisticsTracker.isInitialized) {
            runCatching { authoritativeStatisticsTracker.flush() }
        }
        if (::stemPlayback.isInitialized) {
            runCatching { stemPlayback.close() }
        }
        if (::beatAnalysis.isInitialized) {
            runCatching { beatAnalysis.close() }
        }
        uiLifecycleObserver?.let { observer ->
            runCatching { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) }
        }
        uiLifecycleObserver = null
        if (beatAnalysisScreenReceiverRegistered) {
            beatAnalysisScreenReceiverRegistered = false
            runCatching { unregisterReceiver(beatAnalysisScreenReceiver) }
        }
        if (::widgetUpdater.isInitialized) {
            runCatching { widgetUpdater.release() }
        }
        runCatching { hyperIslandCoordinator?.close() }
        hyperIslandCoordinator = null
        sponsorBlockPlaybackController.detach()
        discordServiceStopping = true
        requestDiscordSync(
            reason = "service_destroy",
            force = true,
        )
        super.onDestroy()
        playbackErrorRecoveryJob?.cancel()
        effectiveVolumeRampJob?.cancel()
        effectiveVolumeRampJob = null
        nextTrackPreResolutionPolicy.invalidate()
        nextTrackPreResolutionJob?.cancel()
        nextTrackPreResolutionJob = null
        cancelCrossfade(resetVolume = false, resetPauseAtEnd = true)
        audioRouteRecoveryJob?.cancel()
        if (audioDeviceCallbackRegistered) {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
            audioDeviceCallbackRegistered = false
        }
        mediaRouter2CallbackRegistration?.close()
        mediaRouter2CallbackRegistration = null
        unregisterBluetoothReceiver()
        unregisterMuteRecoveryObserver()
        try {
            scope.launch { stopTogetherInternal() }
        } catch (_: Exception) {
        }
        try {
            connectivityObserver.unregister()
        } catch (_: Exception) {
        }
        abandonAudioFocus()
        try {
            releaseAudioEffects()
        } catch (_: Exception) {
        }
        try {
            if (dataStore.get(PersistentQueueKey, true) && player.mediaItemCount > 0) {
                runBlocking {
                    saveQueueToDisk()
                }
            }
        } catch (_: Exception) {
        }
        mediaLibrarySessionCallback.release()
        if (streamingExtractionManagerDelegate.isInitialized()) {
            runCatching { streamingExtractionManager.close() }
        }
        try {
            mediaSession.release()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            localPlayer.removeListener(audioEffectPlayerListener)
            player.removeListener(this)
            player.removeListener(sleepTimer)
            player.release()
        } catch (_: Exception) {
        }
        nextStreamPreloader.cancel()
        scopeJob.cancel()
        if (youtubeListenClient.isInitialized()) youtubeListenClient.value.close()
    }

    override fun onBind(intent: Intent?): android.os.IBinder? {
        hasBoundClients = true
        cancelIdleStop()
        val result = super.onBind(intent) ?: binder
        if (player.mediaItemCount > 0 && player.currentMediaItem != null) {
            currentMediaMetadata.value = player.currentMetadata
            scope.launch {
                delay(50)
                updateNotification()
            }
        }
        return result
    }

    override fun onUnbind(intent: Intent?): Boolean {
        hasBoundClients = false
        scheduleStopIfIdle()
        return super.onUnbind(intent)
    }

    override fun onRebind(intent: Intent?) {
        hasBoundClients = true
        cancelIdleStop()
        super.onRebind(intent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)

        val stopMusicOnTaskClearEnabled = dataStore.get(StopMusicOnTaskClearKey, false)

        try {
            if (shouldStopServiceOnTaskRemoved(stopMusicOnTaskClearEnabled)) {
                discordServiceStopping = true
                requestDiscordSync(
                    reason = "task_removed_stop_music_on_task_clear",
                    force = true,
                )
                runCatching { stopAndClearPlayback(clearPersistentState = true) }
                stopForegroundAndSelf()
                return
            }

            if (dataStore.get(PersistentQueueKey, true) && player.mediaItemCount > 0) {
                runBlocking { saveQueueToDisk() }
            }
        } catch (_: Exception) {
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = mediaSession

    private fun handleMediaNotificationDismissed(intent: Intent) {
        val originalDeleteIntent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    EXTRA_MEDIA_NOTIFICATION_DELETE_INTENT,
                    PendingIntent::class.java,
                )
            } else {
                intent.getParcelableExtra(EXTRA_MEDIA_NOTIFICATION_DELETE_INTENT)
            }

        val isForeground = isAppInForeground()
        if (!player.isPlaying && !isForeground) {
            pausedPresenceGate = PausedPresenceGate.HiddenByNotificationDismiss
            requestDiscordSync(
                reason = "notification_dismissed_while_paused_background",
                force = true,
            )
        } else if (!player.isPlaying) {
            Timber.tag(DISCORD_SYNC_TAG).d(
                "notification dismissed while paused but app is foreground; keeping paused RPC visible",
            )
        }

        runCatching {
            originalDeleteIntent?.send()
        }.onFailure {
            Timber.tag(DISCORD_SYNC_TAG).w(it, "failed to forward original notification delete intent")
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_MEDIA_NOTIFICATION_DISMISSED) {
            handleMediaNotificationDismissed(intent)
            return START_NOT_STICKY
        }

        ensureStartedAsForeground()
        when (intent?.action) {
            "moe.rukamori.archivetune.WIDGET_PLAY_PAUSE" -> {
                if (player.isPlaying) player.pause() else player.play()
            }

            "moe.rukamori.archivetune.WIDGET_SKIP_NEXT" -> {
                if (player.hasNextMediaItem()) {
                    player.seekToNext()
                    player.prepare()
                    player.play()
                }
            }

            "moe.rukamori.archivetune.WIDGET_SKIP_PREV" -> {
                if (player.hasPreviousMediaItem()) {
                    player.seekToPrevious()
                    player.prepare()
                    player.play()
                }
            }

            ACTION_HYPER_ISLAND_TOGGLE_LIKE -> {
                toggleLike()
            }

            ACTION_HYPER_ISLAND_SLEEP_ADD_5M -> {
                sleepTimer.extendMinutes(5)
            }

            ACTION_HYPER_ISLAND_SLEEP_END_TRACK -> {
                sleepTimer.startEndOfTrack()
            }

            ACTION_HYPER_ISLAND_SLEEP_CANCEL -> {
                sleepTimer.clear()
            }

            ACTION_HYPER_ISLAND_LEAVE_PARTY -> {
                leaveTogether()
            }
        }
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        val shouldShowNotification =
            shouldShowPlaybackNotification(
                startInForegroundRequired = startInForegroundRequired,
                hasResumablePlayback = hasResumablePlaybackNotification(),
            )
        if (!shouldShowNotification) return

        ensureStartedAsForeground()
        runCatching { super.onUpdateNotification(session, true) }
            .onFailure { reportException(it) }
    }

    // ── Widget Support ────────────────────────────────────────────────────────────

    fun updateWidget() {
        widgetUpdater.update()
        widgetUpdater.updateProgressTracking()
    }

    internal fun refreshMediaNotificationForHyperIsland() {
        if (::mediaSession.isInitialized) {
            onUpdateNotification(mediaSession, false)
        }
    }

    class MusicBinder internal constructor(service: MusicService) : Binder() {
        @Volatile
        private var serviceReference: MusicService? = service

        val service: MusicService
            get() = checkNotNull(serviceReference) { "MusicService has been destroyed" }

        internal fun release() {
            serviceReference = null
        }
    }

    companion object {
        internal fun shouldRetireYouTubeMediaClient(
            failedUrl: String,
            cachedFailedUrl: AuthScopedCacheValue?,
            cachedExtractorFailedUrl: AuthScopedCacheValue?,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            if (cachedExtractorFailedUrl != null) return false
            if (YTPlayerUtils.isExpiredOrNearExpiredStreamUrl(failedUrl, nowMs)) return false
            return cachedFailedUrl?.hasUsableLifetime(
                nowMs = nowMs,
                minimumRemainingMs = YTPlayerUtils.STREAM_URL_EXPIRY_SAFETY_MS,
            ) != false
        }

        internal fun shouldStopServiceOnTaskRemoved(stopMusicOnTaskClearEnabled: Boolean): Boolean = stopMusicOnTaskClearEnabled
        internal fun shouldShowPlaybackNotification(
            startInForegroundRequired: Boolean,
            hasResumablePlayback: Boolean,
        ): Boolean = startInForegroundRequired || hasResumablePlayback

        const val ROOT = "root"
        const val HOME = "home"
        const val LIBRARY = "library"
        const val HOME_QUICK_PICKS = "home_quick_picks"
        const val HOME_FORGOTTEN_FAVORITES = "home_forgotten_favorites"
        const val HOME_KEEP_LISTENING = "home_keep_listening"
        const val HOME_SUGGESTED_SONGS = "home_suggested_songs"
        const val HOME_MIXES_AND_RADIOS = "home_mixes_and_radios"
        const val QUICK_PICKS = "quick_picks"
        const val RECENT = "recent"
        const val LIKED = "liked"
        const val DOWNLOADED = "downloaded"
        const val SONG = "song"
        const val ARTIST = "artist"
        const val ALBUM = "album"
        const val PLAYLIST = "playlist"
        const val ONLINE_PLAYLIST = "online_playlist"

        private const val TAG = "MusicService"
        private const val AUDIO_EFFECT_INITIALIZATION_MAX_ATTEMPTS = 4
        private const val AUDIO_EFFECT_INITIALIZATION_RETRY_DELAY_MS = 250L
        private const val INFINITE_QUEUE_MAX_BOOTSTRAP_PAGES = 3
        private const val DISCORD_SYNC_TAG = "DiscordSync"
        private const val DISCORD_HOLD_TIMEOUT_MS = 7_000L
        const val CHANNEL_ID = "music_channel_01"
        const val ACTION_MEDIA_NOTIFICATION_DISMISSED =
            "moe.rukamori.archivetune.action.MEDIA_NOTIFICATION_DISMISSED"
        const val ACTION_HYPER_ISLAND_TOGGLE_LIKE =
            "moe.rukamori.archivetune.action.HYPER_ISLAND_TOGGLE_LIKE"
        const val ACTION_HYPER_ISLAND_SLEEP_ADD_5M =
            "moe.rukamori.archivetune.action.HYPER_ISLAND_SLEEP_ADD_5M"
        const val ACTION_HYPER_ISLAND_SLEEP_END_TRACK =
            "moe.rukamori.archivetune.action.HYPER_ISLAND_SLEEP_END_TRACK"
        const val ACTION_HYPER_ISLAND_SLEEP_CANCEL =
            "moe.rukamori.archivetune.action.HYPER_ISLAND_SLEEP_CANCEL"
        const val ACTION_HYPER_ISLAND_LEAVE_PARTY =
            "moe.rukamori.archivetune.action.HYPER_ISLAND_LEAVE_PARTY"
        const val EXTRA_MEDIA_NOTIFICATION_DELETE_INTENT =
            "moe.rukamori.archivetune.extra.MEDIA_NOTIFICATION_DELETE_INTENT"
        const val NOTIFICATION_ID = 888
        private const val TOGETHER_NOTIFICATION_CHANNEL_ID = "together_room_events"
        private const val TOGETHER_PARTICIPANT_NOTIFICATION_ID = 891
        private const val TOGETHER_INACTIVITY_NOTIFICATION_ID = 892
        private const val TOGETHER_HOST_INACTIVITY_TIMEOUT_MS = 10 * 60 * 1000L
        const val ERROR_CODE_NO_STREAM = 1000001
        private const val PLAYBACK_FORMAT_ID_METADATA_KEY = "archivetune_playback_format_id"
        const val CHUNK_LENGTH = 8 * 1024 * 1024L
        val RETRYABLE_STREAM_RESPONSE_CODES = setOf(403, 404, 410, 416)
        const val PERSISTENT_QUEUE_FILE = "persistent_queue.data"
        const val PERSISTENT_AUTOMIX_FILE = "persistent_automix.data"
        const val PERSISTENT_PLAYER_STATE_FILE = "persistent_player_state.data"
        const val MAX_CONSECUTIVE_ERR = 5
        const val AUDIO_ROUTE_CHANGE_DEBOUNCE_MS = 350L
        const val AUDIO_EFFECT_ROUTE_REBIND_DELAY_MS = 200L
        const val AUDIO_ROUTE_RECOVERY_MIN_INTERVAL_MS = 1_500L
        const val AUDIO_ROUTE_RECOVERY_RESUME_DELAY_MS = 150L
        const val DEVICE_MUTE_PLAYBACK_NOTICE_INTERVAL_MS = 1_200L
        const val MIN_AUDIO_FOCUS_VOLUME_FACTOR = 0.2f
        const val MIN_AUDIO_NORMALIZATION_FACTOR = 0.25f
        const val MAX_AUDIO_NORMALIZATION_FACTOR = 1.414f
        const val EFFECTIVE_VOLUME_RAMP_FRAME_MS = 16L
        const val EFFECTIVE_VOLUME_RAMP_UP_MS = 350L
        const val EFFECTIVE_VOLUME_RAMP_DOWN_MS = 180L
        const val EFFECTIVE_VOLUME_RAMP_MIN_DELTA = 0.015f
        const val MIN_CROSSFADE_DURATION_MS = 500L
        const val CROSSFADE_END_GUARD_MS = 150L
        const val CROSSFADE_PREPARE_AHEAD_MS = 30_000L
        const val CROSSFADE_READY_TIMEOUT_MS = 5_000L
        const val CROSSFADE_HANDOFF_READY_TIMEOUT_MS = 5_000L
        const val CROSSFADE_HANDOFF_BUFFER_MS = 5_000L
        const val CROSSFADE_HANDOFF_SEEK_GUARD_MS = 750L
        const val CROSSFADE_HANDOFF_MAX_DRIFT_MS = 30L
        const val CROSSFADE_HANDOFF_DURATION_MS = 36L
        const val CROSSFADE_HANDOFF_FRAME_MS = 4L
        const val CROSSFADE_HANDOFF_POLL_MS = 4L
        const val CROSSFADE_HANDOFF_INITIAL_RENDEZVOUS_LEAD_MS = 350L
        const val CROSSFADE_HANDOFF_RETRY_RENDEZVOUS_LEAD_MS = 220L
        const val CROSSFADE_HANDOFF_AUDIO_START_LEAD_MS = 30L
        const val CROSSFADE_MIN_BUFFER_BEFORE_START_MS = 5_000L
        const val CROSSFADE_MAX_BUFFER_BEFORE_START_MS = 12_500L
        const val PRIMARY_MIN_BUFFER_MS = 20_000
        const val PRIMARY_MAX_BUFFER_MS = 60_000
        const val PRIMARY_BUFFER_FOR_PLAYBACK_MS = 500
        const val PRIMARY_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
        const val CROSSFADE_MIN_BUFFER_MS = 15_000
        const val CROSSFADE_MAX_BUFFER_MS = 45_000
        const val CROSSFADE_FRAME_MS = 32L
        const val MIN_AUDIBLE_EFFECTIVE_VOLUME = 0.01f
        const val STUCK_MUTED_VOLUME_EPSILON = 0.001f
        const val AUDIBLE_PLAYBACK_VOLUME_CHECK_MS = 2_000L
        const val AUDIBLE_PLAYBACK_MAX_CHECKS = 3
        const val PAUSED_DETACH_GRACE_MS = 30_000L
    }
}
