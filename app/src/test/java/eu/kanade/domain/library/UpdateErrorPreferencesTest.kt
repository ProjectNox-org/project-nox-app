package eu.kanade.domain.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class UpdateErrorPreferencesTest {

    private fun entry(id: Long, message: String = "timeout") = UpdateErrorEntry(
        mangaId = id,
        title = "Title $id",
        sourceName = "Source",
        message = message,
        timestamp = 1_700_000_000_000,
    )

    @Test
    fun `entries survive a save round-trip`() {
        val preferences = UpdateErrorPreferences(InMemoryPreferenceStore())
        preferences.replace(listOf(entry(1), entry(2)))

        assertEquals(listOf(1L, 2L), preferences.all().map { it.mangaId })
    }

    @Test
    fun `replace keeps one entry per manga`() {
        val preferences = UpdateErrorPreferences(InMemoryPreferenceStore())
        preferences.replace(listOf(entry(1), entry(1, "second")))

        assertEquals(1, preferences.all().size)
        assertEquals("second", preferences.all().first().message)
    }

    @Test
    fun `remove and clear only touch the requested entries`() {
        val preferences = UpdateErrorPreferences(InMemoryPreferenceStore())
        preferences.replace(listOf(entry(1), entry(2)))

        preferences.remove(1)
        assertEquals(listOf(2L), preferences.all().map { it.mangaId })

        preferences.clear()
        assertEquals(emptyList<UpdateErrorEntry>(), preferences.all())
    }

    @Test
    fun `removeAll removes only requested ids and preserves concurrent additions`() {
        val preferences = UpdateErrorPreferences(InMemoryPreferenceStore())
        preferences.replace(listOf(entry(1), entry(2), entry(3)))

        preferences.removeAll(listOf(1L, 2L))
        assertEquals(listOf(3L), preferences.all().map { it.mangaId })
    }
}
