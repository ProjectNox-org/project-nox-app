package eu.kanade.presentation.layout

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.domain.ui.model.TabletUiMode

/**
 * Pure layout decisions for the home chrome (navigation rail on tablets, floating bottom bar on phones).
 *
 * Kept free of Android types so it can be covered by plain JVM unit tests for both device classes.
 */
internal object HomeChromeLayout {

    /** smallestScreenWidthDp from which the tablet UI (navigation rail) is used. */
    const val TABLET_UI_REQUIRED_SCREEN_WIDTH_DP = 720

    // Some tablets report ~711dp (1600px / 2.25); accept them in portrait.
    const val TABLET_UI_MIN_SCREEN_WIDTH_PORTRAIT_DP = 700

    // Enough room for the nav rail icons in landscape.
    const val TABLET_UI_MIN_SCREEN_WIDTH_LANDSCAPE_DP = 600

    const val DEFAULT_SCROLL_HIDE_THRESHOLD_PX = 24f
    const val DEFAULT_SCROLL_SHOW_THRESHOLD_PX = 16f

    /**
     * Stateful hysteresis tracker for browser-like scroll-responsive bottom navigation bar
     * visibility: downward scroll smoothly hides the bar, upward scroll restores it immediately
     * past a small threshold without reacting to tiny touch jitter.
     */
    class HomeBottomBarScrollTracker(
        private val hideThresholdPx: Float = DEFAULT_SCROLL_HIDE_THRESHOLD_PX,
        private val showThresholdPx: Float = DEFAULT_SCROLL_SHOW_THRESHOLD_PX,
    ) {
        var isVisible: Boolean = true
            private set

        private var accumulatedDeltaY: Float = 0f

        fun onPreScroll(deltaY: Float): Boolean {
            if (deltaY in -0.5f..0.5f) return isVisible

            if (deltaY < 0f) {
                if (accumulatedDeltaY > 0f) accumulatedDeltaY = 0f
                accumulatedDeltaY += deltaY
                if (accumulatedDeltaY <= -hideThresholdPx) {
                    isVisible = false
                    accumulatedDeltaY = 0f
                }
            } else {
                if (accumulatedDeltaY < 0f) accumulatedDeltaY = 0f
                accumulatedDeltaY += deltaY
                if (accumulatedDeltaY >= showThresholdPx) {
                    isVisible = true
                    accumulatedDeltaY = 0f
                }
            }
            return isVisible
        }

        fun onPostScroll(consumedY: Float, availableY: Float): Boolean {
            // Reached the very top of the scroll container while pulling down/upward: ensure nav bar returns.
            if (availableY > 1f && consumedY == 0f) {
                isVisible = true
                accumulatedDeltaY = 0f
            }
            return isVisible
        }

        fun reset() {
            isVisible = true
            accumulatedDeltaY = 0f
        }
    }

    /** Whether the device gets the tablet UI for its configuration. */
    fun isTabletUi(smallestScreenWidthDp: Int): Boolean {
        return smallestScreenWidthDp >= TABLET_UI_REQUIRED_SCREEN_WIDTH_DP
    }

    /**
     * Whether the tablet UI should be forced on or off for the user's [mode].
     * Used to decide whether the configuration must be overridden.
     */
    fun expectedTabletUi(mode: TabletUiMode, isLandscape: Boolean, smallestScreenWidthDp: Int): Boolean {
        return when (mode) {
            TabletUiMode.AUTOMATIC -> smallestScreenWidthDp >= if (isLandscape) {
                TABLET_UI_MIN_SCREEN_WIDTH_LANDSCAPE_DP
            } else {
                TABLET_UI_MIN_SCREEN_WIDTH_PORTRAIT_DP
            }
            TabletUiMode.ALWAYS -> true
            TabletUiMode.LANDSCAPE -> isLandscape
            TabletUiMode.NEVER -> false
        }
    }

    /**
     * Bottom padding the home content must reserve for the floating bottom bar.
     * Tablets use the rail on the side, so they reserve nothing at the bottom.
     */
    fun contentBottomInset(isTablet: Boolean, barBottomPadding: Dp): Dp {
        return if (isTablet) 0.dp else barBottomPadding
    }

    /**
     * Inner scroll-list bottom contentPadding needed so the last item can scroll cleanly
     * above the overlay bottom navigation bar while earlier items pass naturally behind it.
     */
    fun floatingOverlayBottomClearance(
        layoutStyle: AppLayoutStyle,
        isTablet: Boolean,
        navBarBottomInset: Dp,
    ): Dp {
        if (isTablet) return 0.dp
        val chromeHeight = when (layoutStyle) {
            AppLayoutStyle.NOX -> 90.dp
            AppLayoutStyle.TADAMI -> 86.dp
            AppLayoutStyle.YOKAI, AppLayoutStyle.KOMIKKU, AppLayoutStyle.MIHON -> 92.dp
        }
        return chromeHeight + navBarBottomInset
    }
}
