package eu.kanade.tachiyomi.ui.browse.feed

import eu.kanade.domain.feed.SourceFilterSerializer
import eu.kanade.presentation.layout.HomeChromeLayout
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowseScrollAndFeedFilterTest {

    @Test
    fun `browse quick actions tracker hides on downward scroll and recovers at any position on upward scroll`() {
        val tracker = HomeChromeLayout.HomeBottomBarScrollTracker(
            hideThresholdPx = 42f,
            showThresholdPx = 20f,
        )
        assertTrue(tracker.isVisible)

        // Small jitter (<42px) must not toggle visibility
        assertTrue(tracker.onPreScroll(-15f))
        assertTrue(tracker.onPreScroll(-20f))
        // Exceeding 42px downward collapses the header bar
        assertFalse(tracker.onPreScroll(-10f))

        // Tiny upward jitter (<20px) stays collapsed
        assertFalse(tracker.onPreScroll(12f))
        // Deliberate upward gesture reveals controls without requiring scroll-to-top
        assertTrue(tracker.onPreScroll(12f))

        // Reset and reaching top unconsumed overscroll restores visibility
        assertFalse(tracker.onPreScroll(-50f))
        assertTrue(tracker.onPostScroll(consumedY = 0f, availableY = 8f))
    }

    @Test
    fun `feed custom filter serialization round-trips source filters cleanly for Issue 60`() {
        val statusOptions = arrayOf("All", "Ongoing", "Completed")
        val defaults = FilterList(
            object : Filter.Select<String>("Status", statusOptions, state = 0) {},
            object : Filter.CheckBox("Action", state = false) {},
        )
        val edited = FilterList(
            object : Filter.Select<String>("Status", statusOptions, state = 1) {},
            object : Filter.CheckBox("Action", state = true) {},
        )

        val serialized = SourceFilterSerializer.serialize(edited, defaults)
        assertTrue(serialized.isNotBlank())

        val target = FilterList(
            object : Filter.Select<String>("Status", statusOptions, state = 0) {},
            object : Filter.CheckBox("Action", state = false) {},
        )
        val report = SourceFilterSerializer.applyTo(target, serialized)
        assertEquals(2, report.appliedCount)
        assertEquals(1, (target.list[0] as Filter.Select<*>).state)
        assertTrue((target.list[1] as Filter.CheckBox).state)
    }
}
