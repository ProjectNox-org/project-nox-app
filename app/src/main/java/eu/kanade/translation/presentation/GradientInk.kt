package eu.kanade.translation.presentation

import eu.kanade.translation.model.TranslationBlock

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Returns top/bottom ARGB ink colors when both are present and visually distinct.
 */
internal fun gradientInk(block: TranslationBlock): Pair<Int, Int>? {
    val top = block.gradientTopColor ?: return null
    val bottom = block.gradientBottomColor ?: return null
    val dr = ((top shr 16) and 0xFF) - ((bottom shr 16) and 0xFF)
    val dg = ((top shr 8) and 0xFF) - ((bottom shr 8) and 0xFF)
    val db = (top and 0xFF) - (bottom and 0xFF)
    return if (dr * dr + dg * dg + db * db >= MIN_GRADIENT_DISTANCE_SQUARED) top to bottom else null
}

private const val MIN_GRADIENT_DISTANCE_SQUARED = 60 * 60
