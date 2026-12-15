package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.core.common.preference.getAndSet

class ToggleLanguage(
    val preferences: SourcePreferences,
) {

    fun await(language: String) {
        val canonical = LocaleHelper.canonicalizeLanguageCode(language)
        val isEnabled = preferences.enabledLanguages.get()
            .any { LocaleHelper.canonicalizeLanguageCode(it).equals(canonical, ignoreCase = true) }
        preferences.enabledLanguages.getAndSet { enabled ->
            val cleaned = enabled.filterNot { LocaleHelper.canonicalizeLanguageCode(it).equals(canonical, ignoreCase = true) }.toSet()
            if (isEnabled) cleaned else cleaned.plus(canonical)
        }
    }
}
