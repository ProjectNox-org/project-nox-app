package eu.kanade.translation.translator

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import eu.kanade.translation.TranslationRequestOrigin
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.Closeable

interface TextTranslator : Closeable {
    val fromLang: TextRecognizerLanguage
    val toLang: TextTranslatorLanguage
    suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext = ComicTranslationContext.EMPTY,
    )
}

data class ComicTranslationContext(
    val mangaTitle: String,
    val chapterName: String,
    val onProgress: ((completedPages: Int, totalPages: Int, completedBatches: Int, totalBatches: Int) -> Unit)? = null,
    val previousLines: List<Pair<String, String>> = emptyList(),
    val sourceLanguage: String = "",
    val targetLanguage: String = "",
) {
    companion object {
        val EMPTY = ComicTranslationContext(mangaTitle = "", chapterName = "")
    }
}

enum class TextTranslators(
    val label: String,
    val llmProvider: TranslationLlmProvider? = null,
) {
    MLKIT("MlKit (On Device)"),
    GOOGLE("Google Translate"),
    GEMINI("Gemini AI [API KEY]", TranslationLlmProvider.GEMINI),
    GROQ("Groq Cloud [API KEY]", TranslationLlmProvider.GROQ),
    DEEPL("DeepL [API KEY]"),
    AZURE_TRANSLATOR("Azure Translator [F0 / API KEY]"),
    DEEPSEEK("DeepSeek [API KEY]"),
    LIBRE_TRANSLATE("LibreTranslate [Open Source]"),
    CUSTOM_OPENAI("Custom OpenAI / Ollama [API]"),
    MYMEMORY("MyMemory [Online Gratuito]"),
    MEGA("Ultra Tradução [Recomendado • Híbrido Gratuito]"),
    GROK("Grok (xAI) [API KEY]", TranslationLlmProvider.GROK),
    ;

    val isLocalOffline: Boolean
        get() = this == MLKIT

    fun resolveEffectiveEngine(
        pref: TranslationPreferences,
        toLang: TextTranslatorLanguage,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslators {
        val strictOffline = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false)
        if (strictOffline) {
            return if (this == MEGA) MEGA else MLKIT
        }
        val consentGranted = runCatching { pref.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        if (this == MEGA) return MEGA
        // Never transmit recognized text externally during unattended background downloads until user consents.
        if (origin == TranslationRequestOrigin.DOWNLOAD_COMPLETION &&
            !isLocalOffline &&
            !consentGranted &&
            toLang in TextTranslatorLanguage.mlkitSupportedLanguages()
        ) {
            return MLKIT
        }
        return this
    }

    fun build(
        pref: TranslationPreferences = Injekt.get(),
        fromLang: TextRecognizerLanguage = TextRecognizerLanguage.fromPref(pref.translateFromLanguage()),
        toLang: TextTranslatorLanguage = TextTranslatorLanguage.fromPref(pref.translateToLanguage()),
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslator {
        val strictOffline = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false)
        check(!strictOffline || this == MLKIT || this == MEGA) {
            "Modo estritamente offline ativo: motor online '$label' bloqueado para evitar chamadas de rede."
        }
        val effectiveEngine = resolveEffectiveEngine(pref, toLang, origin)
        val consentGranted = runCatching { pref.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        val delegate = effectiveEngine.buildRaw(pref, fromLang, toLang, strictOffline, consentGranted)
        val rawFallback = if (strictOffline || effectiveEngine == MEGA) {
            null
        } else {
            TranslationFallbackEngine
                .fromValue(pref.translationFallbackEngine().get())
                .resolve(
                    primary = effectiveEngine,
                    mlKitTargetSupported = toLang in TextTranslatorLanguage.mlkitSupportedLanguages(),
                )
        }
        val fallback = when {
            effectiveEngine == MLKIT && (strictOffline || !isDeviceOnline()) -> null
            origin == TranslationRequestOrigin.DOWNLOAD_COMPLETION &&
                rawFallback != null &&
                !rawFallback.isLocalOffline &&
                !consentGranted -> null
            else -> rawFallback
        }
        val refusalFallbackFactory: (() -> TextTranslator)? = if (!strictOffline && effectiveEngine.llmProvider != null) {
            {
                val safeFallbackEngine = if (isDeviceOnline()) GOOGLE else MLKIT
                safeFallbackEngine.buildRaw(pref, fromLang, toLang, strictOffline, consentGranted = true)
            }
        } else {
            null
        }
        return ReliableTextTranslator(
            delegate = delegate,
            retryFactory = { effectiveEngine.buildRaw(pref, fromLang, toLang, strictOffline, consentGranted) },
            fallbackFactory = fallback?.let { engine ->
                { engine.buildRaw(pref, fromLang, toLang, strictOffline, consentGranted) }
            },
            refusalFallbackFactory = refusalFallbackFactory,
            deferGoogleRateLimitToAutoResume = (
                (effectiveEngine == GOOGLE || effectiveEngine == MEGA) &&
                    origin != TranslationRequestOrigin.DOWNLOAD_COMPLETION
                ),
        )
    }

    private fun isDeviceOnline(): Boolean = runCatching {
        val app = Injekt.get<Application>()
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    private fun buildRaw(
        pref: TranslationPreferences,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        strictOffline: Boolean = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false),
        consentGranted: Boolean = runCatching { pref.onlineTranslationConsentGranted().get() }.getOrDefault(false),
    ): TextTranslator {
        check(!strictOffline || this == MLKIT || this == MEGA) {
            "Modo estritamente offline ativo: motor online '$label' bloqueado."
        }
        val maxOutputTokens = pref.translationEngineMaxOutputTokens().get().toIntOrNull() ?: 8914
        val temperature = pref.translationEngineTemperature().get().toFloatOrNull()
            ?.coerceIn(0f, 0.5f)
            ?: 0.3f
        llmProvider?.let(pref::migrateLegacyLlmSettings)
        val modelName = llmProvider?.let { pref.llmModel(it).get() }.orEmpty()
        val apiKey = llmProvider?.let { pref.llmApiKey(it).get() }.orEmpty()
        return when (this) {
            MLKIT -> MLKitTranslator(fromLang, toLang, strictOffline = strictOffline)
            GOOGLE -> GoogleTranslator(fromLang, toLang)
            GEMINI -> GeminiTranslator(fromLang, toLang, apiKey, modelName, maxOutputTokens, temperature)
            GROQ -> GroqTranslator(fromLang, toLang, apiKey, modelName, maxOutputTokens, temperature)
            GROK -> GroqTranslator(
                fromLang = fromLang,
                toLang = toLang,
                apiKey = apiKey,
                modelName = modelName,
                maxOutputToken = maxOutputTokens,
                temp = temperature,
                endpointUrl = XAI_GROK_CHAT_COMPLETIONS_URL,
                providerId = TranslationProviderId.GROK,
            )
            DEEPL -> DeepLTranslator(fromLang, toLang, pref.deepLApiKey().get())
            AZURE_TRANSLATOR -> AzureTextTranslator(fromLang, toLang, pref)
            DEEPSEEK -> DeepSeekTextTranslator(fromLang, toLang, pref)
            LIBRE_TRANSLATE -> LibreTranslateTextTranslator(fromLang, toLang, pref)
            CUSTOM_OPENAI -> CustomOpenAiTextTranslator(fromLang, toLang, pref)
            MYMEMORY -> MyMemoryTranslator(fromLang, toLang, contactEmail = pref.myMemoryEmail().get())
            MEGA -> MegaTranslator(
                fromLang = fromLang,
                toLang = toLang,
                contactEmail = pref.myMemoryEmail().get(),
                strictOffline = strictOffline,
                onlineConsentGranted = consentGranted,
                isOnlineFn = ::isDeviceOnline,
            )
        }
    }

    companion object {
        fun fromPref(pref: Preference<Int>): TextTranslators {
            val translator = entries.getOrNull(pref.get())
            if (translator == null) {
                pref.set(MEGA.ordinal)
                return MEGA
            }
            return translator
        }
    }
}
