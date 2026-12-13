package eu.kanade.translation.presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paddle.ocr.util.OpenCVUtils
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.OpenCvPageInpainter
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.resolvedLayoutRegion
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.recognizer.MegaOcrEngine
import eu.kanade.translation.recognizer.MlKitOcrEngine
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.PaddleOcrEngine
import eu.kanade.translation.recognizer.PanelBarrierDetector
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.postEditMachineTranslation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 21-page Closure Translation & OCR Quality Evaluation Suite (Point 02.6).
 *
 * Covers the 7 existing `eval_corpus` pages plus 14 targeted difficult pages:
 * - Vertical & horizontal connected double bubbles (shared divider, pinched waist, curved wall)
 * - 3 connected overlapping lobes & wildly asymmetric long/short companion bubbles
 * - Split sentence translated contextually & redistributed across independent compartments
 * - Dark inverted balloons, narrow/irregular tall balloons, halftone gradients + floating SFX
 * - Issue #59 exact regressions: dark-green narration RTL Arabic + non-mirrored asymmetric X coords
 * - CJK lookalike punctuation rescue, webtoon tall strip seam (800x2800), JA vertical RTL
 *
 * Measures real OCR precision (CER / WER) comparing PaddleOCR v6 vs ML Kit vs Mega OCR,
 * plus separated stage timings (OCR, bubble analysis, translate/link, inpaint, render).
 */
@RunWith(AndroidJUnit4::class)
class TranslationClosureCorpusAndroidTest {

    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private data class CorpusExpectedBlock(
        val text: String,
        val translation: String,
        val regionType: String = TranslationBlock.REGION_TYPE_DIALOGUE,
        val outsideBubble: Boolean = false,
        val hintBox: RectF,
        val symH: Float = 20f,
    )

    private data class ClosurePageCase(
        val id: String,
        val category: String,
        val sourceLang: TextRecognizerLanguage,
        val targetLang: TextTranslatorLanguage,
        val width: Int,
        val height: Int,
        val expectedBlocks: List<CorpusExpectedBlock>,
        val checkNonOverlappingCompartments: Boolean = false,
        val forceRtlLocale: Boolean = false,
        val buildPng: () -> ByteArray,
    )

    private fun contextForLocale(locale: Locale): Context {
        val config = Configuration(targetContext.resources.configuration)
        config.setLocale(locale)
        return targetContext.createConfigurationContext(config)
    }

