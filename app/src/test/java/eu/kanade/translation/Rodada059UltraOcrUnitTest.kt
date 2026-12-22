package eu.kanade.translation

import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.presentation.TranslationScriptHelper
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.GoogleWebDictTranslator
import eu.kanade.translation.translator.MLKitTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.googleTranslateCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class Rodada059UltraOcrUnitTest {

    @Test
    fun `zh-tw casing normalization never falls back to pt`() {
        assertEquals(TextTranslatorLanguage.CHINESETRAD, TextTranslatorLanguage.fromCode("zh-tw"))
        assertEquals(TextTranslatorLanguage.CHINESETRAD, TextTranslatorLanguage.fromCode("zh-TW"))
        assertEquals(TextTranslatorLanguage.CHINESETRAD, TextTranslatorLanguage.fromCode("zh-Hant"))
        assertEquals(TextTranslatorLanguage.CHINESETRAD, TextTranslatorLanguage.fromCode("zh_HK"))
        assertEquals("zh-TW", TextTranslatorLanguage.CHINESETRAD.googleTranslateCode())
        assertEquals(TextTranslatorLanguage.CHINESESIM, TextTranslatorLanguage.fromCode("zh-CN"))
        assertEquals("zh-CN", TextTranslatorLanguage.CHINESESIM.googleTranslateCode())
        assertEquals(TextTranslatorLanguage.PORTUGUESE, TextTranslatorLanguage.fromCode("pt-br"))
        assertEquals(TextTranslatorLanguage.PORTUGUESE, TextTranslatorLanguage.fromCode("pt-BR"))
        assertEquals("pt", TextTranslatorLanguage.PORTUGUESE.googleTranslateCode())
        assertEquals(
            "zh-TW",
            NovelTranslator.resolveTargetLanguageCodeFromConfig("zh-tw", Locale.US, "pt"),
        )
    }

    @Test
    fun `google web dict dj1 json parser joins all translated sentences`() {
        val body = """{"sentences":[{"trans":"Olá, "},{"trans":"caçador!"}],"src":"en"}"""
        assertEquals("Olá, caçador!", GoogleWebDictTranslator.parseDj1Json(body))
    }

    @Test
    fun `all 5 new ppocrv5 packs carry valid sha256 and sizes`() {
        val packs = listOf(
            OcrModelManager.HINDI_PPOCRV5_ASSETS,
            OcrModelManager.THAI_PPOCRV5_ASSETS,
            OcrModelManager.GREEK_PPOCRV5_ASSETS,
            OcrModelManager.TAMIL_PPOCRV5_ASSETS,
            OcrModelManager.TELUGU_PPOCRV5_ASSETS,
        )
        packs.forEach { assets ->
            assertEquals(2, assets.size)
            assets.forEach { asset ->
                assertTrue(asset.size > 0L)
                assertEquals(64, asset.sha256.length)
                assertTrue(
                    asset.url.startsWith("https://huggingface.co/monkt/paddleocr-onnx/") ||
                        asset.url.startsWith("https://huggingface.co/PaddlePaddle/"),
                )
            }
        }
    }

    @Test
    fun `origin language catalog includes 56 verified languages with script flags`() {
        assertEquals(56, TextRecognizerLanguage.entries.size)
        assertTrue(TextRecognizerLanguage.HINDI.isDevanagariScript)
        assertTrue(TextRecognizerLanguage.MARATHI.isDevanagariScript)
        assertTrue(TextRecognizerLanguage.NEPALI.isDevanagariScript)
        assertTrue(TextRecognizerLanguage.THAI.isThaiScript)
        assertTrue(TextRecognizerLanguage.GREEK.isGreekScript)
        assertTrue(TextRecognizerLanguage.TAMIL.isTamilScript)
        assertTrue(TextRecognizerLanguage.TELUGU.isTeluguScript)
        assertTrue(TextRecognizerLanguage.HEBREW.isHebrewScript)
        assertTrue(TextRecognizerLanguage.BENGALI.isBengaliScript)
        assertFalse(TextRecognizerLanguage.THAI.isLatinScript)
        assertTrue(TranslationScriptHelper.containsDevanagari("नमस्ते"))
        assertTrue(TranslationScriptHelper.containsThai("สวัสดี"))
        assertTrue(TranslationScriptHelper.containsGreek("Γειά σου"))
        assertTrue(TranslationScriptHelper.containsTamilOrTelugu("வணக்கம்"))
    }

    @Test
    fun `rpg system window detector identifies blue hud frames and status keywords`() {
        assertTrue(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "[Quest] Defeat 10 goblins (HP: 120)",
                overlayColor = 0xFF1F4D8F.toInt(),
                isCaptionBox = true,
                hasUniformRectContour = true,
                isConfirmedBalloon = true,
            ),
        )
        assertTrue(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "Status window",
                overlayColor = 0xFF1A5A9E.toInt(),
                isCaptionBox = true,
                hasUniformRectContour = true,
                isConfirmedBalloon = false,
            ),
        )
        assertFalse(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "What are you doing here?",
                overlayColor = 0xFFFFFFFF.toInt(),
                isCaptionBox = false,
                hasUniformRectContour = false,
                isConfirmedBalloon = true,
            ),
        )
        assertNotNull(TranslationBlock.REGION_TYPE_SYSTEM)
    }

    @Test
    fun `cross-panel giant composite parent box is suppressed when containing distinct children`() {
        val parent = TranslationBlock(
            text = "STOP CREAK AXEL MOVE",
            translation = "PARAR CREAK AXEL MOVER",
            x = 10f,
            y = 10f,
            width = 400f,
            height = 500f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
        )
        val c1 = TranslationBlock(
            text = "STOP!",
            translation = "PARE!",
            x = 30f,
            y = 40f,
            width = 120f,
            height = 80f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
        )
        val c2 = TranslationBlock(
            text = "AXEL!",
            translation = "AXEL!",
            x = 220f,
            y = 320f,
            width = 140f,
            height = 90f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
        )
        val deduped = ChapterTranslator.deduplicateSameBalloonBlocks(listOf(parent, c1, c2))
        assertEquals(2, deduped.size)
        assertTrue(deduped.none { it.text == parent.text })
    }

    @Test
    fun `mlkit all-caps normalizer converts shouted blocks while keeping mixed case intact`() {
        assertEquals(
            "Then it really sucks!",
            MLKitTranslator.normalizeAllCapsForOfflineMt("THEN IT REALLY SUCKS!"),
        )
        assertEquals(
            "This...",
            MLKitTranslator.normalizeAllCapsForOfflineMt("THIS..."),
        )
        assertEquals(
            "I'm ready! I'll go now.",
            MLKitTranslator.normalizeAllCapsForOfflineMt("I'M READY! I'LL GO NOW."),
        )
        assertEquals(
            "Wait, John is here!",
            MLKitTranslator.normalizeAllCapsForOfflineMt("Wait, John is here!"),
        )
        assertEquals(
            "OK",
            MLKitTranslator.normalizeAllCapsForOfflineMt("OK"),
        )
    }

    @Test
    fun `non-balloon grouper rejects wide horizontal merges across empty gaps`() {
        val left = TranslationBlock(
            text = "RIGHT?",
            translation = "NÃO É?",
            x = 50f,
            y = 400f,
            width = 110f,
            height = 40f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
        )
        val right = TranslationBlock(
            text = "JUST LIKE ME",
            translation = "ASSIM COMO EU",
            x = 260f,
            y = 404f,
            width = 160f,
            height = 40f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
        )
        val grouped = TranslationBlockGrouper.group(listOf(left, right))
        assertEquals(2, grouped.size)
    }
}
