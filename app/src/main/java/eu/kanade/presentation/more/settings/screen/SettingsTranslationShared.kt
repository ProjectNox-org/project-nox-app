package eu.kanade.presentation.more.settings.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.localizedDisplayName
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.toImmutableMap
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.dialog_action_tutorial
import tachiyomi.i18n.at.dialog_badge_api_key
import tachiyomi.i18n.at.dialog_badge_free
import tachiyomi.i18n.at.dialog_badge_offline
import tachiyomi.i18n.at.dialog_local_offline_free
import tachiyomi.i18n.at.dialog_online_api_section
import tachiyomi.i18n.at.language_auto
import tachiyomi.i18n.at.language_chinese
import tachiyomi.i18n.at.language_english
import tachiyomi.i18n.at.language_japanese
import tachiyomi.i18n.at.language_korean
import tachiyomi.i18n.at.ocr_auto_smart_local
import tachiyomi.i18n.at.ocr_azure_vision_api
import tachiyomi.i18n.at.ocr_custom_vision_api
import tachiyomi.i18n.at.ocr_dbnet_hybrid
import tachiyomi.i18n.at.ocr_gemini_vision_api
import tachiyomi.i18n.at.ocr_google_vision_api
import tachiyomi.i18n.at.ocr_mlkit
import tachiyomi.i18n.at.ocr_paddle_v6_local
import tachiyomi.i18n.at.ocr_space_api
import tachiyomi.i18n.at.pref_azure_key
import tachiyomi.i18n.at.pref_azure_key_sub
import tachiyomi.i18n.at.pref_azure_region
import tachiyomi.i18n.at.pref_custom_openai_key
import tachiyomi.i18n.at.pref_custom_openai_model
import tachiyomi.i18n.at.pref_custom_openai_url
import tachiyomi.i18n.at.pref_deepl_api_key
import tachiyomi.i18n.at.pref_deepseek_key
import tachiyomi.i18n.at.pref_deepseek_model
import tachiyomi.i18n.at.pref_engine_api_key
import tachiyomi.i18n.at.pref_engine_model
import tachiyomi.i18n.at.pref_engine_model_novel
import tachiyomi.i18n.at.pref_engine_tutorial_title
import tachiyomi.i18n.at.pref_gemini_models
import tachiyomi.i18n.at.pref_groq_models
import tachiyomi.i18n.at.pref_libre_key
import tachiyomi.i18n.at.pref_libre_url
import tachiyomi.i18n.at.pref_mymemory_email
import tachiyomi.i18n.at.pref_mymemory_email_sub
import tachiyomi.i18n.at.pref_sub_deepl_api_key
import tachiyomi.i18n.at.pref_sub_engine_api_key
import tachiyomi.i18n.at.pref_target_lang_auto_app
import tachiyomi.i18n.at.translation_fallback_none
import tachiyomi.i18n.at.translator_azure
import tachiyomi.i18n.at.translator_custom_openai
import tachiyomi.i18n.at.translator_deepl
import tachiyomi.i18n.at.translator_deepseek
import tachiyomi.i18n.at.translator_gemini
import tachiyomi.i18n.at.translator_google
import tachiyomi.i18n.at.translator_groq
import tachiyomi.i18n.at.translator_libretranslate
import tachiyomi.i18n.at.translator_mlkit
import tachiyomi.i18n.at.translator_mymemory
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.core.common.preference.Preference as PreferenceData
import tachiyomi.i18n.at.language_arabic
import tachiyomi.i18n.at.language_dutch
import tachiyomi.i18n.at.language_french
import tachiyomi.i18n.at.language_german
import tachiyomi.i18n.at.language_indonesian
import tachiyomi.i18n.at.language_italian
import tachiyomi.i18n.at.language_polish
import tachiyomi.i18n.at.language_portuguese
import tachiyomi.i18n.at.language_russian
import tachiyomi.i18n.at.language_spanish
import tachiyomi.i18n.at.language_turkish
import tachiyomi.i18n.at.language_ukrainian
import tachiyomi.i18n.at.language_vietnamese
import tachiyomi.i18n.at.ocr_category_lan_pc
import tachiyomi.i18n.at.ocr_category_local_offline
import tachiyomi.i18n.at.ocr_category_online_api
import tachiyomi.i18n.at.ocr_mega_local
import tachiyomi.i18n.at.ocr_pc_server
import tachiyomi.i18n.at.pref_grok_models
import tachiyomi.i18n.at.translator_grok
import tachiyomi.i18n.at.translator_mega
import tachiyomi.i18n.at.translator_pricing_local_free
import tachiyomi.i18n.at.translator_pricing_online_api_key
import tachiyomi.i18n.at.translator_pricing_online_free
import tachiyomi.i18n.at.translator_pricing_self_hosted

