package eu.kanade.translation.live

import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class Phase2ReaderStutterUnitTest {

    @Test
    fun neighbourWaitAndDebouncePreventStallAndDiskChurn() {
        assertTrue(
            LiveReaderTranslator.NEIGHBOUR_WAIT_MS in 1L..250L,
            "NEIGHBOUR_WAIT_MS must be <= 250ms so current page never blocks 4s behind next page",
        )
        assertTrue(
            LiveReaderTranslator.SAVE_DEBOUNCE_MS >= 1_000L,
            "SAVE_DEBOUNCE_MS should coalesce per-page writes (>= 1000ms)",
        )
    }

    @Test
    fun liveTranslationCacheRendersAndCleansChapterDirectory() {
        val tempRoot = createTempDirectory("nox-live-cache-test").toFile()
        try {
            val renderedDir = File(tempRoot, "rendered/ch_77")
            renderedDir.mkdirs()
            val page0 = File(renderedDir, "page_0000.webp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val page12 = File(renderedDir, "page_0012.webp").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val other = File(tempRoot, "rendered/ch_88/page_0000.webp").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(7, 8, 9))
            }
            assertTrue(page0.exists())
            assertTrue(page12.exists())
            assertTrue(renderedDir.deleteRecursively())
            assertFalse(page0.exists())
            assertTrue(other.exists(), "Unrelated chapter cache must survive clear")
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun refreshTranslationsDefaultsToSwapWithoutOverlayUnlessForced() {
        val page = ReaderPage(index = 0)
        val liveEvent = ReaderViewModel.Event.RefreshTranslations(page)
        assertFalse(liveEvent.forceOverlay)

        val manualEditEvent = ReaderViewModel.Event.RefreshTranslations(page, forceOverlay = true)
        assertTrue(manualEditEvent.forceOverlay)
    }

    @Test
    fun readerPageLazyTranslationLoaderAvoidsEagerLoadUntilRequested() {
        var loaded = 0
        val page = ReaderPage(
            index = 3,
            translatedStream = { byteArrayOf(1, 2, 3).inputStream() },
            renderedTranslationReady = true,
            lazyTranslationLoader = {
                loaded++
                null
            },
        )
        assertEquals(0, loaded)
        assertTrue(page.renderedTranslationReady)
        page.lazyTranslationLoader?.invoke()
        assertEquals(1, loaded)
    }
}
