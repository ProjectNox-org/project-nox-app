package eu.kanade.translation.recognizer

import kotlin.math.atan2
import kotlin.math.hypot

object PaddleTextBlockMapper {

    fun map(
        text: String,
        confidence: Float,
        points: List<OcrPoint>,
        pageWidth: Int = 0,
        sourceLanguage: TextRecognizerLanguage? = null,
    ): OcrTextBlock? {
        val rawNormalized = text.trim()
        val latinNormalized = normalizeLatinLookalikes(rawNormalized, sourceLanguage)
        val normalizedText = if (sourceLanguage == TextRecognizerLanguage.ENGLISH) {
            MlKitOcrEngine.normalizeRecognizedEnglishText(latinNormalized)
        } else {
            latinNormalized
        }
        if (normalizedText.isEmpty() || points.size < REQUIRED_POINT_COUNT) return null
        if (!confidence.isFinite() || confidence < MIN_CONFIDENCE) return null
        if (isRepetitiveHallucination(normalizedText)) return null
        if (sourceLanguage == TextRecognizerLanguage.ENGLISH && isCrossScriptArtHallucination(normalizedText)) {
            return null
        }

        val quad = points.take(REQUIRED_POINT_COUNT)
        if (quad.any { !it.x.isFinite() || !it.y.isFinite() }) return null

        val minX = quad.minOf(OcrPoint::x)
        val minY = quad.minOf(OcrPoint::y)
        val maxX = quad.maxOf(OcrPoint::x)
        val maxY = quad.maxOf(OcrPoint::y)
        val width = maxX - minX
        val height = maxY - minY
        if (width <= 0f || height <= 0f) return null

        val characterCount = normalizedText.count { !it.isWhitespace() }.coerceAtLeast(1)
        if (characterCount <= 2 && confidence < 0.48f && normalizedText.none { it.isLetterOrDigit() }) {
            return null
        }
        val boxArea = width * height
        val areaPerCharacter = boxArea / characterCount
        val widthScale = if (pageWidth > BASE_REFERENCE_PAGE_WIDTH) {
            pageWidth / BASE_REFERENCE_PAGE_WIDTH.toFloat()
        } else {
            1f
        }
        val maxAreaPerCharacter = MAX_AREA_PER_CHARACTER * widthScale * widthScale
        val isHighConfLexical = confidence >= 0.65f &&
            normalizedText.any(Char::isLetter) &&
            areaPerCharacter <= maxAreaPerCharacter * 1.6f
        if (!isHighConfLexical && areaPerCharacter > maxAreaPerCharacter && characterCount <= SHORT_TEXT_LIMIT) return null

        val topLeft = quad[0]
        val topRight = quad[1]
        val bottomRight = quad[2]
        val bottomLeft = quad[3]
        val topEdge = distance(topLeft, topRight)
        val bottomEdge = distance(bottomLeft, bottomRight)
        val leftEdge = distance(topLeft, bottomLeft)
        val rightEdge = distance(topRight, bottomRight)
        val rawLineWidth = (topEdge + bottomEdge) / 2f
        val rawLineHeight = (leftEdge + rightEdge) / 2f
        val verticalColumn = height > width * 1.35f &&
            (rawLineHeight > rawLineWidth * 1.35f || characterCount >= 2)
        val symW = if (verticalColumn) {
            minOf(rawLineWidth, width).coerceAtLeast(1f)
        } else {
            (rawLineWidth / characterCount).coerceAtLeast(1f)
        }
        val symH = if (verticalColumn) {
            (height / characterCount).coerceIn(8f, maxOf(8f, symW * 1.35f))
        } else {
            rawLineHeight.coerceAtLeast(1f)
        }

        return OcrTextBlock(
            text = normalizedText,
            x = minX,
            y = minY,
            width = width,
            height = height,
            symbolWidth = symW,
            symbolHeight = symH,
            angle = Math.toDegrees(
                atan2(
                    (topRight.y - topLeft.y).toDouble(),
                    (topRight.x - topLeft.x).toDouble(),
                ),
            ).toFloat(),
            confidence = confidence,
        )
    }

    internal fun isRepetitiveHallucination(text: String): Boolean {
        val compact = text.filterNot(Char::isWhitespace)
        if (compact.length < 3) return false
        val unique = compact.toSet()
        if (unique.size != 1) return false
        val ch = unique.first()
        if (ch in "!?.,-~～…ー—_=") return false
        // Genuine single-kana shouts like "あああ" or "ううう" occur in manga; target repeated CJK kanji strokes
        // such as "言言言", "三三三", "王王王" or non-alphanumeric symbol bursts emitted on painted hatching.
        val isKanjiOrHangulJamo = ch in '\u4E00'..'\u9FFF' || ch in '\u3130'..'\u318F'
        return isKanjiOrHangulJamo || (!ch.isLetterOrDigit() && compact.length >= 3) || compact.length >= 5
    }

    internal fun isCrossScriptArtHallucination(text: String): Boolean {
        val compact = text.filterNot(Char::isWhitespace)
        if (compact.isEmpty()) return false
        val asciiLetters = compact.count { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
        val cjkCount = compact.count { ch ->
            ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'
        }
        return asciiLetters == 0 && cjkCount > 0 && cjkCount * 5 >= compact.length * 3
    }

    /**
     * Adapted from Cronos (`6645ff3` `trocar_sosias`): maps Japanese/CJK fullwidth lookalike punctuation
     * and glyphs (e.g. "IーI" -> "I-I", "WHAT？" -> "WHAT?") back to ASCII Latin equivalents when the
     * block contains ASCII or target source language is English so genuine dialogue isn't dropped.
     */
    internal fun normalizeLatinLookalikes(
        text: String,
        sourceLanguage: TextRecognizerLanguage?,
    ): String {
        if (text.isEmpty()) return text
        if (sourceLanguage != null && sourceLanguage != TextRecognizerLanguage.ENGLISH) {
            val hasAscii = text.any { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
            if (!hasAscii) return text
        }
        var changed = false
        val mapped = buildString(text.length) {
            for (ch in text) {
                val rep = when (ch) {
                    'ー', '一', '－', '―' -> "-"
                    '丨', '｜' -> "I"
                    '口', '〇' -> "O"
                    '！' -> "!"
                    '？' -> "?"
                    '，', '、' -> ","
                    '．', '。', '・' -> "."
                    '：' -> ":"
                    '；' -> ";"
                    '（' -> "("
                    '）' -> ")"
                    '～', '〜' -> "~"
                    '「', '」', '『', '』' -> "\""
                    '…' -> "..."
                    '‥' -> ".."
                    else -> null
                }
                if (rep != null) {
                    changed = true
                    append(rep)
                } else {
                    append(ch)
                }
            }
        }
        if (!changed) return text
        val hasRemainingCjk = mapped.any { ch ->
            ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'
        }
        return if (!hasRemainingCjk || sourceLanguage == TextRecognizerLanguage.ENGLISH) mapped else text
    }

    private fun distance(first: OcrPoint, second: OcrPoint): Float =
        hypot(second.x - first.x, second.y - first.y)

    private const val REQUIRED_POINT_COUNT = 4
    private const val MIN_CONFIDENCE = 0.32f
    private const val SHORT_TEXT_LIMIT = 12
    private const val BASE_REFERENCE_PAGE_WIDTH = 1000
    private const val MAX_AREA_PER_CHARACTER = 180_000f
}
