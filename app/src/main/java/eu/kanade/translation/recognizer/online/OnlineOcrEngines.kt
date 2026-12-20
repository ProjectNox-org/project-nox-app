package eu.kanade.translation.recognizer.online

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.recognizer.OcrEngine
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrPerformanceMetrics
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.io.ByteArrayOutputStream
import kotlin.math.max

internal object OnlineOcrBitmapEncoder {
    data class EncodedImage(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val scaleToOriginal: Float,
        val mimeType: String,
    )

    fun encode(image: OcrImage, maxSidePx: Int = 1800, maxBytes: Int = 950 * 1024): EncodedImage {
        val raw = image.openInputStream().use { it.readBytes() }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        val origW = opts.outWidth.coerceAtLeast(1)
        val origH = opts.outHeight.coerceAtLeast(1)
        var sample = 1
        while (max(origW / sample, origH / sample) > maxSidePx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts)
            ?: error("Unable to decode image for online OCR")
        try {
            val scaleToOriginal = origW.toFloat() / bmp.width.coerceAtLeast(1)
            var quality = 88
            var encoded: ByteArray
            do {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                encoded = baos.toByteArray()
                quality -= 10
            } while (encoded.size > maxBytes && quality >= 45)
            return EncodedImage(
                bytes = encoded,
                width = origW,
                height = origH,
                scaleToOriginal = scaleToOriginal,
                mimeType = "image/jpeg",
            )
        } finally {
            bmp.recycle()
        }
    }

    fun parseLlmJsonBlocks(rawText: String, pageW: Int, pageH: Int): List<OcrTextBlock> {
        val cleaned = rawText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val array = runCatching { JSONArray(cleaned.substring(start, end + 1)) }.getOrNull() ?: return emptyList()
        val blocks = ArrayList<OcrTextBlock>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val text = obj.optString("text", "").trim()
            if (text.isBlank()) continue
            // Normalized 0..1000 coordinates or pixels
            val x = (obj.optDouble("x", 0.0).toFloat() / 1000f * pageW).coerceIn(0f, pageW.toFloat())
            val y = (obj.optDouble("y", 0.0).toFloat() / 1000f * pageH).coerceIn(0f, pageH.toFloat())
            val w = (obj.optDouble("w", obj.optDouble("width", 120.0)).toFloat() / 1000f * pageW).coerceAtLeast(12f)
            val h = (obj.optDouble("h", obj.optDouble("height", 60.0)).toFloat() / 1000f * pageH).coerceAtLeast(12f)
            val symH = (h / text.lines().size.coerceAtLeast(1)).coerceIn(10f, 64f)
            blocks.add(
                OcrTextBlock(
                    text = text,
                    x = x,
                    y = y,
                    width = minOf(w, pageW - x).coerceAtLeast(12f),
                    height = minOf(h, pageH - y).coerceAtLeast(12f),
                    symbolWidth = symH * 0.65f,
                    symbolHeight = symH,
                    angle = 0f,
                    confidence = 0.9f,
                ),
            )
        }
        return blocks
    }
}

