package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode
import eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode
import eu.kanade.tachiyomi.data.telegram.TelegramUploadNaming
import eu.kanade.tachiyomi.data.telegram.TelegramUploadNamingMode
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.launch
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
import tachiyomi.i18n.pref_tg_naming_auto
import tachiyomi.i18n.pref_tg_naming_custom
import tachiyomi.i18n.pref_tg_naming_custom_subtitle
import tachiyomi.i18n.pref_tg_naming_custom_title
import tachiyomi.i18n.pref_tg_naming_preserve
import tachiyomi.i18n.pref_tg_upload_naming
import tachiyomi.i18n.tg_auth_title
import tachiyomi.i18n.tg_cloud_advanced_settings
import tachiyomi.i18n.tg_cloud_advanced_toggle_hide
import tachiyomi.i18n.tg_cloud_advanced_toggle_show
import tachiyomi.i18n.tg_cloud_forum_topics_badge
import tachiyomi.i18n.tg_cloud_manage_collection_fallback
import tachiyomi.i18n.tg_cloud_sample_filename
import tachiyomi.i18n.tg_cloud_topic_mode_manual
import tachiyomi.i18n.tg_cloud_topic_mode_media
import tachiyomi.i18n.tg_cloud_topic_mode_work
import tachiyomi.i18n.tg_cloud_topic_organize_title
import tachiyomi.i18n.tg_cloud_translate_mode_auto
import tachiyomi.i18n.tg_cloud_translate_mode_both
import tachiyomi.i18n.tg_cloud_translate_mode_original
import tachiyomi.i18n.tg_cloud_translate_mode_translated
import tachiyomi.i18n.tg_cloud_translate_upload_mode_title
import tachiyomi.i18n.tg_cloud_work_dests_title_plain

object SettingsTelegramCloudScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_telegram_cloud

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<TelegramPreferences>() }
        val extManager = remember { Injekt.get<TelegramExtensionManager>() }
        val cloudManager = remember { Injekt.get<TelegramCloudManager>() }
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        var showSharedAuthDialog by remember { mutableStateOf(false) }
        var showAdvanced by rememberSaveable { mutableStateOf(false) }
        val namingModeRaw by preferences.cloudUploadNamingMode.prefCollectAsState()
        val namingTemplate by preferences.cloudUploadNamingTemplate.prefCollectAsState()
        val topicsRaw by preferences.cloudKnownTopicsJson.prefCollectAsState()
        val isForum by preferences.cloudChatIsForum.prefCollectAsState()
        val chatTitle by preferences.cloudChatTitle.prefCollectAsState()
        val topicCount = remember(topicsRaw) {
            TelegramCloudDestination.loadKnownTopics(preferences).size
        }
        val sampleChapterName = stringResource(MR.strings.tg_cloud_sample_filename)
        val previewFilename = remember(namingModeRaw, namingTemplate, sampleChapterName) {
            TelegramUploadNaming.buildCleanFilename(
                mode = TelegramUploadNamingMode.fromPref(namingModeRaw),
                customTemplate = namingTemplate,
                originalName = sampleChapterName,
                mangaTitle = "Solo Leveling: Arise",
                chapterName = "12",
                volume = "Vol. 02",
                lang = "en",
                fallbackExtension = "cbz",
            )
        }

        val coreItems = listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_cloud_wizard_title),
            ) {
                TelegramCloudAssistantCard(
                    preferences = preferences,
                    onOpenTutorial = {
                        navigator.push(NoxExclusiveTutorialScreen(NoxExclusiveTutorialTopic.TELEGRAM_CLOUD))
                    },
                    onOpenManager = {
                        navigator.push(TelegramCloudManagerScreen())
                    },
                    showTechnicalActions = showAdvanced,
                )
            },
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_auth_title),
            ) {
                TelegramSharedAccountCard(
                    manager = extManager,
                    contextMode = TelegramAuthUiContext.CLOUD,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    onOpenAuthDialog = { showSharedAuthDialog = true },
                    onAuthenticated = {
                        val configuredChat = preferences.chatId.get().trim()
                        if (configuredChat.isNotBlank()) {
                            scope.launch {
                                cloudManager.discoverForumTopicsWithStatus(rawChatId = configuredChat)
                            }
                        }
                    },
                )
                if (showSharedAuthDialog) {
                    TelegramSharedAuthDialog(
                        manager = extManager,
                        onDismiss = { showSharedAuthDialog = false },
                        onAuthenticated = {
                            val configuredChat = preferences.chatId.get().trim()
                            if (configuredChat.isNotBlank()) {
                                scope.launch {
                                    cloudManager.discoverForumTopicsWithStatus(rawChatId = configuredChat)
                                }
                            }
                        },
                    )
                }
            },
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.enableTelegramCloud,
                title = stringResource(MR.strings.pref_enable_telegram_cloud),
                subtitle = stringResource(MR.strings.pref_enable_telegram_cloud_summary),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = preferences.cloudTranslationUploadMode,
                title = stringResource(MR.strings.tg_cloud_translate_upload_mode_title),
                entries = persistentMapOf(
                    TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO.name to stringResource(MR.strings.tg_cloud_translate_mode_auto),
                    TelegramTranslationUploadMode.TRANSLATED.name to stringResource(MR.strings.tg_cloud_translate_mode_translated),
                    TelegramTranslationUploadMode.ORIGINAL.name to stringResource(MR.strings.tg_cloud_translate_mode_original),
                    TelegramTranslationUploadMode.BOTH.name to stringResource(MR.strings.tg_cloud_translate_mode_both),
                ),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = preferences.cloudTopicOrganizeMode,
                title = stringResource(MR.strings.tg_cloud_topic_organize_title),
                entries = persistentMapOf(
                    TelegramTopicOrganizeMode.AUTO_BY_WORK.name to stringResource(MR.strings.tg_cloud_topic_mode_work),
                    TelegramTopicOrganizeMode.AUTO_BY_MEDIA.name to stringResource(MR.strings.tg_cloud_topic_mode_media),
                    TelegramTopicOrganizeMode.MANUAL.name to stringResource(MR.strings.tg_cloud_topic_mode_manual),
                ),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.deleteLocalAfterUpload,
                title = stringResource(MR.strings.pref_telegram_delete_local),
                subtitle = stringResource(MR.strings.tg_cloud_delete_local_safe_summary),
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_telegram_cloud_manager),
                subtitle = buildString {
                    if (chatTitle.isNotBlank()) {
                        append(chatTitle)
                    } else {
                        append(stringResource(MR.strings.tg_cloud_manage_collection_fallback))
                    }
                    if (isForum) {
                        append(" • ")
                        append(stringResource(MR.strings.tg_cloud_forum_topics_badge, topicCount))
                    }
                },
                onClick = {
                    navigator.push(TelegramCloudManagerScreen())
                },
            ),
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_cloud_advanced_settings),
            ) {
                OutlinedButton(
                    onClick = { showAdvanced = !showAdvanced },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (showAdvanced) {
                                MR.strings.tg_cloud_advanced_toggle_hide
                            } else {
                                MR.strings.tg_cloud_advanced_toggle_show
                            },
                        ),
                    )
                }
            },
        )

        if (!showAdvanced) return coreItems

        return coreItems + listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tg_cloud_work_dests_title_plain),
            ) {
                TelegramWorkDestinationsCard(preferences = preferences)
            },
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.tg_cloud_advanced_settings),
                preferenceItems = persistentListOf(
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
                        title = stringResource(MR.strings.pref_tg_upload_naming),
                        entries = persistentMapOf(
                            TelegramUploadNamingMode.PRESERVE_ORIGINAL.name to stringResource(MR.strings.pref_tg_naming_preserve),
                            TelegramUploadNamingMode.AUTO_ORGANIZED.name to stringResource(MR.strings.pref_tg_naming_auto),
                            TelegramUploadNamingMode.CUSTOM_TEMPLATE.name to stringResource(MR.strings.pref_tg_naming_custom),
                        ),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.cloudUploadNamingTemplate,
                        title = stringResource(MR.strings.pref_tg_naming_custom_title),
                        subtitle = stringResource(MR.strings.pref_tg_naming_custom_subtitle, previewFilename),
                        enabled = namingModeRaw == TelegramUploadNamingMode.CUSTOM_TEMPLATE.name,
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_telegram_drive),
                        subtitle = stringResource(MR.strings.pref_telegram_drive_summary),
                        onClick = {
                            navigator.push(SettingsTelegramDriveScreen())
                        },
                    ),
                ),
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
