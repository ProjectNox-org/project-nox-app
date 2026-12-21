package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException

/**
 * Third independent free Google Translate pool (`client=at`, AndroidTranslate User-Agent)
 * used as fallback in [MegaTranslator] when `clients5` and `gtx` are rate-limited or degraded.
 */
class GoogleAndroidAtTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val okHttpClient: OkHttpClient = TranslationNetworkHelper.googleClient,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
) : TextTranslator {

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val blocks = pages.values.flatMap { it.blocks }
        if (blocks.isEmpty()) return

        val normalizedSources = blocks.map { normalizeOcrText(it.text) }
        val uniqueSources = ArrayList<String>()
        val sourceToIdx = LinkedHashMap<String, Int>()
        val blockToIdx = IntArray(blocks.size) { -1 }

        for (i in blocks.indices) {
            val src = normalizedSources[i]
            if (src.none(Char::isLetter)) {
                blocks[i].translation = src
                continue
            }
            val existing = sourceToIdx[src]
            if (existing != null) {
                blockToIdx[i] = existing
            } else {
                val uIdx = uniqueSources.size
                sourceToIdx[src] = uIdx
                uniqueSources += src
                blockToIdx[i] = uIdx
            }
        }
        if (uniqueSources.isEmpty()) return

        val sl = fromLang.code
        val tl = toLang.googleTranslateCode()
        val translatedUnique = Array(uniqueSources.size) { "" }
        val chunks = buildMachineTranslationChunks(
            texts = uniqueSources,
            maxCharacters = MAX_CHARS_PER_CHUNK,
            maxItems = MAX_ITEMS_PER_CHUNK,
        )

        for (chunk in chunks) {
            val joined = chunk.joinToString("\n\n") { "⟦${it.index}⟧ ${it.value}" }
            val rawOut = executePost(sl, tl, joined)
            val parsed = parseBracketMarkers(rawOut, chunk)
            if (parsed != null) {
                parsed.forEach { (idx, value) -> translatedUnique[idx] = value }
            } else {
                // Single-item clean fallback inside the same pool avoids corrupting indexes.
                for (item in chunk) {
                    translatedUnique[item.index] = executePost(sl, tl, item.value).trim()
                }
            }
        }

        for (i in blocks.indices) {
            val uIdx = blockToIdx[i]
            if (uIdx >= 0) {
                blocks[i].translation = postEditMachineTranslation(
                    sourceText = normalizedSources[i],
                    translatedText = translatedUnique[uIdx],
                    targetLanguage = toLang,
                )
            }
        }
    }

    private suspend fun executePost(sl: String, tl: String, text: String): String {
        val url = endpointBaseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("client", "at")
            .addQueryParameter("dt", "t")
            .addQueryParameter("sl", sl)
            .addQueryParameter("tl", tl)
            .build()
        val form = FormBody.Builder()
            .add("q", text)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ANDROID_TRANSLATE_UA)
            .post(form)
            .build()
        val response = try {
            okHttpClient.newCall(request).await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            throw TranslationProviderFailureMapper.fromThrowable(TranslationProviderId.GOOGLE, err)
        }
        response.use { resp ->
            if (resp.code == 429) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.GOOGLE,
                    category = TranslationFailureCategory.RATE_LIMIT,
                    retryable = true,
                    statusCode = 429,
                    message = "google_at HTTP 429",
                    retryAfterSeconds = resp.header("Retry-After")?.toLongOrNull(),
                )
            }
            if (!resp.isSuccessful) {
                throw TranslationProviderException(
                    provider = TranslationProviderId.GOOGLE,
                    category = if (resp.code == 403) TranslationFailureCategory.FORBIDDEN_OR_BLOCKED else TranslationFailureCategory.SERVER,
                    retryable = resp.code >= 500,
                    statusCode = resp.code,
                    message = "google_at HTTP ${resp.code}",
                )
            }
            val arr = JSONArray(resp.body.string())
            val segs = arr.optJSONArray(0) ?: throw IOException("google_at missing segment array")
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                val seg = segs.optJSONArray(i) ?: continue
                sb.append(seg.optString(0, ""))
            }
            return sb.toString()
        }
    }

    override fun close() = Unit

    companion object {
        const val DEFAULT_ENDPOINT = "https://translate.googleapis.com/translate_a/single"
        const val PROVIDER_ID = "google_at"
        private const val MAX_CHARS_PER_CHUNK = 2_400
        private const val MAX_ITEMS_PER_CHUNK = 12
        private const val ANDROID_TRANSLATE_UA =
            "AndroidTranslate/5.3.0.RC02.130475354-53000263 5.1 phone TRANSLATE_OPM5_TEST_1"

        private val markerRegex = Regex("""⟦\s*(\d+)\s*⟧""")

        internal fun parseBracketMarkers(
            output: String,
            expected: List<IndexedValue<String>>,
        ): Map<Int, String>? {
            val matches = markerRegex.findAll(output).toList()
            if (matches.size != expected.size) return null
            val out = LinkedHashMap<Int, String>(expected.size)
            matches.forEachIndexed { pos, m ->
                val actualIdx = m.groupValues[1].toIntOrNull() ?: return null
                if (actualIdx != expected[pos].index) return null
                val start = m.range.last + 1
                val end = matches.getOrNull(pos + 1)?.range?.first ?: output.length
                val value = output.substring(start, end).trim()
                if (value.isBlank()) return null
                out[actualIdx] = value
            }
            return out
        }
    }
}
