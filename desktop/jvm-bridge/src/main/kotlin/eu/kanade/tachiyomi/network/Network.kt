package eu.kanade.tachiyomi.network

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private object NetTraceListener : EventListener() {
    private val seq = AtomicLong(0)
    private val starts = ConcurrentHashMap<Call, Long>()
    private val dnsStart = ConcurrentHashMap<Call, Long>()
    private val dnsMs = ConcurrentHashMap<Call, Long>()
    private val connStart = ConcurrentHashMap<Call, Long>()
    private val connMs = ConcurrentHashMap<Call, Long>()
    private val tlsStart = ConcurrentHashMap<Call, Long>()
    private val tlsMs = ConcurrentHashMap<Call, Long>()
    private val reqEnd = ConcurrentHashMap<Call, Long>()
    private val ttfbMs = ConcurrentHashMap<Call, Long>()
    private val codes = ConcurrentHashMap<Call, Int>()
    private val ids = ConcurrentHashMap<Call, Long>()

    private fun msSince(t0: Long?): Long = if (t0 == null) -1L else (System.nanoTime() - t0) / 1_000_000L

    override fun callStart(call: Call) {
        val id = seq.incrementAndGet()
        ids[call] = id
        starts[call] = System.nanoTime()
    }

    override fun dnsStart(call: Call, domainName: String) {
        dnsStart[call] = System.nanoTime()
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        dnsMs[call] = msSince(dnsStart.remove(call))
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connStart[call] = System.nanoTime()
    }

    override fun secureConnectStart(call: Call) {
        tlsStart[call] = System.nanoTime()
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        tlsMs[call] = msSince(tlsStart.remove(call))
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        connMs[call] = msSince(connStart.remove(call))
    }

    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
        connMs[call] = msSince(connStart.remove(call))
        val url = call.request().url
        System.err.println("[NET_TRACE] #${ids[call] ?: 0} FAIL_CONN host=${url.host} path=${url.encodedPath} connMs=${connMs[call]} err=${ioe.javaClass.simpleName}:${ioe.message}")
    }

    override fun requestHeadersEnd(call: Call, request: Request) {
        reqEnd[call] = System.nanoTime()
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        ttfbMs[call] = msSince(reqEnd[call] ?: starts[call])
        codes[call] = response.code
    }

    private fun logDone(call: Call, status: String) {
        val id = ids.remove(call) ?: 0L
        val total = msSince(starts.remove(call))
        val d = dnsMs.remove(call) ?: 0L
        val c = connMs.remove(call) ?: 0L
        val t = tlsMs.remove(call) ?: 0L
        val tf = ttfbMs.remove(call) ?: -1L
        val code = codes.remove(call) ?: 0
        dnsStart.remove(call); connStart.remove(call); tlsStart.remove(call); reqEnd.remove(call)
        val url = call.request().url
        System.err.println("[NET_TRACE] #$id $status code=$code host=${url.host} path=${url.encodedPath} dnsMs=$d connMs=$c tlsMs=$t ttfbMs=$tf totalMs=$total")
    }

    override fun callEnd(call: Call) = logDone(call, "OK")
    override fun callFailed(call: Call, ioe: IOException) = logDone(call, "ERR(${ioe.javaClass.simpleName})")
}

class HttpException(val code: Int) : IllegalStateException("HTTP error $code") {
    fun code(): Int = code
}

class CloudflareChallengeException(message: String) : IOException(message)

interface ProgressListener {
    fun update(bytesRead: Long, contentLength: Long, done: Boolean)
}

class UncaughtExceptionInterceptor : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): Response = chain.proceed(chain.request())
}

class UserAgentInterceptor(private val defaultUserAgentProvider: () -> String) : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
        val req = chain.request()
        val hostUa = DesktopCookieJar.getUserAgent(req.url.host)
        val reqUa = req.header("User-Agent")
        val defaultUa = defaultUserAgentProvider()
        val hasCfClearance = DesktopCookieJar.getCookieHeader(req.url.toString()).contains("cf_clearance=")
        return if (!hostUa.isNullOrBlank() && (hasCfClearance || reqUa == null || reqUa == defaultUa)) {
            chain.proceed(req.newBuilder().header("User-Agent", hostUa).build())
        } else if (reqUa == null) {
            chain.proceed(req.newBuilder().header("User-Agent", defaultUa).build())
        } else {
            chain.proceed(req)
        }
    }
}

