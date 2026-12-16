package eu.kanade.translation.translator

import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.recognizer.TextRecognizerLanguage

/**
 * Conservative quality gate for automatic comic translations.
 *
 * It intentionally retries only obvious failures: blank output, unchanged output,
 * or an English -> Portuguese result that still overlaps heavily with the English
 * source. Names and very short phrases are left alone to avoid false positives.
 */
object TranslationQualityGuard {

    fun shouldRetry(
        sourceText: String,
        translatedText: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Boolean {
        val source = normalize(sourceText)
        val target = normalize(translatedText)

        if (source.isEmpty()) return false
        if (TranslationRecoveryPolicy.isWatermarkOrCredit(sourceText)) return false
        if (target.isEmpty()) return true
        if (LEAKED_PLACEHOLDER_REGEX.containsMatchIn(translatedText) &&
            !LEAKED_PLACEHOLDER_REGEX.containsMatchIn(sourceText)
        ) {
            return true
        }
        if (fromLang.code.equals(toLang.code, ignoreCase = true)) return false
        if (source.equals(target, ignoreCase = true)) {
            return !isLikelyInvariantTokenOrName(sourceText, source)
        }

        if (fromLang != TextRecognizerLanguage.ENGLISH || toLang != TextTranslatorLanguage.PORTUGUESE) {
            return false
        }

        val sourceWords = words(source)
        val targetWords = words(target)
        if (targetWords.size >= 2 && targetWords.count { it in UNMISTAKABLE_ENGLISH_LEAKS && it in sourceWords } >= 2) {
            return true
        }
        if (sourceWords.size < MIN_WORDS_FOR_LANGUAGE_CHECK || targetWords.size < MIN_WORDS_FOR_LANGUAGE_CHECK) {
            return false
        }

        val sharedWords = targetWords.count { targetWord -> sourceWords.any { it == targetWord } }
        val overlapRatio = sharedWords / targetWords.size.toFloat()
        val englishMarkers = targetWords.count(ENGLISH_MARKERS::contains)
        val portugueseMarkers = targetWords.count(PORTUGUESE_MARKERS::contains)
        val unchangedEnglishMarkerCount = targetWords.count { w ->
            w in ENGLISH_MARKERS && sourceWords.any { it == w }
        }

        if (unchangedEnglishMarkerCount >= 2 && overlapRatio >= 0.30f) {
            return true
        }
        return (overlapRatio >= MIN_SOURCE_OVERLAP &&
            englishMarkers >= MIN_ENGLISH_MARKERS &&
            portugueseMarkers == 0) ||
            (overlapRatio >= 0.45f && englishMarkers >= MIN_ENGLISH_MARKERS)
    }

    private fun isLikelyInvariantTokenOrName(rawSource: String, normalizedSource: String): Boolean {
        if (normalizedSource.contains("noxterm")) return true
        if (rawSource.any(::isCjkOrKanaOrHangul)) return false
        val rawTokens = normalizedSource.split(' ').filter(String::isNotEmpty)
        if (rawTokens.isEmpty() || rawTokens.any { it in ENGLISH_MARKERS || it in SHORT_ENGLISH_DIALOGUE_WORDS }) {
            return false
        }
        if (rawTokens.size <= 2) return true
        return rawTokens.size == 3 && rawSource.contains('-')
    }

    private fun isCjkOrKanaOrHangul(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch) ?: return false
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HANGUL_JAMO ||
            block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO
    }

    private fun normalize(text: String): String = text
        .trim()
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}'’]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun words(text: String): List<String> = text
        .split(' ')
        .map(String::trim)
        .filter { it.length >= 2 }

    private val LEAKED_PLACEHOLDER_REGEX = Regex("""\bnox[a-z]{0,8}[\s_-]*\d{1,4}[\s_-]*zxq\b""", RegexOption.IGNORE_CASE)

    private val SHORT_ENGLISH_DIALOGUE_WORDS = setOf(
        "hey", "bro", "yes", "no", "wait", "stop", "sorry", "thanks", "please", "look",
        "come", "run", "help", "really", "well", "right", "good", "bad", "fine", "sure",
        "okay", "got", "it", "yeah", "nope", "wow", "huh", "only", "me", "but", "nod",
        "freedom", "steadiness", "wealth", "daddy", "skill", "base", "relaxed", "eek",
        "injury", "meet", "status", "level", "grade", "floor", "clear", "failed", "complete",
        "attack", "defense", "quest", "hunter", "rank", "health", "mana", "damage", "report",
        "warning", "danger", "normal", "ordinary", "different", "alive", "dead",
    )

    private const val MIN_WORDS_FOR_LANGUAGE_CHECK = 4
    private const val MIN_SOURCE_OVERLAP = 0.65f
    private const val MIN_ENGLISH_MARKERS = 2

    private val ENGLISH_MARKERS = setOf(
        "the", "and", "you", "your", "this", "that", "with", "from", "for", "are", "was", "were",
        "have", "has", "not", "but", "what", "when", "where", "who", "why", "how", "can", "will",
        "would", "should", "could", "there", "here", "they", "them", "their", "our", "his", "her",
        "need", "goal", "make", "things", "easier", "future", "concrete", "all",
    )

    private val UNMISTAKABLE_ENGLISH_LEAKS = setOf(
        "the", "and", "you", "your", "this", "that", "with", "from", "are", "were",
        "have", "has", "not", "what", "when", "where", "who", "why", "how", "would",
        "should", "could", "there", "here", "they", "them", "their", "put", "did", "didn't",
        "admiral", "granny", "footwork", "notes", "signature", "something", "anything",
        "nothing", "because", "through",
    )

    private val PORTUGUESE_MARKERS = setOf(
        "que", "não", "para", "com", "uma", "isso", "isto", "você", "seu", "sua", "meu", "minha",
        "ele", "ela", "eles", "elas", "aqui", "quando", "onde", "como", "porque", "mas", "por", "dos",
        "das", "nos", "nas", "está", "estão", "era", "foi", "ser", "ter", "tem",
    )
}
