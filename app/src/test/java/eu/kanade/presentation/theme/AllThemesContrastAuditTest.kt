package eu.kanade.presentation.theme

import androidx.compose.ui.graphics.Color
import eu.kanade.domain.ui.model.AppTheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AllThemesContrastAuditTest {

    @Test
    fun `all 46 static themes across dark light and amoled satisfy WCAG AA after guard`() {
        val themes = auditableStaticThemes
        assertEquals(46, themes.size, "Expected exactly 46 compatible static themes")

        val failures = mutableListOf<String>()
        for (appTheme in themes) {
            for ((isDark, isAmoled, modeLabel) in listOf(
                Triple(true, false, "dark"),
                Triple(true, true, "amoled"),
                Triple(false, false, "light"),
            )) {
                val s = getStaticThemeColorSchemeForAudit(appTheme, isDark, isAmoled)
                val tag = "${appTheme.name}.$modeLabel"

                fun check(label: String, fg: Color, bg: Color, minRatio: Float) {
                    val ratio = contrastRatio(fg, bg)
                    if (ratio + 0.01f < minRatio) {
                        failures += "$tag $label=${"%.2f".format(ratio)} < $minRatio"
                    }
                }

                // Normal text >= 4.5:1
                check("onBackground/background", s.onBackground, s.background, 4.5f)
                check("onSurface/surface", s.onSurface, s.surface, 4.5f)
                check("onSurface/surfaceContainer", s.onSurface, s.surfaceContainer, 4.5f)
                check("onSurfaceVariant/surface", s.onSurfaceVariant, s.surface, 4.5f)
                check("onSurfaceVariant/surfaceVariant", s.onSurfaceVariant, s.surfaceVariant, 4.5f)
                check("onSurfaceVariant/surfaceContainer", s.onSurfaceVariant, s.surfaceContainer, 4.5f)
                check("onSurfaceVariant/surfaceContainerHigh", s.onSurfaceVariant, s.surfaceContainerHigh, 4.5f)
                check("onPrimary/primary", s.onPrimary, s.primary, 4.5f)
                check("onSecondary/secondary", s.onSecondary, s.secondary, 4.5f)
                check("onTertiary/tertiary", s.onTertiary, s.tertiary, 4.5f)
                check("onError/error", s.onError, s.error, 4.5f)
                check("onPrimaryContainer/primaryContainer", s.onPrimaryContainer, s.primaryContainer, 4.5f)
                check("onSecondaryContainer/secondaryContainer", s.onSecondaryContainer, s.secondaryContainer, 4.5f)
                check("onTertiaryContainer/tertiaryContainer", s.onTertiaryContainer, s.tertiaryContainer, 4.5f)
                check("onErrorContainer/errorContainer", s.onErrorContainer, s.errorContainer, 4.5f)

                // Graphical controls / icons / outlines >= 3.0:1
                check("primary/background", s.primary, s.background, 3.0f)
                check("primary/surfaceContainer", s.primary, s.surfaceContainer, 3.0f)
                check("tertiary/background", s.tertiary, s.background, 3.0f)
                check("tertiary/surfaceContainer", s.tertiary, s.surfaceContainer, 3.0f)
                check("outline/surfaceContainer", s.outline, s.surfaceContainer, 3.0f)
            }
        }
        assertTrue(failures.isEmpty(), "WCAG AA failures (${failures.size}):\n${failures.take(30).joinToString("\n")}")
    }

    @Test
    fun `nox obsidian purple dark palette remains bit-for-bit untouched`() {
        val raw = eu.kanade.presentation.theme.colorscheme.NoxObsidianPurpleColorScheme.getColorScheme(
            isDark = true,
            isAmoled = false,
            overrideDarkSurfaceContainers = true,
        )
        val guarded = enforceWcagContrast(raw, isDark = true)
        assertEquals(raw.background, guarded.background)
        assertEquals(raw.primary, guarded.primary)
        assertEquals(raw.onPrimary, guarded.onPrimary)
        assertEquals(raw.tertiary, guarded.tertiary)
        assertEquals(raw.onTertiary, guarded.onTertiary)
        assertEquals(raw.onBackground, guarded.onBackground)
        assertEquals(raw.onSurfaceVariant, guarded.onSurfaceVariant)
    }

    @Test
    fun `custom accent overrides pass WCAG AA including problematic light mid-tones`() {
        val baseDark = getStaticThemeColorSchemeForAudit(AppTheme.NOX_OBSIDIAN_PURPLE, isDark = true, isAmoled = false)
        val baseLight = getStaticThemeColorSchemeForAudit(AppTheme.NOX_OBSIDIAN_PURPLE, isDark = false, isAmoled = false)
        for (hex in listOf("#bd93f9", "#d97706", "#e0407e", "#ffff00", "#111111", "#888888")) {
            val c = parseAccentHex(hex)!!
            val d = enforceWcagContrast(applySecondaryAccentOverride(applyAccentOverride(baseDark, c, true), c, true), true)
            val l = enforceWcagContrast(applySecondaryAccentOverride(applyAccentOverride(baseLight, c, false), c, false), false)
            assertTrue(contrastRatio(d.onPrimary, d.primary) >= 4.5f, "dark $hex onPrimary")
            assertTrue(contrastRatio(d.primary, d.background) >= 3.0f, "dark $hex primary/bg")
            assertTrue(contrastRatio(l.onPrimary, l.primary) >= 4.5f, "light $hex onPrimary")
            assertTrue(contrastRatio(l.primary, l.background) >= 3.0f, "light $hex primary/bg")
        }
    }

    @Test
    fun `active indicator uses Nox gold only on Nox brand themes and primary on other themes`() {
        val noxPrimary = Color(0xFF9333EA)
        val nordPrimary = Color(0xFF88C0D0)
        val gruvboxPrimary = Color(0xFFAF3A03)
        val solarizedPrimary = Color(0xFF268BD2)
        assertEquals(NoxSecondaryAccent, resolveActiveIndicatorColor(AppTheme.NOX_OBSIDIAN_PURPLE, noxPrimary, null, isDark = true))
        assertEquals(Color(0xFFB45309), resolveActiveIndicatorColor(AppTheme.NOX_OBSIDIAN_PURPLE, noxPrimary, null, isDark = false))
        assertEquals(NoxSecondaryAccent, resolveActiveIndicatorColor(AppTheme.ONYX_GOLD, noxPrimary, null, isDark = true))
        assertEquals(nordPrimary, resolveActiveIndicatorColor(AppTheme.NORD, nordPrimary, null, isDark = true))
        assertEquals(gruvboxPrimary, resolveActiveIndicatorColor(AppTheme.GRUVBOX_LIGHT, gruvboxPrimary, null, isDark = false))
        assertEquals(solarizedPrimary, resolveActiveIndicatorColor(AppTheme.SOLARIZED_LIGHT, solarizedPrimary, null, isDark = false))
        val custom = Color(0xFF00E5FF)
        assertEquals(custom, resolveActiveIndicatorColor(AppTheme.NORD, nordPrimary, custom, isDark = true))
    }
}