object ProjectNoxHostAuth {
    private const val OFFICIAL_HOST = "projectschicksal.org"
    private val refreshClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
    private val refreshLock = Any()

    @Volatile var baseUrl: String = "https://projectschicksal.org"
    @Volatile var accessToken: String = ""
    @Volatile var refreshToken: String = ""
    @Volatile var expiresAtEpochMs: Long = 0L

    fun isNoxHost(url: okhttp3.HttpUrl): Boolean {
        val h = url.host.lowercase()
        if (url.scheme.equals("https", ignoreCase = true) && h == OFFICIAL_HOST) return true
        val configured = baseUrl.trim().trimEnd('/')
        if (configured.isEmpty()) return false
        return runCatching {
            val cu = okhttp3.HttpUrl.Builder()
                .scheme(if (configured.startsWith("http://")) "http" else "https")
                .host(
                    java.net.URI.create(configured).host ?: return false,
                )
                .build()
            h == cu.host.lowercase()
        }.getOrDefault(false)
    }

    fun refreshOnce(failedToken: String): String? {
        synchronized(refreshLock) {
            if (accessToken.isNotBlank() && accessToken != failedToken) {
                return accessToken
            }
            val curRefresh = refreshToken.trim()
            if (curRefresh.isEmpty()) return null
            val targetBase = baseUrl.trim().trimEnd('/').ifEmpty { "https://projectschicksal.org" }
            val bodyJson = org.json.JSONObject().put("refresh_token", curRefresh).toString()
            val req = Request.Builder()
                .url("$targetBase/api/mihon/v1/auth/refresh")
                .header("Accept", "application/json")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                .build()
            return runCatching {
                refreshClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 401 || resp.code == 403) {
                            accessToken = ""
                            refreshToken = ""
                            expiresAtEpochMs = 0L
                        }
                        return null
                    }
                    val txt = resp.body?.string().orEmpty()
                    val obj = org.json.JSONObject(txt)
                    val nextAccess = obj.optString("access_token", "").trim()
                    if (!obj.optBoolean("ok", false) || nextAccess.isEmpty()) return null
                    val nextRefresh = obj.optString("refresh_token", "").trim().ifEmpty { curRefresh }
                    accessToken = nextAccess
                    refreshToken = nextRefresh
                    val expIn = obj.optLong("expires_in", 3600L).coerceAtLeast(60L)
                    expiresAtEpochMs = System.currentTimeMillis() + expIn * 1000L
                    nextAccess
                }
            }.getOrNull()
        }
    }

    fun clear() {
        synchronized(refreshLock) {
            accessToken = ""
            refreshToken = ""
            expiresAtEpochMs = 0L
        }
    }

    fun shutdown() {
        runCatching {
            refreshClient.dispatcher.executorService.shutdownNow()
            refreshClient.connectionPool.evictAll()
        }
    }
}

class ProjectNoxAuthInterceptor : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url
        if (!ProjectNoxHostAuth.isNoxHost(url)) {
            return chain.proceed(req)
        }
        val path = url.encodedPath
        val cleaned = if (path.startsWith("/api/mihon/")) {
            req.newBuilder()
                .removeHeader("Cookie")
                .removeHeader("Origin")
                .removeHeader("Referer")
                .build()
        } else {
            req
        }
        val isProtected = (path.startsWith("/api/mihon/") && !path.startsWith("/api/mihon/v1/auth/")) ||
            path.startsWith("/api/media/") ||
            path.startsWith("/media/") ||
            path.startsWith("/midia/")
        if (!isProtected || cleaned.header("Authorization") != null) {
            return chain.proceed(cleaned)
        }
        val bearer = ProjectNoxHostAuth.accessToken.trim()
        if (bearer.isEmpty()) {
            return chain.proceed(cleaned)
        }
        val resp = chain.proceed(
            cleaned.newBuilder().header("Authorization", "Bearer $bearer").build(),
        )
        if (resp.code == 401) {
            val refreshed = ProjectNoxHostAuth.refreshOnce(bearer)
            if (!refreshed.isNullOrBlank()) {
                resp.close()
                return chain.proceed(
                    cleaned.newBuilder().header("Authorization", "Bearer $refreshed").build(),
                )
            }
        }
        return resp
    }
}

