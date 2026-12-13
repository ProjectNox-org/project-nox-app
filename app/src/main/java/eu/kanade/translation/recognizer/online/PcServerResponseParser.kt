package eu.kanade.translation.recognizer.online

import eu.kanade.translation.model.ServerPatch
import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrPoint
import eu.kanade.translation.recognizer.PaddleTextBlockMapper
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Turns the optional LAN PC OCR server JSON (`/ocr` and `/refino`) into an [OcrPage].
 * Validates bounds and tolerates missing optional fields from older/custom servers.
 */
internal object PcServerResponseParser {

    private const val MAX_IMAGE_SIDE_PX = 32_768
    private const val MAX_OUTLINE_PX = 64f

    fun parse(
        json: JSONObject,
        language: TextRecognizerLanguage,
        corrections: Map<String, String> = emptyMap(),
    ): OcrPage {
        val width = json.getInt("largura")
        val height = json.getInt("altura")
        require(width in 1..MAX_IMAGE_SIDE_PX && height in 1..MAX_IMAGE_SIDE_PX) {
            "Invalid server page dimensions: ${width}x$height"
        }
        val lines = json.optJSONArray("linhas")?.objects().orEmpty().mapNotNull { line ->
            val raw = line.optString("texto", "")
            val box = line.optJSONArray("caixa") ?: return@mapNotNull null
            PaddleTextBlockMapper.map(
                text = corrections[raw] ?: raw,
                confidence = line.optDouble("confianca", 1.0).toFloat(),
                points = box.points(),
                pageWidth = width,
                sourceLanguage = language,
            )?.copy(
                textColor = line.optString("cor").parseHexColor(),
                outlineColor = line.optString("contorno").parseHexColor(),
                balloonIndex = line.optIntOrNull("balao"),
                panel = line.optIntOrNull("quadro"),
                readingOrder = line.optIntOrNull("ordem"),
                soundEffect = line.optString("tipo").equals("sfx", ignoreCase = true),
                fontStyle = line.optString("fonte_estilo").trim().lowercase().takeIf { it.isNotEmpty() },
                gradientTop = line.optString("cor_topo").parseHexColor(),
                gradientBottom = line.optString("cor_base").parseHexColor(),
                outlineWidth = line.optPositiveFloat("contorno_px", MAX_OUTLINE_PX),
                caption = line.optBoolean("legenda", false),
                sourceEngine = "pc_server",
            )
        }
        val balloons = json.optJSONArray("baloes")?.objects()?.mapNotNull { b ->
            val contorno = b.optJSONArray("contorno") ?: return@mapNotNull null
            OcrBalloon(
                polygon = contorno.points(),
                confidence = b.optDouble("confianca", 1.0).toFloat(),
                backgroundColor = b.optString("fundo").parseHexColor(),
                textColor = b.optString("texto").parseHexColor(),
                kind = b.optString("tipo").takeIf { it.isNotBlank() },
            )
        }.orEmpty()
        val patches = json.optJSONArray("remendos")?.objects()?.mapNotNull { p ->
            val box = p.optJSONArray("caixa") ?: return@mapNotNull null
            if (box.length() < 4) return@mapNotNull null
            val png = p.optString("png")
            if (png.isBlank()) return@mapNotNull null
            ServerPatch(box.getInt(0), box.getInt(1), box.getInt(2), box.getInt(3), png)
        }.orEmpty()
        val panels = json.optJSONArray("quadros")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val q = arr.optJSONArray(i) ?: return@mapNotNull null
                if (q.length() < 4) null else (0 until 4).map { q.getDouble(it).toFloat() }
            }
        }.orEmpty()
        val (splitBalloons, splitLines) = ServerBalloonGeometry.splitPinched(balloons, lines)
        return OcrPage(
            width = width,
            height = height,
            blocks = splitLines,
            balloons = splitBalloons,
            patches = patches,
            layout = json.optString("layout").takeIf { it.isNotBlank() },
            refineId = json.optString("refino_id").takeIf { it.isNotBlank() && json.optString("layout") == "pendente" },
            panels = panels,
            textCorrections = corrections,
        )
    }

    fun String.parseHexColor(): Int? =
        removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or 0xFF000000.toInt() }

    private fun JSONObject.optIntOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null

    private fun JSONObject.optPositiveFloat(key: String, max: Float): Float? =
        if (has(key) && !isNull(key)) optDouble(key, Double.NaN).toFloat().takeIf { it.isFinite() && it > 0f && it <= max } else null

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray.points(): List<OcrPoint> = (0 until length()).mapNotNull { i ->
        val p = optJSONArray(i) ?: return@mapNotNull null
        if (p.length() < 2) null else OcrPoint(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
    }
}