internal enum class TranslationEngineSetting {
    LLM_API_KEY,
    LLM_MODEL,
    DEEPL_API_KEY,
}

internal fun translationEngineSettings(engine: TextTranslators): List<TranslationEngineSetting> {
    return when (engine) {
        TextTranslators.GEMINI,
        TextTranslators.GROQ,
        TextTranslators.GROK,
        -> listOf(
            TranslationEngineSetting.LLM_API_KEY,
            TranslationEngineSetting.LLM_MODEL,
        )
        TextTranslators.DEEPL -> listOf(TranslationEngineSetting.DEEPL_API_KEY)
        TextTranslators.MLKIT,
        TextTranslators.GOOGLE,
        TextTranslators.AZURE_TRANSLATOR,
        TextTranslators.DEEPSEEK,
        TextTranslators.LIBRE_TRANSLATE,
        TextTranslators.CUSTOM_OPENAI,
        TextTranslators.MYMEMORY,
        TextTranslators.MEGA,
        -> emptyList()
    }
}

internal fun translatorToProviderId(translator: TextTranslators): String? = when (translator) {
    TextTranslators.GEMINI -> ApiProviderMetadata.PROVIDER_TRANS_GEMINI
    TextTranslators.GROQ -> ApiProviderMetadata.PROVIDER_TRANS_GROQ
    TextTranslators.GROK -> ApiProviderMetadata.PROVIDER_TRANS_GROK
    TextTranslators.DEEPL -> ApiProviderMetadata.PROVIDER_TRANS_DEEPL
    TextTranslators.AZURE_TRANSLATOR -> ApiProviderMetadata.PROVIDER_TRANS_AZURE
    TextTranslators.DEEPSEEK -> ApiProviderMetadata.PROVIDER_TRANS_DEEPSEEK
    TextTranslators.LIBRE_TRANSLATE -> ApiProviderMetadata.PROVIDER_TRANS_LIBRE
    TextTranslators.CUSTOM_OPENAI -> ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI
    TextTranslators.MYMEMORY -> ApiProviderMetadata.PROVIDER_TRANS_MYMEMORY
    else -> null
}

@Composable
internal fun localizedSourceLanguageLabel(language: TextRecognizerLanguage): String {
    return when (language) {
        TextRecognizerLanguage.CHINESE -> stringResource(ATMR.strings.language_chinese)
        TextRecognizerLanguage.JAPANESE -> stringResource(ATMR.strings.language_japanese)
        TextRecognizerLanguage.KOREAN -> stringResource(ATMR.strings.language_korean)
        TextRecognizerLanguage.ENGLISH -> stringResource(ATMR.strings.language_english)
        TextRecognizerLanguage.PORTUGUESE -> stringResource(ATMR.strings.language_portuguese)
        TextRecognizerLanguage.SPANISH -> stringResource(ATMR.strings.language_spanish)
        TextRecognizerLanguage.FRENCH -> stringResource(ATMR.strings.language_french)
        TextRecognizerLanguage.GERMAN -> stringResource(ATMR.strings.language_german)
        TextRecognizerLanguage.ITALIAN -> stringResource(ATMR.strings.language_italian)
        TextRecognizerLanguage.INDONESIAN -> stringResource(ATMR.strings.language_indonesian)
        TextRecognizerLanguage.TURKISH -> stringResource(ATMR.strings.language_turkish)
        TextRecognizerLanguage.VIETNAMESE -> stringResource(ATMR.strings.language_vietnamese)
        TextRecognizerLanguage.POLISH -> stringResource(ATMR.strings.language_polish)
        TextRecognizerLanguage.DUTCH -> stringResource(ATMR.strings.language_dutch)
        TextRecognizerLanguage.RUSSIAN -> stringResource(ATMR.strings.language_russian)
        TextRecognizerLanguage.UKRAINIAN -> stringResource(ATMR.strings.language_ukrainian)
        TextRecognizerLanguage.ARABIC -> stringResource(ATMR.strings.language_arabic)
        else -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            val locale = remember(context.resources.configuration) {
                context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
            }
            remember(language, locale) { language.localizedDisplayName(locale) }
        }
    }
}

