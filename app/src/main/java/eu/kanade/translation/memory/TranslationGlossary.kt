package eu.kanade.translation.memory

import eu.kanade.translation.translator.ComicTranslationContext
import tachiyomi.core.common.preference.PreferenceStore
import java.util.Locale

data class PreparedGlossaryText internal constructor(
    val originalText: String,
    val textForTranslation: String,
    internal val protectedTerms: List<ProtectedGlossaryTerm>,
)

internal data class ProtectedGlossaryTerm(
    val token: String,
    val target: String,
    val matchedSource: String = target,
    val copyMode: Boolean = false,
)

/** Applies glossary and learned corrections as the final translation authority. */
object TranslationGlossary {

    fun apply(
        sourceText: String,
        translatedText: String,
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore? = null,
    ): String = apply(
        sourceText = sourceText,
        translatedText = translatedText,
        entries = combinedEntries(context, preferenceStore, onlyGlossary = false),
    )

    internal fun apply(
        sourceText: String,
        translatedText: String,
        entries: List<TranslationMemoryEntry>,
    ): String {
        var result = translatedText
        val source = sourceText.trim()
        if (source.isEmpty()) return result

        val normalizedSource = normalizeForWholeMatch(source)
        entries.firstOrNull { entry ->
            entry.isManualCorrection &&
                normalizedSource == normalizeForWholeMatch(entry.source)
        }?.let { return it.target }

        entries.firstOrNull { entry ->
            !entry.isManualCorrection &&
                normalizedSource == normalizeForWholeMatch(entry.source)
        }?.let { return it.target }

        if (result.isBlank()) return result

        entries.asSequence()
            .filterNot(TranslationMemoryEntry::isManualCorrection)
            .sortedByDescending { it.source.length }
            .forEach { entry ->
                val cleanSource = entry.source.trim()
                if (cleanSource.isEmpty() || !source.contains(cleanSource, ignoreCase = true)) return@forEach
                if (!containsTerm(source, cleanSource)) return@forEach

                // Whole-block glossary entries are authoritative even when the
                // translator changed punctuation or capitalization.
                if (containsTerm(result, entry.target)) return@forEach

                // Protected entries are normally restored from placeholders.
                // This fallback also covers engines that leave the source term
                // untouched and preserves the safe bounded replacement from Y11.
                result = replaceBounded(result, cleanSource, entry.target)
            }
        return result
    }

    /**
     * Replaces protected names/titles/techniques with opaque tokens before an
     * engine sees the text. This makes the feature effective for ML Kit and
     * Google Translate too, not only prompt-based translators.
     */
    fun prepare(
        sourceText: String,
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore? = null,
    ): PreparedGlossaryText = prepare(
        sourceText = sourceText,
        entries = combinedEntries(context, preferenceStore, onlyGlossary = true),
        mangaTitle = context.mangaTitle,
    )

    internal fun prepare(
        sourceText: String,
        entries: List<TranslationMemoryEntry>,
        mangaTitle: String = "",
    ): PreparedGlossaryText {
        val title = mangaTitle.trim()
        val normalizedTitle = normalizeForWholeMatch(title)
        val entriesWithTitle = if (
            title.isNotEmpty() && entries.none {
                normalizeForWholeMatch(it.source) == normalizedTitle
            }
        ) {
            entries + TranslationMemoryEntry(
                source = title,
                target = title,
                type = TranslationMemoryEntryType.TITLE,
                isProtected = true,
            )
        } else {
            entries
        }
        var protectedText = sourceText
        val protectedTerms = mutableListOf<ProtectedGlossaryTerm>()

        entriesWithTitle.asSequence()
            .filter { it.isProtected && !it.isManualCorrection && it.source.isNotBlank() }
            .sortedByDescending { it.source.length }
            .forEach { entry ->
                if (protectedTerms.size >= MAX_PROTECTED_ENTRIES) return@forEach
                val cleanSource = entry.source.trim()
                if (cleanSource.isEmpty() || !protectedText.contains(cleanSource, ignoreCase = true)) return@forEach
                protectedText = boundedRegex(cleanSource).replace(protectedText) {
                    if (protectedTerms.size >= MAX_PROTECTED_ENTRIES) {
                        it.value
                    } else {
                        val token = protectedToken(protectedTerms.size)
                        val matched = it.value
                        val copyMode = entry.source.trim().equals(entry.target.trim(), ignoreCase = true)
                        val resolvedTarget = if (copyMode) {
                            preserveSourceCasing(matched, entry.target, entry.type)
                        } else {
                            entry.target
                        }
                        protectedTerms += ProtectedGlossaryTerm(
                            token = token,
                            target = resolvedTarget,
                            matchedSource = matched,
                            copyMode = copyMode,
                        )
                        token
                    }
                }
            }

        return PreparedGlossaryText(
            originalText = sourceText,
            textForTranslation = protectedText,
            protectedTerms = protectedTerms,
        )
    }

