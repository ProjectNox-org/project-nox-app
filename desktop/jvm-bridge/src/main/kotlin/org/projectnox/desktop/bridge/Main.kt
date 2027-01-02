package org.projectnox.desktop.bridge

import android.app.Application
import android.preference.PreferenceManager
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.DesktopCookieJar
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.StoredCookie
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.getSourcePreferences
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uy.kohesive.injekt.InjektRegistry
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

private val json = Json { ignoreUnknownKeys = true }
private val MAX_LINE_BYTES = 4 * 1024 * 1024
private val MAX_IMAGE_BYTES = 20 * 1024 * 1024
private val lastActivity = AtomicLong(System.currentTimeMillis())
private val inFlight = AtomicInteger(0)
private val outLock = Any()
internal val loadedSources = ConcurrentHashMap<Long, Source>()
internal val loadedAnimeSources = ConcurrentHashMap<Long, AnimeSource>()
private val classLoaders = CopyOnWriteArrayList<URLClassLoader>()
private val classLoadersByJar = ConcurrentHashMap<String, URLClassLoader>()
private val mangaSourceIdsByJar = ConcurrentHashMap<String, CopyOnWriteArrayList<Long>>()
private val animeSourceIdsByJar = ConcurrentHashMap<String, CopyOnWriteArrayList<Long>>()
@Volatile private var bridgeDataDir: File = File(System.getProperty("user.home") ?: ".", ".nox-bridge")
@Volatile private var bridgeNetwork: NetworkHelper? = null
private val coverFallbackClient: okhttp3.OkHttpClient by lazy {
    okhttp3.OkHttpClient.Builder()
        .dns(eu.kanade.tachiyomi.network.NoxDns)
        .cookieJar(eu.kanade.tachiyomi.network.DesktopCookieJar)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()
}
private val MEDIA_RPC_METHODS = setOf("fetch_cover", "fetch_image", "fetch_page_image")
private val INLINE_RPC_METHODS = setOf("ping", "keiyoushi_status", "cancel_request")
internal const val DEFAULT_HOSTER_CONCURRENCY = 4
internal const val DEFAULT_HOSTER_TIMEOUT_MS = 12_000L
internal const val DEFAULT_VIDEO_RESOLVE_TIMEOUT_MS = 6_000L
private const val ANIME_VIDEOS_CACHE_TTL_MS = 300_000L
private const val ANIME_VIDEOS_CACHE_MAX_ENTRIES = 256
private const val VIDEO_PREFERRED_GRACE_MS = 250L

private data class AnimeVideosCacheEntry(
    val value: JsonObject,
    val expiresAtMs: Long,
)

private val animeVideosCache = java.util.Collections.synchronizedMap(
    object : java.util.LinkedHashMap<String, AnimeVideosCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnimeVideosCacheEntry>?): Boolean =
            size > ANIME_VIDEOS_CACHE_MAX_ENTRIES
    }
)
private val animeVideosFlights = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<JsonObject>>()
private val videoResolveCounter = AtomicInteger(1)
private val videoResolvePool = Executors.newFixedThreadPool(8) { r ->
    Thread(r, "nox-vid-resolve-${videoResolveCounter.getAndIncrement()}").apply { isDaemon = true }
}
private val videoResolveSem = java.util.concurrent.Semaphore(6)
private val pageListSem = java.util.concurrent.Semaphore(3)
private val pageRequestLru = java.util.Collections.synchronizedMap(
    object : java.util.LinkedHashMap<String, okhttp3.Request>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, okhttp3.Request>?): Boolean = size > 4096
    }
)

internal fun classifyBridgeError(t: Throwable): Pair<String, String> {
    if (t is UnsupportedDesktopApiException) {
        return when {
            t.code.startsWith("SOURCE_") -> t.code to (t.message ?: t.code)
            t.code == "LATEST_NOT_SUPPORTED" || t.code == "AUTH_OR_CHALLENGE_REQUIRED" -> t.code to (t.message ?: t.code)
            else -> "UNSUPPORTED_API" to (t.message ?: "Unsupported desktop API")
        }
    }
    // Pass 1: inspect the ENTIRE cause chain for specific classifications BEFORE falling back
    // to generic IOException (OkHttp wraps CloudflareChallengeException, UnsupportedDesktopApiException,
    // VerifyError/LinkageError, and PT-BR login/WebView notices inside IOException!).
    var cur: Throwable? = t
    var depth = 0
    while (cur != null && depth < 12) {
        val msg = cur.message.orEmpty()
        val low = msg.lowercase()
        when {
            cur is UnsupportedDesktopApiException -> {
                val c = when {
                    cur.code.startsWith("SOURCE_") -> cur.code
                    cur.code == "LATEST_NOT_SUPPORTED" || cur.code == "AUTH_OR_CHALLENGE_REQUIRED" -> cur.code
                    else -> "UNSUPPORTED_API"
                }
                return c to (cur.message ?: c)
            }
            cur is eu.kanade.tachiyomi.network.CloudflareChallengeException ->
                return "SOURCE_CLOUDFLARE_INTERACTIVE" to msg.take(280)
            cur is TimeoutException || cur is java.net.SocketTimeoutException ->
                return "SOURCE_TIMEOUT" to "Tempo limite excedido ao acessar a fonte (${msg.take(240)})"
            cur is java.net.UnknownHostException ->
                return "SOURCE_DNS_FAILED" to "Falha de DNS ao resolver o servidor da fonte (${msg.take(240)})"
            cur is javax.net.ssl.SSLException ->
                return "SOURCE_TLS_FAILED" to "Falha TLS/SSL ao conectar à fonte (${msg.take(240)})"
            cur is OutOfMemoryError ->
                return "SOURCE_OOM" to "Memória insuficiente no worker JVM ao executar a fonte (${msg.take(180)})"
            cur is LinkageError ->
                return "SOURCE_INCOMPATIBLE_RUNTIME" to "Incompatibilidade de API/bytecode da extensão (${cur::class.simpleName}: ${msg.take(220)})"
            cur is eu.kanade.tachiyomi.network.HttpException -> {
                val c = cur.code
                val code = when {
                    c == 401 -> "SOURCE_AUTH_REQUIRED"
                    (c == 403 || c == 503) && (low.contains("cloudflare") || low.contains("challenge") || low.contains("just a moment")) ->
                        "SOURCE_CLOUDFLARE_INTERACTIVE"
                    c == 451 -> "SOURCE_GEO_BLOCKED"
                    c in 400..499 -> "SOURCE_HTTP_4XX"
                    c in 500..599 -> "SOURCE_HTTP_5XX"
                    else -> "SOURCE_EXTRACTOR_FAILED"
                }
                return code to "HTTP $c: ${msg.take(240)}"
            }
            low.contains("verifyerror") || low.contains("linkageerror") ||
                low.contains("nosuchmethoderror") || low.contains("noclassdeffounderror") ||
                low.contains("incompatibleclasschangeerror") || low.contains("classformaterror") ->
                return "SOURCE_INCOMPATIBLE_RUNTIME" to "Incompatibilidade de bytecode/API da extensão (${msg.take(240)})"
            low.contains("unsupporteddesktopapiexception") || low.contains("unsupported desktop api") ||
                low.contains("android.webkit.webview") ->
                return "UNSUPPORTED_API" to msg.take(280)
            low.contains("captcha cancelled") || low.contains("captcha canceled") ->
                return "CANCELLED" to "Verificação cancelada pelo usuário."
            low.contains("captcha failed") ||
                low.contains("challenge not solved") ||
                low.contains("captcha didn't load") ||
                low.contains("internal cloudflare error") ||
                low.contains("challenge failed in this browser") ||
                low.contains("webview doesn't support captcha") ->
                return "SOURCE_CLOUDFLARE_INTERACTIVE" to "Verificação de segurança solicitada pela fonte ($msg).".take(280)
            low.contains("source_cloudflare_interactive") ||
                (low.contains("cloudflare") && (low.contains("challenge") || low.contains("turnstile"))) ||
                low.contains("captcha needs interaction") ||
                low.contains("abra a webview") ||
                low.contains("abra o episódio na webview") ||
                low.contains("abra o episodio na webview") ||
                low.contains("app isn't in the foreground") ||
                low.contains("verification required") ||
                low.contains("verificação do site") ||
                low.contains("verificacao do site") ||
                low.contains("android system webview") ->
                return "SOURCE_CLOUDFLARE_INTERACTIVE" to "Verificação interativa solicitada pela fonte. Abra a WebView integrada, conclua a verificação e recarregue. (${msg.take(180)})"
            (low.contains("login") && (low.contains("required") || low.contains("obrigatório") || low.contains("obrigatorio") ||
                low.contains("autentic") || low.contains("faça login") || low.contains("faca login") ||
                low.contains("faça o login") || low.contains("faca o login") ||
                low.contains("fazer login") || low.contains("exige login") || low.contains("sua conta"))) ||
                low.contains("estar autenticado") ||
                low.contains("configure e-mail") || low.contains("e-mail e senha") ||
                low.contains("insira email") || low.contains("email e senha") ->
                return "SOURCE_AUTH_REQUIRED" to msg.take(280)
            low.contains("geo") && low.contains("block") ->
                return "SOURCE_GEO_BLOCKED" to msg.take(280)
            low.contains("no videos") || low.contains("empty_hoster") ||
                low.contains("nenhuma imagem válida") || low.contains("nenhuma imagem valida") ->
                return "SOURCE_EMPTY_RESULTS" to msg.take(280)
            Regex("""\bhttp\s+(4\d\d|5\d\d)\b""").containsMatchIn(low) -> {
                val c = Regex("""\bhttp\s+(4\d\d|5\d\d)\b""").find(low)?.groupValues?.get(1)?.toIntOrNull() ?: 500
                val code = when {
                    c == 401 -> "SOURCE_AUTH_REQUIRED"
                    (c == 403 || c == 503) && (low.contains("cloudflare") || low.contains("challenge") || low.contains("just a moment")) ->
                        "SOURCE_CLOUDFLARE_INTERACTIVE"
                    c == 451 -> "SOURCE_GEO_BLOCKED"
                    c in 400..499 -> "SOURCE_HTTP_4XX"
                    else -> "SOURCE_HTTP_5XX"
                }
                return code to "HTTP $c: ${msg.take(240)}"
            }
        }
        cur = cur.cause
        depth++
    }
    // Pass 2: generic network/I/O errors
    cur = t
    depth = 0
    while (cur != null && depth < 12) {
        if (cur is java.io.IOException && cur !is java.io.FileNotFoundException) {
            return "SOURCE_IO_FAILED" to "Erro de rede/I/O ao acessar a fonte (${cur::class.simpleName}: ${cur.message.orEmpty().take(220)})"
        }
        cur = cur.cause
        depth++
    }
    val cause = t.cause?.let { c -> " | cause=${c::class.simpleName}: ${c.message ?: ""}" } ?: ""
    val msg = ("${t::class.simpleName}: ${t.message ?: ""}$cause").take(512)
    return "SOURCE_EXTRACTOR_FAILED" to msg
}

internal class ActiveRequest(
    @Volatile var mainFuture: Future<*>? = null,
    @Volatile var cancelled: Boolean = false,
    val children: CopyOnWriteArrayList<Future<*>> = CopyOnWriteArrayList(),
    val webViews: CopyOnWriteArrayList<android.webkit.WebView> = CopyOnWriteArrayList(),
) {
    fun cancelAll() {
        cancelled = true
        webViews.forEach { wv -> runCatching { wv.destroyNonBlocking() } }
        webViews.clear()
        children.forEach { it.cancel(true) }
        mainFuture?.cancel(true)
    }
}

private val activeRequests = ConcurrentHashMap<Long, ActiveRequest>()
private val currentRequestId = ThreadLocal<Long?>()
private val hosterCounter = AtomicInteger(1)
private val hosterPool = Executors.newFixedThreadPool(DEFAULT_HOSTER_CONCURRENCY) { r ->
    Thread(r, "nox-hoster-${hosterCounter.getAndIncrement()}").apply { isDaemon = true }
}

internal fun parseRequestId(el: JsonElement?): Long? {
    val prim = el as? JsonPrimitive ?: return null
    return prim.longOrNull ?: prim.content.trim().toLongOrNull()
}

internal fun isCurrentRequestCancelled(): Boolean {
    if (Thread.currentThread().isInterrupted) return true
    val reqId = currentRequestId.get() ?: return false
    return activeRequests[reqId]?.cancelled == true
}

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("Usage: --convert <apk> <outJar> <outMetaJson> | --serve [--data-dir <dir>] [--idle-sec <sec>]")
        exitProcess(2)
    }
    when (args[0]) {
        "--convert" -> {
            if (args.size < 4) {
                System.err.println("Usage: --convert <apk> <outJar> <outMetaJson>")
                exitProcess(2)
            }
            val meta = ApkConverter.convert(File(args[1]), File(args[2]), File(args[3]))
            println("OK converted ${meta.packageName} v${meta.versionName} (${meta.dexCount} dex)")
        }
        "--serve" -> {
            var dataDir = File(System.getProperty("java.io.tmpdir"), "nox-ext-data")
            var idleSec = 120L
            var i = 1
            while (i < args.size) {
                when (args[i]) {
                    "--data-dir" -> if (i + 1 < args.size) { dataDir = File(args[++i]) }
                    "--idle-sec" -> if (i + 1 < args.size) { idleSec = args[++i].toLongOrNull() ?: 120L }
                }
                i++
            }
            serve(dataDir, idleSec)
        }
        else -> {
            System.err.println("Unknown flag: ${args[0]}")
            exitProcess(2)
        }
    }
}

private fun shutdownBridgeResources(
    generalPool: java.util.concurrent.ExecutorService,
    mediaPool: java.util.concurrent.ExecutorService,
    watchdog: java.util.concurrent.ScheduledExecutorService,
    gracefulMs: Long,
) {
    // Disable reverse-RPC transport FIRST so no late destroy() can deadlock waiting on wvRespId.
    android.webkit.WebViewRpcBridge.shutdownTransport()
    activeRequests.values.forEach { it.cancelAll() }
    activeRequests.clear()
    generalPool.shutdown()
    mediaPool.shutdown()
    hosterPool.shutdown()
    videoResolvePool.shutdown()
    if (gracefulMs > 0L) {
        val deadline = System.currentTimeMillis() + gracefulMs
        runCatching { generalPool.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(1L), TimeUnit.MILLISECONDS) }
        runCatching { mediaPool.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(1L), TimeUnit.MILLISECONDS) }
        runCatching { hosterPool.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(1L), TimeUnit.MILLISECONDS) }
        runCatching { videoResolvePool.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(1L), TimeUnit.MILLISECONDS) }
    }
    generalPool.shutdownNow()
    mediaPool.shutdownNow()
    hosterPool.shutdownNow()
    videoResolvePool.shutdownNow()
    watchdog.shutdownNow()
    runCatching {
        bridgeNetwork?.client?.let { c ->
            c.dispatcher.executorService.shutdownNow()
            c.connectionPool.evictAll()
        }
    }
    runCatching {
        coverFallbackClient.dispatcher.executorService.shutdownNow()
        coverFallbackClient.connectionPool.evictAll()
    }
    runCatching { eu.kanade.tachiyomi.network.ProjectNoxHostAuth.shutdown() }
    loadedSources.values.forEach { s ->
        if (s is HttpSource) {
            runCatching { s.client.dispatcher.executorService.shutdownNow(); s.client.connectionPool.evictAll() }
        }
    }
    loadedAnimeSources.values.forEach { s ->
        if (s is AnimeHttpSource) {
            runCatching { s.client.dispatcher.executorService.shutdownNow(); s.client.connectionPool.evictAll() }
        }
    }
    synchronized(pageRequestLru) { pageRequestLru.clear() }
    classLoaders.forEach { cl -> runCatching { cl.close() } }
    classLoaders.clear()
    classLoadersByJar.clear()
    mangaSourceIdsByJar.clear()
    animeSourceIdsByJar.clear()
}

