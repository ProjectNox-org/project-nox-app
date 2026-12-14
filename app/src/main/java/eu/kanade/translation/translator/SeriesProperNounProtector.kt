package eu.kanade.translation.translator

import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.LearnedGlossaryTerm
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import java.util.Locale

/**
 * Extracts recurring character proper nouns and honorific-suffixed names across a chapter
 * (without hardcoded series dictionaries) and feeds them into [LearnedGlossaryStore] so
 * free hybrid translators (`GoogleTranslator`, `MyMemoryTranslator`, `MLKitTranslator`) keep
 * character identities and honorifics consistent across pages and chapters.
 */
internal object SeriesProperNounProtector {

    private val honorificPattern = Regex(
        """\b([A-Z][a-z]{2,18})-(san|kun|chan|sama|senpai|sensei|oppa|hyung|noona|unnie|sunbae|nim|dono)\b""",
    )
    private val midSentenceNamePattern = Regex(
        """(?<=[\p{Ll},;:]\s)([A-Z][a-z]{2,16}(?:\s+[A-Z][a-z]{2,16})?)(?=\b)""",
    )
    private val standaloneCommonCapitalized = setOf(
        "and", "but", "for", "nor", "yet", "the", "this", "that", "these", "those",
        "here", "there", "where", "when", "what", "which", "who", "whom", "why", "how",
        "yes", "yeah", "nope", "well", "wait", "stop", "look", "listen", "sorry", "please",
        "thank", "thanks", "hello", "hey", "good", "great", "right", "now", "then", "today",
        "tomorrow", "yesterday", "sir", "ma'am", "boss", "captain", "master", "lady", "lord",
        "mr", "mrs", "ms", "dr", "god", "oh", "ah", "uh", "um", "hm", "hmm", "what",
        "because", "while", "since", "until", "after", "before", "though", "although",
        "maybe", "perhaps", "never", "always", "everyone", "someone", "anyone", "nobody",
        "nothing", "everything", "something", "anything", "monday", "tuesday", "wednesday",
        "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april",
        "june", "july", "august", "september", "october", "november", "december", "i'm", "it's",
    )

    fun extractRecurringNames(
        sourceTexts: List<String>,
        fromLang: TextRecognizerLanguage,
    ): List<LearnedGlossaryTerm> {
        if (sourceTexts.isEmpty()) return emptyList()
        if (fromLang != TextRecognizerLanguage.ENGLISH) {
            return emptyList()
        }
        val counts = LinkedHashMap<String, Int>()
        val originalCasing = LinkedHashMap<String, String>()

        for (raw in sourceTexts) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            // Skip shouting ALL-CAPS blocks because capitalization has no proper-noun signal there.
            val letters = clean.filter(Char::isLetter)
            if (letters.length >= 4 && letters.all(Char::isUpperCase)) continue

            for (match in honorificPattern.findAll(clean)) {
                val baseName = match.groupValues[1]
                val fullWithHonorific = match.value
                if (isCandidateProperNoun(baseName)) {
                    val key = baseName.lowercase(Locale.ROOT)
                    counts[key] = (counts[key] ?: 0) + 2
                    originalCasing.putIfAbsent(key, baseName)
                    val honKey = fullWithHonorific.lowercase(Locale.ROOT)
                    counts[honKey] = (counts[honKey] ?: 0) + 2
                    originalCasing.putIfAbsent(honKey, fullWithHonorific)
                }
            }

            for (match in midSentenceNamePattern.findAll(clean)) {
                val candidate = match.groupValues[1].trim()
                val parts = candidate.split(' ').filter { it.isNotBlank() }
                if (parts.all(::isCandidateProperNoun)) {
                    val key = candidate.lowercase(Locale.ROOT)
                    counts[key] = (counts[key] ?: 0) + 1
                    originalCasing.putIfAbsent(key, candidate)
                }
            }
        }

        return counts.entries
            .asSequence()
            .filter { it.value >= 2 }
            .sortedByDescending { it.value }
            .take(24)
            .mapNotNull { (key, _) ->
                val display = originalCasing[key] ?: return@mapNotNull null
                LearnedGlossaryTerm(
                    src = display,
                    dst = display,
                    origin = "chapter_name",
                )
            }
            .toList()
    }

    fun seedChapterProperNouns(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        sourceTexts: List<String>,
    ): List<LearnedGlossaryTerm> {
        val terms = extractRecurringNames(sourceTexts, fromLang)
        if (terms.isNotEmpty() && context.mangaTitle.isNotBlank()) {
            LearnedGlossaryStore.learn(
                context = context,
                fromLang = fromLang,
                toLang = toLang,
                incoming = terms,
                maxNew = 24,
            )
        }
        return terms
    }

    private fun isCandidateProperNoun(token: String): Boolean {
        if (token.length < 3 || token.length > 20) return false
        if (!token.first().isUpperCase()) return false
        if (token.drop(1).all(Char::isUpperCase)) return false
        return token.lowercase(Locale.ROOT) !in standaloneCommonCapitalized
    }
}
