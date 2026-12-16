package eu.kanade.presentation.browse

import java.util.Locale

/** Keep the original extension keys for switches, even when two labels translate alike. */
internal fun extensionFilterLabels(
    languages: List<String>,
    locale: Locale?,
    novels: Boolean,
    original: (String) -> String,
): Map<String, String> {
    if (locale == null || locale.language != "pt" || locale.country != "BR") {
        return languages.associateWith(original)
    }
    val labels = languages.associateWith { key ->
        val tag = key.trim().replace('_', '-').lowercase(Locale.ROOT)
        if (novels && tag == "zh-hans") return@associateWith "Chinês"
        val language = when (tag) {
            "all", "other", "" -> return@associateWith original(key)
            "pt" -> "pt-PT"
            "zh-hans" -> return@associateWith "Chinês Simplificado"
            "zh-hant" -> return@associateWith "Chinês Tradicional"
            else -> tag
        }
        val source = Locale.forLanguageTag(language)
        if (source.language.isBlank() || source.getDisplayLanguage(locale).equals(source.language, true)) {
            return@associateWith original(key)
        }
        source.getDisplayName(locale).replaceFirstChar { it.uppercase(locale) }
    }
    val counts = labels.values.groupingBy { it }.eachCount()
    return labels.mapValues { (key, label) ->
        if (counts.getValue(label) > 1) "$label ($key)" else label
    }
}
