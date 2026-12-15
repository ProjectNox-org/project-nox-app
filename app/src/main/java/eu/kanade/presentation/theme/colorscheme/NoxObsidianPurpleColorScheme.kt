package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Official Project Nox "Obsidian Purple" visual identity palette.
 * Derived directly from `configs/noctalia/palettes/ObsidianPurple.json` (nox-arch-install)
 * and `identidade-mestre.json` / `projectnox.org` design tokens.
 *
 * Obsidian purple (`#9333EA` / `#581C87`) and deep obsidian black (`#090610` / `#120A1F`)
 * dominate surfaces and components, while golden amber (`#FBBF24` with `#1F1402` text) acts as
 * the signature accent on tertiary highlights, active badges, and key CTAs.
 */
internal object NoxObsidianPurpleColorScheme : BaseColorScheme() {

    override val surfaceContainer = Color(0xFF0A0612)
    override val surfaceContainerHigh = Color(0xFF120B20)
    override val surfaceContainerHighest = Color(0xFF1B1130)

    override val darkScheme = darkColorScheme(
        primary = Color(0xFF9333EA),
        onPrimary = Color(0xFFFAF5FF),
        primaryContainer = Color(0xFF581C87),
        onPrimaryContainer = Color(0xFFF3E8FF),
        inversePrimary = Color(0xFF6B21A8),

        secondary = Color(0xFFC4B5FD),
        onSecondary = Color(0xFF160B2B),
        secondaryContainer = Color(0xFF2E1065),
        onSecondaryContainer = Color(0xFFE9D5FF),

        tertiary = Color(0xFFFBBF24),
        onTertiary = Color(0xFF1F1402),
        tertiaryContainer = Color(0xFF3D2B0A),
        onTertiaryContainer = Color(0xFFFDE68A),

        background = Color(0xFF130B24),
        onBackground = Color(0xFFF5F2FF),
        surface = Color(0xFF150C28),
        onSurface = Color(0xFFF5F2FF),
        surfaceVariant = Color(0xFF2B1C49),
        onSurfaceVariant = Color(0xFFD8C8FA),
        surfaceTint = Color(0xFF9333EA),
        inverseSurface = Color(0xFFF5F2FF),
        inverseOnSurface = Color(0xFF150C28),

        outline = Color(0xFF9278C4),
        outlineVariant = Color(0xFF422C69),

        error = Color(0xFFFB7185),
        onError = Color(0xFF2B0610),
        errorContainer = Color(0xFF5E1125),
        onErrorContainer = Color(0xFFFFE4E6),

        scrim = Color(0xFF06030D),

        surfaceDim = Color(0xFF0F081D),
        surfaceBright = Color(0xFF362459),
        surfaceContainerLowest = Color(0xFF0E081B),
        surfaceContainerLow = Color(0xFF190F2E),
        surfaceContainer = Color(0xFF21143B),
        surfaceContainerHigh = Color(0xFF2B1B4C),
        surfaceContainerHighest = Color(0xFF36235E),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF6B21A8),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFE9D5FF),
        onPrimaryContainer = Color(0xFF2E1065),
        inversePrimary = Color(0xFFC4B5FD),

        secondary = Color(0xFF5B21B6),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFEDE9FE),
        onSecondaryContainer = Color(0xFF1E1B4B),

        tertiary = Color(0xFFD97706),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFFEF3C7),
        onTertiaryContainer = Color(0xFF451A03),

        background = Color(0xFFFAF8FF),
        onBackground = Color(0xFF160D26),
        surface = Color(0xFFFAF8FF),
        onSurface = Color(0xFF160D26),
        surfaceVariant = Color(0xFFEDE7F8),
        onSurfaceVariant = Color(0xFF4B3B6B),
        surfaceTint = Color(0xFF7C3AED),
        inverseSurface = Color(0xFF1B122C),
        inverseOnSurface = Color(0xFFF5F2FF),

        outline = Color(0xFF7B68A0),
        outlineVariant = Color(0xFFCBBCE6),

        error = Color(0xFFBE123C),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFE4E6),
        onErrorContainer = Color(0xFF4C0519),

        scrim = Color(0xFF000000),

        surfaceDim = Color(0xFFE4DCF4),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF5F1FC),
        surfaceContainer = Color(0xFFEFE9FA),
        surfaceContainerHigh = Color(0xFFE8E0F6),
        surfaceContainerHighest = Color(0xFFE0D5F2),
    )
}
