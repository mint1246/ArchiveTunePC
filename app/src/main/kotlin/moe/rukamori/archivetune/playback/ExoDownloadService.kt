/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.media3.common.C
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPayloadBuilder
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPreferences
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandActionSpec
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandPictureAsset
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandProgressSpec
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandSemanticTone
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandTextSlot
import javax.inject.Inject

@AndroidEntryPoint
class ExoDownloadService :
    DownloadService(
        NOTIFICATION_ID,
        1000L,
        CHANNEL_ID,
        R.string.downloading,
        0,
    ) {
    @Inject
    lateinit var downloadUtil: DownloadUtil

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var hyperIslandPrefs: HyperIslandPreferences = HyperIslandPreferences()

    override fun onCreate() {
        super.onCreate()
        serviceScope.launch {
            HyperIslandPreferences.observe(this@ExoDownloadService).collect { prefs ->
                hyperIslandPrefs = prefs
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == REMOVE_ALL_PENDING_DOWNLOADS) {
            downloadManager.currentDownloads.forEach { download ->
                downloadManager.removeDownload(download.request.id)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun getDownloadManager() = downloadUtil.downloadManager

    override fun getScheduler(): Scheduler = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification {
        val activeDownloads = downloads.filter { it.state != Download.STATE_REMOVING }
        val totalPercentage =
            activeDownloads
                .sumOf { download ->
                    if (download.getPercentDownloaded() != C.PERCENTAGE_UNSET.toFloat()) {
                        download.getPercentDownloaded().toDouble()
                    } else {
                        0.0
                    }
                }.toInt()
        val hasKnownProgress = activeDownloads.any { it.getPercentDownloaded() != C.PERCENTAGE_UNSET.toFloat() }
        val maxProgress = (100 * activeDownloads.size).coerceAtLeast(100)
        val normalizedPercent =
            if (hasKnownProgress && activeDownloads.isNotEmpty()) {
                ((totalPercentage.toLong() * 100L) / maxProgress.toLong()).toInt().coerceIn(0, 100)
            } else {
                0
            }
        val contentText =
            if (downloads.size == 1) {
                Util.fromUtf8Bytes(downloads[0].request.data)
            } else {
                resources.getQuantityString(R.plurals.n_song, downloads.size, downloads.size)
            }
        val cancelAction =
            Notification.Action
                .Builder(
                    Icon.createWithResource(this, R.drawable.close),
                    getString(android.R.string.cancel),
                    PendingIntent.getService(
                        this,
                        0,
                        Intent(this, ExoDownloadService::class.java).setAction(REMOVE_ALL_PENDING_DOWNLOADS),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).build()
        val builder =
            Notification
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.download)
                .setContentTitle(getString(R.string.downloading))
                .setContentText(contentText)
                .setProgress(
                    100 * activeDownloads.size,
                    totalPercentage,
                    !hasKnownProgress && activeDownloads.isNotEmpty(),
                ).setOngoing(true)
                .setShowWhen(false)
                .addAction(cancelAction)

        val prefs = hyperIslandPrefs
        if (prefs.enabled && prefs.downloadsEnabled) {
            val tone =
                if (notMetRequirements != 0) {
                    IslandSemanticTone.WARNING
                } else {
                    IslandSemanticTone.NEUTRAL
                }
            val progressSpec =
                IslandProgressSpec(
                    progress = normalizedPercent,
                    max = 100,
                    colorHex = tone.fallbackHex,
                    bgColorHex = "#33FFFFFF",
                    indeterminate = !hasKnownProgress && activeDownloads.isNotEmpty(),
                )
            val pctText = if (hasKnownProgress) "$normalizedPercent%" else "…"
            val payload =
                HyperIslandPayloadBuilder(
                    business = "archivetune_downloads",
                    ticker = "${getString(R.string.downloading)} · $contentText ($pctText)",
                ).setPriority(2)
                    .setHighlightColor(tone.fallbackHex)
                    .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                    .setSmallIsland(
                        picKey = "download",
                        progress = progressSpec,
                    ).setBigIsland(
                        left =
                            IslandTextSlot(
                                title = getString(R.string.downloading),
                                content = contentText,
                                picKey = "download",
                            ),
                        right = IslandTextSlot(title = pctText, showHighlightColor = true),
                        rightProgress = progressSpec,
                    ).setBaseInfo(
                        title = getString(R.string.downloading),
                        content = contentText,
                        subContent = pctText,
                        picKey = "download",
                    ).setHighlightInfo(
                        title = contentText,
                        content = "${getString(R.string.downloading)} · $pctText",
                    ).setLinearProgress(progressSpec)
                    .addPicture(IslandPictureAsset.fromResource(this, "download", R.drawable.download))
                    .addAction(
                        IslandActionSpec(
                            key = "cancel_downloads",
                            notificationAction = cancelAction,
                            title = getString(android.R.string.cancel),
                            isTextButton = true,
                        ),
                    ).setLiveUpdateFallback(
                        shortText = pctText,
                        tone = tone,
                        promote = true,
                    )
            payload.applyToPlatform(
                builder = builder,
                includeHyperIslandExtras = true,
                includeCustomRemoteViews = false,
                useProgressStyle = true,
            )
        }

        return builder.build()
    }

    /**
     * This helper will outlive the lifespan of a single instance of [ExoDownloadService]
     */
    class TerminalStateNotificationHelper(
        private val context: Context,
        private val notificationHelper: DownloadNotificationHelper,
        private var nextNotificationId: Int,
    ) : DownloadManager.Listener {
        private var completedInBatch = 0

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            if (download.state == Download.STATE_COMPLETED) {
                completedInBatch++
                val remainingActive =
                    downloadManager.currentDownloads.any {
                        it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED
                    }
                if (!remainingActive && completedInBatch > 0) {
                    val count = completedInBatch
                    completedInBatch = 0
                    val title = context.getString(R.string.hyper_island_downloads_complete_title)
                    val summary =
                        if (count == 1) {
                            Util.fromUtf8Bytes(download.request.data).ifBlank {
                                context.resources.getQuantityString(R.plurals.n_song, 1, 1)
                            }
                        } else {
                            context.resources.getQuantityString(R.plurals.n_song, count, count)
                        }
                    val builder =
                        Notification
                            .Builder(context, CHANNEL_ID)
                            .setSmallIcon(R.drawable.check)
                            .setContentTitle(title)
                            .setContentText(summary)
                            .setAutoCancel(true)
                            .setTimeoutAfter(4_000L)
                    HyperIslandPayloadBuilder(
                        business = "archivetune_downloads_done",
                        ticker = "$title · $summary",
                    ).setEnableFloat(true)
                        .setTimeout(4_000L)
                        .setHighlightColor(IslandSemanticTone.SUCCESS.fallbackHex)
                        .setSmallIsland(picKey = "done", title = "Done")
                        .setBigIsland(
                            left = IslandTextSlot(title = title, content = summary, picKey = "done"),
                            right = IslandTextSlot(title = "100%", showHighlightColor = true),
                        ).setBaseInfo(title = title, content = summary, picKey = "done")
                        .addPicture(IslandPictureAsset.fromResource(context, "done", R.drawable.check))
                        .setLiveUpdateFallback(shortText = "Done", tone = IslandSemanticTone.SUCCESS, promote = false)
                        .applyToPlatform(builder)
                    NotificationUtil.setNotification(context, DOWNLOAD_COMPLETE_NOTIFICATION_ID, builder.build())
                }
            } else if (download.state == Download.STATE_FAILED) {
                val trackTitle = Util.fromUtf8Bytes(download.request.data)
                val notification =
                    notificationHelper.buildDownloadFailedNotification(
                        context,
                        R.drawable.error,
                        null,
                        trackTitle,
                    )
                val failPayload =
                    HyperIslandPayloadBuilder(
                        business = "archivetune_downloads_fail",
                        ticker = trackTitle.ifBlank { "Download failed" },
                    ).setEnableFloat(true)
                        .setTimeout(5_000L)
                        .setHighlightColor(IslandSemanticTone.DANGER.fallbackHex)
                        .setSmallIsland(picKey = "err", title = "Failed")
                        .setBigIsland(
                            left = IslandTextSlot(title = "Download failed", content = trackTitle, picKey = "err"),
                        ).setBaseInfo(title = "Download failed", content = trackTitle, picKey = "err")
                        .addPicture(IslandPictureAsset.fromResource(context, "err", R.drawable.error))
                notification.extras.putAll(failPayload.buildExtrasBundle(includeCustomRemoteViews = false))
                NotificationUtil.setNotification(context, nextNotificationId++, notification)
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "download"
        const val NOTIFICATION_ID = 1
        const val DOWNLOAD_COMPLETE_NOTIFICATION_ID = 9_706
        const val JOB_ID = 1
        const val REMOVE_ALL_PENDING_DOWNLOADS = "REMOVE_ALL_PENDING_DOWNLOADS"
    }
}
