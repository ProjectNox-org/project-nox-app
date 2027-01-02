package eu.kanade.tachiyomi.util.system

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.last_used_source
import tachiyomi.i18n.multi_lang
import tachiyomi.i18n.other_source
import tachiyomi.i18n.pinned_sources
import java.util.Locale

/**
 * Utility class to change the application's language in runtime.
 */
object LocaleHelper {

    /**
     * Sorts by display name, except keeps the "all" (displayed as "Multi") locale at the top.
     */
    val comparator = { a: String, b: String ->
        if (a == "all") {
            -1
        } else if (b == "all") {
            1
        } else {
            getLocalizedDisplayName(a).compareTo(getLocalizedDisplayName(b))
        }
    }

    /**
     * Normalizes novel plugin language strings/names to standard BCP-47 / ISO language codes.
     */
    fun mapNovelLangToCode(rawLang: String): String {
        val clean = rawLang.trim().removePrefix("\u200e").removePrefix("\u200f").lowercase()
        return when {
            clean.contains("brasil") || clean.contains("brazil") || clean == "pt-br" || clean == "pt_br" -> "pt-BR"
            clean.contains("portugal") || clean == "pt-pt" || clean == "pt_pt" || clean == "pt" -> "pt"
            clean.contains("portugu") -> "pt-BR"
            clean.contains("english") || clean == "en" -> "en"
            clean.contains("español") || clean.contains("espanol") || clean.contains("spanish") || clean == "es" -> "es"
            clean.contains("franç") || clean.contains("franc") || clean.contains("french") || clean == "fr" -> "fr"
            clean.contains("deutsch") || clean.contains("german") || clean == "de" -> "de"
            clean.contains("italian") || clean == "it" -> "it"
            clean.contains("indonesia") || clean == "id" -> "id"
            clean.contains("polski") || clean.contains("polish") || clean == "pl" -> "pl"
            clean.contains("việt") || clean.contains("viet") || clean == "vi" -> "vi"
            clean.contains("türk") || clean.contains("turk") || clean == "tr" -> "tr"
            clean.contains("русский") || clean.contains("russian") || clean == "ru" -> "ru"
            clean.contains("укра") || clean.contains("ukrainian") || clean == "uk" -> "uk"
            clean.contains("ไทย") || clean.contains("thai") || clean == "th" -> "th"
            clean.contains("عرب") || clean.contains("arabic") || clean == "ar" -> "ar"
            clean.contains("中文") || clean.contains("chinese") || clean.startsWith("zh") -> "zh-Hans"
            clean.contains("日本") || clean.contains("japanese") || clean == "ja" -> "ja"
            clean.contains("한국") || clean.contains("조선") || clean.contains("korean") || clean == "ko" -> "ko"
            clean.contains("multi") || clean == "all" -> "all"
            clean.contains("dansk") || clean.contains("danish") || clean == "da" -> "da"
            clean.contains("filipino") || clean.contains("tagalog") || clean == "fil" || clean == "tl" -> "fil"
            clean.contains("magyar") || clean.contains("hungarian") || clean == "hu" -> "hu"
            clean.contains("melayu") || clean.contains("malay") || clean == "ms" -> "ms"
            clean.contains("nederlands") || clean.contains("dutch") || clean == "nl" -> "nl"
            clean.contains("norsk") || clean.contains("norwegian") || clean == "no" || clean == "nb" -> "no"
            clean.contains("român") || clean.contains("romanian") || clean == "ro" -> "ro"
            clean.contains("suomi") || clean.contains("finnish") || clean == "fi" -> "fi"
            clean.contains("svenska") || clean.contains("swedish") || clean == "sv" -> "sv"
            clean.contains("čeština") || clean.contains("czech") || clean == "cs" -> "cs"
            clean.contains("ελλην") || clean.contains("greek") || clean == "el" -> "el"
            clean.contains("българ") || clean.contains("bulgarian") || clean == "bg" -> "bg"
            clean.contains("срп") || clean.contains("serbian") || clean == "sr" -> "sr"
            clean.contains("עברית") || clean.contains("hebrew") || clean == "he" -> "he"
            clean.contains("मराठी") || clean.contains("marathi") || clean == "mr" -> "mr"
            clean.contains("हिन्दी") || clean.contains("hindi") || clean == "hi" -> "hi"
            clean.contains("বাংলা") || clean.contains("bengali") || clean == "bn" -> "bn"
            clean.contains("தமிழ்") || clean.contains("tamil") || clean == "ta" -> "ta"
            clean.contains("తెలుగు") || clean.contains("telugu") || clean == "te" -> "te"
            clean.contains("മലയാളം") || clean.contains("malayalam") || clean == "ml" -> "ml"
            clean.length in 2..3 && clean.all { it in 'a'..'z' } -> clean
            else -> clean
        }
    }

