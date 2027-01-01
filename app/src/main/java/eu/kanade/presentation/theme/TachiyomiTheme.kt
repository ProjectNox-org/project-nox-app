package eu.kanade.presentation.theme

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.DynamicScheme
import com.materialkolor.toColorScheme
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.colorscheme.AuroraColorScheme
import eu.kanade.presentation.theme.colorscheme.AuroraPrimeColorScheme
import eu.kanade.presentation.theme.colorscheme.AutumnColorScheme
import eu.kanade.presentation.theme.colorscheme.BaseColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinFrappeColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinLatteColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinMacchiatoColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinMochaColorScheme
import eu.kanade.presentation.theme.colorscheme.CloudflareColorScheme
import eu.kanade.presentation.theme.colorscheme.CottoncandyColorScheme
import eu.kanade.presentation.theme.colorscheme.DoomColorScheme
import eu.kanade.presentation.theme.colorscheme.DraculaColorScheme
import eu.kanade.presentation.theme.colorscheme.EventHorizonColorScheme
import eu.kanade.presentation.theme.colorscheme.EverforestColorScheme
import eu.kanade.presentation.theme.colorscheme.GreenAppleColorScheme
import eu.kanade.presentation.theme.colorscheme.GruvboxDarkColorScheme
import eu.kanade.presentation.theme.colorscheme.GruvboxLightColorScheme
import eu.kanade.presentation.theme.colorscheme.KanagawaColorScheme
import eu.kanade.presentation.theme.colorscheme.LatticeProtocolColorScheme
import eu.kanade.presentation.theme.colorscheme.LavenderColorScheme
import eu.kanade.presentation.theme.colorscheme.MatrixColorScheme
import eu.kanade.presentation.theme.colorscheme.MidnightDuskColorScheme
import eu.kanade.presentation.theme.colorscheme.MochaColorScheme
import eu.kanade.presentation.theme.colorscheme.MonetColorScheme
import eu.kanade.presentation.theme.colorscheme.MonochromeColorScheme
import eu.kanade.presentation.theme.colorscheme.NebulaTideColorScheme
import eu.kanade.presentation.theme.colorscheme.NeonColorScheme
import eu.kanade.presentation.theme.colorscheme.NordColorScheme
import eu.kanade.presentation.theme.colorscheme.NoxObsidianPurpleColorScheme
import eu.kanade.presentation.theme.colorscheme.OnyxColorScheme
import eu.kanade.presentation.theme.colorscheme.OnyxGoldColorScheme
import eu.kanade.presentation.theme.colorscheme.OrchidColorScheme
import eu.kanade.presentation.theme.colorscheme.RosePineColorScheme
import eu.kanade.presentation.theme.colorscheme.SakuraNoirColorScheme
import eu.kanade.presentation.theme.colorscheme.SapphireColorScheme
import eu.kanade.presentation.theme.colorscheme.SolarizedDarkColorScheme
import eu.kanade.presentation.theme.colorscheme.SolarizedLightColorScheme
import eu.kanade.presentation.theme.colorscheme.StrawberryColorScheme
import eu.kanade.presentation.theme.colorscheme.TachiyomiColorScheme
import eu.kanade.presentation.theme.colorscheme.TakoColorScheme
import eu.kanade.presentation.theme.colorscheme.TealTurqoiseColorScheme
import eu.kanade.presentation.theme.colorscheme.TidalWaveColorScheme
import eu.kanade.presentation.theme.colorscheme.TokyoNightColorScheme
import eu.kanade.presentation.theme.colorscheme.TwilightColorScheme
import eu.kanade.presentation.theme.colorscheme.VoidRedColorScheme
import eu.kanade.presentation.theme.colorscheme.YinYangColorScheme
import eu.kanade.presentation.theme.colorscheme.YotsubaColorScheme
import tachiyomi.presentation.core.theme.LocalActiveAccentColor
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

import tachiyomi.presentation.core.util.collectAsState

val NoxSecondaryAccent = Color(0xFFFBBF24)
val NoxSecondaryAccentLight = Color(0xFFD97706)

val LocalNoxSecondaryAccent = staticCompositionLocalOf { NoxSecondaryAccent }
val LocalAppTheme = staticCompositionLocalOf { AppTheme.NOX_OBSIDIAN_PURPLE }