private fun serve(dataDir: File, idleSec: Long) {
    dataDir.mkdirs()
    bridgeDataDir = dataDir
    System.setProperty("nox.bridge.data.dir", dataDir.absolutePath)
    // Optional Conscrypt TLS provider (safe fallback to JSSE if sandbox blocks native library loading)
    runCatching {
        val provider = org.conscrypt.Conscrypt.newProvider()
        java.security.Security.insertProviderAt(provider, 1)
        System.err.println("[BRIDGE] Conscrypt TLS provider enabled: ${provider.name} ${provider.versionStr}")
    }.onFailure { e ->
        System.err.println("[BRIDGE] Conscrypt fallback to JSSE: ${e.javaClass.simpleName}: ${e.message}")
    }
    // Register embedded Keiyoushi Runtime v1 BEFORE any extension classloader loads
    KeiyoushiRuntimeBridge.register()
    DesktopCookieJar.init(File(dataDir, "files/cookies.json"))
    val app = Application(dataDir)
    val network = NetworkHelper()
    bridgeNetwork = network
    val extJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    InjektRegistry.registerSingleton(Application::class.java, app)
    InjektRegistry.registerSingleton(android.content.Context::class.java, app)
    InjektRegistry.registerSingleton(NetworkHelper::class.java, network)
    InjektRegistry.registerSingleton(Json::class.java, extJson)
    InjektRegistry.registerSingleton(
        kotlinx.serialization.protobuf.ProtoBuf::class.java,
        kotlinx.serialization.protobuf.ProtoBuf.Default,
    )

    // Separate bounded lanes so slow cover/image fetches never starve catalog/search/episode/video RPCs
    val generalCounter = AtomicInteger(1)
    val generalPool = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "nox-rpc-${generalCounter.getAndIncrement()}").apply { isDaemon = true }
    }
    val mediaCounter = AtomicInteger(1)
    val mediaPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "nox-media-${mediaCounter.getAndIncrement()}").apply { isDaemon = true }
    }

    // Idle watchdog so the JVM helper never lingers indefinitely
    val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "nox-idle-watchdog").apply { isDaemon = true }
    }
    if (idleSec > 0) {
        watchdog.scheduleAtFixedRate({
            val idleMs = System.currentTimeMillis() - lastActivity.get()
            if (inFlight.get() == 0 && idleMs > idleSec * 1000L) {
                System.err.println("[BRIDGE] Idle timeout (${idleSec}s) reached, shutting down.")
                shutdownBridgeResources(generalPool, mediaPool, watchdog, 500L)
                exitProcess(0)
            }
        }, 10, 10, TimeUnit.SECONDS)
    }

    fun dispatchRpc(
        out: java.io.PrintStream,
        id: JsonElement?,
        method: String,
        params: JsonObject,
        reqId: Long? = null,
        active: ActiveRequest? = null,
    ) {
        inFlight.incrementAndGet()
        lastActivity.set(System.currentTimeMillis())
        if (reqId != null) currentRequestId.set(reqId)
        try {
            val resp = try {
                if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                    errorJson(id, "CANCELLED", "Request cancelled")
                } else {
                    val result = handleCommand(method, params)
                    if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                        errorJson(id, "CANCELLED", "Request cancelled")
                    } else {
                        okJson(id, result)
                    }
                }
            } catch (_: InterruptedException) {
                errorJson(id, "CANCELLED", "Request cancelled")
            } catch (e: UnsupportedDesktopApiException) {
                val (code, msg) = classifyBridgeError(e)
                errorJson(id, code, msg)
            } catch (t: Throwable) {
                if (active?.cancelled == true || t is java.util.concurrent.CancellationException || t.cause is InterruptedException) {
                    errorJson(id, "CANCELLED", "Request cancelled")
                } else {
                    val (code, msg) = classifyBridgeError(t)
                    val trace = (t.cause ?: t).stackTrace.take(6).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                    System.err.println("[BRIDGE-ERR] $method [$code] -> $msg | $trace")
                    errorJson(id, code, msg)
                }
            }
            writeJson(out, resp)
        } finally {
            if (reqId != null) {
                currentRequestId.remove()
                if (active != null) activeRequests.remove(reqId, active)
            }
            // Clear interrupt status so cancelled requests never poison pooled workers
            Thread.interrupted()
            lastActivity.set(System.currentTimeMillis())
            inFlight.decrementAndGet()
        }
    }

    val out = java.io.PrintStream(System.out, true, Charsets.UTF_8)
    System.setOut(System.err)
    android.webkit.WebViewRpcBridge.registerStdioSender { raw -> writeJson(out, raw) }
    android.webkit.WebViewRpcBridge.setWebViewLifecycleHooks(
        { wv ->
            val rid = currentRequestId.get()
            if (rid != null) activeRequests[rid]?.webViews?.add(wv)
        },
        { wv ->
            val rid = currentRequestId.get()
            if (rid != null) activeRequests[rid]?.webViews?.remove(wv)
        },
    )
    if (android.webkit.WebViewRpcBridge.isAvailable()) {
        // Schedule after stdin reader loop starts so stdio reverse-RPC never deadlocks during startup.
        watchdog.schedule({
            runCatching { android.webkit.WebViewRpcBridge.refreshEngineInfo() }
        }, 250L, TimeUnit.MILLISECONDS)
    }
    val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    try {
        while (true) {
            val line = reader.readLine() ?: break
            lastActivity.set(System.currentTimeMillis())
            if (line.isBlank()) continue
            if (line.length > MAX_LINE_BYTES) {
                writeJson(out, errorJson(null, "REQUEST_TOO_LARGE", "IPC message exceeds max size"))
                continue
            }

            val req = try {
                json.parseToJsonElement(line).jsonObject
            } catch (e: Exception) {
                writeJson(out, errorJson(null, "INVALID_JSON", e.message ?: "Bad JSON"))
                continue
            }
            val wvRespId = (req["wvRespId"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            if (wvRespId != null) {
                android.webkit.WebViewRpcBridge.deliverStdioResponse(wvRespId, req["wvResp"]?.toString() ?: "{}")
                continue
            }
            val id = req["id"]
            val reqId = parseRequestId(id)
            val method = req["method"]?.jsonPrimitive?.content ?: ""
            val params = req["params"] as? JsonObject ?: JsonObject(emptyMap())

            if (method == "shutdown") {
                android.webkit.WebViewRpcBridge.shutdownTransport()
                writeJson(out, okJson(id, buildJsonObject { put("bye", true) }))
                shutdownBridgeResources(generalPool, mediaPool, watchdog, 1500L)
                exitProcess(0)
            }

            if (method in INLINE_RPC_METHODS) {
                dispatchRpc(out, id, method, params)
                continue
            }

            val targetPool = if (method in MEDIA_RPC_METHODS) mediaPool else generalPool
            val active = if (reqId != null) ActiveRequest().also { activeRequests[reqId] = it } else null
            try {
                val future = targetPool.submit { dispatchRpc(out, id, method, params, reqId, active) }
                if (active != null) {
                    active.mainFuture = future
                    if (active.cancelled) {
                        future.cancel(true)
                    }
                }
            } catch (_: RejectedExecutionException) {
                if (reqId != null && active != null) activeRequests.remove(reqId, active)
                writeJson(out, errorJson(id, "SHUTTING_DOWN", "Bridge worker is shutting down"))
            }
        }
    } finally {
        android.webkit.WebViewRpcBridge.shutdownTransport()
        shutdownBridgeResources(generalPool, mediaPool, watchdog, 500L)
        exitProcess(0)
    }
}

private fun handleCommand(method: String, params: JsonObject): JsonElement = when (method) {
    "ping" -> buildJsonObject {
        put("ok", true)
        put("pid", ProcessHandle.current().pid())
        put("javaVersion", System.getProperty("java.version") ?: "unknown")
        put("loadedSources", loadedSources.size)
        put("keiyoushiRuntime", KeiyoushiRuntimeBridge.VERSION_NAME)
    }
    "keiyoushi_status" -> {
        val m = KeiyoushiRuntimeBridge.statusMap()
        buildJsonObject {
            put("installed", m["installed"] == true)
            put("embedded", true)
            put("versionCode", (m["versionCode"] as? Int) ?: KeiyoushiRuntimeBridge.VERSION_CODE)
            put("versionName", m["versionName"]?.toString() ?: KeiyoushiRuntimeBridge.VERSION_NAME)
            put("upstreamCommit", KeiyoushiRuntimeBridge.UPSTREAM_COMMIT)
            put("license", "Apache-2.0")
            put("module", "webviewpatch (api 1-2)")
            put("requestedWithState", "applied")
        }
    }
    "cancel_request" -> cancelRequest(params)
    "load_extension" -> loadExtension(params)
    "unload_extension" -> unloadExtension(params)
    "manga_popular" -> mangaPopular(params)
    "manga_latest" -> mangaLatest(params)
    "search_manga" -> searchManga(params)
    "manga_details" -> mangaDetails(params)
    "chapter_list" -> chapterList(params)
    "page_list" -> pageList(params)
    "anime_popular" -> animePopular(params)
    "anime_latest" -> animeLatest(params)
    "anime_search" -> animeSearch(params)
    "anime_details" -> animeDetails(params)
    "anime_episodes" -> animeEpisodes(params)
    "anime_videos" -> animeVideos(params)
    "latest" -> latestUnified(params)
    "get_filters" -> getFiltersRpc(params)
    "fetch_image" -> fetchImage(params)
    "fetch_cover" -> fetchCover(params)
    "get_source_preferences" -> getSourcePreferencesRpc(params)
    "set_source_preference" -> setSourcePreferenceRpc(params)
    "reset_source_preferences" -> resetSourcePreferencesRpc(params)
    "get_cookies" -> getCookiesRpc(params)
    "set_cookies" -> setCookiesRpc(params)
    "clear_cookies" -> clearCookiesRpc(params)
    "set_nox_host_auth" -> setNoxHostAuthRpc(params)
    "clear_nox_host_auth" -> clearNoxHostAuthRpc(params)
    "get_nox_host_auth" -> getNoxHostAuthRpc()
    "cs3_load" -> cs3Load(params, Application(File(bridgeDataDir, "cs3-data").apply { mkdirs() }))
    "cs3_provider_info" -> cs3ProviderInfo(params)
    "cs3_home" -> cs3Home(params)
    "cs3_search" -> cs3Search(params)
    "cs3_load_details" -> cs3LoadDetails(params)
    "cs3_extract_links" -> cs3ExtractLinks(params)
    "probe_read_file" -> probeReadFile(params)
    "novel_popular" -> NovelRuntime.popular(params)
    "novel_latest" -> NovelRuntime.latest(params)
    "novel_filters" -> NovelRuntime.filters(params)
    "novel_search" -> NovelRuntime.search(params)
    "novel_details" -> NovelRuntime.details(params)
    "novel_chapter_content" -> NovelRuntime.chapterContent(params)
    else -> throw IllegalArgumentException("Unknown method: $method")
}

private class SafeRegexClassLoader(
    urls: Array<java.net.URL>,
    parent: ClassLoader
) : URLClassLoader(urls, parent) {
    override fun findClass(name: String): Class<*> {
        val path = name.replace('.', '/') + ".class"
        val res = findResource(path) ?: return super.findClass(name)
        val raw = res.openStream().use { it.readBytes() }
        val patched = rewriteRecursiveRegexLiterals(raw)
        return defineClass(name, patched, 0, patched.size)
    }
}

internal fun rewriteRecursiveRegexLiterals(classBytes: ByteArray): ByteArray {
    var changed = false
    val cr = org.objectweb.asm.ClassReader(classBytes)
    val cw = org.objectweb.asm.ClassWriter(cr, 0)
    val cv = object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, cw) {
        override fun visitMethod(
            access: Int,
            name: String?,
            descriptor: String?,
            signature: String?,
            exceptions: Array<out String>?
        ): org.objectweb.asm.MethodVisitor {
            val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
            return object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9, mv) {
                override fun visitLdcInsn(value: Any?) {
                    if (value is String) {
                        var v = value
                        if (v.contains("(?:[^'\\\\]|\\\\.)*")) {
                            v = v.replace("(?:[^'\\\\]|\\\\.)*", "(?:[^'\\\\]++|\\\\.)*+")
                            changed = true
                        }
                        if (v.contains("(?:[^\"\\\\]|\\\\.)*")) {
                            v = v.replace("(?:[^\"\\\\]|\\\\.)*", "(?:[^\"\\\\]++|\\\\.)*+")
                            changed = true
                        }
                        super.visitLdcInsn(v)
                    } else {
                        super.visitLdcInsn(value)
                    }
                }
            }
        }
    }
    cr.accept(cv, 0)
    return if (changed) cw.toByteArray() else classBytes
}

internal fun resolveExtensionClassName(pkgName: String, extClassRaw: String, jarPath: String): Pair<String, String> {
    val trimmedPkg = pkgName.trim()
    val trimmedCls = extClassRaw.trim()
    if (!trimmedCls.startsWith(".")) {
        return trimmedPkg to trimmedCls
    }
    val resolvedPkg = if (trimmedPkg.isNotBlank()) {
        trimmedPkg
    } else {
        readSiblingMetaPackageName(jarPath)
    }
    if (resolvedPkg.isBlank()) {
        throw IllegalArgumentException(
            "extensionClass '$trimmedCls' starts with '.' but packageName was not provided and no sibling .meta.json was found"
        )
    }
    return resolvedPkg to "$resolvedPkg$trimmedCls"
}

private fun readSiblingMetaPackageName(jarPath: String): String {
    if (!jarPath.endsWith(".jar", ignoreCase = true)) return ""
    val metaFile = File(jarPath.dropLast(4) + ".meta.json")
    if (!metaFile.isFile) return ""
    return runCatching {
        val obj = json.parseToJsonElement(metaFile.readText(Charsets.UTF_8)).jsonObject
        obj["packageName"]?.jsonPrimitive?.content?.trim().orEmpty()
    }.getOrDefault("")
}

private fun cancelRequest(params: JsonObject): JsonObject {
    val targetId = parseRequestId(params["id"] ?: params["requestId"])
        ?: throw IllegalArgumentException("Missing or invalid request id")
    val active = activeRequests.remove(targetId)
    val cancelled = if (active != null) {
        active.cancelAll()
        true
    } else {
        false
    }
    return buildJsonObject {
        put("ok", true)
        put("id", targetId)
        put("cancelled", cancelled)
    }
}

private fun purgeVideoCacheForSources(sourceIds: Collection<Long>) {
    if (sourceIds.isEmpty()) return
    val prefixes = sourceIds.map { "$it::" }
    synchronized(animeVideosCache) {
        val it = animeVideosCache.entries.iterator()
        while (it.hasNext()) {
            val k = it.next().key
            if (prefixes.any { p -> k.startsWith(p) }) {
                it.remove()
            }
        }
    }
}

