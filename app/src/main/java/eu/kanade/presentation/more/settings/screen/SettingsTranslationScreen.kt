package eu.kanade.presentation.more.settings.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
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
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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

        val activeOcr = runCatching { translationPreferences.ocrEngine().get() }.getOrDefault(9)
        val activeTrans = runCatching { translationPreferences.translationEngine().get() }.getOrDefault(10)

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(ATMR.strings.pref_category_translations),
            ) {
                NoxExclusiveHeroCard(
                    icon = Icons.Outlined.Translate,
                    title = "Tradução Automática Nox",
                    subtitle = "Mega Tradutor + Mega OCR locais e gratuitos sem exigir API ou PC.",
                    badgeText = if (activeOcr == 9 && activeTrans == 10) "Mega Ativo" else "Personalizado",
                    badgeActive = true,
                    primaryActionLabel = "Mangás",
                    onPrimaryAction = { navigator.push(SettingsMangaTranslationScreen) },
                    secondaryActionLabel = "Modelos locais",
                    onSecondaryAction = { navigator.push(SettingsOcrModelsScreen) },
                    onOpenTutorial = {
                        navigator.push(NoxExclusiveTutorialScreen(NoxExclusiveTutorialTopic.TRANSLATION))
                    },
                )
            },
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_hub_manga_title),
                subtitle = stringResource(ATMR.strings.pref_translation_hub_manga_summary),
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
                        subtitle = stringResource(ATMR.strings.pref_translation_api_manager_summary, storedProfilesCount),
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
                    Preference.PreferenceItem.InfoPreference(
                        title = stringResource(ATMR.strings.pref_translation_glossary_hint_summary),
                    ),
                ),
            ),
        )
    }
}
