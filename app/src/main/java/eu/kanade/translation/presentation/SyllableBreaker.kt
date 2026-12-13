package eu.kanade.translation.presentation

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Identifies safe syllable break points for Portuguese/Spanish/Italian/Latin comic lettering,
 * while strictly refusing to hyphenate Arabic/RTL or CJK words so contextual shaping stays intact.
 */
internal object SyllableBreaker {

    private const val VOWELS = "aeiouáéíóúâêôãõàüy"
    private val onsets = setOf(
        "bl", "br", "cl", "cr", "dr", "fl", "fr", "gl", "gr", "pl", "pr", "tl", "tr", "vr",
        "ch", "lh", "nh", "qu", "gu",
    )

    fun breakPoints(word: String): List<Int> {
        if (!TranslationScriptHelper.allowSyllableHyphenation(word)) return emptyList()
        val lower = word.lowercase()
        val n = lower.length
        val vowel = BooleanArray(n) { i ->
            val c = lower[i]
            c in VOWELS &&
                !(c == 'u' && i > 0 && lower[i - 1] in "qg" && i + 1 < n && lower[i + 1] in "eiéí")
        }
        val points = ArrayList<Int>()
        var i = 0
        while (i < n) {
            if (!vowel[i] && lower[i].isLetter() && i > 0 && vowel[i - 1]) {
                var j = i
                while (j < n && lower[j].isLetter() && !vowel[j]) j++
                if (j < n && vowel[j]) {
                    val cluster = lower.substring(i, j)
                    val cut = when {
                        cluster.length == 1 -> i
                        cluster.takeLast(2) in onsets -> j - 2
                        else -> j - 1
                    }
                    points += cut
                }
                i = j
            } else {
                if (lower[i] == '-' && i + 1 < n) points += i + 1
                i++
            }
        }
        var r = 0
        while (r < n) {
            var e = r
            while (e + 1 < n && lower[e + 1] == lower[r] && lower[r].isLetter()) e++
            if (e - r + 1 >= 4) points += ((r + 2)..(e - 1))
            r = e + 1
        }
        return points.distinct().sorted().filter { p ->
            word.substring(0, p).count(Char::isLetter) >= 2 && word.substring(p).count(Char::isLetter) >= 2
        }
    }
}