private fun unloadExtensionByKey(jarKey: String): Pair<Int, Boolean> {
    var removedSources = 0
    mangaSourceIdsByJar.remove(jarKey)?.let { ids ->
        for (sid in ids) {
            if (loadedSources.remove(sid) != null) removedSources++
        }
        val prefixes = ids.map { "$it::" }
        synchronized(pageRequestLru) {
            val it = pageRequestLru.entries.iterator()
            while (it.hasNext()) {
                val k = it.next().key
                if (prefixes.any { p -> k.startsWith(p) }) it.remove()
            }
        }
    }
    animeSourceIdsByJar.remove(jarKey)?.let { ids ->
        for (sid in ids) {
            if (loadedAnimeSources.remove(sid) != null) removedSources++
        }
        purgeVideoCacheForSources(ids)
    }
    val cl = classLoadersByJar.remove(jarKey)
    val closed = if (cl != null) {
        classLoaders.remove(cl)
        runCatching { cl.close() }
        true
    } else {
        false
    }
    return removedSources to closed
}

private fun unloadExtension(params: JsonObject): JsonObject {
    val jarPath = params["jarPath"]?.jsonPrimitive?.content?.trim().orEmpty()
    val pkgHint = params["packageName"]?.jsonPrimitive?.content?.trim().orEmpty()
    val targetKeys = linkedSetOf<String>()
    if (jarPath.isNotEmpty()) {
        val f = File(jarPath)
        targetKeys.add(runCatching { f.canonicalPath }.getOrElse { f.absolutePath })
    }
    if (targetKeys.isEmpty() && pkgHint.isNotEmpty()) {
        val fileToken = pkgHint.lowercase()
        classLoadersByJar.keys
            .filter { File(it).name.lowercase().contains(fileToken) }
            .forEach { targetKeys.add(it) }
    }
    var removed = 0
    var closed = false
    for (k in targetKeys) {
        val (r, c) = unloadExtensionByKey(k)
        removed += r
        if (c) closed = true
    }
    return buildJsonObject {
        put("ok", true)
        put("unloadedSources", removed)
        put("closedClassLoader", closed)
        put("loadedMangaSources", loadedSources.size)
        put("loadedAnimeSources", loadedAnimeSources.size)
    }
}

private fun loadExtension(params: JsonObject): JsonObject {
    val jarPath = params["jarPath"]?.jsonPrimitive?.content
        ?: throw IllegalArgumentException("Missing jarPath")
    val pkgNameRaw = params["packageName"]?.jsonPrimitive?.content ?: ""
    val extClassRaw = params["extensionClass"]?.jsonPrimitive?.content
        ?: throw IllegalArgumentException("Missing extensionClass")

    val jarFile = File(jarPath)
    require(jarFile.isFile) { "Extension JAR not found: $jarPath" }
    val jarKey = runCatching { jarFile.canonicalPath }.getOrElse { jarFile.absolutePath }

    // Replace any previously loaded instance for this exact JAR path so updates never leak sources/classloaders.
    if (classLoadersByJar.containsKey(jarKey)) {
        unloadExtensionByKey(jarKey)
    }

    val rawClasses = extClassRaw
        .split(';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    val resolvedPairs = if (rawClasses.isEmpty()) {
        listOf(resolveExtensionClassName(pkgNameRaw, extClassRaw, jarPath))
    } else {
        rawClasses.map { resolveExtensionClassName(pkgNameRaw, it, jarPath) }.distinctBy { it.second }
    }
    val pkgName = resolvedPairs.first().first

    val cl = SafeRegexClassLoader(arrayOf(jarFile.toURI().toURL()), HttpSource::class.java.classLoader)
    classLoaders.add(cl)
    classLoadersByJar[jarKey] = cl
    val mangaIds = CopyOnWriteArrayList<Long>()
    val animeIds = CopyOnWriteArrayList<Long>()
    mangaSourceIdsByJar[jarKey] = mangaIds
    animeSourceIdsByJar[jarKey] = animeIds

    val arr = buildJsonArray {
        try {
            for ((_, extClass) in resolvedPairs) {
                val cls = Class.forName(extClass, true, cl)
                val instance = cls.getDeclaredConstructor().newInstance()
                when (instance) {
                    is SourceFactory -> {
                        for (s in instance.createSources()) {
                            loadedSources[s.id] = s
                            mangaIds.add(s.id)
                            add(buildJsonObject {
                                put("id", s.id.toString())
                                put("name", s.name)
                                put("lang", s.lang)
                                put("mediaType", "manga")
                                put("baseUrl", if (s is HttpSource) s.baseUrl else "")
                                put("supportsLatest", (s as? CatalogueSource)?.supportsLatest ?: s.supportsLatest)
                            })
                        }
                    }
                    is Source -> {
                        loadedSources[instance.id] = instance
                        mangaIds.add(instance.id)
                        add(buildJsonObject {
                            put("id", instance.id.toString())
                            put("name", instance.name)
                            put("lang", instance.lang)
                            put("mediaType", "manga")
                            put("baseUrl", if (instance is HttpSource) instance.baseUrl else "")
                            put("supportsLatest", (instance as? CatalogueSource)?.supportsLatest ?: instance.supportsLatest)
                        })
                    }
                    is AnimeSourceFactory -> {
                        for (s in instance.createSources()) {
                            loadedAnimeSources[s.id] = s
                            animeIds.add(s.id)
                            add(buildJsonObject {
                                put("id", s.id.toString())
                                put("name", s.name)
                                put("lang", s.lang)
                                put("mediaType", "anime")
                                put("baseUrl", if (s is AnimeHttpSource) s.baseUrl else "")
                                put("supportsLatest", (s as? AnimeCatalogueSource)?.supportsLatest ?: false)
                            })
                        }
                    }
                    is AnimeSource -> {
                        loadedAnimeSources[instance.id] = instance
                        animeIds.add(instance.id)
                        add(buildJsonObject {
                            put("id", instance.id.toString())
                            put("name", instance.name)
                            put("lang", instance.lang)
                            put("mediaType", "anime")
                            put("baseUrl", if (instance is AnimeHttpSource) instance.baseUrl else "")
                            put("supportsLatest", (instance as? AnimeCatalogueSource)?.supportsLatest ?: false)
                        })
                    }
                    else -> throw IllegalArgumentException("Class $extClass does not implement Source, SourceFactory, AnimeSource, or AnimeSourceFactory")
                }
            }
        } catch (t: Throwable) {
            unloadExtensionByKey(jarKey)
            throw t
        }
    }
    return buildJsonObject {
        put("packageName", pkgName)
        put("extensionClass", resolvedPairs.joinToString(";") { it.second })
        put("sources", arr)
    }
}

internal fun lookupAnimeSource(id: Long): AnimeSource? =
    loadedAnimeSources[id]
        ?: loadedAnimeSources[id and Long.MAX_VALUE]
        ?: loadedAnimeSources[id or Long.MIN_VALUE]

private fun requireAnimeSource(params: JsonObject): AnimeSource {
    val raw = params["sourceId"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing sourceId")
    val id = raw.toLongOrNull() ?: throw IllegalArgumentException("Invalid sourceId: $raw")
    return lookupAnimeSource(id) ?: throw IllegalStateException("AnimeSource $id not loaded")
}

private fun animeToJson(a: SAnime, baseUrl: String = "", source: AnimeSource? = null): JsonObject = buildJsonObject {
    put("url", a.url)
    put("title", a.title)
    put("author", a.author ?: "")
    put("artist", a.artist ?: "")
    put("description", a.description ?: "")
    put("genre", a.genre ?: "")
    put("status", a.status)
    val webUrl = runCatching { (source as? AnimeHttpSource)?.getAnimeUrl(a) }.getOrNull().orEmpty()
    if (webUrl.startsWith("http://") || webUrl.startsWith("https://")) {
        put("webUrl", webUrl)
    }
    val rawThumb = a.thumbnail_url.orEmpty().trim()
    val normThumb = when {
        rawThumb.isEmpty() -> ""
        rawThumb.startsWith("http://") || rawThumb.startsWith("https://") -> rawThumb
        rawThumb.startsWith("//") -> "https:$rawThumb"
        rawThumb.startsWith("/") && baseUrl.isNotBlank() -> baseUrl.trimEnd('/') + rawThumb
        baseUrl.isNotBlank() -> baseUrl.trimEnd('/') + "/" + rawThumb
        else -> rawThumb
    }
    put("thumbnailUrl", normThumb)
    put("initialized", a.initialized)
}

private fun animePopular(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val cat = source as? AnimeCatalogueSource ?: throw IllegalStateException("AnimeSource is not catalogue-capable")
    val base = if (source is AnimeHttpSource) source.baseUrl else ""
    val res = runBlocking { cat.getPopularAnime(page) }
    return buildJsonObject {
        put("hasNextPage", res.hasNextPage)
        put("supportsLatest", cat.supportsLatest)
        put("animes", buildJsonArray { for (a in res.animes) add(animeToJson(a, base, source)) })
    }
}

private fun animeLatest(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val cat = source as? AnimeCatalogueSource ?: throw IllegalStateException("AnimeSource is not catalogue-capable")
    if (!cat.supportsLatest) {
        throw UnsupportedDesktopApiException("LATEST_NOT_SUPPORTED", "AnimeSource does not support latest updates")
    }
    val base = if (source is AnimeHttpSource) source.baseUrl else ""
    val res = runBlocking { cat.getLatestUpdates(page) }
    return buildJsonObject {
        put("hasNextPage", res.hasNextPage)
        put("supportsLatest", true)
        put("animes", buildJsonArray { for (a in res.animes) add(animeToJson(a, base, source)) })
    }
}

internal fun animeSearch(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val query = params["query"]?.jsonPrimitive?.content ?: ""
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val filterPatches = params["filters"] as? JsonArray
    val hasFilters = filterPatches != null && filterPatches.isNotEmpty()
    val cat = source as? AnimeCatalogueSource ?: throw IllegalStateException("AnimeSource is not catalogue-capable")
    val base = if (source is AnimeHttpSource) source.baseUrl else ""
    val res = runBlocking {
        if (query.isBlank() && !hasFilters) {
            cat.getPopularAnime(page)
        } else {
            val filters = runCatching { cat.getFilterList() }.getOrElse { AnimeFilterList() }
            if (hasFilters) {
                applyAnimeFilterPatches(filters, filterPatches!!)
            }
            cat.getSearchAnime(page, query, filters)
        }
    }
    return buildJsonObject {
        put("hasNextPage", res.hasNextPage)
        put("animes", buildJsonArray { for (a in res.animes) add(animeToJson(a, base, source)) })
    }
}

private class WorkLockEntry(
    val lock: java.util.concurrent.locks.ReentrantLock = java.util.concurrent.locks.ReentrantLock(),
    var refs: Int = 0,
)

private val workOpLocks = HashMap<String, WorkLockEntry>()

internal fun <T> withWorkLock(sourceId: Long, url: String, block: () -> T): T {
    val key = "$sourceId::${url.trim()}"
    val entry = synchronized(workOpLocks) {
        workOpLocks.getOrPut(key) { WorkLockEntry() }.also { it.refs++ }
    }
    entry.lock.lock()
    try {
        return block()
    } finally {
        entry.lock.unlock()
        synchronized(workOpLocks) {
            entry.refs--
            if (entry.refs == 0 && workOpLocks[key] === entry) {
                workOpLocks.remove(key)
            }
        }
    }
}

private fun animeDetails(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val url = params["url"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing url")
    val target = SAnime.create().apply { this.url = url }
    val base = if (source is AnimeHttpSource) source.baseUrl else ""
    val res = withWorkLock(source.id, url) { runBlocking { source.getAnimeDetails(target) } }
    return animeToJson(res, base, source)
}

private fun animeEpisodes(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val url = params["url"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing url")
    val target = SAnime.create().apply { this.url = url }
    val eps = withWorkLock(source.id, url) { runBlocking { source.getEpisodeList(target) } }
    return buildJsonObject {
        put("episodes", buildJsonArray {
            for (ep in eps) {
                add(buildJsonObject {
                    put("url", ep.url)
                    put("name", ep.name)
                    put("dateUpload", ep.date_upload)
                    put("episodeNumber", ep.episode_number)
                    put("scanlator", ep.scanlator ?: "")
                    put("filler", ep.fillermark)
                    put("summary", ep.summary ?: "")
                    put("previewUrl", ep.preview_url ?: "")
                })
            }
        })
    }
}

internal data class HosterResolutionResult(
    val index: Int,
    val videos: List<eu.kanade.tachiyomi.animesource.model.Video>,
    val error: Throwable? = null,
)

internal fun resolveHostersBounded(
    hosters: List<eu.kanade.tachiyomi.animesource.model.Hoster>,
    allHosters: Boolean,
    timeoutMs: Long = DEFAULT_HOSTER_TIMEOUT_MS,
    reqId: Long? = currentRequestId.get(),
    pool: java.util.concurrent.ExecutorService = hosterPool,
    resolver: (eu.kanade.tachiyomi.animesource.model.Hoster) -> List<eu.kanade.tachiyomi.animesource.model.Video>,
): Pair<List<eu.kanade.tachiyomi.animesource.model.Video>, List<Throwable>> {
    if (hosters.isEmpty()) return emptyList<eu.kanade.tachiyomi.animesource.model.Video>() to emptyList()
    val active = if (reqId != null) activeRequests[reqId] else null
    if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
        throw InterruptedException("Request cancelled")
    }

    val doneQueue = LinkedBlockingQueue<HosterResolutionResult>()
    val startedAt = Array(hosters.size) { AtomicLong(0L) }
    val finished = Array(hosters.size) { AtomicBoolean(false) }
    val futures = arrayOfNulls<Future<*>>(hosters.size)
    val resultsByIndex = arrayOfNulls<HosterResolutionResult>(hosters.size)
    val errors = mutableListOf<Throwable>()

    try {
        for ((idx, h) in hosters.withIndex()) {
            val f = pool.submit {
                if (reqId != null) currentRequestId.set(reqId)
                if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                    if (finished[idx].compareAndSet(false, true)) {
                        doneQueue.offer(HosterResolutionResult(idx, emptyList(), InterruptedException("Cancelled")))
                    }
                    if (reqId != null) currentRequestId.remove()
                    return@submit
                }
                startedAt[idx].set(System.currentTimeMillis())
                try {
                    val vids = resolver(h)
                    if (finished[idx].compareAndSet(false, true)) {
                        doneQueue.offer(HosterResolutionResult(idx, vids, null))
                    }
                } catch (he: Throwable) {
                    if (finished[idx].compareAndSet(false, true)) {
                        doneQueue.offer(HosterResolutionResult(idx, emptyList(), he))
                    }
                } finally {
                    if (reqId != null) currentRequestId.remove()
                    Thread.interrupted()
                }
            }
            futures[idx] = f
            active?.children?.add(f)
            if (active?.cancelled == true) {
                f.cancel(true)
            }
        }

        var remaining = hosters.size
        while (remaining > 0) {
            if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                throw InterruptedException("Request cancelled")
            }
            val item = doneQueue.poll(50L, TimeUnit.MILLISECONDS)
            if (item != null) {
                resultsByIndex[item.index] = item
                remaining--
                if (item.error != null) {
                    errors.add(item.error)
                }
                if (!allHosters && item.videos.isNotEmpty()) {
                    return item.videos to errors
                }
            }
            val now = System.currentTimeMillis()
            for (i in hosters.indices) {
                if (finished[i].get()) continue
                val start = startedAt[i].get()
                if (start > 0L && now - start >= timeoutMs) {
                    if (finished[i].compareAndSet(false, true)) {
                        futures[i]?.cancel(true)
                        val te = TimeoutException("Hoster '${hosters[i].hosterName}' timed out after ${timeoutMs}ms")
                        System.err.println("[BRIDGE] ${te.message}")
                        resultsByIndex[i] = HosterResolutionResult(i, emptyList(), te)
                        errors.add(te)
                        remaining--
                    }
                }
            }
        }

        val ordered = mutableListOf<eu.kanade.tachiyomi.animesource.model.Video>()
        for (i in hosters.indices) {
            resultsByIndex[i]?.videos?.let { ordered.addAll(it) }
        }
        return ordered to errors
    } finally {
        for (f in futures) {
            if (f != null) {
                if (!f.isDone) f.cancel(true)
                active?.children?.remove(f)
            }
        }
    }
}

