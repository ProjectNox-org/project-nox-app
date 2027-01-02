package eu.kanade.tachiyomi.extension.novel

import android.os.Looper
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsRuntime
import eu.kanade.tachiyomi.extension.novel.runtime.NovelNativeApi
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import eu.kanade.tachiyomi.source.online.HttpSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

private const val ASYNC_DEADLINE_MS = 45_000L

class NovelWebViewChallengeException(
    message: String,
    val challengeUrl: String,
) : java.io.IOException(message)

internal fun resolveAbsoluteChallengeUrl(baseUrl: String, relativeOrAbs: String): String {
    val base = baseUrl.trim()
    val target = relativeOrAbs.trim()
    if (target.isBlank()) return base
    if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
        return target
    }
    if (target.startsWith("//")) return "https:$target"
    if (base.isBlank()) return target
    return runCatching { java.net.URI(base).resolve(target).toString() }
        .getOrElse { "${base.trimEnd('/')}/${target.trimStart('/')}" }
}

internal fun isWebViewChallengeError(message: String?): Boolean {
    if (message.isNullOrBlank()) return false
    val lower = message.lowercase()
    val directMarkers = listOf(
        "cloudflare",
        "x-antibot",
        "cf-mitigated",
        "open in webview",
        "ddp-desafio",
        "turnstile",
        "challenge verification",
        "só um instante",
        "just a moment",
    )
    if (directMarkers.any { lower.contains(it) }) return true
    val hasChallengeStatus = lower.contains("403") || lower.contains("503")
    if (hasChallengeStatus) {
        val statusMarkers = listOf("challenge", "antibot", "anti-bot", "webview", "cloudflare", "ddp-desafio", "turnstile")
        if (statusMarkers.any { lower.contains(it) }) return true
    }
    return false
}

