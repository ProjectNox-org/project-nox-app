package eu.kanade.tachiyomi.ui.browse.source

import java.text.Normalizer

internal object SourceSearchMatcher {
    private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")
    private val PUNCTUATION_TO_SPACE_REGEX = Regex("[\\p{Punct}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalize(input: String): String {
        if (input.isEmpty()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val noDiacritics = COMBINING_MARKS_REGEX.replace(decomposed, "").lowercase()
        val cleanPunctuation = PUNCTUATION_TO_SPACE_REGEX.replace(noDiacritics, " ")
        return WHITESPACE_REGEX.replace(cleanPunctuation, " ").trim()
    }

    fun splitTerms(query: String?): List<String> {
        if (query.isNullOrBlank()) return emptyList()
        return query.split(',')
            .map(::normalize)
            .filter { it.isNotEmpty() }
    }

    fun buildNormalizedBlob(vararg candidates: String?): String {
        return candidates
            .asSequence()
            .filterNotNull()
            .map(::normalize)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }

    fun matchesPreNormalized(normalizedBlob: String, terms: List<String>): Boolean {
        if (terms.isEmpty()) return true
        if (normalizedBlob.isEmpty()) return false
        val collapsedBlob by lazy(LazyThreadSafetyMode.NONE) {
            WHITESPACE_REGEX.replace(normalizedBlob, "")
        }
        return terms.any { term ->
            val tokens = term.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
            if (tokens.isNotEmpty() && tokens.all { tok -> normalizedBlob.contains(tok) }) {
                return@any true
            }
            val collapsedTerm = WHITESPACE_REGEX.replace(term, "")
            collapsedTerm.isNotEmpty() && collapsedBlob.contains(collapsedTerm)
        }
    }

    fun matches(query: String?, vararg candidates: String?): Boolean {
        val terms = splitTerms(query)
        if (terms.isEmpty()) return true
        return matchesPreNormalized(buildNormalizedBlob(*candidates), terms)
    }
}
