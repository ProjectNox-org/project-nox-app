package eu.kanade.translation.model

/**
 * Split a grouped OCR block at a boundary between its original recognized
 * fragments. The child blocks keep only the text and cleanup footprints that
 * belong to each side of that boundary.
 */
fun TranslationBlock.splitAtSourceFragment(splitAfterIndex: Int): List<TranslationBlock>? {
    if (sourceTexts.size < 2 || sourceTexts.size != sourceRegions.size) return null
    if (sourceTexts.any(String::isBlank) || splitAfterIndex !in 0 until sourceTexts.lastIndex) return null

    val alignedCleanupRegions = sourceCleanupRegions.takeIf { it.size == sourceRegions.size }
    val firstRegions = sourceRegions.subList(0, splitAfterIndex + 1)
    val secondRegions = sourceRegions.subList(splitAfterIndex + 1, sourceTexts.size)
    val firstBounds = firstRegions.enclosingRegion()
    val secondBounds = secondRegions.enclosingRegion()
    val dx = kotlin.math.abs((secondBounds.x + secondBounds.width * 0.5f) - (firstBounds.x + firstBounds.width * 0.5f))
    val dy = kotlin.math.abs((secondBounds.y + secondBounds.height * 0.5f) - (firstBounds.y + firstBounds.height * 0.5f))
    val horizontalAxis = dx > dy
    val parentLayout = layoutRegion
    val baseOcr = originalOcrText ?: text
    val baseAuto = autoTranslation ?: translation.takeIf { it.isNotBlank() }

    fun createPart(
        startIndex: Int,
        endIndexExclusive: Int,
        sourceBounds: TranslationRegion,
        siblingBounds: TranslationRegion,
        isFirst: Boolean,
    ): TranslationBlock {
        val partTexts = sourceTexts.subList(startIndex, endIndexExclusive)
        val partRegions = sourceRegions.subList(startIndex, endIndexExclusive)
        val partCleanupRegions = alignedCleanupRegions?.subList(startIndex, endIndexExclusive).orEmpty()
        val cleanupBounds = partCleanupRegions.takeIf { it.isNotEmpty() }?.enclosingRegion() ?: sourceBounds
        val childLayout = parentLayout?.let { pLay ->
            clipLayoutBetween(pLay, sourceBounds, siblingBounds, horizontalAxis, isFirst)
        }
        val maskClip = expandRegion(childLayout ?: cleanupBounds, 8f)

        return copy(
            text = partTexts.joinToString(" ") { it.trim() },
            translation = "",
            x = sourceBounds.x,
            y = sourceBounds.y,
            width = sourceBounds.width,
            height = sourceBounds.height,
            cleanupRegion = cleanupBounds,
            layoutRegion = childLayout,
            balloonDetected = balloonDetected,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
            contourLeftFractions = emptyList(),
            contourRightFractions = emptyList(),
            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
            sourceRegions = partRegions.toList(),
            sourceTexts = partTexts.toList(),
            sourceCleanupRegions = partCleanupRegions,
            dbnetCleanupMask = dbnetCleanupMask?.clipToRegion(maskClip),
            aotPatchBase64 = null,
            aotPatchRegion = null,
            layoutCustomized = false,
            bubblePopCleanupMask = bubblePopCleanupMask?.clipToRegion(maskClip),
            balloonCompartmentId = if (isFirst) balloonCompartmentId else ((balloonCompartmentId ?: 1) + 1000),
            linkedGroupId = null,
            originalOcrText = baseOcr,
            autoTranslation = baseAuto,
            manuallyEdited = true,
            balloonInstanceRegions = emptyList(),
            balloonInstanceKeys = emptyList(),
        )
    }

    return listOf(
        createPart(0, splitAfterIndex + 1, firstBounds, secondBounds, isFirst = true),
        createPart(splitAfterIndex + 1, sourceTexts.size, secondBounds, firstBounds, isFirst = false),
    )
}

private fun clipLayoutBetween(
    parent: TranslationRegion,
    own: TranslationRegion,
    sibling: TranslationRegion,
    horizontal: Boolean,
    isFirst: Boolean,
): TranslationRegion {
    return if (horizontal) {
        val midX = (((own.x + own.width * 0.5f) + (sibling.x + sibling.width * 0.5f)) * 0.5f)
        val pRight = parent.x + parent.width
        val left = if (isFirst) minOf(parent.x, own.x) else minOf(own.x, maxOf(parent.x, midX + 1f))
        val right = if (isFirst) maxOf(own.x + own.width, minOf(pRight, midX - 1f)) else maxOf(pRight, own.x + own.width)
        val top = minOf(parent.y, own.y)
        val bottom = maxOf(parent.y + parent.height, own.y + own.height)
        TranslationRegion(left, top, (right - left).coerceAtLeast(own.width), (bottom - top).coerceAtLeast(own.height))
    } else {
        val midY = (((own.y + own.height * 0.5f) + (sibling.y + sibling.height * 0.5f)) * 0.5f)
        val pBottom = parent.y + parent.height
        val top = if (isFirst) minOf(parent.y, own.y) else minOf(own.y, maxOf(parent.y, midY + 1f))
        val bottom = if (isFirst) maxOf(own.y + own.height, minOf(pBottom, midY - 1f)) else maxOf(pBottom, own.y + own.height)
        val left = minOf(parent.x, own.x)
        val right = maxOf(parent.x + parent.width, own.x + own.width)
        TranslationRegion(left, top, (right - left).coerceAtLeast(own.width), (bottom - top).coerceAtLeast(own.height))
    }
}

private fun expandRegion(r: TranslationRegion, pad: Float): TranslationRegion = TranslationRegion(
    x = (r.x - pad).coerceAtLeast(0f),
    y = (r.y - pad).coerceAtLeast(0f),
    width = r.width + pad * 2f,
    height = r.height + pad * 2f,
)

private fun List<TranslationRegion>.enclosingRegion(): TranslationRegion {
    val left = minOf { it.x }
    val top = minOf { it.y }
    val right = maxOf { it.x + it.width }
    val bottom = maxOf { it.y + it.height }
    return TranslationRegion(
        x = left,
        y = top,
        width = (right - left).coerceAtLeast(1f),
        height = (bottom - top).coerceAtLeast(1f),
    )
}
