package eu.kanade.translation.model

import kotlin.math.abs

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Normalizes the baseline font ceiling across similarly-sized speech balloons on the same page.
 */
internal object TranslationPageFontNormalizer {
    const val LOWER_RATIO = 0.72f
    const val UPPER_RATIO = 1.30f
    private const val MIN_BLOCKS = 2

    fun normalize(blocks: List<TranslationBlock>) {
        val eligible = blocks.filter(::isEligible)
        val heights = eligible.map { it to it.withReliableSourceMetrics().symHeight }
            .filter { (_, height) -> height.isFinite() && height > 0f }
        blocks.forEach { it.pageFontSymHeight = null }
        if (heights.size < MIN_BLOCKS) return

        val median = median(heights.map { it.second })
        if (!median.isFinite() || median <= 0f) return
        for ((block, height) in heights) {
            val ratio = height / median
            if (ratio in LOWER_RATIO..UPPER_RATIO) block.pageFontSymHeight = median
        }
        // Keep a single consistent typography style inside standard dialogue balloons.
        for (block in eligible) {
            if (block.regionType == TranslationBlock.REGION_TYPE_DIALOGUE &&
                (block.fontStyle == "grito" || block.fontStyle == "narracao")
            ) {
                block.fontStyle = null
            }
        }
    }

    internal fun isEligible(block: TranslationBlock): Boolean {
        if (!block.balloonDetected || block.captionOnly || block.eraseOnly) return false
        if (block.translation.isBlank()) return false
        if (block.regionType == TranslationBlock.REGION_TYPE_SFX || block.regionType == TranslationBlock.REGION_TYPE_SHOUT) {
            return false
        }
        if (!block.angle.isFinite() || abs(block.angle) > 12f) return false
        return !TranslationRecoveryPolicy.isSidewaysLine(block)
    }

    internal fun median(values: List<Float>): Float {
        if (values.isEmpty()) return Float.NaN
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2f
    }
}

internal fun TranslationBlock.fontSourceSymHeight(): Float =
    pageFontSymHeight?.takeIf { it.isFinite() && it > 0f } ?: withReliableSourceMetrics().symHeight
