/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.app.Notification

/**
 * Thread-safe bridge between [HyperIslandPlaybackCoordinator] and
 * [moe.rukamori.archivetune.playback.ArchiveTuneMediaNotificationProvider]:
 * - When single-island replacement is enabled, supplies our Focus/HyperIsland notification directly
 *   for Media3's foreground notification slot (`id=888`) WITHOUT `Notification.MediaStyle` so
 *   HyperOS does not spawn a duplicate stock media island.
 * - Otherwise, enriches the stock `MediaStyle` notification with `miui.focus.param.media`.
 */
object HyperIslandMediaExtrasBridge {
    @Volatile
    private var latestMediaParamJson: String? = null

    @Volatile
    private var replaceStockMediaNotification: Boolean = false

    @Volatile
    private var latestReplacementNotification: Notification? = null

    fun updateMediaExtension(mediaParamJson: String?) {
        latestMediaParamJson = mediaParamJson
    }

    fun updateSingleIslandMode(
        replaceStockMedia: Boolean,
        replacementNotification: Notification?,
    ) {
        replaceStockMediaNotification = replaceStockMedia
        latestReplacementNotification = if (replaceStockMedia) replacementNotification else null
    }

    fun shouldReplaceStockMediaNotification(): Boolean = replaceStockMediaNotification

    fun latestReplacementNotificationOrNull(): Notification? =
        if (replaceStockMediaNotification) latestReplacementNotification else null

    fun clear() {
        latestMediaParamJson = null
        replaceStockMediaNotification = false
        latestReplacementNotification = null
    }

    fun applyTo(notification: Notification) {
        val json = latestMediaParamJson ?: return
        notification.extras.putString(HyperIslandPayloadBuilder.EXTRA_FOCUS_PARAM_MEDIA, json)
    }
}
