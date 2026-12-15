package eu.kanade.tachiyomi.ui.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NovelListTokenTest {

    @Test
    fun `session field takes priority over a different bearer token`() {
        val input = """Bearer eyJdemo.payload.signature {"access_token": "fixture"}"""
        assertEquals("fixture", normalizeNovelListToken(input))
    }

    @Test
    fun `raw bearer fallback requires three nonempty segments`() {
        assertEquals("eyJdemo.payload.signature", normalizeNovelListToken("  Bearer eyJdemo.payload.signature "))
        assertNull(normalizeNovelListToken("Bearer eyJdemo.payload."))
        assertNull(normalizeNovelListToken(" "))
    }
}
