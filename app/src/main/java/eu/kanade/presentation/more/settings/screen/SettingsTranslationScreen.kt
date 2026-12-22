package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.pref_category_translations
import tachiyomi.i18n.at.pref_translation_api_manager_summary
import tachiyomi.i18n.at.pref_translation_api_manager_title
import tachiyomi.i18n.at.pref_translation_engine_catalog_summary
import tachiyomi.i18n.at.pref_translation_engine_catalog_title
import tachiyomi.i18n.at.pref_translation_glossary_hint_summary
import tachiyomi.i18n.at.pref_translation_hub_manga_summary
import tachiyomi.i18n.at.pref_translation_hub_manga_title
import tachiyomi.i18n.at.pref_translation_hub_novel_summary
import tachiyomi.i18n.at.pref_translation_hub_novel_title
import tachiyomi.i18n.at.pref_translation_hub_shared_group
import tachiyomi.i18n.at.pref_translation_offline_models_summary
import tachiyomi.i18n.at.pref_translation_offline_models_title
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.at.ocr_mega_local
import tachiyomi.i18n.at.translator_mega
import tachiyomi.i18n.pref_translation_active_status
import tachiyomi.i18n.pref_translation_tutorial_summary
import tachiyomi.i18n.pref_translation_tutorial_title

object SettingsTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_category_translations

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val navigator = LocalNavigator.currentOrThrow
        var showRatingsDialog by remember { mutableStateOf(false) }
        var showApiManager by remember { mutableStateOf(false) }

        val profilesJson by translationPreferences.apiCredentialProfilesJson().collectAsState()
        val storedProfilesCount = remember(profilesJson) {
            ApiCredentialsStore.loadAll(translationPreferences).size
        }

        if (showRatingsDialog) {
            EngineComparisonCatalogDialog(onDismissRequest = { showRatingsDialog = false })
        }
        if (showApiManager) {
            ApiCredentialManagerDialog(
                preferences = translationPreferences,
                initialProviderId = null,
                onDismissRequest = { showApiManager = false },
            )
        }

        val activeOcrOrdinal by translationPreferences.ocrEngine().collectAsState()
        val activeTransOrdinal by translationPreferences.translationEngine().collectAsState()
        val megaOcrDisplay = stringResource(ATMR.strings.ocr_mega_local).substringBefore(" (")
        val megaTransDisplay = stringResource(ATMR.strings.translator_mega).substringBefore(" (")
        val activeOcrLabel = when (val engine = OcrEngineType.entries.getOrNull(activeOcrOrdinal)) {
            null, OcrEngineType.MEGA_OCR -> megaOcrDisplay
            OcrEngineType.ML_KIT -> "Google ML Kit"
            OcrEngineType.PADDLE_OCR -> "PaddleOCR"
            OcrEngineType.AUTO_SMART -> "Auto Smart"
            OcrEngineType.DBNET_HYBRID -> "DBNet Hybrid"
            OcrEngineType.PC_SERVER -> "PC OCR"
            else -> engine.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        }
        val activeTransLabel = when (val translator = TextTranslators.entries.getOrNull(activeTransOrdinal)) {
            null, TextTranslators.MEGA -> megaTransDisplay
            else -> translator.label.substringBefore(" [")
        }

        return listOf(
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_hub_manga_title),
                subtitle = stringResource(
                    MR.strings.pref_translation_active_status,
                    activeOcrLabel,
                    activeTransLabel,
                ),
                onClick = { navigator.push(SettingsMangaTranslationScreen) },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_hub_novel_title),
                subtitle = stringResource(ATMR.strings.pref_translation_hub_novel_summary),
                onClick = { navigator.push(SettingsNovelTranslationScreen) },
            ),
            Preference.PreferenceGroup(
                title = stringResource(ATMR.strings.pref_translation_hub_shared_group),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_translation_api_manager_title),
                        subtitle = stringResource(
                            ATMR.strings.pref_translation_api_manager_summary,
                            storedProfilesCount,
                        ),
                        onClick = { showApiManager = true },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_translation_offline_models_title),
                        subtitle = stringResource(ATMR.strings.pref_translation_offline_models_summary),
                        onClick = { navigator.push(SettingsOcrModelsScreen) },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_translation_engine_catalog_title),
                        subtitle = stringResource(ATMR.strings.pref_translation_engine_catalog_summary),
                        onClick = { showRatingsDialog = true },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_translation_tutorial_title),
                        subtitle = stringResource(MR.strings.pref_translation_tutorial_summary),
                        onClick = {
                            navigator.push(NoxExclusiveTutorialScreen(NoxExclusiveTutorialTopic.TRANSLATION))
                        },
                    ),
                    Preference.PreferenceItem.InfoPreference(
                        title = stringResource(ATMR.strings.pref_translation_glossary_hint_summary),
                    ),
                ),
            ),
        )
    }
}
