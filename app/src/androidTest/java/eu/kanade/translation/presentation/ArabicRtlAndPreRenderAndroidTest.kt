package eu.kanade.translation.presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import com.paddle.ocr.util.OpenCVUtils
import eu.kanade.translation.data.RenderedPageEntry
import eu.kanade.translation.data.RenderedPageState
import eu.kanade.translation.data.TranslatedChapterManifest
import eu.kanade.translation.data.TranslatedChapterStore
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.OpenCvPageInpainter
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ArabicRtlAndPreRenderAndroidTest {

    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun contextForLocale(locale: Locale): Context {
        val config = Configuration(targetContext.resources.configuration)
        config.setLocale(locale)
        return targetContext.createConfigurationContext(config)
    }

    private fun encodePngBytes(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        return out.toByteArray()
    }

    private fun countDarkPixelsInRect(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Pair<Int, Float> {
        val l = left.coerceIn(0, bitmap.width - 1)
        val t = top.coerceIn(0, bitmap.height - 1)
        val r = right.coerceIn(l + 1, bitmap.width)
        val b = bottom.coerceIn(t + 1, bitmap.height)
        var darkCount = 0
        var sumX = 0.0
        for (y in t until b) {
            for (x in l until r) {
                val c = bitmap.getPixel(x, y)
                val luma = (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
                if (luma < 140) {
                    darkCount++
                    sumX += x
                }
            }
        }
        val centroidX = if (darkCount > 0) (sumX / darkCount).toFloat() else -1f
        return darkCount to centroidX
    }

    @Test
    fun arabicRtlRendersInsideBubblesWithoutMirroringAcrossLtrAndRtlLocales() {
        val pageW = 1080
        val pageH = 1800
        val baseBitmap = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(baseBitmap)
        canvas.drawColor(Color.rgb(225, 228, 234))

        val bubbles = listOf(
            TranslationRegion(100f, 150f, 400f, 220f),
            TranslationRegion(595f, 445f, 370f, 230f),
            TranslationRegion(105f, 920f, 260f, 380f),
            TranslationRegion(520f, 1350f, 460f, 170f),
        )
        val whiteFill = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val borderStroke = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        bubbles.forEach { region ->
            canvas.drawRoundRect(
                region.x,
                region.y,
                region.x + region.width,
                region.y + region.height,
                32f,
                32f,
                whiteFill,
            )
            canvas.drawRoundRect(
                region.x,
                region.y,
                region.x + region.width,
                region.y + region.height,
                32f,
                32f,
                borderStroke,
            )
        }
        val pngBytes = encodePngBytes(baseBitmap)
        baseBitmap.recycle()

        val arabicTexts = listOf(
            "يجب أن نجد المفتاح قبل حلول منتصف الليل.",
            "هناك 7 طوابق فوق البرج القديم.",
            "واصل التقدم إلى الأمام!",
            "الطابق 7 - بوابة الظلال · مستوى الخطر: S-Rank",
        )

        fun buildPage() = PageTranslation(
            blocks = bubbles.mapIndexed { idx, r ->
                TranslationBlock(
                    text = "English line $idx",
                    translation = arabicTexts[idx],
                    width = r.width * 0.65f,
                    height = r.height * 0.5f,
                    x = r.x + r.width * 0.175f,
                    y = r.y + r.height * 0.25f,
                    symHeight = 20f,
                    symWidth = 12f,
                    angle = 0f,
                    layoutRegion = r,
                    backgroundColor = Color.WHITE,
                    foregroundColor = Color.BLACK,
                    balloonDetected = idx < 3,
                    regionType = if (idx == 3) TranslationBlock.REGION_TYPE_CAPTION else TranslationBlock.REGION_TYPE_DIALOGUE,
                )
            }.toMutableList(),
            imgWidth = pageW.toFloat(),
            imgHeight = pageH.toFloat(),
        )

        val ltrCtx = contextForLocale(Locale.ENGLISH)
        val rtlCtx = contextForLocale(Locale("ar"))
        assertEquals(View.LAYOUT_DIRECTION_RTL, rtlCtx.resources.configuration.layoutDirection)

        val resLtr = TranslatedPageRenderer.renderPage(
            context = ltrCtx,
            openSourceStream = { ByteArrayInputStream(pngBytes) },
            page = buildPage(),
        )
        val resRtl = TranslatedPageRenderer.renderPage(
            context = rtlCtx,
            openSourceStream = { ByteArrayInputStream(pngBytes) },
            page = buildPage(),
        )

        assertNotNull(resLtr)
        assertNotNull(resRtl)
        assertEquals(4, resLtr!!.blocksRendered)
        assertEquals(4, resRtl!!.blocksRendered)

        try {
            bubbles.forEachIndexed { idx, r ->
                val metricLtr = resLtr.blockMetrics[idx]
                val metricRtl = resRtl.blockMetrics[idx]
                assertTrue("Block $idx should be RTL", metricLtr.isRtl)
                assertTrue("Block $idx should fit inside bubble", metricLtr.fitsInsideBubble)
                assertTrue("RTL UI block $idx should fit inside bubble", metricRtl.fitsInsideBubble)

                // Dark ink exists inside safe interior of each bubble
                val (darkLtr, cxLtr) = countDarkPixelsInRect(
                    resLtr.bitmap,
                    (r.x + 8).toInt(),
                    (r.y + 8).toInt(),
                    (r.x + r.width - 8).toInt(),
                    (r.y + r.height - 8).toInt(),
                )
                val (darkRtl, cxRtl) = countDarkPixelsInRect(
                    resRtl.bitmap,
                    (r.x + 8).toInt(),
                    (r.y + 8).toInt(),
                    (r.x + r.width - 8).toInt(),
                    (r.y + r.height - 8).toInt(),
                )
                assertTrue("Expected visible Arabic glyphs inside bubble $idx (got $darkLtr)", darkLtr > 80)
                assertTrue(
                    "Arabic UI locale must not mirror page coordinates ($cxLtr vs $cxRtl)",
                    abs(cxLtr - cxRtl) <= 3f,
                )

                // Zero dark pixels just outside the bubble border (outside 4px stroke + 6px pad)
                val outsideLeft = (r.x - 24).toInt().coerceAtLeast(0)
                val outsideRight = (r.x - 6).toInt().coerceAtLeast(outsideLeft + 1)
                val (bleedLeft, _) = countDarkPixelsInRect(
                    resLtr.bitmap,
                    outsideLeft,
                    r.y.toInt(),
                    outsideRight,
                    (r.y + r.height).toInt(),
                )
                assertEquals("Zero overflow to the left of bubble $idx", 0, bleedLeft)
            }
        } finally {
            resLtr.bitmap.recycle()
            resRtl.bitmap.recycle()
        }
    }

    @Test
    fun impossibleOverflowPreservesOriginalArtworkWithoutErasing() {
        val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(34, 139, 87))
        val bytes = encodePngBytes(bitmap)
        bitmap.recycle()

        val page = PageTranslation(
            blocks = mutableListOf(
                TranslationBlock(
                    text = "Very long impossible text",
                    translation = "النص طويل جداً ولا يمكن أن يتسع داخل هذا المربع الصغير إطلاقاً مهما صغر الخط",
                    width = 18f,
                    height = 14f,
                    x = 120f,
                    y = 120f,
                    symHeight = 14f,
                    symWidth = 10f,
                    angle = 0f,
                    layoutRegion = TranslationRegion(120f, 120f, 18f, 14f),
                    backgroundColor = Color.WHITE,
                    foregroundColor = Color.BLACK,
                    balloonDetected = true,
                ),
            ),
            imgWidth = 300f,
            imgHeight = 300f,
        )

        val result = TranslatedPageRenderer.renderPage(
            context = targetContext,
            openSourceStream = { ByteArrayInputStream(bytes) },
            page = page,
        )
        assertNotNull(result)
        assertEquals(0, result!!.blocksRendered)
        assertFalse(result.blockMetrics.single().rendered)
        assertFalse(result.blockMetrics.single().fitsInsideBubble)
        try {
            assertEquals(Color.rgb(34, 139, 87), result.bitmap.getPixel(129, 127))
        } finally {
            result.bitmap.recycle()
        }
    }

    @Test
    fun storeCommitsAtomicallyAndClearingCachePreservesOriginals() {
        val root = File(targetContext.cacheDir, "prerender_store_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val originalDir = File(root, "originals/Ch1").apply { mkdirs() }
            val originalPage = File(originalDir, "001.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

            val transMangaUni = UniFile.fromFile(File(root, "translations/MySeries").apply { mkdirs() })!!
            val store = TranslatedChapterStore(targetContext)
            val chDir = store.getOrCreateChapterDir(transMangaUni, "Ch 1", "ScanA")!!

            val bmp = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            val entry: RenderedPageEntry = try {
                store.commitRenderedBitmap(
                    chapterDir = chDir,
                    pageKey = "001.jpg",
                    pageIndex = 0,
                    bitmap = bmp,
                    blocksTotal = 2,
                    blocksRendered = 2,
                )
            } finally {
                bmp.recycle()
            }
            assertEquals(RenderedPageState.COMPLETED, entry.state)

            assertTrue(
                store.writeManifest(
                    chDir,
                    TranslatedChapterManifest(
                        sourceLanguage = "ENGLISH",
                        targetLanguage = "ARABIC",
                        translatorEngine = "MEGA",
                        ocrEngine = "MEGA_OCR",
                        pages = mapOf("001.jpg" to entry),
                    ),
                ),
            )

            assertNotNull(store.findRenderedPageFile(transMangaUni, "Ch 1", "ScanA", "001.jpg", 0))
            assertEquals(1, store.getRenderedChapterFiles(transMangaUni, "Ch 1", "ScanA").size)

            assertTrue(store.deleteRenderedChapter(transMangaUni, "Ch 1", "ScanA"))
            assertNull(store.findRenderedPageFile(transMangaUni, "Ch 1", "ScanA", "001.jpg", 0))
            assertTrue("Original chapter file must stay intact", originalPage.exists() && originalPage.length() == 4L)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun renderEvaluationCorpusToExternalAfterRendersDir() {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val manifestText = testAssets.open("eval_corpus/manifest.json").bufferedReader().use { it.readText() }
        val baseExt = targetContext.getExternalFilesDir(null)
        assertNotNull("External files dir must be available", baseExt)

        val outDir = File(baseExt, "after_renders").apply {
            deleteRecursively()
            mkdirs()
        }

        val translationsById: Map<String, Map<Int, String>> = mapOf(
            "final_en_to_ar_manhwa_01" to mapOf(
                0 to "يجب أن نجد المفتاح قبل حلول منتصف الليل.",
                1 to "هناك 7 طوابق فوق البرج القديم.",
                2 to "واصل التقدم إلى الأمام!",
                3 to "الطابق 7 - بوابة الظلال · مستوى الخطر: S-Rank",
            ),
            "dev_en_manhwa_01" to mapOf(
                0 to "ESPERE POR MIM! VOCÊ NÃO PODE IR SOZINHO!",
                1 to "Não se preocupe. Eu volto logo.",
                2 to "Três anos se passaram desde a queda do portão norte.",
                3 to "Arthur, olhe para o céu! Algo está vindo!",
            ),
            "dev_en_double_bubbles_02" to mapOf(
                0 to "Você ouviu o que ele disse?",
                1 to "Não, eu não estava prestando atenção.",
                2 to "Teste em balão estreito!",
            ),
            "dev_ja_vertical_03" to mapOf(
                0 to "FUJA RÁPIDO!",
                1 to "Ainda dá tempo!",
            ),
            "dev_ko_webtoon_04" to mapOf(
                0 to "Vamos partir agora mesmo!",
                1 to "Espere, ainda não estou pronto.",
                2 to "Não temos tempo!",
            ),
            "final_en_complex_bg_02" to mapOf(
                0 to "IMPOSSÍVEL!",
                1 to "A barreira se despedaçou em um único golpe!",
            ),
            "final_zh_manhua_03" to mapOf(
                0 to "ISSO É IMPOSSÍVEL!",
                1 to "Precisamos recuar imediatamente.",
            ),
        )

        val rootJson = JSONObject(manifestText)
        val reportJson = JSONObject()
        val ltrCtx = contextForLocale(Locale.ENGLISH)
        val rtlCtx = contextForLocale(Locale("ar"))

        listOf("dev", "final").forEach { splitName ->
            val arr = rootJson.optJSONArray(splitName) ?: return@forEach
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val id = item.getString("id")
                val relAssetPath = "eval_corpus/${item.getString("file")}"

                val imgW = item.getDouble("width").toFloat()
                val imgH = item.getDouble("height").toFloat()
                val blocksJson = item.getJSONArray("blocks")
                val targetMap = translationsById[id].orEmpty()

                fun detectSourceInkBox(srcBmp: Bitmap, bx: Float, by: Float, bw: Float, bh: Float, type: String): TranslationRegion {
                    if (type == "outside_bubble") return TranslationRegion(bx, by, bw, bh)
                    val isOval = type != "caption"
                    val marginX = if (isOval) 4f else 8f
                    val marginY = if (isOval) 4f else 8f
                    val l = (bx + marginX).toInt().coerceIn(0, srcBmp.width - 1)
                    val r = (bx + bw - marginX).toInt().coerceIn(l + 1, srcBmp.width)
                    val t = (by + marginY).toInt().coerceIn(0, srcBmp.height - 1)
                    val b = (by + bh - marginY).toInt().coerceIn(t + 1, srcBmp.height)
                    val wCrop = r - l
                    val hCrop = b - t
                    val cx = bx + bw * 0.5f
                    val cy = by + bh * 0.5f
                    val rxInv = 1f / (bw * 0.5f - 4.5f).coerceAtLeast(8f)
                    val ryInv = 1f / (bh * 0.5f - 4.5f).coerceAtLeast(8f)

                    fun pixelLuma(px: Int, py: Int): Int {
                        val c = srcBmp.getPixel(px, py)
                        return (299 * Color.red(c) + 587 * Color.green(c) + 114 * Color.blue(c)) / 1000
                    }

                    fun inEllipse(px: Int, py: Int): Boolean {
                        if (!isOval) return true
                        val dx = (px - cx) * rxInv
                        val dy = (py - cy) * ryInv
                        return dx * dx + dy * dy <= 1.0f
                    }

                    var allowedMinX: IntArray? = null
                    var allowedMaxX: IntArray? = null
                    if (isOval && wCrop > 4 && hCrop > 4) {
                        val white = BooleanArray(wCrop * hCrop)
                        val queue = IntArray(wCrop * hCrop)
                        var qh = 0
                        var qt = 0
                        fun enqueueWhite(rx: Int, ry: Int) {
                            if (rx !in 0 until wCrop || ry !in 0 until hCrop) return
                            val idx = ry * wCrop + rx
                            if (white[idx]) return
                            val gx = l + rx
                            val gy = t + ry
                            if (!inEllipse(gx, gy) || pixelLuma(gx, gy) < 215) return
                            white[idx] = true
                            queue[qt++] = idx
                        }
                        // Seed within the bubble's inner core (above/below/center glyphs, well clear of edges/dividers)
                        // so an enclosed counter inside a single CJK glyph can never hijack the whole BFS.
                        val coreRx = (bw * 0.16f).toInt().coerceAtLeast(8)
                        val coreRy = (bh * 0.26f).toInt().coerceAtLeast(10)
                        val seedCx = (cx - l).toInt().coerceIn(0, wCrop - 1)
                        val seedCy = (cy - t).toInt().coerceIn(0, hCrop - 1)
                        val stepX = (coreRx / 2).coerceAtLeast(4)
                        val stepY = (coreRy / 2).coerceAtLeast(4)
                        for (dy in -coreRy..coreRy step stepY) {
                            for (dx in -coreRx..coreRx step stepX) {
                                enqueueWhite(seedCx + dx, seedCy + dy)
                            }
                        }
                        enqueueWhite(seedCx, seedCy)
                        while (qh < qt) {
                            val idx = queue[qh++]
                            val rx = idx % wCrop
                            val ry = idx / wCrop
                            enqueueWhite(rx - 1, ry)
                            enqueueWhite(rx + 1, ry)
                            enqueueWhite(rx, ry - 1)
                            enqueueWhite(rx, ry + 1)
                        }
                        if (qt >= 16) {
                            val rowL = IntArray(hCrop) { -1 }
                            val rowR = IntArray(hCrop) { -1 }
                            for (ry in 0 until hCrop) {
                                val off = ry * wCrop
                                var xl = 0
                                while (xl < wCrop && !white[off + xl]) xl++
                                var xr = wCrop - 1
                                while (xr >= xl && !white[off + xr]) xr--
                                if (xl <= xr) {
                                    rowL[ry] = xl
                                    rowR[ry] = xr
                                }
                            }
                            val bL = rowL.copyOf()
                            val bR = rowR.copyOf()
                            val halfWin = 18
                            for (ry in 1 until hCrop - 1) {
                                if (rowL[ry] < 0) continue
                                val yStart = kotlin.math.max(0, ry - halfWin)
                                val yEnd = kotlin.math.min(hCrop - 1, ry + halfWin)
                                var bestL = rowL[ry]
                                var bestR = rowR[ry]
                                for (y1 in yStart until ry) {
                                    val l1 = rowL[y1]
                                    val r1 = rowR[y1]
                                    if (l1 < 0) continue
                                    for (y2 in (ry + 1)..yEnd) {
                                        val l2 = rowL[y2]
                                        val r2 = rowR[y2]
                                        if (l2 < 0) continue
                                        val frac = (ry - y1).toFloat() / (y2 - y1)
                                        if (rowL[ry] - l1 >= 4 && rowL[ry] - l2 >= 4 && kotlin.math.abs(l1 - l2) <= 14) {
                                            val cl = (l1 + (l2 - l1) * frac).toInt()
                                            if (cl < bestL && rowL[ry] - cl <= 18) bestL = cl
                                        }
                                        if (r1 - rowR[ry] >= 4 && r2 - rowR[ry] >= 4 && kotlin.math.abs(r1 - r2) <= 14) {
                                            val cr = (r1 + (r2 - r1) * frac).toInt()
                                            if (cr > bestR && cr - rowR[ry] <= 18) bestR = cr
                                        }
                                    }
                                }
                                bL[ry] = bestL
                                bR[ry] = bestR
                            }
                            allowedMinX = bL
                            allowedMaxX = bR
                        }
                    }

                    var minX = r
                    var minY = b
                    var maxX = l
                    var maxY = t
                    var hits = 0
                    for (py in t until b) {
                        val ry = py - t
                        val rowStartX = allowedMinX?.getOrNull(ry)?.let { if (it >= 0) l + it else r } ?: l
                        val rowEndX = allowedMaxX?.getOrNull(ry)?.let { if (it >= 0) l + it else l - 1 } ?: (r - 1)
                        if (rowStartX > rowEndX) continue
                        for (px in rowStartX..rowEndX) {
                            if (!inEllipse(px, py)) continue
                            if (pixelLuma(px, py) < 170) {
                                hits++
                                if (px < minX) minX = px
                                if (px > maxX) maxX = px
                                if (py < minY) minY = py
                                if (py > maxY) maxY = py
                            }
                        }
                    }
                    return if (hits >= 8) {
                        TranslationRegion(
                            x = minX.toFloat(),
                            y = minY.toFloat(),
                            width = (maxX - minX + 1).toFloat().coerceAtLeast(16f),
                            height = (maxY - minY + 1).toFloat().coerceAtLeast(16f),
                        )
                    } else {
                        TranslationRegion(bx + bw * 0.15f, by + bh * 0.22f, bw * 0.7f, bh * 0.55f)
                    }
                }

                val openCvReady = OpenCVUtils.init(targetContext)

                fun buildAnalyzedPage(srcBmp: Bitmap): PageTranslation {
                    val rawBlocks = mutableListOf<TranslationBlock>()
                    val rawRegions = mutableListOf<TranslationRegion>()
                    for (bIdx in 0 until blocksJson.length()) {
                        val bj = blocksJson.getJSONObject(bIdx)
                        val bid = bj.getInt("id")
                        val type = bj.getString("type")
                        val bbox = bj.getJSONArray("bbox")
                        val bx = bbox.getDouble(0).toFloat()
                        val by = bbox.getDouble(1).toFloat()
                        val bw = bbox.getDouble(2).toFloat()
                        val bh = bbox.getDouble(3).toFloat()
                        val srcRect = detectSourceInkBox(srcBmp, bx, by, bw, bh, type)
                        rawRegions += srcRect
                        val translated = targetMap[bid] ?: bj.getString("text")
                        val regionType = when (type) {
                            "shout" -> TranslationBlock.REGION_TYPE_SHOUT
                            "caption" -> TranslationBlock.REGION_TYPE_CAPTION
                            else -> TranslationBlock.REGION_TYPE_DIALOGUE
                        }
                        rawBlocks += TranslationBlock(
                            text = bj.getString("text"),
                            translation = translated,
                            width = srcRect.width,
                            height = srcRect.height,
                            x = srcRect.x,
                            y = srcRect.y,
                            symHeight = 20f,
                            symWidth = 12f,
                            angle = 0f,
                            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
                            regionType = regionType,
                        )
                    }
                    val analyzer = SpeechBubbleAnalyzer(srcBmp, imgW.toInt(), imgH.toInt(), rawRegions)
                    rawBlocks.forEachIndexed { idx, block ->
                        val bjType = blocksJson.getJSONObject(idx).getString("type")
                        if (bjType == "outside_bubble") {
                            block.balloonDetected = false
                            block.backgroundColor = null
                            block.foregroundColor = Color.WHITE
                            block.outlineColor = Color.BLACK
                            block.layoutRegion = rawRegions[idx]
                            block.cleanupRegion = rawRegions[idx]
                        } else {
                            val analysis = analyzer.analyze(block)
                            block.cleanupRegion = analysis.cleanupRegion
                            block.layoutRegion = analysis.layoutRegion
                            block.backgroundColor = analysis.backgroundColor
                            block.foregroundColor = analysis.foregroundColor
                            block.balloonDetected = analysis.balloonDetected
                            block.contourLeftFractions = analysis.contourLeftFractions
                            block.contourRightFractions = analysis.contourRightFractions
                            if (bjType == "caption") block.regionType = TranslationBlock.REGION_TYPE_CAPTION
                            if (bjType == "shout") block.regionType = TranslationBlock.REGION_TYPE_SHOUT
                        }
                    }
                    val page = PageTranslation(blocks = rawBlocks, imgWidth = imgW, imgHeight = imgH)
                    if (openCvReady) {
                        OpenCvPageInpainter.inpaintPage(srcBmp, page)
                    }
                    return page
                }

                val passes = if (id == "final_en_to_ar_manhwa_01") {
                    listOf("${id}_ar_ltr.png" to ltrCtx, "${id}_ar_rtl.png" to rtlCtx)
                } else {
                    listOf("${id}_rendered.png" to ltrCtx)
                }

                for ((outName, ctx) in passes) {
                    val srcBmp = testAssets.open(relAssetPath).use { android.graphics.BitmapFactory.decodeStream(it) }!!
                    val page = buildAnalyzedPage(srcBmp)
                    srcBmp.recycle()
                    val startNs = System.nanoTime()
                    val rendered = TranslatedPageRenderer.renderPage(
                        context = ctx,
                        openSourceStream = { testAssets.open(relAssetPath) },
                        page = page,
                        options = TranslatedPageRenderer.RenderOptions(font = TranslationFont.ANIME_ACE),
                    )!!
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    try {
                        File(outDir, outName).outputStream().use {
                            rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 95, it)
                        }
                    } finally {
                        rendered.bitmap.recycle()
                    }
                    assertEquals("All blocks in $outName should render", rendered.blocksTotal, rendered.blocksRendered)
                    assertTrue("All blocks in $outName should fit inside bubble", rendered.blockMetrics.all { it.fitsInsideBubble })
                    reportJson.put(
                        outName,
                        JSONObject().apply {
                            put("blocksTotal", rendered.blocksTotal)
                            put("blocksRendered", rendered.blocksRendered)
                            put("allFit", rendered.blockMetrics.all { it.fitsInsideBubble })
                            put("renderTimeMs", elapsedMs)
                            put("fontSizesPx", rendered.blockMetrics.map { it.fontSizePx })
                        },
                    )
                }
            }
        }
        File(outDir, "render_metrics.json").writeText(reportJson.toString(2))
    }
}
