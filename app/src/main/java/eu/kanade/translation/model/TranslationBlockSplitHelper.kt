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
        val layout = block.layoutRegion ?: TranslationRegion(block.x, block.y, block.width, block.height)
        val cleanup = block.cleanupRegion ?: TranslationRegion(block.x, block.y, block.width, block.height)

        partitionBySourceFragments(block, horizontal, layout, cleanup, baseOcr, baseAuto)?.let {
            return it
        }

        val (firstText, secondText) = splitTextAtMidpoint(block.text)
        val (firstTr, secondTr) = if (block.translation.isNotBlank()) {
            splitTextAtMidpoint(block.translation)
        } else {
            "" to ""
        }

        return if (horizontal) {
            val halfW = (block.width * 0.48f).coerceAtLeast(16f)
            val gap = (block.width - halfW * 2f).coerceAtLeast(2f)
            val lHalfW = (layout.width * 0.48f).coerceAtLeast(16f)
            val lGap = (layout.width - lHalfW * 2f).coerceAtLeast(2f)
            val cHalfW = (cleanup.width * 0.48f).coerceAtLeast(16f)
            val cGap = (cleanup.width - cHalfW * 2f).coerceAtLeast(2f)

            val firstSource = TranslationRegion(block.x, block.y, halfW, block.height)
            val firstCleanup = cleanup.copy(width = cHalfW)
            val firstLayout = layout.copy(width = lHalfW)
            val secondSource = TranslationRegion(
                x = block.x + halfW + gap,
                y = block.y,
                width = (block.width - halfW - gap).coerceAtLeast(16f),
                height = block.height,
            )
            val secondCleanup = cleanup.copy(
                x = cleanup.x + cHalfW + cGap,
                width = (cleanup.width - cHalfW - cGap).coerceAtLeast(16f),
            )
            val secondLayout = layout.copy(
                x = layout.x + lHalfW + lGap,
                width = (layout.width - lHalfW - lGap).coerceAtLeast(16f),
            )
            val firstMaskClip = unionRegion(firstCleanup, firstLayout)
            val secondMaskClip = unionRegion(secondCleanup, secondLayout)

            val first = block.copy(
                text = firstText,
                translation = firstTr,
                width = halfW,
                layoutRegion = firstLayout,
                cleanupRegion = firstCleanup,
                sourceRegions = listOf(firstSource),
                sourceTexts = listOf(firstText),
                sourceCleanupRegions = listOf(firstCleanup),
                dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(firstMaskClip),
                bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(firstMaskClip),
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
                x = secondSource.x,
                width = secondSource.width,
                layoutRegion = secondLayout,
                cleanupRegion = secondCleanup,
                sourceRegions = listOf(secondSource),
                sourceTexts = listOf(secondText),
                sourceCleanupRegions = listOf(secondCleanup),
                dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(secondMaskClip),
                bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(secondMaskClip),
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

            val firstSource = TranslationRegion(block.x, block.y, block.width, halfH)
            val firstCleanup = cleanup.copy(height = cHalfH)
            val firstLayout = layout.copy(height = lHalfH)
            val secondSource = TranslationRegion(
                x = block.x,
                y = block.y + halfH + gap,
                width = block.width,
                height = (block.height - halfH - gap).coerceAtLeast(16f),
            )
            val secondCleanup = cleanup.copy(
                y = cleanup.y + cHalfH + cGap,
                height = (cleanup.height - cHalfH - cGap).coerceAtLeast(16f),
            )
            val secondLayout = layout.copy(
                y = layout.y + lHalfH + lGap,
                height = (layout.height - lHalfH - lGap).coerceAtLeast(16f),
            )
            val firstMaskClip = unionRegion(firstCleanup, firstLayout)
            val secondMaskClip = unionRegion(secondCleanup, secondLayout)

            val first = block.copy(
                text = firstText,
                translation = firstTr,
                height = halfH,
                layoutRegion = firstLayout,
                cleanupRegion = firstCleanup,
                sourceRegions = listOf(firstSource),
                sourceTexts = listOf(firstText),
                sourceCleanupRegions = listOf(firstCleanup),
                dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(firstMaskClip),
                bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(firstMaskClip),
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
                y = secondSource.y,
                height = secondSource.height,
                layoutRegion = secondLayout,
                cleanupRegion = secondCleanup,
                sourceRegions = listOf(secondSource),
                sourceTexts = listOf(secondText),
                sourceCleanupRegions = listOf(secondCleanup),
                dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(secondMaskClip),
                bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(secondMaskClip),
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

    private fun partitionBySourceFragments(
        block: TranslationBlock,
        horizontal: Boolean,
        layout: TranslationRegion,
        cleanup: TranslationRegion,
        baseOcr: String,
        baseAuto: String?,
    ): Pair<TranslationBlock, TranslationBlock>? {
        val regions = block.sourceRegions
        val texts = block.sourceTexts
        if (regions.size < 2 || texts.size != regions.size || texts.any(String::isBlank)) return null

        val axisMid = if (horizontal) block.x + block.width * 0.5f else block.y + block.height * 0.5f
        var leftIndices = regions.indices.filter { idx ->
            val r = regions[idx]
            val c = if (horizontal) r.x + r.width * 0.5f else r.y + r.height * 0.5f
            c <= axisMid
        }
        var rightIndices = regions.indices.filter { it !in leftIndices }
        if (leftIndices.isEmpty() || rightIndices.isEmpty()) {
            val ordered = regions.indices.sortedBy { idx ->
                val r = regions[idx]
                if (horizontal) r.x + r.width * 0.5f else r.y + r.height * 0.5f
            }
            val splitAt = ordered.size / 2
            leftIndices = ordered.subList(0, splitAt)
            rightIndices = ordered.subList(splitAt, ordered.size)
        }
        if (leftIndices.isEmpty() || rightIndices.isEmpty()) return null

        val alignedCleanup = block.sourceCleanupRegions.takeIf { it.size == regions.size }
        val (trFirst, trSecond) = if (block.translation.isNotBlank()) {
            splitTextAtMidpoint(block.translation)
        } else {
            "" to ""
        }

        val leftRegs = leftIndices.map { regions[it] }
        val rightRegs = rightIndices.map { regions[it] }
        val leftSrc = enclose(leftRegs)
        val rightSrc = enclose(rightRegs)
        val leftCleanRegs = alignedCleanup?.let { c -> leftIndices.map { c[it] } }.orEmpty()
        val rightCleanRegs = alignedCleanup?.let { c -> rightIndices.map { c[it] } }.orEmpty()
        val leftClean = leftCleanRegs.takeIf { it.isNotEmpty() }?.let(::enclose)
            ?: clampSubRegion(cleanup, leftSrc, horizontal, isFirst = true, sibling = rightSrc)
        val rightClean = rightCleanRegs.takeIf { it.isNotEmpty() }?.let(::enclose)
            ?: clampSubRegion(cleanup, rightSrc, horizontal, isFirst = false, sibling = leftSrc)
        val leftLay = clampSubRegion(layout, leftSrc, horizontal, isFirst = true, sibling = rightSrc)
        val rightLay = clampSubRegion(layout, rightSrc, horizontal, isFirst = false, sibling = leftSrc)
        val leftMaskClip = unionRegion(leftClean, leftLay)
        val rightMaskClip = unionRegion(rightClean, rightLay)

        val first = block.copy(
            text = leftIndices.joinToString(" ") { texts[it].trim() },
            translation = trFirst,
            x = leftSrc.x,
            y = leftSrc.y,
            width = leftSrc.width,
            height = leftSrc.height,
            layoutRegion = leftLay,
            cleanupRegion = leftClean,
            sourceRegions = leftRegs,
            sourceTexts = leftIndices.map { texts[it] },
            sourceCleanupRegions = leftCleanRegs.ifEmpty { listOf(leftClean) },
            dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(leftMaskClip),
            bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(leftMaskClip),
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
            text = rightIndices.joinToString(" ") { texts[it].trim() },
            translation = trSecond,
            x = rightSrc.x,
            y = rightSrc.y,
            width = rightSrc.width,
            height = rightSrc.height,
            layoutRegion = rightLay,
            cleanupRegion = rightClean,
            sourceRegions = rightRegs,
            sourceTexts = rightIndices.map { texts[it] },
            sourceCleanupRegions = rightCleanRegs.ifEmpty { listOf(rightClean) },
            dbnetCleanupMask = block.dbnetCleanupMask?.clipToRegion(rightMaskClip),
            bubblePopCleanupMask = block.bubblePopCleanupMask?.clipToRegion(rightMaskClip),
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
        return first to second
    }

    private fun enclose(regions: List<TranslationRegion>): TranslationRegion {
        val left = regions.minOf { it.x }
        val top = regions.minOf { it.y }
        val right = regions.maxOf { it.x + it.width }
        val bottom = regions.maxOf { it.y + it.height }
        return TranslationRegion(left, top, (right - left).coerceAtLeast(16f), (bottom - top).coerceAtLeast(16f))
    }

    private fun unionRegion(a: TranslationRegion, b: TranslationRegion): TranslationRegion {
        val left = minOf(a.x, b.x)
        val top = minOf(a.y, b.y)
        val right = maxOf(a.x + a.width, b.x + b.width)
        val bottom = maxOf(a.y + a.height, b.y + b.height)
        return TranslationRegion(left, top, (right - left).coerceAtLeast(16f), (bottom - top).coerceAtLeast(16f))
    }

    private fun clampSubRegion(
        parent: TranslationRegion,
        ownSource: TranslationRegion,
        horizontal: Boolean,
        isFirst: Boolean,
        sibling: TranslationRegion,
    ): TranslationRegion {
        return if (horizontal) {
            val mid = (((ownSource.x + ownSource.width * 0.5f) + (sibling.x + sibling.width * 0.5f)) * 0.5f)
            val parentRight = parent.x + parent.width
            if (isFirst) {
                val left = minOf(parent.x, ownSource.x)
                val right = maxOf(ownSource.x + ownSource.width, minOf(parentRight, mid - 1f))
                TranslationRegion(left, minOf(parent.y, ownSource.y), (right - left).coerceAtLeast(16f), maxOf(parent.height, ownSource.height))
            } else {
                val left = minOf(ownSource.x, maxOf(parent.x, mid + 1f))
                val right = maxOf(parentRight, ownSource.x + ownSource.width)
                TranslationRegion(left, minOf(parent.y, ownSource.y), (right - left).coerceAtLeast(16f), maxOf(parent.height, ownSource.height))
            }
        } else {
            val mid = (((ownSource.y + ownSource.height * 0.5f) + (sibling.y + sibling.height * 0.5f)) * 0.5f)
            val parentBottom = parent.y + parent.height
            if (isFirst) {
                val top = minOf(parent.y, ownSource.y)
                val bottom = maxOf(ownSource.y + ownSource.height, minOf(parentBottom, mid - 1f))
                TranslationRegion(minOf(parent.x, ownSource.x), top, maxOf(parent.width, ownSource.width), (bottom - top).coerceAtLeast(16f))
            } else {
                val top = minOf(ownSource.y, maxOf(parent.y, mid + 1f))
                val bottom = maxOf(parentBottom, ownSource.y + ownSource.height)
                TranslationRegion(minOf(parent.x, ownSource.x), top, maxOf(parent.width, ownSource.width), (bottom - top).coerceAtLeast(16f))
            }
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
