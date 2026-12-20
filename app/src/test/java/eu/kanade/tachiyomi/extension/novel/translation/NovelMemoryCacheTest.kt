// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) NovelMemoryCacheTest.kt (AGPL-3.0).
package eu.kanade.tachiyomi.extension.novel.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelMemoryCacheTest {
    @Test
    fun `memory pressure releases contents and resets character budget`() {
        val cache = NovelMemoryCache(maxChars = 4)
        cache["a"] = "1234"
        cache.clear()
        assertNull(cache["a"])
        cache["b"] = "abcd"
        assertEquals("abcd", cache["b"])
    }

    @Test
    fun `eviction respects reads and total character budget`() {
        val cache = NovelMemoryCache(maxChars = 5)
        cache["a"] = "aa"
        cache["b"] = "bbb"
        assertEquals("aa", cache["a"])
        cache["c"] = "cc"
        assertNull(cache["b"])
        assertEquals("aa", cache["a"])
        cache["a"] = "123456"
        assertNull(cache["a"])
        assertEquals("cc", cache["c"])
    }

    @Test
    fun `chapter removal respects id boundaries and releases capacity`() {
        val cache = NovelMemoryCache(maxChars = 6)
        cache["1_pt"] = "ab"
        cache["1_en"] = "cd"
        cache["10_pt"] = "ef"
        cache.clearChapter(1)
        cache["2_pt"] = "abcd"
        assertNull(cache["1_pt"])
        assertNull(cache["1_en"])
        assertEquals("ef", cache["10_pt"])
    }

    @Test
    fun `long lines preserve unicode and punctuation at boundaries`() {
        val text = "abc😀xyz。ab!".repeat(100)
        val chunks = NovelTranslator.chunkText(text, 4)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length in 1..4 && !it.last().isHighSurrogate() })
    }

    @Test
    fun `punctuation at the beginning cannot stall splitting`() {
        assertEquals(listOf(".a", "bc"), NovelTranslator.chunkText(".abc", 2))
    }
}
