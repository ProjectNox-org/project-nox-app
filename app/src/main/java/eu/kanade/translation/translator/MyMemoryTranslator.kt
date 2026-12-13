package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URLEncoder

/**
 * Category A free online translator backed by the documented MyMemory REST API
 * (`https://api.mymemory.translated.net/get`). Works out of the box without any API key
 * (5,000 chars/day anonymous, or 50,000 chars/day when optional user email is configured).
 */
class MyMemoryTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val contactEmail: String = "",
    private val okHttpClient: OkHttpClient = TranslationNetworkHelper.sharedClient,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val cachePrefStoreProvider: () -> PreferenceStore = { Injekt.get() },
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

        val chunks = buildMachineTranslationChunks(
            texts = uniquePreparedInputs,
            maxCharacters = MYMEMORY_MAX_QUERY_CHARS,
            maxItems = MYMEMORY_MAX_BATCH_ITEMS,
        )

        try {
            for (chunk in chunks) {
                if (chunk.size == 1) {
                    val item = chunk.first()
                    val translatedRaw = translateSegment(item.value)
                    applyTranslatedUniqueItem(
                        uIdx = item.index,
                        translatedRaw = translatedRaw,
                        uniqueSourceForPostEdit = uniqueSourceForPostEdit,
                        blocksByUniqueIdx = blocksByUniqueIdx,
                        sequentialBlocks = sequentialBlocks,
                        preparedTexts = preparedTexts,
                        normalizedTexts = normalizedTexts,
                        context = context,
                        prefStore = prefStore,
                    )
                    continue
                }

                val markedInput = buildMarkedMachineTranslationText(chunk)
                val parsed = if (markedInput.length <= MYMEMORY_MAX_QUERY_CHARS) {
                    val raw = translateSegment(markedInput)
                    parseMarkedMachineTranslations(raw, chunk)
                } else {
                    null
                }

                if (parsed != null) {
                    parsed.forEach { (uIdx, rawValue) ->
                        applyTranslatedUniqueItem(
                            uIdx = uIdx,
                            translatedRaw = rawValue,
                            uniqueSourceForPostEdit = uniqueSourceForPostEdit,
                            blocksByUniqueIdx = blocksByUniqueIdx,
                            sequentialBlocks = sequentialBlocks,
                            preparedTexts = preparedTexts,
                            normalizedTexts = normalizedTexts,
                            context = context,
                            prefStore = prefStore,
                        )
                    }
                } else {
                    chunk.forEach { item ->
                        val rawValue = translateSegment(item.value)
                        applyTranslatedUniqueItem(
                            uIdx = item.index,
                            translatedRaw = rawValue,
                            uniqueSourceForPostEdit = uniqueSourceForPostEdit,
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

    private fun applyTranslatedUniqueItem(
        uIdx: Int,
        translatedRaw: String,
        uniqueSourceForPostEdit: List<String>,
        blocksByUniqueIdx: Array<MutableList<Int>>,
        sequentialBlocks: List<eu.kanade.translation.model.TranslationBlock>,
        preparedTexts: List<eu.kanade.translation.memory.PreparedGlossaryText>,
        normalizedTexts: List<String>,
        context: ComicTranslationContext,
        prefStore: PreferenceStore?,
    ) {
        val postEdited = postEditMachineTranslation(
            sourceText = uniqueSourceForPostEdit[uIdx],
            translatedText = translatedRaw.ifBlank { uniqueSourceForPostEdit[uIdx] },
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

    private suspend fun translateSegment(text: String): String {
        val slCode = toMyMemorySourceCode(fromLang.code)
        val tlCode = toMyMemoryTargetCode(toLang)
        if (slCode.equals(tlCode, ignoreCase = true)) return text

        if (text.length <= MYMEMORY_MAX_QUERY_CHARS) {
            return translateText(
                text = text,
                sl = slCode,
                tl = tlCode,
                contactEmail = contactEmail,
                okHttpClient = okHttpClient,
                endpointUrl = endpointUrl,
            )
        }
        val pieces = splitOverlongText(text, MYMEMORY_MAX_QUERY_CHARS)
        return pieces.map { piece ->
            translateText(
                text = piece,
                sl = slCode,
                tl = tlCode,
                contactEmail = contactEmail,
                okHttpClient = okHttpClient,
                endpointUrl = endpointUrl,
            )
        }.joinToString(" ").trim()
    }

    override fun close() = Unit

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.mymemory.translated.net/get"
        const val MYMEMORY_MAX_QUERY_CHARS = 450
        const val MYMEMORY_MAX_BATCH_ITEMS = 6
        private const val REQUEST_SPACING_MS = 350L
        private const val DEFAULT_QUOTA_COOLDOWN_MS = 5 * 60_000L
        private const val MAX_QUOTA_COOLDOWN_MS = 15 * 60_000L
        private val rateMutex = Mutex()
        private var lastRequestAtMs = 0L

        @Volatile
        private var quotaBlockedUntilMs = 0L

        internal fun resetCircuitBreakerForTest() {
            quotaBlockedUntilMs = 0L
        }

        internal suspend fun translateText(
            text: String,
            sl: String,
            tl: String,
            contactEmail: String = "",
            okHttpClient: OkHttpClient = TranslationNetworkHelper.sharedClient,
            endpointUrl: String = DEFAULT_ENDPOINT,
        ): String {
            val cleanText = text.trim()
            if (cleanText.isEmpty()) return ""
            val nowPre = System.currentTimeMillis()
            if (nowPre < quotaBlockedUntilMs) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.MYMEMORY,
                    category = TranslationFailureCategory.QUOTA_EXHAUSTED,
                    retryable = false,
                    message = "MyMemory em pausa temporária após limite 429/cota.",
                    statusCode = 429,
                )
            }
            return rateMutex.withLock {
                val now = System.currentTimeMillis()
                if (now < quotaBlockedUntilMs) {
                    throw TranslationProviderException(
                        provider = TranslationProviderId.MYMEMORY,
                        category = TranslationFailureCategory.QUOTA_EXHAUSTED,
                        retryable = false,
                        message = "MyMemory em pausa temporária após limite 429/cota.",
                        statusCode = 429,
                    )
                }
                val waitMs = lastRequestAtMs + REQUEST_SPACING_MS - now
                if (waitMs > 0L) delay(waitMs)
                lastRequestAtMs = System.currentTimeMillis()

                val encodedQ = URLEncoder.encode(cleanText, "UTF-8")
                val encodedPair = URLEncoder.encode("$sl|$tl", "UTF-8")
                val emailParam = contactEmail.trim()
                    .takeIf { it.contains('@') }
                    ?.let { "&de=${URLEncoder.encode(it, "UTF-8")}" }
                    .orEmpty()
                val url = "$endpointUrl?q=$encodedQ&langpair=$encodedPair&mt=1$emailParam"
                val request = Request.Builder().url(url).get().build()
                val response = okHttpClient.newCall(request).await()
                val body = response.use { res ->
                    val rawBody = res.body?.string().orEmpty()
                    if (res.code == 429) {
                        val retryAfterSec = res.header("Retry-After")?.trim()?.toLongOrNull()
                        val cooldown = retryAfterSec
                            ?.let { (it * 1000L).coerceIn(30_000L, MAX_QUOTA_COOLDOWN_MS) }
                            ?: DEFAULT_QUOTA_COOLDOWN_MS
                        quotaBlockedUntilMs = System.currentTimeMillis() + cooldown
                        throw TranslationProviderFailureMapper.fromHttp(
                            provider = TranslationProviderId.MYMEMORY,
                            statusCode = 429,
                            responseBody = rawBody,
                            retryAfterHeader = res.header("Retry-After"),
                        )
                    }
                    if (!res.isSuccessful) {
                        throw TranslationProviderFailureMapper.fromHttp(
                            provider = TranslationProviderId.MYMEMORY,
                            statusCode = res.code,
                            responseBody = rawBody,
                            retryAfterHeader = res.header("Retry-After"),
                        )
                    }
                    rawBody
                }
                try {
                    parseMyMemoryResponse(body)
                } catch (err: TranslationProviderException) {
                    if (err.category == TranslationFailureCategory.QUOTA_EXHAUSTED || err.statusCode == 429) {
                        quotaBlockedUntilMs = System.currentTimeMillis() + DEFAULT_QUOTA_COOLDOWN_MS
                    }
                    throw err
                }
            }
        }

        internal fun parseMyMemoryResponse(responseBody: String): String {
            val root = JSONObject(responseBody)
            val status = root.optInt("responseStatus", 200)
            val quotaFinished = root.optBoolean("quotaFinished", false)
            if (status == 429 || quotaFinished) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.MYMEMORY,
                    category = if (quotaFinished) TranslationFailureCategory.QUOTA_EXHAUSTED else TranslationFailureCategory.RATE_LIMIT,
                    retryable = !quotaFinished,
                    message = "MyMemory atingiu o limite diário gratuito.",
                    statusCode = 429,
                )
            }
            if (status !in 200..299) {
                throw TranslationProviderFailureMapper.fromHttp(
                    provider = TranslationProviderId.MYMEMORY,
                    statusCode = status,
                    responseBody = root.optString("responseDetails", ""),
                )
            }
            val translated = root.optJSONObject("responseData")
                ?.optString("translatedText", "")
                .orEmpty()
                .trim()
            if (translated.isBlank() || translated.startsWith("MYMEMORY WARNING:", ignoreCase = true)) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.MYMEMORY,
                    category = TranslationFailureCategory.QUOTA_EXHAUSTED,
                    retryable = false,
                    message = "MyMemory atingiu a cota gratuita diária.",
                )
            }
            return translated
        }

        internal fun toMyMemorySourceCode(code: String): String {
            val clean = code.trim().lowercase()
            return when {
                clean.isBlank() || clean == "auto" -> "Autodetect"
                clean == "zh" || clean == "zh-cn" || clean == "zh-hans" -> "zh-CN"
                clean == "zh-tw" || clean == "zh-hant" -> "zh-TW"
                else -> clean.substringBefore('-')
            }
        }

        internal fun toMyMemoryTargetCode(toLang: TextTranslatorLanguage): String {
            return when (toLang) {
                TextTranslatorLanguage.PORTUGUESE -> "pt-BR"
                TextTranslatorLanguage.CHINESESIM -> "zh-CN"
                TextTranslatorLanguage.CHINESETRAD -> "zh-TW"
                else -> toLang.translationApiCode()
            }
        }

        internal fun toMyMemoryTargetTag(tl: String): String {
            val clean = tl.trim().lowercase()
            return when {
                clean == "pt" || clean == "pt-br" -> "pt-BR"
                clean == "zh" || clean == "zh-cn" || clean == "zh-hans" -> "zh-CN"
                clean == "zh-tw" || clean == "zh-hant" -> "zh-TW"
                else -> clean.substringBefore('-')
            }
        }

        private fun splitOverlongText(text: String, maxChars: Int): List<String> {
            val out = mutableListOf<String>()
            var remaining = text.trim()
            while (remaining.length > maxChars) {
                val cut = remaining.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 3 } ?: maxChars
                out += remaining.substring(0, cut).trim()
                remaining = remaining.substring(cut).trim()
            }
            if (remaining.isNotEmpty()) out += remaining
            return out
        }
    }
}
