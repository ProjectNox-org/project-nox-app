package eu.kanade.translation

import android.graphics.Bitmap
import android.graphics.Color
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.recognizer.BalloonPinchFragmentSplitter
import eu.kanade.translation.recognizer.MlKitOcrEngine
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.OcrTextFragment
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.postEditMachineTranslation
import io.mockk.every
import io.mockk.excludeRecords
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OcrRootCauseFixesTest {

    @BeforeEach
    fun setUpAndroidColors() {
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
    fun tearDownAndroidColors() {
        unmockkStatic(Color::class)
    }

    @Test
    fun `normalizeRecognizedEnglishText splits glued webtoon caps without corrupting normal words`() {
        assertEquals(
            "HE SAID IT WAS KIM YUWON'S REQUEST.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("HESAIDIT WASKIMYUWON'S REQUEST."),
        )
        assertEquals(
            "I HAVE THE MATERIALS, SO I PLAN TO VISIT.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("I HAVE THE MATERIALS, SOI PLAN TO VISIT."),
        )
        assertEquals(
            "I CONTACTED YOU BECAUSE DO WE HAVE MUST CHECK FORENSIC SERVICES.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("ICONTACTED YOU BECAUSE DO WEHAVE MLIST CHECK FORENSICSERVICES."),
        )
        assertEquals(
            "WE SHOULD SIMPLY RELEASE THEM.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("WE SHOULDSIMPLY RELEASETHEM."),
        )

        val validWords = listOf(
            "BLACKSMITH",
            "HEPHAESTUS",
            "SOMEONE",
            "SOMETHING",
            "HERCULES",
            "WITHOUT",
            "WITHIN",
            "BECAUSE",
            "WHATEVER",
            "THEMSELVES",
            "EVERYTHING",
            "NOTHING",
            "FOREVER",
            "BEFORE",
            "HOWEVER",
            "WASHER",
            "WASTE",
            "FOREST",
            "FORMER",
            "FORENSIC",
        )
        for (word in validWords) {
            assertEquals(word, MlKitOcrEngine.normalizeRecognizedEnglishText(word), "Must not split $word")
        }
    }

    @Test
    fun `watermark filter catches scanlator and credits banners cleanly`() {
        listOf(
            "READ THIS CHAPTER AT",
            "for faster updates.",
            "Read on FLAMECOMICS.COM",
            "SUPPORT& JOIN",
            "CLEANER/REDRAWER Aki",
            "CHAPTER: Side Story Please Support the Mangaka By buying the Official Version",
            "D&C WEBTOON @,02021/D&CMEDIA",
        ).forEach { banner ->
            assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit(banner), "Expected credit/banner filtered: $banner")
        }
        assertFalse(TranslationRecoveryPolicy.isWatermarkOrCredit("WHAT IS THIS?"))
        assertFalse(TranslationRecoveryPolicy.isWatermarkOrCredit("DO YOU REALLY THINK THEY'D CARE ABOUT YOU?"))
    }

    @Test
    fun `normalizeRecognizedEnglishText rejoins PaddleOCR split uppercase fragments without merging valid pairs`() {
        assertEquals(
            "HELPING\nOTHER\nPEOPLE...",
            MlKitOcrEngine.normalizeRecognizedEnglishText("HELPING\nOT H E R\nPE OP L E..."),
        )
        assertEquals(
            "HEE HEE HEE.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("HEE HEE HE E."),
        )
        assertEquals(
            "SERVES\nYA\nRIGHT!",
            MlKitOcrEngine.normalizeRecognizedEnglishText("SERVES SE RVE S\nYA\nRI GH T!"),
        )
        assertEquals(
            ".. THEY'RE\nALL\nDEAD.",
            MlKitOcrEngine.normalizeRecognizedEnglishText(".. TH EY'RE\nALL\nDE AD."),
        )
        assertEquals(
            "THERE'S\nNO GOING BACK TO BEING HUMAN.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("THERE'S\nN O G OIN G BACK TO BEING HUMAN."),
        )
        assertEquals(
            "NO THIS\nIS WRONG.\nI MEAN.",
            MlKitOcrEngine.normalizeRecognizedEnglishText("NO THIS\nIS WR O NG.\nI M E AN."),
        )
        // Ensure valid short English word pairs are NEVER glued together
        for (phrase in listOf("I AM", "IN A", "TO BE", "GO ON", "SO I", "HE IS", "NOT FOR", "NO WAY", "OF MY")) {
            assertEquals(phrase, MlKitOcrEngine.normalizeRecognizedEnglishText(phrase), "Must not glue $phrase")
        }
        // Extra scanlator banners caught in real manga/manhwa audit
        listOf(
            "READ AT EN-THUNDERSCANS.COM",
            "READER THATDOES NOT SUPPORT OURWEBSITEHASBEENDETECTED!",
            "TO SUPPORT US IN CONTINUING TO PUBLISH THUNDERSCANS TEAM",
            "demonicscans.org",
            "lagoonscans",
        ).forEach { banner ->
            assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit(banner), "Expected banner filtered: $banner")
        }
    }

    @Test
    fun `solid dark bubble erasure never triggers on loose text over scenery`() {
        val renderer = eu.kanade.translation.presentation.TranslatedPageRenderer
        assertFalse(renderer.shouldUseSolidDarkBubbleErasure(balloonDetected = false, layoutCustomized = false, backgroundColor = Color.rgb(12, 14, 20)))
        assertTrue(renderer.shouldUseSolidDarkBubbleErasure(balloonDetected = true, layoutCustomized = false, backgroundColor = Color.rgb(12, 14, 20)))
        assertFalse(renderer.shouldUseSolidDarkBubbleErasure(balloonDetected = true, layoutCustomized = true, backgroundColor = Color.rgb(12, 14, 20)))
        assertTrue(renderer.shouldUseSolidWhiteBubbleErasure(balloonDetected = true, layoutCustomized = false, backgroundColor = Color.rgb(252, 252, 252)))
        assertFalse(renderer.shouldUseSolidWhiteBubbleErasure(balloonDetected = false, layoutCustomized = false, backgroundColor = Color.rgb(252, 252, 252)))
    }

    @Test
    fun `expressive interjections are not dropped as sfx while true onomatopoeia remain sfx`() {
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("WOWWW!!!"))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("NOOOO!!"))
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("BANG"))
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("BOOOOM!!!"))
    }

    @Test
    fun `postEdit preserves standalone vocative proper names such as LEO`() {
        assertEquals(
            "LEO!",
            postEditMachineTranslation("LEO!", "LEÃO!", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Leo!",
            postEditMachineTranslation("Leo!", "Leão!", TextTranslatorLanguage.PORTUGUESE),
        )
    }

    @Test
    fun `pinch splitter separates figure-8 double balloons even with dbnetCleanupMask present`() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        fun inEllipse(px: Float, py: Float, cx: Float, cy: Float, rx: Float, ry: Float): Boolean {
            val dx = (px - cx) / rx
            val dy = (py - cy) / ry
            return dx * dx + dy * dy <= 1f
        }
        val bmp = mockk<Bitmap>(relaxed = true) {
            every { width } returns 400
            every { height } returns 500
            every { isRecycled } returns false
            every { getPixel(any(), any()) } answers {
                val x = firstArg<Int>().toFloat()
                val y = secondArg<Int>().toFloat()
                val inTop = inEllipse(x, y, 150f, 125f, 105f, 90f)
                val inBot = inEllipse(x, y, 250f, 345f, 105f, 100f)
                if (inTop || inBot) white else black
            }
        }
        excludeRecords { bmp.getPixel(any(), any()) }

        val mask = mockk<DbnetCleanupMask>(relaxed = true)
        val block = OcrTextBlock(
            text = "TOP LOBE DONE.\nBOTTOM LOBE NEXT.",
            x = 75f,
            y = 100f,
            width = 250f,
            height = 280f,
            symbolWidth = 14f,
            symbolHeight = 20f,
            angle = 0f,
            dbnetCleanupMask = mask,
            fragments = listOf(
                OcrTextFragment("TOP LOBE DONE.", 75f, 100f, 150f, 30f, 14f, 20f, 0f),
                OcrTextFragment("BOTTOM LOBE NEXT.", 175f, 330f, 150f, 30f, 14f, 20f, 0f),
            ),
        )
        val split = BalloonPinchFragmentSplitter.splitBlocks(listOf(block), bmp, 400, 500)
        assertEquals(2, split.size)
    }
}
