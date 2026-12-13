package eu.kanade.presentation.layout

import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.domain.ui.model.TabletUiMode
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Covers the two device classes the home chrome has to get right:
 * phones (floating bottom bar) and tablets (navigation rail on the side).
 *
 * Reference devices (smallestScreenWidthDp):
 * - phone portrait, 1080x2340 @ 420dpi (Waydroid "phone" profile): 411
 * - phone portrait, typical 1080x2400 @ 440dpi: 393
 * - tablet landscape, 1874x1070 @ 160dpi (Waydroid default): 1070
 * - tablet portrait, 1600x2560 @ 320dpi: 800
 */
class HomeChromeLayoutTest {

    // region phone vs tablet

    @Test
    fun `phone profiles do not get the tablet UI`() {
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 393) shouldBe false
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 411) shouldBe false
    }

    @Test
    fun `tablet profiles get the tablet UI`() {
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 800) shouldBe true
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 1070) shouldBe true
    }

    @Test
    fun `tablet UI threshold is 720dp`() {
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 719) shouldBe false
        HomeChromeLayout.isTabletUi(smallestScreenWidthDp = 720) shouldBe true
    }

    @Test
    fun `phone reserves the floating bar height at the bottom`() {
        HomeChromeLayout.contentBottomInset(isTablet = false, barBottomPadding = 88.dp) shouldBe 88.dp
    }

    @Test
    fun `tablet reserves nothing at the bottom because the rail is on the side`() {
        HomeChromeLayout.contentBottomInset(isTablet = true, barBottomPadding = 88.dp) shouldBe 0.dp
        HomeChromeLayout.floatingOverlayBottomClearance(
            layoutStyle = AppLayoutStyle.NOX,
            isTablet = true,
            navBarBottomInset = 24.dp,
        ) shouldBe 0.dp
    }

    @Test
    fun `phone overlay bottom clearance includes pill height margin and gesture bar inset`() {
        HomeChromeLayout.floatingOverlayBottomClearance(
            layoutStyle = AppLayoutStyle.NOX,
            isTablet = false,
            navBarBottomInset = 24.dp,
        ) shouldBe 114.dp
        HomeChromeLayout.floatingOverlayBottomClearance(
            layoutStyle = AppLayoutStyle.TADAMI,
            isTablet = false,
            navBarBottomInset = 24.dp,
        ) shouldBe 110.dp
    }

    @Test
    fun `scroll tracker hides bar on sustained downward scroll and shows on upward scroll`() {
        val tracker = HomeChromeLayout.HomeBottomBarScrollTracker(
            hideThresholdPx = 24f,
            showThresholdPx = 16f,
        )
        tracker.isVisible.shouldBeTrue()

        // Minor jitter should not toggle visibility
        tracker.onPreScroll(-0.3f).shouldBeTrue()
        tracker.onPreScroll(-10f).shouldBeTrue()

        // Crossing hide threshold hides the bar
        tracker.onPreScroll(-15f).shouldBeFalse()
        tracker.isVisible.shouldBeFalse()

        // Small upward bump below threshold keeps it hidden
        tracker.onPreScroll(8f).shouldBeFalse()

        // Crossing upward threshold reveals it again
        tracker.onPreScroll(10f).shouldBeTrue()

        // Reaching top of list in onPostScroll restores it immediately
        tracker.onPreScroll(-30f).shouldBeFalse()
        tracker.onPostScroll(consumedY = 0f, availableY = 5f).shouldBeTrue()

        // Reset restores initial visible state
        tracker.onPreScroll(-30f).shouldBeFalse()
        tracker.reset()
        tracker.isVisible.shouldBeTrue()
    }

    // endregion

    // region user preference

    @Test
    fun `automatic mode uses 700dp in portrait`() {
        expected(TabletUiMode.AUTOMATIC, landscape = false, sw = 699) shouldBe false
        expected(TabletUiMode.AUTOMATIC, landscape = false, sw = 700) shouldBe true
    }

    @Test
    fun `automatic mode uses 600dp in landscape`() {
        expected(TabletUiMode.AUTOMATIC, landscape = true, sw = 599) shouldBe false
        expected(TabletUiMode.AUTOMATIC, landscape = true, sw = 600) shouldBe true
    }

    @Test
    fun `always mode forces the tablet UI on phones`() {
        expected(TabletUiMode.ALWAYS, landscape = false, sw = 393) shouldBe true
        expected(TabletUiMode.ALWAYS, landscape = true, sw = 393) shouldBe true
    }

    @Test
    fun `never mode forces the phone UI on tablets`() {
        expected(TabletUiMode.NEVER, landscape = true, sw = 1070) shouldBe false
        expected(TabletUiMode.NEVER, landscape = false, sw = 800) shouldBe false
    }

    @Test
    fun `landscape mode only follows orientation`() {
        expected(TabletUiMode.LANDSCAPE, landscape = true, sw = 393) shouldBe true
        expected(TabletUiMode.LANDSCAPE, landscape = false, sw = 1070) shouldBe false
    }

    // endregion

    // region override invariant

    /**
     * DisplayExtensions forces the configuration to the expected side of the threshold.
     * Whatever the device width, the forced value must land on the expected side.
     */
    @Test
    fun `forced configuration width always lands on the expected side`() {
        val threshold = HomeChromeLayout.TABLET_UI_REQUIRED_SCREEN_WIDTH_DP
        for (mode in TabletUiMode.entries) {
            for (landscape in listOf(false, true)) {
                for (sw in 300..1200) {
                    val want = expected(mode, landscape, sw)
                    val forced = if (want) sw.coerceAtLeast(threshold) else sw.coerceAtMost(threshold - 1)
                    HomeChromeLayout.isTabletUi(forced) shouldBe want
                }
            }
        }
    }

    // endregion

    private fun expected(mode: TabletUiMode, landscape: Boolean, sw: Int): Boolean {
        return HomeChromeLayout.expectedTabletUi(mode, isLandscape = landscape, smallestScreenWidthDp = sw)
    }
}
