package moe.rukamori.archivetune.shared

import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.playback.ios.AvFoundationPlaybackEngine
import moe.rukamori.archivetune.sdk.lifecycle.SdkLifecycle
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLCache
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSUUID
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIViewController
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import kotlin.native.terminateWithUnhandledException

/** One application-scoped service graph backed by ArchiveTune SDK (`sdk-lifecycle`, `ios-playback`, etc.). */
@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
private object IosServices {
    // One shared Darwin session/pool across catalog, lyrics, social, news, and Coil artwork.
    internal val sharedHttpClient = HttpClient(Darwin) {
        expectSuccess = false
        engine {
            configureSession {
                URLCache = NSURLCache(
                    memoryCapacity = 16UL * 1024UL * 1024UL,
                    diskCapacity = 64UL * 1024UL * 1024UL,
                    diskPath = "ktor_http_cache",
                )
                HTTPMaximumConnectionsPerHost = 6L
                waitsForConnectivity = true
                timeoutIntervalForRequest = 30.0
            }
        }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 30_000
        }
    }

    private val listenClient = sharedHttpClient.config {
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 10_000 }
    }

    private val mutableIsAppInBackground = MutableStateFlow(false)
    val isAppInBackground: StateFlow<Boolean> = mutableIsAppInBackground.asStateFlow()

    init {
        setUnhandledExceptionHook { failure ->
            val detail = failure.stackTraceToString().replace(Regex("https?://\\S+"), "[redacted URL]")
            // Use %s (not %@): Kotlin/Native bridges varargs String to C char*, not NSString*.
            NSLog("%s", "ArchiveTune uncaught Kotlin exception: $detail")
            terminateWithUnhandledException(failure)
        }
        ArtworkThemeLoader.configureHttpClient(sharedHttpClient)
        // App.kt configures the same Coil transition for all Android artwork; align disk cache
        // path with IosPlatformBridge.computeStorageUsage() / clearImageCache().
        SingletonImageLoader.setSafe { context ->
            val cachesBase = (NSFileManager.defaultManager
                .URLsForDirectory(NSCachesDirectory, NSUserDomainMask)
                .firstOrNull() as? NSURL)?.path ?: "/tmp"
            val diskCacheDir = "$cachesBase/coil3_disk_cache"
            NSFileManager.defaultManager.createDirectoryAtPath(
                diskCacheDir,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
            ImageLoader.Builder(context)
                .crossfade(true)
                .memoryCache {
                    MemoryCache.Builder()
                        .maxSizePercent(context, 0.20)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(diskCacheDir.toPath())
                        .maxSizeBytes(128L * 1024L * 1024L)
                        .build()
                }
                .components {
                    add(KtorNetworkFetcherFactory(httpClient = { sharedHttpClient }))
                }
                .build()
        }
    }

    private val lifecycle = SdkLifecycle(Dispatchers.Main.immediate)
    private val scope = lifecycle.scope()
    private val catalog = InnerTubeCatalog(
        httpClient = sharedHttpClient,
        preferHls = true,
        listenClient = listenClient,
        ownsHttpClient = false,
    )
    private val engine = AvFoundationPlaybackEngine()
    private val library = MusicLibrary(IosMusicStore(), scope)
    private val lyricsCache = PersistentLyricsCache(IosMusicStore(fileName = "lyrics-cache.json"))
    private val lyrics = LyricsController(AndroidLyricsRepository(sharedHttpClient), scope, diskCache = lyricsCache)
    private val platformBridge = IosPlatformBridge()
    private val social = MusicSocialController(
        http = sharedHttpClient,
        scope = scope,
        login = ::iosDiscordLogin,
        nonce = { NSUUID().UUIDString + NSUUID().UUIDString },
        sessionStore = IosSocialSessionStore(),
    )
    private val news = MusicNewsController(sharedHttpClient, scope)
    val controller = lifecycle.register(
        MusicController(
            catalog = catalog,
            engine = engine,
            scope = scope,
            lyricsController = lyrics,
            libraryController = library,
            onShareTrack = ::shareIosTrack,
            social = social,
            news = news,
            platformBridge = platformBridge,
            spatialHttpClient = sharedHttpClient,
        ),
    )

    private val foregroundObserver = NSNotificationCenter.defaultCenter.addObserverForName(
        UIApplicationWillEnterForegroundNotification, `object` = null, queue = NSOperationQueue.mainQueue,
    ) {
        mutableIsAppInBackground.value = false
        platformBridge.onAppForegroundChanged(inBackground = false)
    }.also { observer ->
        lifecycle.onClosing("remove-foreground-observer") {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
        }
    }

    // Flush before suspension; the finite background task lets a pending atomic write finish.
    private val backgroundObserver = NSNotificationCenter.defaultCenter.addObserverForName(
        UIApplicationDidEnterBackgroundNotification, `object` = null, queue = NSOperationQueue.mainQueue,
    ) {
        mutableIsAppInBackground.value = true
        platformBridge.onAppForegroundChanged(inBackground = true)
        val app = UIApplication.sharedApplication
        var token = UIBackgroundTaskInvalid
        token = app.beginBackgroundTaskWithName("Save ArchiveTune library") {
            if (token != UIBackgroundTaskInvalid) app.endBackgroundTask(token)
            token = UIBackgroundTaskInvalid
        }
        scope.launch {
            try {
                controller.flushPendingStatistics()
                library.flush()
                lyricsCache.flush()
            } catch (_: Exception) {
                // MusicLibrary publishes the persistence error and keeps the revision dirty.
            } finally {
                if (token != UIBackgroundTaskInvalid) app.endBackgroundTask(token)
                token = UIBackgroundTaskInvalid
            }
        }
    }.also { observer ->
        lifecycle.onClosing("remove-background-observer") {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
        }
    }
}

/** Exported as MainViewControllerKt.MainViewController() in ArchiveTuneShared.framework. */
fun MainViewController(): UIViewController = ComposeUIViewController {
    ArchiveTuneApp(IosServices.controller, isAppInBackground = IosServices.isAppInBackground)
}