@Composable
internal fun localizedNovelSourceLanguageEntries(): ImmutableMap<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = remember(context.resources.configuration) {
        context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    }
    val autoLabel = stringResource(ATMR.strings.language_auto)
    return remember(locale, autoLabel) {
        val verified = TextTranslatorLanguage.verifiedSupportedTargetLanguages()
        val pinned = TextTranslatorLanguage.POPULAR_ORDER.filter { it in verified }
        val rest = verified.filterNot { it in pinned }.sortedBy { it.localizedDisplayName(locale) }
        buildMap {
            put("AUTO", autoLabel)
            (pinned + rest).forEach { lang ->
                put(lang.name, lang.localizedDisplayName(locale))
            }
        }.toImmutableMap()
    }
}

@Composable
internal fun localizedTargetLanguageEntries(): ImmutableMap<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = remember(context.resources.configuration) {
        context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    }
    return remember(locale) {
        val verified = eu.kanade.translation.translator.TextTranslatorLanguage.verifiedSupportedTargetLanguages()
        val pinned = eu.kanade.translation.translator.TextTranslatorLanguage.POPULAR_ORDER.filter { it in verified }
        val rest = verified.filterNot { it in pinned }.sortedBy { it.localizedDisplayName(locale) }
        (pinned + rest).associate { it.name to it.localizedDisplayName(locale) }.toImmutableMap()
    }
}

@Composable
internal fun localizedSourceLanguageEntries(includeAuto: Boolean = true): ImmutableMap<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = remember(context.resources.configuration) {
        context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    }
    val autoLabel = stringResource(ATMR.strings.language_auto)
    return remember(locale, includeAuto, autoLabel) {
        val all = eu.kanade.translation.recognizer.TextRecognizerLanguage.entries
        val pinned = eu.kanade.translation.recognizer.TextRecognizerLanguage.POPULAR_ORDER.filter { it in all }
        val rest = all.filterNot { it in pinned }.sortedBy { it.localizedDisplayName(locale) }
        buildMap {
            if (includeAuto) {
                put(TranslationPreferences.AUTO_SOURCE_LANGUAGE, autoLabel)
            }
            (pinned + rest).forEach { lang ->
                put(lang.name, lang.localizedDisplayName(locale))
            }
        }.toImmutableMap()
    }
}

@Composable
internal fun localizedNovelTargetLanguageEntries(): ImmutableMap<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = remember(context.resources.configuration) {
        context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    }
    val resolvedName = remember(context.resources.configuration) {
        val code = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.resolveTargetLanguageCode(
            defaultLang = "pt",
            targetContext = context,
            forceAuto = true,
        )
        TextTranslatorLanguage.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }?.localizedDisplayName(locale)
            ?: code.uppercase()
    }
    return buildMap {
        put(
            tachiyomi.domain.translation.TranslationPreferences.AUTO_TARGET_LANGUAGE,
            stringResource(ATMR.strings.pref_target_lang_auto_app, resolvedName),
        )
        val verified = TextTranslatorLanguage.verifiedSupportedTargetLanguages()
        val pinned = TextTranslatorLanguage.POPULAR_ORDER.filter { it in verified }
        val rest = verified.filterNot { it in pinned }.sortedBy { it.localizedDisplayName(locale) }
        (pinned + rest).forEach { put(it.name, it.localizedDisplayName(locale)) }
    }.toImmutableMap()
}

@Composable
internal fun localizedTranslatorLabel(translator: TextTranslators): String {
    return when (translator) {
        TextTranslators.MLKIT -> stringResource(ATMR.strings.translator_mlkit)
        TextTranslators.GOOGLE -> stringResource(ATMR.strings.translator_google)
        TextTranslators.GEMINI -> stringResource(ATMR.strings.translator_gemini)
        TextTranslators.GROQ -> stringResource(ATMR.strings.translator_groq)
        TextTranslators.GROK -> stringResource(ATMR.strings.translator_grok)
        TextTranslators.DEEPL -> stringResource(ATMR.strings.translator_deepl)
        TextTranslators.AZURE_TRANSLATOR -> stringResource(ATMR.strings.translator_azure)
        TextTranslators.DEEPSEEK -> stringResource(ATMR.strings.translator_deepseek)
        TextTranslators.LIBRE_TRANSLATE -> stringResource(ATMR.strings.translator_libretranslate)
        TextTranslators.CUSTOM_OPENAI -> stringResource(ATMR.strings.translator_custom_openai)
        TextTranslators.MYMEMORY -> stringResource(ATMR.strings.translator_mymemory)
        TextTranslators.MEGA -> stringResource(ATMR.strings.translator_mega)
    }
}