private fun isVideoPlayable(v: eu.kanade.tachiyomi.animesource.model.Video): Boolean {
    return v.videoUrl.isNotBlank() && v.videoUrl != "null"
}

private fun resolveSingleVideoBounded(
    source: AnimeSource,
    v: eu.kanade.tachiyomi.animesource.model.Video,
    timeoutMs: Long = DEFAULT_VIDEO_RESOLVE_TIMEOUT_MS,
): eu.kanade.tachiyomi.animesource.model.Video {
    if (v.videoUrl == "null") {
        v.videoUrl = ""
    }
    val alreadyReady = v.initialized && isVideoPlayable(v)
    if (alreadyReady || source !is AnimeHttpSource) {
        if (v.videoUrl.isBlank() && v.url.isNotBlank() && !alreadyReady && source is AnimeHttpSource) {
            // fall through to resolve
        } else {
            return v
        }
    }
    val f = videoResolvePool.submit<eu.kanade.tachiyomi.animesource.model.Video> {
        var acquired = false
        try {
            acquired = videoResolveSem.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)
            if (!acquired) return@submit v
            runBlocking {
                runCatching {
                    val r = source.resolveVideo(v) ?: v
                    if (r.videoUrl == "null") r.videoUrl = ""
                    if (r.videoUrl.isBlank()) {
                        val u = source.getVideoUrl(r)
                        if (!u.isNullOrBlank() && u != "null") r.videoUrl = u
                    }
                    r
                }.getOrDefault(v)
            }
        } finally {
            if (acquired) videoResolveSem.release()
            Thread.interrupted()
        }
    }
    return try {
        val r = f.get(timeoutMs, TimeUnit.MILLISECONDS)
        if (r.videoUrl == "null") r.videoUrl = ""
        r
    } catch (_: Throwable) {
        f.cancel(true)
        v
    }
}

private fun resolveVideosParallelBounded(
    source: AnimeSource,
    videos: List<eu.kanade.tachiyomi.animesource.model.Video>,
    allHosters: Boolean,
    timeoutMs: Long = DEFAULT_VIDEO_RESOLVE_TIMEOUT_MS,
    reqId: Long? = currentRequestId.get(),
): List<eu.kanade.tachiyomi.animesource.model.Video> {
    if (videos.isEmpty()) return emptyList()
    val ordered = videos.sortedByDescending { it.preferred }
    val candidates = if (allHosters) ordered else ordered.take(8)
    val ready = mutableListOf<eu.kanade.tachiyomi.animesource.model.Video>()
    val pending = mutableListOf<eu.kanade.tachiyomi.animesource.model.Video>()

    for (v in candidates) {
        if (v.videoUrl == "null") v.videoUrl = ""
        val alreadyReady = (v.initialized && isVideoPlayable(v)) || (source !is AnimeHttpSource && isVideoPlayable(v))
        if (alreadyReady) {
            ready.add(v)
        } else if (source is AnimeHttpSource) {
            pending.add(v)
        } else if (isVideoPlayable(v)) {
            ready.add(v)
        }
    }

    if (!allHosters && ready.any { it.preferred }) {
        return ready.sortedByDescending { it.preferred }
    }
    if (pending.isEmpty()) {
        return ready.sortedByDescending { it.preferred }
    }

    val active = if (reqId != null) activeRequests[reqId] else null
    if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
        throw InterruptedException("Request cancelled")
    }

    val doneQueue = LinkedBlockingQueue<Pair<Int, eu.kanade.tachiyomi.animesource.model.Video>>()
    val finished = Array(pending.size) { AtomicBoolean(false) }
    val startedAt = Array(pending.size) { AtomicLong(0L) }
    val futures = arrayOfNulls<java.util.concurrent.CompletableFuture<Void>>(pending.size)
    val results = mutableListOf<eu.kanade.tachiyomi.animesource.model.Video>()
    val firstSourceError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
    results.addAll(ready)

    fun hasPendingPreferred(): Boolean {
        for (i in pending.indices) {
            if (!finished[i].get() && pending[i].preferred) return true
        }
        return false
    }

    try {
        for ((idx, v) in pending.withIndex()) {
            val cf = java.util.concurrent.CompletableFuture.runAsync({
                if (reqId != null) currentRequestId.set(reqId)
                if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                    if (finished[idx].compareAndSet(false, true)) doneQueue.offer(idx to v)
                    if (reqId != null) currentRequestId.remove()
                    return@runAsync
                }
                startedAt[idx].set(System.currentTimeMillis())
                var acquired = false
                var resolved = v
                try {
                    acquired = videoResolveSem.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)
                    if (acquired) {
                        resolved = runBlocking {
                            try {
                                val r = (source as AnimeHttpSource).resolveVideo(v) ?: v
                                if (r.videoUrl == "null") r.videoUrl = ""
                                if (r.videoUrl.isBlank()) {
                                    val u = source.getVideoUrl(r)
                                    if (!u.isNullOrBlank() && u != "null") r.videoUrl = u
                                }
                                r
                            } catch (t: Throwable) {
                                if ((t is UnsupportedDesktopApiException && t.code.startsWith("SOURCE_")) ||
                                    t is eu.kanade.tachiyomi.network.CloudflareChallengeException
                                ) {
                                    firstSourceError.compareAndSet(null, t)
                                }
                                v
                            }
                        }
                    }
                } finally {
                    if (acquired) videoResolveSem.release()
                    if (reqId != null) currentRequestId.remove()
                    Thread.interrupted()
                }
                if (resolved.videoUrl == "null") resolved.videoUrl = ""
                if (finished[idx].compareAndSet(false, true)) {
                    doneQueue.offer(idx to resolved)
                }
            }, videoResolvePool)
            futures[idx] = cf
            active?.children?.add(cf)
        }

        var remaining = pending.size
        var firstPlayableAtMs = if (results.any(::isVideoPlayable)) System.currentTimeMillis() else 0L
        while (remaining > 0) {
            if (active?.cancelled == true || Thread.currentThread().isInterrupted) {
                throw InterruptedException("Request cancelled")
            }
            if (!allHosters && firstPlayableAtMs > 0L) {
                if (results.any { it.preferred && isVideoPlayable(it) }) break
                if (!hasPendingPreferred()) break
                if (System.currentTimeMillis() - firstPlayableAtMs >= VIDEO_PREFERRED_GRACE_MS) break
            }
            val item = doneQueue.poll(40L, TimeUnit.MILLISECONDS)
            if (item != null) {
                remaining--
                val rv = item.second
                if (isVideoPlayable(rv)) {
                    results.add(rv)
                    if (firstPlayableAtMs == 0L) firstPlayableAtMs = System.currentTimeMillis()
                    if (!allHosters && rv.preferred) break
                }
            }
            val now = System.currentTimeMillis()
            for (i in pending.indices) {
                if (finished[i].get()) continue
                val st = startedAt[i].get()
                if (st > 0L && now - st >= timeoutMs) {
                    if (finished[i].compareAndSet(false, true)) {
                        futures[i]?.cancel(true)
                        remaining--
                    }
                }
            }
        }
    } finally {
        for (cf in futures) {
            if (cf != null) {
                if (!cf.isDone) cf.cancel(true)
                active?.children?.remove(cf)
            }
        }
    }
    if (results.none(::isVideoPlayable)) {
        firstSourceError.get()?.let { throw it }
    }
    return results.sortedByDescending { it.preferred }
}

private fun animeVideos(params: JsonObject): JsonObject {
    val source = requireAnimeSource(params)
    val url = params["url"]?.jsonPrimitive?.content
        ?: params["episodeUrl"]?.jsonPrimitive?.content
        ?: throw IllegalArgumentException("Missing url")
    val allHosters = params["allHosters"]?.jsonPrimitive?.booleanOrNull == true ||
        params["allHosters"]?.jsonPrimitive?.content == "true"
    val forceRefresh = params["forceRefresh"]?.jsonPrimitive?.booleanOrNull == true
    val cacheKey = "${source.id}::$url::$allHosters"
    val now = System.currentTimeMillis()
    if (!forceRefresh) {
        animeVideosCache[cacheKey]?.let { hit ->
            if (hit.expiresAtMs > now) {
                val enriched = buildJsonObject {
                    hit.value.forEach { (k, v) -> if (k != "timingMs") put(k, v) }
                    put("timingMs", buildJsonObject {
                        put("hosterListMs", 0L)
                        put("resolveMs", 0L)
                        put("totalMs", System.currentTimeMillis() - now)
                        put("cacheHit", true)
                    })
                }
                return enriched
            }
            animeVideosCache.remove(cacheKey, hit)
        }
    } else {
        animeVideosCache.remove(cacheKey)
    }

    val existingFlight = if (!forceRefresh) animeVideosFlights[cacheKey] else null
    if (existingFlight != null) {
        return existingFlight.get(DEFAULT_HOSTER_TIMEOUT_MS + 5000L, TimeUnit.MILLISECONDS)
    }
    val flight = java.util.concurrent.CompletableFuture<JsonObject>()
    val raced = animeVideosFlights.putIfAbsent(cacheKey, flight)
    if (raced != null && !forceRefresh) {
        return raced.get(DEFAULT_HOSTER_TIMEOUT_MS + 5000L, TimeUnit.MILLISECONDS)
    }

    try {
        val computed = computeAnimeVideos(source, url, allHosters)
        val hasVids = (computed["videos"] as? JsonArray)?.isNotEmpty() == true
        if (hasVids) {
            animeVideosCache[cacheKey] = AnimeVideosCacheEntry(computed, System.currentTimeMillis() + ANIME_VIDEOS_CACHE_TTL_MS)
        }
        flight.complete(computed)
        return computed
    } catch (t: Throwable) {
        flight.completeExceptionally(t)
        throw t
    } finally {
        animeVideosFlights.remove(cacheKey, flight)
    }
}

private fun computeAnimeVideos(source: AnimeSource, url: String, allHosters: Boolean): JsonObject {
    val tTotalStart = System.currentTimeMillis()
    val globalDeadlineMs = tTotalStart + 25_000L
    val ep = SEpisode.create().apply { this.url = url }

    val hostersMeta = mutableListOf<JsonObject>()
    val resolvedVideos = mutableListOf<eu.kanade.tachiyomi.animesource.model.Video>()

    // 1. Prefer Aniyomi extensions-lib 16 hoster flow (fixes animesfhd.net463 / redetoons.applogin!)
    var hosterError: Throwable? = null
    val tHosterStart = System.currentTimeMillis()
    val hosters = runBlocking {
        try {
            source.getHosterList(ep)
        } catch (e: Throwable) {
            val isNotUsed = e is NotImplementedError ||
                e is AbstractMethodError ||
                e is UnsupportedOperationException ||
                (e is IllegalStateException && (e.message?.contains("Not used", ignoreCase = true) == true))
            if (!isNotUsed) {
                hosterError = e
                System.err.println("[BRIDGE] getHosterList failed for $url: ${e.javaClass.simpleName}: ${e.message}")
            }
            emptyList()
        }
    }
    val hosterListMs = System.currentTimeMillis() - tHosterStart
    val tResolveStart = System.currentTimeMillis()

    val hosterErrors = mutableListOf<Throwable>()
    if (hosters.isNotEmpty() && System.currentTimeMillis() < globalDeadlineMs) {
        for (h in hosters) {
            hostersMeta.add(buildJsonObject {
                put("name", h.hosterName)
                put("url", h.hosterUrl)
                put("lazy", h.lazy)
            })
        }
        val remHosterMs = (globalDeadlineMs - System.currentTimeMillis()).coerceIn(2_000L, DEFAULT_HOSTER_TIMEOUT_MS)
        val (videos, errs) = resolveHostersBounded(
            hosters = hosters,
            allHosters = allHosters,
            timeoutMs = remHosterMs,
        ) { h ->
            val existingList = h.videoList
            val hVids = if (!existingList.isNullOrEmpty()) {
                existingList
            } else {
                runBlocking { source.getVideoList(h) }
            }
            val remVidMs = (globalDeadlineMs - System.currentTimeMillis()).coerceIn(1_500L, DEFAULT_VIDEO_RESOLVE_TIMEOUT_MS)
            resolveVideosParallelBounded(
                source = source,
                videos = hVids,
                allHosters = allHosters,
                timeoutMs = remVidMs,
            )
        }
        for (e in errs) {
            if (e !is InterruptedException && e !is TimeoutException) {
                System.err.println("[BRIDGE] getVideoList(hoster) failed: ${e.javaClass.simpleName}: ${e.message}")
            }
            hosterErrors.add(e)
        }
        resolvedVideos.addAll(videos)
    }

    // 2. Fallback to legacy getVideoList(episode) for extensions-lib 14/15 sources
    if (resolvedVideos.isEmpty()) {
        if (isCurrentRequestCancelled()) throw InterruptedException("Cancelled")
        val primaryErr = hosterErrors.firstOrNull() ?: hosterError
        if (hosters.isNotEmpty() && primaryErr != null) {
            throw primaryErr
        }
        val legacyVids = if (System.currentTimeMillis() < globalDeadlineMs) {
            try {
                runBlocking { source.getVideoList(ep) }
            } catch (e: Throwable) {
                if (primaryErr != null && (e is AbstractMethodError || e is NotImplementedError || e is UnsupportedOperationException)) {
                    throw primaryErr
                }
                throw e
            }
        } else {
            if (primaryErr != null) throw primaryErr
            emptyList()
        }
        val remLegacyMs = (globalDeadlineMs - System.currentTimeMillis()).coerceIn(1_500L, DEFAULT_VIDEO_RESOLVE_TIMEOUT_MS)
        resolvedVideos.addAll(
            resolveVideosParallelBounded(
                source = source,
                videos = legacyVids,
                allHosters = allHosters,
                timeoutMs = remLegacyMs,
            )
        )
        if (resolvedVideos.isEmpty() && hosters.isNotEmpty() && primaryErr == null) {
            System.err.println("[BRIDGE] empty_hoster_video_list for $url (hosters=${hosters.size})")
        }
        if (resolvedVideos.isEmpty() && primaryErr != null) {
            throw primaryErr
        }
    }

    val resolveMs = System.currentTimeMillis() - tResolveStart
    val totalMs = System.currentTimeMillis() - tTotalStart
    return buildJsonObject {
        put("timingMs", buildJsonObject {
            put("hosterListMs", hosterListMs)
            put("resolveMs", resolveMs)
            put("totalMs", totalMs)
            put("cacheHit", false)
        })
        put("hosters", buildJsonArray { for (hm in hostersMeta) add(hm) })
        put("videos", buildJsonArray {
            for (v in resolvedVideos.filter { isVideoPlayable(it) && !it.videoUrl.lowercase().endsWith("no-video.mp4") }) {
                add(buildJsonObject {
                    val finalUrl = v.videoUrl.trim()
                    put("url", finalUrl)
                    put("quality", v.videoTitle.ifBlank { v.quality })
                    if (v.resolution != null) put("resolution", v.resolution)
                    if (v.bitrate != null) put("bitrate", v.bitrate)
                    put("preferred", v.preferred)
                    put("headers", buildJsonObject {
                        v.headers?.forEach { (k, valStr) -> put(k, valStr) }
                    })
                    put("subtitleTracks", buildJsonArray {
                        for (t in v.subtitleTracks) add(buildJsonObject { put("url", t.url); put("lang", t.lang) })
                    })
                    put("audioTracks", buildJsonArray {
                        for (t in v.audioTracks) add(buildJsonObject { put("url", t.url); put("lang", t.lang) })
                    })
                })
            }
        })
    }
}

