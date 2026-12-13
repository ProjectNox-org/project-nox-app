package eu.kanade.translation

import eu.kanade.translation.detection.OpenCvPageInpainter
import eu.kanade.translation.memory.AniListGlossarySeeder
import eu.kanade.translation.memory.LearnedGlossary
import eu.kanade.translation.memory.LearnedGlossaryFile
import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.LearnedGlossaryTerm
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationPageFontNormalizer
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.BlankRowCuts
import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.OcrPoint
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.online.LowConfidenceRereader
import eu.kanade.translation.recognizer.online.PcServerConnection
import eu.kanade.translation.recognizer.online.PcServerResponseParser
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.translation.TranslationPreferences
import java.io.File

class CronosPortsTest {

    @AfterEach
    fun tearDown() {
        LearnedGlossaryStore.directoryOverride = null
    }

    @Test
    fun `learned glossary isolates series and supports removing bad terms`(@TempDir tempDir: File) {
        LearnedGlossaryStore.directoryOverride = tempDir

        val mangaACtx = ComicTranslationContext(mangaTitle = "Solo Regression", chapterName = "Ch 1")
        val mangaBCtx = ComicTranslationContext(mangaTitle = "Another Realm", chapterName = "Ch 1")

        val sanitized = LearnedGlossary.sanitize(
            LearnedGlossaryTerm(src = "田中(たなか)さん", dst = "Tanaka-san"),
        )
        assertNotNull(sanitized)
        assertEquals("田中", sanitized!!.src)
        assertEquals("Tanaka", sanitized.dst)

        LearnedGlossaryStore.learn(
            context = mangaACtx,
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            incoming = listOf(
                LearnedGlossaryTerm("Sung Jinwoo", "Sung Jin-Woo"),
                LearnedGlossaryTerm("Poisoned Term", "Erro Ruim"),
            ),
        )
        LearnedGlossaryStore.learn(
            context = mangaBCtx,
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            incoming = listOf(LearnedGlossaryTerm("Rudeus", "Rudeus Greyrat")),
        )

        assertEquals(2, LearnedGlossaryStore.terms("Solo Regression", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE).size)
        assertEquals(1, LearnedGlossaryStore.terms("Another Realm", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE).size)

        val removed = LearnedGlossaryStore.removeTerm(
            mangaTitle = "Solo Regression",
            sourceLanguage = TextRecognizerLanguage.ENGLISH.code,
            targetLanguage = TextTranslatorLanguage.PORTUGUESE.code,
            termSource = "Poisoned Term",
        )
        assertTrue(removed)
        val remainingA = LearnedGlossaryStore.terms("Solo Regression", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE)
        assertEquals(listOf("Sung Jinwoo"), remainingA.map { it.src })
        assertEquals(1, LearnedGlossaryStore.terms("Another Realm", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE).size)

        assertTrue(
            LearnedGlossaryStore.clearManga(
                "Solo Regression",
                TextRecognizerLanguage.ENGLISH.code,
                TextTranslatorLanguage.PORTUGUESE.code,
            ),
        )
        assertTrue(LearnedGlossaryStore.terms("Solo Regression", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE).isEmpty())
        assertEquals(1, LearnedGlossaryStore.listAllFiles().size)

        assertEquals(1, LearnedGlossaryStore.clearAll())
        assertTrue(LearnedGlossaryStore.listAllFiles().isEmpty())
    }

