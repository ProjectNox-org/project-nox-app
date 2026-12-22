package eu.kanade.translation

import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.translator.MLKitTranslator
import eu.kanade.translation.translator.MegaTranslatorConsensus
import eu.kanade.translation.translator.TextTranslatorLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Rodada060UltraDefinitivoUnitTest {

    @Test
    fun `collision resolver partitions severely overlapping balloons cleanly`() {
        val b1 = TranslationBlock(
            text = "Hello there!",
            translation = "Olá, tudo bem?",
            x = 100f, y = 200f, width = 180f, height = 140f,
            symWidth = 14f, symHeight = 20f, angle = 0f,
            balloonDetected = true,
            layoutRegion = TranslationRegion(80f, 180f, 220f, 180f),
        )
        val b2 = TranslationBlock(
            text = "Wait for me!",
            translation = "Espera por mim!",
            x = 200f, y = 210f, width = 180f, height = 140f,
            symWidth = 14f, symHeight = 20f, angle = 0f,
            balloonDetected = true,
            layoutRegion = TranslationRegion(180f, 190f, 220f, 180f),
        )
        val resolved = TranslationLayoutCollisionResolver.computeNonOverlappingLayouts(listOf(b1, b2), 800f, 1200f)
        val r1 = resolved[0]
        val r2 = resolved[1]
        val ovW = (minOf(r1.x + r1.width, r2.x + r2.width) - maxOf(r1.x, r2.x)).coerceAtLeast(0f)
        val ovH = (minOf(r1.y + r1.height, r2.y + r2.height) - maxOf(r1.y, r2.y)).coerceAtLeast(0f)
        val minArea = minOf(r1.width * r1.height, r2.width * r2.height).coerceAtLeast(1f)
        assertTrue((ovW * ovH) / minArea < 0.05f, "Expected resolved balloons non-overlapping, got ratio=${(ovW * ovH) / minArea}")
    }

    @Test
    fun `mlkit colloquial expander and interjection fallback prevent offline echoes`() {
        assertEquals("I am not going to do that", MLKitTranslator.expandColloquialEnglishForOfflineMt("I AIN'T GONNA DO THAT"))
        assertEquals("Want to leave?", MLKitTranslator.expandColloquialEnglishForOfflineMt("WANNA LEAVE?"))
        assertEquals("There is school", MLKitTranslator.expandColloquialEnglishForOfflineMt("THERES SCHOOL"))
        assertEquals("Cannot", MLKitTranslator.expandColloquialEnglishForOfflineMt("CANT"))
        assertEquals("What?!", MLKitTranslator.expandColloquialEnglishForOfflineMt("WHAAAT?!"))
        assertEquals("CALA A BOCA!!", MLKitTranslator.lookupComicInterjectionFallbackPt("SHUT UP!!"))
        assertEquals("Espera...", MLKitTranslator.lookupComicInterjectionFallbackPt("Wait..."))
        assertEquals("UAU?!", MLKitTranslator.lookupComicInterjectionFallbackPt("WOAH?!"))
        assertEquals("ARGH, NOSSA.", MLKitTranslator.lookupComicInterjectionFallbackPt("UGH, GEEZ."))
    }

    @Test
    fun `universal non-latin leak detector catches english leaks in greek and indic targets`() {
        assertTrue(
            MegaTranslatorConsensus.isUntranslatedLatinLeakForNonLatinTarget(
                source = "Don't look back!",
                candidate = "Don't look back!",
                toLang = TextTranslatorLanguage.GREEK_MODERN,
            ),
        )
        assertTrue(
            MegaTranslatorConsensus.isUntranslatedLatinLeakForNonLatinTarget(
                source = "Stop right there!",
                candidate = "Stop right there!",
                toLang = TextTranslatorLanguage.HINDI,
            ),
        )
        assertFalse(
            MegaTranslatorConsensus.isUntranslatedLatinLeakForNonLatinTarget(
                source = "Don't look back!",
                candidate = "Μην κοιτάς πίσω!",
                toLang = TextTranslatorLanguage.GREEK_MODERN,
            ),
        )
    }

    @Test
    fun `system window detector recognizes rpg hud frames in purple neon green and brackets`() {
        assertTrue(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "[Dungeon Clear] Rank S",
                overlayColor = 0xFF4A2070.toInt(),
                isCaptionBox = true,
                hasUniformRectContour = true,
                isConfirmedBalloon = false,
            ),
        )
        assertTrue(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "Level Up!",
                overlayColor = 0xFF1F8F3A.toInt(),
                isCaptionBox = false,
                hasUniformRectContour = true,
                isConfirmedBalloon = false,
            ),
        )
        assertFalse(
            SpeechBubbleAnalyzer.isSystemWindowPanel(
                text = "See you tomorrow at school.",
                overlayColor = 0xFFFFFFFF.toInt(),
                isCaptionBox = false,
                hasUniformRectContour = false,
                isConfirmedBalloon = true,
            ),
        )
    }

    @Test
    fun `impossible onset gibberish guard rejects misread art strokes while preserving dialogue`() {
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("JZE ABDE ULT", balloonDetected = false))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("JZE ABDE ULT", balloonDetected = true))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("WHAT'S GOING ON?", balloonDetected = false))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("HOLD ON!", balloonDetected = false))
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("OVERGEARED", balloonDetected = false))
    }
}