class CloudflareInterceptor : okhttp3.Interceptor {
    private object CfRetryTag

    companion object {
        private val CF_MARKERS = listOf(
            "just a moment",
            "cf-browser-verification",
            "challenge-platform",
            "cf_chl_opt",
            "enable javascript and cookies to continue",
        )
        private val INTERACTIVE_MARKERS = listOf(
            "challenges.cloudflare.com/turnstile",
            "cf-turnstile",
            "cf-turnstile-response",
            "challenge-stage",
            "challenge-error-title",
            "challenge-error-text",
            "challenge-platform/h/",
            "hcaptcha",
            "g-recaptcha",
            "verify you are human",
            "confirme que você é humano",
            "verificando que você é humano",
            "verificando se você é humano",
            "um momento",
        )
        private val NON_NAV_EXTS = listOf(
            ".png", ".jpg", ".jpeg", ".webp", ".gif", ".avif", ".svg", ".ico",
            ".json", ".xml", ".css", ".js", ".woff", ".woff2", ".mp4", ".m3u8", ".ts", ".vtt",
        )
        private val cfLockMap = ConcurrentHashMap<String, Any>()

        fun looksLikeCloudflareChallenge(resp: Response): Boolean {
            val hasMitigated = resp.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true
            if (hasMitigated) return true
            if (resp.code != 403 && resp.code != 503) return false
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("application/json")) return false
            val server = resp.header("Server").orEmpty().lowercase()
            val hasCfServer = server.contains("cloudflare") || resp.header("cf-ray") != null
            if (!hasCfServer) return false
            val peeked = runCatching { resp.peekBody(65_536L).string().lowercase() }.getOrDefault("")
            return CF_MARKERS.any { peeked.contains(it) } || INTERACTIVE_MARKERS.any { peeked.contains(it) }
        }

        internal fun isNonNavigableMediaOrAsset(req: okhttp3.Request): Boolean {
            val path = req.url.encodedPath.lowercase()
            if (NON_NAV_EXTS.any { path.endsWith(it) && !path.endsWith(".json") && !path.endsWith(".xml") }) {
                return true
            }
            val accept = req.header("Accept").orEmpty().lowercase()
            return accept.startsWith("image/") || accept.startsWith("video/") || accept.startsWith("audio/")
        }

        private fun isNavigableDocumentRequest(req: okhttp3.Request): Boolean {
            if (!req.method.equals("GET", ignoreCase = true)) return false
            val path = req.url.encodedPath.lowercase()
            if (NON_NAV_EXTS.any { path.endsWith(it) }) return false
            val accept = req.header("Accept").orEmpty().lowercase()
            if (accept.contains("application/json") || accept.startsWith("image/") || accept.startsWith("video/")) {
                return false
            }
            return true
        }