    /**
     * Canonicalizes language codes case-insensitively so duplicates such as "pt-br" and "pt-BR"
     * collapse into one clean BCP-47 key across filters and source headers.
     */
    fun canonicalizeLanguageCode(raw: String): String {
        val clean = raw.trim().removePrefix("\u200e").removePrefix("\u200f")
        if (clean.isEmpty()) return ""
        return when (clean.lowercase(Locale.ROOT)) {
            SourcesViewModel.LAST_USED_KEY -> SourcesViewModel.LAST_USED_KEY
            SourcesViewModel.PINNED_KEY -> SourcesViewModel.PINNED_KEY
            "all", "multi" -> "all"
            "other" -> "other"
            "in", "id" -> "id"
            "zh-cn", "zh_cn", "zh-hans", "zh-sg" -> "zh-CN"
            "zh-tw", "zh_tw", "zh-hant", "zh-hk" -> "zh-TW"
            "pt-br", "pt_br" -> "pt-BR"
            "pt-pt", "pt_pt", "pt" -> "pt"
            "es-419", "es_419", "es-la" -> "es-419"
            else -> {
                val mapped = mapNovelLangToCode(clean)
                val parts = mapped.replace('_', '-').split('-').filter { it.isNotEmpty() }
                when (parts.size) {
                    1 -> parts[0].lowercase(Locale.ROOT)
                    else -> {
                        val lang = parts[0].lowercase(Locale.ROOT)
                        val rest = parts.drop(1).map { seg ->
                            when {
                                seg.length == 2 -> seg.uppercase(Locale.ROOT)
                                seg.length == 4 -> seg.replaceFirstChar { it.uppercaseChar() }
                                else -> seg
                            }
                        }
                        (listOf(lang) + rest).joinToString("-")
                    }
                }
            }
        }
    }

    fun activeAppLocale(context: Context? = null): Locale {
        val appLocales = runCatching { AppCompatDelegate.getApplicationLocales() }.getOrNull()
        if (appLocales != null && !appLocales.isEmpty) {
            appLocales[0]?.let { return it }
        }
        val cfgLocales = context?.resources?.configuration?.locales
        if (cfgLocales != null && !cfgLocales.isEmpty) {
            cfgLocales[0]?.let { return it }
        }
        return Locale.getDefault()
    }

    /**
     * Returns display name of a string language code formatted in the active app locale.
     */
    fun getSourceDisplayName(lang: String?, context: Context): String {
        if (lang.equals(SourcesViewModel.LAST_USED_KEY, ignoreCase = true)) {
            return context.stringResource(MR.strings.last_used_source)
        }
        if (lang.equals(SourcesViewModel.PINNED_KEY, ignoreCase = true)) {
            return context.stringResource(MR.strings.pinned_sources)
        }
        val canonical = lang?.let(::canonicalizeLanguageCode)
        return when (canonical) {
            SourcesViewModel.LAST_USED_KEY -> context.stringResource(MR.strings.last_used_source)
            SourcesViewModel.PINNED_KEY -> context.stringResource(MR.strings.pinned_sources)
            "other" -> context.stringResource(MR.strings.other_source)
            "all" -> context.stringResource(MR.strings.multi_lang)
            null, "" -> context.stringResource(MR.strings.other_source)
            else -> getDisplayName(canonical, context)
        }
    }

    fun getDisplayName(lang: String, context: Context? = null): String {
        val canonical = canonicalizeLanguageCode(lang)
        val normalizedTag = when (canonical) {
            "zh-CN" -> "zh-Hans"
            "zh-TW" -> "zh-Hant"
            "pt" -> "pt"
            else -> canonical
        }
        val targetLocale = Locale.forLanguageTag(normalizedTag)
        val uiLocale = activeAppLocale(context)
        val resolved = targetLocale.getDisplayName(uiLocale)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(uiLocale) else it.toString() }
        return resolved.ifBlank { canonical }
    }

    fun getShortDisplayName(lang: String?, uppercase: Boolean = false): String {
        return when (lang) {
            null -> ""
            "es-419" -> "es-la"
            "zh-CN" -> "zh-hans"
            "zh-TW" -> "zh-hant"
            else -> lang
        }
            .let { if (uppercase) it.uppercase(Locale.ENGLISH) else it }
    }

    /**
     * Returns display name of a string language code.
     *
     * @param lang empty for system language
     */
    fun getLocalizedDisplayName(lang: String?): String {
        if (lang == null) {
            return ""
        }

        val normalized = mapNovelLangToCode(lang)
        val locale = when (normalized) {
            "" -> LocaleListCompat.getAdjustedDefault()[0]
            "zh-CN", "zh" -> Locale.forLanguageTag("zh-Hans")
            "zh-TW" -> Locale.forLanguageTag("zh-Hant")
            "pt" -> Locale.forLanguageTag("pt-PT")
            else -> Locale.forLanguageTag(normalized)
        }
        val name = locale?.getDisplayName(locale)?.replaceFirstChar { it.uppercase(locale) }.orEmpty()
        if (name.isNotBlank()) {
            return name
        }

        return lang.trim().removePrefix("\u200e").removePrefix("\u200f").replaceFirstChar { it.uppercase() }
    }

    /**
     * Return the default languages enabled for the sources.
     */
    fun getDefaultEnabledLanguages(): Set<String> {
        // Nox targets the Brazilian community: keep Portuguese sources enabled by default, in
        // addition to the system language and the multi-language catalogue.
        return buildSet {
            add("all")
            add("en")
            add("pt")
            add("pt-BR")
            add(Locale.getDefault().language)
        }
    }
}
