package mihon.core.migration.migrations

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class TranslationFontMigrationTest {

    @Test
    fun `supported font values remain unchanged`() {
        listOf(1, 3, 4, 5, 6, 7, 8, 9).forEach { value ->
            val preference = InMemoryPreferenceStore().getInt("translation_font", 3)
            preference.set(value)

            TranslationFontMigration().migrate(preference)

            assertEquals(value, preference.get())
            assertTrue(preference.isSet())
        }
    }

    @Test
    fun `legacy anime ace and comic font values migrate to Bubble Sans`() {
        listOf(0, 2).forEach { legacy ->
            val preference = InMemoryPreferenceStore().getInt("translation_font", 3)
            preference.set(legacy)

            TranslationFontMigration().migrate(preference)

            assertEquals(3, preference.get())
        }
    }

    @Test
    fun `unknown font values migrate to Bubble Sans`() {
        listOf(-1, 99).forEach { value ->
            val preference = InMemoryPreferenceStore().getInt("translation_font", 3)
            preference.set(value)

            TranslationFontMigration().migrate(preference)

            assertEquals(3, preference.get())
        }
    }

    @Test
    fun `unset preference remains at Bubble Sans default`() {
        val preference = InMemoryPreferenceStore().getInt("translation_font", 3)

        TranslationFontMigration().migrate(preference)

        assertEquals(3, preference.get())
        assertFalse(preference.isSet())
    }
}