class OcrSpaceEngine(
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.OCR_SPACE
    private val client by lazy { TranslationNetworkHelper.sharedClient }

    private fun ocrSpaceLang(): String = when (language) {
        TextRecognizerLanguage.ENGLISH -> "eng"
        TextRecognizerLanguage.PORTUGUESE -> "por"
        TextRecognizerLanguage.SPANISH -> "spa"
        TextRecognizerLanguage.FRENCH -> "fre"
        TextRecognizerLanguage.GERMAN -> "ger"
        TextRecognizerLanguage.ITALIAN -> "ita"
        TextRecognizerLanguage.INDONESIAN -> "eng"
        TextRecognizerLanguage.TURKISH -> "tur"
        TextRecognizerLanguage.VIETNAMESE -> "vnm"
        TextRecognizerLanguage.POLISH -> "pol"
        TextRecognizerLanguage.DUTCH -> "dut"
        TextRecognizerLanguage.RUSSIAN -> "rus"
        TextRecognizerLanguage.UKRAINIAN -> "ukr"
        TextRecognizerLanguage.ARABIC -> "ara"
        TextRecognizerLanguage.JAPANESE -> "jpn"
        TextRecognizerLanguage.KOREAN -> "kor"
        TextRecognizerLanguage.CHINESE -> "chs"
        TextRecognizerLanguage.CZECH -> "cze"
        TextRecognizerLanguage.HUNGARIAN -> "hun"
        TextRecognizerLanguage.SWEDISH -> "swe"
        TextRecognizerLanguage.DANISH -> "dan"
        TextRecognizerLanguage.FINNISH -> "fin"
        TextRecognizerLanguage.CROATIAN -> "hrv"
        TextRecognizerLanguage.SLOVENIAN -> "slv"
        TextRecognizerLanguage.BULGARIAN -> "bul"
        TextRecognizerLanguage.PERSIAN -> "ara"
        TextRecognizerLanguage.URDU -> "ara"
        else -> when {
            language.isCyrillicScript -> "rus"
            language.isArabicScript -> "ara"
            else -> "eng"
        }
    }

    override suspend fun release() = Unit

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val apiKey = preferences.ocrSpaceApiKey().get().trim()
        require(apiKey.isNotBlank()) { "OCR.space API Key não configurada." }
        val t0 = System.nanoTime()
        val encoded = OnlineOcrBitmapEncoder.encode(image, maxSidePx = 1600, maxBytes = 920 * 1024)
        val engineVer = preferences.ocrSpaceEngine().get().ifBlank { "2" }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("language", ocrSpaceLang())
            .addFormDataPart("isOverlayRequired", "true")
            .addFormDataPart("OCREngine", engineVer)
            .addFormDataPart(
                "file",
                "page.jpg",
                encoded.bytes.toRequestBody(encoded.mimeType.toMediaType()),
            )
            .build()

        val request = Request.Builder()
            .url("https://api.ocr.space/parse/image")
            .header("apikey", apiKey)
            .post(body)
            .build()

        val response = client.newCall(request).await()
        val rawBody = response.use { res ->
            val str = res.body.string()
            check(res.isSuccessful) { "OCR.space HTTP ${res.code}" }
            str
        }
        val root = JSONObject(rawBody)
        if (root.optBoolean("IsErroredOnProcessing", false)) {
            val err = root.optJSONArray("ErrorMessage")?.optString(0).orEmpty()
            error("OCR.space erro: ${err.ifBlank { "processamento falhou" }}")
        }
        val blocks = mutableListOf<OcrTextBlock>()
        val parsed = root.optJSONArray("ParsedResults")
        if (parsed != null && parsed.length() > 0) {
            val lines = parsed.getJSONObject(0).optJSONObject("TextOverlay")?.optJSONArray("Lines")
            if (lines != null) {
                for (i in 0 until lines.length()) {
                    val line = lines.getJSONObject(i)
                    val text = line.optString("LineText", "").trim()
                    if (text.isBlank()) continue
                    val words = line.optJSONArray("Words") ?: continue
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = 0f
                    var maxY = 0f
                    for (wIdx in 0 until words.length()) {
                        val w = words.getJSONObject(wIdx)
                        val l = w.optDouble("Left", 0.0).toFloat() * encoded.scaleToOriginal
                        val t = w.optDouble("Top", 0.0).toFloat() * encoded.scaleToOriginal
                        val width = w.optDouble("Width", 0.0).toFloat() * encoded.scaleToOriginal
                        val height = w.optDouble("Height", 0.0).toFloat() * encoded.scaleToOriginal
                        minX = minOf(minX, l)
                        minY = minOf(minY, t)
                        maxX = maxOf(maxX, l + width)
                        maxY = maxOf(maxY, t + height)
                    }
                    if (maxX > minX && maxY > minY) {
                        val h = maxY - minY
                        blocks += OcrTextBlock(
                            text = text,
                            x = minX,
                            y = minY,
                            width = maxX - minX,
                            height = h,
                            symbolWidth = h * 0.65f,
                            symbolHeight = h,
                            angle = 0f,
                            confidence = 0.85f,
                        )
                    }
                }
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        logcat(LogPriority.INFO) { "[NoxOCR] OCR.space blocks=${blocks.size} totalMs=$ms" }
        OcrPage(
            width = encoded.width,
            height = encoded.height,
            blocks = blocks,
            metrics = OcrPerformanceMetrics(0L, ms, ms),
        )
    }
}

class GeminiVisionOcrEngine(
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.GEMINI_VISION
    private val client by lazy { TranslationNetworkHelper.sharedClient }

    override suspend fun release() = Unit

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val key = (preferences.ocrGeminiApiKey().get().ifBlank {
            preferences.llmApiKey(tachiyomi.domain.translation.TranslationLlmProvider.GEMINI).get()
        }).trim()
        require(key.isNotBlank()) { "Gemini Vision API Key não configurada." }
        val model = preferences.ocrGeminiModel().get().trim().ifBlank { "gemini-2.5-flash" }
        val t0 = System.nanoTime()
        val encoded = OnlineOcrBitmapEncoder.encode(image)
        val b64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)

        val prompt = "Extract all comic speech bubbles and narration text in reading order. " +
            "Return ONLY a JSON array of objects with keys: text, x, y, w, h using 0..1000 normalized coordinates."
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", encoded.mimeType)
                                        .put("data", b64),
                                ),
                            ),
                    ),
                ),
            )
            put("generationConfig", JSONObject().put("temperature", 0.0))
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", key)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val bodyStr = client.newCall(req).await().use { res ->
            val s = res.body.string()
            check(res.isSuccessful) { "Gemini Vision HTTP ${res.code}" }
            s
        }
        val textOut = JSONObject(bodyStr)
            .optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
            ?.optString("text", "")
            .orEmpty()
        val blocks = OnlineOcrBitmapEncoder.parseLlmJsonBlocks(textOut, encoded.width, encoded.height)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        OcrPage(encoded.width, encoded.height, blocks, OcrPerformanceMetrics(0L, ms, ms))
    }
}

