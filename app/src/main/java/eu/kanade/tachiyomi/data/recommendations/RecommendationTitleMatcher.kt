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
        """(?im)^(?:alternative(?:\s+titles?)?|t[ií]tulos?\s+alternativos?|nomes?\s+alternativos?|outros?\s+(?:t[ií]tulos?|nomes?)|sin[oô]nimos?|synonyms?|also\s+known\s+as|aka|alt\.?\s*(?:titles?|names?)?|t[ií]tulo\s+original|original\s+title)\s*[:\-]\s*(.+)$""",
    )
    private val bracketAliasRegex = Regex("""[\(\[]([^\)\]]{4,90})[\)\]]""")
    private val trailingNoiseTagRegex = Regex(
        """(?i)\s*(?:[-–—|:]\s*(?:pt[-_\s]?br|portugu[eê]s|em\s+portugu[eê]s|english|colorido|full\s*color|oficial|official|raw|scan|manga\s*livre)\s*)+$""",
    )
    private val nonAliasParentheticalRegex = Regex(
        """(?i)\b(?:pt-br|portugu[eê]s|english|raw|manga|manhwa|manhua|webtoon|novel|ln|wn|color|full\s*color|uncensored|oficial|official|remake|reboot|\d{4})\b""",
    )
    private val stopWords = setOf(
        "a", "o", "as", "os", "de", "do", "da", "dos", "das", "em", "e",
        "no", "na", "nos", "nas", "ao", "aos", "um", "uma", "uns", "umas",
        "por", "para", "com", "sem", "sob", "pelas", "pelos", "pela", "pelo",
        "the", "of", "and", "in", "on", "to", "by", "an", "for", "from", "with",
        "la", "el", "del", "las", "los",
    )
    private val relatedKeywordGenericStopWords = stopWords + setOf(
        "criado", "criada", "raised", "level", "return", "retorno", "historia", "história",
        "season", "temporada", "chapter", "capitulo", "capítulo", "volume", "vol",
    )

    fun extractCandidateQueries(manga: Manga): List<String> {
        val rawCandidates = linkedSetOf<String>()
        fun addClean(value: String?) {
            val base = value?.trim()?.trim('"', '\'', '.', '•')?.trim().orEmpty()
            val cleaned = trailingNoiseTagRegex.replace(base, "").trim()
            if (cleaned.length >= 2 && !cleaned.contains("http", ignoreCase = true)) {
                rawCandidates += cleaned
            }
            if (base != cleaned && base.length >= 2 && !base.contains("http", ignoreCase = true)) {
                rawCandidates += base
            }
        }
        addClean(manga.ogTitle)
        addClean(manga.title)

        // Extract parenthetical/bracketed foreign titles inside title/ogTitle (e.g. "Title (Star-Embracing Swordmaster)")
        listOf(manga.title, manga.ogTitle).forEach { rawTitle ->
            bracketAliasRegex.findAll(rawTitle).forEach { m ->
                val inner = m.groupValues[1].trim()
                if (inner.length >= 4 && !nonAliasParentheticalRegex.containsMatchIn(inner)) {
                    addClean(inner)
                }
            }
        }

        val desc = manga.description.orEmpty()
        if (desc.isNotBlank()) {
            altTitleLineRegex.findAll(desc).forEach { match ->
                val tail = match.groupValues[1]
                tail.split(';', '|', '/', ',')
                    .map { it.trim() }
                    .filter { it.length in 3..140 }
                    .take(6)
                    .forEach(::addClean)
            }
        }
        return rawCandidates.toList()
    }

    /**
     * Ported & improved from Komikku's `String.stripKeywordForRelatedMangas()`: extracts up to
     * [maxKeywords] high-signal content words across title & ogTitle so same-source search finds
     * closely related works even when the work title is localized (e.g. PT-BR).
     */
    fun extractRelatedSearchKeywords(manga: Manga, maxKeywords: Int = 3): List<String> {
        val rawTokens = linkedSetOf<String>()
        listOf(manga.ogTitle, manga.title).forEach { raw ->
            val cleaned = nonWordRegex.replace(raw, " ")
                .replace(whitespaceRegex, " ")
                .trim()
            cleaned.split(' ').forEach { token ->
                val lower = normalize(token)
                if (lower.length >= 3 &&
                    lower.any { it.isLetter() } &&
                    lower !in relatedKeywordGenericStopWords
                ) {
                    rawTokens += token.trim()
                }
            }
        }
        return rawTokens
            .sortedByDescending { normalize(it).length }
            .take(maxKeywords)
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
                    containment && (queryRecall >= 0.65 || candPrecision >= 0.65) -> 0.90
                    overlap >= minOverlapRequired && maxOf(queryRecall, candPrecision) >= 0.65 -> {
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
