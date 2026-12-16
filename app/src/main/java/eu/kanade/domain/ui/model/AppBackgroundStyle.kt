package eu.kanade.domain.ui.model

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.bg_amoled_stars
import tachiyomi.i18n.bg_aurora_ambient
import tachiyomi.i18n.bg_custom_gif
import tachiyomi.i18n.bg_custom_png
import tachiyomi.i18n.bg_deep_space_archive
import tachiyomi.i18n.bg_event_horizon
import tachiyomi.i18n.bg_ink_water
import tachiyomi.i18n.bg_neon_orbit
import tachiyomi.i18n.bg_none
import tachiyomi.i18n.bg_nox_cosmic
import tachiyomi.i18n.bg_petal_storm
import tachiyomi.i18n.bg_png_amethyst_horizon
import tachiyomi.i18n.bg_png_gold_eclipse
import tachiyomi.i18n.bg_png_lattice_citadel
import tachiyomi.i18n.bg_png_midnight_prism
import tachiyomi.i18n.bg_png_obsidian_nebula
import tachiyomi.i18n.bg_shadow_realm
import tachiyomi.i18n.bg_trinity_constellation
import tachiyomi.i18n.bg_void_weeping_red

enum class AppBackgroundCategory {
    ANIMATED,
    STATIC_PNG,
    CUSTOM,
}

/**
 * Ambient background styles available across primary screens.
 * Includes Nox's exclusive cosmic background inspired by projectnox.org and
 * ambient/shader styles adapted from Tadami (Apache-2.0).
 */
enum class AppBackgroundStyle(
    val titleRes: StringResource,
    val supportsAnimation: Boolean = true,
    val category: AppBackgroundCategory = AppBackgroundCategory.ANIMATED,
) {
    NOX_COSMIC(MR.strings.bg_nox_cosmic, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    NONE(MR.strings.bg_none, supportsAnimation = false, category = AppBackgroundCategory.STATIC_PNG),
    AMOLED_STARS(MR.strings.bg_amoled_stars, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    AURORA_AMBIENT(MR.strings.bg_aurora_ambient, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    PETAL_STORM(MR.strings.bg_petal_storm, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    NEON_ORBIT(MR.strings.bg_neon_orbit, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    TRINITY_CONSTELLATION(
        MR.strings.bg_trinity_constellation,
        supportsAnimation = true,
        category = AppBackgroundCategory.ANIMATED,
    ),
    DEEP_SPACE_ARCHIVE(
        MR.strings.bg_deep_space_archive,
        supportsAnimation = true,
        category = AppBackgroundCategory.ANIMATED,
    ),
    SHADOW_REALM(MR.strings.bg_shadow_realm, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    EVENT_HORIZON(MR.strings.bg_event_horizon, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    VOID_WEEPING_RED(
        MR.strings.bg_void_weeping_red,
        supportsAnimation = true,
        category = AppBackgroundCategory.ANIMATED,
    ),
    INK_WATER(MR.strings.bg_ink_water, supportsAnimation = true, category = AppBackgroundCategory.ANIMATED),
    PNG_LATTICE_CITADEL(
        MR.strings.bg_png_lattice_citadel,
        supportsAnimation = false,
        category = AppBackgroundCategory.STATIC_PNG,
    ),
    PNG_OBSIDIAN_NEBULA(
        MR.strings.bg_png_obsidian_nebula,
        supportsAnimation = false,
        category = AppBackgroundCategory.STATIC_PNG,
    ),
    PNG_GOLD_ECLIPSE(
        MR.strings.bg_png_gold_eclipse,
        supportsAnimation = false,
        category = AppBackgroundCategory.STATIC_PNG,
    ),
    PNG_AMETHYST_HORIZON(
        MR.strings.bg_png_amethyst_horizon,
        supportsAnimation = false,
        category = AppBackgroundCategory.STATIC_PNG,
    ),
    PNG_MIDNIGHT_PRISM(
        MR.strings.bg_png_midnight_prism,
        supportsAnimation = false,
        category = AppBackgroundCategory.STATIC_PNG,
    ),
    CUSTOM_PNG(MR.strings.bg_custom_png, supportsAnimation = false, category = AppBackgroundCategory.CUSTOM),
    CUSTOM_GIF(MR.strings.bg_custom_gif, supportsAnimation = true, category = AppBackgroundCategory.CUSTOM),
}
