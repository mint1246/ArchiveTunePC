/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package moe.rukamori.archivetune.shared

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cValue
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import platform.AVFoundation.AVMetadataCommonKeyArtist
import platform.AVFoundation.AVMetadataCommonKeyTitle
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.commonKey
import platform.AVFoundation.commonMetadata
import platform.AVFoundation.stringValue
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.downloadTaskWithRequest
import platform.Foundation.setValue
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal class IosPlatformBridge : MusicPlatformBridge {
    override val canShare: Boolean = true
    override val canDownload: Boolean = true
    override val canImportLocalFiles: Boolean = true
    override val canSignInYouTube: Boolean = true
    override val canBackupRestore: Boolean = true
    private var retainedDelegate: NSObject? = null
    private var keepScreenAwakeRequested: Boolean = false
    private var appInBackground: Boolean = false

    private fun appSupportSubdir(name: String): String {
        val fm = NSFileManager.defaultManager
        val base = (fm.URLsForDirectory(NSApplicationSupportDirectory, NSUserDomainMask)
            .firstOrNull() as? NSURL)?.path ?: "/tmp"
        val dir = "$base/ArchiveTune/$name"
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        return dir
    }

    private fun cachesSubdir(name: String): String {
        val fm = NSFileManager.defaultManager
        val base = (fm.URLsForDirectory(NSCachesDirectory, NSUserDomainMask)
            .firstOrNull() as? NSURL)?.path ?: "/tmp"
        val dir = "$base/$name"
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        return dir
    }

    private fun topPresenter(): UIViewController? {
        val sceneRoot = UIApplication.sharedApplication.connectedScenes
            .mapNotNull { it as? UIWindowScene }
            .sortedByDescending { it.activationState == UISceneActivationStateForegroundActive }
            .firstNotNullOfOrNull { scene ->
                val windows = scene.windows.mapNotNull { it as? UIWindow }
                (windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull())?.rootViewController
            }
        val root = sceneRoot ?: UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        var presenter: UIViewController = root
        while (presenter.presentedViewController != null) {
            presenter = presenter.presentedViewController!!
        }
        return presenter
    }

    override fun shareText(text: String) {
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topPresenter() ?: return@dispatch_async
            val sheet = UIActivityViewController(activityItems = listOf(text), applicationActivities = null)
            sheet.popoverPresentationController?.sourceView = presenter.view
            presenter.presentViewController(sheet, animated = true, completion = null)
        }
    }

    override fun copyToClipboard(text: String) {
        dispatch_async(dispatch_get_main_queue()) {
            UIPasteboard.generalPasteboard.string = text
        }
    }

    override fun openUrl(url: String) {
        val parsed = NSURL(string = url) ?: return
        dispatch_async(dispatch_get_main_queue()) {
            UIApplication.sharedApplication.openURL(parsed)
        }
    }

    override fun setKeepScreenAwake(enabled: Boolean) {
        dispatch_async(dispatch_get_main_queue()) {
            keepScreenAwakeRequested = enabled
            UIApplication.sharedApplication.idleTimerDisabled = enabled && !appInBackground
        }
    }

    fun onAppForegroundChanged(inBackground: Boolean) {
        dispatch_async(dispatch_get_main_queue()) {
            appInBackground = inBackground
            UIApplication.sharedApplication.idleTimerDisabled = keepScreenAwakeRequested && !inBackground
        }
    }

    override suspend fun downloadAudio(
        trackId: String,
        source: ResolvedAudio,
        onProgress: (Float) -> Unit,
    ): Result<Pair<String, Long>> = withContext(Dispatchers.Default) {
        if (source.mimeType.contains("mpegurl", ignoreCase = true) ||
            source.url.contains(".m3u8", ignoreCase = true)
        ) {
            return@withContext Result.failure(
                IllegalStateException("HLS streams cannot be saved directly for offline playback."),
            )
        }
        val url = NSURL(string = source.url)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid download URL"))
        val safeId = trackId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(64).ifBlank { "track" }
        val ext = when {
            source.mimeType.contains("mpeg", true) || source.mimeType.contains("mp3", true) -> "mp3"
            source.mimeType.contains("wav", true) -> "wav"
            source.mimeType.contains("flac", true) -> "flac"
            else -> "m4a"
        }
        val targetPath = "${appSupportSubdir("downloads")}/$safeId.$ext"
        val request = NSMutableURLRequest(uRL = url).apply {
            source.headers.forEach { (k, v) -> setValue(v, forHTTPHeaderField = k) }
        }
        onProgress(0.15f)
        val movedSize = suspendCancellableCoroutine<Result<Long>> { cont ->
            val task = NSURLSession.sharedSession.downloadTaskWithRequest(
                request = request,
                completionHandler = { tempUrl, _, error ->
                    if (!cont.isActive) return@downloadTaskWithRequest
                    val tempPath = tempUrl?.path
                    if (error != null || tempPath.isNullOrBlank()) {
                        cont.resume(Result.failure(IllegalStateException("Download failed")))
                        return@downloadTaskWithRequest
                    }
                    val fm = NSFileManager.defaultManager
                    fm.removeItemAtPath(targetPath, error = null)
                    val moved = fm.moveItemAtPath(tempPath, toPath = targetPath, error = null)
                    if (!moved) {
                        cont.resume(Result.failure(IllegalStateException("Could not save downloaded file")))
                        return@downloadTaskWithRequest
                    }
                    val attrs = fm.attributesOfItemAtPath(targetPath, error = null)
                    val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
                    if (size <= 0L) {
                        fm.removeItemAtPath(targetPath, error = null)
                        cont.resume(Result.failure(IllegalStateException("Downloaded file was empty")))
                    } else {
                        cont.resume(Result.success(size))
                    }
                },
            )
            cont.invokeOnCancellation { task.cancel() }
            task.resume()
        }
        val sizeBytes = movedSize.getOrElse { return@withContext Result.failure(it) }
        onProgress(1f)
        val fileUrl = NSURL.fileURLWithPath(targetPath).absoluteString ?: "file://$targetPath"
        Result.success(fileUrl to sizeBytes)
    }

    override fun deleteLocalFile(fileUrl: String) {
        val path = NSURL(string = fileUrl)?.path ?: return
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    override fun fileExists(fileUrl: String): Boolean {
        val path = NSURL(string = fileUrl)?.path ?: return false
        return NSFileManager.defaultManager.fileExistsAtPath(path)
    }

    override suspend fun importLocalAudioFiles(): List<MusicTrack> = suspendCancellableCoroutine { cont ->
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topPresenter()
            if (presenter == null) {
                if (cont.isActive) cont.resume(emptyList())
                return@dispatch_async
            }
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeAudio), asCopy = true)
            picker.allowsMultipleSelection = true
            val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
                override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                    val localDir = appSupportSubdir("local")
                    val fm = NSFileManager.defaultManager
                    val imported = didPickDocumentsAtURLs.mapNotNull { item ->
                        val srcUrl = item as? NSURL ?: return@mapNotNull null
                        val srcPath = srcUrl.path ?: return@mapNotNull null
                        val fileName = srcUrl.lastPathComponent ?: "audio.m4a"
                        val title = fileName.substringBeforeLast('.').ifBlank { fileName }
                        val id = "local-" + NSUUID().UUIDString.take(12).lowercase()
                        val ext = fileName.substringAfterLast('.', "m4a").lowercase()
                        val dstPath = "$localDir/$id.$ext"
                        fm.removeItemAtPath(dstPath, error = null)
                        val copied = fm.copyItemAtPath(srcPath, toPath = dstPath, error = null)
                        if (!copied) return@mapNotNull null
                        val dstUrl = NSURL.fileURLWithPath(dstPath)
                        val fileUrl = dstUrl.absoluteString ?: "file://$dstPath"
                        val asset = AVURLAsset(uRL = dstUrl, options = null)
                        val durationSec = CMTimeGetSeconds(asset.duration)
                        val durationMs = if (durationSec.isFinite() && durationSec > 0.0) (durationSec * 1000.0).toLong() else null
                        val common = asset.commonMetadata.mapNotNull { it as? AVMetadataItem }
                        val tagTitle = common.firstOrNull { it.commonKey == AVMetadataCommonKeyTitle }?.stringValue?.trim()?.takeIf(String::isNotEmpty)
                        val tagArtist = common.firstOrNull { it.commonKey == AVMetadataCommonKeyArtist }?.stringValue?.trim()?.takeIf(String::isNotEmpty)
                        MusicTrack(
                            id = id,
                            title = tagTitle ?: title,
                            artist = tagArtist ?: "Local File",
                            durationMs = durationMs,
                            localFilePath = fileUrl,
                        )
                    }
                    retainedDelegate = null
                    if (cont.isActive) cont.resume(imported)
                }

                override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                    retainedDelegate = null
                    if (cont.isActive) cont.resume(emptyList())
                }
            }
            retainedDelegate = delegate
            picker.delegate = delegate
            cont.invokeOnCancellation {
                retainedDelegate = null
                picker.dismissViewControllerAnimated(true, null)
            }
            presenter.presentViewController(picker, animated = true, completion = null)
        }
    }

    override suspend fun importBackupJson(): String? = suspendCancellableCoroutine { cont ->
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topPresenter()
            if (presenter == null) {
                if (cont.isActive) cont.resume(null)
                return@dispatch_async
            }
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeJSON), asCopy = true)
            picker.allowsMultipleSelection = false
            val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
                override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                    val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
                    val path = url?.path
                    val text = path?.let { NSString.stringWithContentsOfFile(it, NSUTF8StringEncoding, null) }
                    retainedDelegate = null
                    if (cont.isActive) cont.resume(text)
                }

                override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                    retainedDelegate = null
                    if (cont.isActive) cont.resume(null)
                }
            }
            retainedDelegate = delegate
            picker.delegate = delegate
            cont.invokeOnCancellation {
                retainedDelegate = null
                picker.dismissViewControllerAnimated(true, null)
            }
            presenter.presentViewController(picker, animated = true, completion = null)
        }
    }

    override suspend fun signInYouTube(): Result<MusicYouTubeAuth> = suspendCancellableCoroutine { cont ->
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topPresenter()
            if (presenter == null) {
                if (cont.isActive) cont.resume(Result.failure(IllegalStateException("Sign-in window unavailable")))
                return@dispatch_async
            }
            val controller = UIViewController()
            val config = WKWebViewConfiguration().apply {
                websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
            }
            val webView = WKWebView(frame = cValue<CGRect>(), configuration = config)
            var finished = false
            val delegate = object : NSObject(), WKNavigationDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
                override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                    if (!finished && cont.isActive) {
                        finished = true
                        retainedDelegate = null
                        cont.resume(Result.failure(IllegalStateException("Sign-in cancelled")))
                    }
                }

                override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
                    if (finished) return
                    val currentUrl = webView.URL?.absoluteString.orEmpty()
                    if (!currentUrl.startsWith("https://music.youtube.com")) return
                    webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { rawCookies ->
                        if (finished) return@getAllCookies
                        val ytCookies = rawCookies.orEmpty().mapNotNull { it as? NSHTTPCookie }.filter { cookie ->
                            val domain = cookie.domain.lowercase()
                            domain.endsWith("youtube.com") || domain.endsWith("google.com")
                        }
                        val byName = ytCookies.associate { it.name to it.value }
                        val sapisid = byName["SAPISID"] ?: byName["__Secure-3PAPISID"]
                        if (!sapisid.isNullOrBlank() && (byName.containsKey("SID") || byName.containsKey("__Secure-3PSID"))) {
                            finished = true
                            retainedDelegate = null
                            val cookieHeader = byName.entries.joinToString("; ") { "${it.key}=${it.value}" }
                            val auth = MusicYouTubeAuth(cookie = cookieHeader, sapisid = sapisid)
                            controller.dismissViewControllerAnimated(true, null)
                            if (cont.isActive) cont.resume(Result.success(auth))
                        }
                    }
                }
            }
            retainedDelegate = delegate
            webView.navigationDelegate = delegate
            controller.view = webView
            controller.modalPresentationStyle = UIModalPresentationPageSheet
            controller.presentationController?.delegate = delegate
            presenter.presentViewController(controller, animated = true, completion = null)
            val loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"
            NSURL(string = loginUrl)?.let { webView.loadRequest(NSURLRequest.requestWithURL(it)) }
            cont.invokeOnCancellation {
                retainedDelegate = null
                controller.dismissViewControllerAnimated(true, null)
            }
        }
    }

    override fun loadYouTubeAuth(): MusicYouTubeAuth? {
        val raw = IosKeychain.read(YT_AUTH_KEY) ?: return null
        return try {
            val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return null
            val cookie = (obj["cookie"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: return null
            val sapisid = (obj["sapisid"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: return null
            val account = (obj["account"] as? JsonObject)?.let { acc ->
                val name = (acc["name"] as? JsonPrimitive)?.contentOrNull ?: return@let null
                MusicYouTubeAccount(
                    name = name,
                    email = (acc["email"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    handle = (acc["handle"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    avatarUrl = (acc["avatarUrl"] as? JsonPrimitive)?.contentOrNull,
                )
            }
            MusicYouTubeAuth(cookie = cookie, sapisid = sapisid, account = account)
        } catch (_: Exception) {
            null
        }
    }

    override fun saveYouTubeAuth(auth: MusicYouTubeAuth?) {
        if (auth == null) {
            IosKeychain.delete(YT_AUTH_KEY)
            return
        }
        val payload = buildJsonObject {
            put("cookie", auth.cookie)
            put("sapisid", auth.sapisid)
            auth.account?.let { acc ->
                put("account", buildJsonObject {
                    put("name", acc.name)
                    put("email", acc.email)
                    put("handle", acc.handle)
                    acc.avatarUrl?.let { put("avatarUrl", it) }
                })
            }
        }.toString()
        IosKeychain.write(YT_AUTH_KEY, payload)
    }

    override fun computeStorageUsage(): MusicStorageUsage = MusicStorageUsage(
        downloadsBytes = directorySizeBytes(appSupportSubdir("downloads")),
        songCacheBytes = directorySizeBytes(cachesSubdir("audio_cache")),
        imageCacheBytes = directorySizeBytes(cachesSubdir("coil3_disk_cache")),
    )

    @OptIn(ExperimentalCoilApi::class)
    override fun clearImageCache() {
        val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
        clearDirectory(cachesSubdir("coil3_disk_cache"))
    }

    override fun clearAudioCache() {
        clearDirectory(cachesSubdir("audio_cache"))
    }

    override suspend fun postWrappedStory(
        card: WrappedStoryCardPayload,
        preferInstagram: Boolean,
    ): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val artwork = card.artworkUrl?.let { urlStr ->
                val url = NSURL(string = urlStr) ?: return@let null
                val data = NSData.dataWithContentsOfURL(url) ?: return@let null
                UIImage.imageWithData(data)
            }
            val image = renderWrappedStoryUiImage(card, artwork)
            val pngData = UIImagePNGRepresentation(image)
                ?: error("Could not encode Wrapped Story image")

            suspendCancellableCoroutine<String> { cont ->
                dispatch_async(dispatch_get_main_queue()) {
                    val igUrl = NSURL(string = "instagram-stories://share")
                    if (preferInstagram && igUrl != null && UIApplication.sharedApplication.canOpenURL(igUrl)) {
                        val item: Map<Any?, Any> = mapOf(
                            "com.instagram.sharedSticker.backgroundImage" to pngData,
                            "com.instagram.sharedSticker.backgroundTopColor" to argbToHex(card.theme.bgStartHex),
                            "com.instagram.sharedSticker.backgroundBottomColor" to argbToHex(card.theme.bgEndHex),
                        )
                        UIPasteboard.generalPasteboard.setItems(listOf(item))
                        UIApplication.sharedApplication.openURL(
                            url = igUrl,
                            options = emptyMap<Any?, Any?>(),
                            completionHandler = null,
                        )
                        cont.resume("Opened in Instagram Stories")
                    } else {
                        val presenter = topPresenter()
                        if (presenter == null) {
                            cont.resume("Ready to share")
                        } else {
                            val sheet = UIActivityViewController(
                                activityItems = listOf(image),
                                applicationActivities = null,
                            )
                            sheet.popoverPresentationController?.sourceView = presenter.view
                            presenter.presentViewController(sheet, animated = true, completion = null)
                            cont.resume("Opened iOS Share Sheet")
                        }
                    }
                }
            }
        }
    }

    override suspend fun saveWrappedStory(
        card: WrappedStoryCardPayload,
    ): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val artwork = card.artworkUrl?.let { urlStr ->
                val url = NSURL(string = urlStr) ?: return@let null
                val data = NSData.dataWithContentsOfURL(url) ?: return@let null
                UIImage.imageWithData(data)
            }
            val image = renderWrappedStoryUiImage(card, artwork)
            suspendCancellableCoroutine<String> { cont ->
                dispatch_async(dispatch_get_main_queue()) {
                    UIImageWriteToSavedPhotosAlbum(image, null, null, null)
                    cont.resume("Saved 9:16 Story PNG to Photos")
                }
            }
        }
    }

    private fun renderWrappedStoryUiImage(
        card: WrappedStoryCardPayload,
        artwork: UIImage?,
    ): UIImage {
        val width = 1080.0
        val height = 1920.0
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply { scale = 1.0 }
        val renderer = UIGraphicsImageRenderer(size = CGSizeMake(width, height), format = format)
        val bgStart = uiColorFromArgb(card.theme.bgStartHex)
        val accent = uiColorFromArgb(card.theme.accentHex)
        val secondary = uiColorFromArgb(card.theme.secondaryHex)
        val fg = uiColorFromArgb(card.theme.fgHex)
        val contour = uiColorFromArgb(card.theme.contourHex)

        return renderer.imageWithActions { _ ->
            bgStart.setFill()
            UIBezierPath.bezierPathWithRect(CGRectMake(0.0, 0.0, width, height)).fill()

            // Topographic elevation contour rings
            for (ring in 1..8) {
                val radius = 150.0 + ring * 82.0
                val path = UIBezierPath()
                val cx = width * 0.80
                val cy = height * 0.22
                for (step in 0..72) {
                    val theta = (step / 72.0) * 2.0 * PI
                    val wobble = sin(theta * 3.0 + ring * 0.5) * 24.0
                    val x = cx + cos(theta) * (radius + wobble)
                    val y = cy + sin(theta) * (radius * 0.82 + wobble)
                    if (step == 0) path.moveToPoint(CGPointMake(x, y)) else path.addLineToPoint(CGPointMake(x, y))
                }
                path.closePath()
                path.lineWidth = 2.4
                (if (ring % 2 == 0) contour else accent).colorWithAlphaComponent(0.18).setStroke()
                path.stroke()
            }

            // Header badge
            drawIosText(card.badge, CGRectMake(76.0, 96.0, width - 152.0, 52.0), UIFont.boldSystemFontOfSize(24.0), accent)
            drawIosText(card.eyebrow, CGRectMake(76.0, 170.0, width - 152.0, 56.0), UIFont.boldSystemFontOfSize(28.0), secondary)

            // Artwork hero if present
            var cursorY = 260.0
            if (artwork != null) {
                val artRect = CGRectMake((width - 420.0) / 2.0, cursorY, 420.0, 420.0)
                val clip = UIBezierPath.bezierPathWithRoundedRect(artRect, cornerRadius = 40.0)
                clip.addClip()
                artwork.drawInRect(artRect)
                cursorY += 468.0
            }

            drawIosText(card.headline, CGRectMake(76.0, cursorY, width - 152.0, 160.0), UIFont.boldSystemFontOfSize(72.0), fg)
            cursorY += 150.0
            drawIosText(card.subheadline, CGRectMake(76.0, cursorY, width - 152.0, 86.0), UIFont.boldSystemFontOfSize(34.0), accent)
            cursorY += 100.0

            card.detailLines.take(4).forEach { line ->
                drawIosText(line, CGRectMake(76.0, cursorY, width - 152.0, 74.0), UIFont.systemFontOfSize(30.0), fg.colorWithAlphaComponent(0.86))
                cursorY += 72.0
            }

            if (card.topArtists.isNotEmpty() || card.topSongs.isNotEmpty()) {
                val listTop = cursorY.coerceAtLeast(1060.0)
                val colW = (width - 180.0) / 2.0
                drawIosText("TOP ARTISTS", CGRectMake(76.0, listTop, colW, 44.0), UIFont.boldSystemFontOfSize(24.0), accent)
                drawIosText("TOP SONGS", CGRectMake(104.0 + colW, listTop, colW, 44.0), UIFont.boldSystemFontOfSize(24.0), secondary)
                card.topArtists.take(5).forEachIndexed { idx, label ->
                    drawIosText(label, CGRectMake(76.0, listTop + 56.0 + idx * 58.0, colW, 50.0), UIFont.boldSystemFontOfSize(28.0), fg)
                }
                card.topSongs.take(5).forEachIndexed { idx, label ->
                    drawIosText(label, CGRectMake(104.0 + colW, listTop + 56.0 + idx * 58.0, colW, 50.0), UIFont.boldSystemFontOfSize(28.0), fg)
                }
            }

            drawIosText(card.footerLabel, CGRectMake(76.0, height - 130.0, width - 152.0, 52.0), UIFont.boldSystemFontOfSize(26.0), fg.colorWithAlphaComponent(0.76))
        }
    }

    private fun drawIosText(text: String, rect: kotlinx.cinterop.CValue<CGRect>, font: UIFont, color: UIColor) {
        val attrs: Map<Any?, Any> = mapOf(
            NSFontAttributeName to font,
            NSForegroundColorAttributeName to color,
        )
        (text as NSString).drawInRect(rect, withAttributes = attrs)
    }

    private fun uiColorFromArgb(argb: Long): UIColor {
        val a = ((argb ushr 24) and 0xFF) / 255.0
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return UIColor(red = r, green = g, blue = b, alpha = a)
    }

    private fun argbToHex(argb: Long): String {
        val rgb = (argb and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()
        return "#$rgb"
    }

    private fun directorySizeBytes(dirPath: String): Long {
        val fm = NSFileManager.defaultManager
        val enumerator = fm.enumeratorAtPath(dirPath) ?: return 0L
        var total = 0L
        while (true) {
            val rel = enumerator.nextObject() as? String ?: break
            val full = "$dirPath/$rel"
            val attrs = fm.attributesOfItemAtPath(full, error = null)
            val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
            total += size
        }
        return total
    }

    private fun clearDirectory(dirPath: String) {
        val fm = NSFileManager.defaultManager
        val items = fm.contentsOfDirectoryAtPath(dirPath, error = null).orEmpty()
        items.forEach { name ->
            val rel = name as? String ?: return@forEach
            fm.removeItemAtPath("$dirPath/$rel", error = null)
        }
    }

    override fun readCachedSpatialModelBytes(): ByteArray? {
        val path = "${appSupportSubdir("models")}/${moe.rukamori.archivetune.spatial.SpatializerModelSpec.FILE}"
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        val len = data.length.toInt()
        if (len <= 0) return null
        val out = ByteArray(len)
        out.usePinned { pinned ->
            memcpy(pinned.addressOf(0), data.bytes, data.length)
        }
        return out
    }

    override fun writeCachedSpatialModelBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val path = "${appSupportSubdir("models")}/${moe.rukamori.archivetune.spatial.SpatializerModelSpec.FILE}"
        val nsData = bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
        nsData.writeToFile(path, atomically = true)
    }

    private companion object {
        const val YT_AUTH_KEY = "youtube_music_auth_v1"
    }
}
