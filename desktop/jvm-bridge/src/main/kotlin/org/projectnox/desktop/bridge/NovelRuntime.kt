package org.projectnox.desktop.bridge

import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import org.mozilla.javascript.*
import java.io.File
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM Light Novel JS plugin executor (LNReader / Project Nox `novel-extensoes` compatible)
 * powered by Mozilla Rhino 1.8.0 (CommonJS host + synchronous Promise + OkHttp fetch + Jsoup cheerio).
 *
 * Explicitly tags every result with `runtime: "rhino-lnreader-js"` (when the plugin's actual JS
 * methods ran) or `"jsoup-fallback"` (only when the plugin JS itself could not be evaluated), so
 * callers and reports stay 100% honest.
 */
object NovelRuntime {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(eu.kanade.tachiyomi.network.NoxDns)
            .cookieJar(eu.kanade.tachiyomi.network.DesktopCookieJar)
            .addInterceptor(eu.kanade.tachiyomi.network.UserAgentInterceptor { DEFAULT_UA })
            .addInterceptor(eu.kanade.tachiyomi.network.CloudflareInterceptor())
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36"

    private val pluginCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()

    private val storageStores = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, String>>()
    private val localStores = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, String>>()
    private val sessionStores = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, String>>()

    private fun storeDir(): File? {
        val base = System.getenv("NOX_BRIDGE_DATA_DIR")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("nox.bridge.data.dir")?.takeIf { it.isNotBlank() }
            ?: return null
        return File(base, "novel_storage").apply { mkdirs() }
    }

    private fun safeStoreKey(pluginId: String): String =
        pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

    private fun loadPersistedStore(kind: String, pluginId: String): java.util.concurrent.ConcurrentHashMap<String, String> {
        val map = java.util.concurrent.ConcurrentHashMap<String, String>()
        val dir = storeDir() ?: return map
        val f = File(dir, "${kind}_${safeStoreKey(pluginId)}.json")
        if (!f.isFile) return map
        runCatching {
            val obj = Json.parseToJsonElement(f.readText(Charsets.UTF_8)).jsonObject
            obj.forEach { (k, v) ->
                (v as? JsonPrimitive)?.contentOrNull?.let { map[k] = it }
            }
        }
        return map
    }

    private fun persistStore(kind: String, pluginId: String, map: Map<String, String>) {
        val dir = storeDir() ?: return
        runCatching {
            val f = File(dir, "${kind}_${safeStoreKey(pluginId)}.json")
            val json = buildJsonObject { map.forEach { (k, v) -> put(k, v) } }.toString()
            f.writeText(json, Charsets.UTF_8)
        }
    }

    private fun pluginMap(pluginId: String): java.util.concurrent.ConcurrentHashMap<String, String> =
        storageStores.computeIfAbsent(safeStoreKey(pluginId)) { loadPersistedStore("plugin", pluginId) }

    private fun localMap(pluginId: String): java.util.concurrent.ConcurrentHashMap<String, String> =
        localStores.computeIfAbsent(safeStoreKey(pluginId)) { loadPersistedStore("local", pluginId) }

    private fun sessionMap(pluginId: String): java.util.concurrent.ConcurrentHashMap<String, String> =
        sessionStores.computeIfAbsent(safeStoreKey(pluginId)) { java.util.concurrent.ConcurrentHashMap() }

    @JvmStatic
    fun storageGet(pluginId: String, key: String): String? = pluginMap(pluginId)[key]

    @JvmStatic
    fun storageSet(pluginId: String, key: String, value: String) {
        val m = pluginMap(pluginId); m[key] = value; persistStore("plugin", pluginId, m)
    }

    @JvmStatic
    fun storageDelete(pluginId: String, key: String) {
        val m = pluginMap(pluginId); m.remove(key); persistStore("plugin", pluginId, m)
    }

    @JvmStatic
    fun storageClear(pluginId: String) {
        val m = pluginMap(pluginId); m.clear(); persistStore("plugin", pluginId, m)
    }

    @JvmStatic
    fun storageKeys(pluginId: String): String =
        buildJsonArray { pluginMap(pluginId).keys.forEach { add(JsonPrimitive(it)) } }.toString()

    @JvmStatic
    fun localStorageGet(pluginId: String, key: String): String? = localMap(pluginId)[key]

    @JvmStatic
    fun localStorageSet(pluginId: String, key: String, value: String) {
        val m = localMap(pluginId); m[key] = value; persistStore("local", pluginId, m)
    }

    @JvmStatic
    fun localStorageDelete(pluginId: String, key: String) {
        val m = localMap(pluginId); m.remove(key); persistStore("local", pluginId, m)
    }

    @JvmStatic
    fun localStorageClear(pluginId: String) {
        val m = localMap(pluginId); m.clear(); persistStore("local", pluginId, m)
    }

    @JvmStatic
    fun sessionStorageGet(pluginId: String, key: String): String? = sessionMap(pluginId)[key]

    @JvmStatic
    fun sessionStorageSet(pluginId: String, key: String, value: String) {
        sessionMap(pluginId)[key] = value
    }

    @JvmStatic
    fun sessionStorageDelete(pluginId: String, key: String) {
        sessionMap(pluginId).remove(key)
    }

    @JvmStatic
    fun sessionStorageClear(pluginId: String) {
        sessionMap(pluginId).clear()
    }

    private fun isChallengeHtml(html: String): Boolean =
        html.contains("ddp-desafio-form", ignoreCase = true) ||
            html.contains("cf-turnstile", ignoreCase = true) ||
            html.contains("Só um instante", ignoreCase = true) ||
            html.contains("Just a moment", ignoreCase = true)

    private fun isAntibotOrHttpError(err: String?): Boolean {
        if (err.isNullOrBlank()) return false
        return err.contains("403") || err.contains("429") || err.contains("503") ||
            err.contains("Cloudflare", ignoreCase = true) ||
            err.contains("anti-bot", ignoreCase = true) ||
            err.contains("WebView", ignoreCase = true) ||
            err.contains("x-antibot", ignoreCase = true) ||
            err.contains("WEBVIEW_RPC_UNAVAILABLE", ignoreCase = true)
    }

    @JvmStatic
    fun httpFetch(url: String, method: String?, headersJson: String?, bodyStr: String?): String {
        val opts = buildJsonObject {
            put("method", (method ?: "GET").uppercase())
            if (!headersJson.isNullOrBlank()) {
                runCatching { put("headers", Json.parseToJsonElement(headersJson).jsonObject) }
            }
            if (bodyStr != null) {
                put("bodyType", "text")
                put("body", bodyStr)
            }
            put("useWebview", false)
        }.toString()
        return httpFetchWithOptions(url, opts)
    }