fun isNoxBrandTheme(appTheme: AppTheme): Boolean =
    appTheme == AppTheme.NOX_OBSIDIAN_PURPLE || appTheme == AppTheme.ONYX_GOLD

fun resolveActiveIndicatorColor(
    appTheme: AppTheme,
    palettePrimary: Color,
    secondaryAccentOverride: Color?,
    isDark: Boolean,
): Color = when {
    secondaryAccentOverride != null -> secondaryAccentOverride
    isNoxBrandTheme(appTheme) -> if (isDark) NoxSecondaryAccent else Color(0xFFB45309)
    else -> palettePrimary
}

fun resolveNoxSecondaryAccent(
    customSecondaryHex: String,
    fallback: Color = NoxSecondaryAccent,
): Color = parseAccentHex(customSecondaryHex) ?: fallback

/**
 * WCAG 2.1 relative contrast ratio between two sRGB colors (range 1f..21f).
 */
fun contrastRatio(foreground: Color, background: Color): Float {
    val l1 = foreground.luminance()
    val l2 = background.luminance()
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * Returns whichever candidate foreground achieves the higher WCAG contrast ratio against [background].
 */
fun pickReadableForeground(
    background: Color,
    darkForeground: Color = Color(0xFF140F00),
    lightForeground: Color = Color(0xFFFAF5FF),
): Color {
    return if (contrastRatio(darkForeground, background) >= contrastRatio(lightForeground, background)) {
        darkForeground
    } else {
        lightForeground
    }
}

@Composable
fun TachiyomiTheme(
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    applyCustomAccent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val savedAppTheme by uiPreferences.appTheme.collectAsState()
    val savedAmoled by uiPreferences.themeDarkAmoled.collectAsState()
    BaseTachiyomiTheme(
        appTheme = appTheme ?: savedAppTheme,
        isAmoled = amoled ?: savedAmoled,
        applyCustomAccent = applyCustomAccent,
        content = content,
    )
}

/** Theme with dynamic seed color extracted from entry cover */
@Composable
fun TachiyomiTheme(
    seedColor: Color?,
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val savedThemeCoverBased by uiPreferences.themeCoverBased.collectAsState()
    val savedAppTheme by uiPreferences.appTheme.collectAsState()
    val savedAmoled by uiPreferences.themeDarkAmoled.collectAsState()
    val customAccentHex by uiPreferences.customAccentHex.collectAsState()
    val customSecondaryAccentHex by uiPreferences.customSecondaryAccentHex.collectAsState()
    val isDark = isSystemInDarkTheme()
    val isAmoled = amoled ?: savedAmoled

    if (seedColor != null && savedThemeCoverBased) {
        val secondaryAccentOverride = remember(customSecondaryAccentHex) {
            parseAccentHex(customSecondaryAccentHex)
        }
        val resolvedSecondaryAccent = secondaryAccentOverride ?: NoxSecondaryAccent
        val colorScheme = remember(seedColor, isDark, isAmoled, customAccentHex, secondaryAccentOverride) {
            val base = DynamicScheme(
                seedColor = seedColor,
                isDark = isDark,
                specVersion = ColorSpec.SpecVersion.SPEC_2025,
                style = PaletteStyle.Fidelity,
            ).toColorScheme(isAmoled = isAmoled)
            val withPrimary = parseAccentHex(customAccentHex)?.let { applyAccentOverride(base, it, isDark) } ?: base
            val withSecondary = secondaryAccentOverride?.let { applySecondaryAccentOverride(withPrimary, it, isDark) } ?: withPrimary
            enforceWcagContrast(withSecondary, isDark)
        }
        val resolvedTheme = appTheme ?: savedAppTheme
        val resolvedActiveColor = resolveActiveIndicatorColor(
            appTheme = resolvedTheme,
            palettePrimary = colorScheme.primary,
            secondaryAccentOverride = secondaryAccentOverride,
            isDark = isDark,
        )
        CompositionLocalProvider(
            LocalNoxSecondaryAccent provides (secondaryAccentOverride ?: if (isNoxBrandTheme(resolvedTheme)) resolvedSecondaryAccent else colorScheme.primary),
            LocalAppTheme provides resolvedTheme,
            LocalActiveAccentColor provides resolvedActiveColor,
        ) {
            MaterialExpressiveTheme(
                colorScheme = colorScheme,
                content = content,
            )
        }
    } else {
        BaseTachiyomiTheme(
            appTheme = appTheme ?: savedAppTheme,
            isAmoled = isAmoled,
            applyCustomAccent = true,
            content = content,
        )
    }
}

@Composable
fun TachiyomiPreviewTheme(
    appTheme: AppTheme = AppTheme.DEFAULT,
    isAmoled: Boolean = false,
    content: @Composable () -> Unit,
) = BaseTachiyomiTheme(appTheme, isAmoled, applyCustomAccent = false, content = content)

@Composable
private fun BaseTachiyomiTheme(
    appTheme: AppTheme,
    isAmoled: Boolean,
    applyCustomAccent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val customAccentHex by uiPreferences.customAccentHex.collectAsState()
    val customSecondaryAccentHex by uiPreferences.customSecondaryAccentHex.collectAsState()
    val accentOverride = if (applyCustomAccent) parseAccentHex(customAccentHex) else null
    val secondaryAccentOverride = if (applyCustomAccent) parseAccentHex(customSecondaryAccentHex) else null
    val resolvedSecondaryAccent = secondaryAccentOverride ?: if (isDark) NoxSecondaryAccent else NoxSecondaryAccentLight

    val palette = remember(appTheme, isDark, isAmoled, accentOverride, secondaryAccentOverride) {
        val base = getThemeColorScheme(
            context = context,
            appTheme = appTheme,
            isDark = isDark,
            isAmoled = isAmoled,
        )
        val withPrimary = accentOverride?.let { applyAccentOverride(base, it, isDark) } ?: base
        val withSecondary = secondaryAccentOverride?.let { applySecondaryAccentOverride(withPrimary, it, isDark) } ?: withPrimary
        enforceWcagContrast(withSecondary, isDark)
    }
    val resolvedActiveColor = remember(appTheme, palette.primary, secondaryAccentOverride, isDark) {
        resolveActiveIndicatorColor(
            appTheme = appTheme,
            palettePrimary = palette.primary,
            secondaryAccentOverride = secondaryAccentOverride,
            isDark = isDark,
        )
    }
    val effectiveSecondaryAccent = secondaryAccentOverride
        ?: if (isNoxBrandTheme(appTheme)) resolvedSecondaryAccent else palette.primary
    // Adapted from Yōmotsu v0.24.0 (Apache-2.0): smooth reactive theme palette transitions without Activity recreate.
    val spec = tween<Color>(durationMillis = 260)
    CompositionLocalProvider(
        LocalNoxSecondaryAccent provides effectiveSecondaryAccent,
        LocalAppTheme provides appTheme,
        LocalActiveAccentColor provides resolvedActiveColor,
    ) {
        MaterialExpressiveTheme(
            colorScheme = palette.copy(
                primary = animateColorAsState(palette.primary, spec, label = "themePrimary").value,
                onPrimary = animateColorAsState(palette.onPrimary, spec, label = "themeOnPrimary").value,
                primaryContainer = animateColorAsState(palette.primaryContainer, spec, label = "themePrimaryContainer").value,
                onPrimaryContainer = animateColorAsState(palette.onPrimaryContainer, spec, label = "themeOnPrimaryContainer").value,
                tertiary = animateColorAsState(palette.tertiary, spec, label = "themeTertiary").value,
                surface = animateColorAsState(palette.surface, spec, label = "themeSurface").value,
                onSurface = animateColorAsState(palette.onSurface, spec, label = "themeOnSurface").value,
                surfaceContainer = animateColorAsState(palette.surfaceContainer, spec, label = "themeSurfaceContainer").value,
                surfaceContainerHigh = animateColorAsState(palette.surfaceContainerHigh, spec, label = "themeSurfaceContainerHigh").value,
                background = animateColorAsState(palette.background, spec, label = "themeBackground").value,
                outline = animateColorAsState(palette.outline, spec, label = "themeOutline").value,
            ),
            content = content,
        )
    }
}

internal fun parseAccentHex(raw: String): Color? {
    val clean = raw.trim().removePrefix("#")
    if (clean.length != 6) return null
    val rgb = clean.toLongOrNull(16) ?: return null
    return Color((0xFF000000L or rgb))
}

internal fun applyAccentOverride(
    base: ColorScheme,
    accent: Color,
    isDark: Boolean,
): ColorScheme {
    val onAccent = pickReadableForeground(accent, darkForeground = Color(0xFF11111B), lightForeground = Color.White)
    val container = accent.copy(alpha = if (isDark) 0.24f else 0.16f).compositeOver(base.surfaceContainerHigh)
    val onContainer = if (isDark) {
        accent
    } else {
        if (accent.luminance() > 0.55f) base.onSurface else accent
    }
    return base.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        secondary = accent.copy(alpha = 0.85f).compositeOver(base.secondary.copy(alpha = 0.15f)),
        onSecondary = onAccent,
        onSecondaryContainer = onContainer,
        outline = accent.copy(alpha = 0.72f),
        inversePrimary = accent,
    )
}

