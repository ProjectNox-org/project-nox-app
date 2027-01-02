package eu.kanade.tachiyomi.extension.novel.runtime

import android.app.Application
import android.content.Context
import android.util.Base64
import android.util.Log
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class NovelNativeApi(
    private val pluginId: String = "default",
    private val client: OkHttpClient = Injekt.get<NetworkHelper>().client,
    private val webViewFetcher: WebViewFetcher? = null,
) : NovelJsRuntime.NativeApi {

    data class WebViewFetchRequest(
        val url: String,
        val method: String = "GET",
        val headers: Map<String, String> = emptyMap(),
        val body: String? = null,
        val referer: String? = null,
        val acceptHeader: String? = null,
        val followRedirects: Boolean = true,
        val timeoutMs: Long = 25_000L,
        val pluginId: String = "default",
    )

    fun interface WebViewFetcher {
        fun fetch(req: WebViewFetchRequest): String
    }

    private val domStore = NovelJsDomStore()

    private data class ParsedRequest(
        val request: Request,
        val textEncoding: String?,
        val useWebview: Boolean = false,
        val method: String = "GET",
        val headersMap: Map<String, String> = emptyMap(),
        val bodyString: String? = null,
        val referer: String? = null,
        val acceptHeader: String? = null,
        val followRedirects: Boolean = true,
        val timeoutMs: Long? = null,
    )

    private fun buildRequest(url: String, optionsJson: String?): ParsedRequest {
        val requestBuilder = Request.Builder().url(url)
        var bodyParams: RequestBody? = null
        var bodyString: String? = null
        var method = "GET"
        var hasUserAgent = false
        var hasReferer = false
        var hasOrigin = false
        var contentTypeHeader: String? = null
        var textEncoding: String? = null
        var useWebview = false
        var resolvedReferer: String? = null
        var acceptHeader: String? = null
        var followRedirects = true
        var timeoutMs: Long? = null
        val headersMap = linkedMapOf<String, String>()

        if (!optionsJson.isNullOrBlank()) {
            try {
                val json = Json.parseToJsonElement(optionsJson) as? JsonObject
                method = json?.get("method")?.jsonPrimitive?.contentOrNull?.uppercase() ?: "GET"
                textEncoding = json?.get("textEncoding")?.jsonPrimitive?.contentOrNull
                val rawUseWv = json?.get("useWebview")?.jsonPrimitive?.contentOrNull
                    ?: json?.get("useWebView")?.jsonPrimitive?.contentOrNull
                useWebview = rawUseWv.equals("true", ignoreCase = true)
                val redirectMode = json?.get("redirect")?.jsonPrimitive?.contentOrNull
                if (redirectMode.equals("manual", ignoreCase = true)) {
                    followRedirects = false
                }
                timeoutMs = json?.get("timeout")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it > 0 }?.toLong()?.coerceIn(1_000L, 60_000L)

                val headers = json?.get("headers") as? JsonObject
                headers?.entries?.forEach { (key, valueElem) ->
                    val valStr = (valueElem as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    requestBuilder.addHeader(key, valStr)
                    headersMap[key] = valStr
                    when (key.lowercase()) {
                        "user-agent" -> hasUserAgent = true
                        "referer", "referrer" -> {
                            hasReferer = true
                            resolvedReferer = valStr
                        }
                        "origin" -> hasOrigin = true
                        "content-type" -> contentTypeHeader = valStr
                        "accept" -> acceptHeader = valStr
                    }
                }

                val referrer = json?.get("referrer")?.jsonPrimitive?.contentOrNull
                if (!referrer.isNullOrBlank() && !hasReferer) {
                    requestBuilder.addHeader("Referer", referrer)
                    headersMap["Referer"] = referrer
                    resolvedReferer = referrer
                }
                val origin = json?.get("origin")?.jsonPrimitive?.contentOrNull
                if (!origin.isNullOrBlank() && !hasOrigin) {
                    requestBuilder.addHeader("Origin", origin)
                    headersMap["Origin"] = origin
                }

                val bodyType = json?.get("bodyType")?.jsonPrimitive?.contentOrNull
                val formEntries = json?.get("formEntries") as? JsonArray
                val bodyStr = json?.get("body")?.jsonPrimitive?.contentOrNull

                if (bodyType == "form" && formEntries != null) {
                    val formBuilder = FormBody.Builder()
                    val encodedPairs = mutableListOf<String>()
                    formEntries.forEach { entryElem ->
                        val obj = entryElem as? JsonObject ?: return@forEach
                        val k = obj["key"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        val v = obj["value"]?.jsonPrimitive?.contentOrNull ?: ""
                        formBuilder.add(k, v)
                        encodedPairs.add(
                            "${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}",
                        )
                    }
                    bodyParams = formBuilder.build()
                    bodyString = encodedPairs.joinToString("&")
                    if (contentTypeHeader == null) {
                        headersMap["Content-Type"] = "application/x-www-form-urlencoded; charset=UTF-8"
                    }
                } else if (bodyStr != null) {
                    val mediaType = (contentTypeHeader ?: "application/x-www-form-urlencoded").toMediaTypeOrNull()
                    bodyParams = bodyStr.toRequestBody(mediaType)
                    bodyString = bodyStr
                }
            } catch (_: Exception) {
                // Ignore parse errors
            }
        }

        if (!hasUserAgent) {
            val defaultUa = runCatching { Injekt.get<NetworkHelper>().defaultUserAgentProvider() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            requestBuilder.header("User-Agent", defaultUa)
        }

        requestBuilder.method(
            method,
            if (method != "GET" && method != "HEAD") bodyParams ?: "".toRequestBody() else null,
        )

        return ParsedRequest(
            request = requestBuilder.build(),
            textEncoding = textEncoding,
            useWebview = useWebview,
            method = method,
            headersMap = headersMap,
            bodyString = bodyString,
            referer = resolvedReferer,
            acceptHeader = acceptHeader,
            followRedirects = followRedirects,
            timeoutMs = timeoutMs,
        )
    }

    private fun defaultFetchViaWebView(req: WebViewFetchRequest): String {
        val context = Injekt.get<Application>()
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val latch = java.util.concurrent.CountDownLatch(1)
        val resultRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val webViewRef = java.util.concurrent.atomic.AtomicReference<android.webkit.WebView?>(null)
        val isJsonFetch = req.acceptHeader?.contains("application/json", ignoreCase = true) == true
        val needsInPageFetch = isJsonFetch || (req.method != "GET" && req.method != "HEAD")
        val startUrl = if (needsInPageFetch && !req.referer.isNullOrBlank()) req.referer else req.url
        val effectiveTimeout = req.timeoutMs.coerceIn(3_000L, 45_000L)
        val deadlineMs = System.currentTimeMillis() + effectiveTimeout

        fun finish(status: Int, finalUrl: String, body: String, extraHeaders: Map<String, String> = emptyMap()) {
            if (resultRef.compareAndSet(null, buildJsonObject {
                    put("status", status)
                    put("statusText", if (status in 200..299) "OK" else "Error")
                    put("url", finalUrl)
                    put("body", body)
                    put(
                        "headers",
                        buildJsonObject {
                            extraHeaders.forEach { (k, v) -> put(k, v) }
                        },
                    )
                }.toString())
            ) {
                runCatching { android.webkit.CookieManager.getInstance().flush() }
                latch.countDown()
            }
        }

        fun decodeJsString(raw: String?): String {
            if (raw.isNullOrBlank() || raw == "null") return ""
            return runCatching {
                val elem = Json.parseToJsonElement(raw)
                (elem as? JsonPrimitive)?.contentOrNull.orEmpty()
            }.getOrDefault("")
        }

        fun isChallengeHtml(html: String): Boolean {
            return html.contains("ddp-desafio-form", ignoreCase = true) ||
                html.contains("cf-turnstile", ignoreCase = true) ||
                html.contains("Só um instante", ignoreCase = true) ||
                html.contains("Just a moment", ignoreCase = true)
        }

        fun safeHeadersForWebView(raw: Map<String, String>): MutableMap<String, String> {
            val blocked = setOf(
                "host", "content-length", "trailer", "te", "upgrade",
                "cookie2", "keep-alive", "transfer-encoding", "set-cookie", "connection",
            )
            val out = mutableMapOf<String, String>()
            raw.forEach { (k, v) ->
                val low = k.lowercase()
                if (low !in blocked && !low.startsWith("proxy-") && !low.startsWith("sec-")) {
                    out[k] = v
                }
            }
            return out
        }

        fun pollPage(view: android.webkit.WebView) {
            if (resultRef.get() != null) return
            view.evaluateJavascript("(function(){return JSON.stringify({url:location.href,html:document.documentElement?document.documentElement.outerHTML:''});})()") { raw ->
                if (resultRef.get() != null) return@evaluateJavascript
                val decoded = decodeJsString(raw)
                val obj = runCatching { Json.parseToJsonElement(decoded).jsonObject }.getOrNull()
                val curUrl = obj?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { req.url }
                val html = obj?.get("html")?.jsonPrimitive?.contentOrNull.orEmpty()
                val challenge = html.isBlank() || isChallengeHtml(html)

                if (challenge && System.currentTimeMillis() < deadlineMs) {
                    mainHandler.postDelayed({ pollPage(view) }, 1_000L)
                    return@evaluateJavascript
                }
                if (challenge) {
                    finish(403, curUrl, html, mapOf("x-antibot" to "challenge", "cf-mitigated" to "challenge"))
                    return@evaluateJavascript
                }
                if (!needsInPageFetch) {
                    finish(200, curUrl, html, mapOf("content-type" to "text/html; charset=utf-8"))
                    return@evaluateJavascript
                }
                val jsUrlLiteral = JsonPrimitive(req.url).toString()
                val jsMethodLiteral = JsonPrimitive(req.method).toString()
                val jsRedirectLiteral = JsonPrimitive(if (req.followRedirects) "follow" else "manual").toString()
                val jsHeadersLiteral = buildJsonObject {
                    safeHeadersForWebView(req.headers).forEach { (k, v) ->
                        val low = k.lowercase()
                        if (low != "user-agent" && low != "referer" && low != "origin" && low != "cookie") {
                            put(k, v)
                        }
                    }
                    if (isJsonFetch && req.headers.keys.none { it.equals("accept", ignoreCase = true) }) {
                        put("Accept", "application/json")
                    }
                }.toString()
                val jsBodyLiteral = if (req.body != null && req.method != "GET" && req.method != "HEAD") {
                    JsonPrimitive(req.body).toString()
                } else {
                    "undefined"
                }
                view.evaluateJavascript(
                    """
                    (function(){
                      window.__noxWvFetch = null;
                      var opts = { method: $jsMethodLiteral, credentials: 'same-origin', redirect: $jsRedirectLiteral, headers: $jsHeadersLiteral };
                      var b = $jsBodyLiteral;
                      if (b !== undefined) opts.body = b;
                      fetch($jsUrlLiteral, opts)
                        .then(function(r){ return r.text().then(function(t){ var h={}; if(r.headers&&r.headers.forEach){ r.headers.forEach(function(v,k){ h[String(k).toLowerCase()]=String(v); }); } if(!h['content-type']) h['content-type']=r.headers.get('content-type')||''; if(!h['x-antibot'] && r.headers.get('x-antibot')) h['x-antibot']=r.headers.get('x-antibot'); window.__noxWvFetch = JSON.stringify({status:r.status,url:r.url,headers:h,body:t}); }); })
                        .catch(function(e){ window.__noxWvFetch = JSON.stringify({status:0,url:$jsUrlLiteral,headers:{},body:String(e)}); });
                    })();
                    """.trimIndent(),
                    null,
                )
                fun pollJson() {
                    if (resultRef.get() != null) return
                    view.evaluateJavascript("window.__noxWvFetch || ''") { jRaw ->
                        if (resultRef.get() != null) return@evaluateJavascript
                        val jStr = decodeJsString(jRaw)
                        if (jStr.isBlank()) {
                            if (System.currentTimeMillis() < deadlineMs) {
                                mainHandler.postDelayed({ pollJson() }, 300L)
                            } else {
                                finish(0, req.url, "WebView fetch timed out")
                            }
                            return@evaluateJavascript
                        }
                        val jObj = runCatching { Json.parseToJsonElement(jStr).jsonObject }.getOrNull()
                        val st = jObj?.get("status")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                        val fUrl = jObj?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { req.url }
                        val body = jObj?.get("body")?.jsonPrimitive?.contentOrNull.orEmpty()
                        val hdrs = mutableMapOf<String, String>()
                        (jObj?.get("headers") as? JsonObject)?.forEach { (k, v) ->
                            val vs = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                            if (vs.isNotBlank()) hdrs[k] = vs
                        }
                        finish(st, fUrl, body, hdrs)
                    }
                }
                mainHandler.postDelayed({ pollJson() }, 300L)
            }
        }

        mainHandler.post {
            try {
                val cm = android.webkit.CookieManager.getInstance()
                cm.setAcceptCookie(true)
                val view = android.webkit.WebView(context)
                webViewRef.set(view)
                cm.setAcceptThirdPartyCookies(view, true)
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = true
                view.settings.loadsImagesAutomatically = false
                val explicitUa = req.headers.entries.firstOrNull { it.key.equals("user-agent", ignoreCase = true) }?.value
                if (!explicitUa.isNullOrBlank()) {
                    view.settings.userAgentString = explicitUa
                }
                view.webViewClient = object : android.webkit.WebViewClient() {
                    private var startedPoll = false
                    override fun onPageFinished(v: android.webkit.WebView?, u: String?) {
                        if (!startedPoll && v != null) {
                            startedPoll = true
                            mainHandler.postDelayed({ pollPage(v) }, 600L)
                        }
                    }

                    override fun onReceivedError(
                        v: android.webkit.WebView?,
                        request: android.webkit.WebResourceRequest?,
                        error: android.webkit.WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            finish(0, request.url?.toString().orEmpty().ifBlank { req.url }, error?.description?.toString() ?: "WebView load failed")
                        }
                    }

                    override fun onRenderProcessGone(
                        v: android.webkit.WebView?,
                        detail: android.webkit.RenderProcessGoneDetail?,
                    ): Boolean {
                        finish(0, req.url, "WebView render process terminated")
                        return true
                    }
                }
                val extraHeaders = if (needsInPageFetch) mutableMapOf() else safeHeadersForWebView(req.headers)
                if (!req.referer.isNullOrBlank() && !needsInPageFetch && extraHeaders.keys.none { it.equals("referer", ignoreCase = true) }) {
                    extraHeaders["Referer"] = req.referer
                }
                view.loadUrl(startUrl, extraHeaders)
            } catch (e: Throwable) {
                finish(0, req.url, e.message ?: "WebView init failed")
            }
        }

        val interrupted = try {
            !latch.await(effectiveTimeout + 2_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            finish(0, req.url, "WebView request cancelled")
            true
        }
        mainHandler.post {
            runCatching {
                android.webkit.CookieManager.getInstance().flush()
                webViewRef.get()?.apply {
                    stopLoading()
                    destroy()
                }
            }
        }

        return resultRef.get() ?: buildJsonObject {
            put("status", if (interrupted) 403 else 0)
            put("statusText", if (interrupted) "Challenge Timeout" else "WebView Error")
            put("url", req.url)
            put("body", "")
            put(
                "headers",
                buildJsonObject {
                    put("x-antibot", "challenge")
                    if (interrupted) put("cf-mitigated", "challenge")
                },
            )
        }.toString()
    }

    private fun tryWebViewGetFallback(url: String, parsed: ParsedRequest): String? {
        if (parsed.useWebview || parsed.method != "GET") return null
        val canUseWebView = webViewFetcher != null || runCatching { Injekt.get<Application>() }.getOrNull() != null
        if (!canUseWebView) return null
        val req = WebViewFetchRequest(
            url = url,
            method = "GET",
            headers = parsed.headersMap,
            referer = parsed.referer,
            acceptHeader = parsed.acceptHeader,
            followRedirects = parsed.followRedirects,
            timeoutMs = (parsed.timeoutMs ?: 15_000L).coerceAtMost(15_000L),
            pluginId = pluginId,
        )
        return runCatching {
            webViewFetcher?.fetch(req) ?: defaultFetchViaWebView(req)
        }.getOrNull()
    }

    private fun parseResponseStatus(rawJson: String): Int? = runCatching {
        (Json.parseToJsonElement(rawJson) as? JsonObject)
            ?.get("status")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.toIntOrNull()
    }.getOrNull()

    override fun fetch(url: String, optionsJson: String?): String {
        var parsed: ParsedRequest? = null
        return try {
            val reqParsed = buildRequest(url, optionsJson)
            parsed = reqParsed
            if (reqParsed.useWebview) {
                val req = WebViewFetchRequest(
                    url = url,
                    method = reqParsed.method,
                    headers = reqParsed.headersMap,
                    body = reqParsed.bodyString,
                    referer = reqParsed.referer,
                    acceptHeader = reqParsed.acceptHeader,
                    followRedirects = reqParsed.followRedirects,
                    timeoutMs = reqParsed.timeoutMs ?: 25_000L,
                    pluginId = pluginId,
                )
                return webViewFetcher?.fetch(req) ?: defaultFetchViaWebView(req)
            }
            val effectiveClient = if (!reqParsed.followRedirects || reqParsed.timeoutMs != null) {
                client.newBuilder().apply {
                    if (!reqParsed.followRedirects) {
                        followRedirects(false)
                        followSslRedirects(false)
                    }
                    reqParsed.timeoutMs?.let { t ->
                        callTimeout(t, java.util.concurrent.TimeUnit.MILLISECONDS)
                        readTimeout(t, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }
                }.build()
            } else {
                client
            }
            effectiveClient.newCall(reqParsed.request).execute().use { response ->
                val bytes = readBodyCapped(response, url)
                val charset = reqParsed.textEncoding?.let {
                    runCatching { Charset.forName(it) }.getOrNull()
                } ?: response.body?.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val responseBody = String(bytes, charset)
                val finalUrl = response.request.url.toString()
                val rawHeaders = linkedMapOf<String, String>()
                response.headers.names().forEach { name ->
                    val value = response.headers[name] ?: ""
                    rawHeaders[name] = value
                    val lower = name.lowercase()
                    if (lower in LOWERCASE_KEY_HEADERS && !rawHeaders.containsKey(lower)) {
                        rawHeaders[lower] = value
                    }
                }
                val isChallenge = isChallengeResponse(response.code, rawHeaders, responseBody)
                if (isChallenge) {
                    if (rawHeaders["x-antibot"].isNullOrBlank()) {
                        rawHeaders["x-antibot"] = "challenge"
                    }
                    val cfMitigated = rawHeaders["cf-mitigated"] ?: rawHeaders.entries
                        .firstOrNull { it.key.equals("cf-mitigated", ignoreCase = true) }?.value
                    if (!cfMitigated.isNullOrBlank() && cfMitigated.contains("challenge", ignoreCase = true)) {
                        rawHeaders["cf-mitigated"] = cfMitigated
                    } else if (
                        responseBody.contains("cf-turnstile", ignoreCase = true) ||
                        responseBody.contains("Just a moment", ignoreCase = true) ||
                        responseBody.contains("Só um instante", ignoreCase = true) ||
                        responseBody.contains("challenge-platform", ignoreCase = true)
                    ) {
                        rawHeaders["cf-mitigated"] = "challenge"
                    }
                    val fallback = tryWebViewGetFallback(url, reqParsed)
                    if (fallback != null && (parseResponseStatus(fallback) ?: 0) in 200..299) {
                        return fallback
                    }
                }

                buildJsonObject {
                    put("status", response.code)
                    put("statusText", response.message)
                    put("url", finalUrl)
                    put("body", responseBody)
                    put(
                        "headers",
                        buildJsonObject {
                            rawHeaders.forEach { (k, v) -> put(k, v) }
                        },
                    )
                }.toString()
            }
        } catch (e: Exception) {
            runCatching { Log.e(LOG_TAG, "fetch failed for plugin=$pluginId url=$url", e) }
            val classified = classifyFetchException(e, url)
            val reqParsed = parsed
            if (reqParsed != null && classified["status"]?.jsonPrimitive?.contentOrNull == "403") {
                val fallback = tryWebViewGetFallback(url, reqParsed)
                if (fallback != null) {
                    return fallback
                }
            }
            classified.toString()
        }
    }

    override fun fetchBinary(url: String, optionsJson: String?): String {
        return try {
            val parsed = buildRequest(url, optionsJson)
            client.newCall(parsed.request).execute().use { response ->
                val bytes = readBodyCapped(response, url)
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        } catch (e: Exception) {
            runCatching { Log.e(LOG_TAG, "fetchBinary failed for plugin=$pluginId url=$url", e) }
            ""
        }
    }

    /**
     * Reads the response body with a hard size cap so a hostile or misconfigured
     * endpoint cannot OOM the app by streaming an unbounded payload.
     */
    private fun readBodyCapped(response: okhttp3.Response, url: String): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val declaredLength = body.contentLength()
        if (declaredLength > MAX_RESPONSE_BYTES) {
            throw IOException(
                "Response body too large ($declaredLength bytes, limit=$MAX_RESPONSE_BYTES) for $url",
            )
        }
        val initialSize = if (declaredLength in 1..MAX_RESPONSE_BYTES) {
            declaredLength.toInt()
        } else {
            DEFAULT_BUFFER_BYTES
        }
        val output = ByteArrayOutputStream(initialSize)
        body.byteStream().use { input ->
            val chunk = ByteArray(DEFAULT_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val read = input.read(chunk)
                if (read == -1) break
                total += read
                if (total > MAX_RESPONSE_BYTES) {
                    throw IOException(
                        "Response body exceeds the ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB limit for $url",
                    )
                }
                output.write(chunk, 0, read)
            }
        }
        return output.toByteArray()
    }

    override fun fetchProto(url: String, configJson: String, optionsJson: String?): String = fetch(url, optionsJson)

    private val safePluginKey: String = pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

    private fun pluginMap(): ConcurrentHashMap<String, String> =
        pluginStores.computeIfAbsent(safePluginKey) { loadPersistedStore("novel_plugin_storage_$safePluginKey") }

    private fun localMap(): ConcurrentHashMap<String, String> =
        localStores.computeIfAbsent(safePluginKey) { loadPersistedStore("novel_local_storage_$safePluginKey") }

    private fun sessionMap(): ConcurrentHashMap<String, String> =
        sessionStores.computeIfAbsent(safePluginKey) { ConcurrentHashMap() }

    private fun persistEntry(prefsName: String, key: String, value: String?) {
        val app = runCatching { Injekt.get<Application>() }.getOrNull() ?: return
        runCatching {
            val editor = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            if (value == null) editor.remove(key) else editor.putString(key, value)
            editor.apply()
        }
    }

    private fun clearPersistedStore(prefsName: String) {
        val app = runCatching { Injekt.get<Application>() }.getOrNull() ?: return
        runCatching {
            app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }

    override fun storageGet(key: String): String? = pluginMap()[key]
    override fun storageSet(key: String, value: String) {
        pluginMap()[key] = value
        persistEntry("novel_plugin_storage_$safePluginKey", key, value)
    }
    override fun storageRemove(key: String) {
        pluginMap().remove(key)
        persistEntry("novel_plugin_storage_$safePluginKey", key, null)
    }
    override fun storageClear() {
        pluginMap().clear()
        clearPersistedStore("novel_plugin_storage_$safePluginKey")
    }
    override fun storageKeys(): String = buildJsonArray { pluginMap().keys.forEach { add(JsonPrimitive(it)) } }.toString()

    override fun localStorageGet(key: String): String? = localMap()[key]
    override fun localStorageSet(key: String, value: String) {
        localMap()[key] = value
        persistEntry("novel_local_storage_$safePluginKey", key, value)
    }
    override fun localStorageRemove(key: String) {
        localMap().remove(key)
        persistEntry("novel_local_storage_$safePluginKey", key, null)
    }
    override fun localStorageClear() {
        localMap().clear()
        clearPersistedStore("novel_local_storage_$safePluginKey")
    }
    override fun localStorageKeys(): String = buildJsonArray { localMap().keys.forEach { add(JsonPrimitive(it)) } }.toString()

    override fun sessionStorageGet(key: String): String? = sessionMap()[key]
    override fun sessionStorageSet(key: String, value: String) { sessionMap()[key] = value }
    override fun sessionStorageRemove(key: String) { sessionMap().remove(key) }
    override fun sessionStorageClear() { sessionMap().clear() }
    override fun sessionStorageKeys(): String = buildJsonArray { sessionMap().keys.forEach { add(JsonPrimitive(it)) } }.toString()

    override fun resolveUrl(url: String, base: String?): String =
        runCatching { if (base != null) URI(base).resolve(url).toString() else url }.getOrDefault(url)

    override fun getPathname(url: String): String =
        runCatching { URI(url).path ?: "" }.getOrDefault("")

    override fun select(html: String, selector: String): String =
        runCatching { Jsoup.parse(html).select(selector).outerHtml() }.getOrDefault("")

    override fun aesGcmDecrypt(keyB64: String, ivB64: String, cipherB64: String): String {
        return try {
            val keyBytes = Base64.decode(keyB64, Base64.DEFAULT)
            val ivBytes = Base64.decode(ivB64, Base64.DEFAULT)
            val cipherBytes = Base64.decode(cipherB64, Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val gcmSpec = GCMParameterSpec(128, ivBytes)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)
            val plainBytes = cipher.doFinal(cipherBytes)
            Base64.encodeToString(plainBytes, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    override fun urlEncode(value: String, charsetName: String?): String =
        java.net.URLEncoder.encode(value, charsetName ?: "UTF-8")

    override fun urlDecode(value: String, charsetName: String?): String =
        java.net.URLDecoder.decode(value, charsetName ?: "UTF-8")

    override fun domLoad(html: String): Int = domStore.loadDocument(html)

    override fun domSelect(handle: Int, selector: String): String =
        domStore.select(handle, selector).joinToString(",", "[", "]")

    override fun domParent(handle: Int): Int = domStore.parent(handle)

    override fun domChildren(handle: Int, selector: String?): String =
        domStore.children(handle, selector).joinToString(",", "[", "]")

    override fun domNext(handle: Int, selector: String?): Int = domStore.next(handle, selector)

    override fun domPrev(handle: Int, selector: String?): Int = domStore.prev(handle, selector)

    override fun domNextAll(handle: Int, selector: String?): String =
        domStore.nextAll(handle, selector).joinToString(",", "[", "]")

    override fun domPrevAll(handle: Int, selector: String?): String =
        domStore.prevAll(handle, selector).joinToString(",", "[", "]")

    override fun domSiblings(handle: Int, selector: String?): String =
        domStore.siblings(handle, selector).joinToString(",", "[", "]")

    override fun domClosest(handle: Int, selector: String): Int = domStore.closest(handle, selector)

    override fun domContents(handle: Int): String =
        domStore.contents(handle).joinToString(",", "[", "]")

    override fun domIs(handle: Int, selector: String): Boolean = domStore.matches(handle, selector)
    override fun domHas(handle: Int, selector: String): Boolean = domStore.has(handle, selector)
    override fun domNot(handle: Int, selector: String): String =
        domStore.not(handle, selector).joinToString(",", "[", "]")
    override fun domHtml(handle: Int): String = domStore.getHtml(handle)
    override fun domOuterHtml(handle: Int): String = domStore.getOuterHtml(handle)
    override fun domXml(handle: Int): String = domStore.getXml(handle)
    override fun domText(handle: Int): String = domStore.getText(handle)
    override fun domAttr(handle: Int, name: String): String? = domStore.getAttr(handle, name)
    override fun domSetAttr(handle: Int, name: String, value: String) = domStore.setAttr(handle, name, value)
    override fun domRemoveAttr(handle: Int, name: String) = domStore.removeAttr(handle, name)
    override fun domAttrs(handle: Int): String = buildJsonObject {
        domStore.getAllAttrs(handle).forEach { (k, v) -> put(k, v) }
    }.toString()
    override fun domHasClass(handle: Int, className: String): Boolean = domStore.hasClass(handle, className)
    override fun domData(handle: Int, key: String): String? = domStore.getData(handle, key)
    override fun domVal(handle: Int): String? = domStore.getVal(handle)
    override fun domTagName(handle: Int): String = domStore.getTagName(handle)
    override fun domIsTextNode(handle: Int): Boolean = domStore.isTextNode(handle)
    override fun domReplaceWith(handle: Int, html: String) = domStore.replaceWith(handle, html)
    override fun domBefore(handle: Int, html: String) = domStore.before(handle, html)
    override fun domAfter(handle: Int, html: String) = domStore.after(handle, html)
    override fun domAppend(handle: Int, html: String) = domStore.append(handle, html)
    override fun domPrepend(handle: Int, html: String) = domStore.prepend(handle, html)
    override fun domEmpty(handle: Int) = domStore.empty(handle)
    override fun domRemove(handle: Int) = domStore.remove(handle)
    override fun domAddClass(handle: Int, className: String) = domStore.addClass(handle, className)
    override fun domRemoveClass(handle: Int, className: String) = domStore.removeClass(handle, className)
    override fun domRelease(handle: Int) = domStore.release(handle)
    override fun domReleaseAll() = domStore.releaseAll()

    override fun consoleLog(message: String) { println(message) }
    override fun consoleError(message: String) { System.err.println(message) }
    override fun consoleWarn(message: String) { System.err.println(message) }

    companion object {
        private const val LOG_TAG = "NovelNativeApi"
        private const val MAX_RESPONSE_BYTES = 8L * 1024L * 1024L
        private const val DEFAULT_BUFFER_BYTES = 16 * 1024
        private val LOWERCASE_KEY_HEADERS = setOf("content-type", "location", "cf-mitigated", "x-antibot")
        private val CHALLENGE_BODY_MARKERS = listOf(
            "cf-turnstile",
            "just a moment",
            "só um instante",
            "ddp-desafio-form",
            "challenge-platform",
        )
        private val CHALLENGE_EXCEPTION_MARKERS = listOf(
            "cloudflare",
            "cf-mitigated",
            "anti-bot",
            "turnstile",
            "challenge",
        )

        internal fun isChallengeResponse(code: Int, headers: Map<String, String>, body: String): Boolean {
            if (code != 403 && code != 503) return false
            val cfMitigated = headers.entries.firstOrNull { it.key.equals("cf-mitigated", ignoreCase = true) }?.value
            if (cfMitigated?.contains("challenge", ignoreCase = true) == true) return true
            val xAntibot = headers.entries.firstOrNull { it.key.equals("x-antibot", ignoreCase = true) }?.value
            if (xAntibot?.contains("challenge", ignoreCase = true) == true) return true
            return CHALLENGE_BODY_MARKERS.any { body.contains(it, ignoreCase = true) }
        }

        internal fun classifyFetchException(e: Throwable, url: String): JsonObject {
            val isCloudflare = generateSequence(e) { it.cause }.any { cause ->
                val className = cause::class.java.name
                val message = cause.message.orEmpty()
                className.contains("CloudflareBypassException", ignoreCase = true) ||
                    CHALLENGE_EXCEPTION_MARKERS.any { message.contains(it, ignoreCase = true) }
            }
            return if (isCloudflare) {
                buildJsonObject {
                    put("status", 403)
                    put("statusText", "Cloudflare verification required")
                    put("url", url)
                    put("body", e.message ?: "Cloudflare verification required")
                    put(
                        "headers",
                        buildJsonObject {
                            put("x-antibot", "challenge")
                            put("cf-mitigated", "challenge")
                        },
                    )
                }
            } else {
                buildJsonObject {
                    put("status", 0)
                    put("statusText", e.message ?: "Network error")
                    put("url", url)
                    put("body", e.message ?: "")
                    put("headers", buildJsonObject {})
                }
            }
        }

        private val pluginStores = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
        private val localStores = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
        private val sessionStores = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

        private fun loadPersistedStore(prefsName: String): ConcurrentHashMap<String, String> {
            val map = ConcurrentHashMap<String, String>()
            val app = runCatching { Injekt.get<Application>() }.getOrNull() ?: return map
            runCatching {
                val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                prefs.all.forEach { (k, v) ->
                    if (v is String) map[k] = v
                }
            }
            return map
        }
    }
}
