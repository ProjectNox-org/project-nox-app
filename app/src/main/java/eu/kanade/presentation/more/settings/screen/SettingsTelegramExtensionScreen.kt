package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.tg_ext_clear_cache
import tachiyomi.i18n.tg_ext_clear_cache_summary
import tachiyomi.i18n.tg_ext_mode_auto
import tachiyomi.i18n.tg_ext_mode_multi
import tachiyomi.i18n.tg_ext_mode_single
import tachiyomi.i18n.tg_ext_open_manager
import tachiyomi.i18n.tg_ext_open_manager_summary
import tachiyomi.i18n.tg_ext_organize_mode
import tachiyomi.i18n.tg_ext_title
import tachiyomi.i18n.tg_ext_tutorial_banner_subtitle
import tachiyomi.i18n.tg_ext_tutorial_banner_title
import tachiyomi.i18n.tg_ext_wifi_only
import tachiyomi.i18n.tg_view_tutorial
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsTelegramExtensionScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.tg_ext_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<TelegramPreferences>() }
        val navigator = LocalNavigator.currentOrThrow

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_view_tutorial),
            ) {
                TelegramTutorialBanner(
                    title = stringResource(MR.strings.tg_ext_tutorial_banner_title),
                    subtitle = stringResource(MR.strings.tg_ext_tutorial_banner_subtitle),
                    onViewTutorial = {
                        navigator.push(TelegramHelpScreen(TelegramHelpTopic.EXTENSION))
                    },
                )
            },
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.tg_ext_open_manager),
                subtitle = stringResource(MR.strings.tg_ext_open_manager_summary),
                onClick = {
                    navigator.push(TelegramExtensionScreen())
                },
            ),
            Preference.PreferenceItem.ListPreference(
                preference = preferences.extensionOrganizeMode,
                entries = persistentMapOf(
                    "AUTO" to stringResource(MR.strings.tg_ext_mode_auto),
                    "SINGLE_WORK" to stringResource(MR.strings.tg_ext_mode_single),
                    "MULTI_WORK" to stringResource(MR.strings.tg_ext_mode_multi),
                ),
                title = stringResource(MR.strings.tg_ext_organize_mode),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.extensionWifiOnly,
                title = stringResource(MR.strings.tg_ext_wifi_only),
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.tg_ext_clear_cache),
                subtitle = stringResource(MR.strings.tg_ext_clear_cache_summary),
                onClick = {
                    Injekt.get<TelegramExtensionManager>().clearCache()
                },
            ),
        )
    }
}
