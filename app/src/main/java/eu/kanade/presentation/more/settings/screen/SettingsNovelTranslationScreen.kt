package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import eu.kanade.translation.translator.TranslatorEngineCatalog
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.tasks.await
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.pref_auto_translate_novels
import tachiyomi.i18n.at.pref_auto_translate_novels_summary
import tachiyomi.i18n.at.pref_auto_translate_queue_status
import tachiyomi.i18n.at.pref_group_engine
import tachiyomi.i18n.at.pref_group_offline_fallback
import tachiyomi.i18n.at.pref_novel_auto_glossary
import tachiyomi.i18n.at.pref_novel_auto_glossary_sub
import tachiyomi.i18n.at.pref_novel_concurrency
import tachiyomi.i18n.at.pref_novel_concurrency_1
import tachiyomi.i18n.at.pref_novel_concurrency_2
import tachiyomi.i18n.at.pref_novel_concurrency_3
import tachiyomi.i18n.at.pref_novel_concurrency_4
import tachiyomi.i18n.at.pref_novel_fallback
import tachiyomi.i18n.at.pref_novel_group_batch
import tachiyomi.i18n.at.pref_novel_group_formatting
import tachiyomi.i18n.at.pref_novel_group_general
import tachiyomi.i18n.at.pref_novel_offline_nmt_note
import tachiyomi.i18n.at.pref_novel_preserve_html
import tachiyomi.i18n.at.pref_novel_preserve_html_sub
import tachiyomi.i18n.at.pref_novel_strict_offline
import tachiyomi.i18n.at.pref_novel_strict_offline_sub
import tachiyomi.i18n.at.pref_novel_translation_title
import tachiyomi.i18n.at.pref_online_consent_novel_sub
import tachiyomi.i18n.at.pref_online_consent_title
import tachiyomi.i18n.at.pref_translate_from
import tachiyomi.i18n.at.pref_translate_to
import tachiyomi.i18n.at.pref_translation_advanced_entry
import tachiyomi.i18n.at.pref_translation_advanced_entry_sub
import tachiyomi.i18n.at.pref_translation_api_manager_summary
import tachiyomi.i18n.at.pref_translation_api_manager_title
import tachiyomi.i18n.at.pref_translation_engine_catalog_summary
import tachiyomi.i18n.at.pref_translation_engine_catalog_title
import tachiyomi.i18n.at.pref_translation_glossary_hint_summary
import tachiyomi.i18n.at.pref_translation_hub_shared_group
import tachiyomi.i18n.at.pref_translation_missing_offline_pack_sub
import tachiyomi.i18n.at.pref_translation_offline_models_summary
import tachiyomi.i18n.at.pref_translation_offline_models_title
import tachiyomi.i18n.at.pref_translator_active
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.runtime.collectAsState as composeCollectAsState
import tachiyomi.core.common.preference.Preference as PreferenceData

object SettingsNovelTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsNovelTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_novel_translation_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val navigator = LocalNavigator.currentOrThrow

        LaunchedEffect(Unit) {
            translationPreferences.ensureNovelPreferencesMigrated()
        }

        var llmModelPickerTarget by remember {
            mutableStateOf<Pair<TranslationLlmProvider, PreferenceData<String>>?>(null)
        }
        var showTranslatorSelector by remember { mutableStateOf(false) }
        var showNovelSourcePicker by remember { mutableStateOf(false) }
        var showNovelTargetPicker by remember { mutableStateOf(false) }
        var tutorialGuide by remember { mutableStateOf<ApiProviderGuide?>(null) }

        if (showNovelSourcePicker) {
            val fromEntries = localizedNovelSourceLanguageEntries()
            val currentFrom by translationPreferences.novelTranslateFromLanguage().collectAsState()
            val popularFrom = remember(fromEntries) {
                listOf("AUTO", "ENGLISH", "JAPANESE", "KOREAN", "CHINESE", "PORTUGUESE", "SPANISH", "RUSSIAN", "ARABIC", "FRENCH", "GERMAN", "ITALIAN")
                    .filter { it in fromEntries.keys }
            }
            SearchableLanguagePickerDialog(
                title = stringResource(ATMR.strings.pref_translate_from),
                entries = fromEntries,
                selectedKey = currentFrom,
                popularKeys = popularFrom,
                onSelect = {
                    translationPreferences.novelTranslateFromLanguage().set(it)
                    showNovelSourcePicker = false
                },
                onDismiss = { showNovelSourcePicker = false },
            )
        }
        if (showNovelTargetPicker) {
            val toEntries = localizedNovelTargetLanguageEntries()
            val currentTo by translationPreferences.novelTranslateToLanguage().collectAsState()
            val popularTo = remember(toEntries) {
                listOf(
                    TranslationPreferences.AUTO_TARGET_LANGUAGE,
                    "PORTUGUESE", "ENGLISH", "SPANISH_CASTILIAN", "JAPANESE", "KOREAN",
                    "CHINESESIM", "CHINESETRAD", "ARABIC", "RUSSIAN", "FRENCH", "GERMAN", "ITALIAN",
                ).filter { it in toEntries.keys }
            }
            SearchableLanguagePickerDialog(
                title = stringResource(ATMR.strings.pref_translate_to),
                entries = toEntries,
                selectedKey = currentTo,
                popularKeys = popularTo,
                onSelect = {
                    translationPreferences.novelTranslateToLanguage().set(it)
                    showNovelTargetPicker = false
                },
                onDismiss = { showNovelTargetPicker = false },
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
        if (showTranslatorSelector) {
            val idx by translationPreferences.novelTranslationEngine().collectAsState()
            val consent by translationPreferences.onlineTranslationConsentGranted().collectAsState()
            val selected = TextTranslators.entries.getOrNull(idx) ?: TextTranslators.GOOGLE
            TranslatorEngineSelectorDialog(
                selectedEngine = selected,
                isNovel = true,
                onSelect = { engine -> translationPreferences.novelTranslationEngine().set(engine.ordinal) },
                onDismissRequest = { showTranslatorSelector = false },
                onlineConsentGranted = consent,
                onGrantOnlineConsent = {
                    translationPreferences.onlineTranslationConsentGranted().set(true)
                    translationPreferences.onlineTranslationConsentPrompted().set(true)
                },
            )
        }
        tutorialGuide?.let { guide ->
            ApiProviderTutorialDialog(guide = guide, onDismissRequest = { tutorialGuide = null })
        }

        val context = androidx.compose.ui.platform.LocalContext.current
        val toLangRaw by translationPreferences.novelTranslateToLanguage().collectAsState()
        val translatorIdx by translationPreferences.novelTranslationEngine().collectAsState()
        var targetOfflinePackMissing by remember { mutableStateOf(false) }
        LaunchedEffect(toLangRaw, translatorIdx) {
            val isLocalTranslator =
                (TextTranslators.entries.getOrNull(translatorIdx) ?: TextTranslators.MLKIT) == TextTranslators.MLKIT
            if (!isLocalTranslator) {
                targetOfflinePackMissing = false
                return@LaunchedEffect
            }
            val effectiveEnum = if (toLangRaw.equals(TranslationPreferences.AUTO_TARGET_LANGUAGE, ignoreCase = true)) {
                val autoCode = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
                    .resolveTargetLanguageCode("pt", context, forceAuto = true)
                TextTranslatorLanguage.entries.firstOrNull { it.code.equals(autoCode, ignoreCase = true) }
            } else {
                runCatching { TextTranslatorLanguage.valueOf(toLangRaw) }.getOrNull()
            }
            val mlTag = effectiveEnum?.let { TranslateLanguage.fromLanguageTag(it.code) }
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

        return listOf(
            getGeneralAndLanguagesGroup(
                translationPreferences = translationPreferences,
                onOpenSourcePicker = { showNovelSourcePicker = true },
                onOpenTargetPicker = { showNovelTargetPicker = true },
            ),
            getTranslatorGroup(
                translationPreferences = translationPreferences,
                targetOfflinePackMissing = targetOfflinePackMissing,
                onOpenTranslatorSelector = { showTranslatorSelector = true },
                onLlmModelPicker = { provider, pref -> llmModelPickerTarget = provider to pref },
                onOpenModels = { navigator.push(SettingsOcrModelsScreen) },
                onOpenTutorial = { tutorialGuide = it },
            ),
            getFormattingAndGlossaryGroup(translationPreferences),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_advanced_entry),
                subtitle = stringResource(ATMR.strings.pref_translation_advanced_entry_sub),
                onClick = { navigator.push(SettingsNovelAdvancedTranslationScreen) },
            ),
        )
    }

    @Composable
    private fun getGeneralAndLanguagesGroup(
        translationPreferences: TranslationPreferences,
        onOpenSourcePicker: () -> Unit,
        onOpenTargetPicker: () -> Unit,
    ): Preference.PreferenceGroup {
        val fromEntries = localizedNovelSourceLanguageEntries()
        val toEntries = localizedNovelTargetLanguageEntries()
        val fromKey by translationPreferences.novelTranslateFromLanguage().collectAsState()
        val toKey by translationPreferences.novelTranslateToLanguage().collectAsState()
        val fromSubtitle = fromEntries[fromKey] ?: fromKey
        val toSubtitle = toEntries[toKey] ?: toKey
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_novel_group_general),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateNovels(),
                    title = stringResource(ATMR.strings.pref_auto_translate_novels),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_novels_summary),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translate_from),
                    subtitle = fromSubtitle,
                    onClick = onOpenSourcePicker,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translate_to),
                    subtitle = toSubtitle,
                    onClick = onOpenTargetPicker,
                ),
            ),
        )
    }

    @Composable
    private fun getTranslatorGroup(
        translationPreferences: TranslationPreferences,
        targetOfflinePackMissing: Boolean,
        onOpenTranslatorSelector: () -> Unit,
        onLlmModelPicker: (TranslationLlmProvider, PreferenceData<String>) -> Unit,
        onOpenModels: () -> Unit,
        onOpenTutorial: (ApiProviderGuide) -> Unit,
    ): Preference.PreferenceGroup {
        val enginePref = translationPreferences.novelTranslationEngine()
        val selectedIndex by enginePref.collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.GOOGLE
        val catalogEntry = TranslatorEngineCatalog.byOrdinal(selectedEngine.ordinal)
        val llmProvider = selectedEngine.llmProvider
        LaunchedEffect(llmProvider) {
            llmProvider?.let(translationPreferences::migrateLegacyLlmSettings)
        }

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
                        subtitle = stringResource(ATMR.strings.pref_online_consent_novel_sub),
                    ),
                )
            }
            addAll(
                buildTranslatorCredentialPreferences(
                    selectedEngine = selectedEngine,
                    translationPreferences = translationPreferences,
                    isNovel = true,
                    onLlmModelPicker = onLlmModelPicker,
                    onOpenTutorial = onOpenTutorial,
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
        }

        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_engine),
            preferenceItems = items.toImmutableList(),
        )
    }

    @Composable
    private fun getFormattingAndGlossaryGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_novel_group_formatting),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.novelTranslationPreserveHtml(),
                    title = stringResource(ATMR.strings.pref_novel_preserve_html),
                    subtitle = stringResource(ATMR.strings.pref_novel_preserve_html_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.novelTranslationAutoGlossary(),
                    title = stringResource(ATMR.strings.pref_novel_auto_glossary),
                    subtitle = stringResource(ATMR.strings.pref_novel_auto_glossary_sub),
                ),
            ),
        )
    }
}

object SettingsNovelAdvancedTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsNovelAdvancedTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_translation_advanced_entry

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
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
            getOfflineAndFallbackGroup(translationPreferences),
            getBatchQueueGroup(translationPreferences),
            getToolsGroup(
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
    private fun getOfflineAndFallbackGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_offline_fallback),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.novelTranslationStrictOfflineMode(),
                    title = stringResource(ATMR.strings.pref_novel_strict_offline),
                    subtitle = stringResource(ATMR.strings.pref_novel_strict_offline_sub),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.novelTranslationFallbackEngine(),
                    title = stringResource(ATMR.strings.pref_novel_fallback),
                    entries = TranslationFallbackEngine.entries
                        .associate { it.preferenceValue to localizedFallbackLabel(it) }
                        .toImmutableMap(),
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_novel_offline_nmt_note),
                ),
            ),
        )
    }

    @Composable
    private fun getBatchQueueGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val snapshot by NovelTranslator.batchQueue.items.composeCollectAsState()
        val activeJobs = snapshot.count { it.status.name in setOf("PENDING", "RUNNING") }
        val completedJobs = snapshot.count { it.status.name == "COMPLETED" }

        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_novel_group_batch),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.novelTranslationConcurrency(),
                    title = stringResource(ATMR.strings.pref_novel_concurrency),
                    entries = mapOf(
                        1 to stringResource(ATMR.strings.pref_novel_concurrency_1),
                        2 to stringResource(ATMR.strings.pref_novel_concurrency_2),
                        3 to stringResource(ATMR.strings.pref_novel_concurrency_3),
                        4 to stringResource(ATMR.strings.pref_novel_concurrency_4),
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_auto_translate_queue_status, activeJobs, completedJobs),
                ),
            ),
        )
    }

    @Composable
    private fun getToolsGroup(
        translationPreferences: TranslationPreferences,
        onOpenApiManager: (String?) -> Unit,
        onOpenRatings: () -> Unit,
    ): Preference.PreferenceGroup {
        val selectedIndex by translationPreferences.novelTranslationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.MLKIT
        val profilesJson by translationPreferences.apiCredentialProfilesJson().collectAsState()
        val storedProfilesCount = remember(profilesJson) {
            ApiCredentialsStore.loadAll(translationPreferences).size
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_translation_hub_shared_group),
            preferenceItems = persistentListOf(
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
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_translation_glossary_hint_summary),
                ),
            ),
        )
    }
}
