package eu.kanade.presentation.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun TachiyomiTheme(
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    applyCustomAccent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    BaseTachiyomiTheme(
        appTheme = appTheme ?: uiPreferences.appTheme.get(),
        isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get(),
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
    val themeCoverBased = uiPreferences.themeCoverBased.get()
    val customAccentHex by uiPreferences.customAccentHex.collectAsState()
    val isDark = isSystemInDarkTheme()
    val isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get()

    if (seedColor != null && themeCoverBased) {
        val colorScheme = remember(seedColor, isDark, isAmoled, customAccentHex) {
            val base = DynamicScheme(
                seedColor = seedColor,
                isDark = isDark,
                specVersion = ColorSpec.SpecVersion.SPEC_2025,
                style = PaletteStyle.Fidelity,
            ).toColorScheme(isAmoled = isAmoled)
            parseAccentHex(customAccentHex)?.let { applyAccentOverride(base, it, isDark) } ?: base
        }
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            content = content,
        )
    } else {
        BaseTachiyomiTheme(
            appTheme = appTheme ?: uiPreferences.appTheme.get(),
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
    val accentOverride = if (applyCustomAccent) parseAccentHex(customAccentHex) else null

    MaterialExpressiveTheme(
        colorScheme = remember(appTheme, isDark, isAmoled, accentOverride) {
            val base = getThemeColorScheme(
                context = context,
                appTheme = appTheme,
                isDark = isDark,
                isAmoled = isAmoled,
            )
            accentOverride?.let { applyAccentOverride(base, it, isDark) } ?: base
        },
        content = content,
    )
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
    val onAccent = if (accent.luminance() > 0.42f) Color(0xFF11111B) else Color.White
    val container = accent.copy(alpha = if (isDark) 0.24f else 0.16f).compositeOver(base.surfaceContainerHigh)
    val onContainer = if (isDark) accent else {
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

private fun getThemeColorScheme(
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

private val colorSchemes: Map<AppTheme, BaseColorScheme> = mapOf(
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
