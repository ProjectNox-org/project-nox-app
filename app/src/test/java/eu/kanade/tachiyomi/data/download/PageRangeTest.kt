// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) PageRangeTest.kt (AGPL-3.0).
package eu.kanade.tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PageRangeTest {
    @Test
    fun `resume must start exactly at the saved offset`() {
        assertEquals(100L, parsePageRange("bytes 50-99/100", 50))
        assertEquals(100L, parsePageRange("Bytes 50-69/100", 50))
        assertNull(parsePageRange("bytes 49-99/100", 50))
        assertNull(parsePageRange("bytes 51-99/100", 50))
    }

    @Test
    fun `reject malformed or impossible partial responses`() {
        for (header in listOf(null, "bytes 30-20/100", "bytes 30-100/100", "bytes 30-99/*", "bytes */100")) {
            assertNull(parsePageRange(header, 30))
        }
    }
}
