package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException

/**
 * Free native-batch Google Translate endpoint (`clients5.google.com/translate_a/t?client=dict-chrome-ex`).
 *
 * Uses **GET** with repeated `&q=` query parameters (POST triggers HTTP 429 on this host),
 * returning an exact 1-to-1 JSON array with zero synthetic delimiter markers.
 * This eliminates delimiter drift and produces substantially more natural PT-BR comic dialogue
 * while translating an entire page in ~1.7s.
 */
class GoogleClients5BatchTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val okHttpClient: OkHttpClient = TranslationNetworkHelper.googleClient,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
) : TextTranslator {

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val blocks = pages.values.flatMap { it.blocks }
        if (blocks.isEmpty()) return

        val normalizedSources = blocks.map { normalizeOcrText(it.text) }
        val uniqueSources = ArrayList<String>()
        val sourceToUniqueIdx = LinkedHashMap<String, Int>()
        val blockToUniqueIdx = IntArray(blocks.size) { -1 }

        for (i in blocks.indices) {
            val src = normalizedSources[i]
            if (src.none(Char::isLetter)) {
                blocks[i].translation = src
                continue
            }
            val existing = sourceToUniqueIdx[src]
            if (existing != null) {
                blockToUniqueIdx[i] = existing
            } else {
                val uIdx = uniqueSources.size
                sourceToUniqueIdx[src] = uIdx
                uniqueSources += src
                blockToUniqueIdx[i] = uIdx
            }
        }
        if (uniqueSources.isEmpty()) return

        val sl = fromLang.code
        val tl = toLang.googleTranslateCode()
        val translatedUnique = Array(uniqueSources.size) { "" }
        val chunks = buildUrlSafeChunks(uniqueSources, MAX_ITEMS_PER_CHUNK, MAX_URL_CHARS)

        for (chunk in chunks) {
            val results = executeGetBatch(sl, tl, chunk.map { it.value })
            if (results.size != chunk.size) {
                throw IOException("clients5 batch size mismatch: expected=${chunk.size} actual=${results.size}")
            }
            chunk.forEachIndexed { pos, item ->
                val raw = results[pos].trim()
                if (raw.isBlank()) {
                    throw IOException("clients5 returned blank translation for item ${item.index}")
                }
                translatedUnique[item.index] = raw
            }
        }

        for (i in blocks.indices) {
            val uIdx = blockToUniqueIdx[i]
            if (uIdx >= 0) {
                blocks[i].translation = postEditMachineTranslation(
                    sourceText = normalizedSources[i],
                    translatedText = translatedUnique[uIdx],
                    targetLanguage = toLang,
                )
            }
        }
    }

    private suspend fun executeGetBatch(
        sl: String,
        tl: String,
        items: List<String>,
    ): List<String> {
        val urlBuilder = endpointUrl.toHttpUrl().newBuilder()
            .addQueryParameter("client", "dict-chrome-ex")
            .addQueryParameter("sl", sl)
            .addQueryParameter("tl", tl)
        items.forEach { urlBuilder.addQueryParameter("q", it) }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", CHROME_UA)
            .header("Accept", "application/json,text/plain,*/*")
            .get()
            .build()

        val response = try {
            okHttpClient.newCall(request).await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            throw TranslationProviderFailureMapper.fromThrowable(TranslationProviderId.GOOGLE, err)
        }

        response.use { resp ->
            val code = resp.code
            if (code == 429) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.GOOGLE,
                    category = TranslationFailureCategory.RATE_LIMIT,
                    retryable = true,
                    statusCode = 429,
                    message = "clients5 HTTP 429",
                    retryAfterSeconds = resp.header("Retry-After")?.toLongOrNull(),
                )
            }
            if (!resp.isSuccessful) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.GOOGLE,
                    category = if (code == 403) TranslationFailureCategory.FORBIDDEN_OR_BLOCKED else TranslationFailureCategory.SERVER,
                    retryable = code >= 500,
                    statusCode = code,
                    message = "clients5 HTTP $code",
                )
            }
            val body = resp.body.string()
            return parseBatchJson(body, items.size)
        }
    }

    override fun close() = Unit

    companion object {
        const val DEFAULT_ENDPOINT = "https://clients5.google.com/translate_a/t"
        const val PROVIDER_ID = "google_clients5"
        internal const val MAX_ITEMS_PER_CHUNK = 12
        internal const val MAX_URL_CHARS = 3_400
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        internal fun buildUrlSafeChunks(
            texts: List<String>,
            maxItems: Int = MAX_ITEMS_PER_CHUNK,
            maxUrlChars: Int = MAX_URL_CHARS,
        ): List<List<IndexedValue<String>>> {
            val chunks = ArrayList<List<IndexedValue<String>>>()
            var current = ArrayList<IndexedValue<String>>()
            var estLen = 96
            texts.forEachIndexed { idx, txt ->
                // Conservative UTF-8 percent-encoding estimate (up to 3x for non-ASCII + "&q=").
                val itemEst = txt.length * 3 + 4
                if (current.isNotEmpty() && (current.size >= maxItems || estLen + itemEst > maxUrlChars)) {
                    chunks += current
                    current = ArrayList()
                    estLen = 96
                }
                current += IndexedValue(idx, txt)
                estLen += itemEst
            }
            if (current.isNotEmpty()) chunks += current
            return chunks
        }

        internal fun parseBatchJson(body: String, expectedCount: Int): List<String> {
            val arr = try {
                JSONArray(body.trim())
            } catch (err: JSONException) {
                throw IOException("Invalid clients5 JSON payload", err)
            }
            if (expectedCount == 1 && arr.length() == 1 && arr.optJSONArray(0) == null) {
                val first = arr.optString(0, "").trim()
                return listOf(first)
            }
            if (arr.length() != expectedCount) {
                throw IOException("Unexpected clients5 JSON length: expected=$expectedCount got=${arr.length()}")
            }
            val out = ArrayList<String>(expectedCount)
            for (i in 0 until arr.length()) {
                val nested = arr.optJSONArray(i)
                val value = when {
                    nested != null -> nested.optString(0, "")
                    else -> arr.optString(i, "")
                }.trim()
                out += value
            }
            return out
        }
    }
}
