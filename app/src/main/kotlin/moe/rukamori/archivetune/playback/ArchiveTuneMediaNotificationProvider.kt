/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandMediaExtrasBridge
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPayloadBuilder
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPlaybackCoordinator
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandPictureAsset
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandTextSlot

@UnstableApi
class ArchiveTuneMediaNotificationProvider(
    private val context: Context,
    @DrawableRes private val smallIconResId: Int,
) : MediaNotification.Provider {
    private val delegate =
        DefaultMediaNotificationProvider(
            context,
            { MusicService.NOTIFICATION_ID },
            MusicService.CHANNEL_ID,
            R.string.music_player,
        ).apply {
            setSmallIcon(smallIconResId)
        }

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        if (HyperIslandMediaExtrasBridge.shouldReplaceStockMediaNotification()) {
            HyperIslandPlaybackCoordinator.ensureNotificationChannel(context)
            val replacement =
                HyperIslandMediaExtrasBridge.latestReplacementNotificationOrNull()
                    ?: buildBootstrapSingleIslandNotification(mediaSession)
            return MediaNotification(MusicService.NOTIFICATION_ID, replacement)
        }

        val mediaNotification =
            delegate.createNotification(
                mediaSession,
                mediaButtonPreferences,
                actionFactory,
                onNotificationChangedCallback,
            )

        HyperIslandMediaExtrasBridge.applyTo(mediaNotification.notification)

        val originalDeleteIntent = mediaNotification.notification.deleteIntent ?: return mediaNotification
        mediaNotification.notification.deleteIntent =
            PendingIntent.getService(
                context,
                mediaNotification.notificationId,
                Intent(context, MusicService::class.java).apply {
                    action = MusicService.ACTION_MEDIA_NOTIFICATION_DISMISSED
                    putExtra(
                        MusicService.EXTRA_MEDIA_NOTIFICATION_DELETE_INTENT,
                        originalDeleteIntent,
                    )
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        return mediaNotification
    }

    private fun buildBootstrapSingleIslandNotification(mediaSession: MediaSession): android.app.Notification {
        val meta = mediaSession.player.currentMediaItem?.mediaMetadata
        val title = meta?.title?.toString()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.music_player)
        val artist = meta?.artist?.toString()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)
        val openIntent =
            PendingIntent.getActivity(
                context,
                MusicService.NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(context, HyperIslandPlaybackCoordinator.CHANNEL_ID)
                .setSmallIcon(smallIconResId)
                .setContentTitle(title)
                .setContentText(artist)
                .setOngoing(mediaSession.player.isPlaying)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setContentIntent(openIntent)

        HyperIslandPayloadBuilder(
            business = "archivetune_music",
            ticker = "$title - $artist",
        ).setSmallIsland(picKey = "artwork")
            .setBigIsland(left = IslandTextSlot(title = title, content = artist, picKey = "artwork"))
            .setBaseInfo(title = title, content = artist, picKey = "artwork")
            .addPicture(IslandPictureAsset.fromResource(context, "artwork", R.drawable.music_note))
            .applyTo(builder, includeHyperIslandExtras = true, includeCustomRemoteViews = false)

        return builder.build()
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle,
    ): Boolean = delegate.handleCustomCommand(session, action, extras)

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo = delegate.notificationChannelInfo
}