    @Test
    fun `page font normalizer harmonizes body dialogue while preserving shout and SFX`() {
        val body1 = TranslationBlock(
            text = "Hello", translation = "Olá", width = 120f, height = 28f,
            x = 50f, y = 50f, symHeight = 16f, symWidth = 10f, angle = 0f,
            balloonDetected = true, regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
        )
        val body2 = TranslationBlock(
            text = "Wait", translation = "Espere", width = 120f, height = 28f,
            x = 220f, y = 50f, symHeight = 18f, symWidth = 10f, angle = 0f,
            balloonDetected = true, regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
        )
        val shout = TranslationBlock(
            text = "RUN!", translation = "CORRA!", width = 180f, height = 90f,
            x = 120f, y = 200f, symHeight = 36f, symWidth = 18f, angle = 0f,
            balloonDetected = true, regionType = TranslationBlock.REGION_TYPE_SHOUT,
        )
        val sfx = TranslationBlock(
            text = "BOOM", translation = "BUM", width = 100f, height = 60f,
            x = 300f, y = 300f, symHeight = 32f, symWidth = 20f, angle = 15f,
            balloonDetected = false, regionType = TranslationBlock.REGION_TYPE_SFX,
        )

        TranslationPageFontNormalizer.normalize(listOf(body1, body2, shout, sfx))
        assertEquals(17f, body1.pageFontSymHeight)
        assertEquals(17f, body2.pageFontSymHeight)
        assertNull(shout.pageFontSymHeight)
        assertNull(sfx.pageFontSymHeight)
    }

    @Test
    fun `server balloon geometry keeps touching pinched balloons distinct`() {
        val balloonA = OcrBalloon(
            polygon = listOf(OcrPoint(10f, 10f), OcrPoint(190f, 10f), OcrPoint(190f, 190f), OcrPoint(10f, 190f)),
            confidence = 0.95f,
        )
        val balloonB = OcrBalloon(
            polygon = listOf(OcrPoint(210f, 10f), OcrPoint(390f, 10f), OcrPoint(390f, 190f), OcrPoint(210f, 190f)),
            confidence = 0.95f,
        )
        val blockA = TranslationBlock(
            text = "Left speech", width = 80f, height = 30f, x = 50f, y = 70f,
            symHeight = 14f, symWidth = 8f, angle = 0f,
        )
        val blockB = TranslationBlock(
            text = "Right speech", width = 80f, height = 30f, x = 250f, y = 70f,
            symHeight = 14f, symWidth = 8f, angle = 0f,
        )

        assertEquals(0, ServerBalloonGeometry.balloonOf(blockA, listOf(balloonA, balloonB)))
        assertEquals(1, ServerBalloonGeometry.balloonOf(blockB, listOf(balloonA, balloonB)))
        assertEquals(false, ServerBalloonGeometry.sameBalloon(blockA, blockB, listOf(balloonA, balloonB)))
        assertEquals(true, ServerBalloonGeometry.sameBalloon(blockA, blockA, listOf(balloonA, balloonB)))
    }

    @Test
    fun `blank row cuts snap cleanly onto quiet horizontal gutters`() {
        val uniform = BooleanArray(200) { row -> row in 90..110 }
        val cut = BlankRowCuts.nearestCut(uniform, target = 120, lo = 40, hi = 180)
        assertNotNull(cut)
        assertTrue(cut!! in 90..110)

        val snapped = BlankRowCuts.snapBottom(uniform, top = 0, maxHeight = 130, window = 50)
        assertNotNull(snapped)
        assertTrue(snapped!! in 90..110)
    }