        internal fun hasInteractiveChallenge(html: String): Boolean {
            val lower = html.lowercase()
            return INTERACTIVE_MARKERS.any { lower.contains(it) }
        }
    }

    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
        val originalReq = chain.request()
        if (originalReq.tag(CfRetryTag::class.java) != null) {
            return chain.proceed(originalReq)
        }
        val firstResp = chain.proceed(originalReq)
        if (!looksLikeCloudflareChallenge(firstResp)) {
            return firstResp
        }
        val cfStartMs = System.currentTimeMillis()
        var challengeUrl = firstResp.request.url
        val firstCfMitigated = firstResp.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true
        val firstBody = runCatching { firstResp.peekBody(32_768L).string() }.getOrDefault("")
        firstResp.close()

        // Never block image/video/asset fetches behind Cloudflare WebView locks.
        if (isNonNavigableMediaOrAsset(originalReq)) {
            System.err.println("[CF_TRACE] host=${challengeUrl.host} action=skip_media totalMs=${System.currentTimeMillis() - cfStartMs}")
            throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Desafio Cloudflare em mídia ${challengeUrl.host}")
        }

        // Passo 1: 1 retry leve com cabeçalhos Sec-Fetch-* apenas para GET HTML quando não é claramente interativo
        var retryBody = firstBody
        if (isNavigableDocumentRequest(originalReq) && !(firstCfMitigated && hasInteractiveChallenge(firstBody))) {
            val navBuilder = originalReq.newBuilder()
                .tag(CfRetryTag::class.java, CfRetryTag)
            if (originalReq.header("Sec-Fetch-Dest") == null) navBuilder.header("Sec-Fetch-Dest", "document")
            if (originalReq.header("Sec-Fetch-Mode") == null) navBuilder.header("Sec-Fetch-Mode", "navigate")
            if (originalReq.header("Sec-Fetch-Site") == null) navBuilder.header("Sec-Fetch-Site", "none")
            if (originalReq.header("Sec-Fetch-User") == null) navBuilder.header("Sec-Fetch-User", "?1")
            if (originalReq.header("Upgrade-Insecure-Requests") == null) navBuilder.header("Upgrade-Insecure-Requests", "1")
            val retryResp = chain.proceed(navBuilder.build())
            if (!looksLikeCloudflareChallenge(retryResp)) {
                System.err.println("[CF_TRACE] host=${retryResp.request.url.host} action=sec_fetch_pass totalMs=${System.currentTimeMillis() - cfStartMs}")
                return retryResp
            }
            challengeUrl = retryResp.request.url
            retryBody = runCatching { retryResp.peekBody(32_768L).string() }.getOrDefault(firstBody)
            retryResp.close()
        }

        val originalHost = originalReq.url.host.lowercase()
        val challengeHost = challengeUrl.host.lowercase()
        val challengeRequest = if (challengeUrl != originalReq.url) {
            originalReq.newBuilder().url(challengeUrl).build()
        } else {
            originalReq
        }
        val urlStr = challengeUrl.toString()
        val wvTargetUrl = if (originalReq.method != "GET" || challengeUrl.encodedPath.startsWith("/api/")) {
            val portPart = if (challengeUrl.port != okhttp3.HttpUrl.defaultPort(challengeUrl.scheme)) ":${challengeUrl.port}" else ""
            "${challengeUrl.scheme}://${challengeUrl.host}$portPart/"
        } else {
            urlStr
        }
        // Passo 2: WebView headless/interativa real (se disponível) para coletar cookies + User-Agent pareados
        if (android.webkit.WebViewRpcBridge.isAvailable()) {
            val prevCookie = DesktopCookieJar.getCookieHeader(urlStr)
            val prevUa = DesktopCookieJar.getUserAgent(challengeHost).orEmpty()
            val hostLock = cfLockMap.computeIfAbsent(challengeHost) { Any() }
            if (Thread.currentThread().isInterrupted) {
                throw java.io.InterruptedIOException("Cloudflare check cancelled")
            }
            val resolvedHtml = synchronized(hostLock) {
                if (Thread.currentThread().isInterrupted) {
                    throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Verificação cancelada em $urlStr")
                }
                val curCookie = DesktopCookieJar.getCookieHeader(urlStr)
                val curUa = DesktopCookieJar.getUserAgent(challengeHost).orEmpty()
                val alreadySolved = (curCookie != prevCookie && curCookie.contains("cf_clearance=")) ||
                    (curUa.isNotBlank() && curUa != prevUa && curCookie.contains("cf_clearance="))
                if (alreadySolved) {
                    System.err.println("[CF_TRACE] host=$challengeHost action=reused_clearance detectMs=${System.currentTimeMillis() - cfStartMs}")
                    ""
                } else {
                    val wv = android.webkit.WebView(null)
                    val wvId = wv.instanceId
                    try {
                        val pk = android.webkit.WebViewRpcBridge.deriveProfileKey(wvTargetUrl)
                        wv.setProfileKey(pk)
                        val ua = DesktopCookieJar.getUserAgent(challengeHost)
                            ?: DesktopCookieJar.getUserAgent(originalHost)
                            ?: originalReq.header("User-Agent")
                            ?: ""
                        val headersMap = mutableMapOf<String, String>()
                        originalReq.header("Referer")?.let { headersMap["Referer"] = it }
                        val wvLoadStart = System.currentTimeMillis()
                        android.webkit.WebViewRpcBridge.loadUrl(wv, null, null, wvId, pk, wvTargetUrl, ua, headersMap)
                        val wvLoadMs = System.currentTimeMillis() - wvLoadStart
                        var sampleHtml = if (Thread.currentThread().isInterrupted) {
                            ""
                        } else {
                            runCatching {
                                android.webkit.WebViewRpcBridge.evalJs(wv, wvId, "document.documentElement ? document.documentElement.outerHTML.slice(0,32768) : ''")
                            }.getOrDefault("")
                        }
                        val hasNewClearance = {
                            val nowCk = DesktopCookieJar.getCookieHeader(urlStr)
                            nowCk.contains("cf_clearance=") && (nowCk != prevCookie || !wv.isLastLoadChallengeDetected())
                        }
                        val needsInteractive = wv.isLastLoadInteractiveChallenge() ||
                            wv.isLastLoadChallengeDetected() ||
                            hasInteractiveChallenge(sampleHtml) ||
                            hasInteractiveChallenge(retryBody)
                        System.err.println("[CF_TRACE] host=$challengeHost wvLoadMs=$wvLoadMs detectMs=${System.currentTimeMillis() - cfStartMs} cfChallenge=${wv.isLastLoadChallengeDetected()} interactive=${wv.isLastLoadInteractiveChallenge()} needsInteractive=$needsInteractive hasNewClearance=${hasNewClearance()}")
                        // Android/Mihon parity: headless loadUrl above handles automatic JS challenges.
                        // When a human interactive challenge is detected and no clearance was earned,
                        // fail fast so the UI immediately offers the integrated WebView without blocking
                        // the RPC thread for 180s. (Explicit extension Turnstile dialogs via Dialog.java
                        // keep using setInteractiveVisible.)
                        if (needsInteractive && !hasNewClearance()) {
                            System.err.println("[CF_TRACE] host=$challengeHost action=fail_fast_interactive totalMs=${System.currentTimeMillis() - cfStartMs}")
                            throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Verificação de segurança necessária em $urlStr")
                        }
                        sampleHtml
                    } catch (cf: CloudflareChallengeException) {
                        throw cf
                    } catch (_: InterruptedException) {
                        throw java.io.InterruptedIOException("Cloudflare check cancelled")
                    } catch (_: Throwable) {
                        ""
                    } finally {
                        wv.destroyNonBlocking()
                    }
                }
            }
            val refreshedUa = DesktopCookieJar.getUserAgent(challengeHost)
                ?: DesktopCookieJar.getUserAgent(originalHost)
            if (!refreshedUa.isNullOrBlank() && challengeHost != originalHost) {
                DesktopCookieJar.setUserAgent(originalHost, refreshedUa)
            }
            // Retry against the resolved challengeRequest without freezing a single-host Cookie header
            // so OkHttp's DesktopCookieJar supplies matching cookies across apex <-> www. redirects.
            val finalBuilder = challengeRequest.newBuilder()
                .removeHeader("Cookie")
                .tag(CfRetryTag::class.java, CfRetryTag)
            if (!refreshedUa.isNullOrBlank()) finalBuilder.header("User-Agent", refreshedUa)
            val afterWvResp = chain.proceed(finalBuilder.build())
            if (!looksLikeCloudflareChallenge(afterWvResp)) {
                return afterWvResp
            }
            val afterBody = runCatching { afterWvResp.peekBody(32_768L).string() }.getOrDefault(resolvedHtml)
            afterWvResp.close()
            if (hasInteractiveChallenge(afterBody) || hasInteractiveChallenge(resolvedHtml) || hasInteractiveChallenge(retryBody)) {
                throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Desafio interativo Cloudflare em $urlStr")
            }
            throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Bloqueio Cloudflare persistente em $urlStr")
        }

        // Passo 3: Sem WebView RPC ou desafio interativo visível (Turnstile/CAPTCHA nunca é burlado)
        throw CloudflareChallengeException("SOURCE_CLOUDFLARE_INTERACTIVE: Desafio interativo Cloudflare em $urlStr")
    }
}

open class NetworkHelper(
    val defaultUserAgent: String = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Mobile Safari/537.36",
) {
    open val client: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .dns(NoxDns)
            .fastFallback(false)
            .cookieJar(DesktopCookieJar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(ProjectNoxAuthInterceptor())
            .addInterceptor(CloudflareInterceptor())
        if (System.getenv("NOX_BRIDGE_NET_TRACE") == "1") {
            builder.eventListener(NetTraceListener)
        }
        builder.build()
    }

    open val cloudflareClient: OkHttpClient
        get() = client

    open fun defaultUserAgentProvider(): String = defaultUserAgent
}
