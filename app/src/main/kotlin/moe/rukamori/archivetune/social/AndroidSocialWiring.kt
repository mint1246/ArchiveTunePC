package moe.rukamori.archivetune.social

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun createAndroidSocialManager(
    context: Context,
    scope: CoroutineScope,
    baseUrl: String = AndroidSocialApi.DEFAULT_BASE_URL,
): AndroidSocialManager {
    val appContext = context.applicationContext
    val api = AndroidSocialApi(baseUrl)
    val login = AndroidSocialLogin(api, openBrowser = { url ->
        withContext(Dispatchers.Main.immediate) {
            appContext.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    })
    return AndroidSocialManager(
        scope = scope,
        api = api,
        sessionStore = AndroidSocialSessionStore(appContext),
        login = { login.signIn() },
        realtime = AndroidSocialRealtime(api),
        deviceId = loadOrCreateAndroidSocialDeviceId(appContext),
        deviceName = detectAndroidDeviceName(appContext),
        devicePlatform = SocialDevicePlatform.ANDROID,
    )
}

internal fun detectAndroidDeviceName(context: Context): String {
    val globalName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()?.trim()?.takeIf(String::isNotBlank)
    if (globalName != null) return globalName.take(80)

    val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
    val model = Build.MODEL?.trim().orEmpty()
    val combined = when {
        model.isBlank() -> manufacturer
        manufacturer.isBlank() -> model
        model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> "$manufacturer $model"
    }.trim()
    return combined.ifBlank { "Android phone" }.take(80)
}

private fun loadOrCreateAndroidSocialDeviceId(context: Context): String {
    val prefs = context.getSharedPreferences(DEVICE_PREFS_NAME, Context.MODE_PRIVATE)
    val existing = prefs.getString(DEVICE_ID_KEY, null)?.trim()
    if (!existing.isNullOrBlank()) return existing
    val generated = "and_" + UUID.randomUUID().toString().replace("-", "").take(16)
    prefs.edit().putString(DEVICE_ID_KEY, generated).apply()
    return generated
}

private const val DEVICE_PREFS_NAME = "archivetune_social_device"
private const val DEVICE_ID_KEY = "device_id"
