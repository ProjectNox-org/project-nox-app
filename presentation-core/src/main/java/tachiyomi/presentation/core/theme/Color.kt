package tachiyomi.presentation.core.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Provides the active indicator accent resolved by the current app theme (Nox gold only on Nox brand themes). */
val LocalActiveAccentColor = staticCompositionLocalOf<Color?> { null }

val ColorScheme.active: Color
    @Composable
    get() = LocalActiveAccentColor.current ?: primary
