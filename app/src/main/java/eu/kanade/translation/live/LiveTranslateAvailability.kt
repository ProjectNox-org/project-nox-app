package eu.kanade.translation.live

import eu.kanade.translation.translator.TextTranslatorLanguage
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Checks whether a work can be live-translated against the user's target language.
 */
object LiveTranslateAvailability {

    private val MULTI_LANGUAGE_CODES = setOf("all", "multi", "other")

    fun canLiveTranslate(manga: Manga): Boolean = runCatching {
        val preferences = Injekt.get<TranslationPreferences>()
        val targetBase = TextTranslatorLanguage.fromPref(preferences.translateToLanguage()).code.baseCode()
        val source = Injekt.get<SourceManager>().get(manga.source) ?: return false

        val explicitFrom = preferences.translateFromLanguage().get().baseCode()
        if (explicitFrom.isNotEmpty() && explicitFrom != "auto") {
            return@runCatching explicitFrom != targetBase
        }

        val sourceLang = source.lang.baseCode()
        if (sourceLang in MULTI_LANGUAGE_CODES) return@runCatching true
        sourceLang.isNotEmpty() && sourceLang != targetBase
    }.getOrDefault(false)

    private fun String.baseCode(): String = trim().lowercase().substringBefore('-').substringBefore('_')
}
