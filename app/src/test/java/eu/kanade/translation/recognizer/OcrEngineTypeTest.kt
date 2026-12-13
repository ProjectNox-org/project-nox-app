package eu.kanade.translation.recognizer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.translation.TranslationPreferences

class OcrEngineTypeTest {

    @Test
    fun `recommended engine is the default for unknown preference values`() {
        assertEquals(OcrEngineType.DEFAULT_RECOMMENDED, OcrEngineType.fromPreferenceValue(-1))
        assertEquals(OcrEngineType.DEFAULT_RECOMMENDED, OcrEngineType.fromPreferenceValue(99))
    }

    @Test
    fun `invalid stored preference is reset to recommended engine`() {
        val preference = TestPreference(99)

        assertEquals(OcrEngineType.DEFAULT_RECOMMENDED, OcrEngineType.fromPref(preference))
        assertEquals(OcrEngineType.DEFAULT_RECOMMENDED.preferenceValue, preference.get())
    }

    @Test
    fun `paddle ocr and all curated engines resolve cleanly and separate local vs online`() {
        val preference = TestPreference(OcrEngineType.PADDLE_OCR.preferenceValue)

        assertEquals(OcrEngineType.PADDLE_OCR, OcrEngineType.fromPreferenceValue(1))
        assertEquals(OcrEngineType.PADDLE_OCR, OcrEngineType.fromPref(preference))
        assertEquals(OcrEngineType.PADDLE_OCR.preferenceValue, preference.get())
        assertTrue(TextRecognizerLanguage.entries.all(OcrEngineType.PADDLE_OCR::supports))
        assertTrue(TextRecognizerLanguage.entries.all(OcrEngineType.ML_KIT::supports))

        assertTrue(OcrEngineType.localEntries.all { it.isLocalOffline && !it.requiresApiKey })
        assertTrue(OcrEngineType.onlineEntries.all { it.isOnlineApi && it.requiresApiKey })
    }

    @Test
    fun `translation preferences preserve stable ocr_engine key`() {
        val preferences = TranslationPreferences(InMemoryPreferenceStore())

        assertEquals("ocr_engine", preferences.ocrEngine().key())
        assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, preferences.ocrEngine().get())
    }
}

private class TestPreference(initialValue: Int) : Preference<Int> {
    private val state = MutableStateFlow(initialValue)

    override fun key(): String = "ocr_engine"

    override fun get(): Int = state.value

    override fun set(value: Int) {
        state.value = value
    }

    override fun isSet(): Boolean = true

    override fun delete() = Unit

    override fun defaultValue(): Int = OcrEngineType.DEFAULT_RECOMMENDED.preferenceValue

    override fun changes(): Flow<Int> = state

    override fun stateIn(scope: CoroutineScope): StateFlow<Int> = state
}
