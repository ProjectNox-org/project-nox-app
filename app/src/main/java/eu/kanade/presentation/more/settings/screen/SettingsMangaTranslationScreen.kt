package eu.kanade.presentation.more.settings.screen

import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState as collectFlowAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.translation.recognizer.OcrModelManager
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.translation.TranslationConcurrencyController
import eu.kanade.translation.TranslationQueueStore
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.recognizer.OcrEngineCatalog
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.online.PcServerConnection
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import eu.kanade.translation.translator.TranslationNetworkHelper
import eu.kanade.translation.translator.TranslatorEngineCatalog
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import tachiyomi.core.common.preference.Preference as PreferenceData
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.dialog_action_tutorial
import tachiyomi.i18n.at.language_auto
import tachiyomi.i18n.at.language_chinese
import tachiyomi.i18n.at.language_english
import tachiyomi.i18n.at.language_japanese
import tachiyomi.i18n.at.language_korean
import tachiyomi.i18n.at.pref_allow_paid_fallback
import tachiyomi.i18n.at.pref_allow_paid_fallback_sub
import tachiyomi.i18n.at.pref_auto_translate_charging
import tachiyomi.i18n.at.pref_auto_translate_charging_sub
import tachiyomi.i18n.at.pref_auto_translate_download
import tachiyomi.i18n.at.pref_auto_translate_download_sub
import tachiyomi.i18n.at.pref_auto_translate_parallel
import tachiyomi.i18n.at.pref_auto_translate_parallel_1
import tachiyomi.i18n.at.pref_auto_translate_parallel_10
import tachiyomi.i18n.at.pref_auto_translate_parallel_12
import tachiyomi.i18n.at.pref_auto_translate_parallel_2
import tachiyomi.i18n.at.pref_auto_translate_parallel_3
import tachiyomi.i18n.at.pref_auto_translate_parallel_4
import tachiyomi.i18n.at.pref_auto_translate_parallel_5
import tachiyomi.i18n.at.pref_auto_translate_parallel_6
import tachiyomi.i18n.at.pref_auto_translate_parallel_8
import tachiyomi.i18n.at.pref_auto_translate_parallel_auto
import tachiyomi.i18n.at.pref_auto_translate_queue_status
import tachiyomi.i18n.at.pref_auto_translate_sources
import tachiyomi.i18n.at.pref_auto_translate_wifi
import tachiyomi.i18n.at.pref_auto_translate_wifi_sub
import tachiyomi.i18n.at.pref_balloon_contour_fitting
import tachiyomi.i18n.at.pref_balloon_contour_fitting_sub
import tachiyomi.i18n.at.pref_engine_max_output
import tachiyomi.i18n.at.pref_engine_temperature
import tachiyomi.i18n.at.pref_group_advanced
import tachiyomi.i18n.at.pref_group_download_auto_translate
import tachiyomi.i18n.at.pref_group_engine
import tachiyomi.i18n.at.pref_group_layout_inpaint
import tachiyomi.i18n.at.pref_group_ocr
import tachiyomi.i18n.at.pref_group_offline_fallback
import tachiyomi.i18n.at.pref_group_setup
import tachiyomi.i18n.at.pref_hybrid_inpainting
import tachiyomi.i18n.at.pref_hybrid_inpainting_sub
import tachiyomi.i18n.at.pref_inpainter_aot_sub
import tachiyomi.i18n.at.pref_inpainter_aot_title
import tachiyomi.i18n.at.pref_manga_translation_title
import tachiyomi.i18n.at.pref_ocr_active_engine
import tachiyomi.i18n.at.pref_ocr_azure_endpoint
import tachiyomi.i18n.at.pref_ocr_azure_key
import tachiyomi.i18n.at.pref_ocr_custom_endpoint
import tachiyomi.i18n.at.pref_ocr_custom_key
import tachiyomi.i18n.at.pref_ocr_custom_model
import tachiyomi.i18n.at.pref_ocr_gemini_key
import tachiyomi.i18n.at.pref_ocr_gemini_model
import tachiyomi.i18n.at.pref_ocr_google_vision_key
import tachiyomi.i18n.at.pref_ocr_google_vision_key_sub
import tachiyomi.i18n.at.pref_ocr_order_auto
import tachiyomi.i18n.at.pref_ocr_order_ltr
import tachiyomi.i18n.at.pref_ocr_order_rtl
import tachiyomi.i18n.at.pref_ocr_perf_auto
import tachiyomi.i18n.at.pref_ocr_perf_lite
import tachiyomi.i18n.at.pref_ocr_perf_quality
import tachiyomi.i18n.at.pref_ocr_performance_profile
import tachiyomi.i18n.at.pref_ocr_reading_order
import tachiyomi.i18n.at.pref_ocr_space_key
import tachiyomi.i18n.at.pref_ocr_space_key_sub
import tachiyomi.i18n.at.pref_ocr_space_v1
import tachiyomi.i18n.at.pref_ocr_space_v2
import tachiyomi.i18n.at.pref_ocr_space_version
import tachiyomi.i18n.at.pref_online_consent_sub
import tachiyomi.i18n.at.pref_online_consent_title
import tachiyomi.i18n.at.pref_reader_font
import tachiyomi.i18n.at.pref_strict_offline
import tachiyomi.i18n.at.pref_strict_offline_sub
import tachiyomi.i18n.at.pref_translate_from
import tachiyomi.i18n.at.pref_translate_sound_effects
import tachiyomi.i18n.at.pref_translate_sound_effects_summary
import tachiyomi.i18n.at.pref_translate_to
import tachiyomi.i18n.at.pref_translation_advanced_entry
import tachiyomi.i18n.at.pref_translation_advanced_entry_sub
import tachiyomi.i18n.at.pref_translation_api_manager_summary
import tachiyomi.i18n.at.pref_translation_api_manager_title
import tachiyomi.i18n.at.pref_translation_engine_catalog_summary
import tachiyomi.i18n.at.pref_translation_engine_catalog_title
import tachiyomi.i18n.at.pref_translation_fallback
import tachiyomi.i18n.at.pref_translation_missing_offline_pack_sub
import tachiyomi.i18n.at.pref_translation_offline_models_summary
import tachiyomi.i18n.at.pref_translation_offline_models_title
import tachiyomi.i18n.at.pref_translator_active
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.at.pref_clear_live_translation_cache
import tachiyomi.i18n.at.pref_clear_live_translation_cache_done
import tachiyomi.i18n.at.pref_clear_live_translation_cache_sub
import tachiyomi.i18n.at.pref_font_per_balloon_type
import tachiyomi.i18n.at.pref_font_per_balloon_type_sub
import tachiyomi.i18n.at.pref_keep_stylized_original
import tachiyomi.i18n.at.pref_keep_stylized_original_sub
import tachiyomi.i18n.at.pref_live_translate_online
import tachiyomi.i18n.at.pref_live_translate_online_sub
import tachiyomi.i18n.at.pref_pc_ocr_server_group
import tachiyomi.i18n.at.pref_pc_ocr_server_lan_notice
import tachiyomi.i18n.at.pref_pc_ocr_server_password
import tachiyomi.i18n.at.pref_pc_ocr_server_password_sub
import tachiyomi.i18n.at.pref_pc_ocr_server_test
import tachiyomi.i18n.at.pref_pc_ocr_server_test_sub
import tachiyomi.i18n.at.pref_pc_ocr_server_url
import tachiyomi.i18n.at.pref_pc_ocr_server_url_sub
import tachiyomi.i18n.at.pref_prerender_downloaded_translations
import tachiyomi.i18n.at.pref_prerender_downloaded_translations_sub
import tachiyomi.i18n.at.pref_status_local_cancel
import tachiyomi.i18n.at.pref_status_local_installed_sub
import tachiyomi.i18n.at.pref_status_local_installed_title
import tachiyomi.i18n.at.pref_status_local_installing_sub
import tachiyomi.i18n.at.pref_status_local_installing_title
import tachiyomi.i18n.at.pref_status_local_manage
import tachiyomi.i18n.at.pref_status_local_missing_sub
import tachiyomi.i18n.at.pref_status_local_missing_title
import tachiyomi.i18n.at.pref_status_local_remove
import tachiyomi.i18n.at.pref_status_mode_hybrid
import tachiyomi.i18n.at.pref_status_mode_offline
import tachiyomi.i18n.at.pref_status_mode_online
import tachiyomi.i18n.at.pref_status_online_declined_sub
import tachiyomi.i18n.at.pref_status_online_declined_title
import tachiyomi.i18n.at.pref_status_online_enable_cta
import tachiyomi.i18n.at.pref_translation_mode_transparency_info
import tachiyomi.i18n.pref_save_translation_directly_in_cbz
import tachiyomi.i18n.pref_save_translation_directly_in_cbz_confirm
import tachiyomi.i18n.pref_save_translation_directly_in_cbz_sub
import tachiyomi.i18n.pref_save_translation_directly_in_cbz_warning_body
import tachiyomi.i18n.pref_save_translation_directly_in_cbz_warning_title

object SettingsMangaTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsMangaTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_manga_translation_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val navigator = LocalNavigator.currentOrThrow

        var llmModelPickerTarget by remember {
            mutableStateOf<Pair<TranslationLlmProvider, PreferenceData<String>>?>(null)
        }
        var showOcrSelector by remember { mutableStateOf(false) }
        var showTranslatorSelector by remember { mutableStateOf(false) }
        var tutorialGuide by remember { mutableStateOf<ApiProviderGuide?>(null) }
        var showSaveDirectCbzWarning by remember { mutableStateOf(false) }

        if (showSaveDirectCbzWarning) {
            AlertDialog(
                onDismissRequest = { showSaveDirectCbzWarning = false },
                icon = {
                    androidx.compose.material3.Icon(
                        imageVector = androidx.compose.material.icons.Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    )
                },
                title = {
                    Text(
                        text = stringResource(MR.strings.pref_save_translation_directly_in_cbz_warning_title),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    )
                },
                text = { Text(text = stringResource(MR.strings.pref_save_translation_directly_in_cbz_warning_body)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            translationPreferences.saveTranslationDirectlyInCbz().set(true)
                            showSaveDirectCbzWarning = false
                        },
                    ) {
                        Text(
                            text = stringResource(MR.strings.pref_save_translation_directly_in_cbz_confirm),
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showSaveDirectCbzWarning = false }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        llmModelPickerTarget?.let { (provider, targetPreference) ->
            val apiKey by translationPreferences.llmApiKey(provider).collectAsState()
            when (provider) {
                TranslationLlmProvider.GROQ -> GroqModelsDialog(
                    preference = targetPreference,
                    apiKey = apiKey,
                    onDismissRequest = { llmModelPickerTarget = null },
                )
                TranslationLlmProvider.GROK -> GroqModelsDialog(
                    preference = targetPreference,
                    apiKey = apiKey,
                    isGrokXai = true,
                    onDismissRequest = { llmModelPickerTarget = null },
                )
                TranslationLlmProvider.GEMINI -> GeminiModelsDialog(
                    preference = targetPreference,
                    apiKey = apiKey,
                    onDismissRequest = { llmModelPickerTarget = null },
                )
            }
        }
        if (showOcrSelector) {
            val activeOcr = OcrEngineType.fromPref(translationPreferences.ocrEngine())
            OcrEngineSelectorDialog(
                selectedType = activeOcr,
                onSelect = { selected -> translationPreferences.ocrEngine().set(selected.preferenceValue) },
                onDismissRequest = { showOcrSelector = false },
            )
        }
        if (showTranslatorSelector) {
            val idx by translationPreferences.translationEngine().collectAsState()
            val consent by translationPreferences.onlineTranslationConsentGranted().collectAsState()
            val selected = TextTranslators.entries.getOrNull(idx) ?: TextTranslators.MEGA
            TranslatorEngineSelectorDialog(
                selectedEngine = selected,
                isNovel = false,
                onSelect = { engine -> translationPreferences.translationEngine().set(engine.ordinal) },
                onDismissRequest = { showTranslatorSelector = false },
                onlineConsentGranted = consent,
                onGrantOnlineConsent = {
                    translationPreferences.onlineTranslationConsentGranted().set(true)
                    translationPreferences.userDeclinedOnlineTranslation().set(false)
                    translationPreferences.onlineTranslationConsentPrompted().set(true)
                },
            )
        }
        tutorialGuide?.let { guide ->
            ApiProviderTutorialDialog(guide = guide, onDismissRequest = { tutorialGuide = null })
        }

        val toLangRaw by translationPreferences.translateToLanguage().collectAsState()
        val translatorIdx by translationPreferences.translationEngine().collectAsState()
        val consentGranted by translationPreferences.onlineTranslationConsentGranted().collectAsState()
        var targetOfflinePackMissing by remember { mutableStateOf(false) }
        LaunchedEffect(toLangRaw, translatorIdx, consentGranted) {
            val selectedEnum = TextTranslators.entries.getOrNull(translatorIdx) ?: TextTranslators.MEGA
            val isLocalTranslator = selectedEnum == TextTranslators.MLKIT ||
                (selectedEnum == TextTranslators.MEGA && !consentGranted)
            if (!isLocalTranslator) {
                targetOfflinePackMissing = false
                return@LaunchedEffect
            }
            val langEnum = runCatching { TextTranslatorLanguage.valueOf(toLangRaw) }.getOrNull()
            val mlTag = langEnum?.let { TranslateLanguage.fromLanguageTag(it.code) }
            if (mlTag == null) {
                targetOfflinePackMissing = false
                return@LaunchedEffect
            }
            val downloaded = runCatching {
                RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .map { it.language }
                    .toSet()
            }.getOrNull()
            targetOfflinePackMissing = downloaded != null && mlTag !in downloaded
        }

        val appContext = LocalContext.current
        val modelManager = remember(appContext) { OcrModelManager.getInstance(appContext) }
        val modelPacks by modelManager.packs.collectFlowAsState()
        val strictOffline by translationPreferences.translationStrictOfflineMode().collectAsState()
        val selectedEngineForStatus = TextTranslators.entries.getOrNull(translatorIdx) ?: TextTranslators.MEGA
        val essentialInstalled = remember(modelPacks) { modelManager.areEssentialLocalModelsInstalled() }
        val isBundleDownloading = remember(modelPacks) { modelManager.isAnyEssentialPackDownloading() }
        val bundleProgress = remember(modelPacks) { modelManager.essentialBundleProgress() }
        val installedOptionalBytes = remember(modelPacks) { modelManager.totalInstalledOptionalBytes() }
        val estimatedBundleBytes = remember(modelPacks) { modelManager.essentialLocalBundleTotalBytes() }
        val onlineActive = consentGranted && !strictOffline && !selectedEngineForStatus.isLocalOffline

        return listOf(
            buildTranslationStatusCustomSection(
                translationPreferences = translationPreferences,
                onlineActive = onlineActive,
                showOnlineDeclinedCard = !selectedEngineForStatus.isLocalOffline && (!consentGranted || strictOffline),
                essentialInstalled = essentialInstalled,
                isBundleDownloading = isBundleDownloading,
                downloadedBytes = bundleProgress.first,
                totalBundleBytes = bundleProgress.second.takeIf { it > 0L } ?: estimatedBundleBytes,
                installedBytes = installedOptionalBytes,
                onEnableOnline = {
                    translationPreferences.translationStrictOfflineMode().set(false)
                    translationPreferences.onlineTranslationConsentGranted().set(true)
                    translationPreferences.userDeclinedOnlineTranslation().set(false)
                    translationPreferences.onlineTranslationConsentPrompted().set(true)
                },
                onInstallLocal = { modelManager.downloadEssentialLocalBundle() },
                onCancelLocal = { modelManager.cancelEssentialLocalBundle() },
                onManageLocal = { navigator.push(SettingsOcrModelsScreen) },
                onRemoveLocal = { modelManager.removeOptionalLocalBundle() },
            ),
            getPrimaryLanguagesGroup(translationPreferences),
            getPrimaryTranslationGroup(
                translationPreferences = translationPreferences,
                targetOfflinePackMissing = targetOfflinePackMissing,
                onOpenOcrSelector = { showOcrSelector = true },
                onOpenTranslatorSelector = { showTranslatorSelector = true },
                onLlmModelPicker = { provider, pref -> llmModelPickerTarget = provider to pref },
                onOpenModels = { navigator.push(SettingsOcrModelsScreen) },
                onOpenTutorial = { tutorialGuide = it },
            ),
            getPrimaryAutomationAndLookGroup(
                translationPreferences = translationPreferences,
                onRequestEnableDirectCbzBake = { showSaveDirectCbzWarning = true },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_advanced_entry),
                subtitle = stringResource(ATMR.strings.pref_translation_advanced_entry_sub),
                onClick = { navigator.push(SettingsMangaAdvancedTranslationScreen) },
            ),
        )
    }

    @Composable
    private fun buildTranslationStatusCustomSection(
        translationPreferences: TranslationPreferences,
        onlineActive: Boolean,
        showOnlineDeclinedCard: Boolean,
        essentialInstalled: Boolean,
        isBundleDownloading: Boolean,
        downloadedBytes: Long,
        totalBundleBytes: Long,
        installedBytes: Long,
        onEnableOnline: () -> Unit,
        onInstallLocal: () -> Unit,
        onCancelLocal: () -> Unit,
        onManageLocal: () -> Unit,
        onRemoveLocal: () -> Unit,
    ): Preference.PreferenceItem.CustomPreference {
        val context = LocalContext.current
        val modeLabel = when {
            onlineActive && essentialInstalled -> stringResource(ATMR.strings.pref_status_mode_hybrid)
            onlineActive -> stringResource(ATMR.strings.pref_status_mode_online)
            else -> stringResource(ATMR.strings.pref_status_mode_offline)
        }
        val formattedTotal = Formatter.formatShortFileSize(context, totalBundleBytes)
        val formattedDownloaded = Formatter.formatShortFileSize(context, downloadedBytes)
        val formattedInstalled = Formatter.formatShortFileSize(context, installedBytes)
        val pct = if (totalBundleBytes > 0L) ((downloadedBytes * 100L) / totalBundleBytes).toInt().coerceIn(0, 100) else 0
        return Preference.PreferenceItem.CustomPreference(
            title = "translation_engine_status_cards",
            content = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (onlineActive && essentialInstalled) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (onlineActive && essentialInstalled) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        ),
                    ) {
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (onlineActive && essentialInstalled) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }

                    if (showOnlineDeclinedCard) {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.tertiary),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CloudOff,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                    )
                                    Text(
                                        text = stringResource(ATMR.strings.pref_status_online_declined_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                                Text(
                                    text = stringResource(ATMR.strings.pref_status_online_declined_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    onClick = onEnableOnline,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.tertiary,
                                        contentColor = MaterialTheme.colorScheme.onTertiary,
                                    ),
                                ) {
                                    Text(
                                        text = stringResource(ATMR.strings.pref_status_online_enable_cta),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    when {
                        isBundleDownloading -> {
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ),
                                border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(ATMR.strings.pref_status_local_installing_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    LinearProgressIndicator(
                                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                                        color = MaterialTheme.colorScheme.tertiary,
                                        trackColor = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                ATMR.strings.pref_status_local_installing_sub,
                                                formattedDownloaded,
                                                formattedTotal,
                                                pct,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        OutlinedButton(
                                            onClick = onCancelLocal,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                        ) {
                                            Text(
                                                text = stringResource(ATMR.strings.pref_status_local_cancel),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        essentialInstalled -> {
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.tertiary,
                                        )
                                        Text(
                                            text = stringResource(ATMR.strings.pref_status_local_installed_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Text(
                                        text = stringResource(
                                            ATMR.strings.pref_status_local_installed_sub,
                                            formattedInstalled,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = onManageLocal) {
                                            Text(stringResource(ATMR.strings.pref_status_local_manage))
                                        }
                                        TextButton(onClick = onRemoveLocal) {
                                            Text(
                                                text = stringResource(ATMR.strings.pref_status_local_remove),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ),
                                border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onInstallLocal),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.CloudDownload,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.tertiary,
                                        )
                                        Text(
                                            text = stringResource(ATMR.strings.pref_status_local_missing_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Text(
                                        text = stringResource(
                                            ATMR.strings.pref_status_local_missing_sub,
                                            formattedTotal,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    @Composable
    private fun getPrimaryLanguagesGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val fromEntries = localizedSourceLanguageEntries(includeAuto = true)
        val toEntries = localizedTargetLanguageEntries()
        val fromSelected by translationPreferences.translateFromLanguage().collectAsState()
        val toSelected by translationPreferences.translateToLanguage().collectAsState()
        var showFromPicker by remember { mutableStateOf(false) }
        var showToPicker by remember { mutableStateOf(false) }

        if (showFromPicker) {
            SearchableLanguagePickerDialog(
                title = stringResource(ATMR.strings.pref_translate_from),
                entries = fromEntries,
                selectedKey = fromSelected,
                popularKeys = listOf(TranslationPreferences.AUTO_SOURCE_LANGUAGE) +
                    TextRecognizerLanguage.POPULAR_ORDER.map { it.name },
                onSelect = { key ->
                    translationPreferences.translateFromLanguage().set(key)
                    showFromPicker = false
                },
                onDismiss = { showFromPicker = false },
            )
        }
        if (showToPicker) {
            SearchableLanguagePickerDialog(
                title = stringResource(ATMR.strings.pref_translate_to),
                entries = toEntries,
                selectedKey = toSelected,
                popularKeys = eu.kanade.translation.translator.TextTranslatorLanguage.POPULAR_ORDER.map { it.name },
                onSelect = { key ->
                    translationPreferences.translateToLanguage().set(key)
                    showToPicker = false
                },
                onDismiss = { showToPicker = false },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_setup),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translate_from),
                    subtitle = fromEntries[fromSelected] ?: fromSelected,
                    onClick = { showFromPicker = true },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translate_to),
                    subtitle = toEntries[toSelected] ?: toSelected,
                    onClick = { showToPicker = true },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrReadingOrderMode(),
                    title = stringResource(ATMR.strings.pref_ocr_reading_order),
                    entries = mapOf(
                        0 to stringResource(ATMR.strings.pref_ocr_order_auto),
                        1 to stringResource(ATMR.strings.pref_ocr_order_rtl),
                        2 to stringResource(ATMR.strings.pref_ocr_order_ltr),
                    ).toImmutableMap(),
                ),
            ),
        )
    }

    @Composable
    private fun getPrimaryTranslationGroup(
        translationPreferences: TranslationPreferences,
        targetOfflinePackMissing: Boolean,
        onOpenOcrSelector: () -> Unit,
        onOpenTranslatorSelector: () -> Unit,
        onLlmModelPicker: (TranslationLlmProvider, PreferenceData<String>) -> Unit,
        onOpenModels: () -> Unit,
        onOpenTutorial: (ApiProviderGuide) -> Unit,
    ): Preference.PreferenceGroup {
        val selectedIndex by translationPreferences.translationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.MEGA
        val catalogEntry = TranslatorEngineCatalog.byOrdinal(selectedEngine.ordinal)
        val llmProvider = selectedEngine.llmProvider
        LaunchedEffect(llmProvider) {
            llmProvider?.let(translationPreferences::migrateLegacyLlmSettings)
        }

        val activeValue by translationPreferences.ocrEngine().collectAsState()
        val activeOcr = OcrEngineType.fromPreferenceValue(activeValue)
        val activeRating = OcrEngineCatalog.get(activeOcr)
        val ocrGuide = ocrTypeToProviderId(activeOcr)?.let(ApiProviderMetadata::get)

        val items = buildList<Preference.PreferenceItem<out Any, out Any>> {
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translator_active),
                    subtitle = "${localizedTranslatorLabel(
                        selectedEngine,
                    )} • ${localizedEngineModeBadge(catalogEntry.isLocalOffline)}",
                    onClick = onOpenTranslatorSelector,
                ),
            )
            if (!selectedEngine.isLocalOffline) {
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = translationPreferences.onlineTranslationConsentGranted(),
                        title = stringResource(ATMR.strings.pref_online_consent_title),
                        subtitle = stringResource(ATMR.strings.pref_online_consent_sub),
                        onValueChanged = { enabled ->
                            translationPreferences.userDeclinedOnlineTranslation().set(!enabled)
                            translationPreferences.onlineTranslationConsentPrompted().set(true)
                            true
                        },
                    ),
                )
            }
            addAll(
                buildTranslatorCredentialPreferences(
                    selectedEngine = selectedEngine,
                    translationPreferences = translationPreferences,
                    isNovel = false,
                    onLlmModelPicker = onLlmModelPicker,
                    onOpenTutorial = onOpenTutorial,
                ),
            )
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_ocr_active_engine),
                    subtitle = "${localizedOcrEngineLabel(
                        activeOcr,
                    )} • ${localizedEngineModeBadge(activeRating.isLocalOffline)}",
                    widget = ocrGuide?.let { guide ->
                        {
                            IconButton(onClick = { onOpenTutorial(guide) }) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.HelpOutline,
                                    contentDescription = stringResource(ATMR.strings.dialog_action_tutorial),
                                )
                            }
                        }
                    },
                    onClick = onOpenOcrSelector,
                ),
            )
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_offline_models_title),
                    subtitle = if (targetOfflinePackMissing) {
                        stringResource(ATMR.strings.pref_translation_missing_offline_pack_sub)
                    } else {
                        stringResource(ATMR.strings.pref_translation_offline_models_summary)
                    },
                    onClick = onOpenModels,
                ),
            )
            add(
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_translation_mode_transparency_info),
                ),
            )
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_engine),
            preferenceItems = items.toImmutableList(),
        )
    }

    @Composable
    private fun getPrimaryAutomationAndLookGroup(
        translationPreferences: TranslationPreferences,
        onRequestEnableDirectCbzBake: () -> Unit,
    ): Preference.PreferenceGroup {
        val appContext = LocalContext.current
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_layout_inpaint),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateAfterDownload(),
                    title = stringResource(ATMR.strings.pref_auto_translate_download),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_download_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.liveTranslateOnline(),
                    title = stringResource(ATMR.strings.pref_live_translate_online),
                    subtitle = stringResource(ATMR.strings.pref_live_translate_online_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.preRenderDownloadedTranslations(),
                    title = stringResource(ATMR.strings.pref_prerender_downloaded_translations),
                    subtitle = stringResource(ATMR.strings.pref_prerender_downloaded_translations_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.saveTranslationDirectlyInCbz(),
                    title = stringResource(MR.strings.pref_save_translation_directly_in_cbz),
                    subtitle = stringResource(MR.strings.pref_save_translation_directly_in_cbz_sub),
                    onValueChanged = { nextValue ->
                        if (nextValue && !translationPreferences.saveTranslationDirectlyInCbz().get()) {
                            onRequestEnableDirectCbzBake()
                            false
                        } else {
                            true
                        }
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.balloonContourFitting(),
                    title = stringResource(ATMR.strings.pref_balloon_contour_fitting),
                    subtitle = stringResource(ATMR.strings.pref_balloon_contour_fitting_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.keepStylizedOriginal(),
                    title = stringResource(ATMR.strings.pref_keep_stylized_original),
                    subtitle = stringResource(ATMR.strings.pref_keep_stylized_original_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.fontPerBalloonType(),
                    title = stringResource(ATMR.strings.pref_font_per_balloon_type),
                    subtitle = stringResource(ATMR.strings.pref_font_per_balloon_type_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.translateSoundEffects(),
                    title = stringResource(ATMR.strings.pref_translate_sound_effects),
                    subtitle = stringResource(ATMR.strings.pref_translate_sound_effects_summary),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationFont(),
                    title = stringResource(ATMR.strings.pref_reader_font),
                    entries = TranslationFont.selectableEntries
                        .associate { it.preferenceValue to it.label }
                        .toImmutableMap(),
                ),
                run {
                    var cacheBytes by remember {
                        mutableStateOf(
                            eu.kanade.translation.live.LiveTranslationCache.totalCacheSizeBytes(appContext),
                        )
                    }
                    val sizeMb = String.format(java.util.Locale.US, "%.1f MB", cacheBytes / (1024f * 1024f))
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_clear_live_translation_cache),
                        subtitle = stringResource(ATMR.strings.pref_clear_live_translation_cache_sub, sizeMb),
                        onClick = {
                            eu.kanade.translation.live.LiveTranslationCache.clearAll(appContext)
                            cacheBytes = eu.kanade.translation.live.LiveTranslationCache.totalCacheSizeBytes(appContext)
                            appContext.toast(ATMR.strings.pref_clear_live_translation_cache_done)
                        },
                    )
                },
            ),
        )
    }
}

object SettingsMangaAdvancedTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsMangaAdvancedTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_translation_advanced_entry

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val context = LocalContext.current
        val queueStore = remember(context) { TranslationQueueStore(File(context.filesDir, "translation_queue.json")) }
        var showRatingsDialog by remember { mutableStateOf(false) }
        var apiManagerInitialProvider by remember { mutableStateOf<String?>(null) }
        var showApiManager by remember { mutableStateOf(false) }

        if (showRatingsDialog) {
            EngineComparisonCatalogDialog(onDismissRequest = { showRatingsDialog = false })
        }
        if (showApiManager) {
            ApiCredentialManagerDialog(
                preferences = translationPreferences,
                initialProviderId = apiManagerInitialProvider,
                onDismissRequest = { showApiManager = false },
            )
        }

        return listOf(
            getCleanupAndVisionGroup(translationPreferences),
            getPcOcrServerGroup(translationPreferences),
            getDownloadRulesGroup(translationPreferences, queueStore),
            getOfflineAndFallbackGroup(translationPreferences),
            getPerformanceAndToolsGroup(
                translationPreferences = translationPreferences,
                onOpenApiManager = { providerId ->
                    apiManagerInitialProvider = providerId
                    showApiManager = true
                },
                onOpenRatings = { showRatingsDialog = true },
            ),
        )
    }

    @Composable
    private fun getCleanupAndVisionGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val activeValue by translationPreferences.ocrEngine().collectAsState()
        val activeOcr = OcrEngineType.fromPreferenceValue(activeValue)
        val items = buildList<Preference.PreferenceItem<out Any, out Any>> {
            add(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.hybridInpainting(),
                    title = stringResource(ATMR.strings.pref_hybrid_inpainting),
                    subtitle = stringResource(ATMR.strings.pref_hybrid_inpainting_sub),
                ),
            )
            add(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.inpainterAot(),
                    title = stringResource(ATMR.strings.pref_inpainter_aot_title),
                    subtitle = stringResource(ATMR.strings.pref_inpainter_aot_sub),
                ),
            )
            when (activeOcr) {
                OcrEngineType.OCR_SPACE -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrSpaceApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_space_key),
                            subtitle = stringResource(ATMR.strings.pref_ocr_space_key_sub),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.ListPreference(
                            preference = translationPreferences.ocrSpaceEngine(),
                            title = stringResource(ATMR.strings.pref_ocr_space_version),
                            entries = mapOf(
                                "1" to stringResource(ATMR.strings.pref_ocr_space_v1),
                                "2" to stringResource(ATMR.strings.pref_ocr_space_v2),
                            ).toImmutableMap(),
                        ),
                    )
                }
                OcrEngineType.GEMINI_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGeminiApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_gemini_key),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGeminiModel(),
                            title = stringResource(ATMR.strings.pref_ocr_gemini_model),
                        ),
                    )
                }
                OcrEngineType.GOOGLE_CLOUD_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGoogleVisionApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_google_vision_key),
                            subtitle = stringResource(ATMR.strings.pref_ocr_google_vision_key_sub),
                        ),
                    )
                }
                OcrEngineType.AZURE_AI_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrAzureVisionEndpoint(),
                            title = stringResource(ATMR.strings.pref_ocr_azure_endpoint),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrAzureVisionApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_azure_key),
                        ),
                    )
                }
                OcrEngineType.CUSTOM_VISION_API -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomEndpoint(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_endpoint),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomModel(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_model),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_key),
                        ),
                    )
                }
                else -> Unit
            }
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_ocr),
            preferenceItems = items.toImmutableList(),
        )
    }

    @Composable
    private fun getPcOcrServerGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_pc_ocr_server_group),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.ocrPcServerUrl(),
                    title = stringResource(ATMR.strings.pref_pc_ocr_server_url),
                    subtitle = stringResource(ATMR.strings.pref_pc_ocr_server_url_sub),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.ocrPcServerPassword(),
                    title = stringResource(ATMR.strings.pref_pc_ocr_server_password),
                    subtitle = stringResource(ATMR.strings.pref_pc_ocr_server_password_sub),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_pc_ocr_server_test),
                    subtitle = stringResource(ATMR.strings.pref_pc_ocr_server_test_sub),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val configured = translationPreferences.ocrPcServerUrl().get().trim()
                            val password = translationPreferences.ocrPcServerPassword().get().trim()
                            val client = TranslationNetworkHelper.sharedClient.newBuilder()
                                .connectTimeout(3, TimeUnit.SECONDS)
                                .readTimeout(5, TimeUnit.SECONDS)
                                .build()
                            val urls = (PcServerConnection.candidates(configured) + PcServerConnection.discover())
                                .filter { PcServerConnection.isLocalNetworkAddress(it) }
                                .distinct()
                            var healthyBase: String? = null
                            for (base in urls) {
                                val ok = runCatching {
                                    client.newCall(okhttp3.Request.Builder().url("$base/saude").build()).await().use { res ->
                                        PcServerConnection.isValidHealthResponse(res.code, res.body.string())
                                    }
                                }.getOrDefault(false)
                                if (ok) {
                                    healthyBase = base
                                    break
                                }
                            }
                            val statusText = when {
                                healthyBase != null && password.isNotEmpty() ->
                                    PcServerConnection.pairNow(client, translationPreferences, password).message(healthyBase)
                                healthyBase != null -> "LAN PC OCR OK: $healthyBase"
                                else -> "PC OCR server not found on LAN (local Ultra OCR stays active)"
                            }
                            withContext(Dispatchers.Main) {
                                android.widget.Toast.makeText(context, statusText, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_pc_ocr_server_lan_notice),
                ),
            ),
        )
    }

    @Composable
    private fun getDownloadRulesGroup(
        translationPreferences: TranslationPreferences,
        queueStore: TranslationQueueStore,
    ): Preference.PreferenceGroup {
        val context = androidx.compose.ui.platform.LocalContext.current
        val jobs = remember(queueStore) { queueStore.loadAll() }
        val activeJobs = jobs.count {
            it.state.name in setOf(
                "PENDING",
                "EXTRACTING_OCR",
                "TRANSLATING",
                "RENDERING",
                "FINALIZING",
                "WAITING_NETWORK",
                "WAITING_TRANSLATOR",
                "PAUSED",
            )
        }
        val completedJobs = jobs.count { it.state.name == "COMPLETED" }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_download_auto_translate),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = translationPreferences.autoTranslateSourceLanguages(),
                    title = stringResource(ATMR.strings.pref_auto_translate_sources),
                    entries = mapOf(
                        "en" to "${stringResource(ATMR.strings.language_english)} (en)",
                        "ja" to "${stringResource(ATMR.strings.language_japanese)} (ja)",
                        "ko" to "${stringResource(ATMR.strings.language_korean)} (ko)",
                        "zh" to "${stringResource(ATMR.strings.language_chinese)} (zh)",
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateOnlyWifi(),
                    title = stringResource(ATMR.strings.pref_auto_translate_wifi),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_wifi_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateOnlyCharging(),
                    title = stringResource(ATMR.strings.pref_auto_translate_charging),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_charging_sub),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.autoTranslateMaxParallelPages(),
                    title = stringResource(ATMR.strings.pref_auto_translate_parallel),
                    entries = mapOf(
                        TranslationConcurrencyController.AUTO_PARALLEL_VALUE to stringResource(
                            ATMR.strings.pref_auto_translate_parallel_auto,
                            TranslationConcurrencyController.recommendedAutoParallelPages(context),
                        ),
                        1 to stringResource(ATMR.strings.pref_auto_translate_parallel_1),
                        2 to stringResource(ATMR.strings.pref_auto_translate_parallel_2),
                        3 to stringResource(ATMR.strings.pref_auto_translate_parallel_3),
                        4 to stringResource(ATMR.strings.pref_auto_translate_parallel_4),
                        5 to stringResource(ATMR.strings.pref_auto_translate_parallel_5),
                        6 to stringResource(ATMR.strings.pref_auto_translate_parallel_6),
                        8 to stringResource(ATMR.strings.pref_auto_translate_parallel_8),
                        10 to stringResource(ATMR.strings.pref_auto_translate_parallel_10),
                        12 to stringResource(ATMR.strings.pref_auto_translate_parallel_12),
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_auto_translate_queue_status, activeJobs, completedJobs),
                ),
            ),
        )
    }

    @Composable
    private fun getOfflineAndFallbackGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_offline_fallback),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.translationStrictOfflineMode(),
                    title = stringResource(ATMR.strings.pref_strict_offline),
                    subtitle = stringResource(ATMR.strings.pref_strict_offline_sub),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationFallbackEngine(),
                    title = stringResource(ATMR.strings.pref_translation_fallback),
                    entries = TranslationFallbackEngine.entries
                        .associate { it.preferenceValue to localizedFallbackLabel(it) }
                        .toImmutableMap(),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.allowPaidKeyFallback(),
                    title = stringResource(ATMR.strings.pref_allow_paid_fallback),
                    subtitle = stringResource(ATMR.strings.pref_allow_paid_fallback_sub),
                ),
            ),
        )
    }

    @Composable
    private fun getPerformanceAndToolsGroup(
        translationPreferences: TranslationPreferences,
        onOpenApiManager: (String?) -> Unit,
        onOpenRatings: () -> Unit,
    ): Preference.PreferenceGroup {
        val selectedIndex by translationPreferences.translationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.MLKIT
        val profilesJson by translationPreferences.apiCredentialProfilesJson().collectAsState()
        val storedProfilesCount = remember(profilesJson) {
            ApiCredentialsStore.loadAll(translationPreferences).size
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_advanced),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrPerformanceProfile(),
                    title = stringResource(ATMR.strings.pref_ocr_performance_profile),
                    entries = mapOf(
                        0 to stringResource(ATMR.strings.pref_ocr_perf_auto),
                        1 to stringResource(ATMR.strings.pref_ocr_perf_lite),
                        2 to stringResource(ATMR.strings.pref_ocr_perf_quality),
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.translationEngineTemperature(),
                    title = stringResource(ATMR.strings.pref_engine_temperature),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.translationEngineMaxOutputTokens(),
                    title = stringResource(ATMR.strings.pref_engine_max_output),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_api_manager_title),
                    subtitle = stringResource(ATMR.strings.pref_translation_api_manager_summary, storedProfilesCount),
                    onClick = { onOpenApiManager(translatorToProviderId(selectedEngine)) },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_engine_catalog_title),
                    subtitle = stringResource(ATMR.strings.pref_translation_engine_catalog_summary),
                    onClick = onOpenRatings,
                ),
            ),
        )
    }
}