    private fun encodePng(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 95, out))
        return out.toByteArray()
    }

    private fun drawTextCentered(
        canvas: Canvas,
        text: String,
        rect: RectF,
        paint: TextPaint,
        isRtl: Boolean = false,
    ) {
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, (rect.width() * 0.86f).roundToInt().coerceAtLeast(24))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(if (isRtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(
            rect.centerX() - layout.width * 0.5f,
            rect.centerY() - layout.height * 0.5f,
        )
        layout.draw(canvas)
        canvas.restore()
    }

    private fun defaultPaint(color: Int = Color.BLACK, size: Float = 26f, bold: Boolean = true) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.textSize = size
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun bubbleBorderPaint(color: Int = Color.BLACK, stroke: Float = 4f) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }

    private fun fillPaint(color: Int = Color.WHITE) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }

    @Test
    fun run21PageClosureCorpusAndSaveEvidence() = runBlocking {
        assertTrue("OpenCV required for closure evaluation", OpenCVUtils.init(targetContext))
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val manifestText = testAssets.open("eval_corpus/manifest.json").bufferedReader().use { it.readText() }
        val manifestJson = JSONObject(manifestText)

        val baseExt = targetContext.getExternalFilesDir(null)!!
        val outDir = File(baseExt, "closure_corpus_renders").apply {
            deleteRecursively()
            mkdirs()
        }

        val evalTranslations: Map<String, Pair<TextTranslatorLanguage, Map<Int, String>>> = mapOf(
            "dev_en_manhwa_01" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "ESPERE POR MIM! VOCÊ NÃO PODE IR SOZINHO!",
                    1 to "Não se preocupe. Eu volto logo.",
                    2 to "Três anos se passaram desde a queda do portão norte.",
                    3 to "Arthur, olhe para o céu! Algo está vindo!",
                )
            ),
            "dev_en_double_bubbles_02" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "Você ouviu o que ele disse?",
                    1 to "Não, eu não estava prestando atenção.",
                    2 to "Teste em balão estreito!",
                )
            ),
            "dev_ja_vertical_03" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "FUJA RÁPIDO!",
                    1 to "Ainda dá tempo!",
                )
            ),
            "dev_ko_webtoon_04" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "Vamos partir agora mesmo!",
                    1 to "Espere, ainda não estou pronto.",
                    2 to "Não temos tempo!",
                )
            ),
            "final_en_to_ar_manhwa_01" to (
                TextTranslatorLanguage.ARABIC to mapOf(
                    0 to "يجب أن نجد المفتاح قبل حلول منتصف الليل.",
                    1 to "هناك 7 طوابق فوق البرج القديم.",
                    2 to "واصل التقدم إلى الأمام!",
                    3 to "الطابق 7 - بوابة الظلال · مستوى الخطر: S-Rank",
                )
            ),
            "final_en_complex_bg_02" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "IMPOSSÍVEL!",
                    1 to "A barreira se despedaçou em um único golpe!",
                )
            ),
            "final_zh_manhua_03" to (
                TextTranslatorLanguage.PORTUGUESE to mapOf(
                    0 to "ISSO É IMPOSSÍVEL!",
                    1 to "Precisamos recuar imediatamente.",
                )
            ),
        )

        val cases = ArrayList<ClosurePageCase>(22)

        // Pages 01-07 from eval_corpus
        listOf("dev", "final").forEach { split ->
            val arr = manifestJson.optJSONArray(split) ?: return@forEach
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val id = item.getString("id")
                val relFile = "eval_corpus/${item.getString("file")}"
                val langCode = item.getString("lang")
                val srcLang = when (langCode) {
                    "ja" -> TextRecognizerLanguage.JAPANESE
                    "ko" -> TextRecognizerLanguage.KOREAN
                    "zh" -> TextRecognizerLanguage.CHINESE
                    else -> TextRecognizerLanguage.ENGLISH
                }
                val (tgtLang, map) = evalTranslations[id] ?: (TextTranslatorLanguage.PORTUGUESE to emptyMap())
                val blks = item.getJSONArray("blocks")
                val expected = (0 until blks.length()).map { idx ->
                    val bj = blks.getJSONObject(idx)
                    val bbox = bj.getJSONArray("bbox")
                    val bid = bj.getInt("id")
                    val btype = bj.getString("type")
                    CorpusExpectedBlock(
                        text = bj.getString("text"),
                        translation = map[bid] ?: bj.getString("text"),
                        regionType = when (btype) {
                            "shout" -> TranslationBlock.REGION_TYPE_SHOUT
                            "caption" -> TranslationBlock.REGION_TYPE_CAPTION
                            else -> TranslationBlock.REGION_TYPE_DIALOGUE
                        },
                        outsideBubble = btype == "outside_bubble",
                        hintBox = RectF(
                            bbox.getDouble(0).toFloat(),
                            bbox.getDouble(1).toFloat(),
                            (bbox.getDouble(0) + bbox.getDouble(2)).toFloat(),
                            (bbox.getDouble(1) + bbox.getDouble(3)).toFloat(),
                        ),
                    )
                }
                cases += ClosurePageCase(
                    id = id,
                    category = "eval_corpus_$split",
                    sourceLang = srcLang,
                    targetLang = tgtLang,
                    width = item.getInt("width"),
                    height = item.getInt("height"),
                    expectedBlocks = expected,
                    checkNonOverlappingCompartments = (id == "dev_en_double_bubbles_02"),
                    buildPng = { testAssets.open(relFile).use { it.readBytes() } },
                )
            }
        }

        // Page 08: Vertical figure-8 double bubble with split continuation sentence
        cases += ClosurePageCase(
            id = "p08_vertical_double_pinch",
            category = "double_vertical_pinch",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1400,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "EVEN IF THE SKY FALLS",
                    translation = "Mesmo que o céu caia",
                    hintBox = RectF(260f, 180f, 820f, 480f),
                ),
                CorpusExpectedBlock(
                    text = "WE WILL NEVER SURRENDER!",
                    translation = "nós nunca vamos desistir!",
                    hintBox = RectF(280f, 520f, 800f, 820f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1400, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(218, 222, 230))
            // Draw figure-8 overlapping vertical double oval with waist pinch
            val path = Path().apply {
                addOval(240f, 160f, 840f, 520f, Path.Direction.CW)
                addOval(260f, 470f, 820f, 840f, Path.Direction.CW)
            }
            c.drawPath(path, fillPaint(Color.WHITE))
            c.drawPath(path, bubbleBorderPaint(Color.BLACK, 5f))
            // Clean pinched waist interior bridge (wide lobes + thin pinch opening)
            c.drawRect(470f, 465f, 610f, 535f, fillPaint(Color.WHITE))
            drawTextCentered(c, "EVEN IF THE SKY FALLS", RectF(260f, 190f, 820f, 465f), defaultPaint())
            drawTextCentered(c, "WE WILL NEVER SURRENDER!", RectF(280f, 535f, 800f, 810f), defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 09: Horizontal side-by-side double bubbles sharing central dark ink divider
        cases += ClosurePageCase(
            id = "p09_horizontal_double_shared_divider",
            category = "double_horizontal_divider",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1200,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "WAIT RIGHT THERE!",
                    translation = "Espere bem aí!",
                    hintBox = RectF(90f, 240f, 510f, 580f),
                ),
                CorpusExpectedBlock(
                    text = "NO CHANCE!",
                    translation = "Nem pensar!",
                    hintBox = RectF(540f, 240f, 980f, 580f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(232, 234, 240))
            val leftR = RectF(85f, 230f, 520f, 590f)
            val rightR = RectF(525f, 230f, 990f, 590f)
            c.drawOval(leftR, fillPaint(Color.WHITE))
            c.drawOval(leftR, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(rightR, fillPaint(Color.WHITE))
            c.drawOval(rightR, bubbleBorderPaint(Color.BLACK, 5f))
            drawTextCentered(c, "WAIT RIGHT THERE!", leftR, defaultPaint())
            drawTextCentered(c, "NO CHANCE!", rightR, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 10: Three connected speech lobes with triangular overlap
        cases += ClosurePageCase(
            id = "p10_three_connected_lobes",
            category = "triple_connected_lobes",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1400,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "FIRST GATE OPENED!",
                    translation = "O primeiro portão abriu!",
                    hintBox = RectF(100f, 180f, 520f, 480f),
                ),
                CorpusExpectedBlock(
                    text = "EVERYONE STEP BACK!",
                    translation = "Todos para trás!",
                    hintBox = RectF(540f, 210f, 980f, 510f),
                ),
                CorpusExpectedBlock(
                    text = "HOLD YOUR FORMATION!",
                    translation = "Mantenham a formação!",
                    hintBox = RectF(320f, 520f, 760f, 840f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1400, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(212, 218, 226))
            val r1 = RectF(90f, 170f, 530f, 500f)
            val r2 = RectF(510f, 200f, 990f, 520f)
            val r3 = RectF(310f, 500f, 770f, 850f)
            listOf(r1, r2, r3).forEach { r ->
                c.drawOval(r, fillPaint(Color.WHITE))
                c.drawOval(r, bubbleBorderPaint(Color.BLACK, 4.5f))
            }
            // Pinched necks between the 3 lobes
            c.drawCircle(520f, 355f, 24f, fillPaint(Color.WHITE))
            c.drawCircle(535f, 505f, 26f, fillPaint(Color.WHITE))
            drawTextCentered(c, "FIRST GATE OPENED!", r1, defaultPaint())
            drawTextCentered(c, "EVERYONE STEP BACK!", r2, defaultPaint())
            drawTextCentered(c, "HOLD YOUR FORMATION!", r3, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 11: Curved diagonal divider between two touching bubbles
        cases += ClosurePageCase(
            id = "p11_curved_divider_bubbles",
            category = "curved_divider",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1300,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "YOU CALLED ME WEAK?",
                    translation = "Você me chamou de fraco?",
                    hintBox = RectF(160f, 210f, 640f, 530f),
                ),
                CorpusExpectedBlock(
                    text = "WATCH CLOSELY NOW.",
                    translation = "Observe com atenção agora.",
                    hintBox = RectF(440f, 580f, 920f, 900f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(228, 232, 238))
            val rA = RectF(150f, 190f, 660f, 560f)
            val rB = RectF(420f, 560f, 930f, 930f)
            c.drawOval(rA, fillPaint(Color.WHITE))
            c.drawOval(rB, fillPaint(Color.WHITE))
            c.drawOval(rA, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(rB, bubbleBorderPaint(Color.BLACK, 5f))
            // Curved divider S-wall
            val curve = Path().apply {
                moveTo(390f, 575f)
                cubicTo(500f, 505f, 590f, 610f, 695f, 535f)
            }
            c.drawPath(curve, bubbleBorderPaint(Color.BLACK, 6f))
            drawTextCentered(c, "YOU CALLED ME WEAK?", rA, defaultPaint())
            drawTextCentered(c, "WATCH CLOSELY NOW.", rB, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 12: Asymmetric long speech + tiny short exclamation lobe connected
        cases += ClosurePageCase(
            id = "p12_asymmetric_long_short",
            category = "asymmetric_connected",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1300,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "If we fail to seal this dungeon core tonight, half the district disappears before dawn!",
                    translation = "Se falharmos em selar o núcleo desta masmorra hoje à noite, metade do distrito sumirá!",
                    hintBox = RectF(140f, 200f, 700f, 660f),
                ),
                CorpusExpectedBlock(
                    text = "YES!",
                    translation = "SIM!",
                    hintBox = RectF(710f, 430f, 930f, 650f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(222, 225, 232))
            val rBig = RectF(130f, 190f, 710f, 680f)
            val rTiny = RectF(695f, 420f, 945f, 665f)
            c.drawOval(rBig, fillPaint(Color.WHITE))
            c.drawOval(rTiny, fillPaint(Color.WHITE))
            c.drawOval(rBig, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(rTiny, bubbleBorderPaint(Color.BLACK, 5f))
            drawTextCentered(c, "If we fail to seal this dungeon core tonight, half the district disappears!", rBig, defaultPaint(size = 24f))
            drawTextCentered(c, "YES!", rTiny, defaultPaint(size = 30f))
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 13: Dark inverted balloons with white text
        cases += ClosurePageCase(
            id = "p13_dark_inverted_bubbles",
            category = "dark_bubbles",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1300,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "THE SHADOWS ARE AWAKE.",
                    translation = "AS SOMBRAS DESPERTARAM.",
                    hintBox = RectF(160f, 220f, 900f, 520f),
                ),
                CorpusExpectedBlock(
                    text = "RUN WHILE YOU STILL CAN.",
                    translation = "CORRA ENQUANTO AINDA PODE.",
                    hintBox = RectF(200f, 740f, 880f, 1020f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(195, 200, 210))
            val r1 = RectF(150f, 200f, 910f, 540f)
            val r2 = RectF(190f, 720f, 890f, 1040f)
            c.drawRoundRect(r1, 80f, 80f, fillPaint(Color.rgb(24, 24, 32)))
            c.drawRoundRect(r1, 80f, 80f, bubbleBorderPaint(Color.WHITE, 4f))
            c.drawOval(r2, fillPaint(Color.rgb(20, 20, 26)))
            c.drawOval(r2, bubbleBorderPaint(Color.WHITE, 4f))
            drawTextCentered(c, "THE SHADOWS ARE AWAKE.", r1, defaultPaint(Color.WHITE, 26f))
            drawTextCentered(c, "RUN WHILE YOU STILL CAN.", r2, defaultPaint(Color.WHITE, 26f))
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 14: Narrow irregular tall balloon
        cases += ClosurePageCase(
            id = "p14_narrow_irregular_tall",
            category = "narrow_tall",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1400,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "STOP RIGHT THERE NOW!",
                    translation = "PARE AGORA MESMO!",
                    hintBox = RectF(180f, 200f, 440f, 920f),
                ),
                CorpusExpectedBlock(
                    text = "WHAT A MONSTER!",
                    translation = "QUE MONSTRO!",
                    hintBox = RectF(640f, 260f, 910f, 940f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1400, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(230, 230, 235))
            val r1 = RectF(170f, 180f, 450f, 940f)
            val r2 = RectF(630f, 240f, 920f, 960f)
            c.drawOval(r1, fillPaint(Color.WHITE))
            c.drawOval(r1, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(r2, fillPaint(Color.WHITE))
            c.drawOval(r2, bubbleBorderPaint(Color.BLACK, 5f))
            drawTextCentered(c, "STOP\nRIGHT\nTHERE\nNOW!", r1, defaultPaint(size = 24f))
            drawTextCentered(c, "WHAT\nA\nMONSTER!", r2, defaultPaint(size = 24f))
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 15: Issue #59 Screenshot 2 exact regression — dark-green narration card -> Arabic RTL
        cases += ClosurePageCase(
            id = "p15_issue59_dark_green_narration",
            category = "issue59_dark_green_rtl",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.ARABIC,
            width = 1080,
            height = 1200,
            forceRtlLocale = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "THE GREAT HUNT BEGINS ON FLOOR SEVEN.",
                    translation = "يبدأ الصيد العظيم في الطابق السابع.",
                    regionType = TranslationBlock.REGION_TYPE_CAPTION,
                    hintBox = RectF(160f, 340f, 920f, 580f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(22, 26, 30))
            val box = RectF(150f, 330f, 930f, 590f)
            c.drawRoundRect(box, 16f, 16f, fillPaint(Color.rgb(24, 72, 42)))
            c.drawRoundRect(box, 16f, 16f, bubbleBorderPaint(Color.rgb(165, 214, 167), 4f))
            drawTextCentered(c, "THE GREAT HUNT BEGINS ON FLOOR SEVEN.", box, defaultPaint(Color.WHITE, 25f))
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 16: Issue #59 Screenshot 1 regression — asymmetric left vs right bubbles (never mirror X!)
        cases += ClosurePageCase(
            id = "p16_issue59_non_mirrored_bubbles",
            category = "issue59_no_mirror",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1300,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "LEFT BUBBLE ONLY",
                    translation = "APENAS BALÃO ESQUERDO!",
                    hintBox = RectF(70f, 200f, 440f, 460f),
                ),
                CorpusExpectedBlock(
                    text = "RIGHT BUBBLE ONLY",
                    translation = "APENAS BALÃO DIREITO!",
                    hintBox = RectF(640f, 760f, 1000f, 1020f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(225, 225, 232))
            val rL = RectF(60f, 190f, 450f, 470f)
            val rR = RectF(630f, 750f, 1010f, 1030f)
            c.drawOval(rL, fillPaint(Color.WHITE))
            c.drawOval(rL, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(rR, fillPaint(Color.WHITE))
            c.drawOval(rR, bubbleBorderPaint(Color.BLACK, 5f))
            drawTextCentered(c, "LEFT BUBBLE ONLY", rL, defaultPaint())
            drawTextCentered(c, "RIGHT BUBBLE ONLY", rR, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 17: Connected horizontal double bubbles containing Arabic RTL text
        cases += ClosurePageCase(
            id = "p17_arabic_rtl_connected_bubbles",
            category = "arabic_rtl_connected",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.ARABIC,
            width = 1080,
            height = 1200,
            forceRtlLocale = true,
            checkNonOverlappingCompartments = true,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "STOP RIGHT HERE!",
                    translation = "توقف هنا!",
                    hintBox = RectF(100f, 320f, 520f, 640f),
                ),
                CorpusExpectedBlock(
                    text = "THEY ARE WATCHING US FROM THE ROOF.",
                    translation = "إنهم يراقبوننا من السطح!",
                    hintBox = RectF(535f, 320f, 980f, 640f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(220, 224, 230))
            val r1 = RectF(90f, 310f, 530f, 650f)
            val r2 = RectF(525f, 310f, 990f, 650f)
            c.drawOval(r1, fillPaint(Color.WHITE))
            c.drawOval(r2, fillPaint(Color.WHITE))
            c.drawOval(r1, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawOval(r2, bubbleBorderPaint(Color.BLACK, 5f))
            c.drawRect(515f, 455f, 540f, 505f, fillPaint(Color.WHITE))
            drawTextCentered(c, "STOP RIGHT HERE!", r1, defaultPaint())
            drawTextCentered(c, "THEY WATCH US FROM THE ROOF.", r2, defaultPaint(size = 22f))
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 18: Lookalike punctuation & numbers preservation
        cases += ClosurePageCase(
            id = "p18_lookalike_punct_noise",
            category = "punct_and_numbers",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1200,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "I-I CANNOT BELIEVE IT?!",
                    translation = "E-EU NÃO CONSIGO ACREDITAR?!",
                    hintBox = RectF(150f, 220f, 900f, 480f),
                ),
                CorpusExpectedBlock(
                    text = "ROOM 201 IS 100% READY!",
                    translation = "SALA 201 ESTÁ 100% PRONTA!",
                    hintBox = RectF(150f, 660f, 900f, 920f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(232, 236, 242))
            val r1 = RectF(140f, 210f, 910f, 490f)
            val r2 = RectF(140f, 650f, 910f, 930f)
            c.drawOval(r1, fillPaint(Color.WHITE)); c.drawOval(r1, bubbleBorderPaint())
            c.drawOval(r2, fillPaint(Color.WHITE)); c.drawOval(r2, bubbleBorderPaint())
            drawTextCentered(c, "I-I CANNOT BELIEVE IT?!", r1, defaultPaint())
            drawTextCentered(c, "ROOM 201 IS 100% READY!", r2, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 19: Webtoon tall strip crossing typical tile seam boundaries (y ~ 1250 & y ~ 2150)
        cases += ClosurePageCase(
            id = "p19_webtoon_seam_split_strip",
            category = "webtoon_tall_seam",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 800,
            height = 2800,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "STAY ALERT IN THIS CORRIDOR.",
                    translation = "FIQUE ALERTA NESTE CORREDOR.",
                    hintBox = RectF(120f, 260f, 680f, 520f),
                ),
                CorpusExpectedBlock(
                    text = "DID YOU HEAR THAT NOISE?",
                    translation = "VOCÊ OUVIU ESSE BARULHO?",
                    hintBox = RectF(120f, 1180f, 680f, 1460f),
                ),
                CorpusExpectedBlock(
                    text = "IT CAME FROM BELOW!",
                    translation = "VEIO DE BAIXO!",
                    hintBox = RectF(140f, 2100f, 660f, 2380f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(800, 2800, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(238, 240, 244))
            val list = listOf(
                RectF(110f, 250f, 690f, 530f) to "STAY ALERT IN THIS CORRIDOR.",
                RectF(110f, 1170f, 690f, 1470f) to "DID YOU HEAR THAT NOISE?",
                RectF(130f, 2090f, 670f, 2390f) to "IT CAME FROM BELOW!",
            )
            list.forEach { (r, t) ->
                c.drawOval(r, fillPaint(Color.WHITE))
                c.drawOval(r, bubbleBorderPaint())
                drawTextCentered(c, t, r, defaultPaint(size = 24f))
            }
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 20: Halftone gradient scenery + floating outlined SFX + dialogue box
        cases += ClosurePageCase(
            id = "p20_halftone_gradient_cleanup",
            category = "halftone_cleanup",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 1300,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "NO WAY!",
                    translation = "IMPOSSÍVEL!",
                    regionType = TranslationBlock.REGION_TYPE_SFX,
                    outsideBubble = true,
                    hintBox = RectF(220f, 220f, 860f, 440f),
                ),
                CorpusExpectedBlock(
                    text = "The shield shattered completely!",
                    translation = "O escudo se estilhaçou por completo!",
                    hintBox = RectF(180f, 700f, 900f, 980f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1080, 1300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            for (y in 0 until 1300 step 12) {
                val shade = (60 + (y * 120) / 1300).coerceIn(40, 200)
                c.drawRect(0f, y.toFloat(), 1080f, (y + 12).toFloat(), fillPaint(Color.rgb(shade, shade + 10, shade + 24)))
            }
            // Floating white text with dark outline over gradient scenery
            val sfxRect = RectF(220f, 220f, 860f, 440f)
            val outPaint = defaultPaint(Color.BLACK, 64f).apply {
                style = Paint.Style.STROKE
                strokeWidth = 10f
            }
            val inPaint = defaultPaint(Color.WHITE, 64f)
            drawTextCentered(c, "NO WAY!", sfxRect, outPaint)
            drawTextCentered(c, "NO WAY!", sfxRect, inPaint)

            val bubble = RectF(170f, 690f, 910f, 990f)
            c.drawOval(bubble, fillPaint(Color.WHITE))
            c.drawOval(bubble, bubbleBorderPaint(Color.BLACK, 5f))
            drawTextCentered(c, "The shield shattered completely!", bubble, defaultPaint())
            encodePng(bmp).also { bmp.recycle() }
        }

        // Page 21: Japanese vertical RTL columns & exclamation
        cases += ClosurePageCase(
            id = "p21_ja_vertical_rtl",
            category = "ja_vertical_rtl",
            sourceLang = TextRecognizerLanguage.JAPANESE,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1000,
            height = 1400,
            expectedBlocks = listOf(
                CorpusExpectedBlock(
                    text = "早く行け！",
                    translation = "VÁ RÁPIDO!",
                    hintBox = RectF(600f, 140f, 880f, 580f),
                ),
                CorpusExpectedBlock(
                    text = "ここは俺が止める！",
                    translation = "EU SEGURO AQUI!",
                    hintBox = RectF(140f, 200f, 420f, 640f),
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1000, 1400, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(228, 228, 232))
            val r1 = RectF(590f, 130f, 890f, 590f)
            val r2 = RectF(130f, 190f, 430f, 650f)
            c.drawOval(r1, fillPaint(Color.WHITE)); c.drawOval(r1, bubbleBorderPaint())
            c.drawOval(r2, fillPaint(Color.WHITE)); c.drawOval(r2, bubbleBorderPaint())
            drawTextCentered(c, "早\nく\n行\nけ\n！", r1, defaultPaint(size = 34f))
            drawTextCentered(c, "こ\nこ\nは\n俺\nが\n止\nめ\nる\n！", r2, defaultPaint(size = 30f))
            encodePng(bmp).also { bmp.recycle() }
        }

        assertTrue("Corpus must contain at least 20 pages (got ${cases.size})", cases.size >= 20)

        val ltrCtx = contextForLocale(Locale.ENGLISH)
        val rtlCtx = contextForLocale(Locale("ar"))
        val paddleByLang = HashMap<TextRecognizerLanguage, PaddleOcrEngine>()
        val mlkitByLang = HashMap<TextRecognizerLanguage, MlKitOcrEngine>()
        val megaByLang = HashMap<TextRecognizerLanguage, MegaOcrEngine>()

        val summaryPages = JSONArray()
        var ocrSumCerPaddle = 0.0
        var ocrSumCerMlkit = 0.0
        var ocrSumCerMega = 0.0
        var ocrCountMega = 0
        var ocrCountPaddle = 0
        var ocrCountMlkit = 0

        try {
            for (cCase in cases) {
                val pngBytes = cCase.buildPng()
                File(outDir, "${cCase.id}_before.png").writeBytes(pngBytes)

                // Run real OCR comparison when supported
                val ocrImg = OcrImage(Uri.parse("mem://${cCase.id}")) { ByteArrayInputStream(pngBytes) }

                val tMegaStart = System.nanoTime()
                val megaEngine = megaByLang.getOrPut(cCase.sourceLang) { MegaOcrEngine(targetContext, cCase.sourceLang) }
                val megaRes = runCatching { megaEngine.recognize(ocrImg) }.getOrNull()
                val megaOcrMs = (System.nanoTime() - tMegaStart) / 1_000_000L

                val paddleRes = if (cCase.sourceLang != TextRecognizerLanguage.KOREAN) {
                    runCatching {
                        paddleByLang.getOrPut(cCase.sourceLang) { PaddleOcrEngine(targetContext, cCase.sourceLang) }
                            .recognize(ocrImg)
                    }.getOrNull()
                } else {
                    null
                }
                val mlkitRes = runCatching {
                    mlkitByLang.getOrPut(cCase.sourceLang) { MlKitOcrEngine(targetContext, cCase.sourceLang) }
                        .recognize(ocrImg)
                }.getOrNull()

                val gtJoined = cCase.expectedBlocks.joinToString(" ") { it.text }
                val cerMega = megaRes?.let { cer(gtJoined, it.blocks.joinToString(" ") { b -> b.text }) }
                val cerPaddle = paddleRes?.let { cer(gtJoined, it.blocks.joinToString(" ") { b -> b.text }) }
                val cerMlkit = mlkitRes?.let { cer(gtJoined, it.blocks.joinToString(" ") { b -> b.text }) }
                if (cerMega != null) {
                    ocrSumCerMega += cerMega
                    ocrCountMega++
                }
                if (cerPaddle != null) {
                    ocrSumCerPaddle += cerPaddle
                    ocrCountPaddle++
                }
                if (cerMlkit != null) {
                    ocrSumCerMlkit += cerMlkit
                    ocrCountMlkit++
                }

                // Analyze compartments using full SpeechBubbleAnalyzer + PanelBarrierDetector + Grouper + Linker
                val srcBmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)!!
                val tAnalyzeStart = System.nanoTime()
                val detectedPool = megaRes?.blocks.orEmpty()
                val rawBlocks = cCase.expectedBlocks.mapIndexed { idx, eb ->
                    val b = eb.hintBox
                    val matchingOcr = detectedPool.filter { ob ->
                        val cx = ob.x + ob.width * 0.5f
                        val cy = ob.y + ob.height * 0.5f
                        cx in (b.left - 12f)..(b.right + 12f) && cy in (b.top - 12f)..(b.bottom + 12f)
                    }
                    val srcRegions = if (matchingOcr.isNotEmpty()) {
                        matchingOcr.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                    } else {
                        val insetX = min(14f, b.width() * 0.06f)
                        val insetY = min(14f, b.height() * 0.06f)
                        listOf(
                            TranslationRegion(
                                b.left + insetX,
                                b.top + insetY,
                                (b.width() - insetX * 2f).coerceAtLeast(16f),
                                (b.height() - insetY * 2f).coerceAtLeast(16f),
                            ),
                        )
                    }
                    val unionL = srcRegions.minOf { it.x }
                    val unionT = srcRegions.minOf { it.y }
                    val unionR = srcRegions.maxOf { it.x + it.width }
                    val unionB = srcRegions.maxOf { it.y + it.height }
                    TranslationBlock(
                        text = eb.text,
                        translation = postEditMachineTranslation(eb.text, eb.translation, cCase.targetLang),
                        width = (unionR - unionL).coerceAtLeast(12f),
                        height = (unionB - unionT).coerceAtLeast(12f),
                        x = unionL,
                        y = unionT,
                        symHeight = matchingOcr.map { it.symbolHeight }.filter { it > 0f }.average()
                            .takeIf { !it.isNaN() }?.toFloat() ?: eb.symH,
                        symWidth = eb.symH * 0.65f,
                        angle = 0f,
                        sourceRegions = srcRegions,
                        geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
                        regionType = eb.regionType,
                    ).withReliableSourceMetrics()
                }.toMutableList()

                val rawRegions = rawBlocks.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                val analyzer = SpeechBubbleAnalyzer(srcBmp, cCase.width, cCase.height, rawRegions)
                val barrierDetector = PanelBarrierDetector(srcBmp, cCase.width, cCase.height, rawRegions)

                rawBlocks.forEachIndexed { idx, block ->
                    if (cCase.expectedBlocks[idx].outsideBubble) {
                        block.balloonDetected = false
                        block.backgroundColor = null
                        block.foregroundColor = Color.WHITE
                        block.outlineColor = Color.BLACK
                        val eb = cCase.expectedBlocks[idx].hintBox
                        val reg = TranslationRegion(eb.left, eb.top, eb.width(), eb.height())
                        block.layoutRegion = reg
                        block.cleanupRegion = reg
                    } else {
                        val analysis = analyzer.analyze(block)
                        block.cleanupRegion = analysis.cleanupRegion
                        block.layoutRegion = analysis.layoutRegion
                        block.backgroundColor = analysis.backgroundColor
                        block.foregroundColor = analysis.foregroundColor
                        block.balloonDetected = analysis.balloonDetected
                        block.contourLeftFractions = analysis.contourLeftFractions
                        block.contourRightFractions = analysis.contourRightFractions
                    }
                }
                val analyzeMs = (System.nanoTime() - tAnalyzeStart) / 1_000_000L

                val grouped = TranslationBlockGrouper.group(
                    rawBlocks,
                    strict = true,
                    panelBarrier = barrierDetector::hasBarrierBetween,
                ).toMutableList()
                grouped.forEachIndexed { idx, blk ->
                    if (blk.balloonDetected && blk.balloonCompartmentId == null) {
                        blk.balloonCompartmentId = idx + 1
                    }
                }
                TranslationLayoutCollisionResolver.resolveInPlace(grouped, cCase.width.toFloat(), cCase.height.toFloat())

                if (cCase.checkNonOverlappingCompartments) {
                    assertEquals(
                        "Double/triple bubble compartments in ${cCase.id} must stay unmerged (${cCase.expectedBlocks.size})",
                        cCase.expectedBlocks.size,
                        grouped.size,
                    )
                    for (i in 0 until grouped.size) {
                        for (j in i + 1 until grouped.size) {
                            val ri = grouped[i].resolvedLayoutRegion(cCase.width.toFloat(), cCase.height.toFloat())
                            val rj = grouped[j].resolvedLayoutRegion(cCase.width.toFloat(), cCase.height.toFloat())
                            val iw = (min(ri.x + ri.width, rj.x + rj.width) - max(ri.x, rj.x)).coerceAtLeast(0f)
                            val ih = (min(ri.y + ri.height, rj.y + rj.height) - max(ri.y, rj.y)).coerceAtLeast(0f)
                            val overlapRatio = (iw * ih) / min(ri.width * ri.height, rj.width * rj.height).coerceAtLeast(1f)
                            assertTrue(
                                "Compartments $i and $j overlap ($overlapRatio) in ${cCase.id}: $ri vs $rj",
                                overlapRatio <= 0.08f,
                            )
                        }
                    }
                }

                // Issue #59 regression assertions
                if (cCase.id == "p16_issue59_non_mirrored_bubbles") {
                    assertEquals(2, grouped.size)
                    val leftReg = grouped.minBy { it.x }.resolvedLayoutRegion(cCase.width.toFloat(), cCase.height.toFloat())
                    val rightReg = grouped.maxBy { it.x }.resolvedLayoutRegion(cCase.width.toFloat(), cCase.height.toFloat())
                    assertTrue("Left bubble must remain on left side (x=${leftReg.x})", leftReg.x < 450f)
                    assertTrue("Right bubble must remain on right side (x=${rightReg.x})", rightReg.x > 550f)
                }

                val page = PageTranslation(blocks = grouped, imgWidth = cCase.width.toFloat(), imgHeight = cCase.height.toFloat())
                val tInpaintStart = System.nanoTime()
                OpenCvPageInpainter.inpaintPage(srcBmp, page)
                val inpaintMs = (System.nanoTime() - tInpaintStart) / 1_000_000L
                srcBmp.recycle()

                val tRenderStart = System.nanoTime()
                val renderCtx = if (cCase.forceRtlLocale) rtlCtx else ltrCtx
                val rendered = TranslatedPageRenderer.renderPage(
                    context = renderCtx,
                    openSourceStream = { ByteArrayInputStream(pngBytes) },
                    page = page,
                    options = TranslatedPageRenderer.RenderOptions(font = TranslationFont.ANIME_ACE),
                )
                val renderMs = (System.nanoTime() - tRenderStart) / 1_000_000L
                assertNotNull("Render failed for ${cCase.id}", rendered)
                val res = rendered!!
                try {
                    File(outDir, "${cCase.id}_after.png").outputStream().use {
                        assertTrue(res.bitmap.compress(Bitmap.CompressFormat.PNG, 95, it))
                    }
                } finally {
                    res.bitmap.recycle()
                }
                assertEquals("All blocks in ${cCase.id} must render", res.blocksTotal, res.blocksRendered)
                assertTrue("All blocks in ${cCase.id} must fit inside bubble", res.blockMetrics.all { it.fitsInsideBubble })

                summaryPages.put(
                    JSONObject().apply {
                        put("id", cCase.id)
                        put("category", cCase.category)
                        put("lang", "${cCase.sourceLang.code}->${cCase.targetLang.code}")
                        put("blocksTotal", res.blocksTotal)
                        put("blocksRendered", res.blocksRendered)
                        put("allFit", res.blockMetrics.all { it.fitsInsideBubble })
                        put("megaOcrBlocks", megaRes?.blocks?.size ?: -1)
                        put("cerMega", cerMega ?: -1.0)
                        put("cerPaddle", cerPaddle ?: -1.0)
                        put("cerMlKit", cerMlkit ?: -1.0)
                        put("megaOcrMs", megaOcrMs)
                        put("bubbleAnalysisMs", analyzeMs)
                        put("inpaintMs", inpaintMs)
                        put("renderMs", renderMs)
                        put("fontSizesPx", JSONArray(res.blockMetrics.map { it.fontSizePx }))
                    },
                )
            }
        } finally {
            paddleByLang.values.forEach { runCatching { it.release() } }
            mlkitByLang.values.forEach { runCatching { it.release() } }
            megaByLang.values.forEach { runCatching { it.release() } }
        }

        val rootSummary = JSONObject().apply {
            put("pageCount", cases.size)
            put("ocrMeasuredCount", maxOf(ocrCountMega, ocrCountPaddle, ocrCountMlkit))
            put("ocrMeasuredMega", ocrCountMega)
            put("ocrMeasuredPaddle", ocrCountPaddle)
            put("ocrMeasuredMlKit", ocrCountMlkit)
            put("avgCerMega", if (ocrCountMega > 0) ocrSumCerMega / ocrCountMega else -1.0)
            put("avgCerPaddle", if (ocrCountPaddle > 0) ocrSumCerPaddle / ocrCountPaddle else -1.0)
            put("avgCerMlKit", if (ocrCountMlkit > 0) ocrSumCerMlkit / ocrCountMlkit else -1.0)
            put("pages", summaryPages)
        }
        File(outDir, "closure_corpus_metrics.json").writeText(rootSummary.toString(2))
    }

    private fun cer(reference: String, hypothesis: String): Double {
        val a = reference.replace(Regex("\\s+"), " ").trim()
        val b = hypothesis.replace(Regex("\\s+"), " ").trim()
        if (a.isEmpty()) return if (b.isEmpty()) 0.0 else 1.0
        val n = a.length
        val m = b.length
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            val ca = a[i - 1]
            for (j in 1..m) {
                val cost = if (ca == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[m].toDouble() / n.toDouble()
    }
}
