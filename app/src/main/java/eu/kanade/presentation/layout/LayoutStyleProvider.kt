package eu.kanade.presentation.layout

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppLayoutStyle

/**
 * Provides the active [AppLayoutStyle] across the home shell, library, and More screens.
 */
val LocalAppLayoutStyle = staticCompositionLocalOf { AppLayoutStyle.NOX }

/**
 * Callback provided when [AppLayoutStyle.YOKAI] is active so top bars can trigger the
 * quick overflow sheet/dialog directly without a bottom More tab.
 */
val LocalOpenYokaiOverflow = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Bottom padding occupied by [eu.kanade.tachiyomi.ui.home.HomeScreen]'s bottom navigation bar
 * (especially the floating pill bar) so internal scroll containers and [SnackbarHost]s clear it
 * cleanly while still letting scrollable content flow underneath the translucent overlay.
 */
val LocalHomeBottomBarPadding = staticCompositionLocalOf { 0.dp }

/**
 * Scroll connection provided by [eu.kanade.tachiyomi.ui.home.HomeScreen] on phone viewports so
 * tabs hide the floating bottom bar when scrolling down and reveal it when scrolling back up.
 */
val LocalHomeBottomBarScrollConnection = staticCompositionLocalOf<NestedScrollConnection?> { null }