internal fun applySecondaryAccentOverride(
    base: ColorScheme,
    secondaryAccent: Color,
    isDark: Boolean,
): ColorScheme {
    val onTertiary = pickReadableForeground(secondaryAccent)
    val tertiaryContainer = secondaryAccent.copy(alpha = if (isDark) 0.22f else 0.16f)
        .compositeOver(base.surfaceContainerHigh)
    val onTertiaryContainer = if (isDark) {
        secondaryAccent
    } else {
        if (secondaryAccent.luminance() > 0.55f) base.onSurface else secondaryAccent
    }
    return base.copy(
        tertiary = secondaryAccent,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
    )
}

private fun mixRgb(base: Color, target: Color, ratio: Float): Color {
    val t = ratio.coerceIn(0f, 1f)
    return Color(
        red = base.red + (target.red - base.red) * t,
        green = base.green + (target.green - base.green) * t,
        blue = base.blue + (target.blue - base.blue) * t,
        alpha = base.alpha,
    )
}

private fun ensureMinContrastAgainst(
    color: Color,
    backgrounds: List<Color>,
    minRatio: Float,
    preferLight: Boolean,
): Color {
    if (backgrounds.all { contrastRatio(color, it) >= minRatio }) return color
    val primaryTarget = if (preferLight) Color.White else Color(0xFF0A0A0E)
    val fallbackTarget = if (preferLight) Color(0xFF0A0A0E) else Color.White
    for (step in 1..25) {
        val cand = mixRgb(color, primaryTarget, step * 0.04f)
        if (backgrounds.all { contrastRatio(cand, it) >= minRatio }) return cand
    }
    for (step in 1..25) {
        val cand = mixRgb(color, fallbackTarget, step * 0.04f)
        if (backgrounds.all { contrastRatio(cand, it) >= minRatio }) return cand
    }
    return if (backgrounds.minOf { contrastRatio(primaryTarget, it) } >= backgrounds.minOf { contrastRatio(fallbackTarget, it) }) {
        primaryTarget
    } else {
        fallbackTarget
    }
}

