package eu.kanade.translation

import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Rodada056OcrAndMultiLangTest {

    @Test
    fun `all 14 supported source OCR languages resolve accurately and classify Latin scripts`() {
        val expected = mapOf(
            "en" to TextRecognizerLanguage.ENGLISH,
            "pt" to TextRecognizerLanguage.PORTUGUESE,
            "pt-BR" to TextRecognizerLanguage.PORTUGUESE,
            "es" to TextRecognizerLanguage.SPANISH,
            "fr" to TextRecognizerLanguage.FRENCH,
            "de" to TextRecognizerLanguage.GERMAN,
            "it" to TextRecognizerLanguage.ITALIAN,
            "id" to TextRecognizerLanguage.INDONESIAN,
            "in" to TextRecognizerLanguage.INDONESIAN,
            "tr" to TextRecognizerLanguage.TURKISH,
            "vi" to TextRecognizerLanguage.VIETNAMESE,
            "pl" to TextRecognizerLanguage.POLISH,
            "nl" to TextRecognizerLanguage.DUTCH,
            "ja" to TextRecognizerLanguage.JAPANESE,
            "ko" to TextRecognizerLanguage.KOREAN,
            "zh" to TextRecognizerLanguage.CHINESE,
        )
        for ((code, lang) in expected) {
            assertEquals(lang, TextRecognizerLanguage.forSourceLangCode(code), "Failed mapping $code")
            val isCjk = lang == TextRecognizerLanguage.JAPANESE || lang == TextRecognizerLanguage.KOREAN || lang == TextRecognizerLanguage.CHINESE
            assertEquals(!isCjk, lang.isLatinScript, "Wrong isLatinScript for $lang")
        }
    }

    @Test
    fun `anti-rune filter yields zero false positives across accented Latin and non-Latin scripts`() {
        val legitimate = listOf(
            "C'est incroyable, tu ne trouves pas ?",
            "Das ist tatsächlich unglaublich, schwarz und hell!",
            "Non ci posso credere, è davvero fantastico!",
            "Aku tidak percaya ini benar-benar terjadi!",
            "Gerçekten inanamıyorum, çok güçlüsün!",
            "Tôi không thể tin được điều này lại xảy ra!",
            "Nie mogę w to uwierzyć, szczęście nam sprzyja!",
            "Ik kan niet geloven dat dit echt gebeurt!",
            "Não acredito que conseguimos escapar a tempo!",
            "¡No puedo creer que hayas llegado tan lejos!",
            "本当ですか？そんなはずはない！",
            "정말이야? 믿을 수가 없어!",
            "真的吗？这怎么可能！",
            "Я не могу поверить, что это произошло!",
            "لا أصدق أن هذا حدث بالفعل!",
            "मुझे विश्वास नहीं हो रहा है!",
        )
        for (line in legitimate) {
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(line, balloonDetected = true),
                "False positive (balloon=true): $line",
            )
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(line, balloonDetected = false),
                "False positive (balloon=false): $line",
            )
        }
    }

    @Test
    fun `auto translate download policy normalizes new languages cleanly`() {
        assertEquals("id", AutoTranslateDownloadPolicy.normalizeLanguageCode("in"))
        assertEquals("tr", AutoTranslateDownloadPolicy.normalizeLanguageCode("turkish"))
        assertEquals("pl", AutoTranslateDownloadPolicy.normalizeLanguageCode("pl-PL"))
        assertEquals("nl", AutoTranslateDownloadPolicy.normalizeLanguageCode("nl-NL"))
        assertEquals("hi", AutoTranslateDownloadPolicy.normalizeLanguageCode("hindi"))
        val frToPt = AutoTranslateDownloadPolicy.evaluate(
            origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
            sourceLangRaw = "fr",
            targetLangRaw = "pt-BR",
            globalEnabled = true,
            allowedSourceLanguages = setOf("en", "ja", "ko", "zh", "pt", "es", "fr", "de", "it", "id", "tr", "vi", "pl", "nl"),
            perSourceRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            perMangaRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            legacyPerMangaEnabled = false,
            onlyWifi = false,
            onlyCharging = false,
            isWifiConnected = true,
            isCharging = true,
        )
        assertTrue(frToPt.shouldTranslate)
    }

    @Test
    fun `translation cache record version was bumped for Rodada 05 6`() {
        val field = TranslationCache::class.java.getDeclaredField("RECORD_VERSION").apply { isAccessible = true }
        assertEquals("r56_ocr_v3", field.get(null))
    }

    @Test
    fun `overgeared p7 arcane rune dumps are rejected in both balloon and non balloon modes`() {
        val runes = listOf(
            "PIYP* 0121014",
            "SYLEHTH OR SF DI-FELTESTES",
            "IELA B",
            "AF BOTTBTSYY AP PILT TOPN YAAN",
            "wean 2StN",
            "DhR PSSPTT N A BEAI",
            "ASPTOIYITY",
        )
        for (r in runes) {
            assertTrue(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(r, balloonDetected = true),
                "Rune leaked (balloon=true): $r",
            )
            assertTrue(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(r, balloonDetected = false),
                "Rune leaked (balloon=false): $r",
            )
        }
    }

    @Test
    fun `latin fragmentation ratio detects paddle spaced letter bursts without hurting normal text`() {
        val frag = "B RE A K T H R OU G H"
        val normal = "WE NEED TO MAKE THOROUGH PREPARATIONS."
        assertTrue(eu.kanade.translation.recognizer.MegaOcrConsensus.latinFragmentationRatio(frag) >= 0.50f)
        assertEquals(0f, eu.kanade.translation.recognizer.MegaOcrConsensus.latinFragmentationRatio(normal))
    }
}
