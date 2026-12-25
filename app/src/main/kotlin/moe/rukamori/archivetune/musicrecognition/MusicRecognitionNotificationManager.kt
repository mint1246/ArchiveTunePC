/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.musicrecognition

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import moe.rukamori.archivetune.MainActivity
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPayloadBuilder
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPreferences
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandActionSpec
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandPictureAsset
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandSemanticTone
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandTextSlot
import moe.rukamori.archivetune.utils.oem.hyperisland.IslandTimerSpec
import javax.inject.Inject

class MusicRecognitionNotificationManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var hyperIslandPrefs: HyperIslandPreferences = HyperIslandPreferences()

        init {
            prefsScope.launch {
                HyperIslandPreferences.observe(context).collect { prefs ->
                    hyperIslandPrefs = prefs
                }
            }
        }
        fun createChannel() {
            val channel =
                NotificationChannel(
                    ChannelId,
                    context.getString(R.string.music_recognition_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description =
                        context.getString(R.string.music_recognition_notification_channel_description)
                    setShowBadge(true)
                }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        fun listening(): Notification {
            val title = context.getString(R.string.music_recognition_notification_listening_title)
            val text = context.getString(R.string.music_recognition_notification_listening_text)
            val cancelLabel = context.getString(R.string.cancel)
            val cancelIntent = cancelPendingIntent()
            val builder =
                baseBuilder(
                    title = title,
                    text = text,
                    status = R.string.music_recognition_notification_status_listening,
                    alert = true,
                ).setOngoing(true)
                    .setProgress(0, 0, true)
                    .addAction(
                        R.drawable.close,
                        cancelLabel,
                        cancelIntent,
                    )

            val prefs = hyperIslandPrefs
            if (prefs.enabled && prefs.recognitionEnabled) {
                val countUp = IslandTimerSpec.countUp()
                val cancelAction =
                    Notification.Action
                        .Builder(
                            Icon.createWithResource(context, R.drawable.close),
                            cancelLabel,
                            cancelIntent,
                        ).build()
                HyperIslandPayloadBuilder(
                    business = "archivetune_recognition",
                    ticker = title,
                ).setEnableFloat(true)
                    .setPriority(3)
                    .setHighlightColor(IslandSemanticTone.NEUTRAL.fallbackHex)
                    .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                    .setSmallIsland(picKey = "mic", timer = countUp)
                    .setBigIsland(
                        left = IslandTextSlot(title = title, content = text, picKey = "mic"),
                        rightTimer = countUp,
                    ).setBaseInfo(title = title, content = text, picKey = "mic")
                    .setHighlightInfo(title = title, content = text, timer = countUp)
                    .addPicture(IslandPictureAsset.fromResource(context, "mic", R.drawable.mic))
                    .addAction(
                        IslandActionSpec(
                            key = "cancel_rec",
                            notificationAction = cancelAction,
                            title = cancelLabel,
                            isTextButton = true,
                        ),
                    ).setLiveUpdateFallback(shortText = "Listening", tone = IslandSemanticTone.NEUTRAL, promote = true)
                    .applyTo(builder, includeCustomRemoteViews = false)
            }

            return builder.build()
        }

        fun processing(): Notification {
            val title = context.getString(R.string.music_recognition_notification_processing_title)
            val text = context.getString(R.string.music_recognition_notification_processing_text)
            val cancelLabel = context.getString(R.string.cancel)
            val cancelIntent = cancelPendingIntent()
            val builder =
                baseBuilder(
                    title = title,
                    text = text,
                    status = R.string.music_recognition_notification_status_processing,
                    alert = false,
                ).setOngoing(true)
                    .setProgress(0, 0, true)
                    .addAction(
                        R.drawable.close,
                        cancelLabel,
                        cancelIntent,
                    )

            val prefs = hyperIslandPrefs
            if (prefs.enabled && prefs.recognitionEnabled) {
                val cancelAction =
                    Notification.Action
                        .Builder(
                            Icon.createWithResource(context, R.drawable.close),
                            cancelLabel,
                            cancelIntent,
                        ).build()
                HyperIslandPayloadBuilder(
                    business = "archivetune_recognition",
                    ticker = title,
                ).setPriority(3)
                    .setHighlightColor(IslandSemanticTone.WARNING.fallbackHex)
                    .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                    .setSmallIsland(picKey = "mic", title = "Matching")
                    .setBigIsland(
                        left = IslandTextSlot(title = title, content = text, picKey = "mic"),
                        right = IslandTextSlot(title = "Matching…", showHighlightColor = true),
                    ).setBaseInfo(title = title, content = text, picKey = "mic")
                    .setHighlightInfo(title = title, content = text)
                    .addPicture(IslandPictureAsset.fromResource(context, "mic", R.drawable.auto_awesome))
                    .addAction(
                        IslandActionSpec(
                            key = "cancel_rec",
                            notificationAction = cancelAction,
                            title = cancelLabel,
                            isTextButton = true,
                        ),
                    ).setLiveUpdateFallback(shortText = "Matching", tone = IslandSemanticTone.WARNING, promote = true)
                    .applyTo(builder, includeCustomRemoteViews = false)
            }

            return builder.build()
        }

        fun result(track: RecognizedTrack): Notification {
            val summary =
                listOfNotNull(track.artist, track.album?.takeIf(String::isNotBlank))
                    .joinToString(" • ")
            val details =
                buildList {
                    add(context.getString(R.string.music_recognition_notification_artist, track.artist))
                    track.album
                        ?.takeIf(String::isNotBlank)
                        ?.let {
                            add(context.getString(R.string.music_recognition_notification_album, it))
                        }
                    track.genre
                        ?.takeIf(String::isNotBlank)
                        ?.let {
                            add(context.getString(R.string.music_recognition_notification_genre, it))
                        }
                    track.releaseDate
                        ?.takeIf(String::isNotBlank)
                        ?.let {
                            add(context.getString(R.string.music_recognition_notification_release, it))
                        }
                    track.label
                        ?.takeIf(String::isNotBlank)
                        ?.let {
                            add(context.getString(R.string.music_recognition_notification_label, it))
                        }
                    track.isrc
                        ?.takeIf(String::isNotBlank)
                        ?.let {
                            add(context.getString(R.string.music_recognition_notification_isrc, it))
                        }
                }.joinToString("\n")

            val openResultIntent = resultPendingIntent(track)
            val builder =
                baseBuilder(
                    title = track.title,
                    text = summary,
                    status = R.string.music_recognition_notification_status_result,
                    alert = true,
                ).setContentIntent(openResultIntent)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(details))
                    .setTimeoutAfter(ResultNotificationTimeoutMillis)

            val prefs = hyperIslandPrefs
            if (prefs.enabled && prefs.recognitionEnabled) {
                val openAction =
                    Notification.Action
                        .Builder(
                            Icon.createWithResource(context, R.drawable.play),
                            context.getString(R.string.play),
                            openResultIntent,
                        ).build()
                HyperIslandPayloadBuilder(
                    business = "archivetune_recognition_result",
                    ticker = "${track.title} - ${track.artist}",
                ).setEnableFloat(true)
                    .setPriority(3)
                    .setTimeout(15_000L)
                    .setHighlightColor(IslandSemanticTone.SUCCESS.fallbackHex)
                    .setSmallWindowTarget(if (prefs.floatingWindowTap) MainActivity::class.java.name else null)
                    .setSmallIsland(picKey = "match", title = "Matched")
                    .setBigIsland(
                        left = IslandTextSlot(title = track.title, content = track.artist, picKey = "match"),
                        right = IslandTextSlot(title = "Found", showHighlightColor = true),
                    ).setBaseInfo(
                        title = track.title,
                        content = summary,
                        picKey = "match",
                    ).setHighlightInfo(
                        title = track.title,
                        content = track.artist,
                        subContent = track.album,
                    ).addPicture(IslandPictureAsset.fromResource(context, "match", R.drawable.music_note))
                    .addAction(
                        IslandActionSpec(
                            key = "open_match",
                            notificationAction = openAction,
                            title = context.getString(R.string.play),
                            isTextButton = true,
                        ),
                    ).setLiveUpdateFallback(shortText = "Matched", tone = IslandSemanticTone.SUCCESS, promote = false)
                    .applyTo(builder, includeCustomRemoteViews = false)
            }

            return builder.build()
        }

        fun failure(failure: MusicRecognitionFailure): Notification {
            val title =
                when (failure) {
                    MusicRecognitionFailure.NoMatch -> {
                        R.string.music_recognition_notification_no_match_title
                    }

                    MusicRecognitionFailure.RecordingFailed -> {
                        R.string.music_recognition_notification_recording_failed_title
                    }

                    MusicRecognitionFailure.SignatureFailed -> {
                        R.string.music_recognition_signature_failed
                    }

                    MusicRecognitionFailure.RecognitionFailed -> {
                        R.string.music_recognition_recognition_failed
                    }
                }
            val text =
                when (failure) {
                    MusicRecognitionFailure.NoMatch -> {
                        R.string.music_recognition_notification_no_match_text
                    }

                    MusicRecognitionFailure.RecordingFailed -> {
                        R.string.music_recognition_notification_recording_failed_text
                    }

                    MusicRecognitionFailure.SignatureFailed -> {
                        R.string.music_recognition_notification_signature_failed_text
                    }

                    MusicRecognitionFailure.RecognitionFailed -> {
                        R.string.music_recognition_notification_recognition_failed_text
                    }
                }

            val titleStr = context.getString(title)
            val textStr = context.getString(text)
            val builder =
                baseBuilder(
                    title = titleStr,
                    text = textStr,
                    status = R.string.music_recognition_notification_status_result,
                    alert = true,
                ).setStyle(NotificationCompat.BigTextStyle().bigText(textStr))
                    .setTimeoutAfter(ResultNotificationTimeoutMillis)

            val prefs = hyperIslandPrefs
            if (prefs.enabled && prefs.recognitionEnabled) {
                HyperIslandPayloadBuilder(
                    business = "archivetune_recognition_fail",
                    ticker = titleStr,
                ).setEnableFloat(true)
                    .setTimeout(5_000L)
                    .setHighlightColor(IslandSemanticTone.DANGER.fallbackHex)
                    .setSmallIsland(picKey = "err", title = "No match")
                    .setBigIsland(
                        left = IslandTextSlot(title = titleStr, content = textStr, picKey = "err"),
                    ).setBaseInfo(title = titleStr, content = textStr, picKey = "err")
                    .addPicture(IslandPictureAsset.fromResource(context, "err", R.drawable.mic))
                    .setLiveUpdateFallback(shortText = "No match", tone = IslandSemanticTone.DANGER, promote = false)
                    .applyTo(builder, includeCustomRemoteViews = false)
            }

            return builder.build()
        }

        fun notify(notification: Notification) {
            NotificationManagerCompat.from(context).notify(NotificationId, notification)
        }

        fun cancel() {
            NotificationManagerCompat.from(context).cancel(NotificationId)
        }

        private fun baseBuilder(
            title: String,
            text: String,
            @StringRes status: Int,
            alert: Boolean,
        ): NotificationCompat.Builder =
            NotificationCompat
                .Builder(context, ChannelId)
                .setSmallIcon(R.drawable.mic)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(context.getString(status))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOngoing(false)
                .setSilent(false)
                .setOnlyAlertOnce(!alert)
                .setContentIntent(basePendingIntent())

        private fun basePendingIntent(): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                ResultRequestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun resultPendingIntent(track: RecognizedTrack): PendingIntent {
            val jsonString = Json.encodeToString(RecognizedTrack.serializer(), track)
            val encodedTrack = Base64.encodeToString(
                jsonString.toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("navigate_to", "music_recognition/details/$encodedTrack")
            }
            return PendingIntent.getActivity(
                context,
                ResultClickRequestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun cancelPendingIntent(): PendingIntent =
            PendingIntent.getService(
                context,
                CancelRequestCode,
                BackgroundMusicRecognitionService.cancelIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        companion object {
            const val NotificationId = 9_410
            private const val ChannelId = "music_recognition"
            private const val ResultRequestCode = 9_411
            private const val CancelRequestCode = 9_412
            private const val ResultClickRequestCode = 9_413
            private const val ResultNotificationTimeoutMillis = 5 * 60 * 1_000L
        }
    }
