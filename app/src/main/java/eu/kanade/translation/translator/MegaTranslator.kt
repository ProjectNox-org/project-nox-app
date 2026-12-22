package eu.kanade.translation.translator

import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.presentation.TranslationScriptHelper
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale
import kotlin.math.max

/**
 * Pure, deterministic consensus, escalation, and scoring core for [MegaTranslator].
 * Validates script fidelity (including EN->AR RTL and PT-BR fluency), numbers, negations,
 * glossary placeholders, and inter-engine agreement without ever defaulting blindly to "longest".
 */
internal object MegaTranslatorConsensus {

    data class EngineCandidate(
        val engineTag: String,
        val text: String,
    )

    data class SelectionResult(
        val text: String,
        val winnerEngine: String,
    )

    internal fun isUntranslatedLatinLeakForNonLatinTarget(
        source: String,
        candidate: String,
        toLang: TextTranslatorLanguage,
    ): Boolean {
        val code = toLang.code.lowercase(Locale.ROOT).substringBefore('-')
        if (code !in NON_LATIN_TARGET_CODES) return false
        if (isLikelyInvariant(source)) return false
        val letters = candidate.filter(Char::isLetter)
        if (letters.length < 4) return false
        val latinAscii = letters.count { it in 'a'..'z' || it in 'A'..'Z' }
        return latinAscii.toFloat() / letters.length.toFloat() >= 0.70f
    }

    private val NON_LATIN_TARGET_CODES = setOf(
        "el", "hi", "th", "ta", "te", "he", "bn", "mr", "ne", "ru", "uk", "ar", "fa", "ur", "ja", "ko", "zh", "bg", "sr", "be", "mk", "ka", "hy",
    )

    private val noxtermRegex = Regex("""NOXTERM\d{4}ZXQ""", RegexOption.IGNORE_CASE)
    private val ptEuLeakRegex = Regex(
        """(?iu)(?<!\p{L})(est[aá]s?|estou|estamos|est[aã]o|estava)\s+a\s+\p{L}{2,}(ar|er|ir)(?!\p{L})""",
    )
    private val ptLiteralCalqueRegex = Regex(
        """(?iu)(?:^\s*eu\s+vejo[.!…]*\s*$|(?<!\p{L})(?:n[aã]o\s+h[aá]\s+maneira|nenhuma\s+maneira|o\s+que\s+no\s+mundo|quem\s+no\s+mundo|leve\s+com\s+calma)(?!\p{L}))""",
    )
    private val enNegationRegex = Regex(
        """(?iu)(?<!\p{L})(not|n't|never|no|nothing|nobody|nowhere|neither|cannot|can't|won't|don't|didn't|doesn't|isn't|aren't|wasn't|weren't)(?!\p{L})""",
    )
    private val esNegationRegex = Regex("""(?iu)(?<!\p{L})(no|nunca|jam[aá]s|nada|nadie|tampoco)(?!\p{L})""")
    private val ptNegationRegex = Regex("""(?iu)(?<!\p{L})(n[aã]o|nunca|jamais|nada|ningu[eé]m|nenhum|nem)(?!\p{L})""")
    private val arNegationTokens = listOf("لا", "لم", "لن", "ليس", "ما", "أبدا", "أبداً")

    fun isAlreadyInTargetLanguage(
        text: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return true
        if (clean.none(Char::isLetter)) return true
        if (fromLang.code.equals(toLang.code, ignoreCase = true)) return true
        if (toLang == TextTranslatorLanguage.ARABIC) {
            val hasArabic = TranslationScriptHelper.containsArabicOrRtl(clean)
            val hasLatinOrCjk = clean.any { it in 'A'..'Z' || it in 'a'..'z' || TranslationScriptHelper.containsCjk(it.toString()) }
            if (hasArabic && !hasLatinOrCjk) return true
        }
        return false
    }

