package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.memory.PreparedGlossaryText
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GoogleTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val okHttpClient: OkHttpClient = TranslationNetworkHelper.googleClient,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    private val cachePrefStoreProvider: () -> PreferenceStore = { Injekt.get() },
    private val minIntervalOverrideMs: Long? = null,
    private val maxRateLimitRetries: Int = 2,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val sleepFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val useCache: Boolean = true,
) : TextTranslator {

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val sequentialBlocks = pages.values.flatMap { it.blocks }
        if (sequentialBlocks.isEmpty()) return

        val prefStore = runCatching { cachePrefStoreProvider() }.getOrNull()
        val normalizedTexts = sequentialBlocks.map { normalizeOcrText(it.text) }
        val preparedTexts = normalizedTexts.map { TranslationGlossary.prepare(it, context, prefStore) }
        val cached = if (useCache) {
            if (prefStore != null) {
                normalizedTexts.map { TranslationCache.get(context, fromLang, toLang, it, prefStore) }
            } else {
                normalizedTexts.map { TranslationCache.get(context, fromLang, toLang, it) }
            }
        } else {
            List(sequentialBlocks.size) { null }
        }

        val uniqueKeyToIdx = LinkedHashMap<String, Int>()
        val uniquePreparedInputs = mutableListOf<String>()
        val uniqueSourceForPostEdit = mutableListOf<String>()
        val blockToUniqueIdx = IntArray(sequentialBlocks.size) { -1 }

        for (i in sequentialBlocks.indices) {
            if (cached[i] != null) {
                sequentialBlocks[i].translation = TranslationGlossary.apply(
                    sourceText = sequentialBlocks[i].text,
                    translatedText = cached[i]!!,
                    context = context,
                    preferenceStore = prefStore,
                )
                continue
            }
            val norm = normalizedTexts[i]
            if (norm.none(Char::isLetter)) {
                sequentialBlocks[i].translation = norm
                continue
            }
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

        if (uniquePreparedInputs.isEmpty()) return

        val blocksByUniqueIdx = Array(uniquePreparedInputs.size) { mutableListOf<Int>() }
        for (i in sequentialBlocks.indices) {
            val uIdx = blockToUniqueIdx[i]
            if (uIdx >= 0) blocksByUniqueIdx[uIdx].add(i)
        }

        try {
            translateUniqueWithIncrementalCache(
                pages = pages,
                texts = uniquePreparedInputs,
                sourceTextsForPostEdit = uniqueSourceForPostEdit,
                blocksByUniqueIdx = blocksByUniqueIdx,
                sequentialBlocks = sequentialBlocks,
                preparedTexts = preparedTexts,
                normalizedTexts = normalizedTexts,
                context = context,
                prefStore = prefStore,
            )
        } finally {
            if (useCache) {
                if (prefStore != null) {
                    TranslationCache.flush(prefStore)
                } else {
                    TranslationCache.flush()
                }
            }
        }
    }

    private suspend fun translateUniqueWithIncrementalCache(
        pages: Map<String, PageTranslation>,
        texts: List<String>,
        sourceTextsForPostEdit: List<String>,
        blocksByUniqueIdx: Array<MutableList<Int>>,
        sequentialBlocks: List<TranslationBlock>,
        preparedTexts: List<PreparedGlossaryText>,
        normalizedTexts: List<String>,
        context: ComicTranslationContext,
        prefStore: PreferenceStore?,
    ) {
        val normalizedUnique = texts.map(::normalizeOcrText)
        val translations = MutableList(normalizedUnique.size) { "" }
        val chunks = buildMachineTranslationChunks(
            texts = normalizedUnique,
            maxCharacters = GOOGLE_CONTEXT_MAX_CHARACTERS,
            maxItems = GOOGLE_CONTEXT_MAX_ITEMS,
        )

        val rateLimitHitsAtStart = GoogleTranslateRateLimiter.totalRateLimitHits
        val totalBatches = chunks.size.coerceAtLeast(1)
        val totalPages = pages.size.coerceAtLeast(1)
        val sl = fromLang.code
        val tl = toLang.googleTranslateCode()

        chunks.forEachIndexed { batchIdx, chunk ->
            val chunkResult = translateChunkBounded(
                sourceLang = sl,
                targetLang = tl,
                chunk = chunk,
                splitDepth = 0,
            )
            chunkResult.forEach { (uIdx, rawValue) ->
                translations[uIdx] = rawValue
                persistUniqueTranslation(
                    uIdx = uIdx,
                    rawTranslation = rawValue,
                    sourceTextForPostEdit = sourceTextsForPostEdit[uIdx],
                    blocksByUniqueIdx = blocksByUniqueIdx,
                    sequentialBlocks = sequentialBlocks,
                    preparedTexts = preparedTexts,
                    normalizedTexts = normalizedTexts,
                    context = context,
                    prefStore = prefStore,
                )
            }
            val realCompletedPages = pages.values.count { page ->
                page.blocks.isEmpty() || page.blocks.all { block -> block.translation.isNotBlank() }
            }
            context.onProgress?.invoke(
                realCompletedPages.coerceIn(0, totalPages),
                totalPages,
                batchIdx + 1,
                totalBatches,
            )
        }

        if (GoogleTranslateRateLimiter.totalRateLimitHits == rateLimitHitsAtStart) {
            findSuspiciousDuplicateTranslationIndices(normalizedUnique, translations)
                .take(MAX_SUSPICIOUS_REPAIR_REQUESTS)
                .forEach { uIdx ->
                    val single = translateText(
                        sourceLang = sl,
                        targetLang = tl,
                        text = normalizedUnique[uIdx],
                    )
                    if (single.isNotBlank()) {
                        translations[uIdx] = single
                        persistUniqueTranslation(
                            uIdx = uIdx,
                            rawTranslation = single,
                            sourceTextForPostEdit = sourceTextsForPostEdit[uIdx],
                            blocksByUniqueIdx = blocksByUniqueIdx,
                            sequentialBlocks = sequentialBlocks,
                            preparedTexts = preparedTexts,
                            normalizedTexts = normalizedTexts,
                            context = context,
                            prefStore = prefStore,
                        )
                    }
                }
        }
    }

    private suspend fun translateChunkBounded(
        sourceLang: String,
        targetLang: String,
        chunk: List<IndexedValue<String>>,
        splitDepth: Int,
    ): Map<Int, String> {
        if (chunk.isEmpty()) return emptyMap()
        if (chunk.size == 1) {
            val item = chunk.first()
            val single = translateText(sourceLang, targetLang, item.value)
            return mapOf(item.index to single)
        }

        val markedInput = buildMarkedMachineTranslationText(chunk)
        // Propagate HTTP 429 / network / blocked errors directly without amplifying into N single requests.
        val rawOutput = translateText(sourceLang, targetLang, markedInput)
        val parsed = parseMarkedMachineTranslations(rawOutput, chunk)
        if (parsed != null) return parsed

        // Only split on marker drift after HTTP 200; run split halves concurrently to cut round-trip latency.
        if (splitDepth < MAX_BINARY_SPLIT_DEPTH && chunk.size > 2) {
            val mid = (chunk.size + 1) / 2
            return coroutineScope {
                val left = async { translateChunkBounded(sourceLang, targetLang, chunk.subList(0, mid), splitDepth + 1) }
                val right = async { translateChunkBounded(sourceLang, targetLang, chunk.subList(mid, chunk.size), splitDepth + 1) }
                LinkedHashMap<Int, String>(chunk.size).apply {
                    putAll(left.await())
                    putAll(right.await())
                }
            }
        }

        val sem = Semaphore(4)
        return coroutineScope {
            chunk.map { item ->
                async {
                    sem.withPermit {
                        item.index to translateText(sourceLang, targetLang, item.value)
                    }
                }
            }.awaitAll().toMap(LinkedHashMap(chunk.size))
        }
    }

    private fun persistUniqueTranslation(
        uIdx: Int,
        rawTranslation: String,
        sourceTextForPostEdit: String,
        blocksByUniqueIdx: Array<MutableList<Int>>,
        sequentialBlocks: List<TranslationBlock>,
        preparedTexts: List<PreparedGlossaryText>,
        normalizedTexts: List<String>,
        context: ComicTranslationContext,
        prefStore: PreferenceStore?,
    ) {
        val cleaned = rawTranslation.takeIf { it.isNotBlank() } ?: sourceTextForPostEdit
        val postEdited = postEditMachineTranslation(
            sourceText = sourceTextForPostEdit,
            translatedText = cleaned,
            targetLanguage = toLang,
        )
        blocksByUniqueIdx[uIdx].forEach { blockIndex ->
            val block = sequentialBlocks[blockIndex]
            val resolved = TranslationGlossary.resolve(
                prepared = preparedTexts[blockIndex],
                translatedText = postEdited,
                context = context,
                preferenceStore = prefStore,
            )
            block.translation = TranslationGlossary.apply(
                sourceText = block.text,
                translatedText = resolved,
                context = context,
                preferenceStore = prefStore,
            )
            if (useCache) {
                if (prefStore != null) {
                    TranslationCache.put(
                        context = context,
                        fromLang = fromLang,
                        toLang = toLang,
                        source = normalizedTexts[blockIndex],
                        target = block.translation,
                        preferenceStore = prefStore,
                    )
                } else {
                    TranslationCache.put(
                        context = context,
                        fromLang = fromLang,
                        toLang = toLang,
                        source = normalizedTexts[blockIndex],
                        target = block.translation,
                    )
                }
            }
        }
    }

    private suspend fun translateText(sourceLang: String, targetLang: String, text: String): String {
        val url = "$endpointBaseUrl?client=at&sl=$sourceLang&tl=$targetLang&dt=t"
        return GoogleTranslateRateLimiter.execute(
            minIntervalOverrideMs = minIntervalOverrideMs,
            maxRateLimitRetries = maxRateLimitRetries,
            clockMs = clockMs,
            sleepFn = sleepFn,
        ) {
            val body = FormBody.Builder(Charsets.UTF_8)
                .add("q", text)
                .build()
            val request = Request.Builder()
                .url(url)
                .post(body)
                .build()
            val response = okHttpClient.newCall(request).await()
            response.use { res ->
                val rawBody = res.body?.string().orEmpty()
                val retryAfterSec = res.header("Retry-After")?.trim()?.toLongOrNull()
                val isSorryChallenge = res.code in 300..399 &&
                    (res.header("Location")?.contains("/sorry", ignoreCase = true) == true) ||
                    (rawBody.contains("<html", ignoreCase = true) && rawBody.contains("sorry", ignoreCase = true))

                if (res.isSuccessful && !isSorryChallenge) {
                    val parsed = parseTranslateResponse(rawBody)
                    GoogleTranslateRateLimiter.HttpAttemptResult(
                        statusCode = res.code,
                        value = parsed,
                    )
                } else {
                    logcat(LogPriority.WARN) {
                        "[GoogleTranslator] Non-OK response code=${res.code} challenge=$isSorryChallenge len=${rawBody.length}"
                    }
                    GoogleTranslateRateLimiter.HttpAttemptResult(
                        statusCode = res.code,
                        value = null,
                        retryAfterSeconds = retryAfterSec,
                        isBlockedChallenge = isSorryChallenge,
                        detailMessage = rawBody.take(200),
                    )
                }
            }
        }
    }

    internal companion object {
        const val DEFAULT_ENDPOINT = "https://translate.googleapis.com/translate_a/single"
        const val GOOGLE_CONTEXT_MAX_CHARACTERS = 3_500
        const val GOOGLE_CONTEXT_MAX_ITEMS = 25
        private const val MAX_SUSPICIOUS_REPAIR_REQUESTS = 4
        private const val MAX_BINARY_SPLIT_DEPTH = 2

        internal fun parseTranslateResponse(responseText: String): String {
            return runCatching {
                val segments = JSONArray(responseText).getJSONArray(0)
                buildString {
                    for (index in 0 until segments.length()) {
                        val segment = segments.optJSONArray(index) ?: continue
                        if (segment.length() == 0 || segment.isNull(0)) continue
                        val part = segment.optString(0, "")
                        if (part.isNotEmpty() && part != "null") {
                            append(part)
                        }
                    }
                }.trim()
            }.getOrDefault("")
        }
    }

    override fun close() = Unit
}
