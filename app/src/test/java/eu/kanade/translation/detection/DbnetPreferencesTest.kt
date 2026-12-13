package eu.kanade.translation.detection

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.translation.TranslationPreferences

class DbnetPreferencesTest {
    @Test fun `new detector preference is independent and off by default while advanced inpaint defaults on`() {
        val preferences = TranslationPreferences(InMemoryPreferenceStore())
        assertFalse(preferences.dbnetExperimental().get())
        assertEquals("dbnet_experimental", preferences.dbnetExperimental().key())
        val aotPref = preferences.inpainterAot()
        assertTrue(aotPref.get())
        assertEquals("inpainter_aot", aotPref.key())
        aotPref.set(false)
        assertFalse(aotPref.get())
        assertEquals(9, preferences.ocrEngine().get())
        assertEquals("ocr_engine", preferences.ocrEngine().key())
    }
}
