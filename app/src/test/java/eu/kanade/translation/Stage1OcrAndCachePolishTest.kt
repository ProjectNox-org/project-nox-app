package eu.kanade.translation

import eu.kanade.translation.live.LiveTranslationInFlightRegistry
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationPageFontNormalizer
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationQualityGuard
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Stage1OcrAndCachePolishTest {

    @Test
    fun `stepped rectangular narration boxes are never merged into one mega block`() {
        val upperBox = TranslationBlock(
            text = "ASK ANY STUDENT OUT THERE...",
            x = 40f,
            y = 100f,
            width = 360f,
            height = 70f,
            symHeight = 22f,
            symWidth = 14f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xFFFFFFFF.toInt(),
            regionType = TranslationBlock.REGION_TYPE_CAPTION,
            layoutRegion = TranslationRegion(30f, 90f, 380f, 90f),
        )
        val lowerBox = TranslationBlock(
            text = "...WHAT THEY WANT TO BE WHEN THEY GROW UP,",
            x = 240f,
            y = 200f,
            width = 410f,
            height = 70f,
            symHeight = 22f,
            symWidth = 14f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xFFFFFFFF.toInt(),
            regionType = TranslationBlock.REGION_TYPE_CAPTION,
            layoutRegion = TranslationRegion(230f, 190f, 430f, 90f),
        )

        val grouped = TranslationBlockGrouper.group(listOf(upperBox, lowerBox), strict = true)
        assertEquals(2, grouped.size, "Stepped caption boxes must stay separate to avoid leaking into dark borders")
    }

    @Test
    fun `diagonal connected lobes keep distinct groups even when upper lobe sentence is open ended`() {
        val topLeftLobe = TranslationBlock(
            text = "UNDERSTANDABLY SO NOW THAT HADES TURNED DOWN",
            x = 50f,
            y = 80f,
            width = 250f,
            height = 110f,
            symHeight = 20f,
            symWidth = 12f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xFFFFFFFF.toInt(),
            layoutRegion = TranslationRegion(35f, 60f, 280f, 150f),
        )
        val bottomRightLobe = TranslationBlock(
            text = "THEY DO NOT SEE OLYMPUS AS AN ALLY.",
            x = 290f,
            y = 240f,
            width = 270f,
            height = 90f,
            symHeight = 20f,
            symWidth = 12f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xFFFFFFFF.toInt(),
            layoutRegion = TranslationRegion(275f, 220f, 300f, 130f),
        )

        val grouped = TranslationBlockGrouper.group(listOf(topLeftLobe, bottomRightLobe), strict = true)
        assertEquals(2, grouped.size, "Diagonally offset spiky/oval lobes must remain separate")
    }

    @Test
    fun `proper noun and rank protector shields Sung Jinwoo and E-Rank even in all-caps`() {
        val terms = SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = listOf(
                "SUNG JINWOO",
                "CHA HAE-IN",
                "HE'S AN E-RANK HUNTER.",
                "NAME: Sung Jinwoo",
            ),
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        val mapped = terms.associate { it.src.lowercase() to it.dst }
        assertTrue(mapped.containsKey("sung jinwoo"), "Sung Jinwoo must be protected")
        assertTrue(mapped["sung jinwoo"]!!.contains("Jinwoo", ignoreCase = true))
        assertTrue(mapped.containsKey("cha hae-in"), "Generalized East Asian compound names must be protected")
        assertEquals("Rank E", mapped["e-rank"], "E-Rank must map cleanly to Rank E rather than Rank Eletrônico")
    }

    @Test
    fun `quality guard forces retry for untranslated English table rows and trailing words`() {
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "Injury A",
                translatedText = "Injury A",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "MEET.",
                translatedText = "MEET.",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun `font normalizer clears anomalous shout or caption style inside dialogue blocks`() {
        val b1 = TranslationBlock(
            text = "Normal dialogue",
            translation = "Diálogo normal",
            x = 20f,
            y = 20f,
            width = 120f,
            height = 60f,
            symHeight = 18f,
            symWidth = 10f,
            angle = 0f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
            fontStyle = "grito",
        )
        val b2 = b1.copy(y = 140f, fontStyle = null)
        TranslationPageFontNormalizer.normalize(listOf(b1, b2))
        assertNull(b1.fontStyle, "Dialogue block must keep uniform dialogue typography")
    }

    @Test
    fun `in-flight registry allows download to await active live page without duplicating work`() = runBlocking {
        val reg = LiveTranslationInFlightRegistry.register(
            chapterId = 99901L,
            pageIndex = 3,
            from = TextRecognizerLanguage.ENGLISH,
            to = TextTranslatorLanguage.PORTUGUESE,
        )
        val active = LiveTranslationInFlightRegistry.activeDeferred(
            chapterId = 99901L,
            pageIndex = 3,
            from = TextRecognizerLanguage.ENGLISH,
            to = TextTranslatorLanguage.PORTUGUESE,
        )
        assertNotNull(active)
        val expected = PageTranslation(imgWidth = 800f, imgHeight = 1200f, imageSha256 = "abc", pipelineVersion = 3)
        LiveTranslationInFlightRegistry.complete(
            chapterId = 99901L,
            pageIndex = 3,
            from = TextRecognizerLanguage.ENGLISH,
            to = TextTranslatorLanguage.PORTUGUESE,
            deferred = reg,
            result = expected,
        )
        assertEquals("abc", active?.await()?.imageSha256)
        assertNull(
            LiveTranslationInFlightRegistry.activeDeferred(
                chapterId = 99901L,
                pageIndex = 3,
                from = TextRecognizerLanguage.ENGLISH,
                to = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }
}
