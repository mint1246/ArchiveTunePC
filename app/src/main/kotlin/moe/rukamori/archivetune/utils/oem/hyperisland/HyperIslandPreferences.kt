/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import moe.rukamori.archivetune.constants.HyperIslandAiTasksEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandAnimatedLyricsEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandDownloadsEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandDynamicBackgroundEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandExpandedLyricsEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandFloatingWindowTapKey
import moe.rukamori.archivetune.constants.HyperIslandLyricsBroadcastEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandNowPlayingEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandPartyEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandRecognitionEnabledKey
import moe.rukamori.archivetune.constants.HyperIslandReplaceMediaNotifKey
import moe.rukamori.archivetune.constants.HyperIslandShowTranslationKey
import moe.rukamori.archivetune.constants.HyperIslandSleepTimerEnabledKey
import moe.rukamori.archivetune.constants.PlayerBackgroundStyle
import moe.rukamori.archivetune.constants.PlayerBackgroundStyleKey
import moe.rukamori.archivetune.utils.dataStore

data class HyperIslandPreferences(
    val enabled: Boolean = true,
    val nowPlayingEnabled: Boolean = true,
    val expandedLyricsEnabled: Boolean = true,
    val animatedLyricsEnabled: Boolean = true,
    val dynamicBackgroundEnabled: Boolean = true,
    val replaceStockMediaNotification: Boolean = true,
    val showTranslationOrNextLine: Boolean = true,
    val sleepTimerEnabled: Boolean = true,
    val downloadsEnabled: Boolean = true,
    val partyEnabled: Boolean = true,
    val recognitionEnabled: Boolean = true,
    val aiTasksEnabled: Boolean = true,
    val floatingWindowTap: Boolean = true,
    val statusBarLyricsBroadcast: Boolean = false,
    val playerBackgroundStyle: PlayerBackgroundStyle = PlayerBackgroundStyle.GLOW_ANIMATED,
) {
    companion object {
        fun fromPreferences(
            prefs: Preferences,
            defaultReplaceMediaNotif: Boolean = true,
        ): HyperIslandPreferences {
            val styleName = prefs[PlayerBackgroundStyleKey]
            val style =
                PlayerBackgroundStyle.entries.firstOrNull { it.name == styleName }
                    ?: PlayerBackgroundStyle.GLOW_ANIMATED
            return HyperIslandPreferences(
                enabled = prefs[HyperIslandEnabledKey] ?: true,
                nowPlayingEnabled = prefs[HyperIslandNowPlayingEnabledKey] ?: true,
                expandedLyricsEnabled = prefs[HyperIslandExpandedLyricsEnabledKey] ?: true,
                animatedLyricsEnabled = prefs[HyperIslandAnimatedLyricsEnabledKey] ?: true,
                dynamicBackgroundEnabled = prefs[HyperIslandDynamicBackgroundEnabledKey] ?: true,
                replaceStockMediaNotification = prefs[HyperIslandReplaceMediaNotifKey] ?: defaultReplaceMediaNotif,
                showTranslationOrNextLine = prefs[HyperIslandShowTranslationKey] ?: true,
                sleepTimerEnabled = prefs[HyperIslandSleepTimerEnabledKey] ?: true,
                downloadsEnabled = prefs[HyperIslandDownloadsEnabledKey] ?: true,
                partyEnabled = prefs[HyperIslandPartyEnabledKey] ?: true,
                recognitionEnabled = prefs[HyperIslandRecognitionEnabledKey] ?: true,
                aiTasksEnabled = prefs[HyperIslandAiTasksEnabledKey] ?: true,
                floatingWindowTap = prefs[HyperIslandFloatingWindowTapKey] ?: true,
                statusBarLyricsBroadcast = prefs[HyperIslandLyricsBroadcastEnabledKey] ?: false,
                playerBackgroundStyle = style,
            )
        }

        fun observe(context: Context): Flow<HyperIslandPreferences> {
            val defaultReplace = HyperIslandEnvironment.inspect(context).let { it.isHyperOs || it.isXiaomiDevice }
            return context.dataStore.data
                .map { fromPreferences(it, defaultReplaceMediaNotif = defaultReplace) }
                .distinctUntilChanged()
        }

        suspend fun readCurrent(context: Context): HyperIslandPreferences {
            val defaultReplace = HyperIslandEnvironment.inspect(context).let { it.isHyperOs || it.isXiaomiDevice }
            return runCatching { fromPreferences(context.dataStore.data.first(), defaultReplaceMediaNotif = defaultReplace) }
                .getOrDefault(HyperIslandPreferences(replaceStockMediaNotification = defaultReplace))
        }
    }
}
