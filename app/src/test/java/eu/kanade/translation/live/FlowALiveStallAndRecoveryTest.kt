package eu.kanade.translation.live

import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowALiveStallAndRecoveryTest {

    @Test
    fun `wait timeout is at least 15s to accommodate DownloadImage pages`() {
        assertTrue(
            LiveReaderTranslator.WAIT_FOR_IMAGE_MS >= 15_000L,
            "WAIT_FOR_IMAGE_MS should allow slow image downloads to complete without false failure",
        )
    }

    @Test
    fun `settling textless pages advances claimNext without infinite spin`() {
        val settled = HashSet<Int>()
        val firstOrder = LiveReaderTranslator.computeClaimOrder(
            focusIndex = 0,
            pageCount = 5,
            ahead = 3,
            behind = 1,
            wholeChapter = false,
            alreadySettled = settled,
        )
        assertEquals(listOf(0, 1, 2, 3), firstOrder)

        // Marking page 0 as settled (e.g., textless watermark page) skips 0 cleanly on next claim.
        settled += 0
        val nextOrder = LiveReaderTranslator.computeClaimOrder(
            focusIndex = 0,
            pageCount = 5,
            ahead = 3,
            behind = 1,
            wholeChapter = false,
            alreadySettled = settled,
        )
        assertEquals(listOf(1, 2, 3), nextOrder)
        assertFalse(0 in nextOrder)
    }

    @Test
    fun `wholeChapter mode sweeps ahead then remaining behind`() {
        val order = LiveReaderTranslator.computeClaimOrder(
            focusIndex = 2,
            pageCount = 6,
            ahead = 2,
            behind = 1,
            wholeChapter = true,
            alreadySettled = setOf(2),
        )
        assertEquals(listOf(3, 4, 5, 1, 0), order)
    }

    @Test
    fun `readerPage renderedVersion tracks WebP re-renders`() {
        val page = ReaderPage(index = 4)
        assertEquals(0, page.renderedVersion)
        page.renderedVersion++
        assertEquals(1, page.renderedVersion)
        page.renderedVersion++
        assertEquals(2, page.renderedVersion)
    }
}
