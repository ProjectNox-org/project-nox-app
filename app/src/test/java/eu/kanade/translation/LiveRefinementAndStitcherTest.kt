package eu.kanade.translation

import eu.kanade.translation.live.LivePageStitcher
import eu.kanade.translation.live.LiveReaderTranslator
import eu.kanade.translation.live.LiveRefinement
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LiveRefinementAndStitcherTest {

    private fun block(
        text: String,
        translation: String = "Translated",
        x: Float = 40f,
        y: Float = 80f,
        w: Float = 160f,
        h: Float = 60f,
        eraseOnly: Boolean = false,
    ) = TranslationBlock(
        text = text,
        translation = translation,
        width = w,
        height = h,
        x = x,
        y = y,
        symHeight = 14f,
        symWidth = 9f,
        angle = 0f,
        eraseOnly = eraseOnly,
    )

    @Test
    fun `live refinement key normalizes whitespace and case and detects significant layout shifts`() {
        assertEquals("hello there", LiveRefinement.key("  Hello\n  THERE  "))

        val base = PageTranslation(mutableListOf(block("Hey", "Oi", 50f, 50f, 120f, 40f)), 800f, 1200f)
        val tinyShift = PageTranslation(mutableListOf(block("Hey", "Oi", 52f, 51f, 120f, 40f)), 800f, 1200f)
        val largeShift = PageTranslation(mutableListOf(block("Hey", "Oi", 90f, 50f, 120f, 40f)), 800f, 1200f)

        assertFalse(LiveRefinement.meaningfullyChanged(base, tinyShift))
        assertTrue(LiveRefinement.meaningfullyChanged(base, largeShift))
    }

    @Test
    fun `prefetch window shrinks for low RAM devices and priority orders around current page`() {
        assertEquals(4 to 2, LiveReaderTranslator.computePrefetchWindow(isLowRamDevice = true, memoryClassMb = 512))
        assertEquals(4 to 2, LiveReaderTranslator.computePrefetchWindow(isLowRamDevice = false, memoryClassMb = 256))
        assertEquals(8 to 3, LiveReaderTranslator.computePrefetchWindow(isLowRamDevice = false, memoryClassMb = 512))

        val order = LiveReaderTranslator.computeClaimOrder(
            focusIndex = 5,
            pageCount = 20,
            ahead = 4,
            behind = 2,
            wholeChapter = false,
            alreadySettled = setOf(6, 4),
        )
        assertEquals(listOf(5, 7, 8, 9, 3), order)
    }

    @Test
    fun `spill merge replaces erase-only placeholder and avoids duplicating overlapping block`() {
        val target = PageTranslation(
            blocks = mutableListOf(
                block("Cut line", translation = "", x = 100f, y = 940f, w = 180f, h = 60f, eraseOnly = true),
                block("Normal block", translation = "Bloco normal", x = 80f, y = 300f, w = 160f, h = 50f),
            ),
            imgWidth = 800f,
            imgHeight = 1000f,
        )
        val spill = LiveReaderTranslator.Spill(
            blocks = listOf(block("Cut line", translation = "Linha cortada", x = 100f, y = 942f, w = 180f, h = 58f)),
            width = 800f,
            height = 1000f,
        )

        val merged = LiveReaderTranslator.withSpill(target, spill)
        assertEquals(2, merged.blocks.size)
        assertTrue(merged.blocks.any { it.translation == "Bloco normal" })
        assertTrue(merged.blocks.any { it.translation == "Linha cortada" && !it.eraseOnly })
    }

    @Test
    fun `live translation cache commits atomically and reads back cleanly`(@TempDir tempDir: File) {
        val jsonFile = File(tempDir, "ch_42-ENGLISH-PORTUGUESE_BR.json")
        val page = PageTranslation(
            blocks = mutableListOf(block("Hi", "Oi", 20f, 30f, 100f, 40f)),
            imgWidth = 800f,
            imgHeight = 1200f,
        )
        LiveTranslationCache.writeAtomic(jsonFile, mapOf("0" to page), totalPages = 12)
        val loaded = LiveTranslationCache.read(jsonFile)
        assertEquals(1, loaded?.size)
        assertEquals("Oi", loaded?.get("0")?.blocks?.single()?.translation)
        assertEquals("12", LiveTranslationCache.pageCountFile(jsonFile).readText())
        assertTrue(LivePageStitcher.edgeIsPlainLumaRange(intArrayOf(250, 255, 248)))
        assertFalse(LivePageStitcher.edgeIsPlainLumaRange(intArrayOf(10, 240, 120)))
    }
}