    @Test
    fun `pc server parser parses valid payload and rejects oversized dimensions`() {
        val valid = JSONObject().apply {
            put("largura", 1000)
            put("altura", 1600)
            put("layout", "pronto")
            put("linhas", JSONArray().apply {
                put(JSONObject().apply {
                    put("texto", "Hello world")
                    put("confianca", 0.94)
                    put("cor", "#112233")
                    put("contorno", "#FFFFFF")
                    put("caixa", JSONArray("[[100,200],[320,200],[320,250],[100,250]]"))
                })
            })
        }
        val parsed = PcServerResponseParser.parse(valid, TextRecognizerLanguage.ENGLISH)
        assertEquals(1000, parsed.width)
        assertEquals(1600, parsed.height)
        assertEquals(1, parsed.blocks.size)
        assertEquals("Hello world", parsed.blocks.single().text)

        val invalidDim = JSONObject().put("largura", 99_999).put("altura", 1000)
        var threw = false
        try {
            PcServerResponseParser.parse(invalidDim, TextRecognizerLanguage.ENGLISH)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `pc server connection restricts to LAN addresses and validates health json`() {
        assertTrue(PcServerConnection.isLocalNetworkAddress("http://192.168.1.42:8777"))
        assertTrue(PcServerConnection.isLocalNetworkAddress("http://10.0.0.5:8777"))
        assertTrue(PcServerConnection.isLocalNetworkAddress("http://localhost:8777"))
        assertFalse(PcServerConnection.isLocalNetworkAddress("https://ntfy.sh/some-topic"))
        assertFalse(PcServerConnection.isLocalNetworkAddress("https://example.com:8777"))
        assertFalse(PcServerConnection.candidates("192.168.1.5, demo.trycloudflare.com").any { it.contains("trycloudflare") })

        assertTrue(PcServerConnection.isValidHealthResponse(200, """{"ok":true,"nox_ocr":1}"""))
        assertFalse(PcServerConnection.isValidHealthResponse(200, "<html>Welcome</html>"))
        assertFalse(PcServerConnection.isValidHealthResponse(500, """{"ok":true}"""))
    }

    @Test
    fun `aniList seeder and low confidence rereader block network when strict offline or unconsented`() = runTest {
        val strictPref = mockk<Preference<Boolean>>()
        val consentPref = mockk<Preference<Boolean>>()
        val prefs = mockk<TranslationPreferences>()
        every { prefs.translationStrictOfflineMode() } returns strictPref
        every { prefs.onlineTranslationConsentGranted() } returns consentPref

        every { strictPref.get() } returns true
        every { consentPref.get() } returns true
        assertFalse(AniListGlossarySeeder.isNetworkAllowed(prefs))

        every { strictPref.get() } returns false
        every { consentPref.get() } returns false
        assertFalse(AniListGlossarySeeder.isNetworkAllowed(prefs))

        // Should return immediately without throwing or performing network IO
        val lines = JSONArray().apply {
            put(JSONObject().apply {
                put("texto", "test")
                put("confianca", 0.3)
                put("caixa", JSONArray("[[10,10],[100,10],[100,60],[10,60]]"))
            })
        }
        LowConfidenceRereader.reread(ByteArray(32), lines, TextRecognizerLanguage.ENGLISH, prefs)

        every { consentPref.get() } returns true
        assertTrue(AniListGlossarySeeder.isNetworkAllowed(prefs))
    }

    @Test
    fun `inpainter targets mid-tone gradient balloons while skipping captionOnly and grouper honors serverOrder`() {
        val midToneBlock = TranslationBlock(
            text = "SCREAM",
            translation = "GRITO",
            width = 140f,
            height = 50f,
            x = 40f,
            y = 40f,
            symHeight = 20f,
            symWidth = 12f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = (0xFF shl 24) or (120 shl 16) or (120 shl 8) or 120,
        )
        assertTrue(OpenCvPageInpainter.isEligibleForLocalInpaint(midToneBlock))
        assertFalse(OpenCvPageInpainter.isEligibleForLocalInpaint(midToneBlock.copy(captionOnly = true)))

        val whiteBlock = midToneBlock.copy(backgroundColor = (0xFF shl 24) or (250 shl 16) or (250 shl 8) or 250)
        assertFalse(OpenCvPageInpainter.isEligibleForLocalInpaint(whiteBlock))

        val b1 = midToneBlock.copy(x = 10f, y = 200f, readingOrder = 2)
        val b2 = midToneBlock.copy(x = 100f, y = 50f, readingOrder = 0)
        val b3 = midToneBlock.copy(x = 200f, y = 100f, readingOrder = 1)
        val comparator = TranslationBlockGrouper.resolveOrderComparator(listOf(b1, b2, b3), readingOrderMode = 0)
        val sorted = listOf(b1, b2, b3).sortedWith(comparator)
        assertEquals(listOf(0, 1, 2), sorted.map { it.readingOrder })
    }
}
