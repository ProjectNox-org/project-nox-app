package eu.kanade.translation.recognizer.online

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only), hardened for Project Nox:
 * - Strictly LAN / user-configured addresses only (public ntfy.sh tunnel relays removed).
 * - Explicit server identity verification on `/saude` so unrelated LAN services are never hit.
 * - Authenticated pairing (`/parear`) without transmitting credentials outside the local network.
 */
internal object PcServerConnection {

    @Volatile
    var readingDirection: String? = null

    const val PORT = 8777
    private const val CHECK_EVERY_MS = 60_000L

    @Volatile private var working: String? = null

    @Volatile private var checkedAtMs = 0L

    @Volatile private var lastAutoPairAttempt: String? = null

    private val autoPairLock = Mutex()

    enum class PairResult {
        PAIRED,
        WRONG_PASSWORD,
        FORBIDDEN,
        LOCKED,
        NOT_SUPPORTED,
        NOT_FOUND,
        FAILED,
        ;

        fun message(address: String?): String {
            val found = if (address != null) "Servidor encontrado: $address. " else ""
            return when (this) {
                PAIRED -> "Pareado na rede local!"
                WRONG_PASSWORD -> found + "Senha incorreta. Confira os 6 dígitos exibidos no servidor do PC."
                FORBIDDEN -> found + "O servidor aceita pareamento apenas na rede Wi-Fi local."
                LOCKED -> found + "Muitas tentativas incorretas. Aguarde alguns minutos e tente novamente."
                NOT_SUPPORTED -> found + "Este servidor não suporta troca de chave: usando a senha configurada na LAN."
                NOT_FOUND -> "Senha salva. O pareamento ocorrerá quando o celular estiver no mesmo Wi-Fi que o PC."
                FAILED -> found + "Não foi possível parear agora. Verifique se o servidor está ativo na rede local."
            }
        }
    }