class GoogleCloudVisionOcrEngine(
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.GOOGLE_CLOUD_VISION
    private val client by lazy { TranslationNetworkHelper.sharedClient }

    override suspend fun release() = Unit

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val key = preferences.ocrGoogleVisionApiKey().get().trim()
        require(key.isNotBlank()) { "Google Cloud Vision API Key não configurada." }
        val t0 = System.nanoTime()
        val encoded = OnlineOcrBitmapEncoder.encode(image)
        val b64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)

        val payload = JSONObject().put(
            "requests",
            JSONArray().put(
                JSONObject()
                    .put("image", JSONObject().put("content", b64))
                    .put(
                        "features",
                        JSONArray().put(JSONObject().put("type", "DOCUMENT_TEXT_DETECTION")),
                    ),
            ),
        )
        val req = Request.Builder()
            .url("https://vision.googleapis.com/v1/images:annotate")
            .header("x-goog-api-key", key)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val bodyStr = client.newCall(req).await().use { res ->
            val s = res.body.string()
            check(res.isSuccessful) { "Google Cloud Vision HTTP ${res.code}" }
            s
        }
        val root = JSONObject(bodyStr)
        val annotations = root.optJSONArray("responses")?.optJSONObject(0)?.optJSONArray("textAnnotations")
        val blocks = mutableListOf<OcrTextBlock>()
        if (annotations != null && annotations.length() > 1) {
            for (i in 1 until annotations.length()) {
                val item = annotations.getJSONObject(i)
                val desc = item.optString("description", "").trim()
                if (desc.isBlank()) continue
                val verts = item.optJSONObject("boundingPoly")?.optJSONArray("vertices") ?: continue
                var minX = Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxX = 0f
                var maxY = 0f
                for (v in 0 until verts.length()) {
                    val pt = verts.getJSONObject(v)
                    val px = pt.optDouble("x", 0.0).toFloat() * encoded.scaleToOriginal
                    val py = pt.optDouble("y", 0.0).toFloat() * encoded.scaleToOriginal
                    minX = minOf(minX, px)
                    minY = minOf(minY, py)
                    maxX = maxOf(maxX, px)
                    maxY = maxOf(maxY, py)
                }
                if (maxX > minX && maxY > minY) {
                    val h = maxY - minY
                    blocks += OcrTextBlock(desc, minX, minY, maxX - minX, h, h * 0.65f, h, 0f, 0.92f)
                }
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        OcrPage(encoded.width, encoded.height, blocks, OcrPerformanceMetrics(0L, ms, ms))
    }
}

