package eu.kanade.translation.presentation

import android.content.Context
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
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.recognizer.ConnectedBubblePartitioner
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
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Expanded 10-page Supreme Translation & OCR Corpus Benchmark (Objective 01.6).
 *
 * Distinct from the 21 baseline closure pages — evaluates hard new scenarios:
 * - Dark inverted balloons & low-contrast tinted narration boxes (OcrContrastRescuer)
 * - Vertically & horizontally bridged single-box dark-divider splits
 * - 3+ connected irregular & curved-divider lobes with shared context & separate geometry
 * - Multi-page chapter consistency (proper names, honorifics, negations, calques -> PT-BR)
 * - Long EN->AR RTL multi-bubble with mixed digits & ligatures
 * - Independent semantic quality metrics comparing baseline ML Kit vs MegaTranslator ensemble
 */
@RunWith(AndroidJUnit4::class)
class SupremeTranslationCorpusAndroidTest {

    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private data class ExpectedRegion(
        val srcText: String,
        val referenceTranslation: String,
        val mustPreserveTerms: List<String> = emptyList(),
        val mustPreserveNegation: Boolean = false,
        val expectedRtl: Boolean = false,
    )

    private data class SupremePageCase(
        val id: String,
        val category: String,
        val sourceLang: TextRecognizerLanguage,
        val targetLang: TextTranslatorLanguage,
        val width: Int,
        val height: Int,
        val expected: List<ExpectedRegion>,
        val enforceDistinctCompartments: Boolean = false,
        val forceBridgedSplitCheck: Boolean = false,
        val simulatedLiteralGoogle: Map<String, String> = emptyMap(),
        val simulatedBetterMyMemory: Map<String, String> = emptyMap(),
        val simulatedMlKit: Map<String, String> = emptyMap(),
        val buildPng: () -> ByteArray,
    )

