package eu.kanade.translation.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Geometric & textual splitter for merged speech balloons during manual review/editing.
 * Separates one [TranslationBlock] horizontally (left/right) or vertically (top/bottom)
 * into two independent blocks with disjoint bounds and clean layout/cleanup regions.
 */
internal object TranslationBlockSplitHelper {

    fun splitBlockGeometrically(
        block: TranslationBlock,
        horizontal: Boolean,
    ): Pair<TranslationBlock, TranslationBlock> {
        val baseOcr = block.originalOcrText ?: block.text
        val baseAuto = block.autoTranslation ?: block.translation.takeIf { it.isNotBlank() }
        val (firstText, secondText) = splitTextAtMidpoint(block.text)
        val (firstTr, secondTr) = if (block.translation.isNotBlank()) {
            splitTextAtMidpoint(block.translation)
        } else {
            "" to ""
        }

        val layout = block.layoutRegion ?: TranslationRegion(block.x, block.y, block.width, block.height)
        val cleanup = block.cleanupRegion ?: TranslationRegion(block.x, block.y, block.width, block.height)

        return if (horizontal) {
            val halfW = (block.width * 0.48f).coerceAtLeast(16f)
            val gap = (block.width - halfW * 2f).coerceAtLeast(2f)
            val lHalfW = (layout.width * 0.48f).coerceAtLeast(16f)
            val lGap = (layout.width - lHalfW * 2f).coerceAtLeast(2f)
            val cHalfW = (cleanup.width * 0.48f).coerceAtLeast(16f)
            val cGap = (cleanup.width - cHalfW * 2f).coerceAtLeast(2f)

            val first = block.copy(
                text = firstText,
                translation = firstTr,
                width = halfW,
                layoutRegion = layout.copy(width = lHalfW),
                cleanupRegion = cleanup.copy(width = cHalfW),
                sourceRegions = emptyList(),
                sourceCleanupRegions = emptyList(),
                dbnetCleanupMask = null,
                aotPatchBase64 = null,
                aotPatchRegion = null,
                contourLeftFractions = emptyList(),
                contourRightFractions = emptyList(),
                linkedGroupId = null,
                originalOcrText = baseOcr,
                autoTranslation = baseAuto,
                manuallyEdited = true,
            )
            val second = block.copy(
                text = secondText,
                translation = secondTr,
                x = block.x + halfW + gap,
                width = (block.width - halfW - gap).coerceAtLeast(16f),
                layoutRegion = layout.copy(
                    x = layout.x + lHalfW + lGap,
                    width = (layout.width - lHalfW - lGap).coerceAtLeast(16f),
                ),
                cleanupRegion = cleanup.copy(
                    x = cleanup.x + cHalfW + cGap,
                    width = (cleanup.width - cHalfW - cGap).coerceAtLeast(16f),
                ),
                sourceRegions = emptyList(),
                sourceCleanupRegions = emptyList(),
                dbnetCleanupMask = null,
                aotPatchBase64 = null,
                aotPatchRegion = null,
                contourLeftFractions = emptyList(),
                contourRightFractions = emptyList(),
                balloonCompartmentId = block.balloonCompartmentId?.let { it + 1000 },
                linkedGroupId = null,
                originalOcrText = baseOcr,
                autoTranslation = baseAuto,
                manuallyEdited = true,
            )
            first to second
        } else {
            val halfH = (block.height * 0.48f).coerceAtLeast(16f)
            val gap = (block.height - halfH * 2f).coerceAtLeast(2f)
            val lHalfH = (layout.height * 0.48f).coerceAtLeast(16f)
            val lGap = (layout.height - lHalfH * 2f).coerceAtLeast(2f)
            val cHalfH = (cleanup.height * 0.48f).coerceAtLeast(16f)
            val cGap = (cleanup.height - cHalfH * 2f).coerceAtLeast(2f)

            val first = block.copy(
                text = firstText,
                translation = firstTr,
                height = halfH,
                layoutRegion = layout.copy(height = lHalfH),
                cleanupRegion = cleanup.copy(height = cHalfH),
                sourceRegions = emptyList(),
                sourceCleanupRegions = emptyList(),
                dbnetCleanupMask = null,
                aotPatchBase64 = null,
                aotPatchRegion = null,
                contourLeftFractions = emptyList(),
                contourRightFractions = emptyList(),
                linkedGroupId = null,
                originalOcrText = baseOcr,
                autoTranslation = baseAuto,
                manuallyEdited = true,
            )
            val second = block.copy(
                text = secondText,
                translation = secondTr,
                y = block.y + halfH + gap,
                height = (block.height - halfH - gap).coerceAtLeast(16f),
                layoutRegion = layout.copy(
                    y = layout.y + lHalfH + lGap,
                    height = (layout.height - lHalfH - lGap).coerceAtLeast(16f),
                ),
                cleanupRegion = cleanup.copy(
                    y = cleanup.y + cHalfH + cGap,
                    height = (cleanup.height - cHalfH - cGap).coerceAtLeast(16f),
                ),
                sourceRegions = emptyList(),
                sourceCleanupRegions = emptyList(),
                dbnetCleanupMask = null,
                aotPatchBase64 = null,
                aotPatchRegion = null,
                contourLeftFractions = emptyList(),
                contourRightFractions = emptyList(),
                balloonCompartmentId = block.balloonCompartmentId?.let { it + 1000 },
                linkedGroupId = null,
                originalOcrText = baseOcr,
                autoTranslation = baseAuto,
                manuallyEdited = true,
            )
            first to second
        }
    }

    internal fun splitTextAtMidpoint(raw: String): Pair<String, String> {
        val clean = raw.trim()
        if (clean.length <= 1) return clean to clean

        val lines = clean.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2) {
            val midLine = lines.size / 2
            val head = lines.subList(0, midLine).joinToString("\n").trim()
            val tail = lines.subList(midLine, lines.size).joinToString("\n").trim()
            if (head.isNotEmpty() && tail.isNotEmpty()) return head to tail
        }

        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            val totalChars = words.sumOf { it.length }.coerceAtLeast(1)
            val target = totalChars * 0.5f
            var acc = 0
            var bestIdx = 1
            var bestDiff = Float.POSITIVE_INFINITY
            for (i in 0 until words.size - 1) {
                acc += words[i].length
                val diff = abs(acc - target)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i + 1
                }
            }
            return words.subList(0, bestIdx).joinToString(" ") to
                words.subList(bestIdx, words.size).joinToString(" ")
        }

        val mid = (clean.length * 0.5f).roundToInt().coerceIn(1, clean.length - 1)
        return clean.substring(0, mid) to clean.substring(mid)
    }
}
