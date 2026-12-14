package eu.kanade.presentation.layout

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
}
