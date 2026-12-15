package eu.kanade.translation

import android.graphics.PointF
import com.paddle.ocr.model.OCRBox
import com.paddle.ocr.postprocess.BoxSorter
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.OcrEngineCatalog
import eu.kanade.translation.recognizer.OcrEngineCategory
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslatorEngineCatalog
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class NoxRodada030OcrAndLayoutTest {

    @Test
    fun `ocr engine catalog separates local offline from online api and reports honest unvalidated states`() {
        assertTrue(OcrEngineType.DEFAULT_RECOMMENDED == OcrEngineType.MEGA_OCR)
        assertEquals(OcrEngineCategory.LOCAL_OFFLINE, OcrEngineType.AUTO_SMART.category)
        assertEquals(OcrEngineCategory.LOCAL_OFFLINE, OcrEngineType.PADDLE_OCR.category)
        assertEquals(OcrEngineCategory.LOCAL_OFFLINE, OcrEngineType.ML_KIT.category)
        assertEquals(OcrEngineCategory.ONLINE_API, OcrEngineType.OCR_SPACE.category)
        assertEquals(OcrEngineCategory.ONLINE_API, OcrEngineType.GEMINI_VISION.category)
        assertEquals(OcrEngineCategory.ONLINE_API, OcrEngineType.AZURE_AI_VISION.category)

        val autoInfo = OcrEngineCatalog.get(OcrEngineType.AUTO_SMART)
        assertTrue((autoInfo.overallScore ?: 0.0) >= 9.0)
        assertTrue(autoInfo.isLocalOffline)

        val paddleInfo = OcrEngineCatalog.get(OcrEngineType.PADDLE_OCR)
        assertTrue(paddleInfo.koreanSupport.contains("Não suportado", ignoreCase = true))

        // Online APIs and ARM64-only DBNet must never invent runtime scores on x86_64/no-key.
        val expectedUnvalidated = when (java.util.Locale.getDefault().language) {
            "pt" -> "Não validado"
            "es" -> "No validado"
            else -> "Not validated"
        }
        val dbnetInfo = OcrEngineCatalog.get(OcrEngineType.DBNET_HYBRID)
        assertNull(dbnetInfo.overallScore)
        assertEquals(expectedUnvalidated, dbnetInfo.formattedScore)
        OcrEngineType.onlineEntries.forEach { api ->
            val info = OcrEngineCatalog.get(api)
            assertNull(info.overallScore, "Online API ${api.name} should report null score")
            assertEquals(expectedUnvalidated, info.formattedScore)
        }
    }

    @Test
    fun `translator enum preserves backward ordinals and exposes extended engines`() {
        assertEquals(0, TextTranslators.MLKIT.ordinal)
        assertEquals(1, TextTranslators.GOOGLE.ordinal)
        assertEquals(2, TextTranslators.GEMINI.ordinal)
        assertEquals(3, TextTranslators.GROQ.ordinal)
        assertEquals(4, TextTranslators.DEEPL.ordinal)
        assertEquals(5, TextTranslators.AZURE_TRANSLATOR.ordinal)
        assertEquals(6, TextTranslators.DEEPSEEK.ordinal)
        assertEquals(7, TextTranslators.LIBRE_TRANSLATE.ordinal)
        assertEquals(8, TextTranslators.CUSTOM_OPENAI.ordinal)
        assertEquals(9, TextTranslators.MYMEMORY.ordinal)
        assertEquals(10, TextTranslators.MEGA.ordinal)
        assertEquals(11, TextTranslators.GROK.ordinal)
        assertEquals(12, TranslatorEngineCatalog.all.size)
        TranslatorEngineCatalog.all.forEach { entry ->
            assertTrue(entry.supportsNovels)
            assertTrue(entry.supportsManga)
        }
    }

    @Test
    fun `box sorter orders vertical japanese columns right to left within overlapping band`() {
        fun pt(px: Float, py: Float) = PointF().apply { x = px; y = py }
        fun makeBox(left: Float, top: Float, right: Float, bottom: Float): OCRBox {
            return OCRBox(
                points = listOf(
                    pt(left, top),
                    pt(right, top),
                    pt(right, bottom),
                    pt(left, bottom),
                ),
            )
        }
        // Left column starts slightly higher vertically than right column, matching 03_manga_ja_vertical
        val leftColumn = makeBox(left = 670f, top = 160f, right = 710f, bottom = 420f)
        val rightColumn = makeBox(left = 760f, top = 168f, right = 805f, bottom = 520f)
        val bottomBubble = makeBox(left = 210f, top = 600f, right = 250f, bottom = 840f)

        val sorted = BoxSorter.sortInReadingOrder(listOf(leftColumn, bottomBubble, rightColumn))
        assertEquals(listOf(760f, 670f, 210f), sorted.map { it.points.first().x })
    }

    @Test
    fun `balloon text shaper wraps long portuguese sentence inside narrow oval contours without overflow`() {
        // Oval chord widths: narrow at top/bottom poles (44%), wide at equator (92%)
        val leftFracs = listOf(0.28f, 0.18f, 0.10f, 0.06f, 0.04f, 0.04f, 0.04f, 0.04f, 0.06f, 0.10f, 0.18f, 0.28f)
        val rightFracs = leftFracs.map { 1f - it }
        val boxW = 140f
        val boxH = 260f
        val portuguese = "MESMO QUE TODOS OS MEUS INIMIGOS ME CERQUEM NESTES CORREDORES ESCUROS, EU NUNCA VOU DESISTIR!"

        val shaped = BalloonTextShaper.solve(
            text = portuguese,
            boxWidthPx = boxW,
            boxHeightPx = boxH,
            contourLeftFractions = leftFracs,
            contourRightFractions = rightFracs,
            minFontSizePx = 8f,
            maxFontSizePx = 22f,
            lineHeightMultiplier = 1.12f,
            horizontalPaddingPx = 4f,
        ) { sample, fontSizePx ->
            sample.length * fontSizePx * 0.56f
        }

        assertTrue(shaped.fitsInside, "Shaped paragraph must fit completely inside narrow oval")
        assertTrue(shaped.lines.size * shaped.lineHeightPx <= boxH + 0.5f)
        shaped.lines.forEachIndexed { idx, line ->
            val yTopFrac = ((shaped.yOffsetPx + idx * shaped.lineHeightPx) / boxH).coerceIn(0f, 1f)
            val yBotFrac = ((shaped.yOffsetPx + (idx + 1) * shaped.lineHeightPx) / boxH).coerceIn(0f, 1f)
            val slice = BalloonTextShaper.bandSpan(leftFracs, rightFracs, yTopFrac, yBotFrac)
            val maxAllowed = boxW * slice.widthFraction - 3.5f
            val actualWidth = line.length * shaped.fontSizePx * 0.56f
            assertTrue(
                actualWidth <= maxAllowed + 0.5f,
                "Line '$line' (w=$actualWidth) exceeded band chord ($maxAllowed) at y=$yTopFrac..$yBotFrac",
            )
        }
    }

    @Test
    fun `page translation serializes contour fractions backward compatibly`() {
        val page = PageTranslation(
            imgWidth = 800f,
            imgHeight = 1200f,
            blocks = mutableListOf(
                TranslationBlock(
                    text = "HELLO",
                    translation = "OLÁ",
                    width = 100f,
                    height = 50f,
                    symWidth = 10f,
                    symHeight = 14f,
                    angle = 0f,
                    x = 200f,
                    y = 300f,
                    regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
                    contourLeftFractions = listOf(0.2f, 0.05f, 0.2f),
                    contourRightFractions = listOf(0.8f, 0.95f, 0.8f),
                ),
            ),
        )
        val encoded = Json.encodeToString(page)
        val decoded = Json.decodeFromString<PageTranslation>(encoded)
        val block = decoded.blocks.single()
        assertEquals(TranslationBlock.REGION_TYPE_DIALOGUE, block.regionType)
        assertEquals(3, block.contourLeftFractions.size)
        assertTrue(abs(block.contourRightFractions[1] - 0.95f) < 0.001f)
    }
}
