package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.data.telegram.TelegramUploadNaming
import eu.kanade.tachiyomi.data.telegram.TelegramUploadNamingMode
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.pref_enable_telegram_cloud
import tachiyomi.i18n.pref_enable_telegram_cloud_summary
import tachiyomi.i18n.pref_telegram_auto_sync_local_source
import tachiyomi.i18n.pref_telegram_auto_sync_local_source_summary
import tachiyomi.i18n.pref_telegram_bot_token
import tachiyomi.i18n.pref_telegram_bot_token_summary
import tachiyomi.i18n.pref_telegram_chat_id
import tachiyomi.i18n.pref_telegram_chat_id_summary
import tachiyomi.i18n.pref_telegram_cloud
import tachiyomi.i18n.pref_telegram_cloud_manager
import tachiyomi.i18n.pref_telegram_delete_local
import tachiyomi.i18n.pref_telegram_drive
import tachiyomi.i18n.pref_telegram_drive_summary
import tachiyomi.i18n.pref_telegram_restore_to_local_source
import tachiyomi.i18n.pref_telegram_restore_to_local_source_summary
import tachiyomi.i18n.tg_cloud_delete_local_safe_summary
import tachiyomi.i18n.tg_cloud_wizard_title
import tachiyomi.i18n.tg_view_tutorial
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.util.collectAsState as prefCollectAsState

object SettingsTelegramCloudScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_telegram_cloud

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<TelegramPreferences>() }
        val navigator = LocalNavigator.currentOrThrow
        val namingModeRaw by preferences.cloudUploadNamingMode.prefCollectAsState()
        val namingTemplate by preferences.cloudUploadNamingTemplate.prefCollectAsState()
        val previewFilename = remember(namingModeRaw, namingTemplate) {
            TelegramUploadNaming.buildCleanFilename(
                mode = TelegramUploadNamingMode.fromPref(namingModeRaw),
                customTemplate = namingTemplate,
                originalName = "Capitulo_012_Versao_Final.cbz",
                mangaTitle = "Solo Leveling: Arise",
                chapterName = "Capítulo 12",
                volume = "Vol. 02",
                lang = "pt-BR",
                fallbackExtension = "cbz",
            )
        }

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_cloud_wizard_title),
            ) {
                TelegramCloudAssistantCard(
                    preferences = preferences,
                    onOpenTutorial = {
                        navigator.push(TelegramHelpScreen(TelegramHelpTopic.CLOUD))
                    },
                )
            },
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.enableTelegramCloud,
                title = stringResource(MR.strings.pref_enable_telegram_cloud),
                subtitle = stringResource(MR.strings.pref_enable_telegram_cloud_summary),
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = preferences.botToken,
                title = stringResource(MR.strings.pref_telegram_bot_token),
                subtitle = stringResource(MR.strings.pref_telegram_bot_token_summary),
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = preferences.chatId,
                title = stringResource(MR.strings.pref_telegram_chat_id),
                subtitle = stringResource(MR.strings.pref_telegram_chat_id_summary),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.deleteLocalAfterUpload,
                title = stringResource(MR.strings.pref_telegram_delete_local),
                subtitle = stringResource(MR.strings.tg_cloud_delete_local_safe_summary),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.autoSyncLocalSourceToCloud,
                title = stringResource(MR.strings.pref_telegram_auto_sync_local_source),
                subtitle = stringResource(MR.strings.pref_telegram_auto_sync_local_source_summary),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.restoreToLocalSource,
                title = stringResource(MR.strings.pref_telegram_restore_to_local_source),
                subtitle = stringResource(MR.strings.pref_telegram_restore_to_local_source_summary),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = preferences.cloudUploadNamingMode,
                title = "Nomenclatura dos arquivos enviados",
                entries = persistentMapOf(
                    TelegramUploadNamingMode.PRESERVE_ORIGINAL.name to
                        "Preservar nome original limpo (sem prefixos técnicos)",
                    TelegramUploadNamingMode.AUTO_ORGANIZED.name to "Organizado automático ({obra} - {capítulo}.{ext})",
                    TelegramUploadNamingMode.CUSTOM_TEMPLATE.name to "Modelo personalizado",
                ),
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = preferences.cloudUploadNamingTemplate,
                title = "Modelo personalizado de arquivo",
                subtitle = "Tags: {title}, {chapter}, {volume}, {lang}, {ext} • Prévia: $previewFilename",
                enabled = namingModeRaw == TelegramUploadNamingMode.CUSTOM_TEMPLATE.name,
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_telegram_cloud_manager),
                subtitle = "Prévia atual do arquivo no Telegram: $previewFilename",
                onClick = {
                    navigator.push(TelegramCloudManagerScreen())
                },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_telegram_drive),
                subtitle = stringResource(MR.strings.pref_telegram_drive_summary),
                onClick = {
                    navigator.push(SettingsTelegramDriveScreen())
                },
            ),
        )
    }
}

@Composable
internal fun TelegramTutorialBanner(
    title: String,
    subtitle: String,
    onViewTutorial: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = onViewTutorial,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(MR.strings.tg_view_tutorial))
            }
        }
    }
}
