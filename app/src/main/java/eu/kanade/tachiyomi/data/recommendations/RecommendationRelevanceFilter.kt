package eu.kanade.tachiyomi.data.recommendations

import tachiyomi.domain.manga.model.Manga

/**
 * Normalizes tags and filters out format/structural labels and incompatible tonal pairs so
 * library/external recommendations match the narrative essence of the work without flickering
 * or cross-tonal mismatches (e.g., shojo/otome recommended on dark gore/action titles).
 */
internal object RecommendationRelevanceFilter {

    private val STRUCTURAL_TAGS = setOf(
        "manhwa",
        "manga",
        "webtoon",
        "manhua",
        "full color",
        "long strip",
        "adaptation",
        "official colored",
        "web comic",
        "colored",
        "vertical",
        "oneshot",
        "one-shot",
        "comic",
        "korean",
        "chinese",
        "japanese",
        "novel",
        "light novel",
        "web novel",
        "ongoing",
        "completed",
        "official",
        "user created",
        "award winning",
    )

    private val DARK_TONE_TAGS = setOf(
        "gore",
        "horror",
        "thriller",
        "survival",
        "seinen",
        "psychological",
        "dark fantasy",
        "violence",
        "tragedy",
    )

    private val SOFT_ROMANCE_TAGS = setOf(
        "otome",
        "otome isekai",
        "villainess",
        "shoujo",
        "josei",
        "reverse harem",
        "childcare",
        "slice of life",
        "girls' love",
        "yuri",
    )

    private val SOFT_ROMANCE_TITLE_CUES = listOf(
        "villainess",
        "vilã",
        "duchess",
        "duquesa",
        "otome",
        "lady baby",
        "princess",
        "princesa",
    )

    fun filterThematicGenres(genres: List<String>?): Set<String> {
        if (genres.isNullOrEmpty()) return emptySet()
        return genres.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it !in STRUCTURAL_TAGS }
            .toSet()
    }

    fun isToneCompatible(
        anchorGenres: Set<String>,
        candidateGenres: Set<String>,
        candidateTitle: String = "",
    ): Boolean {
        val normTitle = candidateTitle.lowercase()
        val anchorDark = anchorGenres.any { it in DARK_TONE_TAGS } && anchorGenres.none { it in SOFT_ROMANCE_TAGS }
        val anchorSoft = anchorGenres.any { it in SOFT_ROMANCE_TAGS } && anchorGenres.none { it in DARK_TONE_TAGS }

        val candidateSoft = candidateGenres.any { it in SOFT_ROMANCE_TAGS } ||
            SOFT_ROMANCE_TITLE_CUES.any { cue -> cue in normTitle }
        val candidateDark = candidateGenres.any { it in DARK_TONE_TAGS }

        val sharedCount = anchorGenres.count { it in candidateGenres }
        if (anchorDark && candidateSoft && sharedCount < 3) return false
        if (anchorSoft && candidateDark && sharedCount < 3) return false
        return true
    }

    fun mergeAdditiveById(
        existing: List<Manga>,
        incoming: List<Manga>,
        limit: Int,
    ): List<Manga> {
        if (incoming.isEmpty()) return existing.take(limit)
        if (existing.isEmpty()) return incoming.distinctBy { it.id }.take(limit)
        val merged = LinkedHashMap<Long, Manga>(existing.size + incoming.size)
        for (item in existing) {
            merged.putIfAbsent(item.id, item)
        }
        for (item in incoming) {
            if (merged.size >= limit) break
            merged.putIfAbsent(item.id, item)
        }
        return merged.values.take(limit)
    }

    fun mergeAdditiveExternal(
        existing: List<RecommendationItem>,
        incoming: List<RecommendationItem>,
        limit: Int,
    ): List<RecommendationItem> {
        if (incoming.isEmpty()) return existing.take(limit)
        if (existing.isEmpty()) return incoming.distinctBy { it.id }.take(limit)
        val merged = LinkedHashMap<String, RecommendationItem>(existing.size + incoming.size)
        for (item in existing) {
            merged.putIfAbsent(item.id, item)
        }
        for (item in incoming) {
            if (merged.size >= limit) break
            merged.putIfAbsent(item.id, item)
        }
        return merged.values.take(limit)
    }
}