private fun requireSource(params: JsonObject): Source {
    val raw = params["sourceId"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing sourceId")
    val id = raw.toLongOrNull() ?: throw IllegalArgumentException("Invalid sourceId: $raw")
    return loadedSources[id] ?: throw IllegalStateException("Source $id not loaded")
}

private fun mangaPopular(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val mp = runBlocking {
        if (source is CatalogueSource) {
            source.getPopularManga(page)
        } else {
            source.getSearchManga(page, "", FilterList())
        }
    }
    return buildJsonObject {
        put("hasNextPage", mp.hasNextPage)
        put("supportsLatest", (source as? CatalogueSource)?.supportsLatest ?: source.supportsLatest)
        put("mangas", buildJsonArray {
            for (m in mp.mangas) add(mangaToJson(m, source))
        })
    }
}

private fun mangaLatest(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val cat = source as? CatalogueSource ?: throw IllegalStateException("Source is not catalogue-capable")
    if (!cat.supportsLatest) {
        throw UnsupportedDesktopApiException("LATEST_NOT_SUPPORTED", "Source does not support latest updates")
    }
    val mp = runBlocking { cat.getLatestUpdates(page) }
    return buildJsonObject {
        put("hasNextPage", mp.hasNextPage)
        put("supportsLatest", true)
        put("mangas", buildJsonArray {
            for (m in mp.mangas) add(mangaToJson(m, source))
        })
    }
}

private fun latestUnified(params: JsonObject): JsonObject {
    val resolved = resolveSourceByMedia(params)
    return if (resolved is AnimeSource) animeLatest(params) else mangaLatest(params)
}

private fun getFiltersRpc(params: JsonObject): JsonObject {
    val mediaType = params["mediaType"]?.jsonPrimitive?.content?.lowercase().orEmpty()
    val rawId = params["sourceId"]?.jsonPrimitive?.content?.trim().orEmpty()
    if (mediaType == "novel" && rawId.toLongOrNull()?.let { loadedSources.containsKey(it) || loadedAnimeSources.containsKey(it) } != true) {
        return buildJsonObject {
            put("mediaType", "novel")
            put("supportsLatest", false)
            put("filters", buildJsonArray {})
        }
    }
    val resolved = resolveSourceByMedia(params)
    return when (resolved) {
        is AnimeCatalogueSource -> {
            val fl = safeGetFilterList { resolved.getFilterList() }
            buildJsonObject {
                put("mediaType", "anime")
                put("supportsLatest", resolved.supportsLatest)
                put("filters", buildJsonArray {
                    for ((idx, f) in fl.withIndex()) {
                        serializeAnimeFilter(idx, f)?.let { add(it) }
                    }
                })
            }
        }
        is CatalogueSource -> {
            val fl = safeGetFilterList { resolved.getFilterList() }
            buildJsonObject {
                put("mediaType", "manga")
                put("supportsLatest", resolved.supportsLatest)
                put("filters", buildJsonArray {
                    for ((idx, f) in fl.withIndex()) {
                        serializeMangaFilter(idx, f)?.let { add(it) }
                    }
                })
            }
        }
        is AnimeSource -> buildJsonObject {
            put("mediaType", "anime")
            put("supportsLatest", false)
            put("filters", buildJsonArray {})
        }
        else -> buildJsonObject {
            put("mediaType", "manga")
            put("supportsLatest", (resolved as? Source)?.supportsLatest ?: false)
            put("filters", buildJsonArray {})
        }
    }
}

private inline fun <T> safeGetFilterList(block: () -> List<T>): List<T> = try {
    block()
} catch (e: Throwable) {
    val isUnsupported = e is NotImplementedError || e is AbstractMethodError || e is UnsupportedOperationException
    if (!isUnsupported) {
        System.err.println("[BRIDGE] getFilterList failed: ${e::class.simpleName}: ${e.message}")
    }
    emptyList()
}

private fun serializeMangaFilter(index: Int, f: Filter<*>): JsonObject? = runCatching {
    buildJsonObject {
        put("index", index)
        put("name", f.name)
        when (f) {
            is Filter.Header -> put("type", "header")
            is Filter.Separator -> put("type", "separator")
            is Filter.Select<*> -> {
                put("type", "select")
                put("state", f.state)
                put("values", buildJsonArray { f.values.forEach { add(JsonPrimitive(it?.toString() ?: "")) } })
            }
            is Filter.Text -> {
                put("type", "text")
                put("state", f.state)
            }
            is Filter.CheckBox -> {
                put("type", "checkbox")
                put("state", f.state)
            }
            is Filter.TriState -> {
                put("type", "tristate")
                put("state", f.state)
            }
            is Filter.Sort -> {
                put("type", "sort")
                put("values", buildJsonArray { f.values.forEach { add(JsonPrimitive(it)) } })
                val s = f.state
                if (s == null) {
                    put("state", JsonNull)
                } else {
                    put("state", buildJsonObject {
                        put("index", s.index)
                        put("ascending", s.ascending)
                    })
                }
            }
            is Filter.Group<*> -> {
                put("type", "group")
                put("children", buildJsonArray {
                    f.state.forEachIndexed { cIdx, child ->
                        if (child is Filter<*>) {
                            serializeMangaFilter(cIdx, child)?.let { add(it) }
                        }
                    }
                })
            }
            else -> put("type", "unknown")
        }
    }
}.getOrNull()

private fun serializeAnimeFilter(index: Int, f: AnimeFilter<*>): JsonObject? = runCatching {
    buildJsonObject {
        put("index", index)
        put("name", f.name)
        when (f) {
            is AnimeFilter.Header -> put("type", "header")
            is AnimeFilter.Separator -> put("type", "separator")
            is AnimeFilter.Select<*> -> {
                put("type", "select")
                put("state", f.state)
                put("values", buildJsonArray { f.values.forEach { add(JsonPrimitive(it?.toString() ?: "")) } })
            }
            is AnimeFilter.Text -> {
                put("type", "text")
                put("state", f.state)
            }
            is AnimeFilter.CheckBox -> {
                put("type", "checkbox")
                put("state", f.state)
            }
            is AnimeFilter.TriState -> {
                put("type", "tristate")
                put("state", f.state)
            }
            is AnimeFilter.Sort -> {
                put("type", "sort")
                put("values", buildJsonArray { f.values.forEach { add(JsonPrimitive(it)) } })
                val s = f.state
                if (s == null) {
                    put("state", JsonNull)
                } else {
                    put("state", buildJsonObject {
                        put("index", s.index)
                        put("ascending", s.ascending)
                    })
                }
            }
            is AnimeFilter.Group<*> -> {
                put("type", "group")
                put("children", buildJsonArray {
                    f.state.forEachIndexed { cIdx, child ->
                        if (child is AnimeFilter<*>) {
                            serializeAnimeFilter(cIdx, child)?.let { add(it) }
                        }
                    }
                })
            }
            else -> put("type", "unknown")
        }
    }
}.getOrNull()

internal fun applyMangaFilterPatches(list: List<*>, patches: JsonArray) {
    patches.forEachIndexed { pos, el ->
        val obj = el as? JsonObject ?: return@forEachIndexed
        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: pos
        val f = list.getOrNull(idx) as? Filter<*> ?: return@forEachIndexed
        runCatching {
            when (f) {
                is Filter.Select<*> -> {
                    val v = (obj["state"] as? JsonPrimitive)?.intOrNull ?: return@runCatching
                    if (f.values.isNotEmpty()) f.state = v.coerceIn(0, f.values.lastIndex)
                }
                is Filter.Text -> {
                    val raw = obj["state"]
                    if (raw == null || raw is JsonNull) {
                        f.state = ""
                    } else {
                        val p = raw as? JsonPrimitive ?: return@runCatching
                        f.state = p.content
                    }
                }
                is Filter.CheckBox -> {
                    val v = (obj["state"] as? JsonPrimitive)?.booleanOrNull ?: return@runCatching
                    f.state = v
                }
                is Filter.TriState -> {
                    val v = (obj["state"] as? JsonPrimitive)?.intOrNull ?: return@runCatching
                    f.state = v.coerceIn(Filter.TriState.STATE_IGNORE, Filter.TriState.STATE_EXCLUDE)
                }
                is Filter.Sort -> {
                    val raw = obj["state"]
                    if (raw == null || raw is JsonNull) {
                        f.state = null
                    } else if (raw is JsonObject) {
                        val sIdx = raw["index"]?.jsonPrimitive?.intOrNull ?: return@runCatching
                        val asc = raw["ascending"]?.jsonPrimitive?.booleanOrNull ?: false
                        if (f.values.isNotEmpty()) {
                            f.state = Filter.Sort.Selection(sIdx.coerceIn(0, f.values.lastIndex), asc)
                        }
                    }
                }
                is Filter.Group<*> -> {
                    val children = obj["children"] as? JsonArray ?: obj["state"] as? JsonArray ?: return@runCatching
                    applyMangaFilterPatches(f.state, children)
                }
                else -> {}
            }
        }
    }
}

internal fun applyAnimeFilterPatches(list: List<*>, patches: JsonArray) {
    patches.forEachIndexed { pos, el ->
        val obj = el as? JsonObject ?: return@forEachIndexed
        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: pos
        val f = list.getOrNull(idx) as? AnimeFilter<*> ?: return@forEachIndexed
        runCatching {
            when (f) {
                is AnimeFilter.Select<*> -> {
                    val v = (obj["state"] as? JsonPrimitive)?.intOrNull ?: return@runCatching
                    if (f.values.isNotEmpty()) f.state = v.coerceIn(0, f.values.lastIndex)
                }
                is AnimeFilter.Text -> {
                    val raw = obj["state"]
                    if (raw == null || raw is JsonNull) {
                        f.state = ""
                    } else {
                        val p = raw as? JsonPrimitive ?: return@runCatching
                        f.state = p.content
                    }
                }
                is AnimeFilter.CheckBox -> {
                    val v = (obj["state"] as? JsonPrimitive)?.booleanOrNull ?: return@runCatching
                    f.state = v
                }
                is AnimeFilter.TriState -> {
                    val v = (obj["state"] as? JsonPrimitive)?.intOrNull ?: return@runCatching
                    f.state = v.coerceIn(AnimeFilter.TriState.STATE_IGNORE, AnimeFilter.TriState.STATE_EXCLUDE)
                }
                is AnimeFilter.Sort -> {
                    val raw = obj["state"]
                    if (raw == null || raw is JsonNull) {
                        f.state = null
                    } else if (raw is JsonObject) {
                        val sIdx = raw["index"]?.jsonPrimitive?.intOrNull ?: return@runCatching
                        val asc = raw["ascending"]?.jsonPrimitive?.booleanOrNull ?: false
                        if (f.values.isNotEmpty()) {
                            f.state = AnimeFilter.Sort.Selection(sIdx.coerceIn(0, f.values.lastIndex), asc)
                        }
                    }
                }
                is AnimeFilter.Group<*> -> {
                    val children = obj["children"] as? JsonArray ?: obj["state"] as? JsonArray ?: return@runCatching
                    applyAnimeFilterPatches(f.state, children)
                }
                else -> {}
            }
        }
    }
}

internal fun searchManga(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val query = params["query"]?.jsonPrimitive?.content ?: ""
    val page = params["page"]?.jsonPrimitive?.intOrNull ?: 1
    val filterPatches = params["filters"] as? JsonArray
    val hasFilters = filterPatches != null && filterPatches.isNotEmpty()
    val mp = runBlocking {
        if (query.isBlank() && !hasFilters && source is CatalogueSource) {
            source.getPopularManga(page)
        } else {
            val filters = if (source is CatalogueSource) {
                val fl = runCatching { source.getFilterList() }.getOrElse { FilterList() }
                if (hasFilters) {
                    applyMangaFilterPatches(fl, filterPatches!!)
                }
                fl
            } else {
                FilterList()
            }
            source.getSearchManga(page, query, filters)
        }
    }
    return buildJsonObject {
        put("hasNextPage", mp.hasNextPage)
        put("mangas", buildJsonArray {
            for (m in mp.mangas) add(mangaToJson(m, source))
        })
    }
}

private fun mangaDetails(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val manga = jsonToManga(params)
    val updated = withWorkLock(source.id, manga.url) { runBlocking { source.getMangaDetails(manga) } }
    return mangaToJson(updated, source)
}

private fun chapterList(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val manga = jsonToManga(params)
    val chapters = withWorkLock(source.id, manga.url) { runBlocking { source.getChapterList(manga) } }
    return buildJsonObject {
        put("chapters", buildJsonArray {
            for (c in chapters) {
                add(buildJsonObject {
                    put("url", safeGet { c.url } ?: "")
                    put("name", safeGet { c.name } ?: "")
                    put("chapterNumber", c.chapter_number.toDouble())
                    put("dateUpload", c.date_upload)
                    put("scanlator", c.scanlator ?: "")
                    put("memoJson", c.memo.toString())
                })
            }
        })
    }
}

private fun pageList(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val ch = SChapter.create().apply {
        url = params["chapterUrl"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing chapterUrl")
        name = params["chapterName"]?.jsonPrimitive?.content ?: ""
        val rawMemo = params["memoJson"]?.jsonPrimitive?.content
            ?: params["memo"]?.toString()
        if (!rawMemo.isNullOrBlank()) {
            runCatching {
                val parsed = kotlinx.serialization.json.Json.parseToJsonElement(rawMemo)
                if (parsed is JsonObject) memo = parsed
            }
        }
    }
    pageListSem.acquire()
    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    val pages = try {
        (runBlocking { source.getPageList(ch) } ?: emptyList()).filter { it != null }
    } finally {
        pageListSem.release()
    }
    if (source is HttpSource) {
        for (p in pages) {
            val imgUrl = safeGet { p.imageUrl }
            if (!imgUrl.isNullOrBlank()) {
                runCatching {
                    val req = source.imageRequest(p)
                    pageRequestLru["${source.id}::$imgUrl"] = req
                }
            }
        }
    }
    return buildJsonObject {
        put("pages", buildJsonArray {
            for ((idx, p) in pages.withIndex()) {
                val pUrl = safeGet { p.url } ?: ""
                val pImageUrl = safeGet { p.imageUrl } ?: ""
                add(buildJsonObject {
                    put("index", idx)
                    put("url", pUrl)
                    put("imageUrl", pImageUrl)
                })
            }
        })
    }
}

private fun isTransientFetchImageError(t: Throwable): Boolean {
    var cur: Throwable? = t
    var depth = 0
    while (cur != null && depth < 5) {
        if (cur is UnsupportedDesktopApiException || cur is eu.kanade.tachiyomi.network.CloudflareChallengeException || cur is IllegalArgumentException) return false
        if (cur is eu.kanade.tachiyomi.network.HttpException) {
            return cur.code in setOf(408, 425, 429, 500, 502, 503, 504)
        }
        val msg = cur.message?.lowercase().orEmpty()
        if (
            msg.contains("http 400") || msg.contains("http error 400") ||
            msg.contains("http 401") || msg.contains("http error 401") ||
            msg.contains("http 403") || msg.contains("http error 403") ||
            msg.contains("http 404") || msg.contains("http error 404") ||
            msg.contains("http 410") || msg.contains("http error 410") ||
            msg.contains("página html") || msg.contains("url da imagem vazia") ||
            msg.contains("url da imagem ausente")
        ) {
            return false
        }
        if (cur is java.io.IOException) return true
        if (cur is NullPointerException && (msg.contains("getclass()") || msg.contains("null object reference"))) {
            return true
        }
        if (
            msg.contains("http 408") || msg.contains("http error 408") ||
            msg.contains("http 425") || msg.contains("http error 425") ||
            msg.contains("http 429") || msg.contains("http error 429") ||
            msg.contains("http 500") || msg.contains("http error 500") ||
            msg.contains("http 502") || msg.contains("http error 502") ||
            msg.contains("http 503") || msg.contains("http error 503") ||
            msg.contains("http 504") || msg.contains("http error 504")
        ) {
            return true
        }
        cur = cur.cause
        depth++
    }
    return false
}

private fun isHtmlPayload(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val head = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8)
        .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        .lowercase()
    return head.startsWith("<!doctype html") || head.startsWith("<html")
}

internal fun fetchImage(params: JsonObject): JsonObject {
    val source = requireSource(params)
    val index = params["index"]?.jsonPrimitive?.intOrNull ?: 0
    val url = params["url"]?.jsonPrimitive?.content?.ifBlank { null }
        ?: params["pageUrl"]?.jsonPrimitive?.content ?: ""
    val imageUrl = params["imageUrl"]?.jsonPrimitive?.content?.ifBlank { null }
    val page = Page(index, url, imageUrl)

    if (source !is HttpSource) {
        throw UnsupportedDesktopApiException("Non-HttpSource image fetching")
    }
    val backoffsMs = longArrayOf(400L, 1200L)
    var attempt = 0
    var refreshedExpiredImageUrl = false
    var prefilledRefreshFallback: Throwable? = null
    val hadPrefilledImageUrl = !page.imageUrl.isNullOrBlank()
    while (true) {
        try {
            if (page.imageUrl.isNullOrBlank()) {
                val resolved = try {
                    runBlocking { source.getImageUrl(page) }.trim()
                } catch (e: UnsupportedOperationException) {
                    if (refreshedExpiredImageUrl && prefilledRefreshFallback != null) {
                        throw prefilledRefreshFallback!!
                    }
                    throw e
                } catch (e: NotImplementedError) {
                    if (refreshedExpiredImageUrl && prefilledRefreshFallback != null) {
                        throw prefilledRefreshFallback!!
                    }
                    throw e
                }
                if (resolved.isBlank()) {
                    throw IllegalStateException("URL da imagem vazia para página ${index + 1}")
                }
                page.imageUrl = resolved
            }
            val response = runBlocking {
                val cachedReq = page.imageUrl?.let { pageRequestLru["${source.id}::$it"] }
                if (cachedReq != null) {
                    source.client.newCall(cachedReq).execute()
                } else {
                    source.getImage(page)
                }
            }
            var retryAfterRefresh = false
            val result = response.use { resp ->
                if ((resp.code == 403 || resp.code == 404 || resp.code == 410) && hadPrefilledImageUrl && !refreshedExpiredImageUrl && page.url.isNotBlank()) {
                    refreshedExpiredImageUrl = true
                    prefilledRefreshFallback = eu.kanade.tachiyomi.network.HttpException(resp.code)
                    page.imageUrl?.let { pageRequestLru.remove("${source.id}::$it") }
                    page.imageUrl = null
                    retryAfterRefresh = true
                    return@use null
                }
                if (!resp.isSuccessful) {
                    throw eu.kanade.tachiyomi.network.HttpException(resp.code)
                }
                val rawMime = resp.header("Content-Type")?.substringBefore(';')?.trim() ?: "application/octet-stream"
                @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
                val body = resp.body ?: throw java.io.IOException("Resposta de imagem sem corpo para página ${index + 1}")
                val len = body.contentLength()
                if (len > MAX_IMAGE_BYTES) {
                    throw IllegalArgumentException("Image exceeds ${MAX_IMAGE_BYTES / (1024 * 1024)} MB safety limit")
                }
                val bytes = body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMAGE_BYTES) throw IllegalArgumentException("Image stream exceeds safety limit")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                if (bytes.isEmpty()) {
                    throw java.io.IOException("Imagem vazia recebida para página ${index + 1}")
                }
                if (isHtmlPayload(bytes)) {
                    val snippet = String(bytes, 0, minOf(bytes.size, 4096), Charsets.UTF_8).lowercase()
                    val htmlFallback: Throwable = if (snippet.contains("cf-challenge") || snippet.contains("just a moment") || snippet.contains("challenges.cloudflare.com") || snippet.contains("turnstile")) {
                        eu.kanade.tachiyomi.network.CloudflareChallengeException(
                            "SOURCE_CLOUDFLARE_INTERACTIVE: Verificação Cloudflare ao carregar imagem (página ${index + 1})",
                        )
                    } else {
                        IllegalStateException("Servidor retornou página HTML em vez de imagem (página ${index + 1}, Content-Type: $rawMime)")
                    }
                    if (hadPrefilledImageUrl && !refreshedExpiredImageUrl && page.url.isNotBlank()) {
                        refreshedExpiredImageUrl = true
                        prefilledRefreshFallback = htmlFallback
                        page.imageUrl?.let { pageRequestLru.remove("${source.id}::$it") }
                        page.imageUrl = null
                        retryAfterRefresh = true
                        return@use null
                    }
                    throw htmlFallback
                }
                val mime = detectImageMime(bytes) ?: rawMime
                buildJsonObject {
                    put("mime", mime)
                    put("size", bytes.size)
                    put("imageUrl", page.imageUrl ?: "")
                    put("dataBase64", Base64.getEncoder().encodeToString(bytes))
                }
            }
            if (retryAfterRefresh) {
                continue
            }
            if (result != null) {
                return result
            }
        } catch (t: Throwable) {
            if (attempt < backoffsMs.size && isTransientFetchImageError(t)) {
                try {
                    Thread.sleep(backoffsMs[attempt])
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw t
                }
                attempt++
                continue
            }
            throw t
        }
    }
}

