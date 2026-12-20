package eu.kanade.translation.recognizer

import com.google.mlkit.nl.translate.TranslateLanguage
import tachiyomi.core.common.preference.Preference

enum class TextRecognizerLanguage(var code: String, val label: String) {
    CHINESE(TranslateLanguage.CHINESE, "Chinese (trad/sim)"),
    JAPANESE(TranslateLanguage.JAPANESE, "Japanese"),
    KOREAN(TranslateLanguage.KOREAN, "Korean"),
    ENGLISH(TranslateLanguage.ENGLISH, "English"),
    PORTUGUESE(TranslateLanguage.PORTUGUESE, "Portuguese"),
    SPANISH(TranslateLanguage.SPANISH, "Spanish"),
    FRENCH(TranslateLanguage.FRENCH, "French"),
    GERMAN(TranslateLanguage.GERMAN, "German"),
    ITALIAN(TranslateLanguage.ITALIAN, "Italian"),
    INDONESIAN(TranslateLanguage.INDONESIAN, "Indonesian"),
    TURKISH(TranslateLanguage.TURKISH, "Turkish"),
    VIETNAMESE(TranslateLanguage.VIETNAMESE, "Vietnamese"),
    POLISH(TranslateLanguage.POLISH, "Polish"),
    DUTCH(TranslateLanguage.DUTCH, "Dutch"),
    ;

    val isLatinScript: Boolean
        get() = this != CHINESE && this != JAPANESE && this != KOREAN

    companion object {
        const val AUTO_PREF_VALUE = "AUTO"

        fun fromPref(
            pref: Preference<String>,
            sourceLangCode: String? = null,
        ): TextRecognizerLanguage = resolveSourceLanguage(pref, sourceLangCode)

        fun resolveSourceLanguage(
            pref: Preference<String>,
            sourceLangCode: String? = null,
        ): TextRecognizerLanguage {
            val raw = pref.get().trim()
            if (raw.isEmpty() || raw.equals(AUTO_PREF_VALUE, ignoreCase = true)) {
                return forSourceLangCode(sourceLangCode)
            }
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: entries.firstOrNull { it.code.equals(raw.substringBefore('-').substringBefore('_'), ignoreCase = true) }
                ?: forSourceLangCode(sourceLangCode)
        }

        fun forSourceLangCode(langCode: String?): TextRecognizerLanguage {
            val clean = langCode?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_').orEmpty()
            return when (clean) {
                "ja", "jp", "japanese" -> JAPANESE
                "ko", "kr", "korean" -> KOREAN
                "zh", "cn", "chinese" -> CHINESE
                "pt", "ptbr", "portuguese" -> PORTUGUESE
                "es", "spanish" -> SPANISH
                "fr", "french" -> FRENCH
                "de", "german" -> GERMAN
                "it", "italian" -> ITALIAN
                "id", "in", "indonesian" -> INDONESIAN
                "tr", "turkish" -> TURKISH
                "vi", "vietnamese" -> VIETNAMESE
                "pl", "polish" -> POLISH
                "nl", "dutch" -> DUTCH
                else -> ENGLISH
            }
        }
    }
}
