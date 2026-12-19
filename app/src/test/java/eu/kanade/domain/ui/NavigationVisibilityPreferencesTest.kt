package eu.kanade.domain.ui

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class NavigationVisibilityPreferencesTest {

    @Test
    fun `navigation visibility toggles default to false and reset cleanly in restoreNoxDefaults`() {
        val store = InMemoryPreferenceStore()
        val prefs = UiPreferences(store)

        assertFalse(prefs.hideNovels.get())
        assertFalse(prefs.hideFeedTab.get())
        assertFalse(prefs.moveHistoryToMore.get())

        prefs.hideNovels.set(true)
        prefs.hideFeedTab.set(true)
        prefs.moveHistoryToMore.set(true)

        prefs.restoreNoxDefaults()

        assertFalse(prefs.hideNovels.get())
        assertFalse(prefs.hideFeedTab.get())
        assertFalse(prefs.moveHistoryToMore.get())
    }
}
