package eu.kanade.translation.live

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import kotlin.math.abs

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Outcome of one live-translated page plus metadata used by background refinement polling.
 */
data class LivePageTimingBreakdown(
    val decodeMs: Long = 0L,
    val modelInitMs: Long = 0L,
    val detectMs: Long = 0L,
    val recognizeMs: Long = 0L,
    val analyzeMs: Long = 0L,
    val translateMs: Long = 0L,
    val inpaintMs: Long = 0L,
    val renderMs: Long = 0L,
    val totalMs: Long = 0L,
    val ocrEngineTag: String = "",
    val translatorTag: String = "",
    val nativeHeapMb: Float = 0f,
)

data class LivePageResult(
    val page: PageTranslation?,
    val refineId: String? = null,
    val textCorrections: Map<String, String> = emptyMap(),
    val translations: Map<String, String> = emptyMap(),
    val timing: LivePageTimingBreakdown? = null,
)

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Determines whether a refined page layout differs enough to replace the displayed live overlay
 * silently without causing visual jumps.
 */
object LiveRefinement {

    val POLL_DELAYS_MS = longArrayOf(2_000L, 2_000L, 4_000L, 7_000L)
    const val MAX_CONCURRENT = 2
    const val MOVE_TOLERANCE_PX = 4f

    fun key(text: String): String = text.trim().replace(WHITESPACE, " ").lowercase()

    fun meaningfullyChanged(
        old: PageTranslation?,
        new: PageTranslation?,
        tolerance: Float = MOVE_TOLERANCE_PX,
    ): Boolean {
        val a = old?.blocks.orEmpty().sortedWith(order)
        val b = new?.blocks.orEmpty().sortedWith(order)
        if (a.size != b.size) return true
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (key(x.text) != key(y.text) || x.translation.trim() != y.translation.trim()) return true
            if (x.eraseOnly != y.eraseOnly || x.captionOnly != y.captionOnly || x.balloonDetected != y.balloonDetected) return true
            if (x.regionType != y.regionType || x.fontStyle != y.fontStyle) return true
            if (x.gradientTopColor != y.gradientTopColor || x.gradientBottomColor != y.gradientBottomColor) return true
            if (moved(TranslationRegion(x.x, x.y, x.width, x.height), TranslationRegion(y.x, y.y, y.width, y.height), tolerance)) {
                return true
            }
            if (moved(x.layoutRegion, y.layoutRegion, tolerance) || moved(x.cleanupRegion, y.cleanupRegion, tolerance)) {
                return true
            }
        }
        return false
    }

    private fun moved(a: TranslationRegion?, b: TranslationRegion?, tolerance: Float): Boolean {
        if (a == null || b == null) return (a == null) != (b == null)
        return abs(a.x - b.x) > tolerance ||
            abs(a.y - b.y) > tolerance ||
            abs(a.x + a.width - b.x - b.width) > tolerance ||
            abs(a.y + a.height - b.y - b.height) > tolerance
    }

    private val order = compareBy<TranslationBlock>({ it.y }, { it.x }, { it.text })
    private val WHITESPACE = Regex("\\s+")
}
