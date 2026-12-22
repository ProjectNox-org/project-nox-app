package eu.kanade.presentation.more.settings.screen.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.tachiyomi.ui.player.settings.AdvancedPlayerPreferences
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.pref_mpv_conf
import tachiyomi.i18n.aniyomi.pref_mpv_input
import tachiyomi.i18n.aniyomi.pref_mpv_user_files
import tachiyomi.i18n.aniyomi.pref_mpv_user_files_summary
import tachiyomi.i18n.aniyomi.pref_player_advanced
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object PlayerSettingsAdvancedScreen : SearchableSettings {
    private fun readResolve(): Any = PlayerSettingsAdvancedScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = AYMR.strings.pref_player_advanced

    @Composable
    override fun getPreferences(): List<Preference> {
        val advancedPlayerPreferences = remember { Injekt.get<AdvancedPlayerPreferences>() }
        val scope = rememberCoroutineScope()
        val context = LocalContext.current

        val enableUserFiles = advancedPlayerPreferences.mpvUserFiles()
        val mpvConf = advancedPlayerPreferences.mpvConf()
        val mpvInput = advancedPlayerPreferences.mpvInput()

        return listOf(
            Preference.PreferenceItem.SwitchPreference(
                preference = enableUserFiles,
                title = stringResource(AYMR.strings.pref_mpv_user_files),
                subtitle = stringResource(AYMR.strings.pref_mpv_user_files_summary),
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = mpvConf,
                title = stringResource(AYMR.strings.pref_mpv_conf),
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = mpvInput,
                title = stringResource(AYMR.strings.pref_mpv_input),
            ),
        )
    }
}
