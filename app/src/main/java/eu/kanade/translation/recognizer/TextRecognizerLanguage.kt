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
    RUSSIAN(TranslateLanguage.RUSSIAN, "Russian"),
    UKRAINIAN(TranslateLanguage.UKRAINIAN, "Ukrainian"),
    ARABIC(TranslateLanguage.ARABIC, "Arabic"),
    // Expanded verified Latin script languages (backed by PP-OCRv5 latin + ML Kit Latin)
    CZECH(TranslateLanguage.CZECH, "Czech"),
    ROMANIAN(TranslateLanguage.ROMANIAN, "Romanian"),
    HUNGARIAN(TranslateLanguage.HUNGARIAN, "Hungarian"),
    SWEDISH(TranslateLanguage.SWEDISH, "Swedish"),
    NORWEGIAN(TranslateLanguage.NORWEGIAN, "Norwegian"),
    DANISH(TranslateLanguage.DANISH, "Danish"),
    FINNISH(TranslateLanguage.FINNISH, "Finnish"),
    MALAY(TranslateLanguage.MALAY, "Malay"),
    TAGALOG(TranslateLanguage.TAGALOG, "Tagalog"),
    CROATIAN(TranslateLanguage.CROATIAN, "Croatian"),
    SLOVAK(TranslateLanguage.SLOVAK, "Slovak"),
    SLOVENIAN(TranslateLanguage.SLOVENIAN, "Slovenian"),
    LITHUANIAN(TranslateLanguage.LITHUANIAN, "Lithuanian"),
    LATVIAN(TranslateLanguage.LATVIAN, "Latvian"),
    ESTONIAN(TranslateLanguage.ESTONIAN, "Estonian"),
    CATALAN(TranslateLanguage.CATALAN, "Catalan"),
    GALICIAN(TranslateLanguage.GALICIAN, "Galician"),
    AFRIKAANS(TranslateLanguage.AFRIKAANS, "Afrikaans"),
    ALBANIAN(TranslateLanguage.ALBANIAN, "Albanian"),
    ICELANDIC(TranslateLanguage.ICELANDIC, "Icelandic"),
    WELSH(TranslateLanguage.WELSH, "Welsh"),
    ESPERANTO(TranslateLanguage.ESPERANTO, "Esperanto"),
    SWAHILI(TranslateLanguage.SWAHILI, "Swahili"),
    MALTESE(TranslateLanguage.MALTESE, "Maltese"),
    // Expanded verified Cyrillic script languages (backed by PP-OCRv5 cyrillic)
    BULGARIAN(TranslateLanguage.BULGARIAN, "Bulgarian"),
    BELARUSIAN(TranslateLanguage.BELARUSIAN, "Belarusian"),
    SERBIAN("sr", "Serbian"),
    MACEDONIAN(TranslateLanguage.MACEDONIAN, "Macedonian"),
    // Expanded verified Arabic script languages (backed by PP-OCRv5 arabic)
    PERSIAN(TranslateLanguage.PERSIAN, "Persian"),
    URDU(TranslateLanguage.URDU, "Urdu"),
    // Rodada 05.9: Expanded verified non-Latin script languages (backed by PP-OCRv5 ONNX packs / ML Kit fallback)
    HINDI(TranslateLanguage.HINDI, "Hindi"),
    MARATHI(TranslateLanguage.MARATHI, "Marathi"),
    NEPALI("ne", "Nepali"),
    THAI(TranslateLanguage.THAI, "Thai"),
    GREEK(TranslateLanguage.GREEK, "Greek"),
    TAMIL(TranslateLanguage.TAMIL, "Tamil"),
    TELUGU(TranslateLanguage.TELUGU, "Telugu"),
    HEBREW(TranslateLanguage.HEBREW, "Hebrew"),
    BENGALI(TranslateLanguage.BENGALI, "Bengali"),
    ;

    val isCjkScript: Boolean
        get() = this == CHINESE || this == JAPANESE || this == KOREAN

    val isCyrillicScript: Boolean
        get() = this == RUSSIAN || this == UKRAINIAN || this == BULGARIAN ||
            this == BELARUSIAN || this == SERBIAN || this == MACEDONIAN

    val isArabicScript: Boolean
        get() = this == ARABIC || this == PERSIAN || this == URDU

    val isDevanagariScript: Boolean
        get() = this == HINDI || this == MARATHI || this == NEPALI

    val isThaiScript: Boolean
        get() = this == THAI

    val isGreekScript: Boolean
        get() = this == GREEK

    val isTamilScript: Boolean
        get() = this == TAMIL

    val isTeluguScript: Boolean
        get() = this == TELUGU

    val isHebrewScript: Boolean
        get() = this == HEBREW

    val isBengaliScript: Boolean
        get() = this == BENGALI

    val isLatinScript: Boolean
        get() = !isCjkScript && !isCyrillicScript && !isArabicScript &&
            !isDevanagariScript && !isThaiScript && !isGreekScript &&
            !isTamilScript && !isTeluguScript && !isHebrewScript && !isBengaliScript

    fun localizedDisplayName(locale: java.util.Locale = java.util.Locale.getDefault()): String {
        val tag = when (this) {
            PORTUGUESE -> "pt-BR"
            CHINESE -> "zh"
            else -> code
        }
        val name = java.util.Locale.forLanguageTag(tag).getDisplayName(locale)
        return name.takeIf { it.isNotBlank() && !it.equals(tag, ignoreCase = true) }
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
            ?: label
    }

    companion object {
        const val AUTO_PREF_VALUE = "AUTO"

        val POPULAR_ORDER: List<TextRecognizerLanguage> = listOf(
            ENGLISH, JAPANESE, KOREAN, CHINESE, PORTUGUESE, SPANISH,
            FRENCH, GERMAN, ITALIAN, RUSSIAN, ARABIC, INDONESIAN,
        )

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
                "ru", "russian" -> RUSSIAN
                "uk", "ua", "ukrainian" -> UKRAINIAN
                "ar", "arabic" -> ARABIC
                "cs", "czech" -> CZECH
                "ro", "romanian" -> ROMANIAN
                "hu", "hungarian" -> HUNGARIAN
                "sv", "swedish" -> SWEDISH
                "no", "nb", "nn", "norwegian" -> NORWEGIAN
                "da", "danish" -> DANISH
                "fi", "finnish" -> FINNISH
                "ms", "malay" -> MALAY
                "tl", "fil", "tagalog", "filipino" -> TAGALOG
                "hr", "croatian" -> CROATIAN
                "sk", "slovak" -> SLOVAK
                "sl", "slovenian" -> SLOVENIAN
                "hi", "hindi" -> HINDI
                "mr", "marathi" -> MARATHI
                "ne", "nepali" -> NEPALI
                "th", "thai" -> THAI
                "el", "greek" -> GREEK
                "ta", "tamil" -> TAMIL
                "te", "telugu" -> TELUGU
                "he", "iw", "hebrew" -> HEBREW
                "bn", "bengali" -> BENGALI
                "lt", "lithuanian" -> LITHUANIAN
                "lv", "latvian" -> LATVIAN
                "et", "estonian" -> ESTONIAN
                "ca", "catalan" -> CATALAN
                "gl", "galician" -> GALICIAN
                "af", "afrikaans" -> AFRIKAANS
                "sq", "albanian" -> ALBANIAN
                "is", "icelandic" -> ICELANDIC
                "cy", "welsh" -> WELSH
                "eo", "esperanto" -> ESPERANTO
                "sw", "swahili" -> SWAHILI
                "mt", "maltese" -> MALTESE
                "bg", "bulgarian" -> BULGARIAN
                "be", "belarusian" -> BELARUSIAN
                "sr", "serbian" -> SERBIAN
                "mk", "macedonian" -> MACEDONIAN
                "fa", "persian", "farsi" -> PERSIAN
                "ur", "urdu" -> URDU
                else -> ENGLISH
            }
        }
    }
}