@Composable
internal fun localizedFallbackLabel(fallback: TranslationFallbackEngine): String {
    return when (fallback) {
        TranslationFallbackEngine.NONE -> stringResource(ATMR.strings.translation_fallback_none)
        TranslationFallbackEngine.ML_KIT -> stringResource(ATMR.strings.translator_mlkit)
        TranslationFallbackEngine.GOOGLE -> stringResource(ATMR.strings.translator_google)
        TranslationFallbackEngine.MYMEMORY -> stringResource(ATMR.strings.translator_mymemory)
    }
}

@Composable
internal fun localizedOcrEngineLabel(engine: OcrEngineType): String {
    return when (engine) {
        OcrEngineType.ML_KIT -> stringResource(ATMR.strings.ocr_mlkit)
        OcrEngineType.PADDLE_OCR -> stringResource(ATMR.strings.ocr_paddle_v6_local)
        OcrEngineType.AUTO_SMART -> stringResource(ATMR.strings.ocr_auto_smart_local)
        OcrEngineType.DBNET_HYBRID -> stringResource(ATMR.strings.ocr_dbnet_hybrid)
        OcrEngineType.OCR_SPACE -> stringResource(ATMR.strings.ocr_space_api)
        OcrEngineType.GEMINI_VISION -> stringResource(ATMR.strings.ocr_gemini_vision_api)
        OcrEngineType.GOOGLE_CLOUD_VISION -> stringResource(ATMR.strings.ocr_google_vision_api)
        OcrEngineType.AZURE_AI_VISION -> stringResource(ATMR.strings.ocr_azure_vision_api)
        OcrEngineType.CUSTOM_VISION_API -> stringResource(ATMR.strings.ocr_custom_vision_api)
        OcrEngineType.MEGA_OCR -> stringResource(ATMR.strings.ocr_mega_local)
        OcrEngineType.PC_SERVER -> stringResource(ATMR.strings.ocr_pc_server)
    }
}

@Composable
internal fun localizedLlmModelsActionLabel(provider: TranslationLlmProvider): String {
    return when (provider) {
        TranslationLlmProvider.GROQ -> stringResource(ATMR.strings.pref_groq_models)
        TranslationLlmProvider.GROK -> stringResource(ATMR.strings.pref_grok_models)
        TranslationLlmProvider.GEMINI -> stringResource(ATMR.strings.pref_gemini_models)
    }
}

/**
 * Builds credential, model, tutorial, and endpoint preferences for the active translator engine,
 * shared cleanly between Manga and Novel translation settings screens.
 */
