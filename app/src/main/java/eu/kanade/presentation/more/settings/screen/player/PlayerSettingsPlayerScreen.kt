package eu.kanade.presentation.more.settings.screen.player

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import eu.kanade.core.preference.asState
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.tachiyomi.ui.player.PlayerOrientation
import eu.kanade.tachiyomi.ui.player.settings.PlayerPreferences
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.player_pref_switch_on_failure
import tachiyomi.i18n.aniyomi.pref_always_use_external_player
import tachiyomi.i18n.aniyomi.pref_category_controls
import tachiyomi.i18n.aniyomi.pref_category_external_player
import tachiyomi.i18n.aniyomi.pref_category_intro_skip
import tachiyomi.i18n.aniyomi.pref_category_pip
import tachiyomi.i18n.aniyomi.pref_category_player_aniskip_info
import tachiyomi.i18n.aniyomi.pref_category_player_orientation
import tachiyomi.i18n.aniyomi.pref_controls_allow_gestures_in_panels
import tachiyomi.i18n.aniyomi.pref_controls_display_volume_percentage
import tachiyomi.i18n.aniyomi.pref_controls_show_chapter_indicator
import tachiyomi.i18n.aniyomi.pref_controls_show_chapter_indicator_info
import tachiyomi.i18n.aniyomi.pref_controls_show_loading
import tachiyomi.i18n.aniyomi.pref_create_folder_per_anime
import tachiyomi.i18n.aniyomi.pref_disable_aniskip_chapter
import tachiyomi.i18n.aniyomi.pref_enable_aniskip
import tachiyomi.i18n.aniyomi.pref_enable_auto_skip_ani_skip
import tachiyomi.i18n.aniyomi.pref_enable_intro_skip
import tachiyomi.i18n.aniyomi.pref_enable_netflix_style_aniskip
import tachiyomi.i18n.aniyomi.pref_enable_pip
import tachiyomi.i18n.aniyomi.pref_external_player_preference
import tachiyomi.i18n.aniyomi.pref_hosters
import tachiyomi.i18n.aniyomi.pref_hosters_show_empty
import tachiyomi.i18n.aniyomi.pref_hosters_show_failure
import tachiyomi.i18n.aniyomi.pref_panel_opacity
import tachiyomi.i18n.aniyomi.pref_pip_episode_toasts
import tachiyomi.i18n.aniyomi.pref_pip_on_exit
import tachiyomi.i18n.aniyomi.pref_pip_replace_with_previous
import tachiyomi.i18n.aniyomi.pref_player_fullscreen
import tachiyomi.i18n.aniyomi.pref_player_hide_controls
import tachiyomi.i18n.aniyomi.pref_player_internal
import tachiyomi.i18n.aniyomi.pref_player_time_to_disappear
import tachiyomi.i18n.aniyomi.pref_player_time_to_disappear_summary
import tachiyomi.i18n.aniyomi.pref_preserve_watching_position
import tachiyomi.i18n.aniyomi.pref_progress_100
import tachiyomi.i18n.aniyomi.pref_progress_70
import tachiyomi.i18n.aniyomi.pref_progress_75
import tachiyomi.i18n.aniyomi.pref_progress_80
import tachiyomi.i18n.aniyomi.pref_progress_85
import tachiyomi.i18n.aniyomi.pref_progress_90
import tachiyomi.i18n.aniyomi.pref_progress_95
import tachiyomi.i18n.aniyomi.pref_progress_mark_as_seen
import tachiyomi.i18n.aniyomi.pref_reduce_motion
import tachiyomi.i18n.aniyomi.pref_remember_brightness
import tachiyomi.i18n.aniyomi.pref_remember_volume
import tachiyomi.i18n.aniyomi.pref_show_system_bar
import tachiyomi.i18n.aniyomi.pref_skip_dupe_episodes
import tachiyomi.i18n.aniyomi.pref_skip_filtered_episodes
import tachiyomi.i18n.aniyomi.pref_skip_seen_episodes
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_10
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_5
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_6
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_7
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_8
import tachiyomi.i18n.aniyomi.pref_waiting_time_aniskip_9
import tachiyomi.i18n.none
import tachiyomi.i18n.pref_category_display
import tachiyomi.i18n.pref_create_folder_per_manga_summary
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat

object PlayerSettingsPlayerScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = PlayerSettingsPlayerScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = AYMR.strings.pref_player_internal

    @Composable
    override fun getPreferences(): List<Preference> {
        val playerPreferences = remember { Injekt.get<PlayerPreferences>() }
        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val context = LocalContext.current
        val deviceSupportsPip = remember {
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        }

        return listOfNotNull(
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.progressPreference(),
                entries = persistentMapOf(
                    1.00F to stringResource(AYMR.strings.pref_progress_100),
                    0.95F to stringResource(AYMR.strings.pref_progress_95),
                    0.90F to stringResource(AYMR.strings.pref_progress_90),
                    0.85F to stringResource(AYMR.strings.pref_progress_85),
                    0.80F to stringResource(AYMR.strings.pref_progress_80),
                    0.75F to stringResource(AYMR.strings.pref_progress_75),
                    0.70F to stringResource(AYMR.strings.pref_progress_70),
                ),
                title = stringResource(AYMR.strings.pref_progress_mark_as_seen),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = playerPreferences.preserveWatchingPosition(),
                title = stringResource(AYMR.strings.pref_preserve_watching_position),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = playerPreferences.switchOnFailure(),
                title = stringResource(AYMR.strings.player_pref_switch_on_failure),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.defaultPlayerOrientationType(),
                entries = PlayerOrientation.entries.associateWith {
                    stringResource(it.titleRes)
                }.toPersistentMap(),
                title = stringResource(AYMR.strings.pref_category_player_orientation),
            ),
            getControlsGroup(playerPreferences = playerPreferences),
            getHosterGroup(playerPreferences = playerPreferences),
            getDisplayGroup(playerPreferences = playerPreferences),
            getIntroSkipGroup(playerPreferences = playerPreferences),
            if (deviceSupportsPip) getPipGroup(playerPreferences = playerPreferences) else null,
            getExternalPlayerGroup(
                playerPreferences = playerPreferences,
                basePreferences = basePreferences,
            ),
        )
    }

    @Composable
    private fun getControlsGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val allowGestures = playerPreferences.allowGestures()
        val showLoading = playerPreferences.showLoadingCircle()
        val showChapter = playerPreferences.showCurrentChapter()
        val rememberPlayerBrightness = playerPreferences.rememberPlayerBrightness()
        val rememberPlayerVolume = playerPreferences.rememberPlayerVolume()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_controls),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = allowGestures,
                    title = stringResource(AYMR.strings.pref_controls_allow_gestures_in_panels),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showLoading,
                    title = stringResource(AYMR.strings.pref_controls_show_loading),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showChapter,
                    title = stringResource(AYMR.strings.pref_controls_show_chapter_indicator),
                    subtitle = stringResource(AYMR.strings.pref_controls_show_chapter_indicator_info),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rememberPlayerBrightness,
                    title = stringResource(AYMR.strings.pref_remember_brightness),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rememberPlayerVolume,
                    title = stringResource(AYMR.strings.pref_remember_volume),
                ),
                // KMK -->
                Preference.PreferenceItem.SwitchPreference(
                    preference = playerPreferences.skipSeen(),
                    title = stringResource(AYMR.strings.pref_skip_seen_episodes),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = playerPreferences.skipFiltered(),
                    title = stringResource(AYMR.strings.pref_skip_filtered_episodes),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = playerPreferences.skipDupe(),
                    title = stringResource(AYMR.strings.pref_skip_dupe_episodes),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = playerPreferences.folderPerAnime(),
                    title = stringResource(AYMR.strings.pref_create_folder_per_anime),
                    subtitle = stringResource(MR.strings.pref_create_folder_per_manga_summary),
                ),
                // KMK <--
            ),
        )
    }

    @Composable
    private fun getHosterGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val showFailure = playerPreferences.showFailedHosters()
        val showEmpty = playerPreferences.showEmptyHosters()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_hosters),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = showFailure,
                    title = stringResource(AYMR.strings.pref_hosters_show_failure),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showEmpty,
                    title = stringResource(AYMR.strings.pref_hosters_show_empty),
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val fullScreen = playerPreferences.playerFullscreen()
        val hideControls = playerPreferences.hideControls()
        val displayVol = playerPreferences.displayVolPer()
        val showSystemBar = playerPreferences.showSystemStatusBar()
        val reduceMotion = playerPreferences.reduceMotion()
        val hideTime = playerPreferences.playerTimeToDisappear()

        val panelOpacityPref = playerPreferences.panelOpacity()
        val panelOpacity by panelOpacityPref.collectAsState()
        val numberFormat = remember { NumberFormat.getPercentInstance() }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = fullScreen,
                    title = stringResource(AYMR.strings.pref_player_fullscreen),
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = hideControls,
                    title = stringResource(AYMR.strings.pref_player_hide_controls),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = displayVol,
                    title = stringResource(AYMR.strings.pref_controls_display_volume_percentage),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showSystemBar,
                    title = stringResource(AYMR.strings.pref_show_system_bar),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = reduceMotion,
                    title = stringResource(AYMR.strings.pref_reduce_motion),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = hideTime,
                    entries = listOf(500, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000).associateWith {
                        stringResource(AYMR.strings.pref_player_time_to_disappear_summary, it)
                    }.toPersistentMap(),
                    title = stringResource(AYMR.strings.pref_player_time_to_disappear),
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = panelOpacity,
                    valueRange = 0..100,
                    steps = 0,
                    title = stringResource(AYMR.strings.pref_panel_opacity),
                    valueString = numberFormat.format(panelOpacity / 100f),
                    onValueChanged = { panelOpacityPref.set(it) },
                ),
            ),
        )
    }

    @Composable
    private fun getIntroSkipGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val enableSkipIntro = playerPreferences.enableSkipIntro()
        val isIntroSkipEnabled by enableSkipIntro.collectAsState()

        val enableAutoAniSkip = playerPreferences.autoSkipIntro()
        val enableNetflixAniSkip = playerPreferences.enableNetflixStyleIntroSkip()
        val waitingTimeAniSkip = playerPreferences.waitingTimeIntroSkip()

        // AniSkip
        val enableAniSkip = playerPreferences.aniSkipEnabled()
        val disableAniSkipChapters = playerPreferences.disableAniSkipOnChapters()
        val isAniSkipEnabled by enableAniSkip.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_intro_skip),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableSkipIntro,
                    title = stringResource(AYMR.strings.pref_enable_intro_skip),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableAutoAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_auto_skip_ani_skip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableNetflixAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_netflix_style_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = waitingTimeAniSkip,
                    entries = persistentMapOf(
                        5 to stringResource(AYMR.strings.pref_waiting_time_aniskip_5),
                        6 to stringResource(AYMR.strings.pref_waiting_time_aniskip_6),
                        7 to stringResource(AYMR.strings.pref_waiting_time_aniskip_7),
                        8 to stringResource(AYMR.strings.pref_waiting_time_aniskip_8),
                        9 to stringResource(AYMR.strings.pref_waiting_time_aniskip_9),
                        10 to stringResource(AYMR.strings.pref_waiting_time_aniskip_10),
                    ),
                    title = stringResource(AYMR.strings.pref_waiting_time_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = disableAniSkipChapters,
                    title = stringResource(AYMR.strings.pref_disable_aniskip_chapter),
                    enabled = isIntroSkipEnabled && isAniSkipEnabled,
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(AYMR.strings.pref_category_player_aniskip_info),
                ),
            ),
        )
    }

    @Composable
    private fun getPipGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val enablePip = playerPreferences.enablePip()
        val pipEpisodeToasts = playerPreferences.pipEpisodeToasts()
        val pipOnExit = playerPreferences.pipOnExit()
        val pipReplaceWithPrevious = playerPreferences.pipReplaceWithPrevious()

        val isPipEnabled by enablePip.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_pip),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = enablePip,
                    title = stringResource(AYMR.strings.pref_enable_pip),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pipEpisodeToasts,
                    title = stringResource(AYMR.strings.pref_pip_episode_toasts),
                    enabled = isPipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pipOnExit,
                    title = stringResource(AYMR.strings.pref_pip_on_exit),
                    enabled = isPipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pipReplaceWithPrevious,
                    title = stringResource(AYMR.strings.pref_pip_replace_with_previous),
                    enabled = isPipEnabled,
                ),
            ),
        )
    }

    @Composable
    private fun getExternalPlayerGroup(
        playerPreferences: PlayerPreferences,
        basePreferences: BasePreferences,
    ): Preference.PreferenceGroup {
        val alwaysUseExternalPlayer = playerPreferences.alwaysUseExternalPlayer()
        val externalPlayerPreference = playerPreferences.externalPlayerPreference()

        val pm = basePreferences.context.packageManager
        val detectedPackages = externalPlayers.filter { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        }

        val packageNamesMap: Map<String, String> = detectedPackages.associateWith { pkg ->
            runCatching {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(appInfo).toString()
            }.getOrDefault(pkg)
        }

        val noneLabel = stringResource(MR.strings.none)

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_external_player),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = alwaysUseExternalPlayer,
                    title = stringResource(AYMR.strings.pref_always_use_external_player),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = externalPlayerPreference,
                    entries = (mapOf("" to noneLabel) + packageNamesMap).toPersistentMap(),
                    title = stringResource(AYMR.strings.pref_external_player_preference),
                    onValueChanged = { pkg ->
                        alwaysUseExternalPlayer.set(pkg.isNotBlank())
                        true
                    },
                ),
            ),
        )
    }
}

val externalPlayers = listOf(
    "org.videolan.vlc",
    "org.videolan.vlc.debug",
    "is.xyz.mpv",
    "live.mehiz.mpvkt",
    "live.mehiz.mpvkt.preview",
    "com.brouken.player",
    "dev.anilbeesetti.nextplayer",
    "com.mxtech.videoplayer.ad",
    "com.mxtech.videoplayer.pro",
)
