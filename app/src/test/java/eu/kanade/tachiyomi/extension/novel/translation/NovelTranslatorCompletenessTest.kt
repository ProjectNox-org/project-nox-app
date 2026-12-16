package eu.kanade.tachiyomi.extension.novel.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NovelTranslatorCompletenessTest {

    @Test
    fun `complete translation is returned`() {
        val translated = NovelTranslator.ensureCompleteTranslation("Texto traduzido", complete = true)
        assertEquals("Texto traduzido", translated)
    }

    @Test
    fun `incomplete translation is rejected`() {
        assertThrows(IncompleteNovelTranslationException::class.java) {
            NovelTranslator.ensureCompleteTranslation("Trecho original", complete = false)
        }
    }

    @Test
    fun `arabic rtl novel translation preserves connected arabic script`() {
        val arabicSample = "استيقظ البطل في الزنزانة المظلمة ونظر إلى السيف المضيء."
        val translated = NovelTranslator.ensureCompleteTranslation(arabicSample, complete = true)
        assertEquals(arabicSample, translated)
    }
}
