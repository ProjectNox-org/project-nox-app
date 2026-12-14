package eu.kanade.translation.presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.LocaleList
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paddle.ocr.util.OpenCVUtils
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFragmentPlanner
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.OpenCvPageInpainter
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.recognizer.MegaOcrEngine
import eu.kanade.translation.recognizer.MlKitOcrEngine
import eu.kanade.translation.recognizer.OcrEngine
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.PaddleOcrEngine
import eu.kanade.translation.recognizer.PanelBarrierDetector
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.GoogleTranslator
import eu.kanade.translation.translator.MLKitTranslator
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.translation.TranslationPreferences
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@RunWith(AndroidJUnit4::class)
class UltraMegaAdversarialCorpusAndroidTest {

    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun normalizeMetricText(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[\\s\\u3000]+"), " ")
            .replace(Regex("[“”\"'`’]"), "")
            .trim()
    }

    private fun levenshtein(a: List<String>, b: List<String>): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var curr = IntArray(b.size + 1)
        for (i in 1..a.size) {
            curr[0] = i
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.size]
    }

    private fun computeCer(ref: String, hyp: String): Double {
        val r = normalizeMetricText(ref).replace(" ", "")
        val h = normalizeMetricText(hyp).replace(" ", "")
        if (r.isEmpty()) return if (h.isEmpty()) 0.0 else 1.0
        return levenshtein(r.map { it.toString() }, h.map { it.toString() }).toDouble() / r.length.toDouble()
    }

    private fun computeWer(ref: String, hyp: String): Double {
        val rw = normalizeMetricText(ref).split(' ').filter { it.isNotBlank() }
        val hw = normalizeMetricText(hyp).split(' ').filter { it.isNotBlank() }
        if (rw.isEmpty()) return if (hw.isEmpty()) 0.0 else 1.0
        return levenshtein(rw, hw).toDouble() / rw.size.toDouble()
    }

    private suspend fun runEngineCerWer(engine: OcrEngine, file: File, expectedText: String): Triple<Double, Double, Long> {
        val t0 = System.currentTimeMillis()
        val page = engine.recognize(OcrImage(Uri.fromFile(file)) { FileInputStream(file) })
        val dt = System.currentTimeMillis() - t0
        val recognized = page.blocks.sortedWith(compareBy({ it.y }, { it.x })).joinToString(" ") { it.text.trim() }
        return Triple(computeCer(expectedText, recognized), computeWer(expectedText, recognized), dt)
    }

    private fun saveBmp(bmp: Bitmap, f: File) {
        f.parentFile?.mkdirs()
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
    }

    private fun countInk(bmp: Bitmap, rect: RectF): Int {
        var count = 0
        val x0 = rect.left.toInt().coerceIn(0, bmp.width - 1)
        val x1 = rect.right.toInt().coerceIn(0, bmp.width - 1)
        val y0 = rect.top.toInt().coerceIn(0, bmp.height - 1)
        val y1 = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val px = bmp.getPixel(x, y)
                if (Color.red(px) < 110 && Color.green(px) < 110 && Color.blue(px) < 110) count++
            }
        }
        return count
    }

    private fun renderAndVerifyCase(
        name: String,
        pngBytes: ByteArray,
        expectedCompartments: List<RectF>,
        translationsByOrder: List<String>,
        outDir: File,
        isRtlTarget: Boolean = false,
    ): JSONObject {
        val srcBmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)!!
        val analyzer = SpeechBubbleAnalyzer(srcBmp, srcBmp.width, srcBmp.height)
        val barrier = PanelBarrierDetector(srcBmp, srcBmp.width, srcBmp.height)

        val rawBlocks = expectedCompartments.mapIndexed { idx, rect ->
            val trans = translationsByOrder[idx]
            val blk = TranslationBlock(
                text = "SRC_$idx",
                translation = trans,
                width = rect.width() * 0.72f,
                height = rect.height() * 0.42f,
                x = rect.centerX() - rect.width() * 0.36f,
                y = rect.centerY() - rect.height() * 0.21f,
                symHeight = 20f,
                symWidth = 12f,
                angle = 0f,
                geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
            ).withReliableSourceMetrics()
            val an = analyzer.analyze(blk)
            blk.apply {
                cleanupRegion = an.cleanupRegion
                layoutRegion = an.layoutRegion
                backgroundColor = an.backgroundColor
                foregroundColor = an.foregroundColor
                balloonDetected = an.balloonDetected
                contourLeftFractions = an.contourLeftFractions
                contourRightFractions = an.contourRightFractions
            }
        }
        val grouped = TranslationBlockGrouper.group(rawBlocks, strict = true, panelBarrier = barrier::hasBarrierBetween).toMutableList()
        TranslationLayoutCollisionResolver.resolveInPlace(grouped, srcBmp.width.toFloat(), srcBmp.height.toFloat())
        val page = PageTranslation(blocks = grouped, imgWidth = srcBmp.width.toFloat(), imgHeight = srcBmp.height.toFloat())
        OpenCvPageInpainter.inpaintPage(srcBmp, page)
        srcBmp.recycle()

        val ctx = if (isRtlTarget) {
            val cfg = Configuration(targetContext.resources.configuration).apply {
                setLocales(LocaleList(Locale("ar")))
            }
            targetContext.createConfigurationContext(cfg)
        } else {
            targetContext
        }

        val rendered = TranslatedPageRenderer.renderPage(
            context = ctx,
            openSourceStream = { ByteArrayInputStream(pngBytes) },
            page = page,
            options = TranslatedPageRenderer.RenderOptions(
                font = TranslationFont.ANIME_ACE,
                contourFitting = true,
            ),
        )
        assertNotNull("Render failed for $name", rendered)
        saveBmp(rendered!!.bitmap, File(outDir, "${name}.png"))

        val inkCounts = expectedCompartments.map { r ->
            val safe = RectF(r.left + 12f, r.top + 12f, r.right - 12f, r.bottom - 12f)
            countInk(rendered.bitmap, safe)
        }
        inkCounts.forEachIndexed { idx, ink ->
            assertTrue("Compartment #$idx empty or misplaced in $name (ink=$ink)", ink > 60)
        }
        assertTrue("Not all blocks fit inside bubble in $name", rendered.blockMetrics.all { it.fitsInsideBubble })
        if (isRtlTarget) {
            assertTrue("Expected RTL metrics on Arabic render $name", rendered.blockMetrics.all { it.isRtl })
        }
        rendered.bitmap.recycle()
        return JSONObject()
            .put("case", name)
            .put("blocks", grouped.size)
            .put("inkPerCompartment", JSONArray(inkCounts))
            .put("allFit", rendered.blockMetrics.all { it.fitsInsideBubble })
    }

    @Test
    fun runFullAdversarialOcrConnectedBubblesMangaAndNovelCorpus() = runBlocking {
        assertTrue(OpenCVUtils.init(targetContext))
        val extRoot = targetContext.getExternalFilesDir(null)!!
        val outDir = File(extRoot, "ultra_mega_renders").apply {
            deleteRecursively()
            mkdirs()
        }
        val advFixturesDir = File(extRoot, "ultra_mega_adversarial_inputs").apply {
            deleteRecursively()
            mkdirs()
        }
        val store = AndroidPreferenceStore(targetContext)
        val prefs = TranslationPreferences(store)

        val origEngine = prefs.novelTranslationEngine().get()
        val origConsent = prefs.onlineTranslationConsentGranted().get()
        val origFrom = prefs.translateFromLanguage().get()
        val origTo = prefs.translateToLanguage().get()
        val origMangaEngine = prefs.translationEngine().get()

        try {
            prefs.onlineTranslationConsentGranted().set(true)

            // ------------------------------------------------------------------
            // 1) Adversarial OCR fixtures with exact ground truth (hard cases)
            // ------------------------------------------------------------------
            data class AdvOcrSpec(
                val id: String,
                val text: String,
                val file: File,
            )

            fun makeBmp(w: Int = 900, h: Int = 600, draw: (Canvas) -> Unit): File {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                draw(c)
                val out = File(advFixturesDir, "${System.nanoTime()}.png")
                saveBmp(bmp, out)
                bmp.recycle()
                return out
            }

            val advSpecs = listOf(
                AdvOcrSpec(
                    id = "adv_tiny_10px",
                    text = "CHECK THE NORTHERN GATE!",
                    file = makeBmp { c ->
                        c.drawColor(Color.WHITE)
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.BLACK; textSize = 10.0f; typeface = Typeface.MONOSPACE
                        }
                        c.drawText("CHECK THE NORTHERN GATE!", 90f, 220f, p)
                    },
                ),
                AdvOcrSpec(
                    id = "adv_dark_inverted_halftone",
                    text = "NEVER SURRENDER TONIGHT!",
                    file = makeBmp { c ->
                        c.drawColor(Color.rgb(18, 20, 26))
                        val r = RectF(90f, 120f, 810f, 380f)
                        c.drawOval(r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(34, 36, 42); style = Paint.Style.FILL })
                        val dotP = Paint().apply { color = Color.rgb(55, 58, 66); strokeWidth = 2f }
                        for (gx in 130..770 step 22) {
                            for (gy in 160..340 step 22) c.drawPoint(gx.toFloat(), gy.toFloat(), dotP)
                        }
                        c.drawOval(r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f })
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.rgb(210, 214, 222); textSize = 30f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
                        }
                        c.drawText("NEVER SURRENDER TONIGHT!", r.centerX(), r.centerY() + 12f, p)
                    },
                ),
                AdvOcrSpec(
                    id = "adv_low_contrast_gradient",
                    text = "DANGER AHEAD BE CAREFUL",
                    file = makeBmp { c ->
                        val bgPaint = Paint().apply {
                            shader = LinearGradient(0f, 0f, 900f, 600f, Color.rgb(138, 142, 148), Color.rgb(172, 176, 182), Shader.TileMode.CLAMP)
                        }
                        c.drawRect(0f, 0f, 900f, 600f, bgPaint)
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.rgb(112, 115, 120); textSize = 30f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
                        }
                        c.drawText("DANGER AHEAD BE CAREFUL", 450f, 290f, p)
                    },
                ),
                AdvOcrSpec(
                    id = "adv_skewed_26deg",
                    text = "STRIKE THE CORE NOW!",
                    file = makeBmp { c ->
                        c.drawColor(Color.rgb(242, 242, 244))
                        c.save()
                        c.rotate(-26f, 450f, 300f)
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.BLACK; textSize = 32f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
                        }
                        c.drawText("STRIKE THE CORE NOW!", 450f, 300f, p)
                        c.restore()
                    },
                ),
            )

            val megaEn = MegaOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH, prefs)
            val paddleEn = PaddleOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH)
            val mlkitEn = MlKitOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH)

            val ocrMetricsArr = JSONArray()
            var sumMegaCer = 0.0
            var sumPadCer = 0.0
            var sumMlCer = 0.0
            for (spec in advSpecs) {
                val (mCer, mWer, mMs) = runEngineCerWer(megaEn, spec.file, spec.text)
                val (pCer, pWer, pMs) = runEngineCerWer(paddleEn, spec.file, spec.text)
                val (kCer, kWer, kMs) = runEngineCerWer(mlkitEn, spec.file, spec.text)
                sumMegaCer += mCer
                sumPadCer += pCer
                sumMlCer += kCer
                ocrMetricsArr.put(
                    JSONObject()
                        .put("id", spec.id)
                        .put("megaCer", mCer).put("megaWer", mWer).put("megaMs", mMs)
                        .put("paddleCer", pCer).put("paddleWer", pWer).put("paddleMs", pMs)
                        .put("mlkitCer", kCer).put("mlkitWer", kWer).put("mlkitMs", kMs),
                )
            }

            // Authentic real comics corpus v2 evaluation across all 7 languages (3 pages per lang = 21 pages)
            val authV2Dir = listOf(
                File(targetContext.filesDir, "authentic-comics-v2"),
                File(extRoot, "authentic-comics-v2"),
            ).firstOrNull { File(it, "manifest.json").exists() } ?: File(targetContext.filesDir, "authentic-comics-v2")
            val authManifestFile = File(authV2Dir, "manifest.json")
            assertTrue("authentic-comics-v2 manifest missing at ${authManifestFile.absolutePath}", authManifestFile.exists())
            val authArr = JSONArray()
            val authJson = JSONObject(authManifestFile.readText())
            val pagesArr = authJson.getJSONArray("pages")
            val pickedPerLang = HashMap<String, Int>()
            val langMap = mapOf(
                "en" to TextRecognizerLanguage.ENGLISH,
                "fr" to TextRecognizerLanguage.ENGLISH,
                "pt-BR" to TextRecognizerLanguage.ENGLISH,
                "ja" to TextRecognizerLanguage.JAPANESE,
                "ko" to TextRecognizerLanguage.KOREAN,
                "zh-Hans" to TextRecognizerLanguage.CHINESE,
                "zh-Hant" to TextRecognizerLanguage.CHINESE,
            )
            val megaEngines = langMap.values.distinct().associateWith { MegaOcrEngine(targetContext, it, prefs) }
            val paddleEngines = langMap.values.distinct().associateWith { PaddleOcrEngine(targetContext, it) }
            val mlkitEngines = langMap.values.distinct().associateWith { MlKitOcrEngine(targetContext, it) }
            var authMegaCerSum = 0.0
            var authPaddleCerSum = 0.0
            var authMlkitCerSum = 0.0
            for (i in 0 until pagesArr.length()) {
                val pObj = pagesArr.getJSONObject(i)
                val lang = pObj.getString("language")
                val cnt = pickedPerLang[lang] ?: 0
                if (cnt >= 3) continue
                val f = File(authV2Dir, pObj.getString("file"))
                if (!f.exists()) continue
                val blks = pObj.optJSONArray("blocks") ?: continue
                val refText = buildString {
                    for (b in 0 until blks.length()) {
                        append(blks.getJSONObject(b).optString("text")).append(' ')
                    }
                }.trim()
                if (refText.isBlank()) continue
                pickedPerLang[lang] = cnt + 1
                val recLang = langMap[lang] ?: TextRecognizerLanguage.ENGLISH
                val (mCer, mWer, mMs) = runEngineCerWer(megaEngines[recLang]!!, f, refText)
                val (pCer, pWer, pMs) = runEngineCerWer(paddleEngines[recLang]!!, f, refText)
                val (kCer, kWer, kMs) = runEngineCerWer(mlkitEngines[recLang]!!, f, refText)
                authMegaCerSum += mCer
                authPaddleCerSum += pCer
                authMlkitCerSum += kCer
                authArr.put(
                    JSONObject()
                        .put("file", pObj.getString("file"))
                        .put("language", lang)
                        .put("megaCer", mCer).put("megaWer", mWer).put("megaMs", mMs)
                        .put("paddleCer", pCer).put("paddleWer", pWer).put("paddleMs", pMs)
                        .put("mlkitCer", kCer).put("mlkitWer", kWer).put("mlkitMs", kMs),
                )
            }
            assertTrue("Expected >= 21 authentic v2 pages evaluated across 7 languages, got ${authArr.length()}", authArr.length() >= 21)

            // ------------------------------------------------------------------
            // 2) Connected / Triple / Curved / Unequal / EN->AR RTL bubbles
            // ------------------------------------------------------------------
            fun buildPagePng(w: Int, h: Int, drawFn: (Canvas) -> Unit): ByteArray {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.rgb(218, 222, 230))
                drawFn(c)
                return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 95, it); bmp.recycle() }.toByteArray()
            }

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 5f }
            val sampleTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 26f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
            }

            val renderMetrics = JSONArray()

            // A) 2 vertical connected pinch bubbles
            val twoVertPng = buildPagePng(900, 1100) { c ->
                val r1 = RectF(210f, 110f, 690f, 480f)
                val r2 = RectF(210f, 445f, 690f, 820f)
                c.drawOval(r1, fillPaint); c.drawOval(r2, fillPaint)
                c.drawOval(r1, strokePaint); c.drawOval(r2, strokePaint)
                c.drawText("FIRST TOP LINE", r1.centerX(), r1.centerY(), sampleTextPaint)
                c.drawText("SECOND BOTTOM LINE", r2.centerX(), r2.centerY(), sampleTextPaint)
            }
            renderMetrics.put(
                renderAndVerifyCase(
                    name = "connected_2_vertical",
                    pngBytes = twoVertPng,
                    expectedCompartments = listOf(RectF(230f, 130f, 670f, 440f), RectF(230f, 475f, 670f, 800f)),
                    translationsByOrder = listOf("Primeira fala no topo!", "Segunda fala embaixo!"),
                    outDir = outDir,
                ),
            )

            // B) 2 horizontal connected pinch bubbles
            val twoHorizPng = buildPagePng(1100, 700) { c ->
                val r1 = RectF(90f, 160f, 550f, 520f)
                val r2 = RectF(520f, 160f, 1000f, 520f)
                c.drawOval(r1, fillPaint); c.drawOval(r2, fillPaint)
                c.drawOval(r1, strokePaint); c.drawOval(r2, strokePaint)
                c.drawText("LEFT SPEECH", r1.centerX(), r1.centerY(), sampleTextPaint)
                c.drawText("RIGHT SPEECH", r2.centerX(), r2.centerY(), sampleTextPaint)
            }
            renderMetrics.put(
                renderAndVerifyCase(
                    name = "connected_2_horizontal",
                    pngBytes = twoHorizPng,
                    expectedCompartments = listOf(RectF(110f, 180f, 520f, 500f), RectF(550f, 180f, 980f, 500f)),
                    translationsByOrder = listOf("Balão da esquerda separado!", "Balão da direita separado!"),
                    outDir = outDir,
                ),
            )

            // C) 3 connected bubbles chain
            val threeChainPng = buildPagePng(900, 1400) { c ->
                val r1 = RectF(200f, 90f, 700f, 440f)
                val r2 = RectF(220f, 410f, 680f, 770f)
                val r3 = RectF(200f, 740f, 700f, 1120f)
                c.drawOval(r1, fillPaint); c.drawOval(r2, fillPaint); c.drawOval(r3, fillPaint)
                c.drawOval(r1, strokePaint); c.drawOval(r2, strokePaint); c.drawOval(r3, strokePaint)
                c.drawText("ONE", r1.centerX(), r1.centerY(), sampleTextPaint)
                c.drawText("TWO", r2.centerX(), r2.centerY(), sampleTextPaint)
                c.drawText("THREE", r3.centerX(), r3.centerY(), sampleTextPaint)
            }
            renderMetrics.put(
                renderAndVerifyCase(
                    name = "connected_3_chain",
                    pngBytes = threeChainPng,
                    expectedCompartments = listOf(
                        RectF(220f, 110f, 680f, 410f),
                        RectF(240f, 440f, 660f, 740f),
                        RectF(220f, 770f, 680f, 1100f),
                    ),
                    translationsByOrder = listOf("Fala um acima", "Fala dois no meio", "Fala três abaixo"),
                    outDir = outDir,
                ),
            )

            // D) Curved divider + unequal large/small connected
            val curvedUnequalPng = buildPagePng(1000, 1000) { c ->
                val bigR = RectF(100f, 120f, 720f, 580f)
                val smallR = RectF(580f, 460f, 900f, 760f)
                c.drawOval(bigR, fillPaint); c.drawOval(smallR, fillPaint)
                val curve = Path().apply {
                    moveTo(570f, 455f)
                    quadTo(660f, 515f, 725f, 580f)
                }
                c.drawOval(bigR, strokePaint); c.drawOval(smallR, strokePaint)
                c.drawPath(curve, strokePaint)
                c.drawText("BIG CHAMBER SPEAK", bigR.centerX(), bigR.centerY(), sampleTextPaint)
                c.drawText("TINY", smallR.centerX(), smallR.centerY(), sampleTextPaint)
            }
            renderMetrics.put(
                renderAndVerifyCase(
                    name = "connected_curved_unequal",
                    pngBytes = curvedUnequalPng,
                    expectedCompartments = listOf(RectF(120f, 140f, 660f, 520f), RectF(610f, 500f, 880f, 740f)),
                    translationsByOrder = listOf("Discurso completo no balão maior sem invadir o menor!", "Curto!"),
                    outDir = outDir,
                ),
            )

            // E) EN->AR RTL connected bubbles (#59)
            val rtlConnectedPng = buildPagePng(1080, 1080) { c ->
                val r1 = RectF(160f, 140f, 920f, 480f)
                val r2 = RectF(200f, 460f, 880f, 820f)
                c.drawOval(r1, fillPaint); c.drawOval(r2, fillPaint)
                c.drawOval(r1, strokePaint); c.drawOval(r2, strokePaint)
                c.drawText("WE MUST LEAVE NOW!", r1.centerX(), r1.centerY(), sampleTextPaint)
                c.drawText("FLOOR 7 IS DANGEROUS!", r2.centerX(), r2.centerY(), sampleTextPaint)
            }
            renderMetrics.put(
                renderAndVerifyCase(
                    name = "issue59_connected_rtl_ar",
                    pngBytes = rtlConnectedPng,
                    expectedCompartments = listOf(RectF(180f, 160f, 900f, 455f), RectF(220f, 485f, 860f, 800f)),
                    translationsByOrder = listOf(
                        "يجب أن نغادر هذا المكان فوراً!",
                        "الطابق 7 خطير جداً لا تتأخر!",
                    ),
                    outDir = outDir,
                    isRtlTarget = true,
                ),
            )

            // ------------------------------------------------------------------
            // 3) Manga Semantic Translator comparison (Mega vs Google vs MLKit)
            // ------------------------------------------------------------------
            val dialogueLines = listOf(
                "Lady Seraphina, don't open the northern gate!",
                "Master Arisaka-san warned you never to trust that [Shadow Fang] seal.",
                "Break a leg out there, or we're all dead!",
            )
            suspend fun evalComicTrans(translator: eu.kanade.translation.translator.TextTranslator): JSONObject {
                val pagesMap = linkedMapOf(
                    "p1.png" to PageTranslation(
                        blocks = dialogueLines.mapIndexed { idx, s ->
                            TranslationBlock(text = s, translation = "", width = 300f, height = 80f, x = 50f, y = 50f + idx * 120f, symHeight = 20f, symWidth = 12f, angle = 0f)
                        }.toMutableList(),
                        imgWidth = 800f,
                        imgHeight = 1200f,
                    ),
                )
                val t0 = System.currentTimeMillis()
                runCatching {
                    translator.translate(
                        pages = pagesMap,
                        context = ComicTranslationContext(
                            mangaTitle = "Chronicles of Arisaka",
                            chapterName = "Ch. 12",
                            sourceLanguage = "en",
                            targetLanguage = "pt",
                        ),
                    )
                }
                val dt = System.currentTimeMillis() - t0
                val outs = pagesMap["p1.png"]!!.blocks.map { it.translation.ifBlank { it.text } }
                val keepsSeraphina = outs[0].contains("Seraphina", ignoreCase = true)
                val keepsNegation = outs[0].contains("não", ignoreCase = true) && outs[1].contains("nunca", ignoreCase = true)
                val keepsTag = outs[1].contains("Arisaka", ignoreCase = true)
                return JSONObject()
                    .put("outputs", JSONArray(outs))
                    .put("keepsSeraphina", keepsSeraphina)
                    .put("keepsNegation", keepsNegation)
                    .put("keepsArisaka", keepsTag)
                    .put("ms", dt)
            }

            val isolatedCacheDir = File(extRoot, "ultra_mega_isolated_cache").apply { deleteRecursively(); mkdirs() }
            val isolatedPrefStore = object : tachiyomi.core.common.preference.PreferenceStore by AndroidPreferenceStore(
                targetContext,
            ) {
                private val map = java.util.concurrent.ConcurrentHashMap<String, Any?>()
                @Suppress("UNCHECKED_CAST")
                override fun getString(key: String, defaultValue: String): tachiyomi.core.common.preference.Preference<String> {
                    return object : tachiyomi.core.common.preference.Preference<String> {
                        private val flow = kotlinx.coroutines.flow.MutableStateFlow(defaultValue)
                        override fun key() = key
                        override fun get() = (map[key] as? String) ?: defaultValue
                        override fun set(value: String) { map[key] = value; flow.value = value }
                        override fun isSet() = map.containsKey(key)
                        override fun delete() { map.remove(key); flow.value = defaultValue }
                        override fun defaultValue() = defaultValue
                        override fun changes() = flow
                        override fun stateIn(scope: kotlinx.coroutines.CoroutineScope) =
                            kotlinx.coroutines.flow.MutableStateFlow(get())
                    }
                }
            }
            val megaTransRes = evalComicTrans(
                MegaTranslator(
                    fromLang = TextRecognizerLanguage.ENGLISH,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    strictOffline = false,
                    onlineConsentGranted = true,
                    cachePrefStoreProvider = { isolatedPrefStore },
                ),
            )
            val googleTransRes = evalComicTrans(GoogleTranslator(TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, useCache = false))
            val mlkitTransRes = evalComicTrans(MLKitTranslator(TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, strictOffline = false, useCache = false))

            // ------------------------------------------------------------------
            // 4) Ultra Mega Novel Translator (3-chapter HTML+EPUB + persistence)
            // ------------------------------------------------------------------
            val novelCh1 = """
                <h2>Chapter 1: The Northern Seal</h2>
                <p>“Lady Seraphina, please <em>do not</em> break the <strong>Northern Seal</strong> tonight,” whispered Master Arisaka-san.</p>
                <p>Wait—the ancient sword <em>[Blade of Ash]</em> was already glowing<sup id="fn1"><a href="#note1">[1]</a></sup> inside the obsidian shrine.</p>
                <img src="ch1_shrine.webp" alt="Shrine Illustration"/>
                <p>“If you stay here, you will never return to Ironspire.”</p>
            """.trimIndent()
            val novelCh2 = """
                <h2>Chapter 2: Echoes Under Fog</h2>
                <p>Lady Seraphina gripped <em>[Blade of Ash]</em> tightly while Master Arisaka-san stepped ahead through the mist.</p>
                <p>“Did we come all this way only to surrender now?”</p>
            """.trimIndent()
            val novelCh3 = """
                <h2>Chapter 3: Dawn Over Ironspire</h2>
                <p>By sunrise, Master Arisaka-san lowered his cloak beside the <strong>Northern Seal</strong> and smiled faintly at Lady Seraphina.</p>
            """.trimIndent()

            val legacyFragmentsCh1 = NovelTranslationFragmentPlanner.extractHtmlPlan(novelCh1).segments.size
            val contextualPlanCh1 = NovelTranslationFragmentPlanner.extractContextualHtmlPlan(novelCh1)
                ?: error("ContextualHtmlPlan returned null for Ch1 HTML")
            assertTrue("Contextual plan must merge inline tags into cohesive paragraphs", contextualPlanCh1.segments.size < legacyFragmentsCh1)

            prefs.novelTranslationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.translateFromLanguage().set("ENGLISH")
            prefs.translateToLanguage().set("PORTUGUESE")

            val chIds = listOf(880001L, 880002L, 880003L)
            chIds.forEach { NovelTranslator.clearCached(it) }
            val nStart = System.currentTimeMillis()
            val tCh1 = NovelTranslator.translate(chIds[0], novelCh1, sourceLang = "en", targetLang = "pt", seriesTitle = "Chronicles of Arisaka")
            val tCh2 = NovelTranslator.translate(chIds[1], novelCh2, sourceLang = "en", targetLang = "pt", seriesTitle = "Chronicles of Arisaka")
            val tCh3 = NovelTranslator.translate(chIds[2], novelCh3, sourceLang = "en", targetLang = "pt", seriesTitle = "Chronicles of Arisaka")
            val nDuration = System.currentTimeMillis() - nStart

            assertTrue("HTML <h2> preserved", tCh1.contains("<h2>") && tCh1.contains("</h2>"))
            assertTrue("HTML <em> & <strong> preserved", tCh1.contains("<em>") && tCh1.contains("<strong>"))
            assertTrue("HTML <img> & footnotes preserved", tCh1.contains("<img src=\"ch1_shrine.webp\"") && tCh1.contains("<sup id=\"fn1\">"))
            assertTrue("Negation preserved in Ch1", tCh1.contains("não", ignoreCase = true) && tCh1.contains("nunca", ignoreCase = true))
            assertTrue("Consistent Lady Seraphina across 3 chapters", tCh1.contains("Seraphina") && tCh2.contains("Seraphina") && tCh3.contains("Seraphina"))
            assertTrue("Consistent Arisaka across 3 chapters", tCh1.contains("Arisaka") && tCh2.contains("Arisaka") && tCh3.contains("Arisaka"))

            // Persistence proof across cacheDir wipe (chapters live in filesDir/novel_translations)
            val persistentNovelDir = File(targetContext.filesDir, "novel_translations")
            val legacyCacheNovelDir = File(targetContext.cacheDir, "novel_translations")
            legacyCacheNovelDir.deleteRecursively()
            val cachedCh1AfterWipe = NovelTranslator.getCached(chIds[0], targetLang = "pt", seriesTitle = "Chronicles of Arisaka", originalText = novelCh1)
            assertNotNull("Translated novel must survive cacheDir wipe in persistent filesDir", cachedCh1AfterWipe)
            assertTrue(persistentNovelDir.exists() && (persistentNovelDir.listFiles()?.isNotEmpty() == true))
            chIds.forEach { NovelTranslator.clearCached(it) }

            val finalReport = JSONObject()
                .put("adversarialOcrAvgCerMega", sumMegaCer / advSpecs.size)
                .put("adversarialOcrAvgCerPaddle", sumPadCer / advSpecs.size)
                .put("adversarialOcrAvgCerMlkit", sumMlCer / advSpecs.size)
                .put("adversarialOcrDetails", ocrMetricsArr)
                .put("authenticV2PagesCount", authArr.length())
                .put("authenticV2AvgCerMega", authMegaCerSum / authArr.length().coerceAtLeast(1))
                .put("authenticV2AvgCerPaddle", authPaddleCerSum / authArr.length().coerceAtLeast(1))
                .put("authenticV2AvgCerMlkit", authMlkitCerSum / authArr.length().coerceAtLeast(1))
                .put("authenticV2Details", authArr)
                .put("connectedBubbleRenders", renderMetrics)
                .put(
                    "mangaTranslatorComparison",
                    JSONObject()
                        .put("mega", megaTransRes)
                        .put("google", googleTransRes)
                        .put("mlkit", mlkitTransRes),
                )
                .put(
                    "novel3ChapterEval",
                    JSONObject()
                        .put("legacyHtmlFragmentsCh1", legacyFragmentsCh1)
                        .put("contextualHtmlFragmentsCh1", contextualPlanCh1.segments.size)
                        .put("durationMs", nDuration)
                        .put("survivedCacheWipe", true)
                        .put("sampleCh1", tCh1.take(400)),
                )

            File(extRoot, "ultra_mega_corpus_results.json").writeText(finalReport.toString(2))
        } finally {
            prefs.novelTranslationEngine().set(origEngine)
            prefs.translationEngine().set(origMangaEngine)
            prefs.onlineTranslationConsentGranted().set(origConsent)
            prefs.translateFromLanguage().set(origFrom)
            prefs.translateToLanguage().set(origTo)
        }
    }
}