@Composable
internal fun buildTranslatorCredentialPreferences(
    selectedEngine: TextTranslators,
    translationPreferences: TranslationPreferences,
    isNovel: Boolean,
    onLlmModelPicker: (TranslationLlmProvider, PreferenceData<String>) -> Unit,
    onOpenTutorial: (ApiProviderGuide) -> Unit,
): List<Preference.PreferenceItem<out Any, out Any>> {
    val engineSettings = translationEngineSettings(selectedEngine)
    val llmProvider = selectedEngine.llmProvider
    val items = mutableListOf<Preference.PreferenceItem<out Any, out Any>>()

    translatorToProviderId(selectedEngine)?.let(ApiProviderMetadata::get)?.let { guide ->
        items.add(
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_engine_tutorial_title, guide.title),
                subtitle = guide.freeTierSummary,
                widget = {
                    IconButton(onClick = { onOpenTutorial(guide) }) {
                        Icon(
                            Icons.AutoMirrored.Outlined.HelpOutline,
                            contentDescription = stringResource(ATMR.strings.dialog_action_tutorial),
                        )
                    }
                },
                onClick = { onOpenTutorial(guide) },
            ),
        )
    }

    if (TranslationEngineSetting.LLM_API_KEY in engineSettings && llmProvider != null) {
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = translationPreferences.llmApiKey(llmProvider),
                subtitle = stringResource(ATMR.strings.pref_sub_engine_api_key),
                title = stringResource(ATMR.strings.pref_engine_api_key),
            ),
        )
    }

    if (TranslationEngineSetting.LLM_MODEL in engineSettings && llmProvider != null) {
        val modelPref = if (isNovel) {
            translationPreferences.novelLlmModel(llmProvider)
        } else {
            translationPreferences.llmModel(llmProvider)
        }
        val title = if (isNovel) {
            stringResource(ATMR.strings.pref_engine_model_novel)
        } else {
            stringResource(ATMR.strings.pref_engine_model)
        }
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = modelPref,
                title = title,
                secondaryActionLabel = localizedLlmModelsActionLabel(llmProvider),
                onSecondaryAction = { onLlmModelPicker(llmProvider, modelPref) },
            ),
        )
    }

    if (TranslationEngineSetting.DEEPL_API_KEY in engineSettings) {
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = translationPreferences.deepLApiKey(),
                subtitle = stringResource(ATMR.strings.pref_sub_deepl_api_key),
                title = stringResource(ATMR.strings.pref_deepl_api_key),
            ),
        )
    }

    when (selectedEngine) {
        TextTranslators.AZURE_TRANSLATOR -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureTranslatorApiKey(),
                    title = stringResource(ATMR.strings.pref_azure_key),
                    subtitle = stringResource(ATMR.strings.pref_azure_key_sub),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureTranslatorRegion(),
                    title = stringResource(ATMR.strings.pref_azure_region),
                ),
            )
        }
        TextTranslators.DEEPSEEK -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.deepSeekApiKey(),
                    title = stringResource(ATMR.strings.pref_deepseek_key),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.deepSeekModel(),
                    title = stringResource(ATMR.strings.pref_deepseek_model),
                ),
            )
        }
        TextTranslators.LIBRE_TRANSLATE -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.libreTranslateUrl(),
                    title = stringResource(ATMR.strings.pref_libre_url),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.libreTranslateApiKey(),
                    title = stringResource(ATMR.strings.pref_libre_key),
                ),
            )
        }
        TextTranslators.CUSTOM_OPENAI -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiEndpoint(),
                    title = stringResource(ATMR.strings.pref_custom_openai_url),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiModel(),
                    title = stringResource(ATMR.strings.pref_custom_openai_model),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiApiKey(),
                    title = stringResource(ATMR.strings.pref_custom_openai_key),
                ),
            )
        }
        TextTranslators.MYMEMORY, TextTranslators.MEGA -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.myMemoryEmail(),
                    title = stringResource(ATMR.strings.pref_mymemory_email),
                    subtitle = stringResource(ATMR.strings.pref_mymemory_email_sub),
                ),
            )
        }
        else -> Unit
    }

    return items
}

@Composable
internal fun localizedOcrCategoryLabel(type: OcrEngineType): String {
    return when (type) {
        OcrEngineType.PC_SERVER -> stringResource(ATMR.strings.ocr_category_lan_pc)
        OcrEngineType.OCR_SPACE,
        OcrEngineType.GEMINI_VISION,
        OcrEngineType.GOOGLE_CLOUD_VISION,
        OcrEngineType.AZURE_AI_VISION,
        OcrEngineType.CUSTOM_VISION_API,
        -> stringResource(ATMR.strings.ocr_category_online_api)
        else -> stringResource(ATMR.strings.ocr_category_local_offline)
    }
}

@Composable
internal fun localizedTranslatorPricingSummary(info: eu.kanade.translation.translator.TranslatorEngineRatingInfo): String {
    return when {
        info.id == "libre_translate" || info.id == "custom_openai" ->
            stringResource(ATMR.strings.translator_pricing_self_hosted)
        info.isLocalOffline ->
            stringResource(ATMR.strings.translator_pricing_local_free)
        info.requiresApiKey ->
            stringResource(ATMR.strings.translator_pricing_online_api_key)
        else ->
            stringResource(ATMR.strings.translator_pricing_online_free)
    }
}

@Composable
internal fun localizedEngineModeBadge(isLocalOffline: Boolean): String {
    return if (isLocalOffline) {
        stringResource(ATMR.strings.dialog_badge_offline)
    } else {
        stringResource(ATMR.strings.dialog_online_api_section)
    }
}

@Composable
internal fun localizedEnginePricingTag(isLocalOffline: Boolean, requiresApiKey: Boolean): String {
    return when {
        isLocalOffline -> stringResource(ATMR.strings.dialog_local_offline_free)
        requiresApiKey -> stringResource(ATMR.strings.dialog_badge_api_key)
        else -> stringResource(ATMR.strings.dialog_badge_free)
    }
}
