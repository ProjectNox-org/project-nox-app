package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.tg_auth_title
import tachiyomi.i18n.tg_ext_badge_active
import tachiyomi.i18n.tg_ext_badge_ready
import tachiyomi.i18n.tg_ext_open_manager_short

object SettingsTelegramExtensionScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.tg_ext_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<TelegramPreferences>() }
        val extManager = remember { Injekt.get<TelegramExtensionManager>() }
        val navigator = LocalNavigator.currentOrThrow
        var showSharedAuthDialog by remember { mutableStateOf(false) }
        val channelsRaw by preferences.extensionChannelsJson.collectAsState()
        val hasChannels = remember(channelsRaw) { channelsRaw.trim().let { it.isNotEmpty() && it != "[]" } }

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_view_tutorial),
            ) {
                NoxExclusiveHeroCard(
                    icon = Icons.Outlined.Forum,
                    title = stringResource(MR.strings.tg_ext_tutorial_banner_title),
                    subtitle = stringResource(MR.strings.tg_ext_tutorial_banner_subtitle),
                    badgeText = if (hasChannels) {
                        stringResource(MR.strings.tg_ext_badge_active)
                    } else {
                        stringResource(MR.strings.tg_ext_badge_ready)
                    },
                    badgeActive = hasChannels,
                    primaryActionLabel = stringResource(MR.strings.tg_ext_open_manager_short),
                    onPrimaryAction = { navigator.push(TelegramExtensionScreen()) },
                    onOpenTutorial = {
                        navigator.push(NoxExclusiveTutorialScreen(NoxExclusiveTutorialTopic.TELEGRAM_EXTENSION))
                    },
                )
            },
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_auth_title),
            ) {
                TelegramSharedAccountCard(
                    manager = extManager,
                    contextMode = TelegramAuthUiContext.EXTENSION,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    onOpenAuthDialog = { showSharedAuthDialog = true },
                )
                if (showSharedAuthDialog) {
                    TelegramSharedAuthDialog(
                        manager = extManager,
                        onDismiss = { showSharedAuthDialog = false },
                    )
                }
            },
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
                    extManager.clearCache()
                },
            ),
        )
    }
}
