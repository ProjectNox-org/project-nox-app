package eu.kanade.translation

import eu.kanade.translation.detection.BalloonBorderProtector
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.MegaOcrConsensus
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.MlKitModelDownloadPhase
import eu.kanade.translation.translator.MlKitOfflineModelDownloader
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.localizedDisplayName
import eu.kanade.translation.translator.translationApiCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Rodada058OcrAndMultiLangUnitTest {

    @Test
    fun `comic production credit lines are filtered as credits`() {
        assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit("ORIGINAL STORY: ISSHIKI ICHIRIN"))
        assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit("ORIGINAL CHARACTER DESIGN: FAME"))
        assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit("MANGA: DAISUKE TAKINO"))
        assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit("ART BY: TEST ARTIST"))
        assertFalse(TranslationRecoveryPolicy.isWatermarkOrCredit("What is happening here?!"))
    }

    @Test
    fun `multi-script anti-rune shield preserves real dialogue across all expanded scripts`() {
        val realSamples = listOf(
            "Привет, как дела?", // Russian
            "Привіт, як справи?", // Ukrainian
            "مرحبا كيف حالك؟", // Arabic
            "سلام حال شما چطور است؟", // Persian
            "آپ کیسے ہیں؟", // Urdu
            "שלום, מה שלומך?", // Hebrew
            "Xin chào, bạn khỏe không?", // Vietnamese
            "Cześć, jak się masz?", // Polish
            "Merhaba, nasılsın?", // Turkish
            "สวัสดี สบายดีไหม", // Thai
            "नमस्ते आप कैसे हैं?", // Hindi
            "Γεια σου πώς είσαι;", // Greek
            "안녕하세요 잘 지냈어요?", // Korean
            "こんにちは、元気ですか？", // Japanese
            "你好，你最近怎么样？", // Chinese
        )
        for (sample in realSamples) {
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = true),
                "False positive rune filter on real dialogue: $sample",
            )
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = false),
                "False positive rune filter on loose dialogue: $sample",
            )
        }
        // Genuine arcane rune noise must still be rejected.
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("HAMUETNOEESPDIT-PEATENTO", true))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("B.I RNB BHI POR", true))
    }

    @Test
    fun `expanded TextRecognizerLanguage routes scripts cleanly`() {
        assertTrue(TextRecognizerLanguage.CZECH.isLatinScript)
        assertTrue(TextRecognizerLanguage.VIETNAMESE.isLatinScript)
        assertTrue(TextRecognizerLanguage.BULGARIAN.isCyrillicScript)
        assertTrue(TextRecognizerLanguage.SERBIAN.isCyrillicScript)
        assertTrue(TextRecognizerLanguage.PERSIAN.isArabicScript)
        assertTrue(TextRecognizerLanguage.URDU.isArabicScript)
        assertEquals(TextRecognizerLanguage.PERSIAN, TextRecognizerLanguage.forSourceLangCode("fa"))
        assertEquals(TextRecognizerLanguage.BULGARIAN, TextRecognizerLanguage.forSourceLangCode("bg"))
        assertEquals(TextRecognizerLanguage.TAGALOG, TextRecognizerLanguage.forSourceLangCode("fil"))
        assertEquals(TextRecognizerLanguage.CZECH, TextRecognizerLanguage.forSourceLangCode("cs"))
        assertTrue(TextRecognizerLanguage.entries.size >= 45)
    }

    @Test
    fun `verified target languages exclude dead ISO tags and map API codes accurately`() {
        val verified = TextTranslatorLanguage.verifiedSupportedTargetLanguages()
        assertTrue(verified.size >= 59, "Expected >= 59 verified target languages, got ${verified.size}")
        assertTrue(TextTranslatorLanguage.PORTUGUESE in verified)
        assertTrue(TextTranslatorLanguage.HEBREW in verified)
        assertTrue(TextTranslatorLanguage.THAI in verified)
        assertTrue(TextTranslatorLanguage.HINDI in verified)
        assertTrue(TextTranslatorLanguage.PERSIAN in verified)
        assertTrue(TextTranslatorLanguage.URDU in verified)
        assertTrue(TextTranslatorLanguage.AVESTAN !in verified)
        assertEquals("pt-BR", TextTranslatorLanguage.PORTUGUESE.translationApiCode())
        assertEquals("zh-CN", TextTranslatorLanguage.CHINESESIM.translationApiCode())
        assertEquals("zh-TW", TextTranslatorLanguage.CHINESETRAD.translationApiCode())
        assertEquals("he", TextTranslatorLanguage.HEBREW.translationApiCode())
        assertTrue(TextTranslatorLanguage.SPANISH_CASTILIAN.localizedDisplayName(java.util.Locale.US).isNotBlank())
    }

    @Test
    fun `BalloonTextShaper wraps spaceless Japanese and Thai cleanly inside bubble width`() {
        val jp = "今日は本当に素晴らしい天気ですね、一緒に冒険に行きましょう！"
        val jpShaped = BalloonTextShaper.solve(
            text = jp,
            boxWidthPx = 180f,
            boxHeightPx = 180f,
            contourLeftFractions = emptyList(),
            contourRightFractions = emptyList(),
            minFontSizePx = 10f,
            maxFontSizePx = 22f,
            measureWidth = { s, px -> s.length * px * 0.9f },
        )
        assertTrue(jpShaped.lines.size >= 2, "Expected Japanese text to wrap across multiple lines, got ${jpShaped.lines}")
        assertTrue(jpShaped.fitsInside)

        val th = "วันนี้อากาศดีมากเลยนะเราไปผจญภัยด้วยกันเถอะ"
        val thShaped = BalloonTextShaper.solve(
            text = th,
            boxWidthPx = 180f,
            boxHeightPx = 180f,
            contourLeftFractions = emptyList(),
            contourRightFractions = emptyList(),
            minFontSizePx = 10f,
            maxFontSizePx = 22f,
            measureWidth = { s, px -> s.length * px * 0.6f },
        )
        assertTrue(thShaped.lines.size >= 2, "Expected Thai text to wrap across multiple lines, got ${thShaped.lines}")
    }

    @Test
    fun `BalloonBorderProtector protects exterior-connected border while leaving interior glyph ink erasable`() {
        val w = 20
        val h = 20
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val pixels = IntArray(w * h) { white }
        // Draw outer 1px black balloon wall.
        for (i in 0 until w) {
            pixels[i] = black
            pixels[(h - 1) * w + i] = black
            pixels[i * w] = black
            pixels[i * w + (w - 1)] = black
        }
        // Draw interior glyph ink pixel block at (8..11, 8..11).
        for (y in 8..11) for (x in 8..11) pixels[y * w + x] = black
        val mask = ByteArray(w * h) { 255.toByte() }
        val cleared = BalloonBorderProtector.subtractStructuralBalloonBorder(pixels, mask, w, h, isLightBubble = true)
        assertTrue(cleared > 0)
        assertEquals(0.toByte(), mask[0]) // corner wall protected
        assertEquals(0.toByte(), mask[10]) // top wall protected
        assertEquals(255.toByte(), mask[10 * w + 10]) // interior glyph stays erasable
    }

    @Test
    fun `MlKitOfflineModelDownloader recovers from stall by deleting partial state and retrying`() = runTest {
        val downloaded = mutableSetOf<String>()
        var attempts = 0
        var deletes = 0
        val fakeBackend = object : MlKitOfflineModelDownloader.Backend {
            override suspend fun getDownloadedLanguageCodes(): Set<String> = downloaded.toSet()
            override suspend fun download(code: String) {
                attempts++
                if (attempts == 1) {
                    delay(5_000L) // simulate WAITING_TO_RETRY stall
                }
                downloaded += code
            }
            override suspend fun delete(code: String) {
                deletes++
                downloaded -= code
            }
        }
        val ok = MlKitOfflineModelDownloader.downloadSequential(
            code = "ko",
            backend = fakeBackend,
            attemptTimeoutMs = 100L,
            maxAttempts = 3,
            baseBackoffMs = 10L,
        )
        assertTrue(ok)
        assertEquals(2, attempts)
        assertEquals(1, deletes)
        assertEquals(MlKitModelDownloadPhase.DOWNLOADED, MlKitOfflineModelDownloader.states.value["ko"]?.phase)
    }

    @Test
    fun `Cycle A - detached non-balloon SFX blocks never merge into a giant panel-wiping box`() {
        val shake = TranslationBlock(
            text = "SHAKE",
            translation = "AGITE",
            x = 40f,
            y = 100f,
            width = 70f,
            height = 24f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
            regionType = TranslationBlock.REGION_TYPE_SFX,
        )
        val stop = TranslationBlock(
            text = "STOP!",
            translation = "PARE!",
            x = 120f,
            y = 128f,
            width = 65f,
            height = 24f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
            regionType = TranslationBlock.REGION_TYPE_SFX,
        )
        val grouped = TranslationBlockGrouper.group(listOf(shake, stop))
        assertEquals(2, grouped.size, "Detached SFX blocks must stay separate instead of forming a panel-wiping union")
    }

    @Test
    fun `Cycle A - panelBarrier blocks merge even when sameBalloon returns true`() {
        val top = TranslationBlock(
            text = "TOP",
            translation = "CIMA",
            x = 50f,
            y = 50f,
            width = 100f,
            height = 30f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
        )
        val bottom = TranslationBlock(
            text = "BOTTOM",
            translation = "BAIXO",
            x = 50f,
            y = 120f,
            width = 100f,
            height = 30f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
        )
        val grouped = TranslationBlockGrouper.group(
            blocks = listOf(top, bottom),
            panelBarrier = { _, _ -> true },
            sameBalloon = { _, _ -> true },
        )
        assertEquals(2, grouped.size, "Panel barrier must take precedence over sameBalloon callback")
    }

    @Test
    fun `Cycle B - giant composite parent OCR box spanning distinct smaller bubbles is suppressed`() {
        val giantParent = OcrTextBlock(
            text = "STOP! CREAK, AXEL.",
            x = 20f, y = 20f, width = 500f, height = 400f,
            symbolWidth = 18f, symbolHeight = 24f, angle = 0f,
        )
        val b1 = OcrTextBlock(
            text = "XION, STOP!",
            x = 30f, y = 80f, width = 120f, height = 80f,
            symbolWidth = 14f, symbolHeight = 20f, angle = 0f,
        )
        val b2 = OcrTextBlock(
            text = "CREAK",
            x = 190f, y = 70f, width = 90f, height = 50f,
            symbolWidth = 14f, symbolHeight = 20f, angle = 0f,
        )
        val b3 = OcrTextBlock(
            text = "I'M SORRY, AXEL.",
            x = 330f, y = 180f, width = 140f, height = 100f,
            symbolWidth = 14f, symbolHeight = 20f, angle = 0f,
        )
        val kept = MegaOcrConsensus.suppressGiantCompositeParentBoxes(listOf(giantParent, b1, b2, b3))
        assertEquals(3, kept.size, "Composite parent box must be dropped while keeping all 3 individual bubbles")
        assertTrue(kept.none { it.text == giantParent.text })
    }

    @Test
    fun `Cycle B - ChapterTranslator deduplicateSameBalloonBlocks drops composite parent box`() {
        val giant = TranslationBlock(
            text = "STOP! CREAK, AXEL.",
            translation = "PARAR! CREAK, AXEL.",
            x = 20f, y = 20f, width = 500f, height = 400f,
            symWidth = 18f, symHeight = 24f, angle = 0f, balloonDetected = true,
        )
        val b1 = TranslationBlock(
            text = "XION, STOP!",
            translation = "XION, PARE!",
            x = 30f, y = 80f, width = 120f, height = 80f,
            symWidth = 14f, symHeight = 20f, angle = 0f, balloonDetected = true,
        )
        val b2 = TranslationBlock(
            text = "I'M SORRY, AXEL.",
            translation = "SINTO MUITO, AXEL.",
            x = 330f, y = 180f, width = 140f, height = 100f,
            symWidth = 14f, symHeight = 20f, angle = 0f, balloonDetected = true,
        )
        val kept = ChapterTranslator.deduplicateSameBalloonBlocks(listOf(giant, b1, b2))
        assertEquals(2, kept.size)
        assertTrue(kept.none { it.text == giant.text })
    }
}