    fun normalize(address: String): String {
        var s = address.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.contains("://")) s = "http://$s"
        val scheme = s.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return ""
        val hostPart = s.substringAfter("://").substringBefore('/')
        if (hostPart.isBlank()) return ""
        val hasPort = hostPart.substringAfterLast(']').contains(':')
        return if (!hasPort && scheme == "http") s.replaceFirst(hostPart, "$hostPart:$PORT") else s
    }

    fun candidates(raw: String): List<String> =
        raw.split(',', ';', ' ', '\n')
            .map(::normalize)
            .filter { it.isNotEmpty() && !it.contains("trycloudflare", ignoreCase = true) }
            .distinct()

    fun isLocalNetworkAddress(base: String): Boolean {
        val url = base.toHttpUrlOrNull() ?: return false
        val host = url.host.lowercase()
        if (host == "localhost" || host == "::1" || host.endsWith(".local") || host.endsWith(".lan")) return true
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        return addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || isCgnatOrTailscale(addr)
    }

    private fun isCgnatOrTailscale(addr: InetAddress): Boolean {
        val bytes = addr.address
        if (bytes.size != 4) return false
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return first == 100 && second in 64..127
    }

    fun authorization(preferences: TranslationPreferences): String {
        val key = preferences.ocrPcServerKey().get().trim()
        return if (key.isNotEmpty()) "Bearer $key" else "Bearer ${preferences.ocrPcServerPassword().get().trim()}"
    }

    fun usingKey(preferences: TranslationPreferences): Boolean = preferences.ocrPcServerKey().get().isNotBlank()

    fun keyRejected(preferences: TranslationPreferences) {
        preferences.ocrPcServerKey().set("")
        lastAutoPairAttempt = null
        working = null
        logcat(LogPriority.WARN) { "PC OCR server rejected stored key; resetting stored key for re-pairing on LAN" }
    }

    suspend fun resolve(client: OkHttpClient, preferences: TranslationPreferences): String? {
        val list = candidates(preferences.ocrPcServerUrl().get())
        val now = System.currentTimeMillis()
        working?.let {
            if (now - checkedAtMs < CHECK_EVERY_MS) return it
        }
        val probe = client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        for (base in (listOfNotNull(working) + list).distinct()) {
            if (alive(probe, base)) return foundLan(client, preferences, base)
        }
        val found = discover()
        for (base in found) {
            if (alive(probe, base)) {
                preferences.ocrPcServerUrl().set((found + list).distinct().joinToString(", "))
                return foundLan(client, preferences, base)
            }
        }
        working = null
        return null
    }

    fun forget() {
        working = null
    }

    private fun remember(base: String): String {
        working = base
        checkedAtMs = System.currentTimeMillis()
        return base
    }

    private suspend fun foundLan(client: OkHttpClient, preferences: TranslationPreferences, base: String): String {
        val password = preferences.ocrPcServerPassword().get().trim()
        if (preferences.ocrPcServerKey().get().isBlank() && password.isNotEmpty() && autoPairLock.tryLock()) {
            try {
                val attempt = "$base|${password.hashCode()}"
                if (attempt != lastAutoPairAttempt && preferences.ocrPcServerKey().get().isBlank()) {
                    lastAutoPairAttempt = attempt
                    val result = runCatching { pair(client, preferences, base, password) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .getOrDefault(PairResult.FAILED)
                    logcat(LogPriority.INFO) { "PC OCR server LAN pairing status: $result" }
                }
            } finally {
                autoPairLock.unlock()
            }
        }
        return remember(base)
    }

    suspend fun pair(
        client: OkHttpClient,
        preferences: TranslationPreferences,
        base: String,
        password: String,
    ): PairResult {
        if (password.isBlank()) return PairResult.WRONG_PASSWORD
        val http = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("$base/parear")
            .header("Authorization", "Bearer ${password.trim()}")
            .post(ByteArray(0).toRequestBody())
            .build()
        val (code, body) = runCatching {
            http.newCall(request).await().use { res -> res.code to res.body.string() }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull() ?: return PairResult.FAILED
        return when {
            code == 401 -> PairResult.WRONG_PASSWORD
            code == 403 -> PairResult.FORBIDDEN
            code == 429 -> PairResult.LOCKED
            code == 404 || code == 405 -> PairResult.NOT_SUPPORTED
            code !in 200..299 -> PairResult.FAILED
            else -> {
                val json = runCatching { JSONObject(body) }.getOrNull() ?: return PairResult.FAILED
                val key = json.optString("chave").trim()
                if (key.isEmpty()) return PairResult.FAILED
                val advertised = json.optJSONArray("enderecos")
                    ?.let { arr -> (0 until arr.length()).map { normalize(arr.optString(it)) } }
                    .orEmpty()
                val typed = candidates(preferences.ocrPcServerUrl().get())
                val merged = (listOf(base) + advertised + typed)
                    .filter { it.isNotEmpty() && !it.contains("trycloudflare", ignoreCase = true) }
                    .distinct()
                preferences.ocrPcServerKey().set(key)
                if (merged.isNotEmpty()) preferences.ocrPcServerUrl().set(merged.joinToString(", "))
                lastAutoPairAttempt = null
                PairResult.PAIRED
            }
        }
    }

    suspend fun pairNow(client: OkHttpClient, preferences: TranslationPreferences, password: String): PairResult {
        val probe = client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        var bases = candidates(preferences.ocrPcServerUrl().get())
        var result = PairResult.NOT_FOUND
        var anyAlive = false
        for (round in 0..1) {
            for (base in bases) {
                if (!alive(probe, base)) continue
                anyAlive = true
                when (val r = pair(client, preferences, base, password)) {
                    PairResult.PAIRED -> {
                        forget()
                        return r
                    }
                    PairResult.WRONG_PASSWORD, PairResult.LOCKED -> return r
                    else -> if (result == PairResult.NOT_FOUND || r == PairResult.FORBIDDEN) result = r
                }
            }
            if (anyAlive || round == 1) break
            bases = discover().filterNot { it in bases }
        }
        return result
    }

    internal fun isValidHealthResponse(code: Int, body: String): Boolean {
        if (code !in 200..299) return false
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return false
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        return json.optBoolean("ok", false) ||
            json.optInt("nox_ocr", 0) == 1 ||
            json.optString("status").equals("ok", ignoreCase = true) ||
            json.optString("estado").equals("ok", ignoreCase = true) ||
            json.has("modelos") ||
            json.has("motor")
    }

    private suspend fun alive(client: OkHttpClient, base: String): Boolean = runCatching {
        client.newCall(Request.Builder().url("$base/saude").build()).await().use { res ->
            isValidHealthResponse(res.code, res.body.string())
        }
    }.getOrDefault(false)

    suspend fun discover(): List<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 1500
                val ask = "NOX-OCR?".toByteArray()
                socket.send(DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), PORT))
                val buffer = ByteArray(2048)
                val until = System.currentTimeMillis() + 1500
                while (System.currentTimeMillis() < until) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val json = runCatching { JSONObject(String(packet.data, 0, packet.length)) }.getOrNull() ?: continue
                    if (json.optInt("nox_ocr") != 1) continue
                    val sender = normalize(packet.address.hostAddress.orEmpty())
                    if (sender.isNotEmpty()) found += sender
                    val list = json.optJSONArray("enderecos")
                    for (i in 0 until (list?.length() ?: 0)) {
                        val addr = normalize(list?.optString(i).orEmpty())
                        if (addr.isNotEmpty()) found += addr
                    }
                }
            }
        }
        found.filter { it.isNotEmpty() && isLocalNetworkAddress(it) }
    }
}
