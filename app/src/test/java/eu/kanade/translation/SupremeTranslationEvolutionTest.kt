package eu.kanade.translation

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.ConnectedBubblePartitioner
import eu.kanade.translation.recognizer.MegaOcrConsensus
import eu.kanade.translation.recognizer.OcrContrastRescuer
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.MegaTranslatorConsensus
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.postEditMachineTranslation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SupremeTranslationEvolutionTest {

    @Test
    fun `contrast rescuer inverts dark bubble and leaves crisp light bubble untouched`() {
        val darkPixels = IntArray(400) { i ->
            if (i in 160..210) 0xFFFFFFFF.toInt() else 0xFF141418.toInt()
        }
        val rescuedDark = OcrContrastRescuer.enhancePixelsForOcr(darkPixels)
        assertNotNull(rescuedDark)
        val rescuedBgLum = (rescuedDark!![0] ushr 16) and 0xFF
        val rescuedInkLum = (rescuedDark[180] ushr 16) and 0xFF
        assertTrue(rescuedBgLum > 220, "Dark bubble background should invert bright: $rescuedBgLum")
        assertTrue(rescuedInkLum < 35, "White text should invert dark: $rescuedInkLum")

        val crispLightPixels = IntArray(400) { i ->
            if (i in 160..210) 0xFF101010.toInt() else 0xFFFAFAFA.toInt()
        }
        assertNull(OcrContrastRescuer.enhancePixelsForOcr(crispLightPixels))
    }

    @Test
    fun `2D overlap reading order orders staggered manga panels RTL within overlapping bands`() {
        val topRight = OcrTextBlock("右側", x = 620f, y = 110f, width = 90f, height = 160f, symbolWidth = 20f, symbolHeight = 22f, angle = 0f)
        val topLeft = OcrTextBlock("左側", x = 180f, y = 135f, width = 90f, height = 150f, symbolWidth = 20f, symbolHeight = 22f, angle = 0f)
        val bottomPanel = OcrTextBlock("下段", x = 500f, y = 420f, width = 90f, height = 160f, symbolWidth = 20f, symbolHeight = 22f, angle = 0f)

        val sorted = MegaOcrConsensus.deduplicateRegionBlocks(
            listOf(topLeft, bottomPanel, topRight),
            TextRecognizerLanguage.JAPANESE,
        )
        assertEquals(listOf("右側", "左側", "下段"), sorted.map { it.text })
    }

    @Test
    fun `3+ connected bubbles peer boxes separated by wall pixels do not merge cluster labels`() {
        val w = 120
        val h = 180
        val connected = BooleanArray(w * h) { true }
        // Draw dark wall divider separating middle peer lobe from bottom peer lobe (y = 118..120)
        for (y in 118..120) {
            for (x in 0 until w) {
                connected[y * w + x] = false
            }
        }
        val ownBounds = listOf(intArrayOf(20, 12, 100, 48))
        val allTextBounds = listOf(
            intArrayOf(20, 12, 100, 48), // lobe 1
            intArrayOf(22, 72, 98, 104), // lobe 2
            intArrayOf(22, 134, 98, 168), // lobe 3 across wall
        )
        val clusters = ConnectedBubblePartitioner.clusterPeerSeedBoxes(
            connected = connected,
            w = w,
            h = h,
            left = 0,
            top = 0,
            ownBounds = ownBounds,
            allTextBounds = allTextBounds,
            symHeightPx = 18f,
        )
        assertEquals(2, clusters.size, "Two peer bubbles separated by a divider wall must remain separate labels")
    }

    @Test
    fun `split sentence redistribution avoids dangling prepositions and keeps all bubbles non-empty`() {
        val b1 = TranslationBlock(text = "If you step inside", x = 20f, y = 20f, width = 180f, height = 60f, symWidth = 10f, symHeight = 16f, angle = 0f).apply {
            balloonDetected = true
            layoutRegion = TranslationRegion(10f, 10f, 200f, 80f)
        }
        val b2 = TranslationBlock(text = "the sealed dungeon right now,", x = 220f, y = 20f, width = 200f, height = 60f, symWidth = 10f, symHeight = 16f, angle = 0f).apply {
            balloonDetected = true
            layoutRegion = TranslationRegion(215f, 10f, 210f, 80f)
        }
        val b3 = TranslationBlock(text = "none of us will survive.", x = 440f, y = 20f, width = 180f, height = 60f, symWidth = 10f, symHeight = 16f, angle = 0f).apply {
            balloonDetected = true
            layoutRegion = TranslationRegion(430f, 10f, 200f, 80f)
        }

        val full = "Se você entrar na masmorra selada agora, nenhum de nós sobreviverá."
        val parts = ConnectedBubbleSentenceLinker.splitTranslatedSentenceAcrossBubbles(full, listOf(b1, b2, b3))
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.isNotBlank() }, "Every bubble must receive non-empty text: $parts")
        val danglingEndings = setOf("na", "de", "se", "o", "a")
        parts.dropLast(1).forEach { part ->
            val lastWord = part.trim().substringAfterLast(' ').lowercase()
            assertFalse(lastWord in danglingEndings, "Segment should not end on dangling article/prep '$lastWord': $parts")
        }
    }

    @Test
    fun `proper noun extractor preserves recurring character names and honorifics`() {
        val lines = listOf(
            "Please wait for me, Kaelen!",
            "Did Arthur-san tell you where Kaelen went?",
            "I don't think Arthur-san knows yet.",
        )
        val extracted = SeriesProperNounProtector.extractRecurringNames(lines, TextRecognizerLanguage.ENGLISH)
        val names = extracted.map { it.src }.toSet()
        assertTrue("Kaelen" in names, "Expected Kaelen in $names")
        assertTrue("Arthur" in names || "Arthur-san" in names, "Expected Arthur/Arthur-san in $names")
    }

    @Test
    fun `semantic consensus and PT-BR post editor prefer natural Brazilian dialogue over calques`() {
        assertEquals("Entendi.", postEditMachineTranslation("I see.", "Eu vejo.", TextTranslatorLanguage.PORTUGUESE))
        assertEquals(
            "O que diabos você está fazendo?!",
            postEditMachineTranslation(
                "What in the world are you doing?!",
                "O que no mundo você está a fazer?!",
                TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        val winner = MegaTranslatorConsensus.selectBestCandidate(
            sourceText = "What in the world are you doing?!",
            candidates = listOf(
                MegaTranslatorConsensus.EngineCandidate("google", "O que no mundo você está a fazer"),
                MegaTranslatorConsensus.EngineCandidate("mymemory", "O que diabos você está fazendo?!"),
            ),
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        assertEquals("mymemory", winner.winnerEngine)
    }

    @Test
    fun `balanced line wrapper eliminates tiny orphan bottom word when equal font size fits`() {
        val contourL = List(16) { 0.08f }
        val contourR = List(16) { 0.92f }
        val shaped = BalloonTextShaper.solve(
            text = "We must protect the northern gate now",
            boxWidthPx = 190f,
            boxHeightPx = 180f,
            contourLeftFractions = contourL,
            contourRightFractions = contourR,
            minFontSizePx = 11f,
            maxFontSizePx = 22f,
        ) { sample, fontSize ->
            sample.length * fontSize * 0.52f
        }
        assertTrue(shaped.fitsInside)
        assertTrue(shaped.lines.size >= 2)
        assertTrue(shaped.lines.last().contains(' ') || shaped.lines.last().length >= 5, "Lines=${shaped.lines}")
    }

    @Test
    fun `TranslatedChapterStore writeBytesAtomic falls back to UniFile when POSIX path fails with EPERM`() {
        val written = LinkedHashMap<String, ByteArray>()
        val blockedPosixPath = "/proc/1/impossible_saf_mount"

        fun makeFileMock(name: String): com.hippo.unifile.UniFile {
            val f = io.mockk.mockk<com.hippo.unifile.UniFile>(relaxed = true)
            io.mockk.every { f.name } returns name
            io.mockk.every { f.length() } answers { written[name]?.size?.toLong() ?: 0L }
            io.mockk.every { f.isFile } returns true
            io.mockk.every { f.openOutputStream() } answers {
                object : java.io.ByteArrayOutputStream() {
                    override fun close() {
                        super.close()
                        written[name] = toByteArray()
                    }
                }
            }
            io.mockk.every { f.renameTo(any()) } answers {
                val dst = firstArg<String>()
                val bytes = written.remove(name) ?: return@answers false
                written[dst] = bytes
                true
            }
            io.mockk.every { f.delete() } answers { written.remove(name) != null }
            return f
        }

        val safDir = io.mockk.mockk<com.hippo.unifile.UniFile>(relaxed = true)
        io.mockk.every { safDir.filePath } returns blockedPosixPath
        io.mockk.every { safDir.findFile(any()) } answers {
            val n = firstArg<String>()
            if (written.containsKey(n)) makeFileMock(n) else null
        }
        io.mockk.every { safDir.createFile(any()) } answers {
            makeFileMock(firstArg())
        }

        val store = eu.kanade.translation.data.TranslatedChapterStore(context = null)
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6)
        store.writeBytesAtomic(safDir, "page_0000.webp", payload)

        assertTrue(written.containsKey("page_0000.webp"), "Expected UniFile fallback to persist page_0000.webp")
        assertEquals(6, written["page_0000.webp"]!!.size)
    }

    @Test
    fun `normalized watershed prevents huge balloon from flooding small connected lobe`() {
        // Large left circle (radius ~55px at x=60,y=60) joined via narrow waist (x=115, half-height 8px)
        // to small right circle (radius ~22px at x=142,y=60)
        val w = 175
        val h = 120
        val connected = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx1 = x - 60
                val dy1 = y - 60
                val dx2 = x - 142
                val dy2 = y - 60
                val inLarge = dx1 * dx1 + dy1 * dy1 <= 55 * 55
                val inSmall = dx2 * dx2 + dy2 * dy2 <= 22 * 22
                val inNeck = x in 108..126 && kotlin.math.abs(y - 60) <= 7
                connected[y * w + x] = inLarge || inSmall || inNeck
            }
        }
        val ownBounds = listOf(intArrayOf(40, 44, 80, 76))
        val peerClusters = listOf(listOf(intArrayOf(132, 52, 152, 68)))
        val workMask = connected.copyOf()
        val ok = ConnectedBubblePartitioner.partitionByDistanceWatershed(
            connected = workMask,
            w = w,
            h = h,
            ownBounds = ownBounds,
            peerClusters = peerClusters,
            left = 0,
            top = 0,
        )
        assertTrue(ok)
        assertTrue(workMask[60 * w + 60], "Large lobe center must stay own label")
        assertFalse(workMask[60 * w + 142], "Small peer lobe center must NOT be flooded by large lobe")
    }

    @Test
    fun `CJK wrapper keeps closing punctuation attached to preceding glyph (kinsoku)`() {
        val shaped = BalloonTextShaper.solve(
            text = "そんなことありえない！",
            boxWidthPx = 92f,
            boxHeightPx = 150f,
            contourLeftFractions = List(12) { 0.05f },
            contourRightFractions = List(12) { 0.95f },
            minFontSizePx = 12f,
            maxFontSizePx = 22f,
        ) { s, font -> s.length * font * 1.0f }
        assertTrue(shaped.fitsInside)
        assertTrue(shaped.lines.size >= 2)
        assertFalse(shaped.lines.drop(1).any { it.startsWith("！") || it.startsWith("。") }, "Kinsoku violated: ${shaped.lines}")
    }

    @Test
    fun `local tile contrast normalization enhances gradient tinted boxes cleanly`() {
        val w = 90
        val h = 60
        val gradient = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val isText = y in 22..36 && x in 20..65 && (x % 5 != 0)
            val baseBg = 135 + (x * 40) / w
            val v = if (isText) (baseBg - 38).coerceIn(0, 255) else baseBg
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val enhanced = OcrContrastRescuer.enhancePixelsLocallyOrGlobal(gradient, w, h)
        assertNotNull(enhanced, "Low-contrast gradient box should be enhanced")
        val textPxLum = (enhanced!![28 * w + 22] ushr 16) and 0xFF
        val bgPxLum = (enhanced[5 * w + 5] ushr 16) and 0xFF
        assertTrue(bgPxLum - textPxLum >= 120, "Gradient contrast separation improved: bg=$bgPxLum text=$textPxLum")
    }
}
