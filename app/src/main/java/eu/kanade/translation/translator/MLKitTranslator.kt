package eu.kanade.translation.translator

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await

class MLKitTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val strictOffline: Boolean = false,
    private val useCache: Boolean = true,
) : TextTranslator {

    private val targetLanguageTag = TranslateLanguage.fromLanguageTag(toLang.code) ?: TranslateLanguage.ENGLISH

    private var translator = Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(fromLang.code)
            .setTargetLanguage(targetLanguageTag)
            .build(),
    )

    private var conditions = DownloadConditions.Builder().build()

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val sequentialBlocks = pages.values.flatMap { it.blocks }
        if (sequentialBlocks.isEmpty()) return

        val normalizedTexts = sequentialBlocks.map { normalizeOcrText(it.text) }
        val mtSourceTexts = normalizedTexts.map {
            when {
                fromLang == TextRecognizerLanguage.ENGLISH -> expandColloquialEnglishForOfflineMt(it)
                isCasedNonAsianSource() -> normalizeAllCapsForOfflineMt(it)
                else -> it
            }
        }
        val preparedTexts = mtSourceTexts.map { TranslationGlossary.prepare(it, context) }
        val cached = if (useCache) {
            normalizedTexts.map { TranslationCache.get(context, fromLang, toLang, it) }
        } else {
            List(sequentialBlocks.size) { null }
        }

        val uniqueKeyToIdx = LinkedHashMap<String, Int>()
        val uniquePreparedInputs = mutableListOf<String>()
        val uniqueSourceForPostEdit = mutableListOf<String>()
        val blockToUniqueIdx = IntArray(sequentialBlocks.size) { -1 }

        for (i in sequentialBlocks.indices) {
            if (cached[i] != null) continue
            val norm = normalizedTexts[i]
            if (norm.none(Char::isLetter)) continue
            val key = preparedTexts[i].textForTranslation
            val existing = uniqueKeyToIdx[key]
            if (existing != null) {
                blockToUniqueIdx[i] = existing
            } else {
                val uIdx = uniquePreparedInputs.size
                uniqueKeyToIdx[key] = uIdx
                uniquePreparedInputs += key
                uniqueSourceForPostEdit += norm
                blockToUniqueIdx[i] = uIdx
            }
        }

        val uniqueTranslations = if (uniquePreparedInputs.isEmpty()) {
            emptyList()
        } else {
            if (strictOffline) {
                val downloaded = RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .mapTo(hashSetOf()) { it.language }
                check(fromLang.code in downloaded && targetLanguageTag in downloaded) {
                    "Pacote ML Kit offline ausente para ${fromLang.code}->${toLang.code}. Baixe em Modelos OCR e Tradução Offline."
                }
            } else {
                translator.downloadModelIfNeeded(conditions).await()
            }
            translateBlocksWithContext(
                texts = uniquePreparedInputs,
                sourceTextsForPostEdit = uniqueSourceForPostEdit,
            )
        }

        sequentialBlocks.forEachIndexed { index, block ->
            val uIdx = blockToUniqueIdx[index]
            val finalTranslation = when {
                cached[index] != null -> cached[index]!!
                uIdx >= 0 -> TranslationGlossary.resolve(
                    prepared = preparedTexts[index],
                    translatedText = uniqueTranslations[uIdx],
                    context = context,
                )
                else -> normalizedTexts[index]
            }
            block.translation = TranslationGlossary.apply(
                sourceText = block.text,
                translatedText = finalTranslation,
                context = context,
            )
            if (useCache && cached[index] == null) {
                TranslationCache.put(
                    context = context,
                    fromLang = fromLang,
                    toLang = toLang,
                    source = normalizedTexts[index],
                    target = block.translation,
                )
            }
        }
    }

    private suspend fun translateBlocksWithContext(
        texts: List<String>,
        sourceTextsForPostEdit: List<String> = texts,
    ): List<String> {
        val normalizedTexts = texts.map(::normalizeOcrText)
        val translations = MutableList(normalizedTexts.size) { "" }
        val chunks = buildMachineTranslationChunks(
            texts = normalizedTexts,
            maxCharacters = MLKIT_CONTEXT_MAX_CHARACTERS,
            maxItems = MLKIT_CONTEXT_MAX_ITEMS,
        )

        chunks.forEach { chunk ->
            val useBatchMarkers = !isCjkLanguage() && chunk.size > 1
            val parsedTranslations = if (useBatchMarkers) {
                val contextualResult = runCatching {
                    translator.translate(buildMarkedMachineTranslationText(chunk)).await()
                }.getOrNull()
                contextualResult?.let { parseMarkedMachineTranslations(it, chunk) }
            } else {
                null
            }

            if (parsedTranslations != null) {
                parsedTranslations.forEach { (index, value) -> translations[index] = value }
            } else {
                val semaphore = Semaphore(MLKIT_CONCURRENT_REQUESTS)
                coroutineScope {
                    chunk.map { item ->
                        async {
                            semaphore.withPermit {
                                translations[item.index] = translateSingleWithGuard(item.value)
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        findSuspiciousDuplicateTranslationIndices(normalizedTexts, translations).forEach { index ->
            val individualTranslation = runCatching {
                translateSingleWithGuard(normalizedTexts[index])
            }.getOrNull()
            if (!individualTranslation.isNullOrBlank()) {
                translations[index] = individualTranslation
            }
        }

        return translations.mapIndexed { index, translated ->
            val finalTranslation = translated.takeIf { it.isNotBlank() } ?: normalizedTexts[index]
            postEditMachineTranslation(
                sourceText = sourceTextsForPostEdit[index],
                translatedText = finalTranslation,
                targetLanguage = toLang,
            )
        }
    }

    private fun isCjkLanguage(): Boolean =
        fromLang == TextRecognizerLanguage.JAPANESE ||
            fromLang == TextRecognizerLanguage.KOREAN ||
            fromLang == TextRecognizerLanguage.CHINESE

    private fun isCasedNonAsianSource(): Boolean =
        !isCjkLanguage() && fromLang.code !in NON_CASED_SOURCE_LANGS

    private suspend fun translateSingleWithGuard(sourceText: String): String {
        val initialInput = if (isCasedNonAsianSource()) normalizeAllCapsForOfflineMt(sourceText) else sourceText
        val initial = translator.translate(initialInput).await()
        if (!needsSingleRescue(sourceText, initial)) return initial

        if (isCasedNonAsianSource()) {
            val expanded = expandColloquialEnglishForOfflineMt(sourceText)
            if (expanded != sourceText && expanded.isNotBlank()) {
                val retriedExp = runCatching { translator.translate(expanded).await() }.getOrNull()
                if (!retriedExp.isNullOrBlank() && !needsSingleRescue(sourceText, retriedExp)) {
                    return retriedExp
                }
            }
            val sentenceCase = normalizeAllCapsForOfflineMt(sourceText)
            if (sentenceCase != initialInput && sentenceCase.isNotBlank()) {
                val retriedCase = runCatching { translator.translate(sentenceCase).await() }.getOrNull()
                if (!retriedCase.isNullOrBlank() && !needsSingleRescue(sourceText, retriedCase)) {
                    return retriedCase
                }
            }
            val strippedPunct = sourceText.trimEnd('!', '?', '.', '~', '…')
            if (strippedPunct != sourceText && strippedPunct.isNotBlank()) {
                val tail = sourceText.substring(strippedPunct.length)
                val core = normalizeAllCapsForOfflineMt(expandColloquialEnglishForOfflineMt(strippedPunct))
                val retriedStrip = runCatching { translator.translate(core).await() }.getOrNull()
                if (!retriedStrip.isNullOrBlank() && !needsSingleRescue(strippedPunct, retriedStrip)) {
                    return retriedStrip.trimEnd('.', '!', '?') + tail
                }
            }
            val lower = sourceText.lowercase()
            if (lower != initialInput && lower != sentenceCase && lower.isNotBlank()) {
                val retriedLower = runCatching { translator.translate(lower).await() }.getOrNull()
                if (!retriedLower.isNullOrBlank() && !needsSingleRescue(sourceText, retriedLower)) {
                    return retriedLower
                }
            }
            if (toLang == TextTranslatorLanguage.PORTUGUESE) {
                lookupComicInterjectionFallbackPt(sourceText)?.let { return it }
            }
        }

        val punctCleaned = normalizeAsianPunctuationForMt(initialInput)
        if (punctCleaned != initialInput && punctCleaned.isNotBlank()) {
            val retried = runCatching { translator.translate(punctCleaned).await() }.getOrNull()
            if (!retried.isNullOrBlank() && !needsSingleRescue(sourceText, retried)) {
                return retried
            }
        }

        val clauses = punctCleaned.split(CLAUSE_SPLIT_REGEX)
            .map(String::trim)
            .filter(String::isNotEmpty)
        if (clauses.size > 1) {
            val joined = clauses.mapNotNull { clause ->
                runCatching { translator.translate(clause).await().trim() }.getOrNull()?.takeIf { it.isNotBlank() }
            }.joinToString(", ")
            if (joined.isNotBlank() && !needsSingleRescue(sourceText, joined)) {
                return joined
            }
        }

        return collapseDegenerateRepetitions(initial)
    }

    private fun needsSingleRescue(sourceText: String, output: String): Boolean {
        if (output.isBlank()) return true
        if (hasRepetitiveLoop(output)) return true
        if (fromLang.code != targetLanguageTag &&
            sourceText.count(Char::isLetter) >= 3 &&
            output.trim().equals(sourceText.trim(), ignoreCase = true)
        ) {
            return true
        }
        if (isCjkLanguage() && !toLang.code.startsWith("ja") && !toLang.code.startsWith("zh") && !toLang.code.startsWith("ko")) {
            val letters = output.filter(Char::isLetter)
            if (letters.isNotEmpty()) {
                val cjkCount = letters.count(::isAsianScriptChar)
                if (cjkCount * 100 >= letters.length * 35) return true
            }
        }
        return false
    }

    internal companion object {
        const val MLKIT_CONTEXT_MAX_CHARACTERS = 3_000
        const val MLKIT_CONTEXT_MAX_ITEMS = 16
        const val MLKIT_CONCURRENT_REQUESTS = 4
        private val CLAUSE_SPLIT_REGEX = Regex("""[、，,;；。]+""")
        private val NON_CASED_SOURCE_LANGS = setOf("ar", "he", "hi", "mr", "ne", "bn", "ta", "te", "th")
        private val ENGLISH_FIRST_PERSON_REGEX = Regex("""\bi(?='(?:m|ll|ve|d)\b|\b)""", RegexOption.IGNORE_CASE)
        private val COLLOQUIAL_EN_MAP = listOf(
            Regex("""\bi\s+ain't\b""", RegexOption.IGNORE_CASE) to "I am not",
            Regex("""\b(you|we|they)\s+ain't\b""", RegexOption.IGNORE_CASE) to "$1 are not",
            Regex("""\bain't\b""", RegexOption.IGNORE_CASE) to "is not",
            Regex("""\bgonna\b""", RegexOption.IGNORE_CASE) to "going to",
            Regex("""\bwanna\b""", RegexOption.IGNORE_CASE) to "want to",
            Regex("""\bgotta\b""", RegexOption.IGNORE_CASE) to "have to",
            Regex("""\bdunno\b""", RegexOption.IGNORE_CASE) to "do not know",
            Regex("""\by'all\b""", RegexOption.IGNORE_CASE) to "you all",
            Regex("""\blemme\b""", RegexOption.IGNORE_CASE) to "let me",
            Regex("""\bgimme\b""", RegexOption.IGNORE_CASE) to "give me",
            Regex("""\bc'mon\b""", RegexOption.IGNORE_CASE) to "come on",
            Regex("""\bkinda\b""", RegexOption.IGNORE_CASE) to "kind of",
            Regex("""\bsorta\b""", RegexOption.IGNORE_CASE) to "sort of",
            Regex("""\boutta\b""", RegexOption.IGNORE_CASE) to "out of",
            Regex("""\b'cause\b""", RegexOption.IGNORE_CASE) to "because",
            // Missing-apostrophe comic OCR contractions (seen in strict_offline WARN:echo audits)
            Regex("""\bcant\b""", RegexOption.IGNORE_CASE) to "cannot",
            Regex("""\bdont\b""", RegexOption.IGNORE_CASE) to "do not",
            Regex("""\bwont\b""", RegexOption.IGNORE_CASE) to "will not",
            Regex("""\bdidnt\b""", RegexOption.IGNORE_CASE) to "did not",
            Regex("""\bisnt\b""", RegexOption.IGNORE_CASE) to "is not",
            Regex("""\barent\b""", RegexOption.IGNORE_CASE) to "are not",
            Regex("""\bwasnt\b""", RegexOption.IGNORE_CASE) to "was not",
            Regex("""\bwerent\b""", RegexOption.IGNORE_CASE) to "were not",
            Regex("""\bcouldnt\b""", RegexOption.IGNORE_CASE) to "could not",
            Regex("""\bwouldnt\b""", RegexOption.IGNORE_CASE) to "would not",
            Regex("""\bshouldnt\b""", RegexOption.IGNORE_CASE) to "should not",
            Regex("""\btheres\b""", RegexOption.IGNORE_CASE) to "there is",
            Regex("""\bthats\b""", RegexOption.IGNORE_CASE) to "that is",
            Regex("""\bwhats\b""", RegexOption.IGNORE_CASE) to "what is",
            Regex("""\bim\b""", RegexOption.IGNORE_CASE) to "I am",
            Regex("""\bwoah\b""", RegexOption.IGNORE_CASE) to "whoa",
        )
        private val COMIC_ELONGATED_A_REGEX = Regex("""\b([bcdfghjklmnpqrstvwxyz]+)(a{2,})([bcdfghjklmnpqrstvwxyz]*)\b""", RegexOption.IGNORE_CASE)
        private val COMIC_TRIPLE_LETTER_REGEX = Regex("""([a-z])\1{2,}""", RegexOption.IGNORE_CASE)
        private val COMIC_INTERJECTION_PT = mapOf(
            "huh" to "Hein", "wait" to "Espera", "what" to "O quê", "wha" to "O quê", "no way" to "Sem chance",
            "damn" to "Droga", "dammit" to "Droga", "shit" to "Merda", "fuck" to "Porra",
            "shut up" to "Cala a boca", "hold on" to "Espera aí", "let's go" to "Vamos lá",
            "lets go" to "Vamos lá", "stop" to "Pare", "seriously" to "Sério", "really" to "Mesmo",
            "come on" to "Vamos lá", "my bad" to "Foi mal", "of course" to "Claro",
            "not yet" to "Ainda não", "so what" to "E daí", "never mind" to "Deixa pra lá",
            "watch out" to "Cuidado", "look out" to "Cuidado", "excuse me" to "Com licença",
            "sorry" to "Desculpa", "thanks" to "Obrigado", "thank you" to "Obrigado",
            "hey" to "Ei", "yo" to "E aí", "yeah" to "É", "yep" to "Sim", "nope" to "Não",
            "right" to "Certo", "sure" to "Claro", "fine" to "Tudo bem", "please" to "Por favor",
            "whoa" to "Uau", "woah" to "Uau", "wow" to "Uau", "ugh" to "Argh", "geez" to "Nossa",
            "ugh, geez" to "Argh, nossa", "ouch" to "Ai", "ouchie" to "Ai, ai",
            "ouchie, ouchie" to "Ai, ai", "idiot" to "Idiota", "sulking" to "Emburrado",
            "sigh" to "Suspiro", "gasp" to "Arf", "pant" to "Arf", "huff" to "Arf",
            "gulp" to "Glup", "tsk" to "Tsc", "whew" to "Ufa", "eek" to "Eita", "ack" to "Argh",
            "y-you" to "V-você", "i-i" to "E-eu", "cant" to "Não pode", "cannot" to "Não pode",
        )

        internal fun expandColloquialEnglishForOfflineMt(text: String): String {
            var res = normalizeAllCapsForOfflineMt(text)
            // Squash elongated comic vowels (e.g. "Whaaat?!" -> "What?!", "Nooooo!" -> "No!")
            res = COMIC_TRIPLE_LETTER_REGEX.replace(res) { m -> m.groupValues[1] }
            res = COMIC_ELONGATED_A_REGEX.replace(res) { m ->
                val word = m.value.lowercase()
                if (word.startsWith("wha")) "${m.groupValues[1]}a${m.groupValues[3]}" else m.value
            }
            for ((rx, repl) in COLLOQUIAL_EN_MAP) {
                res = rx.replace(res) { m ->
                    val expanded = m.value.replace(rx, repl)
                    val mFirst = m.value.firstOrNull()
                    if (mFirst != null && mFirst.isUpperCase() && !m.value.equals("i ain't", ignoreCase = true) && !expanded.startsWith("I ")) {
                        expanded.replaceFirstChar { it.uppercaseChar() }
                    } else {
                        expanded
                    }
                }
            }
            return res
        }

        internal fun lookupComicInterjectionFallbackPt(sourceText: String): String? {
            val trimmed = sourceText.trim()
            val stripped = trimmed.trimEnd('!', '?', '.', '~', '…')
            val tail = trimmed.substring(stripped.length)
            val key = stripped.lowercase().replace(Regex("""\s+"""), " ").trim()
            val pt = COMIC_INTERJECTION_PT[key] ?: return null
            val allCaps = stripped.count(Char::isUpperCase) >= stripped.count(Char::isLetter).coerceAtLeast(1) * 0.8
            return (if (allCaps) pt.uppercase() else pt) + tail
        }

        internal fun normalizeAllCapsForOfflineMt(text: String, isEnglish: Boolean = true): String {
            val letters = text.filter(Char::isLetter)
            if (letters.length < 3) return text
            val upperRatio = letters.count(Char::isUpperCase).toFloat() / letters.length.toFloat()
            if (upperRatio < 0.85f) return text
            val lowered = text.lowercase()
            val out = StringBuilder(lowered.length)
            var capitalizeNext = true
            for (ch in lowered) {
                if (capitalizeNext && ch.isLetter()) {
                    out.append(ch.uppercaseChar())
                    capitalizeNext = false
                } else {
                    out.append(ch)
                    if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                        capitalizeNext = true
                    }
                }
            }
            val sentenceCased = out.toString()
            return if (isEnglish) {
                ENGLISH_FIRST_PERSON_REGEX.replace(sentenceCased) { m ->
                    "I" + m.value.substring(1)
                }
            } else {
                sentenceCased
            }
        }

        internal fun normalizeAsianPunctuationForMt(text: String): String = text
            .replace("！？", "?!")
            .replace("？！", "?!")
            .replace('！', '!')
            .replace('？', '?')
            .replace("…", "...")
            .replace(Regex("""\.{3,}"""), "...")
            .replace('・', ' ')
            .replace('：', ':')
            .replace('「', '"')
            .replace('」', '"')
            .replace('『', '"')
            .replace('』', '"')
            .replace(Regex("""\s{2,}"""), " ")
            .trim()

        internal fun hasRepetitiveLoop(text: String): Boolean {
            val tokens = text.trim().split(Regex("""[\s,，.。!！?？]+""")).filter { it.length >= 2 }
            if (tokens.size < 4) return false
            var streak = 1
            for (i in 1 until tokens.size) {
                if (tokens[i].equals(tokens[i - 1], ignoreCase = true)) {
                    streak++
                    if (streak >= 3) return true
                } else {
                    streak = 1
                }
            }
            return tokens.groupingBy { it.lowercase() }.eachCount().values.any { it >= 5 }
        }

        internal fun collapseDegenerateRepetitions(text: String): String {
            val parts = text.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
            if (parts.size < 4) return text
            val deduped = ArrayList<String>(parts.size)
            for (tok in parts) {
                val prev = deduped.lastOrNull()
                if (prev == null || !prev.equals(tok, ignoreCase = true)) {
                    deduped += tok
                }
            }
            return deduped.joinToString(" ")
        }

        suspend fun areLanguageModelsDownloaded(
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
        ): Boolean = runCatching {
            val targetTag = TranslateLanguage.fromLanguageTag(toLang.code) ?: return@runCatching false
            val downloaded = RemoteModelManager.getInstance()
                .getDownloadedModels(TranslateRemoteModel::class.java)
                .await()
                .mapTo(hashSetOf()) { it.language }
            fromLang.code in downloaded && targetTag in downloaded
        }.getOrDefault(false)

        private fun isAsianScriptChar(ch: Char): Boolean {
            val block = Character.UnicodeBlock.of(ch) ?: return false
            return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
                block == Character.UnicodeBlock.HIRAGANA ||
                block == Character.UnicodeBlock.KATAKANA ||
                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                block == Character.UnicodeBlock.HANGUL_JAMO
        }
    }

    override fun close() {
        translator.close()
    }
}
