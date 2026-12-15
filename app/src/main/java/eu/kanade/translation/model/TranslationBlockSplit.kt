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

    fun createPart(startIndex: Int, endIndexExclusive: Int): TranslationBlock {
        val partTexts = sourceTexts.subList(startIndex, endIndexExclusive)
        val partRegions = sourceRegions.subList(startIndex, endIndexExclusive)
        val partCleanupRegions = alignedCleanupRegions?.subList(startIndex, endIndexExclusive).orEmpty()
        val sourceBounds = partRegions.enclosingRegion()
        val cleanupBounds = partCleanupRegions.takeIf { it.isNotEmpty() }?.enclosingRegion()

        return copy(
            text = partTexts.joinToString(" ") { it.trim() },
            translation = "",
            x = sourceBounds.x,
            y = sourceBounds.y,
            width = sourceBounds.width,
            height = sourceBounds.height,
            cleanupRegion = cleanupBounds ?: sourceBounds,
            // The original grouped layout may span both balloons. Rebuild each
            // child's layout from its own OCR footprint instead.
            layoutRegion = null,
            balloonDetected = false,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
            contourLeftFractions = emptyList(),
            contourRightFractions = emptyList(),
            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
            sourceRegions = partRegions.toList(),
            sourceTexts = partTexts.toList(),
            sourceCleanupRegions = partCleanupRegions,
            dbnetCleanupMask = null,
            aotPatchBase64 = null,
            aotPatchRegion = null,
            layoutCustomized = false,
            bubblePopCleanupMask = null,
            balloonInstanceRegions = emptyList(),
            balloonInstanceKeys = emptyList(),
        )
    }

    return listOf(
        createPart(0, splitAfterIndex + 1),
        createPart(splitAfterIndex + 1, sourceTexts.size),
    )
}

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
