/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

data class HyperIslandDeviceStatus(
    val isXiaomiDevice: Boolean,
    val isHyperOs: Boolean,
    val hyperOsMajorVersion: Int?,
    val hyperOsDisplayVersion: String?,
    val canShowFocusNotifications: Boolean,
    val supportsAndroidLiveUpdates: Boolean,
    val canPostPromotedNotifications: Boolean,
    val notificationsEnabled: Boolean,
) {
    val supportsNativeHyperIsland: Boolean
        get() = isHyperOs && ((hyperOsMajorVersion ?: 0) >= 3 || canShowFocusNotifications)

    val isReadyForIslands: Boolean
        get() = notificationsEnabled && (canShowFocusNotifications || canPostPromotedNotifications)
}

/**
 * Runtime capability detector and system-settings deep-linker for Xiaomi HyperOS 3 / 4+
 * HyperIsland (Focus Notifications) and Android 16 / 17 Live Updates.
 */
object HyperIslandEnvironment {
    private const val FOCUS_PROVIDER_URI_STRING = "content://miui.statusbar.notification.public"
    private const val METHOD_CAN_SHOW_FOCUS = "canShowFocus"
    private const val EXTRA_PACKAGE = "package"

    fun inspect(context: Context): HyperIslandDeviceStatus {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val isXiaomi =
            manufacturer.equals("Xiaomi", ignoreCase = true) ||
                brand.equals("Xiaomi", ignoreCase = true) ||
                brand.equals("Redmi", ignoreCase = true) ||
                brand.equals("POCO", ignoreCase = true)

        val osName = readSystemProperty("ro.mi.os.version.name")
        val osIncremental = readSystemProperty("ro.mi.os.version.incremental")
        val miuiVersionName = readSystemProperty("ro.miui.ui.version.name")

        val hyperOsMajor =
            parseHyperOsMajor(osName)
                ?: parseHyperOsMajor(osIncremental)
                ?: parseMiuiHyperOsMajor(miuiVersionName)

        val isHyperOs =
            !osName.isNullOrBlank() ||
                !osIncremental.isNullOrBlank() ||
                (isXiaomi && !miuiVersionName.isNullOrBlank() && (hyperOsMajor ?: 0) >= 1)

        val displayVersion =
            when {
                !osName.isNullOrBlank() -> osName
                hyperOsMajor != null -> "HyperOS $hyperOsMajor"
                !miuiVersionName.isNullOrBlank() -> miuiVersionName
                else -> null
            }

        val canShowFocus = if (isXiaomi || isHyperOs) queryCanShowFocus(context) else false
        val supportsLiveUpdates = Build.VERSION.SDK_INT >= 36
        val canPostPromoted =
            if (supportsLiveUpdates) {
                runCatching {
                    val manager = context.getSystemService(NotificationManager::class.java)
                    manager?.canPostPromotedNotifications() == true
                }.getOrDefault(false)
            } else {
                false
            }
        val notificationsEnabled =
            runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)

        return HyperIslandDeviceStatus(
            isXiaomiDevice = isXiaomi,
            isHyperOs = isHyperOs,
            hyperOsMajorVersion = hyperOsMajor,
            hyperOsDisplayVersion = displayVersion,
            canShowFocusNotifications = canShowFocus,
            supportsAndroidLiveUpdates = supportsLiveUpdates,
            canPostPromotedNotifications = canPostPromoted,
            notificationsEnabled = notificationsEnabled,
        )
    }

    /**
     * Queries HyperOS SystemUI to check whether the user has enabled the per-app
     * HyperIsland (HyperOS 4+) / Focus notifications (HyperOS 3) toggle.
     */
    fun queryCanShowFocus(context: Context): Boolean =
        runCatching {
            val extras = Bundle().apply { putString(EXTRA_PACKAGE, context.packageName) }
            val result =
                context.contentResolver.call(
                    Uri.parse(FOCUS_PROVIDER_URI_STRING),
                    METHOD_CAN_SHOW_FOCUS,
                    null,
                    extras,
                )
            result?.getBoolean(METHOD_CAN_SHOW_FOCUS, false) == true
        }.getOrDefault(false)

    /**
     * Opens the app's system notification settings where the HyperOS 3/4+
     * HyperIsland / Focus notifications toggle lives.
     */
    fun openHyperIslandNotificationSettings(context: Context): Boolean {
        val appNotificationIntent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (runCatching { context.startActivity(appNotificationIntent) }.isSuccess) {
            return true
        }
        val fallbackIntent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        return runCatching { context.startActivity(fallbackIntent) }.isSuccess
    }

    internal fun parseHyperOsMajor(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val match = Regex("""(?:OS|HyperOS)?\s*(\d+)""", RegexOption.IGNORE_CASE).find(text) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        return when {
            number in 1..20 -> number
            number == 816 -> 1
            else -> null
        }
    }

    private fun parseMiuiHyperOsMajor(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.equals("V816", ignoreCase = true)) return 1
        return parseHyperOsMajor(text.takeIf { it.startsWith("OS", ignoreCase = true) })
    }

    private fun readSystemProperty(key: String): String? =
        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java, String::class.java)
            (get.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
}
