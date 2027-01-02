package eu.kanade.tachiyomi.network

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val hostOnly: Boolean = false,
    val path: String = "/",
    val expiresAt: Long = 253402300799999L,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
)

data class CookieStoreEnvelope(
    val cookies: List<StoredCookie> = emptyList(),
    val agents: Map<String, String> = emptyMap(),
)

object DesktopCookieJar : CookieJar {
    private val gson = Gson()
    private val cookies = CopyOnWriteArrayList<StoredCookie>()
    private val agents = ConcurrentHashMap<String, String>()
    @Volatile
    private var storeFile: File? = null

    private fun isCloudflareDomainCookie(name: String): Boolean {
        val n = name.trim().lowercase()
        return n == "cf_clearance" || n == "__cf_bm" || n.startsWith("cf_chl_")
    }

    private fun normalizeStoredCookie(sc: StoredCookie): StoredCookie {
        val shouldDomainScope = !sc.name.startsWith("__Host-") &&
            sc.domain.isNotBlank() &&
            isCloudflareDomainCookie(sc.name) &&
            sc.hostOnly
        return if (shouldDomainScope) sc.copy(hostOnly = false) else sc
    }

    fun init(file: File) {
        synchronized(this) {
            storeFile = file
            file.parentFile?.mkdirs()
            cookies.clear()
            agents.clear()
            var repaired = false
            if (file.isFile) {
                try {
                    val text = file.readText(StandardCharsets.UTF_8).trim()
                    if (text.isNotEmpty()) {
                        val root: JsonElement = JsonParser.parseString(text)
                        val now = System.currentTimeMillis()
                        if (root.isJsonArray) {
                            val type = object : TypeToken<List<StoredCookie>>() {}.type
                            val loaded: List<StoredCookie>? = gson.fromJson(root, type)
                            if (loaded != null) {
                                for (raw in loaded) {
                                    if (raw.expiresAt <= now) continue
                                    val norm = normalizeStoredCookie(raw)
                                    if (norm != raw) repaired = true
                                    cookies.add(norm)
                                }
                            }
                        } else if (root.isJsonObject) {
                            val env = gson.fromJson(root, CookieStoreEnvelope::class.java)
                            if (env?.cookies != null) {
                                for (raw in env.cookies) {
                                    if (raw.expiresAt <= now) continue
                                    val norm = normalizeStoredCookie(raw)
                                    if (norm != raw) repaired = true
                                    cookies.add(norm)
                                }
                            }
                            if (env?.agents != null) {
                                for ((k, v) in env.agents) {
                                    val host = normalizeHostKey(k)
                                    val ua = v.trim()
                                    if (host.isNotEmpty() && ua.isNotEmpty()) {
                                        agents[host] = ua
                                    }
                                }
                            }
                        }
                    }
                    if (repaired) {
                        persistLocked()
                    }
                } catch (e: Throwable) {
                    System.err.println("[COOKIE-JAR] Arquivo corrompido movido para quarentena: ${e.javaClass.simpleName}")
                    runCatching {
                        val quarantine = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
                        Files.move(file.toPath(), quarantine.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        }
    }

    private fun normalizeHostKey(raw: String?): String {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return ""
        val parsed = if (t.contains("://")) t.toHttpUrlOrNull()?.host else t
        return parsed?.trim()?.removePrefix(".")?.lowercase().orEmpty()
    }

    private fun persistLocked() {
        val file = storeFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            val now = System.currentTimeMillis()
            val active = cookies.filter { it.expiresAt > now }
            val env = CookieStoreEnvelope(cookies = active, agents = agents.toMap())
            tmp.writeText(gson.toJson(env), StandardCharsets.UTF_8)
            runCatching {
                Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Throwable) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            runCatching {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
        }
    }

    @JvmStatic
    fun getUserAgent(host: String?): String? {
        val key = normalizeHostKey(host)
        if (key.isEmpty()) return null
        agents[key]?.let { return it }
        val parts = key.split('.')
        for (i in 1 until parts.size - 1) {
            val parent = parts.subList(i, parts.size).joinToString(".")
            agents[parent]?.let { return it }
        }
        if (!key.startsWith("www.")) {
            agents["www.$key"]?.let { return it }
        }
        return null
    }

    @JvmStatic
    fun setUserAgent(host: String?, ua: String?) {
        val key = normalizeHostKey(host)
        val cleanUa = ua?.trim().orEmpty()
        if (key.isEmpty() || cleanUa.isEmpty()) return
        synchronized(this) {
            agents[key] = cleanUa
            if (key.startsWith("www.")) {
                val apex = key.removePrefix("www.")
                if (apex.contains('.') && (!agents.containsKey(apex) || cleanUa.contains("AppleWebKit/"))) {
                    agents[apex] = cleanUa
                }
            }
            persistLocked()
        }
    }

    @JvmStatic
    fun clearUserAgent(host: String?) {
        val key = normalizeHostKey(host)
        if (key.isEmpty()) return
        synchronized(this) {
            if (agents.remove(key) != null) persistLocked()
        }
    }

    private fun StoredCookie.toOkHttp(): Cookie? = runCatching {
        val b = Cookie.Builder()
            .name(name)
            .value(value)
            .path(path.ifBlank { "/" })
            .expiresAt(expiresAt)
        if (hostOnly) b.hostOnlyDomain(domain) else b.domain(domain)
        if (secure) b.secure()
        if (httpOnly) b.httpOnly()
        b.build()
    }.getOrNull()

    private fun Cookie.toStored(): StoredCookie = StoredCookie(
        name = name,
        value = value,
        domain = domain,
        hostOnly = hostOnly,
        path = path,
        expiresAt = expiresAt,
        secure = secure,
        httpOnly = httpOnly,
    )

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(this) {
            val now = System.currentTimeMillis()
            for (c in cookies) {
                this.cookies.removeIf {
                    it.name == c.name &&
                        it.domain.equals(c.domain, ignoreCase = true) &&
                        it.path == c.path
                }
                if (c.expiresAt > now) {
                    this.cookies.add(c.toStored())
                }
            }
            persistLocked()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val matched = ArrayList<Cookie>()
        for (sc in cookies) {
            if (sc.expiresAt <= now) continue
            val ok = sc.toOkHttp() ?: continue
            if (ok.matches(url)) matched.add(ok)
        }
        return matched
    }

    @JvmStatic
    fun getCookieHeader(urlStr: String?): String {
        val url = urlStr?.toHttpUrlOrNull() ?: return ""
        return loadForRequest(url).joinToString("; ") { "${it.name}=${it.value}" }
    }

    @JvmStatic
    fun setCookie(urlStr: String?, rawValue: String?) {
        val url = urlStr?.toHttpUrlOrNull() ?: return
        val value = rawValue?.trim().orEmpty()
        if (value.isEmpty()) return
        val parsed = Cookie.parse(url, value) ?: return
        saveFromResponse(url, listOf(parsed))
    }

    @JvmStatic
    @JvmOverloads
    fun setCookieStructured(
        urlStr: String?,
        name: String?,
        value: String?,
        domain: String? = null,
        path: String? = "/",
        secure: Boolean = false,
        httpOnly: Boolean = false,
        expiresAt: Long = 253402300799999L,
        hostOnly: Boolean? = null,
    ): Boolean {
        val url = urlStr?.toHttpUrlOrNull() ?: return false
        val cleanName = name?.trim().orEmpty()
        if (cleanName.isEmpty()) return false
        val cleanValue = value ?: ""
        val urlHost = url.host.lowercase()
        val rawDomain = domain?.trim().orEmpty()
        val isHostOnly = hostOnly ?: (
            rawDomain.isEmpty() ||
                (!rawDomain.startsWith(".") && rawDomain.equals(urlHost, ignoreCase = true))
            )
        val cleanDomain = rawDomain.removePrefix(".").lowercase().ifBlank { urlHost }
        // Only accept cookies matching the request host or a parent domain
        if (urlHost != cleanDomain && !urlHost.endsWith(".$cleanDomain")) {
            return false
        }
        val cleanPath = path?.trim().orEmpty().ifBlank { "/" }
        val normExpires = normalizeExpiresAt(expiresAt)
        val sc = normalizeStoredCookie(
            StoredCookie(
                name = cleanName,
                value = cleanValue,
                domain = cleanDomain,
                hostOnly = isHostOnly,
                path = cleanPath,
                expiresAt = normExpires,
                secure = secure,
                httpOnly = httpOnly,
            ),
        )
        // Validate via OkHttp Cookie.Builder before storing (allows expired cookies so they delete existing ones)
        val probe = sc.copy(expiresAt = System.currentTimeMillis() + 60_000L).toOkHttp() ?: return false
        if (probe.name.isEmpty()) return false
        setCookiesBulk(urlStr, listOf(sc))
        return true
    }

    internal fun normalizeExpiresAt(raw: Long): Long = when {
        raw <= 0L -> 253402300799999L
        raw < 10_000_000_000L -> raw * 1000L
        else -> raw
    }

    fun setCookiesBulk(urlStr: String, items: List<StoredCookie>) {
        val url = urlStr.toHttpUrlOrNull() ?: return
        synchronized(this) {
            val now = System.currentTimeMillis()
            for (raw in items) {
                val sc = normalizeStoredCookie(raw)
                val dom = sc.domain.ifBlank { url.host }
                this.cookies.removeIf {
                    it.name == sc.name &&
                        it.domain.equals(dom, ignoreCase = true) &&
                        it.path == sc.path.ifBlank { "/" }
                }
                if (sc.expiresAt > now) {
                    this.cookies.add(sc.copy(domain = dom, path = sc.path.ifBlank { "/" }))
                }
            }
            persistLocked()
        }
    }

    fun listCookies(urlStr: String? = null): List<StoredCookie> {
        val now = System.currentTimeMillis()
        val url = urlStr?.toHttpUrlOrNull()
        return cookies.filter { sc ->
            if (sc.expiresAt <= now) return@filter false
            if (url == null) true else (sc.toOkHttp()?.matches(url) == true)
        }
    }

    fun clearForUrl(urlStr: String) {
        val url = urlStr.toHttpUrlOrNull() ?: return
        val host = url.host.lowercase()
        synchronized(this) {
            cookies.removeIf { sc ->
                val d = sc.domain.lowercase().removePrefix(".")
                host == d || host.endsWith(".$d")
            }
            agents.keys.removeIf { d ->
                host == d || host.endsWith(".$d")
            }
            persistLocked()
        }
    }

    @JvmStatic
    fun clearAll() {
        synchronized(this) {
            cookies.clear()
            agents.clear()
            persistLocked()
        }
    }

    @JvmStatic
    fun flush() {
        synchronized(this) { persistLocked() }
    }
}