private fun ensurePairContrast(
    fg: Color,
    bg: Color,
    minRatio: Float,
    preferLightBgAdjust: Boolean,
): Pair<Color, Color> {
    if (contrastRatio(fg, bg) >= minRatio) return fg to bg
    val bestFg = pickReadableForeground(bg, darkForeground = Color(0xFF11111B), lightForeground = Color.White)
    if (contrastRatio(bestFg, bg) >= minRatio) return bestFg to bg
    // Mid-tone background where neither #11111B nor #FFFFFF reaches 4.5:1 — gently nudge bg luminance.
    val darkTarget = Color(0xFF11111B)
    val lightTarget = Color.White
    val targets = if (preferLightBgAdjust) listOf(lightTarget, darkTarget) else listOf(darkTarget, lightTarget)
    for (target in targets) {
        for (step in 1..20) {
            val adjBg = mixRgb(bg, target, step * 0.04f)
            val adjFg = pickReadableForeground(adjBg, darkForeground = darkTarget, lightForeground = lightTarget)
            if (contrastRatio(adjFg, adjBg) >= minRatio) return adjFg to adjBg
        }
    }
    return bestFg to bg
}

/**
 * Non-destructive WCAG 2.1 AA guard applied across all 46 themes, dynamic cover themes, and overrides.
 * Leaves already-compliant schemes (including NOX_OBSIDIAN_PURPLE dark) bit-for-bit unchanged.
 */