    @JvmStatic
    fun httpFetchBinary(url: String, optionsJson: String?): String {
        return try {
            val (req, followRedirects, timeoutMs, _) = parseRequestOptions(url, optionsJson)
            val cli = deriveClient(followRedirects, timeoutMs)
            cli.newCall(req).execute().use { resp ->
                Base64.getEncoder().encodeToString(readBodyCapped(resp, url))
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private data class ParsedFetchOpts(
        val request: Request,
        val followRedirects: Boolean,
        val timeoutMs: Long?,
        val textEncoding: String?,
        val useWebview: Boolean = false,
        val method: String = "GET",
        val headersMap: Map<String, String> = emptyMap(),
        val bodyString: String? = null,
        val referer: String? = null,
        val acceptHeader: String? = null,
    )

    private fun readBodyCapped(resp: okhttp3.Response, url: String): ByteArray {
        val body = resp.body
        val maxBytes = 8L * 1024L * 1024L
        if (body.contentLength() > maxBytes) {
            throw java.io.IOException("Response body exceeds 8 MiB limit for $url")
        }
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { inp ->
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = inp.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) throw java.io.IOException("Response body exceeds 8 MiB limit for $url")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun parseRequestOptions(url: String, optionsJson: String?): ParsedFetchOpts {
        var method = "GET"
        var hasUa = false
        var hasReferer = false
        var hasOrigin = false
        var contentType: String? = null
        var textEncoding: String? = null
        var useWebview = false
        var followRedirects = true
        var timeoutMs: Long? = null
        var referer: String? = null
        var acceptHeader: String? = null
        var bodyStr: String? = null
        var bodyType = "none"
        var formEntries: JsonArray? = null
        val headersMap = linkedMapOf<String, String>()
        val reqBuilder = Request.Builder().url(url)

        if (!optionsJson.isNullOrBlank()) {
            runCatching {
                val obj = Json.parseToJsonElement(optionsJson).jsonObject
                method = obj["method"]?.jsonPrimitive?.contentOrNull?.uppercase()?.ifBlank { "GET" } ?: "GET"
                textEncoding = obj["textEncoding"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val rawWv = obj["useWebview"]?.jsonPrimitive?.contentOrNull
                    ?: obj["useWebView"]?.jsonPrimitive?.contentOrNull
                useWebview = rawWv.equals("true", ignoreCase = true)
                if (obj["redirect"]?.jsonPrimitive?.contentOrNull.equals("manual", ignoreCase = true)) {
                    followRedirects = false
                }
                timeoutMs = obj["timeout"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it > 0.0 }?.toLong()?.coerceIn(1_000L, 60_000L)
                bodyType = obj["bodyType"]?.jsonPrimitive?.contentOrNull ?: "none"
                formEntries = obj["formEntries"] as? JsonArray
                bodyStr = obj["body"]?.jsonPrimitive?.contentOrNull

                (obj["headers"] as? JsonObject)?.forEach { (k, v) ->
                    val sv = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    if (sv.isBlank()) return@forEach
                    headersMap[k] = sv
                    reqBuilder.header(k, sv)
                    when (k.lowercase()) {
                        "user-agent" -> hasUa = true
                        "referer", "referrer" -> { hasReferer = true; referer = sv }
                        "origin" -> hasOrigin = true
                        "content-type" -> contentType = sv
                        "accept" -> acceptHeader = sv
                    }
                }
                val optRef = obj["referrer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (optRef != null && !hasReferer) {
                    reqBuilder.header("Referer", optRef)
                    headersMap["Referer"] = optRef
                    referer = optRef
                }
                val optOrigin = obj["origin"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (optOrigin != null && !hasOrigin) {
                    reqBuilder.header("Origin", optOrigin)
                    headersMap["Origin"] = optOrigin
                }
            }
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", DEFAULT_UA)
        }
        if (headersMap.keys.none { it.equals("accept", ignoreCase = true) }) {
            reqBuilder.header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        }
        if (headersMap.keys.none { it.equals("accept-language", ignoreCase = true) }) {
            reqBuilder.header("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")
        }

        val reqBody: okhttp3.RequestBody? = when {
            bodyType == "form" && formEntries != null -> {
                val fb = okhttp3.FormBody.Builder()
                val encoded = mutableListOf<String>()
                formEntries!!.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    val k = o["key"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val v = o["value"]?.jsonPrimitive?.contentOrNull ?: ""
                    fb.add(k, v)
                    encoded.add("${encodeUriSafe(k)}=${encodeUriSafe(v)}")
                }
                bodyStr = encoded.joinToString("&")
                if (contentType == null) {
                    headersMap["Content-Type"] = "application/x-www-form-urlencoded; charset=utf-8"
                }
                fb.build()
            }
            method == "POST" || method == "PUT" || method == "PATCH" -> {
                val ct = (contentType ?: "application/x-www-form-urlencoded; charset=utf-8").toMediaTypeOrNull()
                (bodyStr ?: "").toRequestBody(ct)
            }
            else -> null
        }

        if (method == "HEAD") {
            reqBuilder.head()
        } else if (method == "GET") {
            reqBuilder.get()
        } else {
            reqBuilder.method(method, reqBody ?: "".toRequestBody(null))
        }

        return ParsedFetchOpts(
            request = reqBuilder.build(),
            followRedirects = followRedirects,
            timeoutMs = timeoutMs,
            textEncoding = textEncoding,
            useWebview = useWebview,
            method = method,
            headersMap = headersMap,
            bodyString = bodyStr,
            referer = referer,
            acceptHeader = acceptHeader,
        )
    }

    private fun deriveClient(followRedirects: Boolean, timeoutMs: Long?): OkHttpClient {
        if (followRedirects && timeoutMs == null) return http
        return http.newBuilder().apply {
            if (!followRedirects) {
                followRedirects(false)
                followSslRedirects(false)
            }
            if (timeoutMs != null) {
                callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            }
        }.build()
    }

    private fun fetchViaWebViewRpc(url: String, parsed: ParsedFetchOpts): String {
        if (!android.webkit.WebViewRpcBridge.isAvailable()) {
            // Fallback honest error if running outside Tauri without WebView RPC
            return buildJsonObject {
                put("ok", false)
                put("status", 503)
                put("statusText", "WEBVIEW_RPC_UNAVAILABLE")
                put("url", url)
                put("body", "WEBVIEW_RPC_UNAVAILABLE: WebView RPC não está disponível nesta sessão.")
                put("headers", buildJsonObject { put("x-antibot", "challenge") })
                put("error", "WEBVIEW_RPC_UNAVAILABLE")
            }.toString()
        }
        val isJsonFetch = parsed.acceptHeader?.contains("application/json", ignoreCase = true) == true
        val needsInPageFetch = isJsonFetch || (parsed.method != "GET" && parsed.method != "HEAD")
        val startUrl = if (needsInPageFetch && !parsed.referer.isNullOrBlank()) parsed.referer else url
        val timeoutMs = (parsed.timeoutMs ?: 25_000L).coerceIn(3_000L, 45_000L)
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        val profileKey = android.webkit.WebViewRpcBridge.deriveProfileKey(startUrl)
        val wv = android.webkit.WebView(null)
        wv.setProfileKey(profileKey)
        val wvId = wv.instanceId
        return try {
            val navHeaders = LinkedHashMap<String, String>()
            if (!needsInPageFetch) {
                parsed.headersMap.forEach { (k, v) ->
                    if (!k.equals("cookie", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                        navHeaders[k] = v
                    }
                }
                if (!parsed.referer.isNullOrBlank() && navHeaders.keys.none { it.equals("referer", ignoreCase = true) }) {
                    navHeaders["Referer"] = parsed.referer
                }
            }
            val ua = parsed.headersMap.entries.firstOrNull { it.key.equals("user-agent", ignoreCase = true) }?.value
                ?: eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent(startUrl)
                ?: ""
            var lastError: String? = null
            val clientCb = object : android.webkit.WebViewClient() {
                override fun onReceivedError(view: android.webkit.WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    lastError = description ?: "WebView load error ($errorCode)"
                }
            }
            android.webkit.WebViewRpcBridge.loadUrl(wv, clientCb, null, wvId, profileKey, startUrl, ua, navHeaders)
            if (isCurrentRequestCancelled()) {
                return buildJsonObject {
                    put("ok", false); put("status", 0); put("statusText", "Cancelled"); put("url", url); put("body", "Request cancelled"); put("headers", buildJsonObject {})
                }.toString()
            }
            if (!lastError.isNullOrBlank()) {
                return buildJsonObject {
                    put("ok", false); put("status", 0); put("statusText", lastError!!); put("url", url); put("body", lastError!!); put("headers", buildJsonObject {})
                }.toString()
            }

            var pageUrl = startUrl
            var pageHtml = ""
            while (true) {
                if (isCurrentRequestCancelled()) {
                    return buildJsonObject {
                        put("ok", false); put("status", 0); put("statusText", "Cancelled"); put("url", url); put("body", "Request cancelled"); put("headers", buildJsonObject {})
                    }.toString()
                }
                val rawPage = android.webkit.WebViewRpcBridge.evalJs(
                    wv,
                    wvId,
                    "(function(){return JSON.stringify({url:location.href,html:document.documentElement?document.documentElement.outerHTML:''});})()",
                )
                val obj = runCatching {
                    val decoded = if (rawPage.startsWith("\"")) Json.parseToJsonElement(rawPage).jsonPrimitive.content else rawPage
                    Json.parseToJsonElement(decoded).jsonObject
                }.getOrNull()
                pageUrl = obj?.get("url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: pageUrl
                pageHtml = obj?.get("html")?.jsonPrimitive?.contentOrNull.orEmpty()
                val challenge = pageHtml.isBlank() || isChallengeHtml(pageHtml)
                if (!challenge) break
                if (System.currentTimeMillis() >= deadlineMs) {
                    return buildJsonObject {
                        put("ok", false)
                        put("status", 403)
                        put("statusText", "Challenge Timeout")
                        put("url", pageUrl)
                        put("body", pageHtml)
                        put("contentType", "text/html; charset=utf-8")
                        put("headers", buildJsonObject {
                            put("content-type", "text/html; charset=utf-8")
                            put("x-antibot", "challenge")
                        })
                    }.toString()
                }
                Thread.sleep(700L)
            }

            if (!needsInPageFetch) {
                return buildJsonObject {
                    put("ok", true)
                    put("status", 200)
                    put("statusText", "OK")
                    put("url", pageUrl)
                    put("body", pageHtml)
                    put("contentType", "text/html; charset=utf-8")
                    put("headers", buildJsonObject {
                        put("content-type", "text/html; charset=utf-8")
                    })
                }.toString()
            }

            // JSON or non-GET fetch executed in the legitimate page context (preserves same-origin cookies/UA/referer)
            val jsUrl = JsonPrimitive(url).toString()
            val jsMethod = JsonPrimitive(parsed.method).toString()
            val jsRedirect = JsonPrimitive(if (parsed.followRedirects) "follow" else "manual").toString()
            val jsHdrs = buildJsonObject {
                parsed.headersMap.forEach { (k, v) ->
                    val low = k.lowercase()
                    if (low !in setOf("user-agent", "referer", "origin", "cookie", "host", "content-length")) {
                        put(k, v)
                    }
                }
                if (isJsonFetch && parsed.headersMap.keys.none { it.equals("accept", ignoreCase = true) }) {
                    put("Accept", "application/json")
                }
            }.toString()
            val jsBody = if (parsed.bodyString != null && parsed.method != "GET" && parsed.method != "HEAD") {
                JsonPrimitive(parsed.bodyString).toString()
            } else {
                "undefined"
            }
            android.webkit.WebViewRpcBridge.evalJs(
                wv,
                wvId,
                "(function(){window.__noxWvFetch=null;var o={method:$jsMethod,credentials:'same-origin',redirect:$jsRedirect,headers:$jsHdrs};var b=$jsBody;if(b!==undefined)o.body=b;fetch($jsUrl,o).then(function(r){return r.text().then(function(t){var h={};if(r.headers&&r.headers.forEach){r.headers.forEach(function(v,k){h[String(k).toLowerCase()]=String(v);});}if(!h['content-type'])h['content-type']=r.headers.get('content-type')||'';if(!h['x-antibot']&&r.headers.get('x-antibot'))h['x-antibot']=r.headers.get('x-antibot');window.__noxWvFetch=JSON.stringify({status:r.status,url:r.url,headers:h,body:t});});}).catch(function(e){window.__noxWvFetch=JSON.stringify({status:0,url:$jsUrl,headers:{},body:String(e)});});return 'STARTED';})()",
            )
            while (System.currentTimeMillis() < deadlineMs) {
                if (isCurrentRequestCancelled()) {
                    return buildJsonObject {
                        put("ok", false); put("status", 0); put("statusText", "Cancelled"); put("url", url); put("body", "Request cancelled"); put("headers", buildJsonObject {})
                    }.toString()
                }
                val rawJson = android.webkit.WebViewRpcBridge.evalJs(wv, wvId, "window.__noxWvFetch || ''")
                val decoded = runCatching {
                    if (rawJson.startsWith("\"")) Json.parseToJsonElement(rawJson).jsonPrimitive.content else rawJson
                }.getOrDefault("")
                if (decoded.isNotBlank() && decoded != "null") {
                    val jObj = runCatching { Json.parseToJsonElement(decoded).jsonObject }.getOrNull()
                    if (jObj != null) {
                        val st = jObj["status"]?.jsonPrimitive?.intOrNull ?: jObj["status"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                        val fUrl = jObj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: url
                        val body = jObj["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val hdrObj = jObj["headers"] as? JsonObject ?: buildJsonObject {}
                        val ct = hdrObj["content-type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        return buildJsonObject {
                            put("ok", st in 200..299)
                            put("status", st)
                            put("statusText", if (st in 200..299) "OK" else "Error")
                            put("url", fUrl)
                            put("body", body)
                            put("contentType", ct)
                            put("headers", hdrObj)
                        }.toString()
                    }
                }
                Thread.sleep(250L)
            }
            buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("statusText", "WebView fetch timed out")
                put("url", url)
                put("body", "WebView fetch timed out")
                put("headers", buildJsonObject {})
            }.toString()
        } catch (e: Throwable) {
            buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("statusText", e.message ?: e.javaClass.simpleName)
                put("url", url)
                put("body", e.message ?: "")
                put("headers", buildJsonObject {})
                put("error", "${e.javaClass.simpleName}: ${e.message}")
            }.toString()
        } finally {
            runCatching { wv.destroy() }
        }
    }

    @JvmStatic
    fun httpFetchWithOptions(url: String, optionsJson: String?): String {
        return try {
            val parsed = parseRequestOptions(url, optionsJson)
            if (parsed.useWebview) {
                return fetchViaWebViewRpc(url, parsed)
            }
            val cli = deriveClient(parsed.followRedirects, parsed.timeoutMs)
            cli.newCall(parsed.request).execute().use { resp ->
                val bytes = if (parsed.method == "HEAD") ByteArray(0) else readBodyCapped(resp, url)
                val charset = parsed.textEncoding?.let {
                    runCatching { java.nio.charset.Charset.forName(it) }.getOrNull()
                } ?: resp.body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val text = String(bytes, charset)
                val finalUrl = resp.request.url.toString()
                buildJsonObject {
                    put("ok", resp.isSuccessful)
                    put("status", resp.code)
                    put("statusText", resp.message)
                    put("url", finalUrl)
                    put("body", text)
                    put("contentType", resp.header("Content-Type") ?: "")
                    put("headers", buildJsonObject {
                        resp.headers.names().forEach { name ->
                            put(name.lowercase(), resp.header(name) ?: "")
                        }
                    })
                }.toString()
            }
        } catch (e: Throwable) {
            buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("statusText", e.message ?: e.javaClass.simpleName)
                put("url", url)
                put("body", e.message ?: "")
                put("headers", buildJsonObject {})
                put("error", "${e.javaClass.simpleName}: ${e.message}")
            }.toString()
        }
    }

    @JvmStatic
    fun jsoupParse(html: String?, baseUrl: String?): Document =
        if (!baseUrl.isNullOrBlank()) Jsoup.parse(html.orEmpty(), baseUrl) else Jsoup.parse(html.orEmpty())

    @JvmStatic
    fun base64Encode(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    @JvmStatic
    fun base64Decode(s: String): String = String(Base64.getDecoder().decode(s), Charsets.UTF_8)

    @JvmStatic
    fun aesEncrypt(plain: String, key: String, iv: String?, mode: String?): String = runCatching {
        val m = (mode ?: "CBC").uppercase()
        val transform = if (m.contains("ECB")) "AES/ECB/PKCS5Padding" else "AES/CBC/PKCS5Padding"
        val cipher = javax.crypto.Cipher.getInstance(transform)
        val keyBytes = key.toByteArray(Charsets.UTF_8).let { kb ->
            when {
                kb.size == 16 || kb.size == 24 || kb.size == 32 -> kb
                kb.size < 16 -> kb.copyOf(16)
                kb.size < 24 -> kb.copyOf(24)
                else -> kb.copyOf(32)
            }
        }
        val secret = javax.crypto.spec.SecretKeySpec(keyBytes, "AES")
        if (m.contains("ECB")) {
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secret)
        } else {
            val ivBytes = (iv ?: "").toByteArray(Charsets.UTF_8).copyOf(16)
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(ivBytes))
        }
        Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }.getOrDefault("")

    @JvmStatic
    fun aesDecrypt(cipherB64: String, key: String, iv: String?, mode: String?): String = runCatching {
        val m = (mode ?: "CBC").uppercase()
        val transform = if (m.contains("ECB")) "AES/ECB/PKCS5Padding" else "AES/CBC/PKCS5Padding"
        val cipher = javax.crypto.Cipher.getInstance(transform)
        val keyBytes = key.toByteArray(Charsets.UTF_8).let { kb ->
            when {
                kb.size == 16 || kb.size == 24 || kb.size == 32 -> kb
                kb.size < 16 -> kb.copyOf(16)
                kb.size < 24 -> kb.copyOf(24)
                else -> kb.copyOf(32)
            }
        }
        val secret = javax.crypto.spec.SecretKeySpec(keyBytes, "AES")
        if (m.contains("ECB")) {
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret)
        } else {
            val ivBytes = (iv ?: "").toByteArray(Charsets.UTF_8).copyOf(16)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(ivBytes))
        }
        String(cipher.doFinal(Base64.getDecoder().decode(cipherB64)), Charsets.UTF_8)
    }.getOrDefault("")

    @JvmStatic
    fun encodeUriSafe(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    @JvmStatic
    fun decodeUriSafe(s: String): String = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun fetchUrl(url: String, method: String = "GET", headersJson: String? = null, bodyStr: String? = null): Triple<Int, String, String> {
        val raw = httpFetch(url, method, headersJson, bodyStr)
        val obj = Json.parseToJsonElement(raw).jsonObject
        val err = obj["error"]?.jsonPrimitive?.contentOrNull
        if (!err.isNullOrBlank() && (obj["status"]?.jsonPrimitive?.intOrNull ?: 0) == 0) {
            throw IllegalStateException(err)
        }
        return Triple(
            obj["status"]?.jsonPrimitive?.intOrNull ?: 0,
            obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            obj["url"]?.jsonPrimitive?.contentOrNull ?: url
        )
    }

    private fun loadPluginScript(params: JsonObject): Pair<String, String> {
        val jsPath = params["jsPath"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val jsUrl = (params["jsUrl"]?.jsonPrimitive?.contentOrNull
            ?: params["pluginUrl"]?.jsonPrimitive?.contentOrNull)?.trim().orEmpty()
        if (jsPath.isNotEmpty() && File(jsPath).isFile) {
            return File(jsPath).readText(Charsets.UTF_8) to jsPath
        }
        if (jsUrl.isNotEmpty()) {
            pluginCache[jsUrl]?.let { return it }
            val (code, text, _) = fetchUrl(jsUrl)
            if (code in 200..299 && text.isNotBlank()) {
                val pair = text to jsUrl
                pluginCache[jsUrl] = pair
                return pair
            }
            throw IllegalStateException("Falha baixando plugin JS (HTTP $code): $jsUrl")
        }
        throw IllegalArgumentException("Missing jsPath or jsUrl/pluginUrl")
    }

    private fun resolveUrl(base: String, rel: String): String {
        val r = rel.trim()
        if (r.isEmpty()) return ""
        if (r.startsWith("http://") || r.startsWith("https://")) return r
        if (r.startsWith("//")) return "https:$r"
        return runCatching { URI(base).resolve(r).toString() }.getOrElse {
            val b = base.trimEnd('/')
            if (r.startsWith("/")) "$b$r" else "$b/$r"
        }
    }

    /**
     * Evaluates an LNReader CommonJS plugin in Rhino 1.8.0 and invokes a named plugin method.
     */
    private fun evalPluginCall(script: String, scriptUrl: String, callExpr: String, pluginId: String = "default"): JsonObject {
        val cx = Context.enter()
        cx.languageVersion = Context.VERSION_ES6
        cx.isInterpretedMode = true
        cx.optimizationLevel = -1
        try {
            val scope = cx.initStandardObjects()
            ScriptableObject.putProperty(scope, "__noxJava", Context.javaToJS(this, scope))
            ScriptableObject.putProperty(scope, "__noxPluginId", pluginId)
            cx.evaluateString(scope, bootstrapLnReaderJs(), "nox-lnreader-host.js", 1, null)
            // Patch minor unsupported syntax if present in transpiled bundles (e.g. nullish/global)
            val safeScript = script
                .replace("globalThis", "this")
            cx.evaluateString(scope, safeScript, scriptUrl, 1, null)
            val raw = cx.evaluateString(scope, callExpr, "nox-lnreader-call.js", 1, null)
            val jsonStr = Context.toString(raw)
            return Json.parseToJsonElement(jsonStr).jsonObject
        } finally {
            Context.exit()
        }
    }

    private fun bootstrapLnReaderJs(): String = """
        var exports = {};
        var module = { exports: exports };
        var console = { log: function(){}, warn: function(){}, error: function(){}, debug: function(){}, info: function(){} };
        var setTimeout = function(fn) { if (typeof fn === 'function') fn(); return 0; };
        var clearTimeout = function() {};
        var setInterval = function() { return 0; };
        var clearInterval = function() {};

        // Synchronous Promise polyfill so TypeScript __awaiter/__generator runs cleanly in Rhino!
        function __NoxPromise(executor) {
          this._state = 'pending';
          this._value = undefined;
          this._thens = [];
          var self = this;
          function resolve(val) {
            if (self._state !== 'pending') return;
            if (val && typeof val.then === 'function') {
              val.then(resolve, reject);
              return;
            }
            self._state = 'fulfilled';
            self._value = val;
            self._flush();
          }
          function reject(err) {
            if (self._state !== 'pending') return;
            self._state = 'rejected';
            self._value = err;
            self._flush();
          }
          try {
            if (typeof executor === 'function') executor(resolve, reject);
          } catch (e) { reject(e); }
        }
        __NoxPromise.prototype._flush = function() {
          var q = this._thens;
          this._thens = [];
          for (var i = 0; i < q.length; i++) {
            var item = q[i];
            if (this._state === 'fulfilled') {
              if (item.onFulfilled) {
                try { item.resolve(item.onFulfilled(this._value)); } catch (e) { item.reject(e); }
              } else item.resolve(this._value);
            } else {
              if (item.onRejected) {
                try { item.resolve(item.onRejected(this._value)); } catch (e) { item.reject(e); }
              } else item.reject(this._value);
            }
          }
        };
        __NoxPromise.prototype.then = function(onFulfilled, onRejected) {
          var self = this;
          return new __NoxPromise(function(resolve, reject) {
            self._thens.push({ onFulfilled: onFulfilled, onRejected: onRejected, resolve: resolve, reject: reject });
            if (self._state !== 'pending') self._flush();
          });
        };
        __NoxPromise.prototype['catch'] = function(onRejected) { return this.then(null, onRejected); };
        __NoxPromise.prototype['finally'] = function(cb) {
          return this.then(function(v){ if (cb) cb(); return v; }, function(e){ if (cb) cb(); throw e; });
        };
        __NoxPromise.resolve = function(v) {
          if (v instanceof __NoxPromise) return v;
          return new __NoxPromise(function(res){ res(v); });
        };
        __NoxPromise.reject = function(e) { return new __NoxPromise(function(_, rej){ rej(e); }); };
        __NoxPromise.all = function(arr) {
          var out = [];
          var err = null;
          for (var i = 0; i < arr.length; i++) {
            var p = __NoxPromise.resolve(arr[i]);
            p.then(function(v){ out.push(v); }, function(e){ err = e; });
          }
          return err ? __NoxPromise.reject(err) : __NoxPromise.resolve(out);
        };
        var Promise = __NoxPromise;

        function URLSearchParams(init) {
          this._pairs = [];
          if (typeof init === 'string') {
            var s = init.charAt(0) === '?' ? init.slice(1) : init;
            if (s) {
              var parts = s.split('&');
              for (var i = 0; i < parts.length; i++) {
                var kv = parts[i].split('=');
                if (kv[0]) this._pairs.push([__noxJava.decodeUriSafe(kv[0]), __noxJava.decodeUriSafe(kv[1] || '')]);
              }
            }
          } else if (init && typeof init === 'object') {
            for (var k in init) if (Object.prototype.hasOwnProperty.call(init, k)) this._pairs.push([k, String(init[k])]);
          }
        }
        URLSearchParams.prototype.append = function(k, v) { this._pairs.push([String(k), String(v)]); };
        URLSearchParams.prototype.set = function(k, v) {
          var ks = String(k); var found = false;
          for (var i = 0; i < this._pairs.length; i++) {
            if (this._pairs[i][0] === ks) { this._pairs[i][1] = String(v); found = true; break; }
          }
          if (!found) this._pairs.push([ks, String(v)]);
        };
        URLSearchParams.prototype.get = function(k) {
          for (var i = 0; i < this._pairs.length; i++) if (this._pairs[i][0] === k) return this._pairs[i][1];
          return null;
        };
        URLSearchParams.prototype.has = function(k) { return this.get(k) !== null; };
        URLSearchParams.prototype.toString = function() {
          var out = [];
          for (var i = 0; i < this._pairs.length; i++) {
            out.push(__noxJava.encodeUriSafe(this._pairs[i][0]) + '=' + __noxJava.encodeUriSafe(this._pairs[i][1]));
          }
          return out.join('&');
        };

        function URL(u, base) {
          var s = String(u || '');
          if (s.indexOf('//') === 0) {
            var bp = base && String(base).match(/^(https?:)/i);
            s = (bp ? bp[1] : 'https:') + s;
          } else if (base && !/^https?:\/\//i.test(s)) {
            var b = String(base).replace(/\/$/, '');
            s = s.charAt(0) === '/' ? b.replace(/^(https?:\/\/[^\/]+).*$/, '$1') + s : b + '/' + s;
          }
          this.href = s;
          var m = s.match(/^(https?:)\/\/([^\/?#]+)([^?#]*)(\?[^#]*)?(#.*)?$/i);
          this.protocol = m ? m[1] : 'https:';
          this.host = m ? m[2] : '';
          this.hostname = this.host.split(':')[0];
          this.port = this.host.indexOf(':') !== -1 ? this.host.split(':')[1] : '';
          this.origin = m ? (m[1] + '//' + m[2]) : '';
          this.pathname = m ? (m[3] || '/') : '/';
          this.search = m ? (m[4] || '') : '';
          this.hash = m ? (m[5] || '') : '';
          this.searchParams = new URLSearchParams(this.search);
          this.toString = function() {
            var qs = this.searchParams.toString();
            return this.origin + this.pathname + (qs ? '?' + qs : '') + this.hash;
          };
        }

        function atob(s) { return String(__noxJava.base64Decode(String(s || ''))); }
        function btoa(s) { return String(__noxJava.base64Encode(String(s || ''))); }
        function TextEncoder() {}
        TextEncoder.prototype.encode = function(str) {
          var utf8 = unescape(encodeURIComponent(String(str == null ? '' : str)));
          var bytes = new Uint8Array(utf8.length);
          for (var i = 0; i < utf8.length; i++) bytes[i] = utf8.charCodeAt(i);
          return bytes;
        };
        function TextDecoder() {}
        TextDecoder.prototype.decode = function(arr) {
          if (!arr) return '';
          var s = '';
          for (var i = 0; i < arr.length; i++) s += String.fromCharCode(arr[i] & 0xff);
          try { return decodeURIComponent(escape(s)); } catch (_e) { return s; }
        };

        function __noxDecodeBase64ToArrayBuffer(base64) {
          if (!base64) return new ArrayBuffer(0);
          var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
          var clean = String(base64).replace(/[^A-Za-z0-9+/=]/g, '');
          var padding = 0;
          if (clean.length >= 2 && clean.slice(clean.length - 2) === '==') padding = 2;
          else if (clean.length >= 1 && clean.slice(clean.length - 1) === '=') padding = 1;
          var outLen = Math.max(0, Math.floor((clean.length * 3) / 4) - padding);
          var out = new Uint8Array(outLen);
          var idx = 0;
          for (var i = 0; i < clean.length; i += 4) {
            var c1 = chars.indexOf(clean.charAt(i));
            var c2 = chars.indexOf(clean.charAt(i + 1));
            var c3 = chars.indexOf(clean.charAt(i + 2));
            var c4 = chars.indexOf(clean.charAt(i + 3));
            if (c1 < 0 || c2 < 0) break;
            var triplet = (c1 << 18) | (c2 << 12) | ((c3 < 0 ? 0 : c3) << 6) | (c4 < 0 ? 0 : c4);
            if (idx < out.length) out[idx++] = (triplet >> 16) & 255;
            if (idx < out.length && clean.charAt(i + 2) !== '=') out[idx++] = (triplet >> 8) & 255;
            if (idx < out.length && clean.charAt(i + 3) !== '=') out[idx++] = triplet & 255;
          }
          return out.buffer;
        }
        function __noxNormalizeHeaders(raw) {
          var out = {};
          if (!raw) return out;
          if (typeof raw.forEach === 'function' && typeof raw.get === 'function') {
            raw.forEach(function(v, k) { out[String(k)] = String(v); });
            return out;
          }
          if (Array.isArray(raw)) {
            for (var i = 0; i < raw.length; i++) {
              if (raw[i] && raw[i].length >= 2) out[String(raw[i][0])] = String(raw[i][1]);
            }
            return out;
          }
          if (typeof raw === 'object') {
            for (var k in raw) {
              if (Object.prototype.hasOwnProperty.call(raw, k) && raw[k] != null) out[String(k)] = String(raw[k]);
            }
          }
          return out;
        }
        function __noxNormalizeInit(init) {
          if (!init) return { method: 'GET', headers: {}, bodyType: 'none', body: null, useWebview: false };
          var bodyType = 'none';
          var body = null;
          var formEntries = null;
          var referrer = null;
          var origin = null;
          if (init.body != null) {
            if (init.body && init.body.__formDataEntries) {
              bodyType = 'form';
              formEntries = init.body.__formDataEntries;
            } else {
              bodyType = 'text';
              body = String(init.body);
            }
          }
          if (init.referrer != null) referrer = init.referrer;
          else if (init.referer != null) referrer = init.referer;
          else if (init.Referer != null) referrer = init.Referer;
          else if (init.Referrer != null) referrer = init.Referrer;
          if (init.origin != null) origin = init.origin;
          else if (init.Origin != null) origin = init.Origin;
          var useWebview = false;
          if (init.useWebview !== undefined && init.useWebview !== null) {
            useWebview = Boolean(init.useWebview) && String(init.useWebview).toLowerCase() !== 'false';
          } else if (init.useWebView !== undefined && init.useWebView !== null) {
            useWebview = Boolean(init.useWebView) && String(init.useWebView).toLowerCase() !== 'false';
          }
          var timeoutVal = null;
          if (init.timeout != null && isFinite(Number(init.timeout)) && Number(init.timeout) > 0) {
            timeoutVal = Number(init.timeout);
          }
          return {
            method: init.method || 'GET',
            headers: __noxNormalizeHeaders(init.headers),
            bodyType: bodyType,
            body: body,
            formEntries: formEntries,
            referrer: referrer == null ? null : String(referrer),
            origin: origin == null ? null : String(origin),
            textEncoding: init.textEncoding == null ? null : String(init.textEncoding),
            redirect: init.redirect == null ? null : String(init.redirect),
            timeout: timeoutVal,
            useWebview: useWebview
          };
        }
        function __noxNormalizeFetchInput(url, options) {
          var resolvedUrl = url;
          var resolvedOptions = options;
          if (url && typeof url === 'object') {
            if (url.url != null) resolvedUrl = url.url;
            else if (url.href != null) resolvedUrl = url.href;
            if (!resolvedOptions) {
              var d = {};
              var has = false;
              var keys = ['method', 'headers', 'body', 'referrer', 'referer', 'origin', 'textEncoding', 'redirect', 'timeout', 'useWebview', 'useWebView'];
              for (var i = 0; i < keys.length; i++) {
                var k = keys[i];
                if (url[k] !== undefined && url[k] !== null) { d[k] = url[k]; has = true; }
              }
              if (has) resolvedOptions = d;
            }
          }
          if (resolvedUrl == null && resolvedOptions && typeof resolvedOptions.url === 'string') {
            resolvedUrl = resolvedOptions.url;
          }
          return { url: resolvedUrl, options: resolvedOptions };
        }
        function __noxFetch(url, init) {
          var input = __noxNormalizeFetchInput(url, init);
          if (input.url == null) return __NoxPromise.reject(new Error('fetchApi requires a URL'));
          var requestUrl = String(input.url);
          var payload = JSON.stringify(__noxNormalizeInit(input.options));
          var raw = JSON.parse(String(__noxJava.httpFetchWithOptions(requestUrl, payload)));
          if (raw.status === 0) {
            return __NoxPromise.reject(new Error('Network request failed: ' + (raw.body || raw.statusText || 'unknown error')));
          }
          var hdrs = {};
          var src = raw.headers || {};
          for (var hk in src) {
            if (Object.prototype.hasOwnProperty.call(src, hk)) hdrs[String(hk).toLowerCase()] = String(src[hk]);
          }
          if (!hdrs['content-type'] && raw.contentType) hdrs['content-type'] = String(raw.contentType);
          var cachedAb = null;
          return __NoxPromise.resolve({
            ok: (typeof raw.ok === 'boolean') ? raw.ok : (raw.status >= 200 && raw.status < 300),
            status: raw.status || 0,
            statusText: raw.statusText || '',
            url: raw.url || requestUrl,
            headers: {
              get: function(n) {
                var key = String(n || '').toLowerCase();
                return Object.prototype.hasOwnProperty.call(hdrs, key) ? hdrs[key] : null;
              },
              has: function(n) { return Object.prototype.hasOwnProperty.call(hdrs, String(n || '').toLowerCase()); }
            },
            text: function(){ return __NoxPromise.resolve(raw.body || ''); },
            json: function(){ return __NoxPromise.resolve(raw.body ? JSON.parse(raw.body) : null); },
            arrayBuffer: function(){
              if (cachedAb !== null) return __NoxPromise.resolve(cachedAb);
              var b64 = String(__noxJava.httpFetchBinary(requestUrl, payload));
              cachedAb = __noxDecodeBase64ToArrayBuffer(b64);
              return __NoxPromise.resolve(cachedAb);
            }
          });
        }
        function __noxFetchText(url, options, encoding) {
          var merged = {};
          if (options && typeof options === 'object') {
            for (var k in options) if (Object.prototype.hasOwnProperty.call(options, k)) merged[k] = options[k];
          }
          if (encoding != null) merged.textEncoding = String(encoding);
          return __noxFetch(url, merged).then(function(r){ return r.ok ? r.text() : ''; }).catch(function(){ return ''; });
        }
        function __noxFetchFile(url, options) {
          return __noxFetch(url, options).then(function(r){ return r.text(); });
        }
        function __noxFetchProto(config, url, options) {
          return __noxFetch(url, options).then(function(r){ return r.json(); });
        }
        function __noxFetchViaWebview(url, options) {
          var merged = {};
          if (options && typeof options === 'object') {
            for (var k in options) if (Object.prototype.hasOwnProperty.call(options, k)) merged[k] = options[k];
          }
          merged.useWebview = true;
          return __noxFetch(url, merged);
        }
        __noxFetch.fetchApi = __noxFetch;
        __noxFetch.fetchText = __noxFetchText;
        __noxFetch.fetchFile = __noxFetchFile;
        __noxFetch.fetchProto = __noxFetchProto;
        __noxFetch.fetchViaWebview = __noxFetchViaWebview;
        __noxFetch.default = __noxFetch;
        var fetch = __noxFetch;
        var FormData = function() { this.__formDataEntries = []; };
        FormData.prototype.append = function(k, v) { this.__formDataEntries.push({ key: String(k), value: String(v) }); };

        // Proper JS DOM node wrapper so .attribs / .name / .type work without NativeJavaObject errors
        function __noxWrapDomNode(el) {
          if (!el) return null;
          if (el._noxWrapped) return el;
          var at = {};
          try {
            if (el.attributes) {
              var attrs = el.attributes();
              if (attrs) {
                var it = attrs.iterator();
                while (it.hasNext()) { var a = it.next(); at[String(a.getKey())] = String(a.getValue()); }
              }
            }
          } catch (_e) {}
          var nodeType = 'tag';
          var tagName = '';
          try { tagName = String(el.tagName ? el.tagName() : (el.nodeName ? el.nodeName() : '')).toLowerCase(); } catch (_e) {}
          if (tagName === '#text') nodeType = 'text';
          else if (tagName === '#comment') nodeType = 'comment';
          else if (tagName === '#document' || tagName === '#root') nodeType = 'root';
          return {
            _noxWrapped: true,
            _el: el,
            type: nodeType,
            name: tagName,
            tagName: tagName,
            attribs: at,
            data: (nodeType === 'text' || nodeType === 'comment') ? String(el.text ? el.text() : '') : '',
            select: function(s){ return el.select(s); },
            text: function(){ return el.text ? String(el.text()) : ''; },
            html: function(){ return el.html ? String(el.html()) : ''; },
            outerHtml: function(){ return el.outerHtml ? String(el.outerHtml()) : ''; },
            attr: function(n, v){ return v !== undefined ? el.attr(String(n), String(v)) : (el.hasAttr && el.hasAttr(String(n)) ? String(el.attr(String(n))) : undefined); },
            hasAttr: function(n){ return el.hasAttr ? !!el.hasAttr(String(n)) : false; },
            removeAttr: function(n){ if (el.removeAttr) el.removeAttr(String(n)); },
            hasClass: function(c){ return el.hasClass ? !!el.hasClass(String(c)) : false; },
            is: function(s){ return el.is ? !!el.is(String(s)) : false; },
            remove: function(){ try { if (el.remove && el.parentNode && el.parentNode() !== null) el.remove(); } catch (_e) {} },
            empty: function(){ try { if (el.empty) el.empty(); } catch (_e) {} },
            before: function(h){ try { if (el.before && el.parentNode && el.parentNode() !== null) el.before(h); } catch (_e) {} },
            after: function(h){ try { if (el.after && el.parentNode && el.parentNode() !== null) el.after(h); } catch (_e) {} },
            append: function(h){ try { if (el.append) el.append(h); } catch (_e) {} },
            prepend: function(h){ try { if (el.prepend) el.prepend(h); } catch (_e) {} },
            closest: function(s){ return el.closest ? el.closest(String(s)) : null; },
            siblingElements: function(){ return el.siblingElements ? el.siblingElements() : null; },
            nextElementSibling: function(){ return el.nextElementSibling ? el.nextElementSibling() : null; },
            previousElementSibling: function(){ return el.previousElementSibling ? el.previousElementSibling() : null; },
            children: function(){ return el.children ? el.children() : null; },
            parent: function(){ return el.parent ? el.parent() : null; }
          };
        }
        var __pid = (typeof __noxPluginId === 'string' && __noxPluginId) ? __noxPluginId : 'default';
        var __noxStorage = {
          get: function(k) { var v = __noxJava.storageGet(__pid, String(k)); return v === null || v === undefined ? undefined : String(v); },
          set: function(k, v) { __noxJava.storageSet(__pid, String(k), String(v)); },
          delete: function(k) { __noxJava.storageDelete(__pid, String(k)); },
          clearAll: function() { __noxJava.storageClear(__pid); },
          getAllKeys: function() { return JSON.parse(String(__noxJava.storageKeys(__pid) || '[]')); }
        };
        var localStorage = {
          getItem: function(k) { var v = __noxJava.localStorageGet(__pid, String(k)); return v === null || v === undefined ? null : String(v); },
          setItem: function(k, v) { __noxJava.localStorageSet(__pid, String(k), String(v)); },
          removeItem: function(k) { __noxJava.localStorageDelete(__pid, String(k)); },
          clear: function() { __noxJava.localStorageClear(__pid); }
        };
        var sessionStorage = {
          getItem: function(k) { var v = __noxJava.sessionStorageGet(__pid, String(k)); return v === null || v === undefined ? null : String(v); },
          setItem: function(k, v) { __noxJava.sessionStorageSet(__pid, String(k), String(v)); },
          removeItem: function(k) { __noxJava.sessionStorageDelete(__pid, String(k)); },
          clear: function() { __noxJava.sessionStorageClear(__pid); }
        };

        function __noxHtmlParser2Walk(node, cbs, state) {
          if (!node || !cbs || (state && state._paused)) return;
          var nn = '';
          try { nn = String(node.nodeName ? node.nodeName() : '').toLowerCase(); } catch (_e) {}
          if (nn === '#text') {
            if (cbs.ontext && !(state && state._paused)) { try { cbs.ontext(String(node.getWholeText ? node.getWholeText() : node.text())); } catch (_e) {} }
            return;
          }
          if (nn === '#comment') {
            if (cbs.oncomment && !(state && state._paused)) { try { cbs.oncomment(String(node.getData ? node.getData() : '')); } catch (_e) {} }
            return;
          }
          var isElem = (nn !== '#document' && nn !== '#root' && nn !== '');
          if (isElem) {
            var at = {};
            try {
              var attrs = node.attributes();
              if (attrs) {
                var it = attrs.iterator();
                while (it.hasNext()) { var a = it.next(); at[String(a.getKey())] = String(a.getValue()); }
              }
            } catch (_e) {}
            if (cbs.onopentag && !(state && state._paused)) { try { cbs.onopentag(nn, at); } catch (_e) {} }
            if (state && state._paused) return;
            if (cbs.onattribute) {
              try {
                for (var ak in at) {
                  if (state && state._paused) return;
                  if (Object.prototype.hasOwnProperty.call(at, ak)) cbs.onattribute(ak, at[ak]);
                }
              } catch (_e) {}
            }
          }
          if (state && state._paused) return;
          try {
            var cnodes = node.childNodes ? node.childNodes() : null;
            if (cnodes) {
              for (var ci = 0; ci < cnodes.size(); ci++) {
                if (state && state._paused) return;
                __noxHtmlParser2Walk(cnodes.get(ci), cbs, state);
              }
            }
          } catch (_e) {}
          if (isElem && cbs.onclosetag && !(state && state._paused)) { try { cbs.onclosetag(nn); } catch (_e) {} }
        }

        // Jsoup-backed Cheerio implementation
        function __noxCheerioLoad(html, opts) {
          var doc = __noxJava.jsoupParse(String(html || ''), '');
          function wrap(els, prev) {
            var arr = [];
            if (els) {
              if (typeof els.size === 'function') {
                for (var i = 0; i < els.size(); i++) arr.push(els.get(i));
              } else if (els.nodeName) {
                arr.push(els);
              } else if (Array.isArray(els)) {
                arr = els;
              }
            }
            var obj = {
              length: arr.length,
              _els: arr,
              _prev: prev || null,
              find: function(sel) {
                var out = [];
                var s = String(sel || '').trim();
                if (s.charAt(0) === '>') {
                  var childSel = s.slice(1).trim();
                  for (var i = 0; i < arr.length; i++) {
                    var chs = arr[i].children();
                    for (var j = 0; j < chs.size(); j++) {
                      var ch = chs.get(j);
                      if (!childSel || ch.is(childSel)) out.push(ch);
                    }
                  }
                  return wrap(out, obj);
                }
                for (var i = 0; i < arr.length; i++) {
                  var f = arr[i].select(s);
                  for (var j = 0; j < f.size(); j++) out.push(f.get(j));
                }
                return wrap(out, obj);
              },
              each: function(fn) {
                for (var i = 0; i < arr.length; i++) {
                  var wn = __noxWrapDomNode(arr[i]);
                  if (fn.call(wn, i, wn) === false) break;
                }
                return obj;
              },
              map: function(fn) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var wn = __noxWrapDomNode(arr[i]);
                  var r = fn.call(wn, i, wn);
                  if (r !== null && r !== undefined) out.push(r);
                }
                var mapped = wrap([], obj);
                mapped.get = function(){ return out; };
                mapped.toArray = function(){ return out; };
                return mapped;
              },
              filter: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  if (typeof sel === 'function') {
                    var wn = __noxWrapDomNode(arr[i]);
                    if (sel.call(wn, i, wn)) out.push(arr[i]);
                  } else if (arr[i].is(String(sel))) {
                    out.push(arr[i]);
                  }
                }
                return wrap(out, obj);
              },
              first: function() { return wrap(arr.length > 0 ? [arr[0]] : [], obj); },
              last: function() { return wrap(arr.length > 0 ? [arr[arr.length - 1]] : [], obj); },
              eq: function(idx) { var i = idx < 0 ? arr.length + idx : idx; return wrap(arr[i] ? [arr[i]] : [], obj); },
              get: function(idx) {
                if (idx === undefined) return arr.map(__noxWrapDomNode);
                return __noxWrapDomNode(arr[idx]);
              },
              toArray: function() { return arr.map(__noxWrapDomNode); },
              text: function() {
                var s = '';
                for (var i = 0; i < arr.length; i++) {
                  var el = arr[i];
                  var tn = el.tagName ? String(el.tagName()).toLowerCase() : '';
                  s += (tn === 'script' || tn === 'style') && el.data ? String(el.data()) : String(el.text());
                }
                return s;
              },
              html: function() { return arr.length > 0 ? String(arr[0].html()) : null; },
              attr: function(name, val) {
                if (arr.length === 0) return val !== undefined ? obj : undefined;
                if (val !== undefined) {
                  for (var i = 0; i < arr.length; i++) arr[i].attr(String(name), String(val));
                  return obj;
                }
                var el = arr[0];
                if (!el.hasAttr(String(name))) return undefined;
                return String(el.attr(String(name)));
              },
              removeAttr: function(name) {
                for (var i = 0; i < arr.length; i++) {
                  if (arr[i].removeAttr) arr[i].removeAttr(String(name));
                }
                return obj;
              },
              parents: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var ps = arr[i].parents ? arr[i].parents() : null;
                  if (ps) {
                    for (var j = 0; j < ps.size(); j++) {
                      var p = ps.get(j);
                      if (!sel || p.is(String(sel))) out.push(p);
                    }
                  }
                }
                return wrap(out, obj);
              },
              data: function(name) { return obj.attr('data-' + String(name)); },
              val: function() { return obj.attr('value') || ''; },
              prop: function(name) { return obj.attr(name); },
              hasClass: function(cls) { return arr.length > 0 ? !!arr[0].hasClass(String(cls)) : false; },
              is: function(sel) { return arr.length > 0 ? !!arr[0].is(String(sel)) : false; },
              remove: function() {
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i] && arr[i].parentNode && arr[i].parentNode() !== null) arr[i].remove(); } catch (_e) {}
                }
                return obj;
              },
              empty: function() {
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i]) arr[i].empty(); } catch (_e) {}
                }
                return obj;
              },
              replaceWith: function(content) {
                var html = (content && content._els) ? (content._els[0] ? String(content._els[0].outerHtml()) : '') : String(content || '');
                for (var i = 0; i < arr.length; i++) {
                  try {
                    if (arr[i] && arr[i].parentNode && arr[i].parentNode() !== null) {
                      arr[i].before(html);
                      arr[i].remove();
                    }
                  } catch (_e) {}
                }
                return obj;
              },
              after: function(content) {
                var html = (content && content._els) ? (content._els[0] ? String(content._els[0].outerHtml()) : '') : String(content || '');
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i] && arr[i].parentNode && arr[i].parentNode() !== null) arr[i].after(html); } catch (_e) {}
                }
                return obj;
              },
              before: function(content) {
                var html = (content && content._els) ? (content._els[0] ? String(content._els[0].outerHtml()) : '') : String(content || '');
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i] && arr[i].parentNode && arr[i].parentNode() !== null) arr[i].before(html); } catch (_e) {}
                }
                return obj;
              },
              append: function(content) {
                var html = (content && content._els) ? (content._els[0] ? String(content._els[0].outerHtml()) : '') : String(content || '');
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i]) arr[i].append(html); } catch (_e) {}
                }
                return obj;
              },
              prepend: function(content) {
                var html = (content && content._els) ? (content._els[0] ? String(content._els[0].outerHtml()) : '') : String(content || '');
                for (var i = 0; i < arr.length; i++) {
                  try { if (arr[i]) arr[i].prepend(html); } catch (_e) {}
                }
                return obj;
              },
              closest: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var c = arr[i].closest(String(sel));
                  if (c) out.push(c);
                }
                return wrap(out, obj);
              },
              siblings: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var s = arr[i].siblingElements();
                  for (var j = 0; j < s.size(); j++) {
                    if (!sel || s.get(j).is(String(sel))) out.push(s.get(j));
                  }
                }
                return wrap(out, obj);
              },
              nextAll: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var cur = arr[i].nextElementSibling();
                  while (cur) { if (!sel || cur.is(String(sel))) out.push(cur); cur = cur.nextElementSibling(); }
                }
                return wrap(out, obj);
              },
              prevAll: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var cur = arr[i].previousElementSibling();
                  while (cur) { if (!sel || cur.is(String(sel))) out.push(cur); cur = cur.previousElementSibling(); }
                }
                return wrap(out, obj);
              },
              nextUntil: function(sel, filter) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var cur = arr[i].nextElementSibling();
                  while (cur && (!sel || !cur.is(String(sel)))) {
                    if (!filter || cur.is(String(filter))) out.push(cur);
                    cur = cur.nextElementSibling();
                  }
                }
                return wrap(out, obj);
              },
              prevUntil: function(sel, filter) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var cur = arr[i].previousElementSibling();
                  while (cur && (!sel || !cur.is(String(sel)))) {
                    if (!filter || cur.is(String(filter))) out.push(cur);
                    cur = cur.previousElementSibling();
                  }
                }
                return wrap(out, obj);
              },
              has: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  if (arr[i].select(String(sel)).size() > 0) out.push(arr[i]);
                }
                return wrap(out, obj);
              },
              not: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  if (!sel || !arr[i].is(String(sel))) out.push(arr[i]);
                }
                return wrap(out, obj);
              },
              index: function() {
                if (!arr.length) return -1;
                return arr[0].elementSiblingIndex();
              },
              children: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var ch = arr[i].children();
                  for (var j = 0; j < ch.size(); j++) {
                    if (!sel || ch.get(j).is(String(sel))) out.push(ch.get(j));
                  }
                }
                return wrap(out, obj);
              },
              parent: function() {
                var out = [];
                for (var i = 0; i < arr.length; i++) { var p = arr[i].parent(); if (p) out.push(p); }
                return wrap(out, obj);
              },
              next: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var n = arr[i].nextElementSibling();
                  if (n && (!sel || n.is(String(sel)))) out.push(n);
                }
                return wrap(out, obj);
              },
              prev: function(sel) {
                var out = [];
                for (var i = 0; i < arr.length; i++) {
                  var n = arr[i].previousElementSibling();
                  if (n && (!sel || n.is(String(sel)))) out.push(n);
                }
                return wrap(out, obj);
              },
              contents: function() { return obj.children(); },
              clone: function() { return obj; },
              end: function() { return obj._prev || wrap([]); },
              slice: function(a, b) { return wrap(arr.slice(a, b), obj); },
              addClass: function(){ return obj; },
              removeClass: function(){ return obj; }
            };
            for (var k = 0; k < arr.length; k++) {
              obj[k] = __noxWrapDomNode(arr[k]);
            }
            return obj;
          }
          var dollar = function(sel, ctx) {
            if (!sel) return wrap([]);
            if (typeof sel === 'string') {
              var s = sel.trim();
              if (s.charAt(0) === '<') return wrap(__noxJava.jsoupParse(s, '').body().children());
              if (ctx) {
                var c = (ctx._els ? ctx : wrap(ctx));
                return c.find(s);
              }
              return wrap(doc.select(s));
            }
            if (sel._els) return sel;
            if (sel._el) return wrap([sel._el]);
            return wrap(sel);
          };
          dollar.html = function(el) {
            if (!el) return String(doc.body().html());
            var w = el._els ? el : wrap(el);
            return w.length > 0 ? String(w._els[0].outerHtml()) : '';
          };
          dollar.text = function(el) {
            var w = el._els ? el : wrap(el);
            return w.text();
          };
          dollar.root = function() { return wrap([doc]); };
          return dollar;
        }

        function __makeDayjs(val, fmt) {
          var s = val ? String(val).trim() : '';
          var d = null;
          if (s) {
            var dmy = s.match(/^(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{2,4})/);
            var ymd = s.match(/^(\d{4})[\/\-](\d{1,2})[\/\-](\d{1,2})/);
            if (fmt && /D.*M.*Y/i.test(String(fmt)) && dmy) {
              var yr = parseInt(dmy[3], 10); if (yr < 100) yr += 2000;
              var mo = parseInt(dmy[2], 10) - 1;
              var da = parseInt(dmy[1], 10);
              var cand = new Date(Date.UTC(yr, mo, da));
              if (cand.getUTCFullYear() === yr && cand.getUTCMonth() === mo && cand.getUTCDate() === da) d = cand;
            } else if (ymd) {
              var yr2 = parseInt(ymd[1], 10), mo2 = parseInt(ymd[2], 10) - 1, da2 = parseInt(ymd[3], 10);
              var c2 = new Date(Date.UTC(yr2, mo2, da2));
              if (c2.getUTCFullYear() === yr2 && c2.getUTCMonth() === mo2 && c2.getUTCDate() === da2) d = c2;
            } else if (dmy) {
              var yr3 = parseInt(dmy[3], 10); if (yr3 < 100) yr3 += 2000;
              var mo3 = parseInt(dmy[2], 10) - 1, da3 = parseInt(dmy[1], 10);
              var c3 = new Date(Date.UTC(yr3, mo3, da3));
              if (c3.getUTCFullYear() === yr3 && c3.getUTCMonth() === mo3 && c3.getUTCDate() === da3) d = c3;
            } else {
              var p = Date.parse(s);
              if (!isNaN(p)) d = new Date(p);
            }
          } else {
            d = new Date();
          }
          var api = {
            _d: d,
            date: function(){ return d ? d.getUTCDate() : NaN; },
            month: function(){ return d ? d.getUTCMonth() : NaN; },
            year: function(){ return d ? d.getUTCFullYear() : NaN; },
            day: function(){ return d ? d.getUTCDay() : NaN; },
            format: function(f){
              if (!d) return s;
              if (!f) return d.toISOString();
              var p2 = function(n){ return (n < 10 ? '0' : '') + n; };
              return String(f).replace(/YYYY/g, String(d.getUTCFullYear())).replace(/MM/g, p2(d.getUTCMonth()+1)).replace(/DD/g, p2(d.getUTCDate()));
            },
            toISOString: function(){ return d ? d.toISOString() : ''; },
            valueOf: function(){ return d ? d.getTime() : NaN; },
            unix: function(){ return d ? Math.floor(d.getTime() / 1000) : NaN; },
            subtract: function(n, u){
              if (!d) return api;
              var ms = d.getTime(); var k = Number(n || 0);
              var unit = String(u || 'day').toLowerCase();
              if (unit.indexOf('min') === 0) ms -= k * 60000;
              else if (unit.indexOf('hour') === 0) ms -= k * 3600000;
              else if (unit.indexOf('week') === 0) ms -= k * 604800000;
              else if (unit.indexOf('month') === 0) ms -= k * 30 * 86400000;
              else if (unit.indexOf('year') === 0) ms -= k * 365 * 86400000;
              else ms -= k * 86400000;
              return __makeDayjs(new Date(ms).toISOString());
            },
            add: function(n, u){ return api.subtract(-Number(n || 0), u); },
            isValid: function(){ return d !== null && !isNaN(d.getTime()); }
          };
          return api;
        }
        __makeDayjs.extend = function(){};
        __makeDayjs.locale = function(){};

        var __noxPluginErrorMod = (function() {
          function PluginError(message, options) {
            var opts = (options && typeof options === "object") ? options : {};
            var msg = message != null ? String(message) : (opts.message != null ? String(opts.message) : "PluginError");
            var err = new Error(msg);
            if (Object.setPrototypeOf) Object.setPrototypeOf(err, PluginError.prototype);
            err.name = "PluginError";
            err.message = msg;
            err.code = opts.code != null ? String(opts.code) : "UNKNOWN";
            err.status = opts.status !== undefined ? opts.status : null;
            err.url = opts.url !== undefined ? opts.url : null;
            err.details = opts.details !== undefined ? opts.details : null;
            if (opts.recoverable !== undefined) {
              err.recoverable = Boolean(opts.recoverable);
            } else {
              var st = typeof err.status === "number" ? err.status : -1;
              err.recoverable = (st === 429 || st === 408 || (st >= 500 && st < 600));
            }
            return err;
          }
          PluginError.prototype = Object.create(Error.prototype);
          PluginError.prototype.constructor = PluginError;
          PluginError.prototype.name = "PluginError";
          PluginError.Unknown = "UNKNOWN";
          PluginError.NetworkError = "NETWORK_ERROR";
          PluginError.Timeout = "TIMEOUT";
          PluginError.Cloudflare = "CLOUDFLARE";
          PluginError.Captcha = "CAPTCHA";
          PluginError.RateLimited = "RATE_LIMITED";
          PluginError.AuthRequired = "AUTH_REQUIRED";
          PluginError.NotFound = "NOT_FOUND";
          PluginError.NovelNotFound = "NOVEL_NOT_FOUND";
          PluginError.ChapterNotFound = "CHAPTER_NOT_FOUND";
          PluginError.InvalidResponse = "INVALID_RESPONSE";
          PluginError.EmptyContent = "EMPTY_CONTENT";
          PluginError.ParseError = "PARSE_ERROR";

          function createPluginError(codeOrMessage, options) {
            var opts = (options && typeof options === "object") ? Object.assign({}, options) : {};
            if (opts.code != null) return new PluginError(codeOrMessage, opts);
            if (typeof codeOrMessage === "string" && /^[A-Z][A-Z0-9_]+$/.test(codeOrMessage)) {
              opts.code = codeOrMessage;
              return new PluginError(opts.message || codeOrMessage, opts);
            }
            return new PluginError(codeOrMessage, opts);
          }

          function httpError(statusOrRes, codeOrMsg, msgOrUrl, extraUrl) {
            var status = null, code = null, message = null;
            var resolvedUrl = extraUrl != null ? extraUrl : null;
            var resolvedDetails = null;
            if (statusOrRes && typeof statusOrRes === "object") {
              if (statusOrRes.status !== undefined) status = statusOrRes.status;
              if (statusOrRes.url != null) resolvedUrl = statusOrRes.url;
              if (statusOrRes.details !== undefined) resolvedDetails = statusOrRes.details;
              if (statusOrRes.message != null) message = statusOrRes.message;
              if (statusOrRes.code != null) code = statusOrRes.code;
            } else if (typeof statusOrRes === "number") {
              status = statusOrRes;
            }
            if (typeof codeOrMsg === "string") {
              if (/^[A-Z][A-Z0-9_]+$/.test(codeOrMsg) && code == null) code = codeOrMsg;
              else if (message == null) message = codeOrMsg;
            }
            if (typeof msgOrUrl === "string") {
              if (/^https?:\/\//i.test(msgOrUrl) && resolvedUrl == null) resolvedUrl = msgOrUrl;
              else if (message == null) message = msgOrUrl;
            } else if (msgOrUrl && typeof msgOrUrl === "object") {
              if (msgOrUrl.url != null && resolvedUrl == null) resolvedUrl = msgOrUrl.url;
              if (msgOrUrl.message != null && message == null) message = msgOrUrl.message;
              if (msgOrUrl.code != null && code == null) code = msgOrUrl.code;
              if (msgOrUrl.details !== undefined && resolvedDetails == null) resolvedDetails = msgOrUrl.details;
            }
            var finalMsg = message != null ? String(message) : ("HTTP " + (status != null ? status : "error"));
            var finalCode = code || (status === 429 ? PluginError.RateLimited : (status != null ? ("HTTP_" + status) : "HTTP_ERROR"));
            return new PluginError(finalMsg, { code: finalCode, status: status, url: resolvedUrl, details: resolvedDetails });
          }

          function isChallengeHtml(html, headers) {
            if (!html || typeof html !== "string") return false;
            var lower = html.toLowerCase();
            if (
              lower.indexOf("just a moment...") !== -1 ||
              lower.indexOf("cf-browser-verification") !== -1 ||
              lower.indexOf("cf_chl_") !== -1 ||
              lower.indexOf("attention required! | cloudflare") !== -1 ||
              lower.indexOf("ddos-guard") !== -1 ||
              lower.indexOf("checking your browser before accessing") !== -1
            ) {
              return true;
            }
            if (headers && typeof headers === "object") {
              var mitigated = headers["cf-mitigated"] || headers["Cf-Mitigated"];
              if (mitigated && String(mitigated).toLowerCase().indexOf("challenge") !== -1) return true;
            }
            return false;
          }

          function assertNoChallenge(html, url, status) {
            if (isChallengeHtml(html)) {
              throw new PluginError("Anti-bot challenge detected", {
                code: "CHALLENGE",
                status: status !== undefined ? status : 403,
                url: url || null,
                recoverable: true
              });
            }
            return html;
          }

          function checkResponse(response, options) {
            var opts = (options && typeof options === "object") ? options : {};
            if (!response) {
              throw new PluginError("Empty HTTP response", { code: "EMPTY_RESPONSE", url: opts.url || null, recoverable: true });
            }
            if ((opts.search || opts.allowNotFound) && response.status === 404) {
              return response;
            }
            if (response.status === 404 && opts.notFoundCode) {
              throw createPluginError(opts.notFoundCode, { status: 404, message: opts.message, url: response.url || opts.url || null });
            }
            if (response.ok === false || (typeof response.status === "number" && response.status >= 400)) {
              throw httpError(response, opts.message || ("HTTP " + response.status), opts.url || response.url || null, opts.details);
            }
            return response;
          }

          function isPluginError(err) {
            return Boolean(err && (err instanceof PluginError || err.name === "PluginError"));
          }

          var exported = {
            PluginError: PluginError,
            createPluginError: createPluginError,
            httpError: httpError,
            checkResponse: checkResponse,
            isChallengeHtml: isChallengeHtml,
            assertNoChallenge: assertNoChallenge,
            isPluginError: isPluginError
          };
          exported.default = exported;
          return exported;
        })();

        var __noxNovelStatusObj = {
          Unknown: 'Unknown', Ongoing: 'Ongoing', Completed: 'Completed',
          Licensed: 'Licensed', PublishingFinished: 'Publishing Finished',
          Cancelled: 'Cancelled', OnHiatus: 'On Hiatus', STUB: 'STUB', Inactive: 'Inactive'
        };

        function require(name) {
          if (name === 'cheerio') return { load: __noxCheerioLoad, default: { load: __noxCheerioLoad } };
          if (name === '@libs/fetch') return {
            fetchApi: __noxFetch,
            fetchText: __noxFetchText,
            fetchFile: __noxFetchFile,
            fetchProto: __noxFetchProto,
            fetchViaWebview: __noxFetchViaWebview,
            default: __noxFetch
          };
          if (name === '@libs/pluginError') return __noxPluginErrorMod;
          if (name === '@/types/constants') return {
            NovelStatus: __noxNovelStatusObj,
            defaultCover: '',
            PluginError: __noxPluginErrorMod.PluginError
          };
          if (name === '@libs/novelStatus') return { NovelStatus: __noxNovelStatusObj };
          if (name === '@libs/filterInputs') return {
            FilterTypes: {
              Picker: 'Picker', TextInput: 'Text', CheckboxGroup: 'Checkbox',
              ExcludableCheckboxGroup: 'XCheckbox', Switch: 'Switch'
            }
          };
          if (name === '@libs/isAbsoluteUrl') return { isUrlAbsolute: function(u){ return /^https?:\/\//i.test(String(u || '')); } };
          if (name === '@libs/storage') return { storage: __noxStorage, localStorage: localStorage, sessionStorage: sessionStorage };
          if (name === '@libs/defaultCover') return { defaultCover: '' };
          if (name === '@libs/aes') return {
            encrypt: function(plain, key, iv, mode) { return String(__noxJava.aesEncrypt(String(plain || ''), String(key || ''), iv || '', mode || 'CBC')); },
            decrypt: function(cipherB64, key, iv, mode) { return String(__noxJava.aesDecrypt(String(cipherB64 || ''), String(key || ''), iv || '', mode || 'CBC')); },
            AES: {
              encrypt: function(plain, key, iv) { return String(__noxJava.aesEncrypt(String(plain || ''), String(key || ''), iv || '', 'CBC')); },
              decrypt: function(cipherB64, key, iv) { return String(__noxJava.aesDecrypt(String(cipherB64 || ''), String(key || ''), iv || '', 'CBC')); }
            }
          };
          if (name === 'dayjs' || String(name).indexOf('dayjs/') === 0) return __makeDayjs;
          if (name === 'urlencode') return { encode: __noxJava.encodeUriSafe, decode: __noxJava.decodeUriSafe };
          if (name === 'qs') return {
            parse: function(s) {
              var out = {};
              var raw = String(s || '').replace(/^\?/, '');
              if (!raw) return out;
              var parts = raw.split('&');
              for (var i = 0; i < parts.length; i++) {
                var kv = parts[i].split('=');
                if (!kv[0]) continue;
                var k = decodeURIComponent(kv[0].replace(/\+/g, ' '));
                var v = kv.length > 1 ? decodeURIComponent(kv.slice(1).join('=').replace(/\+/g, ' ')) : '';
                out[k] = v;
              }
              return out;
            },
            stringify: function(obj) {
              if (!obj || typeof obj !== 'object') return '';
              var parts = [];
              var keys = Object.keys(obj);
              for (var i = 0; i < keys.length; i++) {
                var k = keys[i], v = obj[k];
                if (v === undefined || v === null) continue;
                parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)));
              }
              return parts.join('&');
            }
          };
          if (name === 'htmlparser2') {
            var VOID_ELEMENTS = {
              area: true, base: true, basefont: true, br: true, col: true,
              command: true, embed: true, frame: true, hr: true, img: true,
              input: true, isindex: true, keygen: true, link: true, meta: true,
              param: true, source: true, track: true, wbr: true
            };
            var isVoidElement = function(tag) {
              return Boolean(tag && VOID_ELEMENTS[String(tag).toLowerCase()]);
            };
            var Parser = function(cbs) {
              this._cbs = cbs || {};
              this._buf = '';
              this._paused = false;
              this.isVoidElement = isVoidElement;
              this.pause = function() { this._paused = true; };
              this.resume = function() { this._paused = false; };
              this.reset = function() {
                this._buf = '';
                this._paused = false;
                if (this._cbs && this._cbs.onreset) { try { this._cbs.onreset(); } catch (_e) {} }
              };
              this.write = function(s) { this._buf += String(s || ''); };
              this.parseComplete = function(s) {
                this.reset();
                this.end(s);
              };
              this.end = function(s) {
                if (s !== undefined) this._buf += String(s || '');
                var html = this._buf;
                this._buf = '';
                this._paused = false;
                if (!html) {
                  if (this._cbs && this._cbs.onend) { try { this._cbs.onend(); } catch (_e) {} }
                  return;
                }
                var doc = __noxJava.jsoupParse(html, '');
                var body = doc.body();
                __noxHtmlParser2Walk(body, this._cbs, this);
                if (!this._paused && this._cbs && this._cbs.onend) { try { this._cbs.onend(); } catch (_e) {} }
              };
            };
            Parser.prototype.isVoidElement = isVoidElement;
            Parser.isVoidElement = isVoidElement;
            return {
              Parser: Parser,
              isVoidElement: isVoidElement,
              Tokenizer: { isVoidElement: isVoidElement }
            };
          }
          return {};
        }

        function __noxPlugin() {
          return (module && module.exports && (module.exports.default || module.exports)) || exports.default || exports;
        }
        function __noxCallResult(promiseOrVal) {
          var done = null; var err = null;
          __NoxPromise.resolve(promiseOrVal).then(function(v){ done = v; }, function(e){ err = e; });
          if (err !== null) {
            return JSON.stringify({ __noxErr: String(err && err.message ? err.message : err) });
          }
          return JSON.stringify({ __noxOk: true, value: done });
        }
        function __noxGetMeta() {
          var p = __noxPlugin();
          return JSON.stringify({
            id: (p && p.id) || '',
            name: (p && p.name) || '',
            site: (p && p.site) || '',
            lang: (p && p.lang) || '',
            version: (p && p.version) || ''
          });
        }
    """.trimIndent()

    private fun normalizeAbsUrl(site: String, raw: String): String {
        val r = raw.trim()
        if (r.isEmpty()) return ""
        if (r.startsWith("http://") || r.startsWith("https://")) return r
        if (r.startsWith("//")) return "https:$r"
        return resolveUrl(site, r)
    }

    private fun htmlToReadableText(html: String): String {
        if (html.isBlank()) return ""
        val doc = Jsoup.parseBodyFragment(html)
        doc.select("script, style, ins, .adsbygoogle, .code-block, .sharedaddy, nav, button").remove()
        val lines = mutableListOf<String>()
        val blocks = doc.select("h1, h2, h3, h4, p, li, blockquote")
        if (blocks.isNotEmpty()) {
            for (el in blocks) {
                val t = el.text().trim()
                if (t.isNotBlank()) lines.add(t)
            }
        }
        return if (lines.isNotEmpty()) lines.joinToString("\n\n") else doc.text().trim()
    }

    // === Public RPC endpoints ===

    internal fun buildMergedNovelFiltersJs(filterPatches: JsonArray?): String {
        if (filterPatches == null || filterPatches.isEmpty()) {
            return "(__noxPlugin().filters || {})"
        }
        val patchJson = filterPatches.toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        return """
            (function() {
                var base = (__noxPlugin().filters || {});
                var out = {};
                for (var k in base) {
                    if (Object.prototype.hasOwnProperty.call(base, k)) {
                        var src = base[k] || {};
                        out[k] = { type: src.type, label: src.label, value: src.value, options: src.options };
                    }
                }
                var patches = $patchJson;
                for (var i = 0; i < patches.length; i++) {
                    var p = patches[i];
                    if (!p) continue;
                    var key = p.key || p.name;
                    if (!key || !Object.prototype.hasOwnProperty.call(out, key)) continue;
                    var entry = out[key];
                    if ((p.type === 'select' || p.type === 'radio') && Array.isArray(entry.options)) {
                        if (typeof p.state === 'number') {
                            var opt = entry.options[p.state];
                            if (opt != null) entry.value = (opt.value != null ? opt.value : opt.label);
                        } else if (p.state != null) {
                            entry.value = String(p.state);
                        }
                    } else if (p.type === 'multi_select') {
                        entry.value = Array.isArray(p.state) ? p.state.map(String) : [];
                    } else if (p.type === 'switch' || p.type === 'checkbox') {
                        entry.value = !!p.state;
                    } else if (p.type === 'text' || p.type === 'number') {
                        entry.value = p.state == null ? '' : String(p.state);
                    } else if (p.type === 'group' && Array.isArray(p.children)) {
                        var inc = [];
                        var exc = [];
                        var hasTri = false;
                        for (var c = 0; c < p.children.length; c++) {
                            var ch = p.children[c];
                            if (!ch) continue;
                            var cv = ch.key != null ? String(ch.key) : String(ch.name || '');
                            if (ch.type === 'tristate') {
                                hasTri = true;
                                if (ch.state === 1) inc.push(cv);
                                else if (ch.state === 2) exc.push(cv);
                            } else if (ch.type === 'checkbox' && ch.state) {
                                inc.push(cv);
                            }
                        }
                        entry.value = hasTri ? { include: inc, exclude: exc } : inc;
                    }
                }
                return out;
            })()
        """.trimIndent()
    }

    fun filters(params: JsonObject): JsonObject {
        val (script, scriptUrl) = runCatching { loadPluginScript(params) }.getOrElse {
            return buildJsonObject {
                put("mediaType", "novel")
                put("supportsLatest", true)
                put("filters", buildJsonArray {})
            }
        }
        val meta = runCatching { evalPluginCall(script, scriptUrl, "__noxGetMeta();") }.getOrNull()
        val pluginIdKey = meta?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: scriptUrl
        val res = runCatching {
            evalPluginCall(
                script,
                scriptUrl,
                """
                __noxCallResult((function() {
                    var p = __noxPlugin();
                    var f = (p && p.filters) ? p.filters : {};
                    var out = [];
                    var idx = 0;
                    for (var k in f) {
                        if (!Object.prototype.hasOwnProperty.call(f, k)) continue;
                        var item = f[k] || {};
                        var t = String(item.type || 'Text');
                        var opts = Array.isArray(item.options) ? item.options.map(function(o) {
                            return { label: String((o && o.label) || o || ''), value: String((o && o.value != null) ? o.value : (o && o.label) || o || '') };
                        }) : [];
                        if (t.toLowerCase() === 'picker' && opts.length > 0) {
                            var selIdx = 0;
                            for (var j = 0; j < opts.length; j++) {
                                if (opts[j].value === String(item.value == null ? '' : item.value)) { selIdx = j; break; }
                            }
                            out.push({ index: idx++, key: String(k), name: String(item.label || k), type: 'select', state: selIdx, values: opts.map(function(o) { return o.label; }) });
                        } else if (t.toLowerCase() === 'checkbox' && opts.length > 0) {
                            var curList = Array.isArray(item.value) ? item.value.map(String) : [];
                            var children = opts.map(function(o, ci) {
                                return { index: ci, key: o.value, name: o.label, type: 'checkbox', state: curList.indexOf(o.value) >= 0 };
                            });
                            out.push({ index: idx++, key: String(k), name: String(item.label || k), type: 'group', children: children });
                        } else if (t.toLowerCase() === 'xcheckbox' && opts.length > 0) {
                            var incList = (item.value && Array.isArray(item.value.include)) ? item.value.include.map(String) : [];
                            var excList = (item.value && Array.isArray(item.value.exclude)) ? item.value.exclude.map(String) : [];
                            var triChildren = opts.map(function(o, ci) {
                                var st = incList.indexOf(o.value) >= 0 ? 1 : (excList.indexOf(o.value) >= 0 ? 2 : 0);
                                return { index: ci, key: o.value, name: o.label, type: 'tristate', state: st };
                            });
                            out.push({ index: idx++, key: String(k), name: String(item.label || k), type: 'group', children: triChildren });
                        } else if (t.toLowerCase() === 'switch') {
                            out.push({ index: idx++, key: String(k), name: String(item.label || k), type: 'switch', state: Boolean(item.value) });
                        } else {
                            out.push({ index: idx++, key: String(k), name: String(item.label || k), type: 'text', state: item.value == null ? '' : String(item.value) });
                        }
                    }
                    return out;
                })());
                """.trimIndent(),
                pluginIdKey,
            )
        }.getOrNull()
        val arr = (res?.get("value") as? JsonArray) ?: buildJsonArray {}
        return buildJsonObject {
            put("mediaType", "novel")
            put("supportsLatest", true)
            put("filters", arr)
        }
    }

    fun popular(params: JsonObject): JsonObject = popularInternal(params, showLatest = false)

    fun latest(params: JsonObject): JsonObject = popularInternal(params, showLatest = true)

    private fun popularInternal(params: JsonObject, showLatest: Boolean): JsonObject {
        val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
        val siteHint = params["site"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val filterPatches = params["filters"] as? JsonArray
        val filtersJs = buildMergedNovelFiltersJs(filterPatches)
        var loadError: String? = null
        val (script, scriptUrl) = runCatching { loadPluginScript(params) }.getOrElse {
            loadError = it.message ?: it.javaClass.simpleName
            "" to ""
        }
        val meta = if (script.isNotBlank()) runCatching { evalPluginCall(script, scriptUrl, "__noxGetMeta();") }.getOrNull() else null
        val site = (meta?.get("site")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: siteHint).trimEnd('/')

        // 1. Primary: Execute real LNReader plugin JS popularNovels(page, { showLatestNovels, filters })
        var rhinoError: String? = loadError
        val pluginIdKey = meta?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: scriptUrl
        if (script.isNotBlank()) {
            try {
                val res = evalPluginCall(
                    script,
                    scriptUrl,
                    "__noxCallResult(__noxPlugin().popularNovels($page, { showLatestNovels: $showLatest, filters: $filtersJs }));",
                    pluginIdKey,
                )
                val err = res["__noxErr"]?.jsonPrimitive?.contentOrNull
                if (err != null) {
                    rhinoError = err
                } else {
                    val arr = res["value"] as? JsonArray
                    if (arr != null) {
                        val novels = arr.mapNotNull { el ->
                            val o = el as? JsonObject ?: return@mapNotNull null
                            val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val path = o["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val cover = o["cover"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (name.isBlank() || path.isBlank()) return@mapNotNull null
                            buildJsonObject {
                                put("url", normalizeAbsUrl(site, path))
                                put("path", path)
                                put("title", name)
                                put("thumbnailUrl", normalizeAbsUrl(site, cover))
                                put("author", "")
                                put("description", "")
                                put("genre", "")
                                put("status", 0)
                            }
                        }
                        // Return honest result (including empty []) whenever Rhino succeeded cleanly.
                        return buildJsonObject {
                            put("id", meta?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty())
                            put("name", meta?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty())
                            put("site", site)
                            put("supportsLatest", true)
                            put("hasNextPage", novels.size >= 5)
                            put("runtime", "rhino-lnreader-js")
                            put("novels", buildJsonArray { for (n in novels) add(n) })
                        }
                    }
                }
            } catch (e: Throwable) {
                rhinoError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }

        // 2. Fallback: Jsoup generic catalog probe (honestly tagged!)
        // Never mask a real Cloudflare/anti-bot/WebView/HTTP error from the Rhino plugin!
        if (isAntibotOrHttpError(rhinoError)) {
            throw IllegalStateException(rhinoError!!.take(300))
        }
        if (site.isBlank()) throw IllegalStateException(rhinoError ?: "Site da extensão de novel não encontrado")
        val fallbackNovels = try {
            probeSiteNovelsFallback(site, page)
        } catch (fe: Throwable) {
            val re = if (!rhinoError.isNullOrBlank()) " | rhinoError=${rhinoError.take(240)}" else ""
            throw IllegalStateException("${fe.message}$re")
        }
        return buildJsonObject {
            put("id", meta?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty())
            put("name", meta?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty())
            put("site", site)
            put("supportsLatest", true)
            put("hasNextPage", fallbackNovels.size >= 5)
            put("runtime", "jsoup-fallback")
            if (rhinoError != null) put("rhinoError", rhinoError.take(240))
            put("novels", buildJsonArray { for (n in fallbackNovels) add(n) })
        }
    }

    fun search(params: JsonObject): JsonObject {
        val query = params["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) return popular(params)
        val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
        val siteHint = params["site"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        var loadError: String? = null
        val (script, scriptUrl) = runCatching { loadPluginScript(params) }.getOrElse {
            loadError = it.message ?: it.javaClass.simpleName
            "" to ""
        }
        val meta = if (script.isNotBlank()) runCatching { evalPluginCall(script, scriptUrl, "__noxGetMeta();") }.getOrNull() else null
        val site = (meta?.get("site")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: siteHint).trimEnd('/')

        var rhinoError: String? = loadError
        val pluginIdKey = meta?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: scriptUrl
        if (script.isNotBlank()) {
            try {
                val escaped = Json.encodeToString(JsonPrimitive(query))
                val filtersJs = buildMergedNovelFiltersJs(params["filters"] as? JsonArray)
                val res = evalPluginCall(
                    script,
                    scriptUrl,
                    "__noxCallResult(__noxPlugin().searchNovels($escaped, $page, { filters: $filtersJs }));",
                    pluginIdKey,
                )
                val err = res["__noxErr"]?.jsonPrimitive?.contentOrNull
                if (err != null) {
                    rhinoError = err
                } else {
                    val arr = res["value"] as? JsonArray
                    if (arr != null) {
                        val novels = arr.mapNotNull { el ->
                            val o = el as? JsonObject ?: return@mapNotNull null
                            val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val path = o["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val cover = o["cover"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (name.isBlank() || path.isBlank()) return@mapNotNull null
                            buildJsonObject {
                                put("url", normalizeAbsUrl(site, path))
                                put("path", path)
                                put("title", name)
                                put("thumbnailUrl", normalizeAbsUrl(site, cover))
                                put("author", "")
                                put("description", "")
                                put("genre", "")
                                put("status", 0)
                            }
                        }
                        return buildJsonObject {
                            put("site", site)
                            put("hasNextPage", novels.size >= 5)
                            put("runtime", "rhino-lnreader-js")
                            put("novels", buildJsonArray { for (n in novels) add(n) })
                        }
                    }
                }
            } catch (e: Throwable) {
                rhinoError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }

        if (isAntibotOrHttpError(rhinoError)) {
            throw IllegalStateException(rhinoError!!.take(300))
        }

        if (site.isBlank()) throw IllegalStateException(rhinoError ?: "Site não encontrado")
        val qEnc = java.net.URLEncoder.encode(query, "UTF-8")
        val (code, html, finalUrl) = fetchUrl("$site/?s=$qEnc")
        if (code !in 200..299) throw IllegalStateException(rhinoError ?: "HTTP $code pesquisando novel")
        val found = try {
            parseNovelsFromDoc(Jsoup.parse(html, finalUrl), finalUrl)
        } catch (fe: Throwable) {
            val re = if (!rhinoError.isNullOrBlank()) " | rhinoError=${rhinoError.take(240)}" else ""
            throw IllegalStateException("${fe.message}$re")
        }
        if (found.isEmpty() && !rhinoError.isNullOrBlank()) {
            throw IllegalStateException(rhinoError!!.take(300))
        }
        return buildJsonObject {
            put("site", site)
            put("hasNextPage", false)
            put("runtime", "jsoup-fallback")
            if (rhinoError != null) put("rhinoError", rhinoError.take(240))
            put("novels", buildJsonArray { for (n in found) add(n) })
        }
    }

    fun details(params: JsonObject): JsonObject {
        val rawUrl = params["url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: throw IllegalArgumentException("Missing url")
        val rawPath = params["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        var loadError: String? = null
        val (script, scriptUrl) = runCatching { loadPluginScript(params) }.getOrElse {
            loadError = it.message ?: it.javaClass.simpleName
            "" to ""
        }
        val meta = if (script.isNotBlank()) runCatching { evalPluginCall(script, scriptUrl, "__noxGetMeta();") }.getOrNull() else null
        val site = (meta?.get("site")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: runCatching { val u = URI(rawUrl); "${u.scheme}://${u.host}" }.getOrDefault("")).trimEnd('/')

        val pluginPath = when {
            rawPath.isNotBlank() -> rawPath
            site.isNotBlank() && rawUrl.startsWith(site) -> rawUrl.removePrefix(site).ifBlank { "/" }
            else -> rawUrl
        }

        var rhinoError: String? = loadError
        val pluginIdKey = meta?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: scriptUrl
        if (script.isNotBlank()) {
            try {
                val escaped = Json.encodeToString(JsonPrimitive(pluginPath))
                val res = evalPluginCall(
                    script,
                    scriptUrl,
                    "__noxCallResult(__noxPlugin().parseNovel($escaped));",
                    pluginIdKey,
                )
                val err = res["__noxErr"]?.jsonPrimitive?.contentOrNull
                if (err != null) {
                    rhinoError = err
                } else {
                    val o = res["value"] as? JsonObject
                    if (o != null) {
                        val title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val summary = o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val author = o["author"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val genres = o["genres"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val chaptersArr = o["chapters"] as? JsonArray ?: buildJsonArray {}
                        val chapters = chaptersArr.mapIndexedNotNull { idx, cel ->
                            val c = cel as? JsonObject ?: return@mapIndexedNotNull null
                            val cname = c["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val cpath = c["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (cname.isBlank() || cpath.isBlank()) return@mapIndexedNotNull null
                            buildJsonObject {
                                put("url", normalizeAbsUrl(site, cpath))
                                put("path", cpath)
                                put("name", cname)
                                put("chapterNumber", (c["chapterNumber"]?.jsonPrimitive?.doubleOrNull ?: (idx + 1).toDouble()))
                                put("dateUpload", 0L)
                                put("scanlator", "")
                            }
                        }
                        if (title.isNotBlank() || chapters.isNotEmpty()) {
                            return buildJsonObject {
                                put("url", normalizeAbsUrl(site, pluginPath))
                                put("path", pluginPath)
                                put("title", title)
                                put("thumbnailUrl", normalizeAbsUrl(site, cover))
                                put("author", author)
                                put("genre", genres)
                                put("description", summary)
                                put("runtime", "rhino-lnreader-js")
                                put("chapters", buildJsonArray { for (c in chapters) add(c) })
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                rhinoError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }

        if (isAntibotOrHttpError(rhinoError)) {
            throw IllegalStateException(rhinoError!!.take(300))
        }

        val (code, html, finalUrl) = fetchUrl(normalizeAbsUrl(site, rawUrl))
        if (code !in 200..299) throw IllegalStateException(rhinoError ?: "HTTP $code carregando detalhes da novel")
        val doc = Jsoup.parse(html, finalUrl)
        val title = doc.selectFirst("h1.entry-title, h1.post-title, h1, meta[property=og:title]")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }?.trim().orEmpty()
        val thumb = doc.selectFirst(".thumb img, .summary_image img, meta[property=og:image]")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.attr("data-src").ifBlank { it.attr("src") }
        }?.trim().orEmpty().let { if (it.isNotBlank()) resolveUrl(finalUrl, it) else "" }
        val desc = doc.selectFirst(".entry-content[itemprop=description], .summary__content, .description, meta[property=og:description], meta[name=description]")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }?.trim().orEmpty()
        val chapters = parseChaptersFromDoc(doc, finalUrl)
        return buildJsonObject {
            put("url", finalUrl)
            put("path", pluginPath)
            put("title", title)
            put("thumbnailUrl", thumb)
            put("description", desc)
            put("runtime", "jsoup-fallback")
            if (rhinoError != null) put("rhinoError", rhinoError.take(240))
            put("chapters", buildJsonArray { for (c in chapters) add(c) })
        }
    }

    fun chapterContent(params: JsonObject): JsonObject {
        val rawUrl = params["url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: throw IllegalArgumentException("Missing url")
        val rawPath = params["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        var loadError: String? = null
        val (script, scriptUrl) = runCatching { loadPluginScript(params) }.getOrElse {
            loadError = it.message ?: it.javaClass.simpleName
            "" to ""
        }
        val meta = if (script.isNotBlank()) runCatching { evalPluginCall(script, scriptUrl, "__noxGetMeta();") }.getOrNull() else null
        val site = (meta?.get("site")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: runCatching { val u = URI(rawUrl); "${u.scheme}://${u.host}" }.getOrDefault("")).trimEnd('/')

        val pluginPath = when {
            rawPath.isNotBlank() -> rawPath
            site.isNotBlank() && rawUrl.startsWith(site) -> rawUrl.removePrefix(site).ifBlank { "/" }
            else -> rawUrl
        }

        var rhinoError: String? = loadError
        val pluginIdKey = meta?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: scriptUrl
        if (script.isNotBlank()) {
            try {
                val escaped = Json.encodeToString(JsonPrimitive(pluginPath))
                val res = evalPluginCall(
                    script,
                    scriptUrl,
                    "__noxCallResult(__noxPlugin().parseChapter($escaped));",
                    pluginIdKey,
                )
                val err = res["__noxErr"]?.jsonPrimitive?.contentOrNull
                if (err != null) {
                    rhinoError = err
                } else {
                    val html = res["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val text = htmlToReadableText(html)
                    val hasDocMarker = html.contains("data-nox-document", ignoreCase = true)
                    if (hasDocMarker || text.length >= 20) {
                        return buildJsonObject {
                            put("url", normalizeAbsUrl(site, pluginPath))
                            put("title", "")
                            put("text", text)
                            put("html", html)
                            put("charCount", text.length)
                            put("hasDocumentMarker", hasDocMarker)
                            put("runtime", "rhino-lnreader-js")
                        }
                    }
                }
            } catch (e: Throwable) {
                rhinoError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }

        if (isAntibotOrHttpError(rhinoError)) {
            throw IllegalStateException(rhinoError!!.take(300))
        }

        val (code, html, finalUrl) = fetchUrl(normalizeAbsUrl(site, rawUrl))
        if (code !in 200..299) throw IllegalStateException(rhinoError ?: "HTTP $code carregando capítulo da novel")
        val doc = Jsoup.parse(html, finalUrl)
        val title = doc.selectFirst("h1.entry-title, h1.chapter-title, h1")?.text()?.trim().orEmpty()
        val contentEl = doc.selectFirst(".epcontent, #chapter-content, .chapter__content, .entry-content, .reading-content, article")
        contentEl?.select("script, style, ins, .adsbygoogle, .code-block, .sharedaddy, .navigation, .nav-links")?.remove()
        val rawHtml = contentEl?.html().orEmpty()
        val text = htmlToReadableText(rawHtml)
        return buildJsonObject {
            put("url", finalUrl)
            put("title", title)
            put("text", text)
            put("html", rawHtml)
            put("charCount", text.length)
            put("runtime", "jsoup-fallback")
            if (rhinoError != null) put("rhinoError", rhinoError.take(240))
        }
    }

    private fun probeSiteNovelsFallback(site: String, page: Int): List<JsonObject> {
        val candidates = listOf(
            "$site/series/?page=$page&order=popular",
            "$site/manga/?page=$page",
            "$site/novels/?page=$page",
            "$site/page/$page/",
            site,
        )
        var lastErr = ""
        for (url in candidates) {
            try {
                val (code, html, finalUrl) = fetchUrl(url)
                if (code !in 200..299) { lastErr = "HTTP $code em $url"; continue }
                val novels = parseNovelsFromDoc(Jsoup.parse(html, finalUrl), finalUrl)
                if (novels.isNotEmpty()) return novels
            } catch (e: Throwable) {
                lastErr = e.message ?: e.javaClass.simpleName
            }
        }
        throw IllegalStateException("Nenhuma novel encontrada em $site ($lastErr)")
    }

    private fun parseNovelsFromDoc(doc: Document, baseUrl: String): List<JsonObject> {
        val selectors = listOf(
            "article.bs a[href]",
            ".listupd .bs a[href]",
            ".page-item-detail .item-thumb a[href]",
            ".page-listing-item .item-thumb a[href]",
            ".novel-item a[href]",
            ".card-novel a[href]",
            ".bsx a[href]",
            "article.post a[href]",
            ".c-tabs-item__content .tab-thumb a[href]",
        )
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<JsonObject>()
        for (sel in selectors) {
            val els = doc.select(sel)
            if (els.isEmpty()) continue
            for (el in els) {
                val href = el.attr("abs:href").ifBlank { resolveUrl(baseUrl, el.attr("href")) }
                if (href.isBlank() || !href.startsWith("http") || href == baseUrl || href == "$baseUrl/") continue
                if (href in seen) continue
                val img = el.selectFirst("img") ?: el.parent()?.selectFirst("img")
                val rawTitle = el.attr("title").ifBlank {
                    el.selectFirst(".tt, .ntitle, .title, h2, h3, h4")?.text()
                        ?: img?.attr("alt")
                        ?: el.text()
                }.trim()
                if (rawTitle.length < 2 || rawTitle.length > 160) continue
                val lowerH = href.lowercase()
                if (lowerH.contains("/category/") || lowerH.contains("/tag/") || lowerH.contains("/page/") || lowerH.contains("/genero/") || lowerH.contains("/author/")) continue
                val thumb = img?.let {
                    it.attr("data-src").ifBlank { it.attr("data-lazy-src") }.ifBlank { it.attr("src") }
                }.orEmpty().let { if (it.isNotBlank()) resolveUrl(baseUrl, it) else "" }
                seen.add(href)
                out.add(buildJsonObject {
                    put("url", href)
                    put("title", rawTitle)
                    put("thumbnailUrl", thumb)
                    put("author", "")
                    put("description", "")
                    put("genre", "")
                    put("status", 0)
                })
                if (out.size >= 40) return out
            }
            if (out.size >= 3) return out
        }
        return out
    }

    private fun parseChaptersFromDoc(doc: Document, baseUrl: String): List<JsonObject> {
        val selectors = listOf(".eplister li a[href]", ".wp-manga-chapter a[href]", ".chapter-list a[href]", "ul.chapters li a[href]")
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<JsonObject>()
        for (sel in selectors) {
            val els = doc.select(sel)
            if (els.isEmpty()) continue
            for ((idx, el) in els.withIndex()) {
                val href = el.attr("abs:href").ifBlank { resolveUrl(baseUrl, el.attr("href")) }
                if (href.isBlank() || href in seen) continue
                val title = el.selectFirst(".chapternum, .epl-title")?.text()?.trim().orEmpty().ifBlank { el.text().trim() }
                if (title.isBlank()) continue
                seen.add(href)
                out.add(buildJsonObject {
                    put("url", href)
                    put("name", title)
                    put("chapterNumber", (els.size - idx).toDouble())
                    put("dateUpload", 0L)
                    put("scanlator", "")
                })
            }
            if (out.isNotEmpty()) return out
        }
        return out
    }
}