private fun resolveSourceByMedia(params: JsonObject): Any {
    val rawId = params["sourceId"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing sourceId")
    val sid = rawId.toLongOrNull() ?: throw IllegalArgumentException("Invalid sourceId: $rawId")
    val mediaType = params["mediaType"]?.jsonPrimitive?.content?.lowercase().orEmpty()
    val preferred = when (mediaType) {
        "anime" -> lookupAnimeSource(sid)
        "manga" -> loadedSources[sid]
        else -> if (sid < 0L) lookupAnimeSource(sid) ?: loadedSources[sid] else loadedSources[sid] ?: lookupAnimeSource(sid)
    }
    return preferred ?: throw IllegalStateException("Source $sid ($mediaType) not loaded")
}

internal fun fetchCover(params: JsonObject): JsonObject {
    val rawId = params["sourceId"]?.jsonPrimitive?.content?.trim().orEmpty()
    val mediaType = params["mediaType"]?.jsonPrimitive?.content?.lowercase().orEmpty()
    val sid = rawId.toLongOrNull()
    val mangaSource: Source?
    val animeSource: AnimeSource?
    if (sid == null) {
        mangaSource = null
        animeSource = null
    } else if (mediaType == "anime") {
        animeSource = lookupAnimeSource(sid)
        mangaSource = null
    } else if (mediaType == "manga") {
        mangaSource = loadedSources[sid]
        animeSource = null
    } else if (sid < 0L) {
        animeSource = lookupAnimeSource(sid)
        mangaSource = if (animeSource == null) loadedSources[sid] else null
    } else {
        mangaSource = loadedSources[sid]
        animeSource = if (mangaSource == null) lookupAnimeSource(sid) else null
    }
    if (mangaSource == null && animeSource == null && mediaType != "novel") {
        if (sid == null) throw IllegalArgumentException("Invalid sourceId: $rawId")
        throw IllegalStateException("Source $sid ($mediaType) not loaded (manga or anime)")
    }
    val rawUrl = params["url"]?.jsonPrimitive?.content?.trim().orEmpty()
    require(rawUrl.isNotEmpty()) { "Empty cover URL" }
    val baseUrl = when {
        mangaSource is HttpSource -> mangaSource.baseUrl.trim()
        animeSource is AnimeHttpSource -> animeSource.baseUrl.trim()
        else -> ""
    }
    val coverUrl = when {
        rawUrl.startsWith("https://") || rawUrl.startsWith("http://") -> rawUrl
        rawUrl.startsWith("//") -> "https:$rawUrl"
        baseUrl.isNotEmpty() -> baseUrl.toHttpUrlOrNull()?.resolve(rawUrl)?.toString()
            ?: (if (rawUrl.startsWith("/")) baseUrl.trimEnd('/') + rawUrl else baseUrl.trimEnd('/') + "/" + rawUrl)
        else -> rawUrl
    }
    require(coverUrl.startsWith("https://") || coverUrl.startsWith("http://")) { "Invalid cover URL: $coverUrl" }

    val maxCoverBytes = 20 * 1024 * 1024
    val client = when {
        mangaSource is HttpSource -> mangaSource.client.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        animeSource is AnimeHttpSource -> animeSource.client.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        else -> (bridgeNetwork?.client?.newBuilder()
            ?: coverFallbackClient.newBuilder())
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    val srcHeaders = when {
        mangaSource is HttpSource -> mangaSource.headers
        animeSource is AnimeHttpSource -> animeSource.headers
        else -> null
    }
    val parsedCover = coverUrl.toHttpUrlOrNull()
    val coverOrigin = parsedCover?.let { "${it.scheme}://${it.host}/" } ?: ""
    val fallbackReferer = if (baseUrl.isNotEmpty()) baseUrl.trimEnd('/') + "/" else coverOrigin
    val ua = eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent(parsedCover?.host)
        ?: eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent(baseUrl.toHttpUrlOrNull()?.host)
        ?: srcHeaders?.get("User-Agent")?.takeIf { it.isNotBlank() }
        ?: "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36"

    fun buildCoverReq(refererOverride: String?): okhttp3.Request {
        val rb = okhttp3.Request.Builder().url(coverUrl)
        if (srcHeaders != null) {
            for (i in 0 until srcHeaders.size) {
                val hn = srcHeaders.name(i)
                val low = hn.lowercase()
                // Never leak API-only headers (Accept: application/json, Alt-Used, Origin, Content-Type) to image CDNs!
                if (low == "accept" || low == "content-type" || low == "content-length" || low == "alt-used" || low == "origin" || low == "host" || low == "referer") continue
                rb.header(hn, srcHeaders.value(i))
            }
        }
        rb.header("Accept", "image/avif,image/webp,image/apng,image/png,image/*,*/*;q=0.8")
        rb.header("User-Agent", ua)
        if (!refererOverride.isNullOrBlank()) {
            rb.header("Referer", refererOverride)
        }
        return rb.build()
    }

    val refererAttempts = linkedSetOf(
        srcHeaders?.get("Referer")?.takeIf { it.isNotBlank() } ?: fallbackReferer,
        coverOrigin,
        "",
    ).toList()

    var lastErr: Throwable? = null
    for ((attemptIdx, refVal) in refererAttempts.withIndex()) {
        try {
            client.newCall(buildCoverReq(refVal)).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403 || resp.code == 503) {
                    val cfMitigated = resp.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true
                    if (!cfMitigated && attemptIdx < refererAttempts.lastIndex) {
                        lastErr = UnsupportedDesktopApiException("AUTH_OR_CHALLENGE_REQUIRED", "HTTP ${resp.code} fetching cover")
                        return@use
                    }
                    throw UnsupportedDesktopApiException("AUTH_OR_CHALLENGE_REQUIRED", "HTTP ${resp.code} fetching cover (login or Cloudflare challenge may be required)")
                }
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching cover")
                val rawMime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val body = resp.body
                val len = body.contentLength()
                if (len > maxCoverBytes) throw IllegalArgumentException("Cover exceeds 12 MB safety limit")
                val bytes = body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxCoverBytes) throw IllegalArgumentException("Cover stream exceeds 12 MB safety limit")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                if (bytes.size < 32 || isHtmlPayload(bytes)) {
                    throw UnsupportedDesktopApiException("AUTH_OR_CHALLENGE_REQUIRED", "Server returned HTML/empty payload (${bytes.size}B, $rawMime) for cover")
                }
                val detectedMime = detectImageMime(bytes)
                if (detectedMime == null && (rawMime.contains("text/html") || rawMime.contains("application/json") || rawMime.contains("text/plain"))) {
                    throw UnsupportedDesktopApiException("AUTH_OR_CHALLENGE_REQUIRED", "Server returned non-image content ($rawMime) for cover")
                }
                val mime = detectedMime ?: rawMime.ifBlank { "image/jpeg" }
                return buildJsonObject {
                    put("mime", mime)
                    put("size", bytes.size)
                    put("imageUrl", coverUrl)
                    put("dataBase64", Base64.getEncoder().encodeToString(bytes))
                }
            }
        } catch (e: UnsupportedDesktopApiException) {
            lastErr = e
            if (attemptIdx == refererAttempts.lastIndex) throw e
        } catch (e: Throwable) {
            throw e
        }
    }
    throw (lastErr ?: IllegalStateException("Failed to fetch cover: $coverUrl"))
}

private fun detectImageMime(bytes: ByteArray): String? {
    if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "image/jpeg"
    if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "image/png"
    if (bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) return "image/gif"
    if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    ) return "image/webp"
    if (bytes.size >= 12 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() && bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()) {
        val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase()
        if (brand == "avif" || brand == "avis" || brand == "mif1" || brand == "msf1") return "image/avif"
    }
    return null
}