internal fun enforceWcagContrast(scheme: ColorScheme, isDark: Boolean): ColorScheme {
    val bgRefs = listOf(scheme.background, scheme.surfaceContainer)
    val onBg = ensureMinContrastAgainst(scheme.onBackground, listOf(scheme.background), 4.5f, preferLight = isDark)
    val onSurf = ensureMinContrastAgainst(scheme.onSurface, listOf(scheme.surface, scheme.surfaceContainer), 4.5f, preferLight = isDark)
    val onSurfVar = ensureMinContrastAgainst(
        scheme.onSurfaceVariant,
        listOf(scheme.surface, scheme.surfaceVariant, scheme.surfaceContainer, scheme.surfaceContainerHigh),
        4.5f,
        preferLight = isDark,
    )
    // Graphical controls / active icons / accents >= 3.05:1 against background & surfaceContainer
    val adjPrimaryBase = ensureMinContrastAgainst(scheme.primary, bgRefs, 3.05f, preferLight = isDark)
    val rawTertiaryBase = if (contrastRatio(scheme.tertiary, scheme.background) < 1.15f) {
        adjPrimaryBase
    } else {
        scheme.tertiary
    }
    val adjTertiaryBase = ensureMinContrastAgainst(rawTertiaryBase, bgRefs, 3.05f, preferLight = isDark)
    val adjOutline = ensureMinContrastAgainst(scheme.outline, listOf(scheme.surfaceContainer), 3.0f, preferLight = isDark)

    // Button / badge / container foreground-background pairs >= 4.5:1
    val (onPri, pri) = ensurePairContrast(scheme.onPrimary, adjPrimaryBase, 4.5f, preferLightBgAdjust = isDark)
    val (onSec, sec) = ensurePairContrast(scheme.onSecondary, scheme.secondary, 4.5f, preferLightBgAdjust = isDark)
    val (onTer, ter) = ensurePairContrast(scheme.onTertiary, adjTertiaryBase, 4.5f, preferLightBgAdjust = isDark)
    val (onErr, err) = ensurePairContrast(scheme.onError, scheme.error, 4.5f, preferLightBgAdjust = isDark)

    val (onPriC, priC) = ensurePairContrast(scheme.onPrimaryContainer, scheme.primaryContainer, 4.5f, preferLightBgAdjust = !isDark)
    val (onSecC, secC) = ensurePairContrast(scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5f, preferLightBgAdjust = !isDark)
    val (onTerC, terC) = ensurePairContrast(scheme.onTertiaryContainer, scheme.tertiaryContainer, 4.5f, preferLightBgAdjust = !isDark)
    val (onErrC, errC) = ensurePairContrast(scheme.onErrorContainer, scheme.errorContainer, 4.5f, preferLightBgAdjust = !isDark)

    // Re-verify pri/ter stay >= 3.0:1 vs background/surfaceContainer after pair nudge
    val finalPri = if (bgRefs.all { contrastRatio(pri, it) >= 3.0f }) pri else adjPrimaryBase
    val finalOnPri = if (finalPri == pri) onPri else pickReadableForeground(finalPri, Color(0xFF11111B), Color.White)
    val finalTer = if (bgRefs.all { contrastRatio(ter, it) >= 3.0f }) ter else adjTertiaryBase
    val finalOnTer = if (finalTer == ter) onTer else pickReadableForeground(finalTer, Color(0xFF11111B), Color.White)

    return scheme.copy(
        primary = finalPri,
        onPrimary = finalOnPri,
        primaryContainer = priC,
        onPrimaryContainer = onPriC,
        secondary = sec,
        onSecondary = onSec,
        secondaryContainer = secC,
        onSecondaryContainer = onSecC,
        tertiary = finalTer,
        onTertiary = finalOnTer,
        tertiaryContainer = terC,
        onTertiaryContainer = onTerC,
        onBackground = onBg,
        onSurface = onSurf,
        onSurfaceVariant = onSurfVar,
        outline = adjOutline,
        error = err,
        onError = onErr,
        errorContainer = errC,
        onErrorContainer = onErrC,
    )
}

internal fun getThemeColorScheme(
    context: Context,
    appTheme: AppTheme,
    isDark: Boolean,
    isAmoled: Boolean,
): ColorScheme {
    val colorScheme = if (appTheme == AppTheme.MONET) {
        MonetColorScheme(context)
    } else {
        colorSchemes.getOrDefault(appTheme, TachiyomiColorScheme)
    }
    return colorScheme.getColorScheme(
        isDark = isDark,
        isAmoled = isAmoled,
        overrideDarkSurfaceContainers = appTheme != AppTheme.MONET,
    )
}