    fun shouldEscalateForVerification(
        sourceText: String,
        candidate: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Boolean {
        val cleanSource = normalizeOcrText(sourceText)
        val cleanCand = normalizeOcrText(candidate)
        if (cleanSource.isEmpty() || cleanSource.none(Char::isLetter)) return false
        if (TranslationRecoveryPolicy.isWatermarkOrCredit(cleanSource)) return false

        if (cleanCand.isBlank()) return true
        if (cleanCand.contains("__YMX_BLOCK", ignoreCase = true)) return true
        if (cleanCand.endsWith("null", ignoreCase = true) && !cleanSource.endsWith("null", ignoreCase = true)) return true
        if (TranslationQualityGuard.shouldRetry(cleanSource, cleanCand, fromLang, toLang)) return true

        val sourceTokens = noxtermRegex.findAll(cleanSource).map { it.value.uppercase(Locale.ROOT) }.toSet()
        if (sourceTokens.any { token -> !cleanCand.contains(token, ignoreCase = true) }) return true

        val sourceDigits = normalizedDigitTokens(cleanSource)
        if (sourceDigits.isNotEmpty() && sourceDigits != normalizedDigitTokens(cleanCand)) return true

        if (hasClearNegation(cleanSource, fromLang.code) && !hasClearNegation(cleanCand, toLang.code)) {
            return true
        }
        if ((cleanSource.contains('?') || cleanSource.contains('？')) &&
            !cleanCand.contains('?') && !cleanCand.contains('؟')
        ) {
            return true
        }
        if (toLang == TextTranslatorLanguage.PORTUGUESE && ptLiteralCalqueRegex.containsMatchIn(cleanCand)) {
            return true
        }

        if (toLang == TextTranslatorLanguage.ARABIC &&
            cleanCand.any(Char::isLetter) &&
            !TranslationScriptHelper.containsArabicOrRtl(cleanCand)
        ) {
            return true
        }
        if (toLang == TextTranslatorLanguage.PORTUGUESE && TranslationScriptHelper.containsCjk(cleanCand)) {
            return true
        }

        // Universal non-Latin output check: detect untranslated Latin/English leaks for ANY non-Latin target
        // (Greek, Indic, Thai, Hebrew, Cyrillic, Arabic, CJK) so cascade retries next free provider.
        if (isUntranslatedLatinLeakForNonLatinTarget(cleanSource, cleanCand, toLang)) {
            return true
        }

        if (cleanSource.length >= 12) {
            val ratio = cleanCand.length.toFloat() / cleanSource.length.toFloat()
            if (ratio < 0.25f || ratio > 4.0f) return true
        }

        val cjkSource = fromLang == TextRecognizerLanguage.JAPANESE ||
            fromLang == TextRecognizerLanguage.CHINESE ||
            fromLang == TextRecognizerLanguage.KOREAN
        if (cjkSource && cleanSource.count { !it.isWhitespace() } in 2..14) {
            return true
        }
        return false
    }

    fun selectBestCandidate(
        sourceText: String,
        candidates: List<EngineCandidate>,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): SelectionResult {
        val nonBlank = candidates.map { it.copy(text = normalizeOcrText(it.text)) }
            .filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return SelectionResult("", "none")
        if (nonBlank.size == 1) return SelectionResult(nonBlank.first().text, nonBlank.first().engineTag)

        val scored = nonBlank.mapIndexed { idx, candidate ->
            val peers = nonBlank.filterIndexed { otherIdx, _ -> otherIdx != idx }
            val score = scoreCandidate(sourceText, candidate.text, peers.map { it.text }, fromLang, toLang) +
                engineReliabilityPrior(candidate.engineTag, toLang)
            candidate to score
        }
        val best = scored.maxByOrNull { it.second }?.first ?: nonBlank.first()
        return SelectionResult(best.text, best.engineTag)
    }

    fun scoreCandidate(
        sourceText: String,
        candidate: String,
        peerCandidates: List<String>,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Double {
        val cleanSource = normalizeOcrText(sourceText)
        val cleanCand = normalizeOcrText(candidate)
        if (cleanCand.isBlank()) return -1_000.0

        var score = 0.0

        // Penalize untranslated echo when source isn't a pure invariant/name.
        if (cleanSource.equals(cleanCand, ignoreCase = true) && !isLikelyInvariant(cleanSource)) {
            score -= 60.0
        }
        if (cleanCand.contains("__YMX_BLOCK", ignoreCase = true)) score -= 80.0
        if (cleanCand.endsWith("null", ignoreCase = true) && !cleanSource.endsWith("null", ignoreCase = true)) {
            score -= 40.0
        }

        // Script fidelity (universal non-Latin leak guard)
        if (isUntranslatedLatinLeakForNonLatinTarget(cleanSource, cleanCand, toLang)) {
            score -= 75.0
        }
        when (toLang) {
            TextTranslatorLanguage.ARABIC -> {
                val arabicChars = cleanCand.count { TranslationScriptHelper.containsArabicOrRtl(it.toString()) }
                val totalLetters = cleanCand.count(Char::isLetter).coerceAtLeast(1)
                val arabicRatio = arabicChars.toDouble() / totalLetters
                score += arabicRatio * 40.0
                if (arabicChars == 0 && cleanCand.any(Char::isLetter)) score -= 50.0
            }
            TextTranslatorLanguage.PORTUGUESE -> {
                if (TranslationScriptHelper.containsCjk(cleanCand)) score -= 55.0
                if (ptEuLeakRegex.containsMatchIn(cleanCand)) score -= 28.0
                if (ptLiteralCalqueRegex.containsMatchIn(cleanCand)) score -= 22.0
                if (fromLang == TextRecognizerLanguage.ENGLISH &&
                    TranslationQualityGuard.shouldRetry(cleanSource, cleanCand, fromLang, toLang)
                ) {
                    score -= 40.0
                }
            }
            else -> Unit
        }

        // Numeric integrity
        val srcDigits = normalizedDigitTokens(cleanSource)
        if (srcDigits.isNotEmpty()) {
            val candDigits = normalizedDigitTokens(cleanCand)
            score += if (srcDigits == candDigits) 18.0 else -24.0
        }

        // Punctuation & intent fidelity (?, !, ...)
        val srcHasQuestion = cleanSource.contains('?') || cleanSource.contains('？')
        if (srcHasQuestion) {
            score += if (cleanCand.contains('?') || cleanCand.contains('؟')) 10.0 else -14.0
        }
        val srcHasBang = cleanSource.contains('!') || cleanSource.contains('！')
        if (srcHasBang && (cleanCand.contains('!') || cleanCand.contains('؟'))) {
            score += 6.0
        }

        // Negation preservation
        if (hasClearNegation(cleanSource, fromLang.code)) {
            score += if (hasClearNegation(cleanCand, toLang.code)) 18.0 else -30.0
        }

        // Protected glossary token preservation
        val srcTokens = noxtermRegex.findAll(cleanSource).map { it.value.uppercase(Locale.ROOT) }.toSet()
        if (srcTokens.isNotEmpty()) {
            score += if (srcTokens.all { cleanCand.contains(it, ignoreCase = true) }) 25.0 else -50.0
        }

        // Inter-engine semantic/trigram agreement avoids picking single-engine hallucinations
        if (peerCandidates.isNotEmpty()) {
            val maxSim = peerCandidates.maxOf { peer -> characterTrigramJaccard(cleanCand, peer) }
            score += maxSim * 20.0
        }

        // Speech-bubble length calibration (reward natural proportionality, penalize truncation/bloat)
        val srcLen = cleanSource.length.coerceAtLeast(1)
        val ratio = cleanCand.length.toFloat() / srcLen.toFloat()
        score += when {
            ratio < 0.25f -> -25.0
            ratio in 0.45f..1.85f -> 10.0
            ratio > 3.2f -> -18.0
            else -> 0.0
        }
        return score
    }

    private fun engineReliabilityPrior(tag: String, toLang: TextTranslatorLanguage): Double = when (tag) {
        "google_clients5" -> 5.0
        "google" -> 4.0
        "google_at" -> 3.8
        "mymemory" -> 2.5
        "mlkit" -> if (toLang == TextTranslatorLanguage.ARABIC) 1.0 else 2.0
        else -> 0.0
    }

    private fun isLikelyInvariant(text: String): Boolean {
        if (text.contains("NOXTERM", ignoreCase = true)) return true
        if (text.none(Char::isLetter)) return true
        val words = text.split(' ').filter { it.isNotBlank() }
        return words.size == 1 && words.first().length <= 12 && words.first().all { it.code < 0x0250 }
    }

    internal fun normalizedDigitTokens(text: String): List<String> {
        val normalized = buildString(text.length) {
            text.forEach { ch ->
                append(
                    when (ch) {
                        in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                        in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                        else -> ch
                    },
                )
            }
        }
        return Regex("\\d+").findAll(normalized).map { it.value }.toList()
    }

    private fun hasClearNegation(text: String, langCode: String): Boolean {
        return when (langCode.lowercase(Locale.ROOT).substringBefore('-')) {
            "en" -> enNegationRegex.containsMatchIn(text)
            "es" -> esNegationRegex.containsMatchIn(text)
            "pt" -> ptNegationRegex.containsMatchIn(text)
            "ar" -> arNegationTokens.any { text.contains(it) }
            "ja" -> text.contains("ない") || text.contains("ません") || text.contains("じゃ") || text.contains("ぬ")
            "ko" -> text.contains("안 ") || text.contains("못") || text.contains("않") || text.contains("없")
            "zh" -> text.contains("不") || text.contains("没") || text.contains("沒") || text.contains("别") || text.contains("別")
            else -> false
        }
    }

    internal fun characterTrigramJaccard(a: String, b: String): Double {
        val na = a.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        val nb = b.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        if (na.length < 3 || nb.length < 3) {
            val ca = na.toSet()
            val cb = nb.toSet()
            val union = (ca union cb).size.coerceAtLeast(1)
            return (ca intersect cb).size.toDouble() / union
        }
        val ta = HashSet<String>(na.length)
        val tb = HashSet<String>(nb.length)
        for (i in 0..na.length - 3) ta += na.substring(i, i + 3)
        for (i in 0..nb.length - 3) tb += nb.substring(i, i + 3)
        val union = (ta union tb).size.coerceAtLeast(1)
        return (ta intersect tb).size.toDouble() / union
    }
}

/**
 * Mega Tradutor: unified, free hybrid translator combining:
 * 1. Offline-first execution via Google ML Kit + series glossary + PT-BR post-editing when strict
 *    offline mode is enabled, offline/unconsented downloads run, or network is absent.
 * 2. Consented free online ensemble (`GoogleTranslator` primary -> selective escalation of weak,
 *    duplicated, negation-dropped, numeric-mismatched, script-broken, or short ambiguous CJK
 *    blocks to `MyMemoryTranslator` + local `MLKitTranslator`, resolved via [MegaTranslatorConsensus]).
 */
class MegaTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val contactEmail: String = "",
    private val strictOffline: Boolean = false,
    private val onlineConsentGranted: Boolean = false,
    private val cachePrefStoreProvider: () -> PreferenceStore = { Injekt.get() },
    private val isOnlineFn: () -> Boolean = { true },
    private val clients5Factory: ((TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator)? = null,
    private val googleWebDictFactory: ((TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator)? = null,
    private val googleFactory: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = DEFAULT_GOOGLE_FACTORY,
    private val googleAtFactory: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = DEFAULT_GOOGLE_AT_FACTORY,
    private val myMemoryFactory: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = { from, to ->
        MyMemoryTranslator(from, to, contactEmail = contactEmail, useCache = false)
    },
    private val mlKitFactory: (TextRecognizerLanguage, TextTranslatorLanguage, Boolean) -> TextTranslator = DEFAULT_MLKIT_FACTORY,
    private val mlKitDownloadedCheck: (suspend (TextRecognizerLanguage, TextTranslatorLanguage) -> Boolean)? = null,
) : TextTranslator {

    private val engineLock = Any()
    private var cachedClients5: TextTranslator? = null
    private var cachedGoogleWebDict: TextTranslator? = null
    private var cachedGoogle: TextTranslator? = null
    private var cachedGoogleAt: TextTranslator? = null
    private var cachedMyMemory: TextTranslator? = null
    private var cachedMlKitOnline: TextTranslator? = null
    private var cachedMlKitOffline: TextTranslator? = null

    private fun obtainClients5(): TextTranslator = synchronized(engineLock) {
        cachedClients5 ?: (clients5Factory ?: DEFAULT_CLIENTS5_FACTORY)(fromLang, toLang).also { cachedClients5 = it }
    }

    private fun obtainGoogleWebDict(): TextTranslator = synchronized(engineLock) {
        cachedGoogleWebDict ?: (googleWebDictFactory ?: DEFAULT_GOOGLE_WEB_DICT_FACTORY)(fromLang, toLang).also { cachedGoogleWebDict = it }
    }

    private fun obtainGoogle(): TextTranslator = synchronized(engineLock) {
        cachedGoogle ?: googleFactory(fromLang, toLang).also { cachedGoogle = it }
    }

    private fun obtainGoogleAt(): TextTranslator = synchronized(engineLock) {
        cachedGoogleAt ?: googleAtFactory(fromLang, toLang).also { cachedGoogleAt = it }
    }

    private fun obtainMyMemory(): TextTranslator = synchronized(engineLock) {
        cachedMyMemory ?: myMemoryFactory(fromLang, toLang).also { cachedMyMemory = it }
    }

    private fun obtainMlKit(strict: Boolean): TextTranslator = synchronized(engineLock) {
        if (strict) {
            cachedMlKitOffline ?: mlKitFactory(fromLang, toLang, true).also { cachedMlKitOffline = it }
        } else {
            cachedMlKitOnline ?: mlKitFactory(fromLang, toLang, false).also { cachedMlKitOnline = it }
        }
    }

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        ConnectedBubbleSentenceLinker.translateWithLinkedContext(
            pages = pages,
            fromLang = fromLang,
            toLang = toLang,
            context = context,
        ) { targetPages, targetContext ->
            translateCore(targetPages, targetContext)
        }
    }

    private suspend fun translateCore(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val blockPageKeys = ArrayList<String>()
        val pageDimensions = HashMap<String, Pair<Float, Float>>(pages.size)
        val sequentialBlocks = ArrayList<TranslationBlock>()
        pages.forEach { (pageKey, page) ->
            pageDimensions[pageKey] = page.imgWidth to page.imgHeight
            page.blocks.forEach { b ->
                blockPageKeys += pageKey
                sequentialBlocks += b
            }
        }
        if (sequentialBlocks.isEmpty()) return

        val prefStore = runCatching { cachePrefStoreProvider() }.getOrNull()
        val scopedContext = context.copy(
            sourceLanguage = context.sourceLanguage.ifBlank { fromLang.code },
            targetLanguage = context.targetLanguage.ifBlank { toLang.code },
        )
        val normalizedSources = sequentialBlocks.map { normalizeOcrText(it.text) }
        SeriesProperNounProtector.seedChapterProperNouns(
            context = scopedContext,
            fromLang = fromLang,
            toLang = toLang,
            sourceTexts = normalizedSources,
        )
        val toTranslateBlocks = mutableListOf<Pair<Int, TranslationBlock>>()

        for (i in sequentialBlocks.indices) {
            val block = sequentialBlocks[i]
            val src = normalizedSources[i]
            if (MegaTranslatorConsensus.isAlreadyInTargetLanguage(src, fromLang, toLang)) {
                block.translation = src
                continue
            }
            val cached = if (prefStore != null) {
                TranslationCache.get(scopedContext, fromLang, toLang, src, prefStore, engineTier = "mega")
            } else {
                TranslationCache.get(scopedContext, fromLang, toLang, src, engineTier = "mega")
            }
            if (cached != null) {
                block.translation = TranslationGlossary.apply(
                    sourceText = block.text,
                    translatedText = cached,
                    context = scopedContext,
                    preferenceStore = prefStore,
                )
                continue
            }
            toTranslateBlocks += i to block
        }

        if (toTranslateBlocks.isEmpty()) {
            disambiguateBareLateInContext(sequentialBlocks, normalizedSources, fromLang, toLang)
            return
        }

        val preparedGlossaryInputs = toTranslateBlocks.map { (seqIdx, _) ->
            TranslationGlossary.prepare(normalizedSources[seqIdx], scopedContext, prefStore).textForTranslation
        }
        val mtSourceTexts = toTranslateBlocks.map { (seqIdx, _) ->
            val flattened = flattenBalloonLinesForMt(normalizedSources[seqIdx], fromLang.isLatinScript)
            if (fromLang == TextRecognizerLanguage.ENGLISH) {
                normalizeAllCapsEnglishForMt(flattened)
            } else {
                flattened
            }
        }

        val useOnline = !strictOffline && onlineConsentGranted && isOnlineFn()
        val mlKitSupported = toLang in TextTranslatorLanguage.mlkitSupportedLanguages()

        if (!useOnline) {
            check(mlKitSupported) {
                if (strictOffline || !isOnlineFn()) {
                    "Par ${fromLang.code}->${toLang.code} não suportado offline pelo ML Kit; conecte-se com consentimento online ou escolha idioma compatível."
                } else {
                    "Par ${fromLang.code}->${toLang.code} requer download do pacote offline ou consentimento para tradução online gratuita em Configurações -> Tradução."
                }
            }
            // Offline quality boost: normalize ALL-CAPS English text before feeding ML Kit so it stops
            // emitting untranslated echoes or awkward casing in comics/manhwas.
            val offlineInputs = toTranslateBlocks.mapIndexed { idx, (_, _) ->
                val flattened = flattenBalloonLinesForMt(preparedGlossaryInputs[idx], fromLang.isLatinScript)
                if (fromLang == TextRecognizerLanguage.ENGLISH) {
                    MLKitTranslator.expandColloquialEnglishForOfflineMt(flattened)
                } else {
                    flattened
                }
            }
            val offlineClones = toTranslateBlocks.mapIndexed { idx, (seqIdx, block) ->
                seqIdx to block.copy(text = offlineInputs[idx], translation = "")
            }
            TranslationCircuitBreaker.recordActivation("mlkit_offline")
            translateSubsetWithEngine(
                engine = obtainMlKit(strictOffline || !isOnlineFn() || !onlineConsentGranted),
                items = offlineClones,
                blockPageKeys = blockPageKeys,
                pageDimensions = pageDimensions,
                context = scopedContext,
            )
            TranslationCircuitBreaker.recordSuccess("mlkit_offline")
            offlineClones.forEachIndexed { idx, (_, clone) ->
                val rawCand = clone.translation
                if (rawCand.isNotBlank()) {
                    // Strictly respect online consent: NEVER send dialogue externally when !onlineConsentGranted.
                    toTranslateBlocks[idx].second.translation = rawCand
                }
            }
            finalizeAndCache(toTranslateBlocks, normalizedSources, scopedContext, prefStore, engineUsed = "mlkit_offline")
            disambiguateBareLateInContext(sequentialBlocks, normalizedSources, fromLang, toLang)
            return
        }

        // Primary free online cascade guarded by per-provider circuit breaker:
        // 1) google_clients5 (GET native JSON array — zero delimiter drift, natural comic PT-BR)
        // 2) google (GTX POST batch + parallel binary split)
        // 3) google_at (AndroidTranslate independent rate-limit pool)
        val primaryCandidates = Array<String?>(toTranslateBlocks.size) { null }
        var primaryWinnerTag = "google_clients5"
        var primaryError: Throwable? = null
        val primaryClones = toTranslateBlocks.mapIndexed { idx, (seqIdx, block) ->
            seqIdx to block.copy(text = mtSourceTexts[idx], translation = "")
        }

        val onlinePool: List<Pair<String, () -> TextTranslator>> = if (clients5Factory == null && googleFactory !== DEFAULT_GOOGLE_FACTORY) {
            // Preserve custom injected googleFactory priority in tests/embedders that do not override clients5Factory.
            listOf("google" to ::obtainGoogle)
        } else {
            listOf(
                GoogleClients5BatchTranslator.PROVIDER_ID to ::obtainClients5,
                GoogleWebDictTranslator.PROVIDER_ID to ::obtainGoogleWebDict,
                "google" to ::obtainGoogle,
                GoogleAndroidAtTranslator.PROVIDER_ID to ::obtainGoogleAt,
            )
        }
        var primarySucceeded = false
        for ((providerTag, providerFn) in onlinePool) {
            if (!TranslationCircuitBreaker.isAvailable(providerTag)) {
                TranslationCircuitBreaker.recordFallback(providerTag)
                continue
            }
            TranslationCircuitBreaker.recordActivation(providerTag)
            primaryClones.forEach { it.second.translation = "" }
            try {
                translateSubsetWithEngine(providerFn(), primaryClones, blockPageKeys, pageDimensions, scopedContext)
                var producedAny = false
                for (idx in primaryClones.indices) {
                    val cand = primaryClones[idx].second.translation
                    if (cand.isNotBlank()) {
                        primaryCandidates[idx] = cand
                        toTranslateBlocks[idx].second.translation = cand
                        producedAny = true
                    }
                }
                if (producedAny) {
                    TranslationCircuitBreaker.recordSuccess(providerTag)
                    primaryWinnerTag = providerTag
                    primarySucceeded = true
                    primaryError = null
                    break
                } else {
                    TranslationCircuitBreaker.recordFailure(providerTag, "empty_response")
                    TranslationCircuitBreaker.recordFallback(providerTag)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                primaryError = err
                TranslationCircuitBreaker.recordFailure(
                    providerId = providerTag,
                    reason = err.message ?: err::class.simpleName.orEmpty(),
                    openImmediately = TranslationCircuitBreaker.isImmediateTripError(err),
                )
                TranslationCircuitBreaker.recordFallback(providerTag)
                logcat(LogPriority.WARN) {
                    "[MegaTranslator] Provider $providerTag failed (${err::class.simpleName}); cascading to next free engine"
                }
            }
        }
        if (!primarySucceeded && primaryError != null) {
            logcat(LogPriority.WARN) {
                "[MegaTranslator] All primary Google pools unavailable; escalating to MyMemory + ML Kit offline"
            }
        }

        // Determine which blocks need secondary verification / escalation
        val currentTranslations = toTranslateBlocks.mapIndexed { i, (_, b) -> primaryCandidates[i] ?: b.translation }
        val duplicateSuspicious = findSuspiciousDuplicateTranslationIndices(
            sourceTexts = toTranslateBlocks.map { (_, b) -> b.text },
            translations = currentTranslations,
        )

        val escalatedIndices = if (primaryError != null) {
            toTranslateBlocks.indices.toList()
        } else {
            toTranslateBlocks.indices.filter { idx ->
                idx in duplicateSuspicious ||
                    MegaTranslatorConsensus.shouldEscalateForVerification(
                        sourceText = preparedGlossaryInputs[idx],
                        candidate = currentTranslations[idx],
                        fromLang = fromLang,
                        toLang = toLang,
                    )
            }
        }

        val secondaryCandidates = HashMap<Int, String>(escalatedIndices.size)
        val offlineCandidates = HashMap<Int, String>(escalatedIndices.size)

        if (escalatedIndices.isNotEmpty()) {
            val myMemSub = escalatedIndices.map { idx ->
                val (seqIdx, block) = toTranslateBlocks[idx]
                val clone = TranslationBlock(
                    text = mtSourceTexts[idx],
                    x = block.x,
                    y = block.y,
                    width = block.width,
                    height = block.height,
                    symWidth = block.symWidth,
                    symHeight = block.symHeight,
                    angle = block.angle,
                )
                Triple(idx, seqIdx, clone)
            }
            val myMemory = obtainMyMemory()
            val mlItems = if (mlKitSupported) {
                escalatedIndices.map { idx ->
                    val (seqIdx, block) = toTranslateBlocks[idx]
                    val clone = TranslationBlock(
                        text = mtSourceTexts[idx],
                        x = block.x,
                        y = block.y,
                        width = block.width,
                        height = block.height,
                        symWidth = block.symWidth,
                        symHeight = block.symHeight,
                        angle = block.angle,
                    )
                    Triple(idx, seqIdx, clone)
                }
            } else {
                emptyList()
            }
            coroutineScope {
                val memJob = async {
                    runCatching {
                        withTimeoutOrNull(MYMEMORY_ESCALATION_TIMEOUT_MS) {
                            translateSubsetWithEngine(
                                engine = myMemory,
                                items = myMemSub.map { (_, seqIdx, clone) -> seqIdx to clone },
                                blockPageKeys = blockPageKeys,
                                pageDimensions = pageDimensions,
                                context = scopedContext,
                            )
                        }
                    }
                        .onSuccess { res ->
                            if (res != null) {
                                myMemSub.forEach { (origIdx, _, clone) ->
                                    if (clone.translation.isNotBlank()) secondaryCandidates[origIdx] = clone.translation
                                }
                            }
                        }
                        .onFailure { if (it is CancellationException) throw it }
                }
                val mlJob = if (mlKitSupported && mlItems.isNotEmpty()) {
                    async {
                        // Never trigger a synchronous 30-60 MB ML Kit download mid-page during online escalation.
                        // Only run local ML Kit verification when both language models are already on-device.
                        val mlReady = when {
                            mlKitDownloadedCheck != null -> mlKitDownloadedCheck.invoke(fromLang, toLang)
                            mlKitFactory !== DEFAULT_MLKIT_FACTORY -> true
                            else -> MLKitTranslator.areLanguageModelsDownloaded(fromLang, toLang)
                        }
                        if (!mlReady) return@async
                        val mlKit = obtainMlKit(true)
                        runCatching {
                            translateSubsetWithEngine(
                                engine = mlKit,
                                items = mlItems.map { (_, seqIdx, clone) -> seqIdx to clone },
                                blockPageKeys = blockPageKeys,
                                pageDimensions = pageDimensions,
                                context = scopedContext,
                            )
                        }
                            .onSuccess {
                                mlItems.forEach { (origIdx, _, clone) ->
                                    if (clone.translation.isNotBlank()) offlineCandidates[origIdx] = clone.translation
                                }
                            }
                            .onFailure { if (it is CancellationException) throw it }
                    }
                } else {
                    null
                }
                memJob.await()
                mlJob?.await()
            }
        }

        var anyProduced = false
        var rescuedCount = 0
        for (idx in toTranslateBlocks.indices) {
            val (_, block) = toTranslateBlocks[idx]
            val pool = buildList {
                primaryCandidates[idx]?.takeIf { it.isNotBlank() }?.let {
                    add(MegaTranslatorConsensus.EngineCandidate(primaryWinnerTag, it))
                }
                secondaryCandidates[idx]?.takeIf { it.isNotBlank() }?.let {
                    add(MegaTranslatorConsensus.EngineCandidate("mymemory", it))
                }
                offlineCandidates[idx]?.takeIf { it.isNotBlank() }?.let {
                    add(MegaTranslatorConsensus.EngineCandidate("mlkit", it))
                }
            }
            if (pool.isNotEmpty()) {
                val selected = MegaTranslatorConsensus.selectBestCandidate(
                    sourceText = preparedGlossaryInputs[idx],
                    candidates = pool,
                    fromLang = fromLang,
                    toLang = toLang,
                )
                if (selected.text.isNotBlank()) {
                    if (selected.winnerEngine != primaryWinnerTag) rescuedCount++
                    block.translation = selected.text
                    anyProduced = true
                }
            }
        }

        if (!anyProduced && primaryError != null) {
            throw primaryError
        }

        finalizeAndCache(toTranslateBlocks, normalizedSources, scopedContext, prefStore, engineUsed = "mega_ensemble")
        disambiguateBareLateInContext(sequentialBlocks, normalizedSources, fromLang, toLang)
        logcat(LogPriority.DEBUG) {
            "[MegaTranslator] translated=${toTranslateBlocks.size} escalated=${escalatedIndices.size} rescued=$rescuedCount"
        }
    }

    private suspend fun translateSubsetWithEngine(
        engine: TextTranslator,
        items: List<Pair<Int, TranslationBlock>>,
        blockPageKeys: List<String>,
        pageDimensions: Map<String, Pair<Float, Float>>,
        context: ComicTranslationContext,
    ) {
        if (items.isEmpty()) return
        val grouped = LinkedHashMap<String, MutableList<TranslationBlock>>()
        items.forEach { (seqIdx, block) ->
            val key = blockPageKeys.getOrNull(seqIdx) ?: "page_0"
            grouped.getOrPut(key) { mutableListOf() }.add(block)
        }
        val tempPages = LinkedHashMap<String, PageTranslation>(grouped.size)
        grouped.forEach { (key, blocks) ->
            val (w, h) = pageDimensions[key] ?: (1000f to 1000f)
            tempPages[key] = PageTranslation(blocks = blocks, imgWidth = w, imgHeight = h)
        }
        engine.translate(tempPages, context)
    }

    private fun finalizeAndCache(
        items: List<Pair<Int, TranslationBlock>>,
        normalizedSources: List<String>,
        context: ComicTranslationContext,
        prefStore: PreferenceStore?,
        engineUsed: String,
    ) {
        items.forEach { (seqIdx, block) ->
            val raw = block.translation
            if (raw.isBlank()) return@forEach
            val postEdited = postEditMachineTranslation(
                sourceText = normalizedSources[seqIdx],
                translatedText = raw,
                targetLanguage = toLang,
            )
            val finalText = TranslationGlossary.apply(
                sourceText = block.text,
                translatedText = postEdited,
                context = context,
                preferenceStore = prefStore,
            )
            block.translation = finalText
            if (TranslationQualityGuard.shouldRetry(normalizedSources[seqIdx], finalText, fromLang, toLang)) {
                return@forEach
            }
            if (prefStore != null) {
                TranslationCache.put(
                    context = context,
                    fromLang = fromLang,
                    toLang = toLang,
                    source = "${normalizedSources[seqIdx]}",
                    target = finalText,
                    preferenceStore = prefStore,
                    engineTier = "mega",
                )
            } else {
                TranslationCache.put(
                    context = context,
                    fromLang = fromLang,
                    toLang = toLang,
                    source = normalizedSources[seqIdx],
                    target = finalText,
                    engineTier = "mega",
                )
            }
        }
        if (prefStore != null) {
            TranslationCache.flush(prefStore)
        } else {
            TranslationCache.flush()
        }
        logcat(LogPriority.VERBOSE) { "[MegaTranslator] finalized ${items.size} items via $engineUsed" }
    }

    override fun close() {
        synchronized(engineLock) {
            listOfNotNull(cachedClients5, cachedGoogle, cachedGoogleAt, cachedMyMemory, cachedMlKitOnline, cachedMlKitOffline).forEach {
                runCatching { it.close() }
            }
            cachedClients5 = null
            cachedGoogleWebDict = null
            cachedGoogle = null
            cachedGoogleAt = null
            cachedMyMemory = null
            cachedMlKitOnline = null
            cachedMlKitOffline = null
        }
    }

    internal companion object {
        private const val MYMEMORY_ESCALATION_TIMEOUT_MS = 3_000L
        private val DEFAULT_CLIENTS5_FACTORY: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = { from, to ->
            GoogleClients5BatchTranslator(from, to)
        }
        private val DEFAULT_GOOGLE_WEB_DICT_FACTORY: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = { from, to ->
            GoogleWebDictTranslator(from, to)
        }
        private val DEFAULT_MLKIT_FACTORY: (TextRecognizerLanguage, TextTranslatorLanguage, Boolean) -> TextTranslator = { from, to, strict ->
            MLKitTranslator(from, to, strictOffline = strict, useCache = false)
        }
        private val DEFAULT_GOOGLE_FACTORY: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = { from, to ->
            GoogleTranslator(from, to, useCache = false)
        }
        private val DEFAULT_GOOGLE_AT_FACTORY: (TextRecognizerLanguage, TextTranslatorLanguage) -> TextTranslator = { from, to ->
            GoogleAndroidAtTranslator(from, to)
        }
        private val acronymRegex = Regex(
            """\b(?:HP|MP|XP|RPG|NPC|OK|ID|VIP|AI|DNA|CEO|USA|UK|TV|KO|MVP|SS|SSS|NOXTERM\d{4}ZXQ)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val pronounIRegex = Regex("""(?<!\p{L})i(?=(?:'(?:m|ve|ll|d))?(?!\p{L}))""")
        private val arrivalLateEnRegex = Regex(
            """^\s*(?:(?:you(?:'re| are)|i(?:'m| am)|we(?:'re| are)|they(?:'re| are)|he(?:'s| is)|she(?:'s| is)|so|a little|pretty)\s+)?late[.!?…]*\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val timeOfDayLateHintRegex = Regex(
            """\b(?:night|midnight|evening|afternoon|morning|too\s+late|getting\s+late|a\.m\.|p\.m\.|noite|madrugada|tarde\s+demais)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val bareTardeRegex = Regex("""(?<!\p{L})(tarde)(?!\p{L})""", RegexOption.IGNORE_CASE)

        internal fun disambiguateBareLateInContext(
            blocks: List<TranslationBlock>,
            normalizedSources: List<String>,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
        ) {
            if (fromLang != TextRecognizerLanguage.ENGLISH || toLang != TextTranslatorLanguage.PORTUGUESE) return
            for (i in blocks.indices) {
                val src = normalizedSources.getOrElse(i) { blocks[i].text }.trim()
                if (!arrivalLateEnRegex.matches(src)) continue
                val block = blocks[i]
                val tr = block.translation.trim()
                if (tr.isBlank() || !bareTardeRegex.containsMatchIn(tr)) continue
                if (Regex("""\b(?:à\s+tarde|de\s+tarde|tarde\s+demais|mais\s+tarde)\b""", RegexOption.IGNORE_CASE).containsMatchIn(tr)) {
                    continue
                }
                val startN = (i - 2).coerceAtLeast(0)
                val endN = (i + 2).coerceAtMost(blocks.lastIndex)
                val hasTimeOfDayHint = (startN..endN).any { n ->
                    timeOfDayLateHintRegex.containsMatchIn(normalizedSources.getOrElse(n) { blocks[n].text })
                }
                if (hasTimeOfDayHint) continue
                block.translation = bareTardeRegex.replace(tr) { match ->
                    val token = match.value
                    when {
                        token.all { !it.isLetter() || it.isUpperCase() } -> "ATRASADO"
                        token.firstOrNull()?.isUpperCase() == true -> "Atrasado"
                        else -> "atrasado"
                    }
                }
            }
        }

        internal fun normalizeAllCapsEnglishForMt(text: String): String {
            val letters = text.count(Char::isLetter)
            if (letters < 3) return text
            val upperLetters = text.count { it.isLetter() && it.isUpperCase() }
            if (upperLetters.toFloat() / letters.toFloat() < 0.80f) return text

            val lower = StringBuilder(text.length)
            var capNext = true
            for (ch in text) {
                if (ch.isLetter()) {
                    lower.append(if (capNext) ch.uppercaseChar() else ch.lowercaseChar())
                    capNext = false
                } else {
                    lower.append(ch)
                    if (ch == '.' || ch == '!' || ch == '?' || ch == '…') {
                        capNext = true
                    }
                }
            }
            var result = pronounIRegex.replace(lower.toString(), "I")
            result = acronymRegex.replace(result) { it.value.uppercase(Locale.ROOT) }
            return result
        }
    }
}