    fun exactTranslation(
        sourceText: String,
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore? = null,
    ): String? = exactTranslation(
        sourceText = sourceText,
        entries = combinedEntries(context, preferenceStore, onlyGlossary = false),
        mangaTitle = context.mangaTitle,
    )

    internal fun exactTranslation(
        sourceText: String,
        entries: List<TranslationMemoryEntry>,
        mangaTitle: String = "",
    ): String? {
        val normalizedSource = normalizeForWholeMatch(sourceText)
        if (normalizedSource.isEmpty()) return null

        entries.firstOrNull { entry ->
            entry.isManualCorrection &&
                normalizedSource == normalizeForWholeMatch(entry.source)
        }?.let { return it.target }

        entries.firstOrNull { entry ->
            !entry.isManualCorrection &&
                normalizedSource == normalizeForWholeMatch(entry.source)
        }?.let { return it.target }

        val title = mangaTitle.trim()
        return title.takeIf {
            it.isNotEmpty() && normalizedSource == normalizeForWholeMatch(it)
        }
    }

    fun resolve(
        prepared: PreparedGlossaryText,
        translatedText: String,
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore? = null,
    ): String = resolve(
        prepared = prepared,
        translatedText = translatedText,
        entries = combinedEntries(context, preferenceStore, onlyGlossary = false),
    )

    internal fun resolve(
        prepared: PreparedGlossaryText,
        translatedText: String,
        entries: List<TranslationMemoryEntry>,
    ): String {
        var restored = translatedText
        prepared.protectedTerms.forEach { protectedTerm ->
            restored = tolerantTokenRegex(protectedTerm.token).replace(restored) {
                protectedTerm.target
            }
        }
        if (restored.contains("oxterm", ignoreCase = true) || restored.contains("yomotsu", ignoreCase = true)) {
            restored = ANY_NOXTERM_TOKEN_REGEX.replace(restored) { match ->
                val rawDigits = match.groupValues[1].replace('O', '0').replace('o', '0')
                val idx = rawDigits.toIntOrNull()
                val direct = idx?.let { prepared.protectedTerms.getOrNull(it)?.target }
                direct ?: prepared.protectedTerms.singleOrNull()?.target ?: ""
            }.replace(Regex("\\s{2,}"), " ").trim()
        }
        return apply(prepared.originalText, restored, entries)
    }

