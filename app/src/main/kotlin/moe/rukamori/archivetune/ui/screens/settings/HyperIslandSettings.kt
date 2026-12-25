/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package moe.rukamori.archivetune.ui.screens.settings

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.LocalPlayerAwareWindowInsets
import moe.rukamori.archivetune.R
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
import moe.rukamori.archivetune.ui.component.IconButton
import moe.rukamori.archivetune.ui.component.InfoLabel
import moe.rukamori.archivetune.ui.component.PreferenceEntry
import moe.rukamori.archivetune.ui.component.PreferenceGroup
import moe.rukamori.archivetune.ui.component.SwitchPreference
import moe.rukamori.archivetune.ui.utils.backToMain
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandEnvironment
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPlaybackCoordinator
import moe.rukamori.archivetune.utils.oem.hyperisland.HyperIslandPreferences
import moe.rukamori.archivetune.utils.rememberPreference

const val HyperIslandSettingsRoute = "settings/hyper_island"

@Composable
fun HyperIslandSettings(navController: NavController) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var deviceStatus by remember { mutableStateOf(HyperIslandEnvironment.inspect(context)) }
    LifecycleResumeEffect(Unit) {
        deviceStatus = HyperIslandEnvironment.inspect(context)
        onPauseOrDispose { }
    }

    val (enabled, onEnabledChange) = rememberPreference(HyperIslandEnabledKey, true)
    val (nowPlayingEnabled, onNowPlayingEnabledChange) = rememberPreference(HyperIslandNowPlayingEnabledKey, true)
    val (expandedLyricsEnabled, onExpandedLyricsEnabledChange) = rememberPreference(HyperIslandExpandedLyricsEnabledKey, true)
    val (animatedLyricsEnabled, onAnimatedLyricsEnabledChange) = rememberPreference(HyperIslandAnimatedLyricsEnabledKey, true)
    val (dynamicBackgroundEnabled, onDynamicBackgroundEnabledChange) =
        rememberPreference(HyperIslandDynamicBackgroundEnabledKey, true)
    val defaultReplaceMedia = remember(deviceStatus) { deviceStatus.isHyperOs || deviceStatus.isXiaomiDevice }
    val (replaceMediaNotif, onReplaceMediaNotifChange) =
        rememberPreference(HyperIslandReplaceMediaNotifKey, defaultReplaceMedia)
    val (showTranslation, onShowTranslationChange) = rememberPreference(HyperIslandShowTranslationKey, true)
    val (floatingWindowTap, onFloatingWindowTapChange) = rememberPreference(HyperIslandFloatingWindowTapKey, true)
    val (sleepTimerEnabled, onSleepTimerEnabledChange) = rememberPreference(HyperIslandSleepTimerEnabledKey, true)
    val (downloadsEnabled, onDownloadsEnabledChange) = rememberPreference(HyperIslandDownloadsEnabledKey, true)
    val (partyEnabled, onPartyEnabledChange) = rememberPreference(HyperIslandPartyEnabledKey, true)
    val (recognitionEnabled, onRecognitionEnabledChange) = rememberPreference(HyperIslandRecognitionEnabledKey, true)
    val (aiTasksEnabled, onAiTasksEnabledChange) = rememberPreference(HyperIslandAiTasksEnabledKey, true)
    val (lyricsBroadcastEnabled, onLyricsBroadcastEnabledChange) =
        rememberPreference(HyperIslandLyricsBroadcastEnabledKey, false)

    val statusHeadline =
        when {
            deviceStatus.canShowFocusNotifications -> stringResource(R.string.hyper_island_status_ready)
            deviceStatus.isHyperOs || deviceStatus.isXiaomiDevice ->
                stringResource(R.string.hyper_island_status_needs_toggle)
            deviceStatus.canPostPromotedNotifications ->
                stringResource(R.string.hyper_island_status_live_updates)
            else -> stringResource(R.string.hyper_island_status_fallback)
        }
    val environmentSummary =
        buildString {
            deviceStatus.hyperOsDisplayVersion?.let {
                append(it)
                append(" · ")
            }
            append("Android ${Build.VERSION.RELEASE}")
            if (deviceStatus.canShowFocusNotifications) {
                append(" · Focus enabled")
            } else if (deviceStatus.canPostPromotedNotifications) {
                append(" · Live Updates enabled")
            }
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.hyper_island_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = navController::navigateUp,
                        onLongClick = navController::backToMain,
                    ) {
                        Icon(
                            painterResource(R.drawable.arrow_back),
                            contentDescription = null,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            Modifier
                .padding(top = innerPadding.calculateTopPadding())
                .windowInsetsPadding(
                    LocalPlayerAwareWindowInsets.current.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                    ),
                ).verticalScroll(rememberScrollState())
                .padding(bottom = SettingsDimensions.ScreenBottomPadding),
        ) {
            InfoLabel("$statusHeadline ($environmentSummary)")

            PreferenceGroup(title = stringResource(R.string.general)) {
                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_enable)) },
                        description = stringResource(R.string.hyper_island_enable_desc),
                        icon = { Icon(painterResource(R.drawable.auto_awesome), null) },
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                    )
                }

                item {
                    PreferenceEntry(
                        title = { Text(stringResource(R.string.hyper_island_open_system_settings)) },
                        description = stringResource(R.string.hyper_island_open_system_settings_desc),
                        icon = { Icon(painterResource(R.drawable.tune), null) },
                        onClick = {
                            HyperIslandEnvironment.openHyperIslandNotificationSettings(context)
                        },
                    )
                }

                item {
                    PreferenceEntry(
                        title = { Text(stringResource(R.string.hyper_island_test_button)) },
                        description = stringResource(R.string.hyper_island_test_button_desc),
                        icon = { Icon(painterResource(R.drawable.play), null) },
                        isEnabled = enabled,
                        onClick = {
                            coroutineScope.launch {
                                val currentPrefs = HyperIslandPreferences.readCurrent(context)
                                HyperIslandPlaybackCoordinator.sendTestIsland(context, currentPrefs)
                                Toast
                                    .makeText(
                                        context,
                                        context.getString(R.string.hyper_island_test_sent),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            }
                        },
                    )
                }
            }

            PreferenceGroup(title = stringResource(R.string.hyper_island_section_playback)) {
                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_now_playing)) },
                        description = stringResource(R.string.hyper_island_now_playing_desc),
                        icon = { Icon(painterResource(R.drawable.music_note), null) },
                        checked = nowPlayingEnabled,
                        onCheckedChange = onNowPlayingEnabledChange,
                        isEnabled = enabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_expanded_lyrics)) },
                        description = stringResource(R.string.hyper_island_expanded_lyrics_desc),
                        icon = { Icon(painterResource(R.drawable.lyrics), null) },
                        checked = expandedLyricsEnabled,
                        onCheckedChange = onExpandedLyricsEnabledChange,
                        isEnabled = enabled && nowPlayingEnabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_animated_lyrics)) },
                        description = stringResource(R.string.hyper_island_animated_lyrics_desc),
                        icon = { Icon(painterResource(R.drawable.auto_awesome), null) },
                        checked = animatedLyricsEnabled,
                        onCheckedChange = onAnimatedLyricsEnabledChange,
                        isEnabled = enabled && nowPlayingEnabled && expandedLyricsEnabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_dynamic_background)) },
                        description = stringResource(R.string.hyper_island_dynamic_background_desc),
                        icon = { Icon(painterResource(R.drawable.discover_tune), null) },
                        checked = dynamicBackgroundEnabled,
                        onCheckedChange = onDynamicBackgroundEnabledChange,
                        isEnabled = enabled && nowPlayingEnabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_replace_media_notif)) },
                        description = stringResource(R.string.hyper_island_replace_media_notif_desc),
                        icon = { Icon(painterResource(R.drawable.tune), null) },
                        checked = replaceMediaNotif,
                        onCheckedChange = onReplaceMediaNotifChange,
                        isEnabled = enabled && nowPlayingEnabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_show_translation)) },
                        description = stringResource(R.string.hyper_island_show_translation_desc),
                        icon = { Icon(painterResource(R.drawable.lyrics), null) },
                        checked = showTranslation,
                        onCheckedChange = onShowTranslationChange,
                        isEnabled = enabled && nowPlayingEnabled && expandedLyricsEnabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_floating_window_tap)) },
                        description = stringResource(R.string.hyper_island_floating_window_tap_desc),
                        icon = { Icon(painterResource(R.drawable.queue_music), null) },
                        checked = floatingWindowTap,
                        onCheckedChange = onFloatingWindowTapChange,
                        isEnabled = enabled,
                    )
                }
            }

            PreferenceGroup(title = stringResource(R.string.hyper_island_section_activities)) {
                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_sleep_timer)) },
                        description = stringResource(R.string.hyper_island_sleep_timer_desc),
                        icon = { Icon(painterResource(R.drawable.bedtime), null) },
                        checked = sleepTimerEnabled,
                        onCheckedChange = onSleepTimerEnabledChange,
                        isEnabled = enabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_downloads)) },
                        description = stringResource(R.string.hyper_island_downloads_desc),
                        icon = { Icon(painterResource(R.drawable.download), null) },
                        checked = downloadsEnabled,
                        onCheckedChange = onDownloadsEnabledChange,
                        isEnabled = enabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_party)) },
                        description = stringResource(R.string.hyper_island_party_desc),
                        icon = { Icon(painterResource(R.drawable.multi_user), null) },
                        checked = partyEnabled,
                        onCheckedChange = onPartyEnabledChange,
                        isEnabled = enabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_recognition)) },
                        description = stringResource(R.string.hyper_island_recognition_desc),
                        icon = { Icon(painterResource(R.drawable.mic), null) },
                        checked = recognitionEnabled,
                        onCheckedChange = onRecognitionEnabledChange,
                        isEnabled = enabled,
                    )
                }

                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_ai_tasks)) },
                        description = stringResource(R.string.hyper_island_ai_tasks_desc),
                        icon = { Icon(painterResource(R.drawable.auto_awesome), null) },
                        checked = aiTasksEnabled,
                        onCheckedChange = onAiTasksEnabledChange,
                        isEnabled = enabled,
                    )
                }
            }

            PreferenceGroup(title = stringResource(R.string.hyper_island_section_compatibility)) {
                item {
                    SwitchPreference(
                        title = { Text(stringResource(R.string.hyper_island_lyrics_broadcast)) },
                        description = stringResource(R.string.hyper_island_lyrics_broadcast_desc),
                        icon = { Icon(painterResource(R.drawable.lyrics), null) },
                        checked = lyricsBroadcastEnabled,
                        onCheckedChange = onLyricsBroadcastEnabledChange,
                        isEnabled = enabled,
                    )
                }
            }
        }
    }
}
