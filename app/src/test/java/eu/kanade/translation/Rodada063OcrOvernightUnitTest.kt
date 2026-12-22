package eu.kanade.translation

import android.graphics.Bitmap
import android.graphics.Color
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.isSeamSpanning
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.recognizer.BalloonInteriorInkRescuer
import eu.kanade.translation.recognizer.BalloonPinchFragmentSplitter
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.OcrTextFragment
import eu.kanade.translation.recognizer.PanelBarrierDetector
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.translator.TextTranslatorLanguage
import io.mockk.clearMocks
import io.mockk.clearStaticMockk
import io.mockk.every
import io.mockk.excludeRecords
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class Rodada063OcrOvernightUnitTest {

    private val bitmaps = mutableListOf<Bitmap>()

    @BeforeEach
    fun setupColors() {
        mockkStatic(Color::class)
        every { Color.alpha(any()) } answers { firstArg<Int>() ushr 24 and 0xff }
        every { Color.red(any()) } answers { firstArg<Int>() ushr 16 and 0xff }
        every { Color.green(any()) } answers { firstArg<Int>() ushr 8 and 0xff }
        every { Color.blue(any()) } answers { firstArg<Int>() and 0xff }
        every { Color.rgb(any<Int>(), any<Int>(), any<Int>()) } answers {
            0xff000000.toInt() or (firstArg<Int>() shl 16) or (secondArg<Int>() shl 8) or thirdArg<Int>()
        }
        excludeRecords {
            Color.alpha(any())
            Color.red(any())
            Color.green(any())
            Color.blue(any())
        }
    }

    @AfterEach
    fun cleanup() {
        bitmaps.forEach { clearMocks(it) }
        clearStaticMockk(Color::class)
        unmockkStatic(Color::class)
    }

    @Test
    fun expressiveTildeDialoguePreservedWhileCorruptedTildeRunsRejected() {
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("CHAIRMAN~!!", balloonDetected = true))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("OPPA~!!", balloonDetected = true))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("WAIT~", balloonDetected = false))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("~~~*+034", balloonDetected = false))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("~~12~~", balloonDetected = true))
    }

    @Test
    fun stylizedNonBalloonSfxGibberishRejectedWhileRealEnglishWordsPreserved() {
        for (noise in listOf("tlot.", "btok", "yloh", "oldor")) {
            assertTrue(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(noise, balloonDetected = false),
                "Expected '$noise' to be rejected as non-balloon SFX hallucination",
            )
        }
        for (word in listOf("door", "older", "plot", "look", "slot", "blot", "took", "book")) {
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(word, balloonDetected = false),
                "Expected real English word '$word' to be preserved",
            )
        }
    }

    @Test
    fun collapseRepeatedBalloonTranslationRemovesConsecutiveDuplicateSentences() {
        val dupPara = "VOCÊ NÃO ESQUECEU, NÃO É?\n\nVOCÊ NÃO ESQUECEU, NÃO É?"
        assertEquals("VOCÊ NÃO ESQUECEU, NÃO É?", ChapterTranslator.collapseRepeatedBalloonTranslation(dupPara))

        val dupInline = "VOCÊ NÃO ESQUECEU, NÃO É? VOCÊ NÃO ESQUECEU, NÃO É?"
        assertEquals("VOCÊ NÃO ESQUECEU, NÃO É?", ChapterTranslator.collapseRepeatedBalloonTranslation(dupInline))

        val distinct = "Você não esqueceu, não é? Claro que não."
        assertEquals(distinct, ChapterTranslator.collapseRepeatedBalloonTranslation(distinct))
    }

    @Test
    fun pantingAndEllipsisArtifactsAreNormalizedCorrectly() {
        assertEquals(
            "HAA...",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("HAA...", "HAHA...", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Haa!",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("Haah!", "Hahaha!", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "HAHA...",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("HAHA...", "HAHA...", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "O QUE...?",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("WHAT...?", "O QUE..?", TextTranslatorLanguage.PORTUGUESE),
        )
    }

    @Test
    fun seamSpanningBalloonPreservesUnclampedVerticalGeometryAcrossPages() {
        val bottomSeam = TranslationBlock(
            text = "YOU HAVEN'T FORGOTTEN, HAVE YOU?",
            translation = "VOCÊ NÃO ESQUECEU, NÃO É?",
            width = 232f,
            height = 107f,
            x = 356f,
            y = 1338f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = TranslationRegion(356f, 1313f, 232f, 158f),
            balloonDetected = true,
            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
        )
        val topSeam = TranslationBlock(
            text = "YOU HAVEN'T FORGOTTEN, HAVE YOU?",
            translation = "VOCÊ NÃO ESQUECEU, NÃO É?",
            width = 232f,
            height = 107f,
            x = 356f,
            y = -61f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = TranslationRegion(356f, -86f, 232f, 158f),
            balloonDetected = true,
            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
        )
        assertTrue(bottomSeam.layoutRegion!!.isSeamSpanning(1399f))
        assertTrue(topSeam.layoutRegion!!.isSeamSpanning(1393f))

        val resBot = TranslationLayoutCollisionResolver.resolveLayoutsAndContours(listOf(bottomSeam), 720f, 1399f).single()
        val resTop = TranslationLayoutCollisionResolver.resolveLayoutsAndContours(listOf(topSeam), 720f, 1393f).single()
        assertEquals(1313f, resBot.region.y, 0.5f)
        assertEquals(158f, resBot.region.height, 0.5f)
        assertEquals(-86f, resTop.region.y, 0.5f)
        assertEquals(158f, resTop.region.height, 0.5f)
    }

    @Test
    fun grayBalloonInteriorWithWhiteTextHaloKeepsGrayBackgroundColor() {
        val w = 400
        val h = 300
        val darkOuter = 0xFF525252.toInt()
        val gray = 0xFFDEDFDE.toInt()
        val halo = 0xFFF7F3F7.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            if (x !in 60..340 || y !in 50..250) {
                darkOuter
            } else if (x in 125..275 && y in 115..185 && (y - 115) % 16 < 5) {
                halo
            } else {
                gray
            }
        }
        val block = TranslationBlock(
            text = "I'M A HUGE FAN OF THE SCREENWRITER!",
            width = 160f,
            height = 80f,
            x = 120f,
            y = 110f,
            symHeight = 16f,
            symWidth = 10f,
            angle = 0f,
            balloonDetected = true,
        )
        val analyzer = SpeechBubbleAnalyzer(bmp, w, h, listOf(TranslationRegion(120f, 110f, 160f, 80f)))
        val res = analyzer.analyze(block)
        assertNotNull(res.backgroundColor)
        val bg = res.backgroundColor!!
        val lum = (Color.red(bg) * 299 + Color.green(bg) * 587 + Color.blue(bg) * 114) / 1000
        assertTrue(
            lum in 205..232,
            "Expected gray balloon bg (~220), got lum=$lum (#${Integer.toHexString(bg)})",
        )
    }

    @Test
    fun twoDotOcrEllipsisNormalizedEvenWhenSourceHasTwoDots() {
        assertEquals(
            "O QUE...?",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("WHAT..?", "O QUE..?", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "DA NOITE PARA O DIA...",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("OVERNIGHT..", "DA NOITE PARA O DIA..", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "../foo/bar",
            ChapterTranslator.fixPantingAndEllipsisArtifacts("path", "../foo/bar", TextTranslatorLanguage.PORTUGUESE),
        )
    }

    @Test
    fun connectedHexagonContourNeverCollapsesNarrowerThanSourceText() {
        val w = 720
        val h = 750
        val darkOuter = 0xFF525252.toInt()
        val whiteFill = 0xFFEFF3FF.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            // Upper-left lobe (x=80..410, y=180..440) + lower-right hexagon (x=230..570, y=420..650)
            val inUpper = x in 80..410 && y in 180..440
            val inLower = x in 230..570 && y in 420..650
            if (inUpper || inLower) whiteFill else darkOuter
        }
        val peerRegion = TranslationRegion(90f, 250f, 300f, 110f)
        val ownRegion = TranslationRegion(255f, 456f, 297f, 167f)
        val block = TranslationBlock(
            text = "THE REALITY OF HOW SOMEONE WHO ONCE SHARED THE SAME DREAM AS YOU MANAGED TO REACH THE TOP.",
            width = ownRegion.width,
            height = ownRegion.height,
            x = ownRegion.x,
            y = ownRegion.y,
            symHeight = 27.6f,
            symWidth = 20.3f,
            angle = 0f,
            balloonDetected = true,
            sourceRegions = listOf(
                TranslationRegion(313f, 456f, 182f, 28f),
                TranslationRegion(277f, 484f, 253f, 27f),
                TranslationRegion(269f, 512f, 269f, 27f),
                TranslationRegion(255f, 539f, 297f, 29f),
                TranslationRegion(277f, 567f, 251f, 28f),
                TranslationRegion(290f, 594f, 227f, 29f),
            ),
        )
        val analyzer = SpeechBubbleAnalyzer(bmp, w, h, listOf(peerRegion, ownRegion))
        val res = analyzer.analyze(block)
        assertTrue(res.contourLeftFractions.size >= 3)
        val midSpans = (6..18).map { i ->
            res.contourRightFractions[i] - res.contourLeftFractions[i]
        }
        val minMidSpan = midSpans.minOrNull() ?: 0f
        assertTrue(
            minMidSpan >= 0.75f,
            "Expected connected hexagon contour middle span >= 0.75, got $minMidSpan (spans=$midSpans)",
        )
    }

    @Test
    fun diagonalFigure8DoubleOvalDetectedAsPinchBarrierWhileSingleOvalStaysMerged() {
        val w = 720
        val h = 600
        val darkOuter = 0xFF525252.toInt()
        val whiteFill = 0xFFFFFFFF.toInt()
        // Replicate 025.jpg staggered double ovals (upper cx=460, cy=180, rx=240, ry=105; lower cx=310, cy=395, rx=240, ry=105)
        val fig8Bmp = mockBitmap(w, h) { x, y ->
            val d1 = ((x - 460f) / 240f) * ((x - 460f) / 240f) + ((y - 180f) / 105f) * ((y - 180f) / 105f)
            val d2 = ((x - 310f) / 240f) * ((x - 310f) / 240f) + ((y - 395f) / 105f) * ((y - 395f) / 105f)
            if (d1 <= 1f || d2 <= 1f) whiteFill else darkOuter
        }
        val upper = TranslationBlock(
            text = "...SHE WAS SO SHY AND LACKED THE TALENT TO KEEP UP WITH OTHERS.",
            x = 240f, y = 120f, width = 440f, height = 110f, symHeight = 30f, symWidth = 20f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val lower = TranslationBlock(
            text = "I WAS SO CURIOUS HOW HER POPULARITY SKYROCKETED SEEMINGLY OVERNIGHT..",
            x = 90f, y = 340f, width = 440f, height = 110f, symHeight = 30f, symWidth = 20f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val fig8Detector = PanelBarrierDetector(
            fig8Bmp, w, h,
            listOf(
                TranslationRegion(upper.x, upper.y, upper.width, upper.height),
                TranslationRegion(lower.x, lower.y, lower.width, lower.height),
            ),
        )
        assertTrue(
            fig8Detector.hasBarrierBetween(upper, lower),
            "Expected diagonal figure-8 double oval to be detected as a pinch barrier",
        )

        // Single convex white oval with 2 stacked lines MUST stay merged (no barrier)
        val singleBmp = mockBitmap(w, h) { x, y ->
            val d = ((x - 360f) / 270f) * ((x - 360f) / 270f) + ((y - 280f) / 200f) * ((y - 280f) / 200f)
            if (d <= 1f) whiteFill else darkOuter
        }
        val line1 = TranslationBlock(
            text = "HELLO THERE.",
            x = 220f, y = 190f, width = 280f, height = 45f, symHeight = 30f, symWidth = 20f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val line2 = TranslationBlock(
            text = "HOW ARE YOU?",
            x = 210f, y = 265f, width = 300f, height = 45f, symHeight = 30f, symWidth = 20f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val singleDetector = PanelBarrierDetector(
            singleBmp, w, h,
            listOf(
                TranslationRegion(line1.x, line1.y, line1.width, line1.height),
                TranslationRegion(line2.x, line2.y, line2.width, line2.height),
            ),
        )
        assertFalse(
            singleDetector.hasBarrierBetween(line1, line2),
            "Expected single convex oval with 2 stacked lines to stay merged",
        )
    }

    @Test
    fun sideBySideConnectedDoubleBalloonColumnsStaySeparateAndDehyphenate() {
        val sharedKey = listOf("page|9")
        val leftCol = TranslationBlock(
            text = "I FIGURED",
            x = 841f, y = 1292f, width = 134f, height = 32f, symHeight = 28f, symWidth = 18f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey,
        )
        val leftCol2 = TranslationBlock(
            text = "AFTER YES-",
            x = 839f, y = 1320f, width = 137f, height = 28f, symHeight = 28f, symWidth = 18f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey,
        )
        val leftCol3 = TranslationBlock(
            text = "TERDAY..",
            x = 848f, y = 1346f, width = 122f, height = 33f, symHeight = 28f, symWidth = 18f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey,
        )
        val rightCol = TranslationBlock(
            text = "THAT YOU",
            x = 1005f, y = 1282f, width = 119f, height = 27f, symHeight = 28f, symWidth = 18f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey,
        )
        val rightCol2 = TranslationBlock(
            text = "ACTUALLY CAME TO TALK TO ME.",
            x = 1007f, y = 1308f, width = 115f, height = 110f, symHeight = 28f, symWidth = 18f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey,
        )
        val grouped = TranslationBlockGrouper.group(listOf(leftCol, leftCol2, leftCol3, rightCol, rightCol2), readingOrderMode = 2)
        assertEquals(2, grouped.size, "Expected side-by-side double-balloon columns to stay separate, got ${grouped.map { it.text }}")
        assertTrue(grouped.any { it.text.contains("YESTERDAY..") }, "Expected de-hyphenated YESTERDAY.., got ${grouped.map { it.text }}")
        assertTrue(grouped.any { it.text.contains("THAT YOU ACTUALLY CAME TO TALK TO ME.") })

        // Verify hyphenation rules: ORGANIZA- + TION. -> ORGANIZATION., THIRTY- + EIGHT -> THIRTY-EIGHT, HORI- + SAN -> HORI-SAN
        fun stacked(a: String, b: String) = TranslationBlockGrouper.group(
            listOf(
                TranslationBlock(text = a, x = 100f, y = 100f, width = 160f, height = 28f, symHeight = 24f, symWidth = 16f, angle = 0f, balloonDetected = true),
                TranslationBlock(text = b, x = 100f, y = 130f, width = 160f, height = 28f, symHeight = 24f, symWidth = 16f, angle = 0f, balloonDetected = true),
            ),
            readingOrderMode = 2,
        ).single().text
        assertEquals("ORGANIZATION.", stacked("ORGANIZA-", "TION."))
        assertEquals("THIRTY-EIGHT", stacked("THIRTY-", "EIGHT"))
        assertEquals("HORI-SAN", stacked("HORI-", "SAN"))

        // Same-line two-word split inside the same balloon still merges cleanly
        val sharedOne = listOf("page|1")
        val sameBalloonLayout = TranslationRegion(90f, 90f, 200f, 50f)
        val sameLine = TranslationBlockGrouper.group(
            listOf(
                TranslationBlock(text = "HELLO", x = 100f, y = 100f, width = 80f, height = 28f, symHeight = 24f, symWidth = 14f, angle = 0f, balloonDetected = true, layoutRegion = sameBalloonLayout, balloonInstanceKeys = sharedOne),
                TranslationBlock(text = "WORLD", x = 195f, y = 100f, width = 80f, height = 28f, symHeight = 24f, symWidth = 14f, angle = 0f, balloonDetected = true, layoutRegion = sameBalloonLayout, balloonInstanceKeys = sharedOne),
            ),
            readingOrderMode = 2,
        )
        assertEquals(1, sameLine.size)
        assertEquals("HELLO WORLD", sameLine.single().text)
    }

    @Test
    fun giantDarkSfxFragmentSplitsFromSmallWhiteBalloonFragment() {
        val w = 900
        val h = 500
        val darkSfxBg = 0xFF000400.toInt()
        val whiteBg = 0xFFFFFFFF.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            if (x in 180..360 && y in 60..170) whiteBg else darkSfxBg
        }
        val frags = listOf(
            OcrTextFragment(text = "PSSHAH", x = 299f, y = 60f, width = 431f, height = 249f, symbolWidth = 60f, symbolHeight = 140f, angle = 0f),
            OcrTextFragment(text = "BUT THIS", x = 212f, y = 86f, width = 103f, height = 23f, symbolWidth = 12f, symbolHeight = 20f, angle = 0f),
            OcrTextFragment(text = "PLACE...", x = 215f, y = 109f, width = 93f, height = 25f, symbolWidth = 12f, symbolHeight = 20f, angle = 0f),
        )
        val merged = OcrTextBlock(
            text = "PSSHAH BUT THIS PLACE...",
            x = 212f, y = 60f, width = 518f, height = 249f, symbolWidth = 20f, symbolHeight = 60f, angle = 0f,
            fragments = frags,
        )
        val split = BalloonPinchFragmentSplitter.splitBlocks(listOf(merged), bmp, w, h)
        assertEquals(2, split.size, "Expected dark giant SFX to split from small white speech balloon, got ${split.map { it.text }}")
        assertTrue(split.any { it.text == "PSSHAH" })
        assertTrue(split.any { it.text.contains("BUT THIS") && it.text.contains("PLACE...") })
    }

    @Test
    fun balloonInteriorInkRescuerDoesNotAbortOnBoldItalicStrokes() {
        val w = 400
        val h = 360
        val darkOuter = 0xFF202020.toInt()
        val whiteFill = 0xFFFFFFFF.toInt()
        val blackInk = 0xFF000000.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            val inBalloon = x in 70..330 && y in 60..280
            // 5px thick bold italic glyph strokes sitting above the known block (y=110..135)
            val inBoldStroke = y in 110..135 && ((x in 115..120) || (x in 140..145) || (x in 165..170) || (x in 195..200) || (x in 225..230))
            when {
                !inBalloon -> darkOuter
                inBoldStroke -> blackInk
                else -> whiteFill
            }
        }
        val known = TranslationBlock(
            text = "NOBODY AROUND!",
            x = 120f, y = 165f, width = 160f, height = 60f, symHeight = 24f, symWidth = 14f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val bands = BalloonInteriorInkRescuer.findUncoveredInteriorBands(bmp, w, h, listOf(known))
        assertTrue(bands.isNotEmpty(), "Expected bold uncovered glyph strokes above balloon text to be detected as an uncovered band")
    }

    @Test
    fun rpgRankAndMorningGreetingNormalizationPreventsMtHallucinations() {
        assertEquals("AN Rank E ESSENCE STONE.", ChapterTranslator.normalizeRpgRanksForMt("AN E-RANK ESSENCE STONE."))
        assertEquals("Class S HUNTER", ChapterTranslator.normalizeRpgRanksForMt("S-CLASS HUNTER"))
        assertEquals(
            "DEPOIS DE TUDO ISSO, UMA PEDRA ESSENCIAL DE RANK E.",
            ChapterTranslator.fixPantingAndEllipsisArtifacts(
                "AFTER ALL THIS, ALL I GOT WAS AN E-RANK ESSENCE STONE.",
                "DEPOIS DE TUDO ISSO, UMA PEDRA ESSENCIAL DE NÍVEL ELETRÔNICO.",
                TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertEquals(
            "BOM DIA, HORI!",
            ChapterTranslator.fixPantingAndEllipsisArtifacts(
                "MORNING, HORI!",
                "MANHÃ, HORI!",
                TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun panelBarrierDetectorEarlyExitsDistantBlocks() {
        val w = 720
        val h = 1400
        val whiteFill = 0xFFFFFFFF.toInt()
        val bmp = mockBitmap(w, h) { _, _ -> whiteFill }
        val topBlk = TranslationBlock(
            text = "TOP.",
            x = 100f, y = 80f, width = 120f, height = 40f, symHeight = 20f, symWidth = 14f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val farBotBlk = TranslationBlock(
            text = "BOTTOM.",
            x = 100f, y = 1180f, width = 120f, height = 40f, symHeight = 20f, symWidth = 14f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val det = PanelBarrierDetector(bmp, w, h)
        assertFalse(det.hasBarrierBetween(topBlk, farBotBlk))
    }

    @Test
    fun deduplicatePrefersConfirmedBalloonOverGiantNonBalloonSfxComposite() {
        val balloonSources = listOf(
            TranslationRegion(212f, 86f, 103f, 23f),
            TranslationRegion(215f, 109f, 93f, 25f),
        )
        val confirmedBalloon = TranslationBlock(
            text = "BUT THIS PLACE...",
            translation = "MAS ESSE LUGAR...",
            x = 212f, y = 86f, width = 103f, height = 48f, symHeight = 20f, symWidth = 12f, angle = 0f,
            backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true,
            sourceRegions = balloonSources,
            layoutRegion = TranslationRegion(190f, 60f, 150f, 100f),
        )
        val giantSfxComposite = TranslationBlock(
            text = "PSSHAH BUT THIS PLACE...",
            translation = "Psshah, mas esse lugar...",
            x = 299f, y = 60f, width = 431f, height = 249f, symHeight = 172f, symWidth = 67f, angle = 0f,
            backgroundColor = 0xFF000400.toInt(), balloonDetected = false,
            sourceRegions = listOf(TranslationRegion(299f, 60f, 431f, 249f)) + balloonSources,
            layoutRegion = TranslationRegion(150f, 0f, 728f, 391f),
        )
        val deduped = ChapterTranslator.deduplicateSameBalloonBlocks(listOf(giantSfxComposite, confirmedBalloon))
        assertEquals(1, deduped.size, "Expected confirmed balloon to replace giant non-balloon SFX composite")
        assertTrue(deduped.single().balloonDetected)
        assertEquals("BUT THIS PLACE...", deduped.single().text)
        assertEquals(balloonSources, deduped.single().sourceRegions)
    }

    @Test
    fun kissingSideBySideColumnsStaySeparateAndDehyphenateOrganization() {
        val sharedKey = listOf("page|10")
        val rightCol = listOf(
            TranslationBlock(text = "BUT WHEN", x = 835f, y = 117f, width = 115f, height = 31f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "SEE", x = 875f, y = 139f, width = 53f, height = 30f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "I", x = 856f, y = 143f, width = 23f, height = 23f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "UPSTARTS", x = 831f, y = 159f, width = 117f, height = 32f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "LIKE", x = 861f, y = 184f, width = 59f, height = 26f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "THIS..", x = 853f, y = 199f, width = 75f, height = 37f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
        )
        val leftCol = listOf(
            TranslationBlock(text = "DO WORRY", x = 697f, y = 134f, width = 126f, height = 28f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "ABOUT YOUR", x = 692f, y = 157f, width = 141f, height = 28f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "ORGANIZA-", x = 698f, y = 180f, width = 125f, height = 24f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
            TranslationBlock(text = "TION.", x = 729f, y = 200f, width = 62f, height = 28f, symHeight = 28.6f, symWidth = 15.3f, angle = 0f, backgroundColor = 0xFFFFFFFF.toInt(), balloonDetected = true, balloonInstanceKeys = sharedKey),
        )
        val grouped = TranslationBlockGrouper.group(rightCol + leftCol, readingOrderMode = 2)
        assertEquals(2, grouped.size, "Expected kissing side-by-side columns to stay separate, got ${grouped.map { it.text }}")
        assertTrue(grouped.any { it.text.contains("ORGANIZATION.") }, "Expected de-hyphenated ORGANIZATION., got ${grouped.map { it.text }}")
        assertTrue(grouped.any { it.text.contains("BUT WHEN") && it.text.contains("UPSTARTS") })
    }

    @Test
    fun balloonInteriorInkRescuerHandlesOpenPageEdgeBalloons() {
        val w = 400
        val h = 360
        val darkOuter = 0xFF202020.toInt()
        val whiteFill = 0xFFFFFFFF.toInt()
        val blackInk = 0xFF000000.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            // Left wall at x=180, RIGHT side open straight to x=w-1 (page-edge bleeding balloon)
            val inBalloon = x >= 180 && y in 60..280
            val inBoldStroke = y in 110..135 && ((x in 230..235) || (x in 255..260) || (x in 280..285) || (x in 305..310))
            when {
                !inBalloon -> darkOuter
                inBoldStroke -> blackInk
                else -> whiteFill
            }
        }
        val known = TranslationBlock(
            text = "NOBODY AROUND!",
            x = 240f, y = 165f, width = 130f, height = 60f, symHeight = 24f, symWidth = 14f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val bands = BalloonInteriorInkRescuer.findUncoveredInteriorBands(bmp, w, h, listOf(known))
        assertTrue(bands.isNotEmpty(), "Expected open page-edge balloon with real left wall to detect uncovered ink band")
    }

    @Test
    fun solidDarkBubbleErasureEnabledForBlackContouredBalloonsOnly() {
        assertTrue(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(true, false, 0xFF000000.toInt()))
        assertTrue(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(true, false, 0xFF1A1A1A.toInt()))
        assertFalse(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(true, false, 0xFFDEDFDE.toInt()))
        assertFalse(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(true, false, 0xFFFFFFFF.toInt()))
        assertFalse(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(false, false, 0xFF000000.toInt()))
        assertFalse(TranslatedPageRenderer.shouldUseSolidDarkBubbleErasure(true, true, 0xFF000000.toInt()))
    }

    @Test
    fun panelBarrierDetectorReusesSharedPixelsWithoutReallocating() {
        val w = 300
        val h = 300
        val darkOuter = 0xFF202020.toInt()
        val whiteFill = 0xFFFFFFFF.toInt()
        val bmp = mockBitmap(w, h) { x, y ->
            if (x in 30..270 && y in 30..270 && y !in 145..155) whiteFill else darkOuter
        }
        val a = TranslationBlock(
            text = "TOP.",
            x = 80f, y = 70f, width = 140f, height = 40f, symHeight = 20f, symWidth = 12f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val b = TranslationBlock(
            text = "BOT.",
            x = 80f, y = 190f, width = 140f, height = 40f, symHeight = 20f, symWidth = 12f, angle = 0f,
            backgroundColor = whiteFill, balloonDetected = true,
        )
        val analyzer = SpeechBubbleAnalyzer(bmp, w, h, listOf(TranslationRegion(a.x, a.y, a.width, a.height), TranslationRegion(b.x, b.y, b.width, b.height)))
        val standalone = PanelBarrierDetector(bmp, w, h)
        val shared = PanelBarrierDetector(bmp, w, h, sharedPixels = analyzer.sharedPixels)
        assertEquals(standalone.hasBarrierBetween(a, b), shared.hasBarrierBetween(a, b))
        assertTrue(shared.hasBarrierBetween(a, b))
    }

    @Test
    fun tatImpactSfxClassifiedAsSfx() {
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("TAT"))
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("tat"))
    }

    private fun mockBitmap(w: Int, h: Int, pixel: (Int, Int) -> Int): Bitmap = mockk<Bitmap> {
        every { width } returns w
        every { height } returns h
        every { isRecycled } returns false
        every { getPixel(any(), any()) } answers { pixel(firstArg(), secondArg()) }
        every { getPixels(any(), any(), any(), any(), any(), any(), any()) } answers {
            val out = firstArg<IntArray>()
            val offset = secondArg<Int>()
            val stride = thirdArg<Int>()
            val x0 = arg<Int>(3)
            val y0 = arg<Int>(4)
            val bw = arg<Int>(5)
            val bh = arg<Int>(6)
            for (row in 0 until bh) {
                for (col in 0 until bw) {
                    out[offset + row * stride + col] = pixel(x0 + col, y0 + row)
                }
            }
        }
    }.also {
        bitmaps += it
        excludeRecords {
            it.width
            it.height
            it.isRecycled
            it.getPixel(any(), any())
            it.getPixels(any(), any(), any(), any(), any(), any(), any())
        }
    }
}
