package eu.kanade.tachiyomi.extension.novel.translation

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.appcompat.app.AppCompatDelegate
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import eu.kanade.translation.memory.PreparedGlossaryText
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.memory.TranslationMemory
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.googleTranslateCode
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import eu.kanade.translation.translator.TranslationNetworkHelper
import eu.kanade.translation.translator.executeGeminiStreamWithFallback
import eu.kanade.translation.translator.postEditNovelTranslation
import eu.kanade.translation.translator.toGeminiHttpResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

data class NovelHttpProviderConfig(
    val endpoint: String = "",
    val apiKey: String = "",
    val model: String = "",
    val region: String = "global",
    val temperature: Float = 0.25f,
    val maxTokens: Int = 4096,
)

/**
 * Unified Novel translation orchestrator backed by the Tadami fragment planner, retry policy,
 * cooldown gate, HTML-preserving Jsoup text-node extraction, and project glossary consistency.
 */
object NovelTranslator {

    private const val MAX_MEMORY_CACHE_ENTRIES = 64
    private const val MAX_INTERACTIVE_RETRY_WAIT_MS = 12_000L
    private const val GEMINI_NOVEL_CONCURRENT_CHUNKS = 3
    private val geminiSlots = kotlinx.coroutines.sync.Semaphore(GEMINI_NOVEL_CONCURRENT_CHUNKS)
    private const val ANTHROPIC_API_VERSION = "2023-06-01"

    private val defaultClient: OkHttpClient by lazy { TranslationNetworkHelper.sharedClient }
    private val requestGate = NovelTranslationRequestGate()
    private val translationCache = NovelMemoryCache()

    fun clearMemoryCache() {
        translationCache.clear()
    }
    private val translationPreferences: TranslationPreferences by lazy {
        Injekt.get<TranslationPreferences>().also { runCatching { it.ensureNovelPreferencesMigrated() } }
    }
    private val context: Application by lazy { Injekt.get() }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightTranslations = ConcurrentHashMap<String, Deferred<String>>()
    private val inFlightListeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(Int) -> Unit>>()
    // Permanent offline chapter storage in filesDir (OS cacheDir cleanup never evicts translated chapters)
    private val persistentDir by lazy { File(context.filesDir, "novel_translations").apply { mkdirs() } }
    private val legacyCacheDir by lazy { File(context.cacheDir, "novel_translations") }
    private val checkpointDir by lazy { File(context.filesDir, "nox_novel_checkpoints").apply { mkdirs() } }
    private val checkpointJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    val batchQueue: NovelTranslationBatchQueue by lazy {
        NovelTranslationBatchQueue(File(context.filesDir, "novel_translation_queue_v1.json"))
    }

    @Serializable
    private data class NovelChunkCheckpoint(
        val contentSignature: Int,
        val fragments: List<NovelTranslationFragment>,
        val savedAtMs: Long = System.currentTimeMillis(),
    )

    private fun currentEngine(): TextTranslators {
        val engineIndex = runCatching { translationPreferences.novelTranslationEngine().get() }
            .getOrDefault(TextTranslators.GOOGLE.ordinal)
        return TextTranslators.entries.getOrNull(engineIndex) ?: TextTranslators.GOOGLE
    }

    fun resolveTargetLanguageCode(
        defaultLang: String = "pt",
        targetContext: Context? = null,
        forceAuto: Boolean = false,
    ): String {
        val prefVal = if (forceAuto) {
            TranslationPreferences.AUTO_TARGET_LANGUAGE
        } else {
            runCatching { translationPreferences.novelTranslateToLanguage().get() }.getOrNull().orEmpty()
        }
        val activeLocale = resolveActiveAppLocale(targetContext)
        return resolveTargetLanguageCodeFromConfig(prefVal, activeLocale, defaultLang)
    }

    internal fun resolveTargetLanguageCodeFromConfig(
        prefValue: String,
        activeLocale: Locale,
        fallbackCode: String = "pt",
    ): String {
        val effectivePref = if (
            prefValue.isBlank() ||
            prefValue.equals(TranslationPreferences.AUTO_TARGET_LANGUAGE, ignoreCase = true)
        ) {
            TranslationPreferences.resolveTargetLanguageFromLocale(activeLocale)
        } else {
            prefValue.trim()
        }
        val langEnum = TextTranslatorLanguage.fromCode(effectivePref)
        return langEnum?.googleTranslateCode() ?: fallbackCode
    }

