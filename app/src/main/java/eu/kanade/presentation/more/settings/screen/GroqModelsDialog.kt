package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import eu.kanade.translation.translator.GroqModelInfo
import eu.kanade.translation.translator.GroqModelsCatalog
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.groq_models_empty
import tachiyomi.i18n.at.groq_models_error
import tachiyomi.i18n.at.groq_models_loading
import tachiyomi.i18n.at.groq_models_missing_key_hint
import tachiyomi.i18n.at.groq_models_title
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.pref_grok_models

@Composable
internal fun GroqModelsDialog(
    preference: Preference<String>,
    apiKey: String,
    isGrokXai: Boolean = false,
    onDismissRequest: () -> Unit,
) {
    if (isGrokXai) {
        val xaiDefaults = listOf(
            LlmModelDialogItem(id = "grok-3-mini", name = "Grok 3 Mini", contextLength = 131072, isRecommended = true),
            LlmModelDialogItem(id = "grok-3", name = "Grok 3", contextLength = 131072, isRecommended = true),
            LlmModelDialogItem(id = "grok-2-latest", name = "Grok 2 Latest", contextLength = 131072),
        )
        LlmModelsPickerDialog(
            preference = preference,
            apiKey = apiKey,
            title = stringResource(ATMR.strings.pref_grok_models),
            loadingText = stringResource(ATMR.strings.groq_models_loading),
            errorText = stringResource(ATMR.strings.groq_models_error),
            missingKeyHint = "Exibindo modelos xAI recomendados. Adicione sua chave xAI para usar modelos Grok.",
            emptyText = stringResource(ATMR.strings.groq_models_empty),
            initialModels = xaiDefaults,
            fetchModels = { xaiDefaults },
            showFreeBadge = false,
            onDismissRequest = onDismissRequest,
        )
        return
    }
    LlmModelsPickerDialog(
        preference = preference,
        apiKey = apiKey,
        title = stringResource(ATMR.strings.groq_models_title),
        loadingText = stringResource(ATMR.strings.groq_models_loading),
        errorText = stringResource(ATMR.strings.groq_models_error),
        missingKeyHint = stringResource(ATMR.strings.groq_models_missing_key_hint),
        emptyText = stringResource(ATMR.strings.groq_models_empty),
        initialModels = GroqModelsCatalog.curatedDefaults.map { it.toDialogItem() },
        fetchModels = { key -> GroqModelsCatalog.fetchModels(key).map { it.toDialogItem() } },
        showFreeBadge = false,
        onDismissRequest = onDismissRequest,
    )
}

private fun GroqModelInfo.toDialogItem() = LlmModelDialogItem(
    id = id,
    name = name,
    contextLength = contextLength,
    supportsVision = supportsVision,
    isRecommended = isRecommended,
)
