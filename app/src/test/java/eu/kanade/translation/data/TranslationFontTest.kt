package eu.kanade.translation.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class TranslationFontTest {

    @Test
    fun `stable values preserve existing choices and normalize legacy defaults to Bubble Sans`() {
        assertEquals(3, TranslationFont.DEFAULT.preferenceValue)
        assertEquals(1, TranslationFont.MANGA_MASTER_BB.preferenceValue)
        assertEquals(3, TranslationFont.BUBBLE_SANS.preferenceValue)
        assertEquals(4, TranslationFont.COMIC_SPICE.preferenceValue)
        assertEquals(5, TranslationFont.BALSAMIQ_SANS.preferenceValue)
        assertEquals(6, TranslationFont.COMIC_NEUE.preferenceValue)
        assertEquals(7, TranslationFont.BANGERS.preferenceValue)
        assertEquals(8, TranslationFont.PATRICK_HAND.preferenceValue)
        assertEquals(9, TranslationFont.COMIC_NEUE_ITALIC.preferenceValue)

        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPreferenceValue(0))
        assertEquals(TranslationFont.MANGA_MASTER_BB, TranslationFont.fromPreferenceValue(1))
        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPreferenceValue(2))
        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPreferenceValue(3))
        assertEquals(TranslationFont.COMIC_SPICE, TranslationFont.fromPreferenceValue(4))
        assertEquals(TranslationFont.BALSAMIQ_SANS, TranslationFont.fromPreferenceValue(5))
        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPreferenceValue(99))
    }

    @Test
    fun `settings order contains no legacy comic or missing-PTBR anime ace entry`() {
        assertEquals(
            listOf(3, 1, 6, 7, 8, 9, 4, 5),
            TranslationFont.selectableEntries.map(TranslationFont::preferenceValue),
        )
        assertFalse(TranslationFont.selectableEntries.any { it.label == "Comic Font" })
    }

    @Test
    fun `stored legacy comic value is normalized`() {
        val pref = InMemoryPreferenceStore().getInt("translation_font", 3)
        pref.set(2)

        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPref(pref))
        assertEquals(3, pref.get())
    }

    @Test
    fun `stored unknown value is normalized`() {
        val pref = InMemoryPreferenceStore().getInt("translation_font", 3)
        pref.set(99)

        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.fromPref(pref))
        assertEquals(3, pref.get())
    }
}