private fun getSourcePreferencesRpc(params: JsonObject): JsonObject {
    val source = resolveSourceByMedia(params)
    val baseUrl = when (source) {
        is HttpSource -> source.baseUrl
        is AnimeHttpSource -> source.baseUrl
        else -> ""
    }
    val isCfgManga = source is ConfigurableSource
    val isCfgAnime = source is ConfigurableAnimeSource
    if (!isCfgManga && !isCfgAnime) {
        return buildJsonObject {
            put("configurable", false)
            put("baseUrl", baseUrl)
            put("preferences", buildJsonArray {})
        }
    }
    val app = InjektRegistry.get<Application>(Application::class.java)
    val screen = PreferenceScreen(app)
    val prefs = when (source) {
        is ConfigurableSource -> source.getSourcePreferences()
        is ConfigurableAnimeSource -> source.getSourcePreferences()
        else -> throw IllegalStateException("Unreachable")
    }
    runCatching {
        when (source) {
            is ConfigurableSource -> source.setupPreferenceScreen(screen)
            is ConfigurableAnimeSource -> source.setupPreferenceScreen(screen)
        }
    }.onFailure { err ->
        val sid = params["sourceId"]?.jsonPrimitive?.content ?: "?"
        System.err.println("[BRIDGE] setupPreferenceScreen error for source $sid: ${err::class.simpleName}: ${err.message}")
    }
    fun appendPrefJson(
        out: kotlinx.serialization.json.JsonArrayBuilder,
        p: Preference,
        categoryTitle: String,
    ) {
        if (p is PreferenceCategory || p is PreferenceGroup) {
            val groupTitle = p.title?.toString()?.ifBlank { categoryTitle } ?: categoryTitle
            val children = (p as PreferenceGroup).preferences
            for (child in children) {
                appendPrefJson(out, child, groupTitle)
            }
            return
        }
        val key = p.key ?: return
        val title = p.title?.toString() ?: key
        val summary = p.summary?.toString() ?: ""
        val defaultVal = p.defaultValue
        when (p) {
            is SwitchPreferenceCompat -> {
                val defBool = (defaultVal as? Boolean) ?: p.isChecked
                val cur = prefs.getBoolean(key, defBool)
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "switch")
                    put("title", title)
                    put("summary", summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                    put("value", cur)
                    put("defaultValue", defBool)
                })
            }
            is CheckBoxPreference -> {
                val defBool = (defaultVal as? Boolean) ?: p.isChecked
                val cur = prefs.getBoolean(key, defBool)
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "checkbox")
                    put("title", title)
                    put("summary", summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                    put("value", cur)
                    put("defaultValue", defBool)
                })
            }
            is EditTextPreference -> {
                val defStr = (defaultVal as? String) ?: (p.text ?: "")
                val cur = prefs.getString(key, defStr) ?: defStr
                val editText = android.widget.EditText()
                runCatching { p.onBindEditTextListener?.onBindEditText(editText) }
                val it = editText.inputType
                val variation = it and 0x00000ff0
                val isNumberPassword = (it and 0x0000000f) == 0x00000002 && variation == 0x00000010
                val lowerKey = "$key $title".lowercase()
                val isPassword = variation == 0x00000080 || variation == 0x00000090 ||
                    variation == 0x000000e0 || isNumberPassword ||
                    lowerKey.contains("pass") || lowerKey.contains("senha") || lowerKey.contains("token") || lowerKey.contains("secret")
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "edit_text")
                    put("title", title)
                    put("summary", if (isPassword && cur.isNotEmpty()) "••••••••" else summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                    // Never return plaintext password values back over general listing if masked
                    put("value", if (isPassword) "" else cur)
                    put("hasValue", cur.isNotEmpty())
                    put("defaultValue", if (isPassword) "" else defStr)
                    put("isPassword", isPassword)
                })
            }
            is ListPreference -> {
                val entries = p.entries?.map { it.toString() }.orEmpty()
                val entryValues = p.entryValues?.map { it.toString() }.orEmpty()
                val defStr = (defaultVal as? String) ?: (p.value ?: entryValues.firstOrNull().orEmpty())
                val cur = prefs.getString(key, defStr) ?: defStr
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "list")
                    put("title", title)
                    put("summary", summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                    put("value", cur)
                    put("defaultValue", defStr)
                    put("entries", buildJsonArray { entries.forEach { add(JsonPrimitive(it)) } })
                    put("entryValues", buildJsonArray { entryValues.forEach { add(JsonPrimitive(it)) } })
                })
            }
            is MultiSelectListPreference -> {
                val entries = p.entries?.map { it.toString() }.orEmpty()
                val entryValues = p.entryValues?.map { it.toString() }.orEmpty()
                @Suppress("UNCHECKED_CAST")
                val defSet = (defaultVal as? Set<String>) ?: p.values ?: emptySet()
                val cur = prefs.getStringSet(key, defSet) ?: defSet
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "multi_select")
                    put("title", title)
                    put("summary", summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                    put("value", buildJsonArray { cur.forEach { add(JsonPrimitive(it)) } })
                    put("defaultValue", buildJsonArray { defSet.forEach { add(JsonPrimitive(it)) } })
                    put("entries", buildJsonArray { entries.forEach { add(JsonPrimitive(it)) } })
                    put("entryValues", buildJsonArray { entryValues.forEach { add(JsonPrimitive(it)) } })
                })
            }
            else -> {
                out.add(buildJsonObject {
                    put("key", key)
                    put("type", "action")
                    put("title", title)
                    put("summary", summary)
                    if (categoryTitle.isNotEmpty()) put("group", categoryTitle)
                    put("enabled", p.isEnabled)
                    put("visible", p.isVisible)
                })
            }
        }
    }
    val arr = buildJsonArray {
        for (p in screen.preferences) {
            appendPrefJson(this, p, "")
        }
    }
    return buildJsonObject {
        put("configurable", true)
        put("baseUrl", baseUrl)
        put("preferences", arr)
    }
}

private fun findPreferenceRecursive(group: PreferenceGroup, key: String): Preference? {
    for (p in group.preferences) {
        if (p.key == key) return p
        if (p is PreferenceGroup) {
            findPreferenceRecursive(p, key)?.let { return it }
        }
    }
    return null
}