    fun instructions(
        context: ComicTranslationContext,
        relevantText: String? = null,
        learnedTerms: List<LearnedGlossaryTerm> = emptyList(),
    ): String {
        val effectiveLearned = if (learnedTerms.isNotEmpty()) {
            learnedTerms
        } else if (context.mangaTitle.isNotBlank() && context.sourceLanguage.isNotBlank() && context.targetLanguage.isNotBlank()) {
            val from = eu.kanade.translation.recognizer.TextRecognizerLanguage.entries
                .firstOrNull { it.code.equals(context.sourceLanguage, ignoreCase = true) }
            val to = eu.kanade.translation.translator.TextTranslatorLanguage.entries
                .firstOrNull { it.code.equals(context.targetLanguage, ignoreCase = true) }
            if (from != null && to != null) {
                LearnedGlossaryStore.terms(context.mangaTitle, from, to)
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        return instructions(TranslationMemory.glossaryEntries(context), relevantText, effectiveLearned)
    }

    internal fun instructions(
        entries: List<TranslationMemoryEntry>,
        relevantText: String? = null,
        learnedTerms: List<LearnedGlossaryTerm> = emptyList(),
    ): String {
        val baseEntries = entries.filterNot(TranslationMemoryEntry::isManualCorrection)
        val glossaryEntries = if (relevantText != null) {
            baseEntries
                .filter { isRelevantToText(it.source, relevantText) }
                .take(MAX_PROMPT_ENTRIES)
        } else {
            baseEntries.take(MAX_PROMPT_ENTRIES)
        }
        val learnedSection = learnedInstructions(
            learnedTerms = learnedTerms,
            relevantText = relevantText,
            userSourceKeys = baseEntries.mapTo(HashSet()) { LearnedGlossary.key(it.source) },
        )
        if (glossaryEntries.isEmpty()) return learnedSection

        val userSection = buildString {
            appendLine("Use obrigatoriamente este glossário para esta obra:")
            glossaryEntries.forEach { entry ->
                append("- [")
                append(entry.type.promptLabel())
                if (entry.isProtected) append(" PROTEGIDO")
                append("] ")
                append(entry.source.singleLine())
                append(" => ")
                appendLine(entry.target.singleLine())
            }
            append("Mantenha esses termos consistentes e nunca altere itens marcados como PROTEGIDO.")
        }
        return if (learnedSection.isEmpty()) userSection else userSection + "\n\n" + learnedSection
    }

    private fun learnedInstructions(
        learnedTerms: List<LearnedGlossaryTerm>,
        relevantText: String?,
        userSourceKeys: Set<String>,
    ): String {
        if (learnedTerms.isEmpty()) return ""
        val relevant = LearnedGlossary.relevant(learnedTerms, relevantText, userSourceKeys)
        if (relevant.isEmpty()) return ""
        return buildString {
            appendLine("Known names and terms of this series (learned from earlier pages; reuse exactly these renderings):")
            relevant.forEach { term ->
                append("- ")
                append(term.src.singleLine())
                append(" => ")
                appendLine(term.dst.singleLine())
            }
            append("Do not list these again in \"__terms__\".")
        }
    }

    private fun isRelevantToText(sourceTerm: String, text: String): Boolean {
        val clean = sourceTerm.trim()
        if (clean.isEmpty() || text.isBlank()) return false
        if (text.contains(clean, ignoreCase = true)) return true
        return WORD_SPLIT_REGEX.split(clean)
            .any { token -> token.length >= 3 && text.contains(token, ignoreCase = true) }
    }

    private fun containsTerm(text: String, term: String): Boolean {
        if (term.isBlank()) return false
        return boundedRegex(term).containsMatchIn(text)
    }

    private fun replaceBounded(text: String, source: String, target: String): String {
        if (source.isBlank()) return text
        return boundedRegex(source).replace(text) { target }
    }

    private fun boundedRegex(term: String): Regex {
        val cleanTerm = term.trim()
        val escaped = Regex.escape(cleanTerm)
        val firstChar = cleanTerm.firstOrNull()
        val lastChar = cleanTerm.lastOrNull()
        val leftBoundary = if (firstChar != null && firstChar.isLetterOrDigit() && !isCjkOrKanaOrHangul(firstChar)) {
            "(?<![\\p{L}\\p{N}])"
        } else {
            ""
        }
        val rightBoundary = if (lastChar != null && lastChar.isLetterOrDigit() && !isCjkOrKanaOrHangul(lastChar)) {
            "(?![\\p{L}\\p{N}])"
        } else {
            ""
        }
        return Regex("$leftBoundary$escaped$rightBoundary", RegexOption.IGNORE_CASE)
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

    private fun protectedToken(index: Int): String =
        "NOXTERM${index.toString().padStart(4, '0')}ZXQ"

    private fun tolerantTokenRegex(token: String): Regex {
        val sep = "[\\s._·\\-]*"
        val exactPattern = token.map { character ->
            if (character == '0') "[0Oo]" else Regex.escape(character.toString())
        }.joinToString(sep)
        val indexMatch = Regex("""(\d{4})""").find(token)?.groupValues?.getOrNull(1)
        val combined = if (indexMatch != null) {
            val idxNum = indexMatch.toInt()
            val idxPattern = if (idxNum == 0) "[0Oo]+" else "[0Oo]*${idxNum.toString().map { if (it == '0') "[0Oo]" else it.toString() }.joinToString("")}"
            "(?:$exactPattern|n${sep}o${sep}x${sep}t${sep}e${sep}r${sep}m${sep}$idxPattern(?![0-9Oo])(?:${sep}z${sep}x${sep}q)?|n${sep}o${sep}x${sep}[a-z]{0,8}${sep}$idxPattern(?![0-9Oo])${sep}z${sep}x${sep}q|y${sep}o?${sep}m${sep}o${sep}t${sep}s${sep}u${sep}t${sep}e${sep}r${sep}m${sep}$idxPattern(?![0-9Oo])(?:${sep}z${sep}x${sep}q)?)"
        } else {
            exactPattern
        }
        return Regex(combined, RegexOption.IGNORE_CASE)
    }

    private val ANY_NOXTERM_TOKEN_REGEX = Regex(
        """n[\s._·-]*o[\s._·-]*x[\s._·-]*t[\s._·-]*e[\s._·-]*r[\s._·-]*m[\s._·-]*([0-9Oo]{1,6})(?:[\s._·-]*z[\s._·-]*x[\s._·-]*q)?""",
        RegexOption.IGNORE_CASE,
    )

    private fun combinedEntries(
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore?,
        onlyGlossary: Boolean,
    ): List<TranslationMemoryEntry> {
        val manual = if (onlyGlossary) {
            if (preferenceStore != null) {
                TranslationMemory.glossaryEntries(context, preferenceStore)
            } else {
                TranslationMemory.glossaryEntries(context)
            }
        } else {
            if (preferenceStore != null) {
                TranslationMemory.entries(context, preferenceStore)
            } else {
                TranslationMemory.entries(context)
            }
        }
        if (context.mangaTitle.isBlank() || context.sourceLanguage.isBlank() || context.targetLanguage.isBlank()) {
            return manual
        }
        val from = eu.kanade.translation.recognizer.TextRecognizerLanguage.entries
            .firstOrNull { it.code.equals(context.sourceLanguage, ignoreCase = true) }
            ?: return manual
        val to = eu.kanade.translation.translator.TextTranslatorLanguage.entries
            .firstOrNull { it.code.equals(context.targetLanguage, ignoreCase = true) }
            ?: return manual
        val learned = runCatching { LearnedGlossaryStore.terms(context.mangaTitle, from, to) }.getOrDefault(emptyList())
        if (learned.isEmpty()) return manual
        val manualKeys = manual.mapTo(HashSet()) { LearnedGlossary.key(it.source) }
        val extra = learned.mapNotNull { term ->
            val key = LearnedGlossary.key(term.src)
            if (key.isEmpty() || key in manualKeys) return@mapNotNull null
            manualKeys.add(key)
            TranslationMemoryEntry(
                source = term.src,
                target = term.dst,
                type = TranslationMemoryEntryType.NAME,
                isProtected = true,
            )
        }
        return if (extra.isEmpty()) manual else manual + extra
    }

    private fun preserveSourceCasing(
        matched: String,
        canonicalTarget: String,
        entryType: TranslationMemoryEntryType = TranslationMemoryEntryType.TERM,
    ): String {
        val letters = matched.filter(Char::isLetter)
        val isProperEntity = entryType == TranslationMemoryEntryType.NAME || entryType == TranslationMemoryEntryType.TITLE
        return when {
            letters.length >= 2 && letters.all(Char::isUpperCase) -> canonicalTarget.uppercase(Locale.ROOT)
            !isProperEntity && letters.length >= 2 && letters.all(Char::isLowerCase) -> canonicalTarget.lowercase(Locale.ROOT)
            isProperEntity -> canonicalTarget
            matched.equals(canonicalTarget, ignoreCase = true) -> matched
            else -> canonicalTarget
        }
    }

    private fun normalizeForWholeMatch(text: String): String = text
        .trim()
        .lowercase()
        .replace(Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$"), "")
        .replace(Regex("\\s+"), " ")

    private fun TranslationMemoryEntryType.promptLabel(): String = when (this) {
        TranslationMemoryEntryType.TERM -> "TERMO"
        TranslationMemoryEntryType.NAME -> "NOME"
        TranslationMemoryEntryType.TITLE -> "TÍTULO"
        TranslationMemoryEntryType.TECHNIQUE -> "TÉCNICA"
        TranslationMemoryEntryType.MANUAL_CORRECTION -> "CORREÇÃO"
    }

    private fun String.singleLine(): String = replace(Regex("\\s+"), " ").trim()

    private val WORD_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private const val MAX_PROMPT_ENTRIES = 300
    private const val MAX_PROTECTED_ENTRIES = 128
}