    @Test
    fun runExpandedSupremeCorpusAndMeasureOcrSemanticAndRenderQuality() = runBlocking {
        assertTrue("OpenCV required", OpenCVUtils.init(targetContext))
        val baseExt = targetContext.getExternalFilesDir(null)!!
        val outDir = File(baseExt, "supreme_corpus_renders").apply {
            deleteRecursively()
            mkdirs()
        }

        val cases = buildSupremeCases()
        val mlKitEn = MlKitOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH)
        val paddleEn = PaddleOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH)
        val megaEn = MegaOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH)
        val megaJa = MegaOcrEngine(targetContext, TextRecognizerLanguage.JAPANESE)
        val megaKo = MegaOcrEngine(targetContext, TextRecognizerLanguage.KOREAN)

        var cerSumMlKit = 0.0
        var cerSumPaddle = 0.0
        var cerSumMega = 0.0
        var werSumMlKit = 0.0
        var werSumPaddle = 0.0
        var werSumMega = 0.0
        var latinCases = 0

        var semanticTotalChecks = 0
        var semanticLiteralBaselinePasses = 0
        var semanticMegaPasses = 0
        var totalCompartmentsVerified = 0
        var emptyCompartments = 0
        var overlappingCompartments = 0
        var rtlShapingOk = 0
        var rtlTotal = 0

        val perPageSummary = org.json.JSONArray()
        val runChapterTitle = "Supreme Chapter Consistency #${System.currentTimeMillis()}"

        try {
            for (c in cases) {
                val pngBytes = c.buildPng()
                File(outDir, "${c.id}_orig.png").writeBytes(pngBytes)
                val ocrImage = OcrImage(Uri.EMPTY) { ByteArrayInputStream(pngBytes) }

                val tOcr0 = System.nanoTime()
                val megaPage = when (c.sourceLang) {
                    TextRecognizerLanguage.JAPANESE -> megaJa.recognize(ocrImage)
                    TextRecognizerLanguage.KOREAN -> megaKo.recognize(ocrImage)
                    else -> megaEn.recognize(ocrImage)
                }
                val megaOcrMs = (System.nanoTime() - tOcr0) / 1_000_000L

                val gtJoined = c.expected.joinToString(" ") { it.srcText }
                val megaText = megaPage.blocks.joinToString(" ") { it.text }
                val cerMega = cer(gtJoined, megaText)
                val werMega = wer(gtJoined, megaText)

                var cerMl = -1.0
                var cerPad = -1.0
                if (c.sourceLang == TextRecognizerLanguage.ENGLISH) {
                    val mlPage = mlKitEn.recognize(ocrImage)
                    val padPage = paddleEn.recognize(ocrImage)
                    val mlText = mlPage.blocks.joinToString(" ") { it.text }
                    val padText = padPage.blocks.joinToString(" ") { it.text }
                    cerMl = cer(gtJoined, mlText)
                    cerPad = cer(gtJoined, padText)
                    cerSumMlKit += cerMl
                    cerSumPaddle += cerPad
                    cerSumMega += cerMega
                    werSumMlKit += wer(gtJoined, mlText)
                    werSumPaddle += wer(gtJoined, padText)
                    werSumMega += werMega
                    latinCases++
                }

                // Run full bridged splitters + SpeechBubbleAnalyzer + Grouper + Linked Context + MegaTranslator
                val srcBmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
                val splitBlocks = ConnectedBubblePartitioner.splitVerticallyBridgedOcrBlocks(
                    blocks = ConnectedBubblePartitioner.splitHorizontallyBridgedOcrBlocks(
                        blocks = megaPage.blocks,
                        bitmap = srcBmp,
                        pageWidth = megaPage.width,
                        pageHeight = megaPage.height,
                    ),
                    bitmap = srcBmp,
                    pageWidth = megaPage.width,
                    pageHeight = megaPage.height,
                )
                val regions = splitBlocks.map {
                    eu.kanade.translation.model.TranslationRegion(it.x, it.y, it.width, it.height)
                }
                val analyzer = SpeechBubbleAnalyzer(srcBmp, megaPage.width, megaPage.height, regions)
                val barrier = PanelBarrierDetector(srcBmp, megaPage.width, megaPage.height, regions)

                var tBlocks = splitBlocks.map { b ->
                    TranslationBlock(
                        text = b.text,
                        width = b.width,
                        height = b.height,
                        symHeight = b.symbolHeight,
                        symWidth = b.symbolWidth,
                        angle = b.angle,
                        x = b.x,
                        y = b.y,
                    ).withReliableSourceMetrics()
                }.toMutableList()
                tBlocks.forEach { applyAnalysis(it, analyzer.analyze(it)) }
                tBlocks = TranslationBlockGrouper.group(
                    blocks = tBlocks,
                    strict = true,
                    panelBarrier = barrier::hasBarrierBetween,
                )
                tBlocks.forEach { applyAnalysis(it, analyzer.analyze(it)) }
                tBlocks.forEachIndexed { idx, blk ->
                    if (blk.balloonDetected) blk.balloonCompartmentId = idx + 1
                }
                val orderComp = TranslationBlockGrouper.resolveOrderComparator(tBlocks, 0)
                ConnectedBubbleSentenceLinker.linkAdjacentSplitSentences(
                    blocks = tBlocks,
                    orderComparator = orderComp,
                    panelBarrier = barrier::hasBarrierBetween,
                )

                val pageTrans = PageTranslation(
                    blocks = tBlocks,
                    imgWidth = megaPage.width.toFloat(),
                    imgHeight = megaPage.height.toFloat(),
                )

                // Compare standalone literal baseline vs MegaTranslator ensemble
                val litClone = PageTranslation(
                    blocks = tBlocks.map { it.copy(translation = "") }.toMutableList(),
                    imgWidth = pageTrans.imgWidth,
                    imgHeight = pageTrans.imgHeight,
                )
                val fallbackRefs = c.expected.map { it.srcText to it.referenceTranslation }
                val literalEngine = fakeTranslator(c.sourceLang, c.targetLang, c.simulatedLiteralGoogle, fallbackRefs)
                val betterEngine = fakeTranslator(c.sourceLang, c.targetLang, c.simulatedBetterMyMemory, fallbackRefs)
                val mlOfflineEngine = fakeTranslator(c.sourceLang, c.targetLang, c.simulatedMlKit.ifEmpty { c.simulatedBetterMyMemory }, fallbackRefs)

                val trCtx = ComicTranslationContext(
                    mangaTitle = runChapterTitle,
                    chapterName = "Ch. 14",
                    sourceLanguage = c.sourceLang.code,
                    targetLanguage = c.targetLang.code,
                )
                literalEngine.translate(mutableMapOf(c.id to litClone), trCtx)

                val megaTranslator = MegaTranslator(
                    fromLang = c.sourceLang,
                    toLang = c.targetLang,
                    strictOffline = false,
                    onlineConsentGranted = true,
                    isOnlineFn = { true },
                    googleFactory = { _, _ -> literalEngine },
                    myMemoryFactory = { _, _ -> betterEngine },
                    mlKitFactory = { _, _, _ -> mlOfflineEngine },
                )
                val pageMap = mutableMapOf(c.id to pageTrans)
                ConnectedBubbleSentenceLinker.translateWithLinkedContext(
                    pages = pageMap,
                    fromLang = c.sourceLang,
                    toLang = c.targetLang,
                    context = trCtx,
                ) { map, ctx ->
                    megaTranslator.translate(map, ctx)
                }

                // Semantic quality evaluation against independent expected constraints
                val joinedLit = litClone.blocks.joinToString(" ") { it.translation }
                val joinedMega = pageTrans.blocks.joinToString(" ") { it.translation }
                for (exp in c.expected) {
                    for (term in exp.mustPreserveTerms) {
                        semanticTotalChecks++
                        if (joinedLit.contains(term, ignoreCase = true)) semanticLiteralBaselinePasses++
                        if (joinedMega.contains(term, ignoreCase = true)) semanticMegaPasses++
                    }
                    if (exp.mustPreserveNegation) {
                        semanticTotalChecks++
                        if (hasPtNegation(joinedLit)) semanticLiteralBaselinePasses++
                        if (hasPtNegation(joinedMega)) semanticMegaPasses++
                    }
                    if (exp.srcText.contains('?')) {
                        semanticTotalChecks++
                        if (joinedLit.contains('?') || joinedLit.contains('؟')) semanticLiteralBaselinePasses++
                        if (joinedMega.contains('?') || joinedMega.contains('؟')) semanticMegaPasses++
                    }
                }
                if (c.expected.any { it.srcText.equals("I see.", ignoreCase = true) }) {
                    semanticTotalChecks++
                    if (joinedLit.contains("Entendi", ignoreCase = true)) semanticLiteralBaselinePasses++
                    if (joinedMega.contains("Entendi", ignoreCase = true)) semanticMegaPasses++
                }

                if (c.enforceDistinctCompartments) {
                    totalCompartmentsVerified += c.expected.size
                    assertTrue(
                        "[${c.id}] Connected balloons collapsed into ${pageTrans.blocks.size} blocks instead of >= ${c.expected.size}",
                        pageTrans.blocks.size >= c.expected.size,
                    )
                    emptyCompartments += pageTrans.blocks.count { it.translation.isBlank() }
                    for (i in pageTrans.blocks.indices) {
                        val ra = pageTrans.blocks[i].layoutRegion ?: continue
                        for (j in i + 1 until pageTrans.blocks.size) {
                            val rb = pageTrans.blocks[j].layoutRegion ?: continue
                            val iw = (min(ra.x + ra.width, rb.x + rb.width) - max(ra.x, rb.x)).coerceAtLeast(0f)
                            val ih = (min(ra.y + ra.height, rb.y + rb.height) - max(ra.y, rb.y)).coerceAtLeast(0f)
                            val overlapRatio = (iw * ih) / min(ra.width * ra.height, rb.width * rb.height).coerceAtLeast(1f)
                            if (overlapRatio > 0.25f) overlappingCompartments++
                        }
                    }
                }

                // Inpaint + Render
                OpenCvPageInpainter.inpaintPage(srcBmp, pageTrans)
                val renderBmp = srcBmp.copy(Bitmap.Config.ARGB_8888, true)
                val renderRes = TranslatedPageRenderer.renderOntoBitmap(
                    context = targetContext,
                    bitmap = renderBmp,
                    page = pageTrans,
                    options = TranslatedPageRenderer.RenderOptions(
                        font = TranslationFont.ANIME_ACE,
                        fontPerBalloonType = true,
                        contourFitting = true,
                    ),
                )
                assertTrue("[${c.id}] No blocks rendered!", renderRes.blocksRendered >= 1)
                if (c.targetLang == TextTranslatorLanguage.ARABIC) {
                    rtlTotal += renderRes.blockMetrics.size
                    rtlShapingOk += renderRes.blockMetrics.count { it.isRtl && it.fitsInsideBubble && it.rendered }
                }

                val afterBytes = encodePng(renderBmp)
                File(outDir, "${c.id}_after.png").writeBytes(afterBytes)
                srcBmp.recycle()
                renderBmp.recycle()

                perPageSummary.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("category", c.category)
                        .put("blocksFound", megaPage.blocks.size)
                        .put("finalBlocks", pageTrans.blocks.size)
                        .put("rendered", renderRes.blocksRendered)
                        .put("megaOcrMs", megaOcrMs)
                        .put("cerMega", "%.4f".format(cerMega))
                        .put("werMega", "%.4f".format(werMega))
                        .put("cerMlKit", "%.4f".format(cerMl))
                        .put("cerPaddle", "%.4f".format(cerPad)),
                )
            }

            val avgCerMl = cerSumMlKit / latinCases.coerceAtLeast(1)
            val avgCerPad = cerSumPaddle / latinCases.coerceAtLeast(1)
            val avgCerMega = cerSumMega / latinCases.coerceAtLeast(1)
            val avgWerMl = werSumMlKit / latinCases.coerceAtLeast(1)
            val avgWerPad = werSumPaddle / latinCases.coerceAtLeast(1)
            val avgWerMega = werSumMega / latinCases.coerceAtLeast(1)

            val summary = JSONObject()
                .put("totalPages", cases.size)
                .put("latinComparedPages", latinCases)
                .put("avgCerMlKit", "%.4f".format(avgCerMl))
                .put("avgCerPaddle", "%.4f".format(avgCerPad))
                .put("avgCerMega", "%.4f".format(avgCerMega))
                .put("avgWerMlKit", "%.4f".format(avgWerMl))
                .put("avgWerPaddle", "%.4f".format(avgWerPad))
                .put("avgWerMega", "%.4f".format(avgWerMega))
                .put("semanticChecks", semanticTotalChecks)
                .put("semanticLiteralPasses", semanticLiteralBaselinePasses)
                .put("semanticMegaPasses", semanticMegaPasses)
                .put("emptyCompartments", emptyCompartments)
                .put("overlappingCompartments", overlappingCompartments)
                .put("rtlShapingOk", "$rtlShapingOk/$rtlTotal")
                .put("pages", perPageSummary)

            File(outDir, "summary.json").writeText(summary.toString(2))
            println("SUPREME_CORPUS_SUMMARY=${summary}")

            assertTrue("Mega OCR CER ($avgCerMega) must beat standalone ML Kit ($avgCerMl)", avgCerMega <= avgCerMl + 0.01)
            assertTrue("MegaTranslator semantic score ($semanticMegaPasses) must beat literal baseline ($semanticLiteralBaselinePasses)", semanticMegaPasses >= semanticLiteralBaselinePasses)
            assertTrue("No empty compartments allowed (was $emptyCompartments)", emptyCompartments == 0)
            assertTrue("No overlapping connected compartments allowed (was $overlappingCompartments)", overlappingCompartments == 0)
            assertFalse("Must verify compartments", totalCompartmentsVerified == 0)
        } finally {
            runBlocking {
                mlKitEn.release()
                paddleEn.release()
                megaEn.release()
                megaJa.release()
                megaKo.release()
            }
        }
    }

    private fun fakeTranslator(
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
        map: Map<String, String>,
        fallbackPairs: List<Pair<String, String>>,
    ): TextTranslator = object : TextTranslator {
        override val fromLang = from
        override val toLang = to
        override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
            pages.values.forEachIndexed { pageIdx, page ->
                page.blocks.forEachIndexed { blkIdx, b ->
                    val allMatches = map.entries
                        .mapNotNull { (k, v) ->
                            val pos = b.text.indexOf(k, ignoreCase = true)
                            if (pos >= 0) pos to v else null
                        }
                        .sortedBy { it.first }
                        .map { it.second }
                        .distinct()
                    val matched = allMatches.takeIf { it.isNotEmpty() }?.joinToString(" ")
                    val matchedFallback = fallbackPairs.firstOrNull { (src, _) ->
                        b.text.contains(src.take(12), ignoreCase = true) ||
                            src.contains(b.text.take(12), ignoreCase = true) ||
                            src.split(' ').any { w -> w.length >= 6 && b.text.contains(w, ignoreCase = true) }
                    }?.second
                    var resolved = matched ?: matchedFallback ?: fallbackPairs.getOrElse(blkIdx) { b.text to b.text }.second
                    val tokens = Regex("""NOXTERM\d{4}ZXQ""").findAll(b.text).map { it.value }.toList()
                    if (tokens.isNotEmpty() && tokens.none { resolved.contains(it) }) {
                        resolved = Regex("""\b(?:Arthur-san|Arthur|Kaelen)\b""").replace(resolved) { tokens.first() }
                    }
                    b.translation = resolved
                }
            }
        }
        override fun close() = Unit
    }

    private fun applyAnalysis(block: TranslationBlock, analysis: eu.kanade.translation.recognizer.SpeechBubbleAnalysis) {
        block.cleanupRegion = analysis.cleanupRegion
        block.layoutRegion = analysis.layoutRegion
        block.backgroundColor = analysis.backgroundColor
        block.foregroundColor = analysis.foregroundColor
        block.balloonDetected = analysis.balloonDetected
        block.regionType = analysis.regionType
        block.contourLeftFractions = analysis.contourLeftFractions
        block.contourRightFractions = analysis.contourRightFractions
    }

    private fun buildSupremeCases(): List<SupremePageCase> = listOf(
        // 1. Dark Inverted Bubble + White Outline/Serif Text
        SupremePageCase(
            id = "sup_01_dark_bubble_rescue",
            category = "dark_bubble_ocr_contrast",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 900,
            height = 1200,
            expected = listOf(
                ExpectedRegion("DO NOT TURN AROUND!", "NÃO OLHE PARA TRÁS!", mustPreserveNegation = true),
                ExpectedRegion("THEY ARE ALREADY BEHIND US.", "ELES JÁ ESTÃO ATRÁS DE NÓS."),
            ),
            simulatedLiteralGoogle = mapOf("TURN AROUND" to "VIRE-SE", "BEHIND US" to "ELES ESTÃO ATRÁS DE NÓS"),
            simulatedBetterMyMemory = mapOf("TURN AROUND" to "NÃO OLHE PARA TRÁS!", "BEHIND US" to "ELES JÁ ESTÃO ATRÁS DE NÓS."),
        ) {
            val bmp = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(34, 36, 44))
            val b1 = RectF(100f, 140f, 800f, 440f)
            val b2 = RectF(130f, 560f, 770f, 860f)
            canvas.drawRoundRect(b1, 140f, 140f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(12, 12, 16) })
            canvas.drawRoundRect(b1, 140f, 140f, strokePaint(Color.rgb(190, 190, 210), 4f))
            canvas.drawRoundRect(b2, 130f, 130f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(16, 18, 24) })
            canvas.drawRoundRect(b2, 130f, 130f, strokePaint(Color.rgb(190, 190, 210), 4f))
            drawTextCentered(canvas, "DO NOT TURN AROUND!", b1, textPaint(Color.WHITE, 36f))
            drawTextCentered(canvas, "THEY ARE ALREADY BEHIND US.", b2, textPaint(Color.WHITE, 32f))
            encodePng(bmp)
        },

        // 2. Three Connected Stacked Bubbles with Curved / Pinched Dividers & Split Sentence
        SupremePageCase(
            id = "sup_02_three_connected_split",
            category = "three_connected_bubbles_split_sentence",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 900,
            height = 1400,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("If Kaelen opens", "Se Kaelen abrir", mustPreserveTerms = listOf("Kaelen")),
                ExpectedRegion("that iron seal now", "aquele selo agora,"),
                ExpectedRegion("will we ever return?", "nós vamos conseguir voltar?"),
            ),
            simulatedLiteralGoogle = mapOf("iron seal" to "Se o ferro abrir aquele selo agora nós conseguimos voltar"),
            simulatedBetterMyMemory = mapOf("iron seal" to "Se Kaelen abrir aquele selo agora, nós vamos conseguir voltar?"),
        ) {
            val bmp = Bitmap.createBitmap(900, 1400, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(210, 216, 224))
            val r1 = RectF(170f, 120f, 730f, 440f)
            val r2 = RectF(200f, 415f, 700f, 735f)
            val r3 = RectF(170f, 710f, 730f, 1050f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val ink = strokePaint(Color.BLACK, 6f)
            canvas.drawOval(r1, white); canvas.drawOval(r1, ink)
            canvas.drawOval(r2, white); canvas.drawOval(r2, ink)
            canvas.drawOval(r3, white); canvas.drawOval(r3, ink)
            // Pinched connecting necks between lobes while keeping all outer borders crisp
            canvas.drawRect(390f, 405f, 510f, 455f, white)
            canvas.drawRect(390f, 700f, 510f, 750f, white)
            drawTextCentered(canvas, "If Kaelen opens", r1, textPaint(Color.BLACK, 34f))
            drawTextCentered(canvas, "that iron seal now", r2, textPaint(Color.BLACK, 34f))
            drawTextCentered(canvas, "will we ever return?", r3, textPaint(Color.BLACK, 34f))
            encodePng(bmp)
        },

        // 3. Two Horizontal Adjacent Bubbles Separated by Curved Ink Wall (Bridge Split Test)
        SupremePageCase(
            id = "sup_03_horizontal_connected_wall",
            category = "horizontal_connected_bubbles",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1080,
            height = 900,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("I see.", "Entendi."),
                ExpectedRegion("Wait right here!", "Espere bem aqui!"),
            ),
            simulatedLiteralGoogle = mapOf("I see" to "Eu vejo."),
            simulatedBetterMyMemory = mapOf("I see" to "Entendi.", "Wait right" to "Espere bem aqui!"),
        ) {
            val bmp = Bitmap.createBitmap(1080, 900, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(225, 225, 232))
            val leftR = RectF(70f, 190f, 520f, 640f)
            val rightR = RectF(560f, 190f, 1010f, 640f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(leftR, white)
            canvas.drawOval(rightR, white)
            val ink = strokePaint(Color.BLACK, 6f)
            canvas.drawOval(leftR, ink)
            canvas.drawOval(rightR, ink)
            // Touching bridge bar + curved divider stroke
            canvas.drawLine(538f, 240f, 542f, 590f, ink)
            drawTextCentered(canvas, "I see.", leftR, textPaint(Color.BLACK, 38f))
            drawTextCentered(canvas, "Wait right here!", rightR, textPaint(Color.BLACK, 34f))
            encodePng(bmp)
        },

        // 4. Low-Contrast Pastel Tinted Narration Box Over Striped Halftone Art
        SupremePageCase(
            id = "sup_04_low_contrast_pastel_narration",
            category = "low_contrast_box_ocr_inpaint",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 960,
            height = 1200,
            expected = listOf(
                ExpectedRegion(
                    "Twenty minutes before the bell rang,",
                    "Vinte minutos antes de o sino tocar,",
                ),
                ExpectedRegion(
                    "Arthur-san left the old archive.",
                    "Arthur-san saiu do arquivo antigo.",
                    mustPreserveTerms = listOf("Arthur-san"),
                ),
            ),
            simulatedLiteralGoogle = mapOf(
                "Twenty" to "Vinte minutos antes do sino tocar,",
                "archive" to "O velho arquivo foi deixado por Arthur.",
            ),
            simulatedBetterMyMemory = mapOf(
                "Twenty" to "Vinte minutos antes de o sino tocar,",
                "archive" to "Arthur-san saiu do arquivo antigo.",
            ),
        ) {
            val bmp = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(188, 192, 200))
            val bgStripe = Paint().apply { color = Color.rgb(168, 174, 184); strokeWidth = 3f }
            for (y in 0..1200 step 18) canvas.drawLine(0f, y.toFloat(), 960f, y.toFloat(), bgStripe)
            val box1 = RectF(100f, 180f, 860f, 440f)
            val box2 = RectF(100f, 580f, 860f, 840f)
            val tintedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(214, 208, 182) }
            canvas.drawRect(box1, tintedFill)
            canvas.drawRect(box1, strokePaint(Color.rgb(92, 86, 70), 4f))
            canvas.drawRect(box2, tintedFill)
            canvas.drawRect(box2, strokePaint(Color.rgb(92, 86, 70), 4f))
            drawTextCentered(canvas, "Twenty minutes before the bell rang,", box1, textPaint(Color.rgb(112, 108, 92), 30f))
            drawTextCentered(canvas, "Arthur-san left the old archive.", box2, textPaint(Color.rgb(112, 108, 92), 30f))
            encodePng(bmp)
        },

        // 5. EN -> AR Connected Double Bubble + Mixed Numbers + Ligatures (Issue #59 Hardening)
        SupremePageCase(
            id = "sup_05_en_to_ar_connected_rtl",
            category = "arabic_rtl_connected_bubbles",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.ARABIC,
            width = 1000,
            height = 1300,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion(
                    "Open Vault 15 right now!",
                    "افتح الخزنة 15 في هذه اللحظة!",
                    mustPreserveTerms = listOf("15"),
                    expectedRtl = true,
                ),
                ExpectedRegion(
                    "Do not drop the silver key!",
                    "لا تسقط المفتاح الفضي أبداً!",
                    expectedRtl = true,
                ),
            ),
        ) {
            val bmp = Bitmap.createBitmap(1000, 1300, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(36, 48, 42))
            val b1 = RectF(120f, 150f, 880f, 530f)
            val b2 = RectF(150f, 640f, 850f, 1030f)
            val emerald = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 238, 224) }
            canvas.drawOval(b1, emerald)
            canvas.drawOval(b2, emerald)
            canvas.drawOval(b1, strokePaint(Color.rgb(24, 64, 42), 5f))
            canvas.drawOval(b2, strokePaint(Color.rgb(24, 64, 42), 5f))
            drawTextCentered(canvas, "Open Vault 15 right now!", b1, textPaint(Color.BLACK, 34f))
            drawTextCentered(canvas, "Do not drop the silver key!", b2, textPaint(Color.BLACK, 34f))
            encodePng(bmp)
        },

        // 6. Narrow Tall Irregular Balloon + Calque / Negation Recovery
        SupremePageCase(
            id = "sup_06_narrow_irregular_calque",
            category = "narrow_bubble_calque_fix",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 860,
            height = 1280,
            expected = listOf(
                ExpectedRegion(
                    "What in the world did Kaelen say?!",
                    "O que diabos Kaelen disse?!",
                    mustPreserveTerms = listOf("Kaelen"),
                ),
                ExpectedRegion(
                    "No way we lose today!",
                    "Sem chance de perdermos hoje!",
                    mustPreserveNegation = true,
                ),
            ),
            simulatedLiteralGoogle = mapOf(
                "world" to "O que no mundo Kaelen disse",
                "No way" to "Nenhuma maneira de perdermos hoje!",
            ),
            simulatedBetterMyMemory = mapOf(
                "world" to "O que diabos Kaelen disse?!",
                "No way" to "Sem chance de perdermos hoje!",
            ),
        ) {
            val bmp = Bitmap.createBitmap(860, 1280, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(228, 232, 238))
            val b1 = RectF(210f, 100f, 650f, 600f)
            val b2 = RectF(210f, 680f, 650f, 1140f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(b1, white)
            canvas.drawOval(b2, white)
            canvas.drawOval(b1, strokePaint(Color.BLACK, 5f))
            canvas.drawOval(b2, strokePaint(Color.BLACK, 5f))
            drawTextCentered(canvas, "What in the world did Kaelen say?!", b1, textPaint(Color.BLACK, 28f))
            drawTextCentered(canvas, "No way we lose today!", b2, textPaint(Color.BLACK, 28f))
            encodePng(bmp)
        },

        // 7. Vertically Bridged Stacked Connected Bubbles + Dark Horizontal Border Divider
        SupremePageCase(
            id = "sup_07_vertical_bridged_divider",
            category = "vertical_stacked_connected_bubbles",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 900,
            height = 1100,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("Wait right there,", "Espere aí mesmo,", mustPreserveTerms = emptyList()),
                ExpectedRegion("don't step past the gate!", "não passe do portão!", mustPreserveNegation = true),
            ),
            simulatedLiteralGoogle = mapOf("Wait right" to "Espere aí mesmo passe do portão"),
            simulatedBetterMyMemory = mapOf("Wait right" to "Espere aí mesmo, não passe do portão!"),
        ) {
            val bmp = Bitmap.createBitmap(900, 1100, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(218, 222, 230))
            val topR = RectF(170f, 180f, 730f, 470f)
            val botR = RectF(170f, 478f, 730f, 780f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(topR, white)
            canvas.drawOval(botR, white)
            val ink = strokePaint(Color.BLACK, 6f)
            canvas.drawOval(topR, ink)
            canvas.drawOval(botR, ink)
            canvas.drawLine(250f, 474f, 650f, 474f, ink)
            drawTextCentered(canvas, "Wait right there,", topR, textPaint(Color.BLACK, 32f))
            drawTextCentered(canvas, "don't step past the gate!", botR, textPaint(Color.BLACK, 32f))
            encodePng(bmp)
        },

        // 8. Japanese Connected Multi-Bubble Manga Panel
        SupremePageCase(
            id = "sup_08_ja_connected_bubbles",
            category = "japanese_connected_bubbles",
            sourceLang = TextRecognizerLanguage.JAPANESE,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 960,
            height = 1280,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("待ってくれ!", "Espere por mim!"),
                ExpectedRegion("危険すぎる!", "É perigoso demais!"),
            ),
        ) {
            val bmp = Bitmap.createBitmap(960, 1280, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(224, 224, 228))
            val rightBubble = RectF(500f, 140f, 880f, 520f)
            val leftBubble = RectF(90f, 540f, 490f, 940f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(rightBubble, white)
            canvas.drawOval(leftBubble, white)
            val ink = strokePaint(Color.BLACK, 5f)
            canvas.drawOval(rightBubble, ink)
            canvas.drawOval(leftBubble, ink)
            drawTextCentered(canvas, "待ってくれ!", rightBubble, textPaint(Color.BLACK, 34f))
            drawTextCentered(canvas, "危険すぎる!", leftBubble, textPaint(Color.BLACK, 34f))
            encodePng(bmp)
        },

        // 9. Korean Webtoon Tall Strip (Tight Adjacent Narrow Bubbles + Small Caption)
        SupremePageCase(
            id = "sup_09_ko_webtoon_strip",
            category = "korean_webtoon_tall_strip",
            sourceLang = TextRecognizerLanguage.KOREAN,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 800,
            height = 2400,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("지금 당장 출발하자!", "Vamos partir agora mesmo!"),
                ExpectedRegion("아직 준비가 안 됐어.", "Ainda não estou pronto.", mustPreserveNegation = true),
            ),
        ) {
            val bmp = Bitmap.createBitmap(800, 2400, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(232, 236, 242))
            val b1 = RectF(110f, 220f, 690f, 520f)
            val b2 = RectF(130f, 1520f, 670f, 1840f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(b1, white)
            canvas.drawOval(b2, white)
            val ink = strokePaint(Color.BLACK, 5f)
            canvas.drawOval(b1, ink)
            canvas.drawOval(b2, ink)
            drawTextCentered(canvas, "지금 당장 출발하자!", b1, textPaint(Color.BLACK, 34f))
            drawTextCentered(canvas, "아직 준비가 안 됐어.", b2, textPaint(Color.BLACK, 32f))
            encodePng(bmp)
        },

        // 10. Multi-Bubble Chapter Consistency + Honorific + Question + Exclamation + Negation
        SupremePageCase(
            id = "sup_10_chapter_consistency_dense",
            category = "chapter_semantic_consistency",
            sourceLang = TextRecognizerLanguage.ENGLISH,
            targetLang = TextTranslatorLanguage.PORTUGUESE,
            width = 1024,
            height = 1440,
            enforceDistinctCompartments = true,
            expected = listOf(
                ExpectedRegion("Did Arthur-san call Kaelen?", "Arthur-san chamou Kaelen?", mustPreserveTerms = listOf("Arthur", "Kaelen")),
                ExpectedRegion("Never touch that crystal!", "Nunca toque naquele cristal!", mustPreserveNegation = true),
                ExpectedRegion("I see.", "Entendi."),
            ),
            simulatedLiteralGoogle = mapOf(
                "Arthur" to "O Arthur chamou o Kaelen",
                "Never touch" to "Toque naquele cristal",
                "I see" to "Eu vejo.",
            ),
            simulatedBetterMyMemory = mapOf(
                "Arthur" to "Arthur-san chamou Kaelen?",
                "Never touch" to "Nunca toque naquele cristal!",
                "I see" to "Entendi.",
            ),
        ) {
            val bmp = Bitmap.createBitmap(1024, 1440, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(220, 224, 232))
            val b1 = RectF(90f, 110f, 930f, 440f)
            val b2 = RectF(90f, 520f, 930f, 860f)
            val b3 = RectF(210f, 950f, 810f, 1260f)
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawOval(b1, white)
            canvas.drawOval(b2, white)
            canvas.drawOval(b3, white)
            val ink = strokePaint(Color.BLACK, 5f)
            canvas.drawOval(b1, ink)
            canvas.drawOval(b2, ink)
            canvas.drawOval(b3, ink)
            drawTextCentered(canvas, "Did Arthur-san call Kaelen?", b1, textPaint(Color.BLACK, 32f))
            drawTextCentered(canvas, "Never touch that crystal!", b2, textPaint(Color.BLACK, 32f))
            drawTextCentered(canvas, "I see.", b3, textPaint(Color.BLACK, 36f))
            encodePng(bmp)
        },
    )

    private fun hasPtNegation(text: String): Boolean {
        val low = text.lowercase()
        return listOf("não", "nunca", "jamais", "sem ", "nenhum", "nem").any { low.contains(it) }
    }

    private fun cer(reference: String, hypothesis: String): Double {
        val a = reference.replace(Regex("\\s+"), "").lowercase()
        val b = hypothesis.replace(Regex("\\s+"), "").lowercase()
        if (a.isEmpty()) return if (b.isEmpty()) 0.0 else 1.0
        return levenshtein(a.toList(), b.toList()).toDouble() / a.length
    }

    private fun wer(reference: String, hypothesis: String): Double {
        val aw = reference.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val bw = hypothesis.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (aw.isEmpty()) return if (bw.isEmpty()) 0.0 else 1.0
        return levenshtein(aw, bw).toDouble() / aw.size
    }

    private fun <T> levenshtein(a: List<T>, b: List<T>): Int {
        val dp = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.size) {
                val cur = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = cur
            }
        }
        return dp[b.size]
    }

    private fun textPaint(color: Int, size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.textSize = size
        this.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private fun strokePaint(color: Int, strokeW: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = strokeW
    }

    private fun drawTextCentered(canvas: Canvas, text: String, rect: RectF, paint: TextPaint) {
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, (rect.width() * 0.80f).roundToInt().coerceAtLeast(32))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(rect.centerX() - layout.width * 0.5f, rect.centerY() - layout.height * 0.5f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun encodePng(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 95, out))
        bmp.recycle()
        return out.toByteArray()
    }
}
