package tachiyomi.domain.manga.service

import java.text.Normalizer
import java.util.Locale

/**
 * Normalizes manga/anime/novel titles for resilient duplicate matching without colliding
 * unrelated works or crossing media boundaries.
 */
object TitleNormalizer {

    private val EDITION_TAG = Regex(
        """[\[(]\s*(?:official|colored|full\s*color|pt-?br|en|eng|dublado|legendado|raw|uncensored|remastered|digital)\s*[\])]""",
        RegexOption.IGNORE_CASE,
    )
    private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_OR_SPACE = Regex("[^\\p{L}\\p{N}\\s]+")
    private val MULTI_SPACE = Regex("\\s+")

    fun normalizeForDuplicate(raw: String): String {
        val withoutTags = EDITION_TAG.replace(raw.trim(), " ").trim()
        if (withoutTags.isEmpty()) return ""

        val nfd = Normalizer.normalize(withoutTags, Normalizer.Form.NFD)
        val noDiacritics = COMBINING_MARKS.replace(nfd, "")
        return NON_ALNUM_OR_SPACE
            .replace(noDiacritics.lowercase(Locale.ROOT), " ")
            .replace(MULTI_SPACE, " ")
            .trim()
    }
}