class NovelSourceWrapper(
    val plugin: NovelPlugin,
    val localPath: String,
) : HttpSource(), INovelSource {

    override val id: Long = generateId(plugin.id, plugin.lang)
    override val name: String = plugin.name
    override val lang: String = plugin.lang
    override val supportsLatest: Boolean = true
    override val baseUrl: String get() = plugin.site.ifBlank { "https://google.com" }

    private data class NovelFilterOption(val label: String, val value: String)
    private data class NovelFilterSchema(
        val key: String,
        val label: String,
        val type: String,
        val defaultValue: String,
        val defaultList: List<String> = emptyList(),
        val defaultBool: Boolean = false,
        val options: List<NovelFilterOption> = emptyList(),
    )

    private class NovelSelectFilter(
        val key: String,
        name: String,
        val optionDefs: List<NovelFilterOption>,
        defaultIdx: Int,
    ) : Filter.Select<String>(name, optionDefs.map { it.label }.toTypedArray(), defaultIdx)

    private class NovelTextFilter(
        val key: String,
        name: String,
        defaultVal: String,
    ) : Filter.Text(name, defaultVal)

    private class NovelSwitchFilter(
        val key: String,
        name: String,
        defaultVal: Boolean,
    ) : Filter.CheckBox(name, defaultVal)

    private class NovelCheckOption(
        val optionValue: String,
        name: String,
        state: Boolean = false,
    ) : Filter.CheckBox(name, state)

    private class NovelCheckGroupFilter(
        val key: String,
        name: String,
        items: List<Filter.CheckBox>,
    ) : Filter.Group<Filter.CheckBox>(name, items)

    private class NovelTriOption(
        val optionValue: String,
        name: String,
        state: Int = STATE_IGNORE,
    ) : Filter.TriState(name, state)

    private class NovelTriGroupFilter(
        val key: String,
        name: String,
        items: List<Filter.TriState>,
    ) : Filter.Group<Filter.TriState>(name, items)

    @Volatile
    private var cachedFilterSchema: List<NovelFilterSchema>? = null

    private fun extractFilterSchemaFromRuntime(runtime: NovelJsRuntime): List<NovelFilterSchema> {
        val rawJson = runCatching {
            runtime.evaluate(
                """
                (function() {
                    var p = module.exports.default || module.exports;
                    var f = (p && p.filters) ? p.filters : {};
                    var out = [];
                    for (var k in f) {
                        if (!Object.prototype.hasOwnProperty.call(f, k)) continue;
                        var item = f[k] || {};
                        out.push({
                            key: String(k),
                            label: String(item.label || k),
                            type: String(item.type || "Text"),
                            value: item.value == null ? "" : item.value,
                            options: Array.isArray(item.options) ? item.options.map(function(o) {
                                return { label: String((o && o.label) || o || ""), value: String((o && o.value != null) ? o.value : (o && o.label) || o || "") };
                            }) : []
                        });
                    }
                    return JSON.stringify(out);
                })()
                """.trimIndent(),
                fileName = "${plugin.id}_filters.js",
                timeoutMs = 4_000L,
            )?.toString()
        }.getOrNull() ?: return emptyList()

        val parsed = runCatching { Json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptyList()
        return parsed.mapNotNull { elem ->
            val obj = (elem as? JsonObject) ?: return@mapNotNull null
            val key = obj["key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { key }
            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val valElem = obj["value"]
            val defStr = (valElem as? JsonPrimitive)?.contentOrNull.orEmpty()
            val defBool = (valElem as? JsonPrimitive)?.booleanOrNull ?: defStr.equals("true", ignoreCase = true)
            val defList = (valElem as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val opts = (obj["options"] as? JsonArray)?.mapNotNull { optEl ->
                val oObj = (optEl as? JsonObject) ?: return@mapNotNull null
                val oLbl = oObj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val oVal = oObj["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (oLbl.isBlank() && oVal.isBlank()) null
                else NovelFilterOption(label = oLbl.ifBlank { oVal }, value = oVal.ifBlank { oLbl })
            }.orEmpty()
            NovelFilterSchema(
                key = key,
                label = label,
                type = type,
                defaultValue = defStr,
                defaultList = defList,
                defaultBool = defBool,
                options = opts,
            )
        }
    }

    private fun buildFilterList(schema: List<NovelFilterSchema>): FilterList {
        if (schema.isEmpty()) return FilterList(emptyList())
        val out = schema.mapNotNull { def ->
            when {
                def.type.equals("Picker", ignoreCase = true) && def.options.isNotEmpty() -> {
                    val idx = def.options.indexOfFirst { it.value == def.defaultValue }.coerceAtLeast(0)
                    NovelSelectFilter(def.key, def.label, def.options, idx)
                }
                def.type.equals("Checkbox", ignoreCase = true) && def.options.isNotEmpty() -> {
                    val checkedSet = def.defaultList.toSet()
                    NovelCheckGroupFilter(
                        key = def.key,
                        name = def.label,
                        items = def.options.map { NovelCheckOption(it.value, it.label, it.value in checkedSet) },
                    )
                }
                def.type.equals("XCheckbox", ignoreCase = true) && def.options.isNotEmpty() -> {
                    NovelTriGroupFilter(
                        key = def.key,
                        name = def.label,
                        items = def.options.map { NovelTriOption(it.value, it.label) },
                    )
                }
                def.type.equals("Switch", ignoreCase = true) -> {
                    NovelSwitchFilter(def.key, def.label, def.defaultBool)
                }
                else -> NovelTextFilter(def.key, def.label, def.defaultValue)
            }
        }
        return FilterList(out)
    }

    override fun getFilterList(): FilterList {
        cachedFilterSchema?.let { return buildFilterList(it) }
        // Avoid running synchronous QuickJS startup on the UI main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return FilterList(emptyList())
        }
        val schema = runCatching {
            runInJs { cachedFilterSchema ?: emptyList() }
        }.getOrDefault(emptyList())
        return buildFilterList(schema)
    }

    override fun getHomeUrl(): String = plugin.site.ifBlank { baseUrl }

    override fun getMangaUrl(manga: SManga): String {
        if (manga.url.startsWith("http://") || manga.url.startsWith("https://")) {
            return manga.url
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = manga.url.trimStart('/')
        return "$cleanBase/$cleanPath"
    }

    override fun getChapterUrl(chapter: SChapter): String {
        if (chapter.url.startsWith("http://") || chapter.url.startsWith("https://")) {
            return chapter.url
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = chapter.url.trimStart('/')
        return "$cleanBase/$cleanPath"
    }

    private fun escapeJsString(input: String): String {
        return input
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
    }

    private fun evaluateAsyncMethod(runtime: NovelJsRuntime, methodCall: String): String {
        val startScript = """
            var __asyncState = { result: null, error: null, done: false };
            try {
                var __promise = $methodCall;
                if (__promise && typeof __promise.then === 'function') {
                    __promise.then(function(res) {
                        __asyncState.result = res;
                        __asyncState.done = true;
                    }, function(err) {
                        var stack = (err && err.stack) ? String(err.stack) : "";
                        var msg = (err && err.message) ? String(err.message) : String(err);
                        __asyncState.error = stack ? (msg + "\n" + stack) : msg;
                        __asyncState.done = true;
                    });
                    var __drained = 0;
                    while (!__asyncState.done && typeof __hasJobs === 'function' && __hasJobs() && __drained < 50000) {
                        __drained += __drainJobs(500);
                    }
                } else {
                    __asyncState.result = __promise;
                    __asyncState.done = true;
                }
            } catch (e) {
                var stack = (e && e.stack) ? String(e.stack) : "";
                var msg = (e && e.message) ? String(e.message) : String(e);
                __asyncState.error = stack ? (msg + "\n" + stack) : msg;
                __asyncState.done = true;
            }
            JSON.stringify({
                done: __asyncState.done,
                drained: 0,
                result: __asyncState.done ? __asyncState.result : null,
                error: __asyncState.error
            });
        """.trimIndent()

        val stepScript = """
            (function() {
                var __drained = 0;
                if (!__asyncState.done && typeof __drainJobs === 'function') {
                    while (!__asyncState.done && typeof __hasJobs === 'function' && __hasJobs() && __drained < 50000) {
                        var r = __drainJobs(500);
                        if (r <= 0) break;
                        __drained += r;
                    }
                }
                return JSON.stringify({
                    done: __asyncState.done,
                    drained: __drained,
                    result: __asyncState.done ? __asyncState.result : null,
                    error: __asyncState.error
                });
            })();
        """.trimIndent()

        val jsonParser = Injekt.get<Json>()
        var rawJson = runtime.evaluate(startScript, "novel-evaluate.js", timeoutMs = JS_TIMEOUT_MS) as? String ?: "null"
        var idleTicks = 0
        var tick = 0
        val deadline = System.currentTimeMillis() + ASYNC_DEADLINE_MS

        while (tick < MAX_ASYNC_TICKS && System.currentTimeMillis() < deadline) {
            if (rawJson == "null" || rawJson.isBlank()) return "null"
            val stateObj = jsonParser.parseToJsonElement(rawJson).jsonObject
            val isDone = stateObj["done"]?.jsonPrimitive?.booleanOrNull == true
            if (isDone) {
                val errorMsg = stateObj.optCleanString("error")
                if (!errorMsg.isNullOrBlank()) {
                    android.util.Log.e("NovelSourceWrapper", "Novel JS execution error:\n$errorMsg")
                    throw Exception(errorMsg)
                }
                val resultElem = stateObj["result"]
                return if (resultElem == null || resultElem is JsonNull) "null" else resultElem.toString()
            }
            val drained = stateObj["drained"]?.jsonPrimitive?.intOrNull ?: 0
            if (tick > 0 && drained == 0) {
                idleTicks++
                if (idleTicks >= 3) break
            } else {
                idleTicks = 0
            }
            rawJson = runtime.evaluate(stepScript, "novel-evaluate-step.js", timeoutMs = JS_TIMEOUT_MS) as? String ?: "null"
            tick++
        }

        throw Exception("Promise timed out after ${ASYNC_DEADLINE_MS / 1000}s waiting for resolution")
    }

    private fun <T> runInJs(block: (NovelJsRuntime) -> T): T {
        // A fresh QuickJS runtime is created per call because plugins may rely on
        // module-level state that a reused runtime would leak between calls. Bound
        // the number of live runtimes so a burst of source calls cannot spawn an
        // unbounded number of OS threads/native contexts at once.
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(RUNTIME_ACQUIRE_TIMEOUT_SEC)
        var acquired = false
        while (!acquired && System.nanoTime() < deadlineNs) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("Novel JS runtime acquisition interrupted")
            }
            acquired = runtimeSemaphore.tryAcquire(250, TimeUnit.MILLISECONDS)
        }
        if (!acquired) {
            throw IllegalStateException("Timed out waiting for a free novel JS runtime slot")
        }
        var runtime: NovelJsRuntime? = null
        try {
            val created = NovelJsRuntime(plugin.id, NovelNativeApi(pluginId = plugin.id))
            runtime = created
            val jsCode = File(localPath).readText()
            val setupScript = """
                var module = { exports: {} };
                var exports = module.exports;
                function __safeFilters(p) {
                    var base = (p && p.filters) ? p.filters : {};
                    var res = {};
                    for (var k in base) {
                        if (Object.prototype.hasOwnProperty.call(base, k)) res[k] = base[k];
                    }
                    var common = ["genres", "genre", "genre[]", "categories", "category", "category[]", "type", "sort", "order", "status", "tags", "tag", "tag[]"];
                    for (var i = 0; i < common.length; i++) {
                        if (!res[common[i]]) res[common[i]] = { value: "", options: [] };
                    }
                    return res;
                }
            """.trimIndent()
            runtime.evaluate(setupScript + "\n" + jsCode, localPath, timeoutMs = JS_TIMEOUT_MS)
            if (cachedFilterSchema == null) {
                cachedFilterSchema = extractFilterSchemaFromRuntime(created)
            }
            return block(created)
        } finally {
            runtime?.close()
            runtimeSemaphore.release()
        }
    }

    private fun isEndOfPageError(e: Exception): Boolean {
        val msg = e.message ?: return false
        return msg.contains("404") || msg.contains("not reach site", ignoreCase = true)
    }

    override suspend fun getPopularManga(page: Int): MangasPage = runInJs { runtime ->
        val script = """
            (function() {
                var p = module.exports.default || module.exports;
                var filters = typeof __safeFilters === 'function' ? __safeFilters(p) : ((p && p.filters) ? p.filters : {});
                return p.popularNovels($page, { showLatestNovels: false, filters: filters });
            })()
        """.trimIndent()
        try {
            val jsonStr = evaluateAsyncMethod(runtime, script)
            parseNovelsJson(jsonStr)
        } catch (e: Exception) {
            if (page > 1 && isEndOfPageError(e)) {
                MangasPage(emptyList(), hasNextPage = false)
            } else {
                throw e
            }
        }
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = runInJs { runtime ->
        val script = """
            (function() {
                var p = module.exports.default || module.exports;
                var filters = typeof __safeFilters === 'function' ? __safeFilters(p) : ((p && p.filters) ? p.filters : {});
                return p.popularNovels($page, { showLatestNovels: true, filters: filters });
            })()
        """.trimIndent()
        try {
            val jsonStr = evaluateAsyncMethod(runtime, script)
            parseNovelsJson(jsonStr)
        } catch (e: Exception) {
            if (page > 1 && isEndOfPageError(e)) {
                MangasPage(emptyList(), hasNextPage = false)
            } else {
                throw e
            }
        }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: eu.kanade.tachiyomi.source.model.FilterList): MangasPage = runInJs { runtime ->
        val escapedQuery = escapeJsString(query)
        val defaults = cachedFilterSchema?.let(::buildFilterList)
        val hasActiveFilters = filters.isNotEmpty() && (
            defaults == null ||
                eu.kanade.domain.feed.SourceFilterSerializer.hasActiveDifferences(filters, defaults)
            )
        val overridesJson = buildString {
            append("{")
            var first = true
            fun appendKey(k: String, rawValueExpr: String) {
                if (!first) append(",")
                first = false
                append("\"").append(k.replace("\\", "\\\\").replace("\"", "\\\"")).append("\":")
                append(rawValueExpr)
            }
            for (f in filters.list) {
                when (f) {
                    is NovelSelectFilter -> {
                        val v = f.optionDefs.getOrNull(f.state)?.value ?: ""
                        appendKey(f.key, JsonPrimitive(v).toString())
                    }
                    is NovelTextFilter -> appendKey(f.key, JsonPrimitive(f.state).toString())
                    is NovelSwitchFilter -> appendKey(f.key, f.state.toString())
                    is NovelCheckGroupFilter -> {
                        val vals = f.state.mapNotNull { opt ->
                            (opt as? NovelCheckOption)?.takeIf { it.state }?.optionValue
                        }
                        appendKey(f.key, JsonArray(vals.map(::JsonPrimitive)).toString())
                    }
                    is NovelTriGroupFilter -> {
                        val inc = f.state.mapNotNull { opt ->
                            (opt as? NovelTriOption)?.takeIf { it.isIncluded() }?.optionValue
                        }
                        val exc = f.state.mapNotNull { opt ->
                            (opt as? NovelTriOption)?.takeIf { it.isExcluded() }?.optionValue
                        }
                        appendKey(
                            f.key,
                            """{"include":${JsonArray(inc.map(::JsonPrimitive))},"exclude":${JsonArray(exc.map(::JsonPrimitive))}}""",
                        )
                    }
                }
            }
            append("}")
        }
        val escapedOverrides = escapeJsString(overridesJson)
        val script = """
            (function() {
                var p = module.exports.default || module.exports;
                var safeFilters = typeof __safeFilters === 'function' ? __safeFilters(p) : ((p && p.filters) ? p.filters : {});
                var overrides = JSON.parse('$escapedOverrides');
                for (var ok in overrides) {
                    if (!Object.prototype.hasOwnProperty.call(overrides, ok)) continue;
                    if (!safeFilters[ok] || typeof safeFilters[ok] !== 'object') {
                        safeFilters[ok] = { value: overrides[ok], options: [] };
                    } else {
                        safeFilters[ok] = Object.assign({}, safeFilters[ok], { value: overrides[ok] });
                    }
                }
                if (${query.isBlank()} && $hasActiveFilters) {
                    return p.popularNovels($page, { showLatestNovels: false, filters: safeFilters });
                }
                if (typeof p.searchNovels !== 'function') {
                    throw new Error('Esta extensão não suporta pesquisa');
                }
                return p.searchNovels('$escapedQuery', $page, { filters: safeFilters });
            })()
        """.trimIndent()
        try {
            val jsonStr = evaluateAsyncMethod(runtime, script)
            parseNovelsJson(jsonStr)
        } catch (e: Exception) {
            if (page > 1 && isEndOfPageError(e)) {
                MangasPage(emptyList(), hasNextPage = false)
            } else {
                throw e
            }
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        var updatedManga = manga
        var updatedChapters = chapters

        if (fetchDetails || fetchChapters) {
            runInJs { runtime ->
                val escapedUrl = escapeJsString(manga.url)
                val script = """
                    (function() {
                        var p = module.exports.default || module.exports;
                        return p.parseNovel('$escapedUrl');
                    })()
                """.trimIndent()
                val jsonStr = evaluateAsyncMethod(runtime, script)
                val json = Injekt.get<Json>().parseToJsonElement(jsonStr).jsonObject

                if (fetchDetails) {
                    updatedManga = manga.apply {
                        title = json.optCleanString("name")?.takeIf { it.isNotBlank() } ?: title
                        thumbnail_url = json.optCleanString("cover")?.takeIf { it.isNotBlank() } ?: thumbnail_url
                        author = json.optCleanString("author") ?: author
                        artist = json.optCleanString("artist") ?: artist
                        description = json.optCleanString("summary") ?: description
                        genre = parseGenresField(json["genres"])
                        status = parseNovelStatus(json.optCleanString("status"))
                    }
                }

                if (fetchChapters) {
                    val chapList = (json["chapters"] as? JsonArray) ?: JsonArray(emptyList())
                    updatedChapters = parseNovelChapters(chapList)
                }
            }
        }

        return SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return emptyList()
    }

    suspend fun getChapterText(mangaUrl: String, chapterUrl: String): String {
        return try {
            runInJs { runtime ->
                val escapedChapter = escapeJsString(chapterUrl)
                val escapedManga = escapeJsString(mangaUrl)
                val script = """
                    (function() {
                        var p = module.exports.default || module.exports;
                        return p.parseChapter('$escapedChapter', '$escapedManga');
                    })()
                """.trimIndent()
                val jsonStr = evaluateAsyncMethod(runtime, script)
                if (jsonStr == "null" || jsonStr.isBlank()) return@runInJs ""
                val json = Injekt.get<Json>().parseToJsonElement(jsonStr)
                (json as? JsonPrimitive)?.contentOrNull.orEmpty()
            }
        } catch (e: NovelWebViewChallengeException) {
            throw e
        } catch (e: Exception) {
            if (isWebViewChallengeError(e.message)) {
                throw NovelWebViewChallengeException(
                    "Verificação de segurança (Cloudflare/WebView) necessária para abrir este capítulo.",
                    resolveAbsoluteChallengeUrl(baseUrl, chapterUrl),
                )
            }
            throw e
        }
    }

    private fun parseNovelsJson(jsonStr: String): MangasPage {
        if (jsonStr == "null" || jsonStr.isEmpty()) return MangasPage(emptyList(), false)
        val json = Injekt.get<Json>().parseToJsonElement(jsonStr) as? JsonArray
            ?: return MangasPage(emptyList(), false)
        val mangas = json.mapNotNull {
            val obj = it as? JsonObject ?: return@mapNotNull null
            val path = obj.optCleanString("path").orEmpty()
            if (path.isBlank()) return@mapNotNull null
            SManga.create().apply {
                title = obj.optCleanString("name").orEmpty()
                url = path
                thumbnail_url = obj.optCleanString("cover").orEmpty()
            }
        }
        return MangasPage(mangas, mangas.isNotEmpty())
    }

    private fun JsonObject.optCleanString(key: String): String? {
        val elem = this[key] ?: return null
        if (elem is JsonNull) return null
        val primitive = elem as? JsonPrimitive ?: return null
        val content = primitive.contentOrNull ?: return null
        if (!primitive.isString && content == "null") return null
        return content
    }

    private fun parseGenresField(elem: JsonElement?): String? {
        return when (elem) {
            null, is JsonNull -> null
            is JsonPrimitive -> elem.contentOrNull
                ?.takeIf { it.isNotBlank() && (elem.isString || it != "null") }
            is JsonArray -> elem.mapNotNull { item ->
                if (item is JsonNull) null else (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.takeIf { it.isNotEmpty() }?.joinToString(", ")
            else -> null
        }
    }

    private fun parseReleaseTime(elem: JsonElement?): Long = parseNovelReleaseTime(elem)

    private fun generateId(pluginId: String, lang: String): Long {
        val key = "novel:$pluginId:$lang"
        val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray())
        return (0..7).map { bytes[it].toLong() and 0xffL shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
    }

    companion object {
        private const val JS_TIMEOUT_MS = 45_000L
        private const val MAX_ASYNC_TICKS = 500
        private const val MAX_CONCURRENT_RUNTIMES = 4
        private const val RUNTIME_ACQUIRE_TIMEOUT_SEC = 60L

        /** Bounds how many QuickJS runtimes (thread + native context) may be alive at once. */
        private val runtimeSemaphore = java.util.concurrent.Semaphore(MAX_CONCURRENT_RUNTIMES, true)
        private val PT_BR_LOCALE = Locale("pt", "BR")
        private val UTC_TIME_ZONE: TimeZone = TimeZone.getTimeZone("UTC")
        private val RELEASE_DATE_PATTERNS = listOf(
            "yyyy-MM-dd HH:mm:ss" to Locale.US,
            "yyyy/MM/dd HH:mm:ss" to Locale.US,
            "yyyy/MM/dd" to Locale.US,
            "dd/MM/yyyy HH:mm:ss" to PT_BR_LOCALE,
            "dd/MM/yyyy HH:mm" to PT_BR_LOCALE,
            "dd/MM/yyyy" to PT_BR_LOCALE,
            "dd 'de' MMMM 'de' yyyy" to PT_BR_LOCALE,
            "d 'de' MMMM 'de' yyyy" to PT_BR_LOCALE,
            "dd 'de' MMM 'de' yyyy" to PT_BR_LOCALE,
            "d 'de' MMM 'de' yyyy" to PT_BR_LOCALE,
            "dd 'de' MMMM, yyyy" to PT_BR_LOCALE,
            "MMM dd, yyyy" to Locale.US,
            "MMMM dd, yyyy" to Locale.US,
            "dd MMM yyyy" to Locale.US,
            "dd MMM yyyy" to PT_BR_LOCALE,
        )

        internal fun parseNovelStatus(raw: String?): Int {
            return when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "ongoing", "مستمرة", "publishing", "serializing",
                "em andamento", "em lançamento", "em lancamento", "publicando", "ativo", "ativa",
                -> SManga.ONGOING
                "completed", "منتهية", "finished",
                "completo", "completa", "concluído", "concluido", "concluída", "concluida", "finalizado", "finalizada",
                -> SManga.COMPLETED
                "on hiatus", "hiatus",
                "hiato", "em hiato", "pausado", "pausada",
                -> SManga.ON_HIATUS
                "cancelled", "canceled", "dropped",
                "cancelado", "cancelada", "dropado", "dropada", "abandonado", "abandonada",
                -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
        }

        internal fun parseNovelReleaseTime(elem: JsonElement?): Long {
            if (elem == null || elem is JsonNull) return 0L
            val prim = elem as? JsonPrimitive ?: return 0L
            prim.longOrNull?.let { numeric ->
                if (numeric <= 0L) return 0L
                return if (numeric < 10_000_000_000L) numeric * 1000L else numeric
            }
            val str = prim.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return 0L
            runCatching { return Instant.parse(str).toEpochMilli() }
            runCatching { return LocalDateTime.parse(str).toInstant(ZoneOffset.UTC).toEpochMilli() }
            runCatching { return LocalDate.parse(str).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
            val candidates = listOf(str, str.lowercase(PT_BR_LOCALE)).distinct()
            for ((pattern, locale) in RELEASE_DATE_PATTERNS) {
                for (candidate in candidates) {
                    runCatching {
                        val sdf = SimpleDateFormat(pattern, locale).apply {
                            isLenient = false
                            timeZone = UTC_TIME_ZONE
                        }
                        val parsed = sdf.parse(candidate)
                        if (parsed != null) return parsed.time
                    }
                }
            }
            return 0L
        }

        internal fun parseNovelChapters(chapList: JsonArray): List<SChapter> {
            // Preserve chapters with duplicate titles as long as their URLs are distinct.
            return chapList.mapNotNull { chapterObj ->
                val obj = chapterObj as? JsonObject ?: return@mapNotNull null
                val pathElem = obj["path"] as? JsonPrimitive
                val chapterPath = pathElem?.contentOrNull?.takeIf { pathElem.isString || it != "null" }.orEmpty().trim()
                if (chapterPath.isBlank()) return@mapNotNull null
                val nameElem = obj["name"] as? JsonPrimitive
                val chapName = nameElem?.contentOrNull?.takeIf { nameElem.isString || it != "null" }?.trim()
                val numElem = obj["chapterNumber"] as? JsonPrimitive
                val rawNum = numElem?.contentOrNull?.takeIf { numElem.isString || it != "null" }?.trim()?.replace(',', '.')
                val chapNum = rawNum?.toFloatOrNull()?.takeIf { it.isFinite() }
                SChapter.create().apply {
                    name = chapName?.takeIf { it.isNotBlank() } ?: "Chapter"
                    url = chapterPath
                    date_upload = parseNovelReleaseTime(obj["releaseTime"])
                    if (chapNum != null) {
                        chapter_number = chapNum
                    }
                }
            }
        }
    }
}