class AzureVisionOcrEngine(
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.AZURE_AI_VISION
    private val client by lazy { TranslationNetworkHelper.sharedClient }

    override suspend fun release() = Unit

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val key = preferences.ocrAzureVisionApiKey().get().trim()
        val endpoint = preferences.ocrAzureVisionEndpoint().get().trim().trimEnd('/')
        require(key.isNotBlank() && endpoint.startsWith("https://")) {
            "Azure AI Vision Endpoint HTTPS e API Key são obrigatórios."
        }
        val t0 = System.nanoTime()
        val encoded = OnlineOcrBitmapEncoder.encode(image)
        val url = "$endpoint/computervision/imageanalysis:analyze?api-version=2024-02-01&features=read"
        val req = Request.Builder()
            .url(url)
            .header("Ocp-Apim-Subscription-Key", key)
            .post(encoded.bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val bodyStr = client.newCall(req).await().use { res ->
            val s = res.body.string()
            check(res.isSuccessful) { "Azure Vision HTTP ${res.code}" }
            s
        }
        val blocks = mutableListOf<OcrTextBlock>()
        val readBlocks = JSONObject(bodyStr).optJSONObject("readResult")?.optJSONArray("blocks")
        if (readBlocks != null) {
            for (bIdx in 0 until readBlocks.length()) {
                val lines = readBlocks.getJSONObject(bIdx).optJSONArray("lines") ?: continue
                for (lIdx in 0 until lines.length()) {
                    val line = lines.getJSONObject(lIdx)
                    val text = line.optString("text", "").trim()
                    if (text.isBlank()) continue
                    val poly = line.optJSONArray("boundingPolygon") ?: continue
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = 0f
                    var maxY = 0f
                    for (pIdx in 0 until poly.length()) {
                        val pt = poly.getJSONObject(pIdx)
                        val px = pt.optDouble("x", 0.0).toFloat() * encoded.scaleToOriginal
                        val py = pt.optDouble("y", 0.0).toFloat() * encoded.scaleToOriginal
                        minX = minOf(minX, px)
                        minY = minOf(minY, py)
                        maxX = maxOf(maxX, px)
                        maxY = maxOf(maxY, py)
                    }
                    if (maxX > minX && maxY > minY) {
                        val h = maxY - minY
                        blocks += OcrTextBlock(text, minX, minY, maxX - minX, h, h * 0.65f, h, 0f, 0.90f)
                    }
                }
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        OcrPage(encoded.width, encoded.height, blocks, OcrPerformanceMetrics(0L, ms, ms))
    }
}

class CustomVisionOcrEngine(
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.CUSTOM_VISION_API
    private val client by lazy { TranslationNetworkHelper.sharedClient }

    override suspend fun release() = Unit

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val key = preferences.ocrCustomApiKey().get().trim()
        val endpoint = preferences.ocrCustomEndpoint().get().trim()
        val model = preferences.ocrCustomModel().get().trim().ifBlank { "gpt-4o-mini" }
        require(key.isNotBlank() && endpoint.startsWith("http")) {
            "Endpoint e API Key da API de Visão personalizada são obrigatórios."
        }
        val t0 = System.nanoTime()
        val encoded = OnlineOcrBitmapEncoder.encode(image)
        val b64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)

        val userContent = JSONArray()
            .put(
                JSONObject().put("type", "text").put(
                    "text",
                    "Extract all comic dialogue/narration boxes. Reply ONLY JSON array [{text,x,y,w,h}] in 0..1000 coords.",
                ),
            )
            .put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:${encoded.mimeType};base64,$b64"),
                ),
            )
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.0)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userContent)))

        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $key")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val bodyStr = client.newCall(req).await().use { res ->
            val s = res.body.string()
            check(res.isSuccessful) { "Custom Vision API HTTP ${res.code}" }
            s
        }
        val content = JSONObject(bodyStr)
            .optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content", "")
            .orEmpty()
        val blocks = OnlineOcrBitmapEncoder.parseLlmJsonBlocks(content, encoded.width, encoded.height)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        OcrPage(encoded.width, encoded.height, blocks, OcrPerformanceMetrics(0L, ms, ms))
    }
}
