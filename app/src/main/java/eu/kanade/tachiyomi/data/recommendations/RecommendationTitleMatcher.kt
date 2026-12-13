package eu.kanade.tachiyomi.data.recommendations

import tachiyomi.domain.manga.model.Manga
import java.text.Normalizer
import java.util.Locale

/**
 * Prevents blind fuzzy-search mismatches (e.g. localized PT-BR titles returning unrelated
 * works from tracker search APIs) while preserving multi-title & description-alias matching.
 */
internal object RecommendationTitleMatcher {

    private val combiningMarksRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val nonWordRegex = Regex("[^\\p{L}\\p{N}]+")
    private val whitespaceRegex = Regex("\\s+")
    private val altTitleLineRegex = Regex(
        """(?im)^(?:alternative(?:\s+titles?)?|t[ií]tulos?\s+alternativos?|also\s+known\s+as|alt\.?\s*titles?|synonyms?|other\s+titles?|original\s+title)\s*[:\-]\s*(.+)$""",
    )
    private val stopWords = setOf(
        "a", "o", "as", "os", "de", "do", "da", "dos", "das", "em", "e",
        "the", "of", "and", "in", "on", "to", "by", "an",
        "la", "el", "del", "las", "los",
    )

    fun extractCandidateQueries(manga: Manga): List<String> {
        val rawCandidates = linkedSetOf<String>()
        fun addClean(value: String?) {
            val cleaned = value?.trim().orEmpty()
            if (cleaned.length >= 2) rawCandidates += cleaned
        }
        addClean(manga.ogTitle)
        addClean(manga.title)

        val desc = manga.description.orEmpty()
        if (desc.isNotBlank()) {
            altTitleLineRegex.findAll(desc).forEach { match ->
                val tail = match.groupValues[1]
                tail.split(';', '|', '/', ',')
                    .map { it.trim() }
                    .filter { it.length >= 3 && it.length <= 140 }
                    .take(4)
                    .forEach(::addClean)
            }
        }
        return rawCandidates.toList()
    }

    fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val stripped = combiningMarksRegex.replace(decomposed, "")
        return nonWordRegex.replace(stripped.lowercase(Locale.ROOT), " ")
            .replace(whitespaceRegex, " ")
            .trim()
    }

    private fun significantTokens(normalized: String): Set<String> {
        if (normalized.isEmpty()) return emptySet()
        val all = normalized.split(' ').filter { it.isNotBlank() }
        val filtered = all.filter { it !in stopWords && it.length >= 2 }
        return if (filtered.isNotEmpty()) filtered.toSet() else all.toSet()
    }

    fun matchScore(queries: List<String>, candidates: List<String>): Double {
        if (queries.isEmpty() || candidates.isEmpty()) return 0.0
        val normQueries = queries.map(::normalize).filter { it.isNotEmpty() }
        val normCandidates = candidates.map(::normalize).filter { it.isNotEmpty() }
        if (normQueries.isEmpty() || normCandidates.isEmpty()) return 0.0

        var best = 0.0
        for (q in normQueries) {
            val qTokens = significantTokens(q)
            if (qTokens.isEmpty()) continue
            for (c in normCandidates) {
                if (q == c) return 1.0
                val cTokens = significantTokens(c)
                if (cTokens.isEmpty()) continue

                val overlap = qTokens.count { it in cTokens }
                if (overlap == 0) continue

                val queryRecall = overlap.toDouble() / qTokens.size
                val candPrecision = overlap.toDouble() / cTokens.size
                val containment = (q.contains(c) || c.contains(q)) && minOf(q.length, c.length) >= 6
                val minOverlapRequired = if (minOf(qTokens.size, cTokens.size) == 1) 1 else 2

                val score = when {
                    containment && (queryRecall >= 0.70 || candPrecision >= 0.70) -> 0.90
                    overlap >= minOverlapRequired && maxOf(queryRecall, candPrecision) >= 0.72 -> {
                        0.72 + 0.20 * minOf(queryRecall, candPrecision)
                    }
                    else -> 0.0
                }
                if (score > best) best = score
            }
        }
        return best
    }

    fun isConfidentTitleMatch(queries: List<String>, candidates: List<String>): Boolean =
        matchScore(queries, candidates) >= 0.72
}
