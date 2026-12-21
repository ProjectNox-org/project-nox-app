package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * Free Google Chrome Dict dictionary-JSON translator (`clients5.google.com/translate_a/single?dj=1&dt=t&client=dict-chrome-ex`).
 * Provides an independent parser/endpoint layer inside the Ultra Tradução free hybrid cascade
 * with strict HTTP timeout handling, circuit-breaker reporting, and post-editing.
 */
class GoogleWebDictTranslator(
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

        val sl = fromLang.code.lowercase()
        val tl = toLang.googleTranslateCode()

        val normalized = blocks.map { normalizeOcrText(it.text) }
        val uniqueIdxByText = LinkedHashMap<String, Int>()
        val uniqueTexts = ArrayList<String>()
        val blockToUnique = IntArray(blocks.size) { -1 }

        for (i in blocks.indices) {
            val src = normalized[i]
            if (src.none(Char::isLetter)) {
                blocks[i].translation = src
                continue
            }
            val existing = uniqueIdxByText[src]
            if (existing != null) {
                blockToUnique[i] = existing
            } else {
                val u = uniqueTexts.size
                uniqueIdxByText[src] = u
                uniqueTexts += src
                blockToUnique[i] = u
            }
        }
        if (uniqueTexts.isEmpty()) return

        val delimiter = "\n\n<<<NOXSEP>>>\n\n"
        val translatedUnique = Array(uniqueTexts.size) { "" }
        val chunks = buildChunks(uniqueTexts, MAX_ITEMS_PER_CHUNK, MAX_CHUNK_CHARS)

        for (chunk in chunks) {
            if (chunk.size == 1) {
                val raw = executeSingle(sl, tl, chunk.single().value)
                if (raw.isBlank()) throw IOException("google_web_dict returned blank translation")
                translatedUnique[chunk.single().index] = raw
            } else {
                val joined = chunk.joinToString(delimiter) { it.value }
                val rawJoined = executeSingle(sl, tl, joined)
                val parts = rawJoined.split(SEP_REGEX).map { it.trim() }
                if (parts.size == chunk.size && parts.all { it.isNotBlank() }) {
                    chunk.forEachIndexed { pos, item ->
                        translatedUnique[item.index] = parts[pos]
                    }
                } else {
                    for (item in chunk) {
                        val single = executeSingle(sl, tl, item.value)
                        if (single.isBlank()) throw IOException("google_web_dict returned blank item translation")
                        translatedUnique[item.index] = single
                    }
                }
            }
        }

        for (i in blocks.indices) {
            val u = blockToUnique[i]
            if (u >= 0) {
                blocks[i].translation = postEditMachineTranslation(
                    sourceText = normalized[i],
                    translatedText = translatedUnique[u],
                    targetLanguage = toLang,
                )
            }
        }
    }

    private suspend fun executeSingle(sl: String, tl: String, text: String): String {
        val url = endpointUrl.toHttpUrl().newBuilder()
            .addQueryParameter("dj", "1")
            .addQueryParameter("dt", "t")
            .addQueryParameter("client", "dict-chrome-ex")
            .addQueryParameter("sl", sl)
            .addQueryParameter("tl", tl)
            .addQueryParameter("q", text)
            .build()
        val request = Request.Builder()
            .url(url)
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
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw TranslationProviderFailureMapper.fromHttp(
                    TranslationProviderId.GOOGLE,
                    code,
                    body,
                    resp.header("Retry-After"),
                )
            }
            return parseDj1Json(body)
        }
    }

    override fun close() = Unit

    companion object {
        const val PROVIDER_ID = "google_web_dict"
        private const val DEFAULT_ENDPOINT = "https://clients5.google.com/translate_a/single"
        private const val MAX_ITEMS_PER_CHUNK = 18
        private const val MAX_CHUNK_CHARS = 1_100
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val SEP_REGEX = Regex("""\s*<<<\s*NOXSEP\s*>>>\s*""", RegexOption.IGNORE_CASE)

        internal fun parseDj1Json(body: String): String {
            val root = try {
                JSONObject(body.trim())
            } catch (err: Throwable) {
                throw IOException("Invalid google_web_dict dj=1 JSON payload", err)
            }
            val sentences = root.optJSONArray("sentences") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                val seg = sentences.optJSONObject(i)?.optString("trans").orEmpty()
                sb.append(seg)
            }
            return sb.toString().trim()
        }

        private fun buildChunks(
            texts: List<String>,
            maxItems: Int,
            maxChars: Int,
        ): List<List<IndexedValue<String>>> {
            val out = ArrayList<List<IndexedValue<String>>>()
            var cur = ArrayList<IndexedValue<String>>()
            var len = 0
            texts.forEachIndexed { idx, txt ->
                if (cur.isNotEmpty() && (cur.size >= maxItems || len + txt.length + 18 > maxChars)) {
                    out += cur
                    cur = ArrayList()
                    len = 0
                }
                cur += IndexedValue(idx, txt)
                len += txt.length + 18
            }
            if (cur.isNotEmpty()) out += cur
            return out
        }
    }
}
