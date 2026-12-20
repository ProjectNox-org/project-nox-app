package eu.kanade.translation.recognizer.online

import android.content.Context
import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.recognizer.MegaOcrEngine
import eu.kanade.translation.recognizer.OcrEngine
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrPerformanceMetrics
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only), hardened for Project Nox:
 * - LAN / explicitly configured server only (never public ntfy tunnels).
 * - Bounded upload/response payloads to avoid OOM/protocol abuse.
 * - Transparent local fallback (never exposes credentials in logs).
 */
class PcServerOcrEngine(
    private val context: Context,
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
    private val fallbackFactory: () -> OcrEngine = { MegaOcrEngine(context, language, preferences) },
) : OcrEngine {
    override val type = OcrEngineType.PC_SERVER

    private val client by lazy {
        TranslationNetworkHelper.sharedClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private var localEngine: OcrEngine? = null
    private val localMutex = Mutex()

    override suspend fun recognize(image: OcrImage): OcrPage {
        if (System.currentTimeMillis() >= offlineUntilMs) {
            try {
                return withContext(Dispatchers.IO) { recognizeOnServer(image) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PcServerConnection.forget()
                offlineUntilMs = System.currentTimeMillis() + RETRY_AFTER_MS
                logcat(LogPriority.WARN) {
                    "PC OCR server unavailable (${e::class.simpleName}); falling back to local OCR for ${RETRY_AFTER_MS / 1000}s"
                }
            }
        }
        return localMutex.withLock {
            val local = localEngine ?: fallbackFactory().also { localEngine = it }
            local.recognize(image)
        }
    }

    private suspend fun recognizeOnServer(image: OcrImage): OcrPage {
        val base = PcServerConnection.resolve(client, preferences) ?: error("PC OCR server not found on LAN")
        val usingKey = PcServerConnection.usingKey(preferences)
        val authorization = PcServerConnection.authorization(preferences)
        val url = "$base/ocr".toHttpUrl().newBuilder()
            .addQueryParameter("lang", language.serverCode())
            .apply { PcServerConnection.readingDirection?.let { addQueryParameter("leitura", it) } }
            .build()
        val bytes = readBoundedBytes(image, MAX_UPLOAD_BYTES)
        val t0 = System.nanoTime()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authorization)
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val body = client.newCall(request).await().use { res ->
            if (res.code == 401 && usingKey) PcServerConnection.keyRejected(preferences)
            val s = readBoundedBody(res.body, MAX_RESPONSE_BYTES)
            check(res.isSuccessful) { "PC OCR server HTTP ${res.code}" }
            s
        }
        val json = JSONObject(body)
        val lines = json.optJSONArray("linhas") ?: JSONArray()
        val rawTexts = (0 until lines.length()).map { lines.optJSONObject(it)?.optString("texto").orEmpty() }
        runCatching { LowConfidenceRereader.reread(bytes, lines, language, preferences) }
            .onFailure { if (it is CancellationException) throw it }
        val corrections = buildMap {
            rawTexts.forEachIndexed { i, raw ->
                val now = lines.optJSONObject(i)?.optString("texto").orEmpty()
                if (raw.isNotBlank() && now.isNotBlank() && now != raw) put(raw, now)
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return PcServerResponseParser.parse(json, language, corrections)
            .copy(metrics = OcrPerformanceMetrics(0L, ms, ms))
    }

    suspend fun refine(refineId: String, corrections: Map<String, String> = emptyMap()): OcrPage? =
        withContext(Dispatchers.IO) {
            val base = PcServerConnection.resolve(client, preferences) ?: error("PC OCR server not found on LAN")
            val url = "$base/refino".toHttpUrl().newBuilder()
                .addPathSegment(refineId)
                .addQueryParameter("lang", language.serverCode())
                .apply { PcServerConnection.readingDirection?.let { addQueryParameter("leitura", it) } }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", PcServerConnection.authorization(preferences))
                .get()
                .build()
            val body = client.newCall(request).await().use { res ->
                if (res.code == 404) return@withContext null
                val s = readBoundedBody(res.body, MAX_RESPONSE_BYTES)
                check(res.isSuccessful) { "PC OCR refine HTTP ${res.code}" }
                s
            }
            val json = JSONObject(body)
            if (json.optString("estado") == "pendente" || json.optString("layout") == "pendente" || !json.has("linhas")) {
                return@withContext null
            }
            PcServerResponseParser.parse(json, language, corrections)
                .copy(layout = json.optString("layout", "pronto"))
        }

    override suspend fun releaseRescueCaches() {
        localEngine?.releaseRescueCaches()
    }

    override suspend fun release() {
        localMutex.withLock {
            localEngine?.release()
            localEngine = null
        }
    }

    private fun TextRecognizerLanguage.serverCode(): String = when (this) {
        TextRecognizerLanguage.ENGLISH -> "en"
        TextRecognizerLanguage.PORTUGUESE -> "pt"
        TextRecognizerLanguage.SPANISH -> "es"
        TextRecognizerLanguage.CHINESE -> "zh"
        TextRecognizerLanguage.JAPANESE -> "ja"
        TextRecognizerLanguage.KOREAN -> "ko"
    }

    private fun readBoundedBytes(image: OcrImage, limitBytes: Int): ByteArray {
        val raw = image.openInputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > limitBytes) {
                    throw IOException("Image exceeds PC OCR upload cap ($limitBytes bytes)")
                }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
        return raw
    }

    private fun readBoundedBody(body: okhttp3.ResponseBody, limitBytes: Int): String {
        val contentLength = body.contentLength()
        if (contentLength > limitBytes) {
            throw IOException("PC OCR server response exceeds cap ($limitBytes bytes)")
        }
        val source = body.source()
        source.request(limitBytes.toLong() + 1L)
        if (source.buffer.size > limitBytes) {
            throw IOException("PC OCR server response exceeded cap ($limitBytes bytes)")
        }
        return source.readUtf8()
    }

    companion object {
        private const val RETRY_AFTER_MS = 30_000L
        internal const val MAX_UPLOAD_BYTES = 25 * 1024 * 1024
        internal const val MAX_RESPONSE_BYTES = 20 * 1024 * 1024

        @Volatile
        private var offlineUntilMs = 0L
    }
}
