package eu.kanade.translation

import eu.kanade.tachiyomi.ui.main.shouldPromptInitialLocalModels
import eu.kanade.tachiyomi.ui.main.shouldPromptInitialOnlineConsent
import eu.kanade.translation.detection.BalloonBorderProtector
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.GoogleAndroidAtTranslator
import eu.kanade.translation.translator.GoogleClients5BatchTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationCircuitBreaker
import eu.kanade.translation.translator.postEditMachineTranslation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OcrSupremoNewComponentsTest {

    @BeforeEach
    fun resetBreaker() {
        TranslationCircuitBreaker.resetAll()
    }

    @Test
    fun `clients5 URL chunking stays safe and parses flat and nested JSON arrays`() {
        val inputs = (1..25).map { "Speech line number $it with O'Neill and... ellipses?!" }
        val chunks = GoogleClients5BatchTranslator.buildUrlSafeChunks(inputs)
        assertTrue(chunks.size >= 3)
        chunks.forEach { ch -> assertTrue(ch.size <= GoogleClients5BatchTranslator.MAX_ITEMS_PER_CHUNK) }
        assertEquals(25, chunks.sumOf { it.size })

        val flat = GoogleClients5BatchTranslator.parseBatchJson("""["SEM CHANCE!","Pode vir!"]""", 2)
        assertEquals(listOf("SEM CHANCE!", "Pode vir!"), flat)

        val nested = GoogleClients5BatchTranslator.parseBatchJson("""[["Olá","Hello"],["Mundo","World"]]""", 2)
        assertEquals(listOf("Olá", "Mundo"), nested)

        val single = GoogleClients5BatchTranslator.parseBatchJson("""["Entendi..."]""", 1)
        assertEquals(listOf("Entendi..."), single)
    }

    @Test
    fun `google android at parses numbered bracket markers accurately`() {
        val expected = listOf(IndexedValue(0, "NO WAY!"), IndexedValue(1, "Bring it on!"))
        val parsed = GoogleAndroidAtTranslator.parseBracketMarkers("⟦0⟧ SEM CHANCE!\n\n⟦1⟧ Pode vir!", expected)
        assertNotNull(parsed)
        assertEquals("SEM CHANCE!", parsed!![0])
        assertEquals("Pode vir!", parsed[1])
    }

    @Test
    fun `circuit breaker trips on 429 with exponential cooldown and recovers on success`() {
        val pid = "test_provider"
        TranslationCircuitBreaker.cooldownLadderMs = longArrayOf(15_000L, 30_000L, 60_000L)
        assertTrue(TranslationCircuitBreaker.isAvailable(pid, nowMs = 1_000L))

        TranslationCircuitBreaker.recordActivation(pid)
        TranslationCircuitBreaker.recordFailure(pid, "HTTP 429", openImmediately = true, nowMs = 1_000L)
        assertFalse(TranslationCircuitBreaker.isAvailable(pid, nowMs = 2_000L))
        assertTrue(TranslationCircuitBreaker.isAvailable(pid, nowMs = 16_001L))
        assertEquals(1L, TranslationCircuitBreaker.snapshot(pid).circuitOpens)

        TranslationCircuitBreaker.recordFailure(pid, "HTTP 429", openImmediately = true, nowMs = 20_000L)
        assertFalse(TranslationCircuitBreaker.isAvailable(pid, nowMs = 45_000L))
        assertTrue(TranslationCircuitBreaker.isAvailable(pid, nowMs = 50_001L))

        TranslationCircuitBreaker.recordSuccess(pid)
        assertTrue(TranslationCircuitBreaker.isAvailable(pid, nowMs = 50_002L))
        assertEquals(0, TranslationCircuitBreaker.snapshot(pid).consecutiveFailures)
    }

    @Test
    fun `balloon border protector preserves dark outline of light bubble while erasing interior ink`() {
        val w = 24
        val h = 24
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val pixels = IntArray(w * h) { white }
        // Draw dark outer structural border along row 1 & row h-2 connected to patch edges.
        for (x in 0 until w) {
            pixels[1 * w + x] = black
            pixels[(h - 2) * w + x] = black
        }
        // Draw isolated interior text stroke at center (10..14, 12) NOT connected to exterior.
        for (x in 10..14) {
            pixels[12 * w + x] = black
        }
        val mask = ByteArray(w * h) { 255.toByte() }
        val cleared = BalloonBorderProtector.subtractStructuralBalloonBorder(
            rawPixels = pixels,
            maskBytes = mask,
            width = w,
            height = h,
            isLightBubble = true,
            ringLuma = 250,
        )
        assertTrue(cleared > 0)
        // Border row MUST be protected (0).
        assertEquals(0.toByte(), mask[1 * w + 12])
        assertEquals(0.toByte(), mask[(h - 2) * w + 12])
        // Isolated interior text glyph pixel MUST remain erasable (non-zero).
        assertTrue(mask[12 * w + 12] != 0.toByte())
    }

    @Test
    fun `balloon border protector preserves bright outline of dark bubble`() {
        val w = 20
        val h = 20
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF101010.toInt()
        val pixels = IntArray(w * h) { black }
        for (x in 0 until w) {
            pixels[0 * w + x] = white
            pixels[1 * w + x] = white
        }
        // Isolated interior bright glyph pixel.
        pixels[10 * w + 10] = white
        val mask = ByteArray(w * h) { 255.toByte() }
        BalloonBorderProtector.subtractStructuralBalloonBorder(pixels, mask, w, h, isLightBubble = false, ringLuma = 16)
        assertEquals(0.toByte(), mask[1 * w + 10])
        assertTrue(mask[10 * w + 10] != 0.toByte())
    }

    @Test
    fun `balloon text shaper eliminates lonely short orphan word on final line`() {
        val (balanced, _) = BalloonTextShaper.balanceOrphanLines(
            lines = listOf("VOCÊ NÃO PODE", "IR"),
            fontSizePx = 16f,
            lineHeightPx = 18f,
            boxWidthPx = 240f,
            boxHeightPx = 100f,
            yOffsetPx = 10f,
            horizontalPaddingPx = 4f,
            contourLeftFractions = listOf(0.05f, 0.05f, 0.05f, 0.05f),
            contourRightFractions = listOf(0.95f, 0.95f, 0.95f, 0.95f),
            measureWidth = { s, px -> s.length * px * 0.5f },
        )
        assertEquals(listOf("VOCÊ NÃO", "PODE IR"), balanced)
    }

    @Test
    fun `ocr model manager exposes all 5 verified on-demand packs and essential bundle`() {
        assertEquals(1, OcrModelManager.COMIC_TEXT_DETECTOR_ASSETS.size)
        assertEquals(11_120_765L, OcrModelManager.COMIC_TEXT_DETECTOR_ASSETS.single().size)
        assertEquals(64, OcrModelManager.COMIC_TEXT_DETECTOR_ASSETS.single().sha256.length)
        assertEquals(2, OcrModelManager.ENGLISH_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.LATIN_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.CYRILLIC_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.ARABIC_PPOCRV5_ASSETS.size)
        assertTrue(OcrModelManager.ESSENTIAL_LOCAL_BUNDLE_IDS.contains(OcrModelManager.PACK_COMIC_TEXT_DETECTOR))
        assertTrue(OcrModelManager.ESSENTIAL_LOCAL_BUNDLE_IDS.contains(OcrModelManager.PACK_PPOCR_EN_V5))
        assertTrue(OcrModelManager.ESSENTIAL_LOCAL_BUNDLE_IDS.contains(OcrModelManager.PACK_PPOCR_LATIN_V5))
        assertEquals(56, TextRecognizerLanguage.entries.size)
        assertEquals(2, OcrModelManager.HINDI_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.THAI_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.GREEK_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.TAMIL_PPOCRV5_ASSETS.size)
        assertEquals(2, OcrModelManager.TELUGU_PPOCRV5_ASSETS.size)
        assertFalse(TextRecognizerLanguage.HINDI.isLatinScript)
        assertFalse(TextRecognizerLanguage.THAI.isLatinScript)
        assertFalse(TextRecognizerLanguage.GREEK.isLatinScript)
        assertFalse(TextRecognizerLanguage.RUSSIAN.isLatinScript)
        assertFalse(TextRecognizerLanguage.UKRAINIAN.isLatinScript)
        assertFalse(TextRecognizerLanguage.ARABIC.isLatinScript)
    }

    @Test
    fun `first-run dialogs fire sequentially once each and never repeat`() {
        // Fresh install after onboarding: Pop-up 1 ON, Pop-up 2 OFF.
        assertTrue(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialLocalModels(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                onlineConsentFinished = false,
                localModelsPrompted = false,
                essentialModelsInstalled = false,
            ),
        )
        // Immediately after declining Pop-up 1: Pop-up 1 OFF, Pop-up 2 ON.
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = true,
                wasPrompted = true,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertTrue(
            shouldPromptInitialLocalModels(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                onlineConsentFinished = true,
                localModelsPrompted = false,
                essentialModelsInstalled = false,
            ),
        )
        // After dismissing Pop-up 2: NEITHER ever appears again!
        assertFalse(
            shouldPromptInitialLocalModels(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                onlineConsentFinished = true,
                localModelsPrompted = true,
                essentialModelsInstalled = false,
            ),
        )
    }

    @Test
    fun `pt-br post editor polishes dry comic calques while preserving proper nouns and punctuation`() {
        assertEquals(
            "O'Neill disse... SEM CHANCE!",
            postEditMachineTranslation("O'Neill said... NO WAY!", "O'Neill disse... DE NENHUMA!", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Só pode estar brincando?!",
            postEditMachineTranslation("You have to be kidding me?!", "Você tem que estar brincando?!", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "CALA A BOCA!",
            postEditMachineTranslation("SHUT UP!", "CALE A BOCA!", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Barra de vida cheia!",
            postEditMachineTranslation("Health bar is full!", "Barra de saúde cheia!", TextTranslatorLanguage.PORTUGUESE),
        )
    }

    @Test
    fun `recovery policy preserves mieruko question while rejecting overgeared runes`() {
        assertFalse(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("CAN yo u SEE ME?", balloonDetected = true))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("PIYY9RBLSPBSLPB9AY40S", balloonDetected = true))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("HAMUETNOEESPDIT-PEATENTO", balloonDetected = false))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("PIYP* 0121014", balloonDetected = true))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("YOT TASEDR 6P423282ST02", balloonDetected = true))
        assertTrue(TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise("veah ests4 T6701887", balloonDetected = true))
    }

    @Test
    fun `flattenBalloonLinesForMt joins wrapped lines and de-hyphenates broken words`() {
        assertEquals(
            "FATE, NOW'S NOT THE TIME!",
            eu.kanade.translation.translator.flattenBalloonLinesForMt("FATE,\nNOW'S\nNOT THE\nTIME!", isLatin = true),
        )
        assertEquals(
            "IT LOOKS LIKE SOMETHING",
            eu.kanade.translation.translator.flattenBalloonLinesForMt("IT LOOK S\nLIKE SOME-\nTHING", isLatin = true),
        )
    }
}