private fun setSourcePreferenceRpc(params: JsonObject): JsonObject {
    val source = resolveSourceByMedia(params)
    val isCfgManga = source is ConfigurableSource
    val isCfgAnime = source is ConfigurableAnimeSource
    if (!isCfgManga && !isCfgAnime) {
        val sid = params["sourceId"]?.jsonPrimitive?.content ?: "?"
        throw IllegalArgumentException("Source $sid is not configurable")
    }
    val key = params["key"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing key")
    val type = params["type"]?.jsonPrimitive?.content ?: "string"
    val valueEl = params["value"] ?: JsonNull
    val prefs = when (source) {
        is ConfigurableSource -> source.getSourcePreferences()
        is ConfigurableAnimeSource -> source.getSourcePreferences()
        else -> throw IllegalStateException("Unreachable")
    }
    val app = InjektRegistry.get<Application>(Application::class.java)
    val screen = PreferenceScreen(app)
    runCatching {
        when (source) {
            is ConfigurableSource -> source.setupPreferenceScreen(screen)
            is ConfigurableAnimeSource -> source.setupPreferenceScreen(screen)
        }
    }
    val prefObj: Preference? = findPreferenceRecursive(screen, key)
    val newValObj: Any = when (type) {
        "switch", "checkbox", "boolean" -> valueEl.jsonPrimitive.booleanOrNull ?: false
        "multi_select" -> (valueEl as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet<String>()
        else -> if (valueEl is JsonNull) "" else valueEl.jsonPrimitive.content
    }
    val allowed = prefObj?.onPreferenceChangeListener?.onPreferenceChange(prefObj, newValObj) ?: true
    if (allowed) {
        val editor = prefs.edit()
        when (newValObj) {
            is Boolean -> editor.putBoolean(key, newValObj)
            is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(key, newValObj as Set<String>)
            else -> editor.putString(key, newValObj.toString())
        }
        editor.apply()
    }
    return buildJsonObject {
        put("ok", true)
        put("allowed", allowed)
        put("key", key)
    }
}

private fun resetSourcePreferencesRpc(params: JsonObject): JsonObject {
    val source = resolveSourceByMedia(params)
    val isCfgManga = source is ConfigurableSource
    val isCfgAnime = source is ConfigurableAnimeSource
    if (!isCfgManga && !isCfgAnime) {
        val sid = params["sourceId"]?.jsonPrimitive?.content ?: "?"
        return buildJsonObject {
            put("ok", true)
            put("reset", false)
            put("reason", "Source $sid is not configurable")
        }
    }
    val prefs = when (source) {
        is ConfigurableSource -> source.getSourcePreferences()
        is ConfigurableAnimeSource -> source.getSourcePreferences()
        else -> throw IllegalStateException("Unreachable")
    }
    val editor = prefs.edit()
    editor.clear()
    editor.apply()
    return buildJsonObject {
        put("ok", true)
        put("reset", true)
    }
}

private fun setNoxHostAuthRpc(params: JsonObject): JsonObject {
    val sourceId = params["sourceId"]?.jsonPrimitive?.content?.trim().orEmpty()
        .ifEmpty { "4679942111973328872" }
    val baseUrl = params["baseUrl"]?.jsonPrimitive?.content?.trim().orEmpty()
        .ifEmpty { "https://projectschicksal.org" }
    val access = params["accessToken"]?.jsonPrimitive?.content?.trim().orEmpty()
    val refresh = params["refreshToken"]?.jsonPrimitive?.content?.trim().orEmpty()
    val expMs = params["expiresAtEpochMs"]?.jsonPrimitive?.longOrNull ?: 0L
    val protocolVer = params["protocolVersion"]?.jsonPrimitive?.intOrNull ?: 2
    val active = params["active"]?.jsonPrimitive?.booleanOrNull ?: access.isNotEmpty()
    val userId = params["userId"]?.jsonPrimitive?.content.orEmpty()
    val username = params["username"]?.jsonPrimitive?.content.orEmpty()
    val displayName = params["displayName"]?.jsonPrimitive?.content.orEmpty().ifBlank { username }

    eu.kanade.tachiyomi.network.ProjectNoxHostAuth.baseUrl = baseUrl
    if (active && access.isNotEmpty()) {
        eu.kanade.tachiyomi.network.ProjectNoxHostAuth.accessToken = access
        eu.kanade.tachiyomi.network.ProjectNoxHostAuth.refreshToken = refresh
        eu.kanade.tachiyomi.network.ProjectNoxHostAuth.expiresAtEpochMs = expMs
    } else {
        eu.kanade.tachiyomi.network.ProjectNoxHostAuth.clear()
    }

    val app = InjektRegistry.get<Application>(Application::class.java)
    val prefs = app.getSharedPreferences("source_$sourceId", 0)
    val prevEpoch = prefs.getLong("pref_nox_host_session_epoch", 0L)
    val prevActive = prefs.getBoolean("pref_nox_host_session_active", false)
    val prevUserId = prefs.getString("pref_nox_host_user_id", "").orEmpty()
    val identityChanged = (prevActive != active) || (active && userId != prevUserId)
    val nextEpoch = if (identityChanged) prevEpoch + 1L else prevEpoch.coerceAtLeast(1L)

    val ed = prefs.edit()
        .putInt("pref_nox_host_protocol_version", protocolVer)
        .putString("pref_nox_host_base_url", baseUrl)
        .putLong("pref_nox_host_session_epoch", nextEpoch)
        .remove("__APP_STATE_nox_enc_session_v1")
        .remove("__PRIVATE_nox_enc_session_v1")

    if (!active || access.isEmpty() || identityChanged) {
        // Protocol v2 isolation: logout or account switch must reset +18 so it never leaks across users.
        ed.putBoolean("pref_show_adult_18", false)
    }

    if (active && access.isNotEmpty()) {
        ed.putBoolean("pref_nox_host_session_active", true)
            .putString("pref_nox_host_user_id", userId)
            .putString("pref_nox_host_username", username)
            .putString("pref_nox_host_display_name", displayName)
            .putString("pref_nox_host_avatar_url", params["avatarUrl"]?.jsonPrimitive?.content.orEmpty())
            .putString("pref_nox_host_banner_url", params["bannerUrl"]?.jsonPrimitive?.content.orEmpty())
            .putString("pref_nox_host_age_status", params["ageStatus"]?.jsonPrimitive?.content.orEmpty().ifBlank { "UNKNOWN" })
            .putBoolean("pref_nox_host_xp_eligible", params["xpEligible"]?.jsonPrimitive?.booleanOrNull ?: false)
            .putString("pref_nox_host_xp_reason", params["xpReason"]?.jsonPrimitive?.content.orEmpty())
            .putString("pref_nox_host_frame_name", params["frameName"]?.jsonPrimitive?.content.orEmpty())
            .putString("pref_nox_host_frame_color", params["frameColor"]?.jsonPrimitive?.content.orEmpty())
            .putString("pref_nox_host_equipped_title", params["equippedTitle"]?.jsonPrimitive?.content.orEmpty())
            .putInt("pref_nox_host_level", params["level"]?.jsonPrimitive?.intOrNull ?: 1)
            .putLong("pref_nox_host_season_xp", params["seasonXp"]?.jsonPrimitive?.longOrNull ?: 0L)
            .putInt("pref_nox_host_progress_percent", (params["progressPercent"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 100))
            .putInt("pref_nox_host_unlocked_ach", params["unlockedAch"]?.jsonPrimitive?.intOrNull ?: 0)
            .putInt("pref_nox_host_total_ach", params["totalAch"]?.jsonPrimitive?.intOrNull ?: 0)
            .putInt("pref_nox_host_rank", params["rankPosition"]?.jsonPrimitive?.intOrNull ?: 0)
    } else {
        ed.putBoolean("pref_nox_host_session_active", false)
            .remove("pref_nox_host_user_id")
            .remove("pref_nox_host_username")
            .remove("pref_nox_host_display_name")
            .remove("pref_nox_host_avatar_url")
            .remove("pref_nox_host_banner_url")
            .remove("pref_nox_host_age_status")
            .remove("pref_nox_host_xp_eligible")
            .remove("pref_nox_host_xp_reason")
            .remove("pref_nox_host_frame_name")
            .remove("pref_nox_host_frame_color")
            .remove("pref_nox_host_equipped_title")
            .remove("pref_nox_host_level")
            .remove("pref_nox_host_season_xp")
            .remove("pref_nox_host_progress_percent")
            .remove("pref_nox_host_unlocked_ach")
            .remove("pref_nox_host_total_ach")
            .remove("pref_nox_host_rank")
    }
    ed.apply()
    return buildJsonObject {
        put("ok", true)
        put("active", active && access.isNotEmpty())
        put("epoch", nextEpoch)
        put("identityChanged", identityChanged)
    }
}

private fun clearNoxHostAuthRpc(params: JsonObject): JsonObject {
    val merged = buildJsonObject {
        put("sourceId", params["sourceId"]?.jsonPrimitive?.content ?: "4679942111973328872")
        put("baseUrl", params["baseUrl"]?.jsonPrimitive?.content ?: "https://projectschicksal.org")
        put("active", false)
        put("accessToken", "")
    }
    return setNoxHostAuthRpc(merged)
}

private fun getNoxHostAuthRpc(): JsonObject = buildJsonObject {
    put("accessToken", eu.kanade.tachiyomi.network.ProjectNoxHostAuth.accessToken)
    put("refreshToken", eu.kanade.tachiyomi.network.ProjectNoxHostAuth.refreshToken)
    put("expiresAtEpochMs", eu.kanade.tachiyomi.network.ProjectNoxHostAuth.expiresAtEpochMs)
}

private fun getCookiesRpc(params: JsonObject): JsonObject {
    val url = params["url"]?.jsonPrimitive?.content?.ifBlank { null }
    val list = DesktopCookieJar.listCookies(url)
    val cookieHeader = if (!url.isNullOrBlank()) DesktopCookieJar.getCookieHeader(url) else ""
    val userAgent = if (!url.isNullOrBlank()) DesktopCookieJar.getUserAgent(url).orEmpty() else ""
    return buildJsonObject {
        put("count", list.size)
        if (cookieHeader.isNotBlank()) put("cookieHeader", cookieHeader)
        if (userAgent.isNotBlank()) put("userAgent", userAgent)
        put("cookies", buildJsonArray {
            for (c in list) {
                add(buildJsonObject {
                    put("name", c.name)
                    put("value", c.value)
                    put("domain", c.domain)
                    put("hostOnly", c.hostOnly)
                    put("path", c.path)
                    put("expiresAt", c.expiresAt)
                    put("secure", c.secure)
                    put("httpOnly", c.httpOnly)
                })
            }
        })
    }
}

private fun setCookiesRpc(params: JsonObject): JsonObject {
    val url = params["url"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing url")
    val urlHost = url.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
    val arr = params["cookies"]?.jsonArray ?: JsonArray(emptyList())
    val stored = arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
        val value = obj["value"]?.jsonPrimitive?.content ?: return@mapNotNull null
        val rawDomain = obj["domain"]?.jsonPrimitive?.content.orEmpty().trim()
        val path = obj["path"]?.jsonPrimitive?.content.orEmpty().ifBlank { "/" }
        val rawExpires = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 253402300799999L
        val expiresAt = DesktopCookieJar.normalizeExpiresAt(rawExpires)
        val secure = obj["secure"]?.jsonPrimitive?.booleanOrNull ?: false
        val httpOnly = obj["httpOnly"]?.jsonPrimitive?.booleanOrNull ?: false
        val hostOnly = obj["hostOnly"]?.jsonPrimitive?.booleanOrNull ?: (
            rawDomain.isEmpty() ||
                (!rawDomain.startsWith(".") && rawDomain.equals(urlHost, ignoreCase = true))
            )
        StoredCookie(name, value, rawDomain.removePrefix(".").lowercase().ifBlank { urlHost }, hostOnly, path, expiresAt, secure, httpOnly)
    }
    DesktopCookieJar.setCookiesBulk(url, stored)
    val ua = params["userAgent"]?.jsonPrimitive?.content?.trim().orEmpty()
    if (ua.isNotEmpty()) {
        url.toHttpUrlOrNull()?.host?.let { DesktopCookieJar.setUserAgent(it, ua) }
    }
    return buildJsonObject {
        put("ok", true)
        put("stored", stored.size)
        if (ua.isNotEmpty()) put("userAgentSynced", true)
    }
}

private fun clearCookiesRpc(params: JsonObject): JsonObject {
    val url = params["url"]?.jsonPrimitive?.content?.ifBlank { null }
    if (url != null) {
        DesktopCookieJar.clearForUrl(url)
    } else {
        DesktopCookieJar.clearAll()
    }
    return buildJsonObject { put("ok", true) }
}

private fun cs3Load(params: JsonObject, appCtx: Application): JsonObject {
    val jarPath = params["jarPath"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing jarPath")
    val pluginClass = params["pluginClass"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing pluginClass")
    val jarFile = File(jarPath)
    require(jarFile.isFile) { "CS3 JAR not found: $jarPath" }
    val beforeProviders = com.lagradost.cloudstream3.APIHolder.allProviders.map { "${it.name}|${it.lang}" }.toSet()
    val beforeExtractors = com.lagradost.cloudstream3.APIHolder.allExtractors.map { "${it.name}|${it.mainUrl}" }.toSet()
    val cl = SafeRegexClassLoader(arrayOf(jarFile.toURI().toURL()), com.lagradost.cloudstream3.MainAPI::class.java.classLoader)
    classLoaders.add(cl)
    val cls = Class.forName(pluginClass, true, cl)
    val plugin = cls.getDeclaredConstructor().newInstance()
    when (plugin) {
        is com.lagradost.cloudstream3.plugins.BasePlugin -> plugin.load()
        is com.lagradost.cloudstream3.plugins.Plugin -> {
            val zeroArgLoad = cls.methods.firstOrNull { it.name == "load" && it.parameterCount == 0 }
            if (zeroArgLoad != null) {
                zeroArgLoad.invoke(plugin)
            } else {
                plugin.load(appCtx)
            }
        }
        is com.lagradost.cloudstream3.MainAPI -> com.lagradost.cloudstream3.APIHolder.registerProvider(plugin)
        else -> {
            val oneArgCtx = cls.methods.firstOrNull {
                it.name == "load" && it.parameterCount == 1 && android.content.Context::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            val oneArgAny = cls.methods.firstOrNull { it.name == "load" && it.parameterCount == 1 }
            val zeroArgLoad = cls.methods.firstOrNull { it.name == "load" && it.parameterCount == 0 }
            when {
                oneArgCtx != null -> oneArgCtx.invoke(plugin, appCtx)
                zeroArgLoad != null -> zeroArgLoad.invoke(plugin)
                oneArgAny != null -> oneArgAny.invoke(plugin, null)
            }
        }
    }
    val addedProviders = com.lagradost.cloudstream3.APIHolder.allProviders.filter { "${it.name}|${it.lang}" !in beforeProviders }
    val addedExtractors = com.lagradost.cloudstream3.APIHolder.allExtractors.filter { "${it.name}|${it.mainUrl}" !in beforeExtractors }
    return buildJsonObject {
        put("loaded", true)
        put("addedProviders", buildJsonArray {
            for (p in addedProviders) add(serializeCs3Provider(p))
        })
        put("addedExtractors", addedExtractors.size)
        put("providers", buildJsonArray {
            for (p in com.lagradost.cloudstream3.APIHolder.allProviders) add(serializeCs3Provider(p))
        })
    }
}

private fun serializeCs3Provider(p: com.lagradost.cloudstream3.MainAPI): JsonObject = buildJsonObject {
    put("name", p.name)
    put("lang", p.lang)
    put("mainUrl", p.mainUrl)
    val hasMain = p.hasMainPage || p.mainPage.isNotEmpty()
    put("hasMainPage", hasMain)
    put("supportsSearch", true)
    put("isResolverOnly", !hasMain && p.supportedTypes.isEmpty())
    put("supportedTypes", buildJsonArray {
        for (t in p.supportedTypes) add(kotlinx.serialization.json.JsonPrimitive(t.name))
    })
    put("mainPages", buildJsonArray {
        for (mp in p.mainPage) {
            add(buildJsonObject {
                put("name", mp.name)
                put("data", mp.data)
                put("horizontalImages", mp.horizontalImages)
            })
        }
    })
}

private fun cs3ProviderInfo(params: JsonObject): JsonObject {
    val reqName = params["provider"]?.jsonPrimitive?.content?.trim().orEmpty()
    val all = com.lagradost.cloudstream3.APIHolder.allProviders
    val matched = if (reqName.isNotEmpty()) {
        all.firstOrNull { it.name.trim().equals(reqName, ignoreCase = true) }
    } else {
        all.firstOrNull()
    }
    return buildJsonObject {
        put("loaded", matched != null)
        put("providerCount", all.size)
        put("providers", buildJsonArray {
            for (p in all) add(serializeCs3Provider(p))
        })
        if (matched != null) put("provider", serializeCs3Provider(matched))
    }
}

private fun cs3Home(params: JsonObject): JsonObject {
    val api = requireCs3Provider(params)
    val page = params["page"]?.jsonPrimitive?.content?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val reqName = params["name"]?.jsonPrimitive?.content.orEmpty()
    val reqData = params["data"]?.jsonPrimitive?.content.orEmpty()
    val mainReq = if (reqData.isNotBlank()) {
        com.lagradost.cloudstream3.MainPageRequest(name = reqName.ifBlank { "Home" }, data = reqData)
    } else {
        val first = api.mainPage.firstOrNull()
        if (first != null) {
            com.lagradost.cloudstream3.MainPageRequest(name = first.name, data = first.data, horizontalImages = first.horizontalImages)
        } else {
            com.lagradost.cloudstream3.MainPageRequest(name = "Home", data = api.mainUrl)
        }
    }
    val home = runBlocking { api.getMainPage(page, mainReq) }
    val flattened = home?.items?.flatMap { section ->
        section.list.map { item -> section.name to item }
    }.orEmpty()
    return buildJsonObject {
        put("providerName", api.name)
        put("hasNextPage", home?.hasNext ?: false)
        put("mainPages", buildJsonArray {
            for (mp in api.mainPage) {
                add(buildJsonObject {
                    put("name", mp.name)
                    put("data", mp.data)
                    put("horizontalImages", mp.horizontalImages)
                })
            }
        })
        put("items", buildJsonArray {
            for ((sectionName, r) in flattened) {
                add(buildJsonObject {
                    put("name", r.name)
                    put("url", r.url)
                    put("apiName", r.apiName)
                    put("posterUrl", r.posterUrl ?: "")
                    put("type", r.type?.name ?: "Anime")
                    put("section", sectionName)
                })
            }
        })
    }
}

private fun requireCs3Provider(params: JsonObject): com.lagradost.cloudstream3.MainAPI {
    val name = params["provider"]?.jsonPrimitive?.content?.trim().orEmpty()
    val all = com.lagradost.cloudstream3.APIHolder.allProviders
    if (all.isEmpty()) {
        throw IllegalStateException("CS3_PROVIDER_NOT_LOADED: No CloudStream provider loaded")
    }
    if (name.isEmpty()) return all.first()
    return all.firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
        ?: if (all.size == 1) all.first()
        else throw IllegalStateException("CS3_PROVIDER_NOT_LOADED: Provider '$name' not registered (loaded=${all.map { it.name }})")
}

private fun cs3Search(params: JsonObject): JsonObject {
    val api = requireCs3Provider(params)
    val query = params["query"]?.jsonPrimitive?.content ?: ""
    val res = runBlocking {
        api.search(query, 1)?.items ?: api.search(query).orEmpty()
    }
    return buildJsonObject {
        put("items", buildJsonArray {
            for (r in res) {
                add(buildJsonObject {
                    put("name", r.name)
                    put("url", r.url)
                    put("apiName", r.apiName)
                    put("posterUrl", r.posterUrl ?: "")
                    put("type", r.type?.name ?: "Anime")
                })
            }
        })
    }
}

private fun cs3LoadDetails(params: JsonObject): JsonObject {
    val api = requireCs3Provider(params)
    val url = params["url"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing url")
    val detail = runBlocking { api.load(url) } ?: throw IllegalStateException("Empty load response")
    return buildJsonObject {
        put("name", detail.name)
        put("url", detail.url)
        put("apiName", detail.apiName)
        put("posterUrl", detail.posterUrl ?: "")
        put("plot", detail.plot ?: "")
        put("type", detail.type.name)
        detail.year?.let { put("year", it) }
        detail.duration?.let { put("duration", it) }
        detail.score?.value?.let { put("score", it) }
        detail.tags?.let { tags ->
            put("tags", buildJsonArray { tags.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
        if (detail is com.lagradost.cloudstream3.AnimeLoadResponse) {
            detail.backgroundPosterUrl?.let { put("backgroundPosterUrl", it) }
            detail.showStatus?.let { put("showStatus", it.name) }
        }
        if (detail is com.lagradost.cloudstream3.MovieLoadResponse) {
            put("isMovie", true)
            put("dataUrl", detail.dataUrl)
        } else if (detail is com.lagradost.cloudstream3.LiveStreamLoadResponse) {
            put("isLive", true)
            put("dataUrl", detail.dataUrl)
        }
        put("episodes", buildJsonArray {
            if (detail is com.lagradost.cloudstream3.AnimeLoadResponse) {
                for ((dub, eps) in detail.episodes) {
                    eps.forEach { ep ->
                        add(buildJsonObject {
                            put("data", ep.data)
                            put("name", ep.name ?: "")
                            ep.season?.let { put("season", it) }
                            ep.episode?.let { put("episode", it) }
                            put("posterUrl", ep.posterUrl ?: "")
                            put("dubStatus", dub.name)
                        })
                    }
                }
            } else if (detail is com.lagradost.cloudstream3.TvSeriesLoadResponse) {
                detail.episodes.forEach { ep ->
                    add(buildJsonObject {
                        put("data", ep.data)
                        put("name", ep.name ?: "")
                        ep.season?.let { put("season", it) }
                        ep.episode?.let { put("episode", it) }
                        put("posterUrl", ep.posterUrl ?: "")
                    })
                }
            }
        })
    }
}

private fun cs3ExtractLinks(params: JsonObject): JsonObject {
    val api = requireCs3Provider(params)
    val data = params["data"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing data")
    val links = mutableListOf<com.lagradost.cloudstream3.utils.ExtractorLink>()
    val subs = mutableListOf<com.lagradost.cloudstream3.SubtitleFile>()
    runBlocking {
        api.loadLinks(data, false, { s -> subs.add(s) }, { l -> links.add(l) })
    }
    return buildJsonObject {
        put("links", buildJsonArray {
            for (l in links) {
                add(buildJsonObject {
                    put("source", l.source)
                    put("name", l.name)
                    put("url", l.url)
                    put("referer", l.referer)
                    put("quality", l.quality)
                    put("isM3u8", l.isM3u8)
                    if (l.headers.isNotEmpty()) {
                        put("headers", buildJsonObject {
                            l.headers.forEach { (k, v) -> put(k, v) }
                        })
                    }
                })
            }
        })
        put("subtitles", buildJsonArray {
            for (s in subs) {
                add(buildJsonObject {
                    put("lang", s.lang)
                    put("url", s.url)
                })
            }
        })
    }
}

private fun probeReadFile(params: JsonObject): JsonObject {
    val path = params["path"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing path")
    return try {
        val text = Files.readString(File(path).toPath())
        buildJsonObject {
            put("readable", true)
            put("bytes", text.length)
        }
    } catch (e: Exception) {
        buildJsonObject {
            put("readable", false)
            put("errorType", e::class.java.simpleName)
            put("message", e.message ?: "Access denied")
        }
    }
}

private fun jsonToManga(params: JsonObject): SManga = SManga.create().apply {
    url = params["mangaUrl"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing mangaUrl")
    title = params["title"]?.jsonPrimitive?.content ?: ""
    val rawMemo = params["memoJson"]?.jsonPrimitive?.content
        ?: params["memo"]?.toString()
    if (!rawMemo.isNullOrBlank()) {
        runCatching {
            val parsed = kotlinx.serialization.json.Json.parseToJsonElement(rawMemo)
            if (parsed is JsonObject) memo = parsed
        }
    }
}

private fun mangaToJson(m: SManga, source: Source? = null): JsonObject = buildJsonObject {
    put("url", safeGet { m.url } ?: "")
    put("title", safeGet { m.title } ?: "")
    put("thumbnailUrl", m.thumbnail_url ?: "")
    put("author", m.author ?: "")
    put("artist", m.artist ?: "")
    put("description", m.description ?: "")
    put("genre", m.genre ?: "")
    put("status", m.status)
    put("initialized", m.initialized)
    put("memoJson", m.memo.toString())
    val webUrl = runCatching { (source as? HttpSource)?.getMangaUrl(m) }.getOrNull().orEmpty()
    if (webUrl.startsWith("http://") || webUrl.startsWith("https://")) {
        put("webUrl", webUrl)
    }
}

private inline fun <T> safeGet(block: () -> T): T? = try { block() } catch (_: UninitializedPropertyAccessException) { null }

private fun okJson(id: JsonElement?, result: JsonElement): String = buildJsonObject {
    put("id", id ?: JsonNull)
    put("ok", true)
    put("result", result)
}.toString()

private fun errorJson(id: JsonElement?, code: String, message: String): String = buildJsonObject {
    put("id", id ?: JsonNull)
    put("ok", false)
    put("error", buildJsonObject {
        put("code", code)
        put("message", message)
    })
}.toString()

private fun writeJson(out: java.io.PrintStream, line: String) {
    synchronized(outLock) {
        out.println(line)
        out.flush()
    }
}