internal fun getStaticThemeColorSchemeForAudit(
    appTheme: AppTheme,
    isDark: Boolean,
    isAmoled: Boolean,
): ColorScheme {
    val colorScheme = colorSchemes.getValue(appTheme)
    return enforceWcagContrast(
        scheme = colorScheme.getColorScheme(
            isDark = isDark,
            isAmoled = isAmoled,
            overrideDarkSurfaceContainers = true,
        ),
        isDark = isDark,
    )
}

internal val auditableStaticThemes: List<AppTheme>
    get() = colorSchemes.keys.toList()

private val colorSchemes: Map<AppTheme, BaseColorScheme> by lazy {
    mapOf(
        AppTheme.NOX_OBSIDIAN_PURPLE to NoxObsidianPurpleColorScheme,
        AppTheme.DEFAULT to TachiyomiColorScheme,
        AppTheme.CATPPUCCIN to CatppuccinColorScheme,
        AppTheme.TOKYONIGHT to TokyoNightColorScheme,
        AppTheme.GREEN_APPLE to GreenAppleColorScheme,
        AppTheme.LAVENDER to LavenderColorScheme,
        AppTheme.MIDNIGHT_DUSK to MidnightDuskColorScheme,
        AppTheme.MONOCHROME to MonochromeColorScheme,
        AppTheme.NORD to NordColorScheme,
        AppTheme.STRAWBERRY_DAIQUIRI to StrawberryColorScheme,
        AppTheme.TAKO to TakoColorScheme,
        AppTheme.TEALTURQUOISE to TealTurqoiseColorScheme,
        AppTheme.TIDAL_WAVE to TidalWaveColorScheme,
        AppTheme.YINYANG to YinYangColorScheme,
        AppTheme.YOTSUBA to YotsubaColorScheme,
        AppTheme.ONYX to OnyxColorScheme,
        AppTheme.NEON to NeonColorScheme,
        AppTheme.TWILIGHT to TwilightColorScheme,
        AppTheme.ORCHID to OrchidColorScheme,
        AppTheme.AUTUMN to AutumnColorScheme,
        AppTheme.CLOUDFLARE to CloudflareColorScheme,
        AppTheme.COTTONCANDY to CottoncandyColorScheme,
        AppTheme.DOOM to DoomColorScheme,
        AppTheme.MATRIX to MatrixColorScheme,
        AppTheme.MOCHA to MochaColorScheme,
        AppTheme.SAPPHIRE to SapphireColorScheme,
        AppTheme.AURORA to AuroraColorScheme,
        AppTheme.AURORA_PRIME to AuroraPrimeColorScheme,
        AppTheme.ONYX_GOLD to OnyxGoldColorScheme,
        AppTheme.SAKURA_NOIR to SakuraNoirColorScheme,
        AppTheme.NEBULA_TIDE to NebulaTideColorScheme,
        AppTheme.EVENT_HORIZON to EventHorizonColorScheme,
        AppTheme.VOID_RED to VoidRedColorScheme,
        AppTheme.LATTICE_PROTOCOL to LatticeProtocolColorScheme,
        AppTheme.CATPPUCCIN_LATTE to CatppuccinLatteColorScheme,
        AppTheme.CATPPUCCIN_FRAPPE to CatppuccinFrappeColorScheme,
        AppTheme.CATPPUCCIN_MACCHIATO to CatppuccinMacchiatoColorScheme,
        AppTheme.CATPPUCCIN_MOCHA to CatppuccinMochaColorScheme,
        AppTheme.DRACULA to DraculaColorScheme,
        AppTheme.GRUVBOX_DARK to GruvboxDarkColorScheme,
        AppTheme.GRUVBOX_LIGHT to GruvboxLightColorScheme,
        AppTheme.ROSE_PINE to RosePineColorScheme,
        AppTheme.EVERFOREST to EverforestColorScheme,
        AppTheme.KANAGAWA to KanagawaColorScheme,
        AppTheme.SOLARIZED_DARK to SolarizedDarkColorScheme,
        AppTheme.SOLARIZED_LIGHT to SolarizedLightColorScheme,
    )
}