    private fun resolveActiveAppLocale(targetContext: Context?): Locale {
        val appLocales = runCatching { AppCompatDelegate.getApplicationLocales() }.getOrNull()
        if (appLocales != null && !appLocales.isEmpty) {
            appLocales[0]?.let { return it }
        }
        val ctxLocale = (targetContext ?: runCatching { context }.getOrNull())
            ?.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)
        return ctxLocale ?: Locale.getDefault()
    }

    internal fun shouldSkipTranslationForSameLanguage(
        chapterId: Long,
        rawText: String,
        sourceLangHint: String? = null,
        targetContext: Context? = null,
        targetLangOverride: String = "",
    ): Boolean {
        val prefSource = resolveSourceLanguageCode("auto")
        val targetCode = targetLangOverride.ifBlank { resolveTargetLanguageCode("pt", targetContext) }
        val detectedSource = if (prefSource == "auto") {
            NovelLanguageDetector.detectChapterLanguage(chapterId, rawText, sourceLangHint)
        } else {
            prefSource
        }
        return NovelLanguageDetector.isSameLanguage(detectedSource, targetCode)
    }

    private fun isDeviceOnline(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    fun resolveSourceLanguageCode(defaultLang: String = "auto"): String {
        val prefVal = runCatching {
            translationPreferences.novelTranslateFromLanguage().get().ifBlank {
                translationPreferences.translateFromLanguage().get()
            }
        }.getOrNull()
        if (prefVal.isNullOrBlank()) return defaultLang
        val clean = prefVal.trim().lowercase()
        if (clean == "auto") return "auto"
        return when (prefVal.trim().uppercase()) {
            "ENGLISH" -> "en"
            "JAPANESE" -> "ja"
            "KOREAN" -> "ko"
            "CHINESE" -> "zh"
            "PORTUGUESE" -> "pt"
            "SPANISH" -> "es"
            "FRENCH" -> "fr"
            "GERMAN" -> "de"
            "ITALIAN" -> "it"
            "RUSSIAN" -> "ru"
            else -> clean.substringBefore('-')
        }
    }

    private fun isStrictOffline(): Boolean = runCatching {
        translationPreferences.novelTranslationStrictOfflineMode().get() ||
            translationPreferences.translationStrictOfflineMode().get()
    }.getOrDefault(false)

    private fun buildCacheKey(
        chapterId: Long,
        targetLang: String = "",
        engine: TextTranslators = currentEngine(),
        seriesTitle: String = "",
    ): String {
        val resolvedTargetLang = targetLang.ifBlank { resolveTargetLanguageCode("pt") }
        val glossaryHash = runCatching {
            if (seriesTitle.isBlank()) {
                0
            } else {
                val ctx = ComicTranslationContext(mangaTitle = seriesTitle, chapterName = "")
                TranslationMemory.entries(ctx).hashCode()
            }
        }.getOrDefault(0)
        val safeLang = resolvedTargetLang.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "${chapterId}_${safeLang}_${engine.name}_g$glossaryHash"
    }

    fun getCached(
        chapterId: Long,
        targetLang: String = "",
        seriesTitle: String = "",
        originalText: String? = null,
    ): String? {
        val resolvedTargetLang = targetLang.ifBlank { resolveTargetLanguageCode("pt") }
        val safeLang = resolvedTargetLang.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val scopedKey = buildCacheKey(chapterId, targetLang = resolvedTargetLang, seriesTitle = seriesTitle)
        translationCache[scopedKey]?.let { cached ->
            if (isInvalidCachedContent(cached, originalText)) {
                translationCache.remove(scopedKey)
            } else {
                return cached
            }
        }
        val scopedFile = File(persistentDir, "$scopedKey.txt")
        if (scopedFile.isFile) {
            val text = scopedFile.readText()
            if (isInvalidCachedContent(text, originalText)) {
                scopedFile.delete()
                return null
            }
            translationCache[scopedKey] = text
            return text
        }
        // Check previously persisted translation for the same chapter + target language + engine even if auto-glossary expanded later
        val enginePrefix = "${chapterId}_${safeLang}_${currentEngine().name}_"
        val matchingPersistent = persistentDir.listFiles()
            ?.firstOrNull { it.isFile && it.name.startsWith(enginePrefix) && it.extension == "txt" }
            ?: legacyCacheDir.takeIf { it.isDirectory }?.let { dir ->
                File(dir, "$scopedKey.txt").takeIf { it.isFile }
                    ?: dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith(enginePrefix) && it.extension == "txt" }
                    ?: File(dir, "$chapterId.txt").takeIf { it.isFile }
            }
        if (matchingPersistent != null && matchingPersistent.isFile) {
            val text = matchingPersistent.readText()
            if (isInvalidCachedContent(text, originalText)) {
                matchingPersistent.delete()
                return null
            }
            // Promote legacy cacheDir entry cleanly to permanent filesDir
            if (matchingPersistent.parentFile != persistentDir) {
                runCatching { writeTextAtomic(scopedFile, text) }
            }
            translationCache[scopedKey] = text
            return text
        }
        val legacyFlat = File(persistentDir, "$chapterId.txt")
        if (legacyFlat.isFile) {
            val text = legacyFlat.readText()
            if (isInvalidCachedContent(text, originalText)) {
                legacyFlat.delete()
                return null
            }
            translationCache[scopedKey] = text
            return text
        }
        return null
    }

    private fun writeTextAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun isInvalidCachedContent(cached: String, originalText: String?): Boolean {
        if (cached.isBlank()) return true
        if (cached.contains("<script", ignoreCase = true) || cached.contains("<style", ignoreCase = true)) {
            return true
        }
        if (!originalText.isNullOrBlank()) {
            if (originalText.length > 40 && cached.trim() == originalText.trim()) {
                return true
            }
            val origLines = originalText.lineSequence().count { it.isNotBlank() }
            val cachedLines = cached.lineSequence().count { it.isNotBlank() }
            if (origLines >= 10 && cachedLines <= 4 && cached.length > 1500) {
                return true
            }
        }
        return false
    }

    fun clearCached(chapterId: Long) {
        val prefix = "${chapterId}_"
        translationCache.clearChapter(chapterId)
        listOf(persistentDir, legacyCacheDir).forEach { dir ->
            runCatching {
                File(dir, "$chapterId.txt").takeIf { it.exists() }?.delete()
                dir.listFiles()?.forEach { f ->
                    if (f.name.startsWith(prefix) && f.extension == "txt") {
                        f.delete()
                    }
                }
            }
        }
    }

    suspend fun translate(
        chapterId: Long,
        text: String,
        sourceLang: String = "",
        targetLang: String = "",
        seriesTitle: String = "",
        sourceLangHint: String? = null,
        targetContext: Context? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): String {
        if (text.isBlank()) return text

        val rawSourcePref = sourceLang.ifBlank { resolveSourceLanguageCode("auto") }
        val resolvedTargetLang = targetLang.ifBlank { resolveTargetLanguageCode("pt", targetContext) }
        val resolvedSourceLang = if (rawSourcePref == "auto") {
            NovelLanguageDetector.detectChapterLanguage(chapterId, text, sourceLangHint)
        } else {
            rawSourcePref
        }
        if (NovelLanguageDetector.isSameLanguage(resolvedSourceLang, resolvedTargetLang)) {
            onProgress?.invoke(100)
            return text
        }

        val selectedEngine = currentEngine()
        val strictOffline = isStrictOffline()
        val consentGranted = runCatching { translationPreferences.onlineTranslationConsentGranted().get() }
            .getOrDefault(false)
        val onlineNow = !strictOffline && isDeviceOnline()
        val effectiveEngine = when {
            strictOffline -> TextTranslators.MLKIT
            !selectedEngine.isLocalOffline && !consentGranted -> TextTranslators.MLKIT
            !selectedEngine.isLocalOffline && !onlineNow -> TextTranslators.MLKIT
            else -> selectedEngine
        }

        val cacheKey = buildCacheKey(chapterId, resolvedTargetLang, effectiveEngine, seriesTitle)

        getCached(
            chapterId = chapterId,
            targetLang = resolvedTargetLang,
            seriesTitle = seriesTitle,
            originalText = text,
        )?.let {
            onProgress?.invoke(100)
            return it
        }

        if (onProgress != null) {
            inFlightListeners.computeIfAbsent(cacheKey) { CopyOnWriteArrayList() }.add(onProgress)
        }

        val deferred = inFlightTranslations.computeIfAbsent(cacheKey) {
            appScope.async {
                try {
                    val useGlossary = runCatching { translationPreferences.novelTranslationAutoGlossary().get() }.getOrDefault(true)
                    val glossaryContext = if (useGlossary && seriesTitle.isNotBlank()) {
                        ComicTranslationContext(
                            mangaTitle = seriesTitle,
                            chapterName = "",
                            sourceLanguage = resolvedSourceLang,
                            targetLanguage = resolvedTargetLang,
                        )
                    } else {
                        null
                    }
                    val preserveHtml = runCatching { translationPreferences.novelTranslationPreserveHtml().get() }.getOrDefault(true)
                    val catalogInfo = NovelTranslatorEngineCatalog.findByEngine(effectiveEngine)
                    val configuredConcurrency = runCatching { translationPreferences.novelTranslationConcurrency().get() }
                        .getOrDefault(catalogInfo?.recommendedConcurrency ?: 2)
                        .coerceIn(1, 6)
                    val concurrency = if (effectiveEngine == TextTranslators.GOOGLE) 1 else configuredConcurrency
                    val maxFragmentChars = catalogInfo?.maxFragmentChars ?: 2_400

                    val outcome = executeDocumentTranslation(
                        rawText = text,
                        sourceLang = resolvedSourceLang,
                        targetLang = resolvedTargetLang,
                        engine = effectiveEngine,
                        preserveHtml = preserveHtml,
                        maxFragmentChars = maxFragmentChars,
                        concurrency = concurrency,
                        glossaryContext = glossaryContext,
                        checkpointFile = File(checkpointDir, "novel_ckpt_$cacheKey.json"),
                        onProgress = { pct ->
                            inFlightListeners[cacheKey]?.forEach { listener -> runCatching { listener(pct) } }
                        },
                        segmentTranslator = { chunk ->
                            translateChunkWithFallback(
                                text = chunk,
                                sl = resolvedSourceLang,
                                tl = resolvedTargetLang,
                                engine = effectiveEngine,
                                strictOffline = strictOffline,
                                previousContext = null,
                            )
                        },
                    )

                    val completeResult = ensureCompleteTranslation(outcome.text, outcome.complete)
                    if (completeResult.isNotBlank()) {
                        translationCache[cacheKey] = completeResult
                        runCatching {
                            writeTextAtomic(File(persistentDir, "$cacheKey.txt"), completeResult)
                        }.onFailure { e ->
                            logcat(throwable = e) { "Failed to write persistent novel translation" }
                        }
                        inFlightListeners[cacheKey]?.forEach { listener -> runCatching { listener(100) } }
                    }
                    completeResult
                } finally {
                    inFlightTranslations.remove(cacheKey)
                    inFlightListeners.remove(cacheKey)
                }
            }
        }
        return deferred.await()
    }

    internal fun ensureCompleteTranslation(result: String, complete: Boolean): String {
        if (!complete) throw IncompleteNovelTranslationException()
        return result
    }

    internal data class DocumentTranslationOutcome(
        val text: String,
        val complete: Boolean,
        val failure: NovelTranslationFailure? = null,
    )

    /**
     * Reusable Tadami pipeline driver: preserves HTML tags via Jsoup DOM node slicing when HTML is present,
     * protects `[[IMG:...]]` markers verbatim, protects glossary entries, executes retries/concurrency via
     * [NovelTranslationChunkExecutor], and assembles cleanly.
     */
    internal suspend fun executeDocumentTranslation(
        rawText: String,
        sourceLang: String,
        targetLang: String,
        engine: TextTranslators,
        preserveHtml: Boolean = true,
        maxFragmentChars: Int = 2_400,
        concurrency: Int = 2,
        glossaryContext: ComicTranslationContext? = null,
        retryPolicy: NovelTranslationRetryPolicy = NovelTranslationRetryPolicy(maxAttempts = 3, repairAttempts = 2),
        gate: NovelTranslationRequestGate = requestGate,
        clock: () -> Long = System::currentTimeMillis,
        checkpointFile: File? = null,
        onProgress: ((Int) -> Unit)? = null,
        segmentTranslator: suspend (String) -> String,
    ): DocumentTranslationOutcome {
        if (rawText.isBlank()) return DocumentTranslationOutcome(rawText, complete = true)

        val isHtml = preserveHtml && NovelTranslationFragmentPlanner.containsHtmlMarkup(rawText)
        val contextualHtmlPlan = if (isHtml) NovelTranslationFragmentPlanner.extractContextualHtmlPlan(rawText) else null
        val htmlPlan = if (isHtml && contextualHtmlPlan == null) NovelTranslationFragmentPlanner.extractHtmlPlan(rawText) else null
        val sourceSegments: List<String>
        val structuralTokensPerSegment: List<ProtectedStructuralText>

        if (contextualHtmlPlan != null && contextualHtmlPlan.segments.isNotEmpty()) {
            sourceSegments = contextualHtmlPlan.segments
            structuralTokensPerSegment = sourceSegments.map { NovelTranslationFragmentPlanner.protectStructuralTokens(it) }
        } else if (htmlPlan != null && htmlPlan.segments.isNotEmpty()) {
            sourceSegments = htmlPlan.segments
            structuralTokensPerSegment = sourceSegments.map { NovelTranslationFragmentPlanner.protectStructuralTokens(it) }
        } else {
            val rawParagraphs = rawText.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (rawParagraphs.isEmpty()) return DocumentTranslationOutcome(rawText, complete = true)
            sourceSegments = rawParagraphs
            structuralTokensPerSegment = rawParagraphs.map { NovelTranslationFragmentPlanner.protectStructuralTokens(it) }
        }

        if (glossaryContext != null && glossaryContext.mangaTitle.isNotBlank()) {
            val fromEnum = eu.kanade.translation.recognizer.TextRecognizerLanguage.entries.firstOrNull {
                it.code.equals(sourceLang.substringBefore('-'), ignoreCase = true)
            } ?: eu.kanade.translation.recognizer.TextRecognizerLanguage.ENGLISH
            val toEnum = TextTranslatorLanguage.entries.firstOrNull {
                it.code.equals(targetLang, ignoreCase = true) ||
                    it.code.substringBefore('-').equals(targetLang.substringBefore('-'), ignoreCase = true)
            } ?: TextTranslatorLanguage.PORTUGUESE
            runCatching {
                SeriesProperNounProtector.seedChapterProperNouns(
                    context = glossaryContext,
                    fromLang = fromEnum,
                    toLang = toEnum,
                    sourceTexts = sourceSegments,
                )
            }
        }

        val nonStructuralIndices = mutableListOf<Int>()
        val preparedInputs = mutableListOf<String>()
        val glossaryPreparedBySeg = HashMap<Int, PreparedGlossaryText>()

        structuralTokensPerSegment.forEachIndexed { idx, protected ->
            val clean = protected.preparedText.trim()
            if (clean.isEmpty() || clean.matches(Regex("""^(NOXIMG\d+END\s*)+$"""))) {
                // Pure image placeholder paragraph: leave untranslated verbatim
                return@forEachIndexed
            }
            val finalInput = if (glossaryContext != null) {
                val prep = TranslationGlossary.prepare(protected.preparedText, glossaryContext)
                glossaryPreparedBySeg[idx] = prep
                prep.textForTranslation
            } else {
                protected.preparedText
            }
            nonStructuralIndices += idx
            preparedInputs += finalInput
        }

        if (preparedInputs.isEmpty()) {
            return DocumentTranslationOutcome(rawText, complete = true)
        }

        val planned = NovelTranslationFragmentPlanner.plan(preparedInputs, maxFragmentChars = maxFragmentChars)
        val effectiveConcurrency = if (engine == TextTranslators.GOOGLE) 1 else concurrency
        val gateKey = "novel:${engine.name}"
        gate.configure(gateKey, effectiveConcurrency)
        val executor = NovelTranslationChunkExecutor(retryPolicy = retryPolicy, clock = clock)

        val contentSignature = planned.joinToString("\u0000") { it.sourceText }.hashCode()
        var currentFragments = planned
        if (checkpointFile != null && checkpointFile.isFile) {
            runCatching {
                val ckpt = checkpointJson.decodeFromString<NovelChunkCheckpoint>(checkpointFile.readText())
                if (ckpt.contentSignature == contentSignature && ckpt.fragments.size == planned.size) {
                    val byId = ckpt.fragments.associateBy { it.id }
                    currentFragments = planned.map { frag ->
                        val saved = byId[frag.id]
                        if (saved != null && saved.sourceText == frag.sourceText && saved.isComplete) {
                            frag.copy(translatedText = saved.translatedText, attempts = saved.attempts)
                        } else {
                            frag
                        }
                    }
                }
            }
        }
        val mergedFragments = currentFragments.associateBy { it.id }.toMutableMap()
        val checkpointBatchCounter = AtomicInteger(0)
        var passCount = 0
        var lastResult: NovelTranslationPassResult? = null
        var complete = false

        val batchGroupSize = if (maxFragmentChars >= 120 && preparedInputs.size >= 2) 4 else 1
        val batchCharLimit = if (batchGroupSize > 1) minOf(maxFragmentChars, 1_800) else maxFragmentChars
        try {
            while (passCount < 3) {
                passCount++
                val result = executor.execute(
                    fragments = currentFragments,
                    maxBatchSize = batchGroupSize,
                    maxRequestChars = batchCharLimit,
                    concurrency = effectiveConcurrency,
                    beforeRequest = { gate.cooldownRemainingMs(gateKey) == 0L },
                    request = { items ->
                        if (items.isEmpty()) return@execute emptyList()
                        if (items.size == 1 || items.any { it.contains('\n') }) {
                            val translatedList = items.map { single ->
                                gate.execute(gateKey) {
                                    try {
                                        segmentTranslator(single)
                                    } catch (e: NovelTranslationAttemptException) {
                                        if (e.failure.kind == NovelTranslationFailureKind.RATE_LIMIT ||
                                            e.failure.kind == NovelTranslationFailureKind.TRANSIENT
                                        ) {
                                            e.failure.retryAfterAt?.let { due -> gate.defer(gateKey, due) }
                                        }
                                        throw e
                                    }
                                }
                            }
                            return@execute translatedList
                        }
                        val joined = NovelTranslationFragmentPlanner.formatContextualBatch(items)
                        val batchOut = gate.execute(gateKey) {
                            try {
                                segmentTranslator(joined)
                            } catch (e: NovelTranslationAttemptException) {
                                if (e.failure.kind == NovelTranslationFailureKind.RATE_LIMIT ||
                                    e.failure.kind == NovelTranslationFailureKind.TRANSIENT
                                ) {
                                    e.failure.retryAfterAt?.let { due -> gate.defer(gateKey, due) }
                                }
                                throw e
                            }
                        }
                        val parsed = NovelTranslationFragmentPlanner.parseContextualBatch(batchOut, items.size)
                        if (parsed != null && parsed.none { it.isBlank() }) {
                            parsed
                        } else {
                            // Provider dropped/altered paragraph divider anchor — translate each paragraph individually so zero paragraphs are ever lost
                            items.map { single ->
                                gate.execute(gateKey) {
                                    try {
                                        segmentTranslator(single)
                                    } catch (e: NovelTranslationAttemptException) {
                                        if (e.failure.kind == NovelTranslationFailureKind.RATE_LIMIT ||
                                            e.failure.kind == NovelTranslationFailureKind.TRANSIENT
                                        ) {
                                            e.failure.retryAfterAt?.let { due -> gate.defer(gateKey, due) }
                                        }
                                        throw e
                                    }
                                }
                            }
                        }
                    },
                    checkpoint = { updatedFrags ->
                        updatedFrags.forEach { mergedFragments[it.id] = it }
                        val snapshot = mergedFragments.values.sortedBy { it.id }
                        val pct = NovelTranslationFragmentPlanner.progress(snapshot)
                        onProgress?.invoke(pct)
                        if (checkpointFile != null &&
                            snapshot.any { it.isComplete } &&
                            checkpointBatchCounter.incrementAndGet() % 2 == 0
                        ) {
                            saveNovelChunkCheckpoint(checkpointFile, contentSignature, snapshot)
                        }
                    },
                )
                lastResult = result
                currentFragments = result.fragments
                result.fragments.forEach { mergedFragments[it.id] = it }
                onProgress?.invoke(NovelTranslationFragmentPlanner.progress(currentFragments))

                if (result.state == NovelTranslationPassState.COMPLETE || result.state == NovelTranslationPassState.FAILED) {
                    break
                }
                val waitUntil = result.nextAttemptAt ?: break
                val waitMs = (waitUntil - clock()).coerceIn(0L, MAX_INTERACTIVE_RETRY_WAIT_MS)
                if (waitMs <= 0L) {
                    delay(150L)
                } else {
                    delay(waitMs)
                }
            }

            val assembledPrepared = NovelTranslationFragmentPlanner.assemble(currentFragments)
            complete = lastResult?.state == NovelTranslationPassState.COMPLETE &&
                assembledPrepared.size == nonStructuralIndices.size

            val finalSegmentByOriginalIdx = HashMap<Int, String>(sourceSegments.size)
            nonStructuralIndices.forEachIndexed { prepIdx, origIdx ->
                val rawOut = assembledPrepared[prepIdx]
                if (!rawOut.isNullOrBlank()) {
                    val glossaryRestored = glossaryPreparedBySeg[origIdx]?.let { prep ->
                        glossaryContext?.let { TranslationGlossary.resolve(prep, rawOut, it) }
                    } ?: rawOut
                    val tokenRestored = NovelTranslationFragmentPlanner.restoreStructuralTokens(
                        glossaryRestored,
                        structuralTokensPerSegment[origIdx].tokens,
                    )
                    finalSegmentByOriginalIdx[origIdx] = postEditNovelTranslation(
                        sourceText = sourceSegments[origIdx],
                        translatedText = tokenRestored,
                        targetLanguageCode = targetLang,
                    )
                } else {
                    finalSegmentByOriginalIdx[origIdx] = sourceSegments[origIdx]
                }
            }
            sourceSegments.indices.forEach { idx ->
                if (!finalSegmentByOriginalIdx.containsKey(idx)) {
                    finalSegmentByOriginalIdx[idx] = sourceSegments[idx]
                }
            }

            val rendered = when {
                contextualHtmlPlan != null && contextualHtmlPlan.segments.isNotEmpty() ->
                    contextualHtmlPlan.render(finalSegmentByOriginalIdx)
                htmlPlan != null && htmlPlan.segments.isNotEmpty() ->
                    htmlPlan.render(finalSegmentByOriginalIdx)
                else ->
                    sourceSegments.indices.joinToString("\n\n") { idx -> finalSegmentByOriginalIdx[idx] ?: sourceSegments[idx] }
            }
            return DocumentTranslationOutcome(
                text = rendered,
                complete = complete,
                failure = lastResult?.failure,
            )
        } finally {
            if (checkpointFile != null) {
                if (complete) {
                    runCatching { checkpointFile.delete() }
                } else {
                    val snapshot = mergedFragments.values.sortedBy { it.id }
                    if (snapshot.any { it.isComplete }) {
                        saveNovelChunkCheckpoint(checkpointFile, contentSignature, snapshot)
                    }
                }
            }
        }
    }

    private fun saveNovelChunkCheckpoint(
        checkpointFile: File,
        contentSignature: Int,
        fragments: List<NovelTranslationFragment>,
    ) {
        runCatching {
            checkpointFile.parentFile?.mkdirs()
            val tmp = File(checkpointFile.parentFile, "${checkpointFile.name}.tmp")
            tmp.writeText(
                checkpointJson.encodeToString(
                    NovelChunkCheckpoint(contentSignature, fragments),
                ),
            )
            if (checkpointFile.exists()) checkpointFile.delete()
            if (!tmp.renameTo(checkpointFile)) {
                tmp.copyTo(checkpointFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private suspend fun translateChunkWithFallback(
        text: String,
        sl: String,
        tl: String,
        engine: TextTranslators,
        strictOffline: Boolean,
        previousContext: String?,
    ): String {
        if (strictOffline && engine != TextTranslators.MLKIT && engine != TextTranslators.MEGA) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(
                    kind = NovelTranslationFailureKind.OFFLINE_BLOCKED,
                    message = "Strict offline mode blocks online engine ${engine.name}",
                    attempted = false,
                ),
            )
        }
        if (engine == TextTranslators.MLKIT || (engine == TextTranslators.MEGA && strictOffline)) {
            val onlyWifi = runCatching { translationPreferences.autoTranslateOnlyWifi().get() }.getOrDefault(false)
            return translateWithMlKit(
                text = text,
                sl = sl,
                tl = tl,
                allowModelDownload = !strictOffline,
                requireWifiForDownload = onlyWifi,
            )
                ?: throw NovelTranslationAttemptException(
                    NovelTranslationFailure(
                        kind = NovelTranslationFailureKind.CONFIGURATION,
                        message = "ML Kit translation returned empty output or model unavailable offline",
                    ),
                )
        }

        return try {
            translateOnlineProvider(text, sl, tl, engine, previousContext)
        } catch (primaryFailure: NovelTranslationAttemptException) {
            val online = isDeviceOnline()
            val canOfflineMlKit = !online ||
                engine == TextTranslators.MEGA ||
                primaryFailure.failure.kind == NovelTranslationFailureKind.OFFLINE_BLOCKED
            if (canOfflineMlKit) {
                val localResult = translateWithMlKit(text, sl, tl, allowModelDownload = false)
                if (localResult != null) return localResult
            }
            val fallbackMode = runCatching {
                val rawFallback = translationPreferences.novelTranslationFallbackEngine().get()
                    .takeIf { it != 0 } ?: translationPreferences.translationFallbackEngine().get()
                TranslationFallbackEngine.fromValue(rawFallback)
            }.getOrDefault(TranslationFallbackEngine.NONE)

            if (strictOffline ||
                ((engine == TextTranslators.GOOGLE || engine == TextTranslators.MEGA) && online && fallbackMode == TranslationFallbackEngine.GOOGLE) ||
                fallbackMode == TranslationFallbackEngine.NONE ||
                !primaryFailure.failure.isRetryable
            ) {
                throw primaryFailure
            }
            val onlyWifi = runCatching { translationPreferences.autoTranslateOnlyWifi().get() }.getOrDefault(false)
            val fallbackResult = when (fallbackMode) {
                TranslationFallbackEngine.ML_KIT -> translateWithMlKit(
                    text = text,
                    sl = sl,
                    tl = tl,
                    allowModelDownload = online,
                    requireWifiForDownload = onlyWifi,
                )
                TranslationFallbackEngine.GOOGLE -> runCatching { translateWithGoogle(text, sl, tl) }.getOrNull()
                TranslationFallbackEngine.MYMEMORY -> runCatching { translateWithMyMemory(text, sl, tl, defaultClient) }.getOrNull()
                TranslationFallbackEngine.NONE -> null
            }
            fallbackResult ?: throw primaryFailure
        }
    }

    private suspend fun translateOnlineProvider(
        text: String,
        sl: String,
        tl: String,
        engine: TextTranslators,
        previousContext: String?,
    ): String {
        return when (engine) {
            TextTranslators.MEGA -> translateNovelWithMegaConsensus(text, sl, tl)
            TextTranslators.GOOGLE -> translateWithGoogle(text, sl, tl)
            TextTranslators.MYMEMORY -> translateWithMyMemory(text, sl, tl, defaultClient)
            TextTranslators.GEMINI -> {
                geminiSlots.acquire()
                try {
                    translateWithGemini(text, tl, defaultClient)
                } finally {
                    geminiSlots.release()
                }
            }
            TextTranslators.GROQ -> translateWithGroq(text, tl, defaultClient)
            TextTranslators.GROK -> translateWithGrok(text, tl, defaultClient)
            TextTranslators.DEEPL -> translateWithDeepL(text, sl, tl, previousContext, defaultClient)
            TextTranslators.AZURE_TRANSLATOR -> translateWithAzure(text, tl, defaultClient)
            TextTranslators.DEEPSEEK -> translateWithDeepSeek(text, tl, defaultClient)
            TextTranslators.LIBRE_TRANSLATE -> translateWithLibreTranslate(text, sl, tl, defaultClient)
            TextTranslators.CUSTOM_OPENAI -> translateWithCustomEndpoint(text, tl, defaultClient)
            TextTranslators.MLKIT -> throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Unexpected MLKIT route"),
            )
        }
    }

    private suspend fun translateNovelWithMegaConsensus(
        text: String,
        sl: String,
        tl: String,
    ): String {
        val fromEnum = eu.kanade.translation.recognizer.TextRecognizerLanguage.entries.firstOrNull {
            it.code.equals(sl.substringBefore('-'), ignoreCase = true)
        } ?: eu.kanade.translation.recognizer.TextRecognizerLanguage.ENGLISH
        val toEnum = eu.kanade.translation.translator.TextTranslatorLanguage.entries.firstOrNull {
            it.code.equals(tl, ignoreCase = true) ||
                it.code.substringBefore('-').equals(tl.substringBefore('-'), ignoreCase = true)
        } ?: eu.kanade.translation.translator.TextTranslatorLanguage.PORTUGUESE

        val googleOut = runCatching { translateWithGoogle(text, sl, tl) }.getOrNull()
        val needsEscalation = googleOut.isNullOrBlank() ||
            eu.kanade.translation.translator.MegaTranslatorConsensus.shouldEscalateForVerification(
                sourceText = text,
                candidate = googleOut,
                fromLang = fromEnum,
                toLang = toEnum,
            )
        if (!needsEscalation) {
            return googleOut!!
        }

        val candidates = mutableListOf<eu.kanade.translation.translator.MegaTranslatorConsensus.EngineCandidate>()
        if (!googleOut.isNullOrBlank()) {
            candidates += eu.kanade.translation.translator.MegaTranslatorConsensus.EngineCandidate("google", googleOut)
        }
        val myMemoryOut = runCatching { translateWithMyMemory(text, sl, tl, defaultClient) }.getOrNull()
        if (!myMemoryOut.isNullOrBlank()) {
            candidates += eu.kanade.translation.translator.MegaTranslatorConsensus.EngineCandidate("mymemory", myMemoryOut)
        }
        val mlKitOut = runCatching { translateWithMlKit(text, sl, tl, allowModelDownload = false) }.getOrNull()
        if (!mlKitOut.isNullOrBlank()) {
            candidates += eu.kanade.translation.translator.MegaTranslatorConsensus.EngineCandidate("mlkit", mlKitOut)
        }
        if (candidates.isEmpty()) {
            return translateWithMyMemory(text, sl, tl, defaultClient)
        }
        return eu.kanade.translation.translator.MegaTranslatorConsensus.selectBestCandidate(
            sourceText = text,
            candidates = candidates,
            fromLang = fromEnum,
            toLang = toEnum,
        ).text
    }

    internal fun targetLanguagePromptName(tl: String): String {
        return when {
            tl.startsWith("pt", ignoreCase = true) -> "Portuguese (Brazil)"
            tl.startsWith("es", ignoreCase = true) -> "Spanish"
            tl.startsWith("en", ignoreCase = true) -> "English"
            tl.startsWith("fr", ignoreCase = true) -> "French"
            tl.startsWith("de", ignoreCase = true) -> "German"
            tl.startsWith("it", ignoreCase = true) -> "Italian"
            tl.startsWith("ja", ignoreCase = true) -> "Japanese"
            tl.startsWith("ko", ignoreCase = true) -> "Korean"
            tl.startsWith("zh", ignoreCase = true) -> "Chinese"
            else -> tl
        }
    }

    internal suspend fun translateWithMlKit(
        text: String,
        sl: String,
        tl: String,
        allowModelDownload: Boolean,
        requireWifiForDownload: Boolean = false,
    ): String? {
        val sourceCode = resolveMlKitSourceTag(sl, text)
        val targetCode = TranslateLanguage.fromLanguageTag(tl.substringBefore('-').lowercase())
            ?: TranslateLanguage.fromLanguageTag(tl)
            ?: TranslateLanguage.PORTUGUESE
        if (sourceCode == targetCode) return text
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceCode)
            .setTargetLanguage(targetCode)
            .build()
        val translator = Translation.getClient(options)
        return try {
            if (!allowModelDownload) {
                val downloaded = RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .mapTo(hashSetOf()) { it.language }
                if (sourceCode !in downloaded || targetCode !in downloaded) {
                    logcat { "MLKit offline model missing for $sourceCode->$targetCode under strict offline mode" }
                    return null
                }
            } else {
                val conditions = DownloadConditions.Builder().apply {
                    if (requireWifiForDownload) requireWifi()
                }.build()
                translator.downloadModelIfNeeded(conditions).await()
            }
            val lines = text.split('\n')
            val translatedLines = lines.map { line ->
                if (line.isBlank()) line else translator.translate(line).await()
            }
            translatedLines.joinToString("\n").takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(throwable = e) { "Failed to translate novel chunk with ML Kit" }
            null
        } finally {
            runCatching { translator.close() }
        }
    }

    private fun resolveMlKitSourceTag(sl: String, sample: String): String {
        val normalized = sl.trim().lowercase()
        if (normalized.isNotBlank() && normalized != "auto") {
            TranslateLanguage.fromLanguageTag(normalized)?.let { return it }
            TranslateLanguage.fromLanguageTag(normalized.substringBefore('-'))?.let { return it }
        }
        return when {
            sample.any { it in '\u3040'..'\u30FF' } -> TranslateLanguage.JAPANESE
            sample.any { it in '\uAC00'..'\uD7AF' || it in '\u1100'..'\u11FF' } -> TranslateLanguage.KOREAN
            sample.any { it in '\u4E00'..'\u9FFF' } -> TranslateLanguage.CHINESE
            else -> TranslateLanguage.ENGLISH
        }
    }

    private fun translateWithMyMemory(text: String, sl: String, tl: String, httpClient: OkHttpClient): String {
        val cleanSl = eu.kanade.translation.translator.MyMemoryTranslator.toMyMemorySourceCode(sl)
        val cleanTl = eu.kanade.translation.translator.MyMemoryTranslator.toMyMemoryTargetTag(tl)
        val email = runCatching { translationPreferences.myMemoryEmail().get() }.getOrDefault("")
        return kotlinx.coroutines.runBlocking {
            try {
                eu.kanade.translation.translator.MyMemoryTranslator.translateText(
                    text = text,
                    sl = cleanSl,
                    tl = cleanTl,
                    contactEmail = email,
                    okHttpClient = httpClient,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: eu.kanade.translation.translator.TranslationProviderException) {
                val kind = when {
                    e.statusCode == 429 -> NovelTranslationFailureKind.RATE_LIMIT
                    !e.retryable -> NovelTranslationFailureKind.QUOTA
                    else -> NovelTranslationFailureKind.TRANSIENT
                }
                throw NovelTranslationAttemptException(
                    NovelTranslationFailure(
                        kind = kind,
                        message = e.message ?: "MyMemory error",
                        httpStatus = e.statusCode,
                        retryAfterAt = e.retryAfterSeconds?.let { System.currentTimeMillis() + it * 1000L },
                    ),
                )
            } catch (e: Exception) {
                throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.TRANSIENT, e.message ?: "MyMemory failure"),
                )
            }
        }
    }

    internal fun translateWithGoogle(
        text: String,
        sl: String,
        tl: String,
        httpClient: OkHttpClient = eu.kanade.translation.translator.TranslationNetworkHelper.googleClient,
        baseUrl: String = "https://translate.googleapis.com/translate_a/single",
    ): String {
        val cleanSl = sl.ifBlank { "auto" }
        val url = "$baseUrl?client=at&sl=$cleanSl&tl=$tl&dt=t"

        return try {
            eu.kanade.translation.translator.GoogleTranslateRateLimiter.executeBlocking {
                val formBody = okhttp3.FormBody.Builder(Charsets.UTF_8)
                    .add("q", text)
                    .build()
                val request = Request.Builder()
                    .url(url)
                    .post(formBody)
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val retryAfterSec = response.header("retry-after")?.trim()?.toLongOrNull()
                    val isSorryChallenge = (response.code in 300..399 &&
                        response.header("location")?.contains("/sorry", ignoreCase = true) == true) ||
                        (body.contains("<html", ignoreCase = true) && body.contains("sorry", ignoreCase = true))

                    if (response.isSuccessful && !isSorryChallenge) {
                        val sentences = JSONArray(body).optJSONArray(0)
                            ?: throw NovelTranslationAttemptException(
                                NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Malformed Google Translate JSON"),
                            )
                        val parsed = buildString {
                            for (i in 0 until sentences.length()) {
                                val sentence = sentences.optJSONArray(i)
                                if (sentence != null && sentence.length() > 0 && !sentence.isNull(0)) {
                                    val part = sentence.optString(0, "")
                                    if (part.isNotEmpty() && part != "null") append(part)
                                }
                            }
                        }.takeIf { it.isNotBlank() } ?: throw NovelTranslationAttemptException(
                            NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Google Translate response"),
                        )
                        eu.kanade.translation.translator.GoogleTranslateRateLimiter.HttpAttemptResult(
                            statusCode = response.code,
                            value = parsed,
                        )
                    } else {
                        eu.kanade.translation.translator.GoogleTranslateRateLimiter.HttpAttemptResult(
                            statusCode = response.code,
                            value = null,
                            retryAfterSeconds = retryAfterSec,
                            isBlockedChallenge = isSorryChallenge,
                            detailMessage = body.take(200),
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NovelTranslationAttemptException) {
            throw e
        } catch (e: eu.kanade.translation.translator.TranslationProviderException) {
            val kind = when {
                e.statusCode == 429 -> NovelTranslationFailureKind.RATE_LIMIT
                !e.retryable -> NovelTranslationFailureKind.QUOTA
                else -> NovelTranslationFailureKind.TRANSIENT
            }
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(
                    kind = kind,
                    message = e.message ?: "Google rate limit",
                    httpStatus = e.statusCode,
                    retryAfterAt = e.retryAfterSeconds?.let { System.currentTimeMillis() + it * 1000L },
                ),
            )
        } catch (e: Exception) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.TRANSIENT, e.message ?: "Google network failure"),
            )
        }
    }

    private fun translateWithGemini(text: String, tl: String, httpClient: OkHttpClient): String {
        translationPreferences.migrateLegacyLlmSettings(TranslationLlmProvider.GEMINI)
        val apiKey = eu.kanade.translation.translator.sanitizeGeminiApiKey(
            translationPreferences.llmApiKey(TranslationLlmProvider.GEMINI).get(),
        )
        if (apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing Gemini API key"),
            )
        }
        val modelName = translationPreferences.novelLlmModel(TranslationLlmProvider.GEMINI).get()
            .ifBlank { translationPreferences.llmModel(TranslationLlmProvider.GEMINI).get() }
            .ifBlank { eu.kanade.translation.translator.DEFAULT_GEMINI_MODEL_ID }
        val maxTokens = (translationPreferences.translationEngineMaxOutputTokens().get().toIntOrNull() ?: 8192)
            .coerceIn(2048, 8192)
        val temperature = translationPreferences.translationEngineTemperature().get().toFloatOrNull()
            ?.coerceIn(0f, 0.5f) ?: 0.25f

        val result = executeGeminiStreamWithFallback(
            systemInstruction = literarySystemPrompt(tl),
            requestText = text,
            maxOutputTokens = maxTokens,
            modelName = modelName,
            temperature = temperature,
            responseMimeType = null,
        ) { url, requestBody ->
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream, application/json")
                .post(requestBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(request).execute().toGeminiHttpResult()
        }
        if (result.statusCode !in 200..299) {
            throw NovelTranslationAttemptException(classifyNovelHttpFailure(result.statusCode, result.errorBody ?: ""))
        }
        return result.content.text.trim().ifBlank {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Gemini translation"),
            )
        }
    }

    internal fun translateWithGeminiEndpoint(
        text: String,
        tl: String,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient,
    ): String {
        if (config.apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing Gemini API key"),
            )
        }
        val model = config.model.ifBlank { "gemini-2.5-flash" }
        val endpoint = config.endpoint.ifBlank {
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        }
        val payload = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", literarySystemPrompt(tl)))),
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", text))),
                ),
            )
            .toString()
        val request = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", config.apiKey)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return httpClient.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(resp.code, raw, resp.header("retry-after")))
            }
            val parsed = JSONObject(raw)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                ?.trim()
            parsed?.takeIf { it.isNotEmpty() } ?: throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Gemini JSON response"),
            )
        }
    }

    private fun literarySystemPrompt(tl: String): String {
        val targetName = targetLanguagePromptName(tl)
        return "You are a professional literary translator for light novels and web novels. Translate faithfully into natural $targetName. Preserve paragraph breaks, placeholder tokens (like NOXIMG0000END or YOMOTSUTERM0000ZXQ) verbatim without altering casing or spacing. Return ONLY the translated text."
    }

    private suspend fun translateWithGroq(text: String, tl: String, httpClient: OkHttpClient): String {
        translationPreferences.migrateLegacyLlmSettings(TranslationLlmProvider.GROQ)
        val apiKey = eu.kanade.translation.translator.sanitizeGroqApiKey(
            translationPreferences.llmApiKey(TranslationLlmProvider.GROQ).get(),
        )
        val modelName = translationPreferences.novelLlmModel(TranslationLlmProvider.GROQ).get().trim()
            .ifBlank { translationPreferences.llmModel(TranslationLlmProvider.GROQ).get().trim() }
        if (apiKey.isBlank() || modelName.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing Groq API key or model"),
            )
        }
        return translateWithGroqEndpoint(
            text = text,
            tl = tl,
            config = NovelHttpProviderConfig(
                endpoint = eu.kanade.translation.translator.GROQ_CHAT_COMPLETIONS_URL,
                apiKey = apiKey,
                model = modelName,
            ),
            httpClient = httpClient,
        )
    }

    private suspend fun translateWithGrok(text: String, tl: String, httpClient: OkHttpClient): String {
        translationPreferences.migrateLegacyLlmSettings(TranslationLlmProvider.GROK)
        val apiKey = translationPreferences.llmApiKey(TranslationLlmProvider.GROK).get().trim()
        val modelName = translationPreferences.novelLlmModel(TranslationLlmProvider.GROK).get().trim()
            .ifBlank { translationPreferences.llmModel(TranslationLlmProvider.GROK).get().trim() }
        if (apiKey.isBlank() || modelName.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing xAI Grok API key or model"),
            )
        }
        return translateWithGroqEndpoint(
            text = text,
            tl = tl,
            config = NovelHttpProviderConfig(
                endpoint = eu.kanade.translation.translator.XAI_GROK_CHAT_COMPLETIONS_URL,
                apiKey = apiKey,
                model = modelName,
            ),
            httpClient = httpClient,
        )
    }

    internal suspend fun translateWithGroqEndpoint(
        text: String,
        tl: String,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient,
    ): String {
        val modelName = config.model.ifBlank { "qwen/qwen3-32b" }
        val jsonBody = JSONObject().apply {
            put("model", modelName)
            put("temperature", 0.3)
            put("max_completion_tokens", config.maxTokens)
            when {
                eu.kanade.translation.translator.isGroqQwenReasoningModel(modelName) -> put("reasoning_effort", "none")
                eu.kanade.translation.translator.isGroqGptOssModel(modelName) -> {
                    put("reasoning_effort", "low")
                    put("include_reasoning", false)
                }
            }
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", literarySystemPrompt(tl)))
                put(JSONObject().put("role", "user").put("content", text))
            })
        }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url(config.endpoint.ifBlank { eu.kanade.translation.translator.GROQ_CHAT_COMPLETIONS_URL })
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Content-Type", "application/json")
            .post(jsonBody.toString().toRequestBody(mediaType))
            .build()

        var attempt = 0
        while (true) {
            val (code, responseBody, waitMs) = httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val headerWaitMs = eu.kanade.translation.translator.parseGroqRateLimitWaitMs(
                    retryAfterHeader = response.header("retry-after"),
                    resetTokensHeader = response.header("x-ratelimit-reset-tokens"),
                    resetRequestsHeader = response.header("x-ratelimit-reset-requests"),
                )
                Triple(response.code, body, headerWaitMs)
            }
            if (code == 429 && attempt < 2 && !eu.kanade.translation.translator.isGroqDailyQuotaExhausted(responseBody)) {
                val delayMs = waitMs ?: ((attempt + 1) * 3_000L)
                if (delayMs in 0..35_000L) {
                    attempt++
                    delay(delayMs + 100L)
                    continue
                }
            }
            if (code !in 200..299 || responseBody.isBlank()) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(code, responseBody))
            }
            val rawContent = JSONObject(responseBody).optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            val cleaned = eu.kanade.translation.translator.stripGroqThinkingTags(rawContent)
            return cleaned.ifBlank {
                throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Groq response"),
                )
            }
        }
    }

    private fun translateWithDeepL(
        text: String,
        sl: String,
        tl: String,
        previousContext: String?,
        httpClient: OkHttpClient,
    ): String {
        val apiKey = translationPreferences.deepLApiKey().get()
            .trim()
            .removePrefix("DeepL-Auth-Key ")
            .removePrefix("Bearer ")
            .trim()
            .replace(Regex("[\\r\\n]"), "")
        return translateWithDeepLEndpoint(
            text = text,
            sl = sl,
            tl = tl,
            previousContext = previousContext,
            config = NovelHttpProviderConfig(apiKey = apiKey),
            httpClient = httpClient,
        )
    }

    internal fun translateWithDeepLEndpoint(
        text: String,
        sl: String,
        tl: String,
        previousContext: String? = null,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient,
    ): String {
        if (config.apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing DeepL API key"),
            )
        }
        val endpoint = config.endpoint.ifBlank {
            if (config.apiKey.endsWith(":fx")) {
                "https://api-free.deepl.com/v2/translate"
            } else {
                "https://api.deepl.com/v2/translate"
            }
        }
        val deepLTarget = when {
            tl.startsWith("pt", ignoreCase = true) -> "PT-BR"
            tl.startsWith("en", ignoreCase = true) -> "EN-US"
            tl.equals("zh-cn", ignoreCase = true) -> "ZH-HANS"
            tl.equals("zh-tw", ignoreCase = true) -> "ZH-HANT"
            else -> tl.uppercase()
        }
        val formBuilder = FormBody.Builder()
            .add("target_lang", deepLTarget)
            .add("preserve_formatting", "1")
            .add("text", text)
        if (sl != "auto" && sl.isNotBlank()) {
            formBuilder.add("source_lang", sl.uppercase().take(2))
        }
        previousContext?.trim()?.takeIf { it.isNotEmpty() }?.let {
            formBuilder.add("context", it)
        }
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "DeepL-Auth-Key ${config.apiKey}")
            .post(formBuilder.build())
            .build()

        return httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(response.code, raw, response.header("retry-after")))
            }
            val translations = JSONObject(raw).optJSONArray("translations")
                ?: throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Malformed DeepL JSON"),
                )
            buildString {
                for (i in 0 until translations.length()) {
                    append(translations.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim().ifBlank {
                throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty DeepL output"),
                )
            }
        }
    }

    private fun translateWithAzure(text: String, tl: String, httpClient: OkHttpClient): String {
        return translateWithAzureEndpoint(
            text = text,
            tl = tl,
            config = NovelHttpProviderConfig(
                apiKey = translationPreferences.azureTranslatorApiKey().get().trim(),
                region = translationPreferences.azureTranslatorRegion().get().trim().ifBlank { "global" },
            ),
            httpClient = httpClient,
        )
    }

    internal fun translateWithAzureEndpoint(
        text: String,
        tl: String,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient,
    ): String {
        if (config.apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing Azure Translator key"),
            )
        }
        val target = if (tl.startsWith("pt", ignoreCase = true)) "pt" else tl.substringBefore('-').lowercase()
        val body = JSONArray().put(JSONObject().put("Text", text)).toString()
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val endpoint = config.endpoint.ifBlank {
            "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=$target"
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("Ocp-Apim-Subscription-Key", config.apiKey)
            .header("Ocp-Apim-Subscription-Region", config.region.ifBlank { "global" })
            .post(body.toRequestBody(mediaType))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(resp.code, raw, resp.header("retry-after")))
            }
            JSONArray(raw)
                .optJSONObject(0)
                ?.optJSONArray("translations")
                ?.optJSONObject(0)
                ?.optString("text")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Azure translation"),
                )
        }
    }

    private fun translateWithDeepSeek(text: String, tl: String, httpClient: OkHttpClient): String {
        return translateWithOpenAiEndpoint(
            text = text,
            tl = tl,
            config = NovelHttpProviderConfig(
                endpoint = "https://api.deepseek.com/v1/chat/completions",
                apiKey = translationPreferences.deepSeekApiKey().get().trim(),
                model = translationPreferences.deepSeekModel().get().trim().ifBlank { "deepseek-chat" },
            ),
            requireKey = true,
            httpClient = httpClient,
        )
    }

    private fun translateWithCustomEndpoint(text: String, tl: String, httpClient: OkHttpClient): String {
        val endpoint = translationPreferences.customOpenAiEndpoint().get().trim()
            .ifBlank { "https://api.openai.com/v1/chat/completions" }
        val apiKey = translationPreferences.customOpenAiApiKey().get().trim()
        val model = translationPreferences.customOpenAiModel().get().trim().ifBlank { "gpt-4o-mini" }
        val config = NovelHttpProviderConfig(endpoint = endpoint, apiKey = apiKey, model = model)
        return if (endpoint.contains("anthropic.com", ignoreCase = true) ||
            model.startsWith("claude", ignoreCase = true)
        ) {
            translateWithClaudeEndpoint(text, tl, config, httpClient)
        } else {
            translateWithOpenAiEndpoint(text, tl, config, requireKey = false, httpClient = httpClient)
        }
    }

    internal fun translateWithOpenAiEndpoint(
        text: String,
        tl: String,
        config: NovelHttpProviderConfig,
        requireKey: Boolean = false,
        httpClient: OkHttpClient = defaultClient,
    ): String {
        if (requireKey && config.apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing provider API key"),
            )
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", literarySystemPrompt(tl)))
            .put(JSONObject().put("role", "user").put("content", text))
        val payload = JSONObject()
            .put("model", config.model.ifBlank { "gpt-4o-mini" })
            .put("temperature", config.temperature.toDouble())
            .put("messages", messages)
            .toString()
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val builder = Request.Builder()
            .url(config.endpoint.ifBlank { "https://api.openai.com/v1/chat/completions" })
            .post(payload.toRequestBody(mediaType))
        if (config.apiKey.isNotEmpty()) builder.header("Authorization", "Bearer ${config.apiKey}")

        return try {
            httpClient.newCall(builder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw NovelTranslationAttemptException(classifyNovelHttpFailure(resp.code, raw, resp.header("retry-after")))
                }
                JSONObject(raw)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: throw NovelTranslationAttemptException(
                        NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty OpenAI-compatible content"),
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NovelTranslationAttemptException) {
            throw e
        } catch (e: Exception) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.TRANSIENT, e.message ?: "Provider connection error"),
            )
        }
    }

    internal fun translateWithClaudeEndpoint(
        text: String,
        tl: String,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient = defaultClient,
    ): String {
        if (config.apiKey.isBlank()) {
            throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.CONFIGURATION, "Missing Anthropic API key"),
            )
        }
        val payload = JSONObject()
            .put("model", config.model.ifBlank { "claude-sonnet-4-20250514" })
            .put("max_tokens", config.maxTokens)
            .put("system", literarySystemPrompt(tl))
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", text)),
            )
            .toString()
        val req = Request.Builder()
            .url(config.endpoint.ifBlank { "https://api.anthropic.com/v1/messages" })
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", ANTHROPIC_API_VERSION)
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(resp.code, raw, resp.header("retry-after")))
            }
            val blocks = JSONObject(raw).optJSONArray("content")
            buildString {
                if (blocks != null) {
                    for (i in 0 until blocks.length()) {
                        val b = blocks.optJSONObject(i)
                        if (b?.optString("type") == "text") {
                            append(b.optString("text"))
                        }
                    }
                }
            }.trim().takeIf { it.isNotEmpty() } ?: throw NovelTranslationAttemptException(
                NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty Claude response"),
            )
        }
    }

    private fun translateWithLibreTranslate(text: String, sl: String, tl: String, httpClient: OkHttpClient): String {
        return translateWithLibreTranslateEndpoint(
            text = text,
            sl = sl,
            tl = tl,
            config = NovelHttpProviderConfig(
                endpoint = translationPreferences.libreTranslateUrl().get().trim()
                    .ifBlank { "https://libretranslate.com/translate" },
                apiKey = translationPreferences.libreTranslateApiKey().get().trim(),
            ),
            httpClient = httpClient,
        )
    }

    internal fun translateWithLibreTranslateEndpoint(
        text: String,
        sl: String,
        tl: String,
        config: NovelHttpProviderConfig,
        httpClient: OkHttpClient = defaultClient,
    ): String {
        val target = if (tl.startsWith("pt", ignoreCase = true)) "pt" else tl.substringBefore('-').lowercase()
        val source = if (sl.isBlank()) "auto" else sl.substringBefore('-').lowercase()
        val payload = JSONObject()
            .put("q", text)
            .put("source", source)
            .put("target", target)
            .put("format", "text")
        if (config.apiKey.isNotEmpty()) payload.put("api_key", config.apiKey)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val req = Request.Builder()
            .url(config.endpoint.ifBlank { "https://libretranslate.com/translate" })
            .post(payload.toString().toRequestBody(mediaType))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NovelTranslationAttemptException(classifyNovelHttpFailure(resp.code, raw, resp.header("retry-after")))
            }
            JSONObject(raw).optString("translatedText", "").trim().takeIf { it.isNotEmpty() }
                ?: throw NovelTranslationAttemptException(
                    NovelTranslationFailure(NovelTranslationFailureKind.INVALID_RESPONSE, "Empty LibreTranslate output"),
                )
        }
    }

    /**
     * Ported from Yomotsu v0.23.0 (ef66e9d2): splits long novel text into chunks <= [maxChars]
     * without ever splitting a UTF-16 surrogate pair or stalling on leading punctuation.
     */
    internal fun chunkText(text: String, maxChars: Int): List<String> {
        require(maxChars >= 2) { "maxChars must be >= 2" }
        if (text.isEmpty()) return emptyList()
        if (text.length <= maxChars) return listOf(text)
        val out = mutableListOf<String>()
        var idx = 0
        while (idx < text.length) {
            var end = (idx + maxChars).coerceAtMost(text.length)
            if (end < text.length) {
                // Never split a UTF-16 surrogate pair
                if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
                    end = (end - 1).coerceAtLeast(idx + 1)
                }
                // Prefer sentence/clause boundary in the back half (never stall at idx)
                val searchStart = (idx + 1).coerceAtLeast(end - (maxChars / 2))
                var bestBreak = -1
                for (i in end - 1 downTo searchStart) {
                    val c = text[i]
                    if (c == '\n' || c == '。' || c == '.' || c == '!' || c == '?' || c == ' ' || c == '；' || c == ';') {
                        bestBreak = i + 1
                        break
                    }
                }
                if (bestBreak > idx && bestBreak <= end) {
                    end = bestBreak
                }
            }
            if (end <= idx) {
                end = (idx + 1).coerceAtMost(text.length)
            }
            out += text.substring(idx, end)
            idx = end
        }
        return out
    }
}
