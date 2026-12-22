package eu.kanade.translation.model

import kotlin.math.abs

object TranslationBlockGrouper {

    fun group(
        blocks: List<TranslationBlock>,
        strict: Boolean = false,
        readingOrderMode: Int = 0,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)? = null,
        sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? = null,
    ): MutableList<TranslationBlock> {
        if (blocks.isEmpty()) return mutableListOf()
        val effectiveComparator = resolveOrderComparator(blocks, readingOrderMode)
        val pending = blocks.sortedWith(effectiveComparator).toMutableList()
        val grouped = mutableListOf<TranslationBlock>()
        while (pending.isNotEmpty()) {
            var group = pending.removeAt(0)
            val currentGroupBlocks = mutableListOf(group)
            var changed: Boolean
            do {
                changed = false
                val iterator = pending.listIterator()
                while (iterator.hasNext()) {
                    val candidate = iterator.next()
                    if (shouldMerge(group, candidate, strict, effectiveComparator, panelBarrier, sameBalloon)) {
                        currentGroupBlocks.add(candidate)
                        group = merge(group, candidate, effectiveComparator)
                        iterator.remove()
                        changed = true
                    }
                }
            } while (changed)
            val orderedBlocks = currentGroupBlocks.sortedWith(effectiveComparator)
            group.text = joinOrderedSegments(orderedBlocks.map { it.text.trim() })
            group.translation = orderedBlocks.map { it.translation.trim() }.filter(String::isNotEmpty).joinToString(" ")
            grouped += group
        }
        return grouped.sortedWith(effectiveComparator).toMutableList()
    }

    private fun shouldMerge(
        a: TranslationBlock,
        b: TranslationBlock,
        strict: Boolean,
        orderComparator: Comparator<TranslationBlock>,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)?,
        sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? = null,
    ): Boolean {
        // Each experimental block owns a separately permission-clipped cleanup mask.
        // Merging would make ownership ambiguous and could authorize unrelated glyph removal.
        if (a.dbnetCleanupMask != null || b.dbnetCleanupMask != null) return false
        if (a.balloonCompartmentId != null && b.balloonCompartmentId != null && a.balloonCompartmentId != b.balloonCompartmentId) return false
        if (belongToDifferentBalloonInstances(a, b)) return false
        // After a partial provider response, do not erase an untranslated source
        // by attaching its cleanup to a paragraph which has a translation.
        if (a.translation.isBlank() != b.translation.isBlank()) return false
        // Never merge across detected panel frames, gutters, or separate speech-balloon walls.
        if (panelBarrier?.invoke(a, b) == true) return false
        sameBalloon?.invoke(a, b)?.let { return it }
        val hasTinyFragment = minOf(a.text.trim().length, b.text.trim().length) <= 4
        if (abs(a.angle - b.angle) > MAX_ANGLE_DIFFERENCE && !hasTinyFragment) return false
        val bothVerticalCjk = isVerticalCjkBlock(a) && isVerticalCjkBlock(b)
        if (bothVerticalCjk) {
            return shouldMergeVerticalCjkColumns(a, b, strict, panelBarrier)
        }
        if (stackedWithoutSharedColumn(a, b)) return false
        if (areSteppedRectangularBoxes(a, b)) return false
        // Prevent side-by-side double-balloon text columns (common in B&W manga) from braiding together.
        run {
            val vOverlap = minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)
            val minH = minOf(a.height, b.height).coerceAtLeast(1f)
            val hOverlap = (minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)).coerceAtLeast(0f)
            val minW = minOf(a.width, b.width).coerceAtLeast(1f)
            val hGap = maxOf(a.x - (b.x + b.width), b.x - (a.x + a.width), 0f)
            val centerDiffX = abs((a.x + a.width * 0.5f) - (b.x + b.width * 0.5f))
            val symWRef = maxOf(a.symWidth, b.symWidth, 12f)
            val symHRef = maxOf(a.symHeight, b.symHeight, 12f)
            val sideBySideSpan = hGap >= symWRef * 1.25f ||
                (hOverlap / minW <= 0.12f && centerDiffX >= minW * 0.85f)
            if (vOverlap >= minH * 0.25f && sideBySideSpan) {
                val cyDiff = abs((a.y + a.height * 0.5f) - (b.y + b.height * 0.5f))
                val eitherMultiLine = a.height >= symHRef * 1.75f || b.height >= symHRef * 1.75f ||
                    a.sourceRegions.size >= 2 || b.sourceRegions.size >= 2
                val offBaseline = cyDiff >= symHRef * 0.32f
                val wideColumnGap = hGap >= symWRef * 2.0f
                if (eitherMultiLine || offBaseline || wideColumnGap) {
                    return false
                }
            }
        }

        val diagonallySeparated = areDiagonallySeparatedSources(a, b)
        val staggeredLobes = areStaggeredLobes(a, b)
        val strongDiagonalOffset = staggeredLobes && hasDistinctDiagonalLobes(a, b)
        val openEnded = isOpenEndedContinuation(a, b, orderComparator)
        val staggeredFinishedLobes = (!openEnded && staggeredLobes) || strongDiagonalOffset
        val relaxStylizedHeaderRule = shareSameBalloonForStyleRelaxation(a, b, diagonallySeparated, staggeredFinishedLobes)
        if (!relaxStylizedHeaderRule && differentLetteringCase(a.text, b.text)) return false

        val maxSizeRatio = if (relaxStylizedHeaderRule) MAX_SAME_BALLOON_SIZE_RATIO else MAX_VISUAL_SIZE_RATIO
        val visualSizeCompatible = visualTextSizeSimilar(a, b, maxSizeRatio)
        val paragraphGlyphGap = if (strict) MAX_PADDLE_PARAGRAPH_GLYPH_GAP else MAX_COMIC_PARAGRAPH_GLYPH_GAP
        val continuousParagraph = visualSizeCompatible && !diagonallySeparated && openEnded && shouldMergeByProximity(a, b, paragraphGlyphGap)
        val connectorContinuation = visualSizeCompatible && !diagonallySeparated && !strict && endsWithConnector(a, b, orderComparator) && shouldMergeByProximity(a, b, MAX_CONNECTOR_GLYPH_GAP)

        val aBgTop = a.backgroundColor
        val bBgTop = b.backgroundColor
        val bothDarkTextBoxes = aBgTop != null && bBgTop != null &&
            ((aBgTop ushr 16 and 0xFF) * 299 + (aBgTop ushr 8 and 0xFF) * 587 + (aBgTop and 0xFF) * 114) <= 70_000 &&
            ((bBgTop ushr 16 and 0xFF) * 299 + (bBgTop ushr 8 and 0xFF) * 587 + (bBgTop and 0xFF) * 114) <= 70_000
        val textVerticalGap = maxOf(b.y - (a.y + a.height), a.y - (b.y + b.height))
        val lineStepH = maxOf(a.symHeight, b.symHeight).coerceAtLeast(10f)
        if (bothDarkTextBoxes && textVerticalGap > lineStepH * 2.6f) {
            return false
        }

        if (a.balloonDetected || b.balloonDetected) {
            if (a.balloonDetected && b.balloonDetected) {
                if (!colorsAreCompatible(a.backgroundColor, b.backgroundColor)) return false
                // Multiple OCR blocks inside the exact same confirmed balloon (and same compartment)
                // belong together even when serif/thin fonts split them into slightly offset sub-boxes.
                if (shareSameConfirmedBalloonInstance(a, b) &&
                    a.balloonCompartmentId == b.balloonCompartmentId &&
                    !diagonallySeparated &&
                    !staggeredFinishedLobes &&
                    !differentLetteringCase(a.text, b.text)
                ) {
                    return true
                }
                val firstLayout = a.layoutRegion
                val secondLayout = b.layoutRegion
                if (firstLayout != null && secondLayout != null) {
                    val sharedArea = intersectionArea(firstLayout, secondLayout)
                    val smallerArea = minOf(firstLayout.area(), secondLayout.area()).coerceAtLeast(1f)
                    val sharedRatio = sharedArea / smallerArea
                    val aBg = a.backgroundColor
                    val bBg = b.backgroundColor
                    val bothDarkBoxes = aBg != null && bBg != null &&
                        ((aBg ushr 16 and 0xFF) * 299 + (aBg ushr 8 and 0xFF) * 587 + (aBg and 0xFF) * 114) <= 70_000 &&
                        ((bBg ushr 16 and 0xFF) * 299 + (bBg ushr 8 and 0xFF) * 587 + (bBg and 0xFF) * 114) <= 70_000
                    val aTrim = a.text.trimEnd()
                    val endsClosedSentence = aTrim.lastOrNull()?.let {
                        it in charArrayOf('.', '!', '?', '"', '\u201d', '\'')
                    } == true && !aTrim.endsWith("...") && !aTrim.endsWith("..")
                    val staggeredBoxes = staggeredLobes || areStaggeredRegions(firstLayout, secondLayout)
                    val horizontalStepRatio = kotlin.math.abs(firstLayout.x - secondLayout.x) /
                        minOf(firstLayout.width, secondLayout.width).coerceAtLeast(1f)
                    val minLayW = minOf(firstLayout.width, secondLayout.width).coerceAtLeast(1f)
                    val edgeStepRatio = maxOf(
                        abs(firstLayout.x - secondLayout.x) / minLayW,
                        abs((firstLayout.x + firstLayout.width) - (secondLayout.x + secondLayout.width)) / minLayW,
                    )
                    if (bothDarkBoxes && sharedRatio <= 0.03f && edgeStepRatio >= 0.22f) {
                        return false
                    }
                    if (bothDarkBoxes && endsClosedSentence &&
                        (sharedRatio < 0.25f || ((staggeredBoxes || horizontalStepRatio >= 0.22f) && sharedRatio < 0.50f))
                    ) {
                        return false
                    }
                    val minSharedRatio = if (diagonallySeparated || staggeredFinishedLobes) DIAGONAL_SHARED_BALLOON_RATIO else MIN_SHARED_BALLOON_RATIO
                    if (sharedRatio >= minSharedRatio) return true
                    val horizCenterDelta = abs((firstLayout.x + firstLayout.width / 2f) - (secondLayout.x + secondLayout.width / 2f))
                    val vertCenterDelta = abs((firstLayout.y + firstLayout.height / 2f) - (secondLayout.y + secondLayout.height / 2f))
                    val minLayH = minOf(firstLayout.height, secondLayout.height).coerceAtLeast(1f)
                    if (sharedRatio < 0.35f && horizCenterDelta > minLayW * 0.55f && !shareSameConfirmedBalloonInstance(a, b)) return false
                    if (sharedRatio < 0.20f && !openEnded && vertCenterDelta > minLayH * 0.65f && !shareSameConfirmedBalloonInstance(a, b)) return false
                    val layoutsClearlySeparated = detectedLayoutsClearlySeparated(a, b, firstLayout, secondLayout)
                    if (sharedRatio <= 0.03f && staggeredBoxes) {
                        return false
                    }
                    if (a.translation.isNotBlank() && b.translation.isNotBlank()) {
                        // After translation, source OCR punctuation must not pull two detached
                        // balloon regions back together. A connector may join only a very close
                        // split region; clearly separated detected balloons always stay apart.
                        if (layoutsClearlySeparated || diagonallySeparated || staggeredFinishedLobes) return false
                        return connectorContinuation
                    }
                    // Only allow open-ended paragraph continuity across sub-threshold layouts when
                    // they are NOT clearly detached balloons (preventing cross-panel/cross-bubble merges).
                    if (continuousParagraph && !layoutsClearlySeparated && (panelBarrier == null || sharedRatio > 0f)) return true
                    if (staggeredFinishedLobes) return false
                    // Inside the same balloon area or proximity, allow dialogue sentences to merge
                    // unless they belong to diagonally separate figure-8 lobes or merely kiss at edges.
                    if (!layoutsClearlySeparated && !diagonallySeparated &&
                        (openEnded || sharedRatio >= 0.25f || shouldMergeByProximity(a, b, paragraphGlyphGap))
                    ) {
                        return true
                    }
                    if (connectorContinuation && layoutsClearlySeparated) return false
                }
                if (staggeredFinishedLobes) return false
                return continuousParagraph || connectorContinuation
            }
            if (staggeredFinishedLobes) return false
            val detected = if (a.balloonDetected) a else b
            val candidate = if (a.balloonDetected) b else a
            // Strict balloon vs non-balloon isolation: NEVER allow a confirmed speech balloon
            // to absorb an exterior non-balloon UI label / monitor cell (e.g. "B LESÃO C").
            if (!colorsAreCompatible(a.backgroundColor, b.backgroundColor)) return false
            if (candidate.regionType == TranslationBlock.REGION_TYPE_LABEL && detected.regionType != TranslationBlock.REGION_TYPE_LABEL) {
                // Only merge a mis-tagged fragment if its center is genuinely inside the detected balloon
                // or shares the same confirmed balloon instance key.
                val insideConfirmed = shareSameConfirmedBalloonInstance(a, b) ||
                    detected.layoutRegion?.let { l ->
                        val cx = candidate.x + candidate.width / 2f
                        val cy = candidate.y + candidate.height / 2f
                        cx in l.x..(l.x + l.width) && cy in l.y..(l.y + l.height)
                    } == true
                if (!insideConfirmed) return false
            }
            val detectedLayout = detected.layoutRegion
            if (detectedLayout != null && visualSizeCompatible) {
                val candidateCenterX = candidate.x + candidate.width / 2f
                val candidateCenterY = candidate.y + candidate.height / 2f
                val centerIsInside = candidateCenterX in detectedLayout.x..(detectedLayout.x + detectedLayout.width) && candidateCenterY in detectedLayout.y..(detectedLayout.y + detectedLayout.height)
                val overlapsDetected = intersectionArea(candidate.sourceRegion(), detectedLayout) > 0f
                val candOverlapFrac = intersectionArea(candidate.sourceRegion(), detectedLayout) /
                    (candidate.width.coerceAtLeast(1f) * candidate.height.coerceAtLeast(1f))
                val differentCase = differentLetteringCase(a.text, b.text)
                if (centerIsInside || (!diagonallySeparated && overlapsDetected && !differentCase && candOverlapFrac >= 0.15f)) return true
                val verticalGapPx = maxOf(a.y - (b.y + b.height), b.y - (a.y + a.height), 0f)
                val horizOverlap = (minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)).coerceAtLeast(0f)
                val horizRatio = horizOverlap / minOf(a.width, b.width).coerceAtLeast(1f)
                val maxLineGap = maxOf(a.symHeight, b.symHeight, 12f) * 0.85f
                if (!diagonallySeparated &&
                    !differentCase &&
                    horizRatio >= 0.45f &&
                    verticalGapPx <= maxLineGap &&
                    colorsAreCompatible(a.backgroundColor, b.backgroundColor)
                ) {
                    return true
                }
            }
            return shareSameConfirmedBalloonInstance(a, b) && !diagonallySeparated && visualSizeCompatible
        }
        if (staggeredFinishedLobes) return false
        if (!openEnded && textVerticalGap > lineStepH * 1.9f) return false
        // Cycle A (Rodada 05.8): prevent transitive non-balloon / SFX explosions across empty gaps
        // or panel gutters (e.g. Kingdom Hearts "PARAR! CREAK, AXEL." & Whimsical Cursed Sword "AGITE...").
        val anySfx = a.regionType == TranslationBlock.REGION_TYPE_SFX || b.regionType == TranslationBlock.REGION_TYPE_SFX
        val nonBalloonOverlap = intersectionArea(a.sourceRegion(), b.sourceRegion())
        val minNonBalloonArea = minOf(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        if (anySfx && nonBalloonOverlap / minNonBalloonArea < 0.25f) return false
        val unionRegion = enclosing(a.sourceRegion(), b.sourceRegion())
        val sumAreas = (a.width * a.height + b.width * b.height).coerceAtLeast(1f)
        val nonBalloonGap = maxOf(
            maxOf(a.x - (b.x + b.width), b.x - (a.x + a.width), 0f),
            maxOf(a.y - (b.y + b.height), b.y - (a.y + a.height), 0f),
        )
        if (unionRegion.area() > sumAreas * 3.6f && nonBalloonGap > lineStepH * 1.15f) return false
        val horizOverlapNonBalloon = minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)
        val horizGapNonBalloon = maxOf(a.x - (b.x + b.width), b.x - (a.x + a.width), 0f)
        if (horizGapNonBalloon > maxOf(a.symWidth, b.symWidth, 14f) * 2.2f) return false
        if (horizOverlapNonBalloon <= 0f && unionRegion.width > maxOf(a.width, b.width) * 2.2f) return false
        return visualSizeCompatible && !diagonallySeparated && (continuousParagraph || connectorContinuation || shouldMergeByProximity(a, b, paragraphGlyphGap))
    }

    private fun areStaggeredLobes(a: TranslationBlock, b: TranslationBlock): Boolean =
        areStaggeredRects(a.x, a.width, b.x, b.width)

    private fun areStaggeredRegions(a: TranslationRegion, b: TranslationRegion): Boolean =
        areStaggeredRects(a.x, a.width, b.x, b.width)

    private fun areStaggeredRects(ax: Float, aw: Float, bx: Float, bw: Float): Boolean {
        val horizontalOverlap = (minOf(ax + aw, bx + bw) - maxOf(ax, bx)).coerceAtLeast(0f)
        val minWidth = minOf(aw, bw).coerceAtLeast(1f)
        val maxWidth = maxOf(aw, bw).coerceAtLeast(1f)
        val overlapRatio = horizontalOverlap / minWidth
        val centerDiffX = abs((ax + aw / 2f) - (bx + bw / 2f))
        return overlapRatio < MAX_STAGGERED_LOBE_OVERLAP && centerDiffX > maxWidth * MIN_STAGGERED_CENTER_SHIFT_RATIO
    }

    private fun areDiagonallySeparatedSources(a: TranslationBlock, b: TranslationBlock): Boolean {
        val horizontalOverlap = (minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)).coerceAtLeast(0f)
        val minWidth = minOf(a.width, b.width).coerceAtLeast(1f)
        val maxWidth = maxOf(a.width, b.width).coerceAtLeast(1f)
        val overlapRatio = horizontalOverlap / minWidth
        val centerDiffX = abs((a.x + a.width / 2f) - (b.x + b.width / 2f))
        return overlapRatio < MAX_DIAGONAL_LOBE_OVERLAP && centerDiffX > maxWidth * MIN_DIAGONAL_CENTER_SHIFT_RATIO
    }

    private fun detectedLayoutsClearlySeparated(a: TranslationBlock, b: TranslationBlock, first: TranslationRegion, second: TranslationRegion): Boolean {
        val horizontalGap = maxOf(first.x - (second.x + second.width), second.x - (first.x + first.width), 0f)
        val verticalGap = maxOf(first.y - (second.y + second.height), second.y - (first.y + first.height), 0f)
        val glyphHeight = maxOf(a.symHeight, b.symHeight).coerceAtLeast(1f)
        return maxOf(horizontalGap, verticalGap) > glyphHeight * MAX_DETECTED_LAYOUT_GLYPH_GAP
    }

    private fun visualTextSizeSimilar(
        a: TranslationBlock,
        b: TranslationBlock,
        maxRatio: Float = MAX_VISUAL_SIZE_RATIO,
    ): Boolean {
        val heightRatio = ratio(a.symHeight, b.symHeight)
        val widthRatio = ratio(apparentCharacterWidth(a), apparentCharacterWidth(b))
        return heightRatio <= maxRatio && widthRatio <= maxRatio
    }

    private fun apparentCharacterWidth(block: TranslationBlock): Float {
        // Grouped text joins physical lines with spaces. Its growing length is
        // no longer a line measurement; retain the original weighted glyph size.
        if (block.sourceRegions.isNotEmpty() && block.symWidth.isFinite() && block.symWidth > 0f) return block.symWidth
        // A paragraph's width belongs to its longest line, not all its lines.
        val compactLength = block.text.lineSequence()
            .maxOfOrNull { line -> line.count { !it.isWhitespace() } }
            ?.coerceAtLeast(1) ?: 1
        val measuredWidth = block.width.coerceAtLeast(1f) / compactLength
        return if (block.symWidth > 0f) (block.symWidth + measuredWidth) / 2f else measuredWidth
    }

    private fun ratio(first: Float, second: Float): Float {
        val smaller = minOf(first, second).coerceAtLeast(1f)
        return maxOf(first, second).coerceAtLeast(1f) / smaller
    }

    private fun isOpenEndedContinuation(
        a: TranslationBlock,
        b: TranslationBlock,
        orderComparator: Comparator<TranslationBlock> = readingOrder,
    ): Boolean {
        val first = listOf(a, b).sortedWith(orderComparator).first()
        val normalized = first.text.trimEnd().dropLastWhile { it in "\"'”’)]}」』】》" }
        return normalized.lastOrNull()?.let { it !in ".!?…:;。！？；：" } == true
    }

    private fun endsWithConnector(
        a: TranslationBlock,
        b: TranslationBlock,
        orderComparator: Comparator<TranslationBlock> = readingOrder,
    ): Boolean {
        val lastWord = connectorText(a, b, orderComparator).trimEnd().substringAfterLast(' ').trim { !it.isLetter() }.lowercase()
        return lastWord in continuationConnectors
    }

    private fun connectorText(
        a: TranslationBlock,
        b: TranslationBlock,
        orderComparator: Comparator<TranslationBlock> = readingOrder,
    ): String {
        val first = listOf(a, b).sortedWith(orderComparator).first()
        return first.translation.takeIf(String::isNotBlank) ?: first.text
    }

    private fun isVerticalCjkBlock(b: TranslationBlock): Boolean {
        if (b.height <= b.width * 1.15f) return false
        return b.text.any { ch ->
            ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'
        }
    }

    private fun shouldMergeVerticalCjkColumns(
        a: TranslationBlock,
        b: TranslationBlock,
        strict: Boolean,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)?,
    ): Boolean {
        if (panelBarrier?.invoke(a, b) == true) return false
        if (belongToDifferentBalloonInstances(a, b)) return false
        if (!visualTextSizeSimilar(a, b)) return false
        if (!colorsAreCompatible(a.backgroundColor, b.backgroundColor)) return false
        if (a.balloonDetected && b.balloonDetected) {
            val l1 = a.layoutRegion
            val l2 = b.layoutRegion
            if (l1 != null && l2 != null) {
                val sharedArea = intersectionArea(l1, l2)
                val smaller = minOf(l1.area(), l2.area()).coerceAtLeast(1f)
                if (sharedArea / smaller >= MIN_SHARED_BALLOON_RATIO) return true
                if (panelBarrier != null && sharedArea <= 0f) return false
            }
        }
        val yOverlap = (minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)).coerceAtLeast(0f)
        val minH = minOf(a.height, b.height).coerceAtLeast(1f)
        val colWidth = maxOf(minOf(a.width, b.width), maxOf(a.symWidth, b.symWidth)).coerceAtLeast(8f)
        val topAligned = abs(a.y - b.y) <= colWidth * 2.0f
        if (yOverlap / minH < 0.28f && !topAligned) return false
        val hGap = maxOf(a.x - (b.x + b.width), b.x - (a.x + a.width), 0f)
        val maxGap = colWidth * if (strict) 1.5f else 1.8f
        return hGap <= maxGap
    }

    private fun joinOrderedSegments(segments: List<String>): String {
        val cleaned = segments.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val sb = StringBuilder(cleaned.first())
        for (i in 1 until cleaned.size) {
            val nextSeg = cleaned[i]
            val prev = sb.lastOrNull()
            val next = nextSeg.firstOrNull()
            val bothCjk = prev != null && next != null && isCjkChar(prev) && isCjkChar(next)
            val singleTrailingHyphen = sb.length >= 3 && sb[sb.length - 1] == '-' && sb[sb.length - 2] != '-' &&
                sb[sb.length - 2].let { it in 'A'..'Z' || it in 'a'..'z' } &&
                next != null && (next in 'A'..'Z' || next in 'a'..'z')
            if (singleTrailingHyphen) {
                var pwStart = sb.length - 2
                while (pwStart > 0 && sb[pwStart - 1].let { it in 'A'..'Z' || it in 'a'..'z' }) pwStart--
                val prevWord = sb.substring(pwStart, sb.length - 1)
                var nwEnd = 0
                while (nwEnd < nextSeg.length && nextSeg[nwEnd].let { it in 'A'..'Z' || it in 'a'..'z' }) nwEnd++
                val nextWord = nextSeg.substring(0, nwEnd)
                if (prevWord.length >= 2 && nextWord.isNotEmpty()) {
                    val keepHyphen = prevWord.uppercase() in COMPOUND_HYPHEN_PREFIXES ||
                        nextWord.uppercase() in HONORIFIC_OR_RANK_SUFFIXES
                    if (keepHyphen) {
                        sb.append(nextSeg)
                    } else {
                        sb.deleteCharAt(sb.length - 1)
                        sb.append(nextSeg)
                    }
                    continue
                }
            }
            if (!bothCjk) sb.append(' ')
            sb.append(nextSeg)
        }
        return sb.toString()
    }

    private val COMPOUND_HYPHEN_PREFIXES = setOf(
        "TWENTY", "THIRTY", "FORTY", "FIFTY", "SIXTY", "SEVENTY", "EIGHTY", "NINETY",
        "SELF", "NON", "ANTI", "HALF", "WELL", "HIGH", "LOW", "ALL", "EX", "CO", "RE",
        "PRE", "POST", "SEMI", "MULTI", "SUB", "OVER", "UNDER",
        "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN",
        "MID", "FULL", "LONG", "SHORT",
    )
    private val HONORIFIC_OR_RANK_SUFFIXES = setOf(
        "SAN", "KUN", "CHAN", "SAMA", "SENSEI", "SENPAI", "NIM", "HYUNG", "OPPA",
        "NOONA", "UNNIE", "RANK", "CLASS", "SHI", "SSI",
    )

    private fun isCjkChar(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF' ||
            ch in "、。！？「」『』・…"

    private fun shouldMergeByProximity(a: TranslationBlock, b: TranslationBlock, maxGlyphGap: Float = MAX_GLYPH_GAP): Boolean {
        val left = maxOf(a.x, b.x)
        val right = minOf(a.x + a.width, b.x + b.width)
        val horizontalOverlap = (right - left).coerceAtLeast(0f)
        val overlapRatio = horizontalOverlap / minOf(a.width, b.width).coerceAtLeast(1f)
        val centerA = a.x + a.width / 2f
        val centerB = b.x + b.width / 2f
        val centersAligned = abs(centerA - centerB) <= maxOf(a.width, b.width) * MAX_CENTER_OFFSET_RATIO
        val top = maxOf(a.y, b.y)
        val bottom = minOf(a.y + a.height, b.y + b.height)
        val verticalGap = (top - bottom).coerceAtLeast(0f)
        val glyphHeight = maxOf(a.symHeight, b.symHeight).coerceAtLeast(1f)
        val horizontalDistance = maxOf(0f, maxOf(a.x, b.x) - minOf(a.x + a.width, b.x + b.width))
        val horizontallyNear = horizontalDistance <= glyphHeight * 1.5f
        return verticalGap <= glyphHeight * maxGlyphGap && (overlapRatio >= MIN_HORIZONTAL_OVERLAP || centersAligned || horizontallyNear)
    }

    private fun merge(
        a: TranslationBlock,
        b: TranslationBlock,
        orderComparator: Comparator<TranslationBlock> = readingOrder,
    ): TranslationBlock {
        val ordered = listOf(a, b).sortedWith(orderComparator)
        val orderedSourceRegions = ordered.flatMap { block ->
            block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        }
        val orderedSourceTexts = ordered.flatMap { block ->
            when {
                block.sourceTexts.size == block.sourceRegions.size && block.sourceTexts.isNotEmpty() -> block.sourceTexts
                block.sourceRegions.size <= 1 -> listOf(block.text.trim())
                else -> emptyList()
            }
        }
        val orderedCleanupRegions = ordered.flatMap { block ->
            block.resolvedCleanupPatches(Float.MAX_VALUE, Float.MAX_VALUE).map { it.region }
        }
        val source = enclosing(a.sourceRegion(), b.sourceRegion())
        val anyDetectedBalloon = a.balloonDetected || b.balloonDetected
        val mergedLayout = when {
            a.balloonDetected && b.balloonDetected -> {
                val first = a.layoutRegion
                val second = b.layoutRegion
                if (first != null && second != null) {
                    val sharedArea = intersectionArea(first, second)
                    val smallerArea = minOf(first.area(), second.area()).coerceAtLeast(1f)
                    if (sharedArea / smallerArea >= MIN_SHARED_BALLOON_RATIO) {
                        enclosing(first, second)
                    } else {
                        // Invariant: if two non-overlapping fragments are merged inside a single dialogue,
                        // never orphan either source cleanup footprint behind an unrendered gap.
                        enclosing(first, second)
                    }
                } else {
                    enclosingNullable(first, second)
                }
            }
            a.balloonDetected -> mergeWithDetectedLayout(a, b)
            b.balloonDetected -> mergeWithDetectedLayout(b, a)
            else -> enclosingNullable(a.layoutRegion, b.layoutRegion) ?: enclosing(a.defaultLayoutRegion(), b.defaultLayoutRegion())
        }
        val mergedBackground = when {
            a.balloonDetected && !b.balloonDetected -> a.backgroundColor ?: b.backgroundColor
            b.balloonDetected && !a.balloonDetected -> b.backgroundColor ?: a.backgroundColor
            else -> averageColor(a.backgroundColor, b.backgroundColor)
        }
        val mergedForeground = when {
            a.balloonDetected && !b.balloonDetected -> a.foregroundColor ?: b.foregroundColor
            b.balloonDetected && !a.balloonDetected -> b.foregroundColor ?: a.foregroundColor
            else -> averageColor(a.foregroundColor, b.foregroundColor)
        }
        val mergedRegionType = when {
            a.regionType != TranslationBlock.REGION_TYPE_DIALOGUE -> a.regionType
            else -> b.regionType
        }
        val harmonizedFontStyle = when {
            mergedRegionType == TranslationBlock.REGION_TYPE_DIALOGUE -> {
                val sA = ordered.first().fontStyle
                val sB = ordered.last().fontStyle
                if (sA == sB) sA else null
            }
            else -> ordered.first().fontStyle ?: ordered.last().fontStyle
        }
        val (mergedLeftFractions, mergedRightFractions) = when (mergedLayout) {
            a.layoutRegion -> a.contourLeftFractions to a.contourRightFractions
            b.layoutRegion -> b.contourLeftFractions to b.contourRightFractions
            else -> emptyList<Float>() to emptyList()
        }
        return TranslationBlock(
            text = joinOrderedSegments(ordered.map { it.text.trim() }), translation = ordered.map { it.translation.trim() }.filter(String::isNotEmpty).joinToString(" "),
            width = source.width, height = source.height, x = source.x, y = source.y,
            symHeight = weightedAverage(a.symHeight, a.text.length, b.symHeight, b.text.length), symWidth = weightedAverage(a.symWidth, a.text.length, b.symWidth, b.text.length), angle = weightedAverage(a.angle, a.text.length, b.angle, b.text.length),
            cleanupRegion = enclosing(a.cleanupRegion ?: a.defaultCleanupRegion(), b.cleanupRegion ?: b.defaultCleanupRegion()), layoutRegion = mergedLayout,
            backgroundColor = mergedBackground, foregroundColor = mergedForeground, balloonDetected = anyDetectedBalloon,
            regionType = mergedRegionType,
            outlineColor = a.outlineColor ?: b.outlineColor,
            outlineWidthPx = a.outlineWidthPx ?: b.outlineWidthPx,
            contourLeftFractions = mergedLeftFractions,
            contourRightFractions = mergedRightFractions,
            geometryVersion = maxOf(a.geometryVersion, b.geometryVersion),
            sourceRegions = orderedSourceRegions,
            sourceTexts = if (orderedSourceTexts.size == orderedSourceRegions.size) orderedSourceTexts else emptyList(),
            sourceCleanupRegions = orderedCleanupRegions,
            balloonInstanceRegions = (a.balloonInstanceRegions + b.balloonInstanceRegions).distinct(),
            balloonInstanceKeys = (a.balloonInstanceKeys + b.balloonInstanceKeys).distinct(),
            serverBalloon = a.serverBalloon.takeIf { it == b.serverBalloon },
            serverPanel = a.serverPanel.takeIf { it == b.serverPanel },
            readingOrder = minOfNullable(a.readingOrder, b.readingOrder),
            fontStyle = harmonizedFontStyle,
            gradientTopColor = ordered.first().gradientTopColor ?: ordered.last().gradientTopColor,
            gradientBottomColor = ordered.first().gradientBottomColor ?: ordered.last().gradientBottomColor,
            originalOcrText = ordered.mapNotNull { it.originalOcrText?.takeIf(String::isNotBlank) ?: it.text.takeIf(String::isNotBlank) }
                .joinToString(" ")
                .ifBlank { null },
        )
    }

    private fun shareSameConfirmedBalloonInstance(a: TranslationBlock, b: TranslationBlock): Boolean {
        val firstByDetector = a.balloonInstanceKeys.distinct().mapNotNull(::parseBalloonInstanceKey).groupBy { it.scope to it.detector }
        val secondByDetector = b.balloonInstanceKeys.distinct().mapNotNull(::parseBalloonInstanceKey).groupBy { it.scope to it.detector }
        val sharedDetectors = firstByDetector.keys.intersect(secondByDetector.keys)
        if (sharedDetectors.isEmpty()) return false
        return sharedDetectors.any { key ->
            val firstIds = firstByDetector.getValue(key).map { it.id }.toSet()
            val secondIds = secondByDetector.getValue(key).map { it.id }.toSet()
            firstIds.size == 1 && firstIds == secondIds
        }
    }

    private fun shareSameBalloonForStyleRelaxation(
        a: TranslationBlock,
        b: TranslationBlock,
        diagonallySeparated: Boolean,
        staggeredFinishedLobes: Boolean,
    ): Boolean {
        if (belongToDifferentBalloonInstances(a, b)) return false
        if (shareSameConfirmedBalloonInstance(a, b)) return true
        if (diagonallySeparated || staggeredFinishedLobes) return false
        if (!colorsAreCompatible(a.backgroundColor, b.backgroundColor)) return false
        val firstLayout = a.layoutRegion
        val secondLayout = b.layoutRegion
        if (a.balloonDetected && b.balloonDetected && firstLayout != null && secondLayout != null) {
            val sharedArea = intersectionArea(firstLayout, secondLayout)
            val smallerArea = minOf(firstLayout.area(), secondLayout.area()).coerceAtLeast(1f)
            if (sharedArea / smallerArea >= 0.45f) return true
        }
        val detected = when {
            a.balloonDetected -> a
            b.balloonDetected -> b
            else -> null
        } ?: return false
        val other = if (detected === a) b else a
        val layout = detected.layoutRegion ?: return false
        val cx = other.x + other.width / 2f
        val cy = other.y + other.height / 2f
        return cx in layout.x..(layout.x + layout.width) && cy in layout.y..(layout.y + layout.height)
    }

    private fun belongToDifferentBalloonInstances(a: TranslationBlock, b: TranslationBlock): Boolean {
        val firstKeys = a.balloonInstanceKeys.distinct()
        val secondKeys = b.balloonInstanceKeys.distinct()
        if (firstKeys.isNotEmpty() && secondKeys.isNotEmpty()) {
            val firstByDetector = firstKeys.mapNotNull(::parseBalloonInstanceKey).groupBy { it.scope to it.detector }
            val secondByDetector = secondKeys.mapNotNull(::parseBalloonInstanceKey).groupBy { it.scope to it.detector }
            for (detectorKey in firstByDetector.keys.intersect(secondByDetector.keys)) {
                val firstIds = firstByDetector.getValue(detectorKey).map { it.id }.toSet()
                val secondIds = secondByDetector.getValue(detectorKey).map { it.id }.toSet()
                if (firstIds.size != 1 || secondIds.size != 1 || firstIds != secondIds) return true
            }
        }

        val firstInstances = a.balloonInstanceRegions
        val secondInstances = b.balloonInstanceRegions
        if (firstInstances.isEmpty() && secondInstances.isEmpty()) return false

        fun sourceCenters(block: TranslationBlock): List<Pair<Float, Float>> =
            (block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }).map { region ->
                region.x + region.width / 2f to region.y + region.height / 2f
            }

        fun containsCenter(region: TranslationRegion, center: Pair<Float, Float>, block: TranslationBlock): Boolean {
            val horizontalMargin = maxOf(2f, block.symWidth * INSTANCE_REGION_TOLERANCE)
            val verticalMargin = maxOf(2f, block.symHeight * INSTANCE_REGION_TOLERANCE)
            return center.first in (region.x - horizontalMargin)..(region.x + region.width + horizontalMargin) &&
                center.second in (region.y - verticalMargin)..(region.y + region.height + verticalMargin)
        }

        return when {
            firstInstances.isNotEmpty() && secondInstances.isNotEmpty() -> {
                val firstInsideSecond = sourceCenters(a).all { center -> secondInstances.any { containsCenter(it, center, a) } }
                val secondInsideFirst = sourceCenters(b).all { center -> firstInstances.any { containsCenter(it, center, b) } }
                !(firstInsideSecond && secondInsideFirst)
            }
            firstInstances.isNotEmpty() -> sourceCenters(b).any { center -> firstInstances.none { containsCenter(it, center, b) } }
            else -> sourceCenters(a).any { center -> secondInstances.none { containsCenter(it, center, a) } }
        }
    }

    private data class BalloonInstanceKey(val scope: String, val detector: String, val id: String)

    private fun parseBalloonInstanceKey(value: String): BalloonInstanceKey? {
        val parts = value.split('|')
        if (parts.size == 2) {
            return BalloonInstanceKey(parts[0], "bubblepop", parts[1])
        }
        if (parts.size < 3 || parts[0].isBlank() || parts[1].isBlank()) return null
        val id = parts.drop(2).joinToString("|").takeIf { it.isNotBlank() } ?: return null
        return BalloonInstanceKey(parts[0], parts[1], id)
    }

    internal fun differentLetteringCase(a: String, b: String): Boolean {
        fun stats(t: String): Triple<Int, Float, Float>? {
            val letters = t.filter { it.isLetter() && (it.isUpperCase() || it.isLowerCase()) }
            if (letters.length < 3) return null
            val upper = letters.count { it.isUpperCase() }.toFloat() / letters.length
            return Triple(letters.length, upper, 1f - upper)
        }
        val (lenA, upA, lowA) = stats(a) ?: return false
        val (lenB, upB, lowB) = stats(b) ?: return false
        if (lenA >= 6 && lenB >= 6) {
            return (upA >= 0.9f && lowB >= 0.4f) || (upB >= 0.9f && lowA >= 0.4f)
        }
        return (lenA >= 8 && upA >= 0.92f && lowB >= 0.35f) ||
            (lenB >= 8 && upB >= 0.92f && lowA >= 0.35f)
    }

    private fun stackedWithoutSharedColumn(a: TranslationBlock, b: TranslationBlock): Boolean {
        val overlapY = minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)
        if (overlapY >= 0.3f * minOf(a.height, b.height)) return false
        val overlapX = minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)
        return overlapX < 0.25f * minOf(a.width, b.width)
    }

    private fun areSteppedRectangularBoxes(a: TranslationBlock, b: TranslationBlock): Boolean {
        if (shareSameConfirmedBalloonInstance(a, b)) return false
        val lA = a.layoutRegion
        val lB = b.layoutRegion
        val isBoxLike = a.regionType == TranslationBlock.REGION_TYPE_CAPTION ||
            b.regionType == TranslationBlock.REGION_TYPE_CAPTION ||
            (lA != null && lB != null && a.contourLeftFractions.isEmpty() && b.contourLeftFractions.isEmpty())
        val rA = lA ?: a.sourceRegion()
        val rB = lB ?: b.sourceRegion()
        val sharedRatio = intersectionArea(rA, rB) / minOf(rA.area(), rB.area()).coerceAtLeast(1f)
        if (sharedRatio > 0.12f) return false
        val minW = minOf(rA.width, rB.width).coerceAtLeast(1f)
        val leftDelta = abs(rA.x - rB.x)
        val rightDelta = abs((rA.x + rA.width) - (rB.x + rB.width))
        val sameSideStep = (rA.x < rB.x && rA.x + rA.width < rB.x + rB.width) ||
            (rB.x < rA.x && rB.x + rB.width < rA.x + rA.width)
        val edgeStepRatio = maxOf(leftDelta, rightDelta) / minW
        if (isBoxLike && edgeStepRatio >= 0.20f) return true
        if (sameSideStep && leftDelta >= minW * 0.22f && rightDelta >= minW * 0.22f) return true
        return false
    }

    private fun hasDistinctDiagonalLobes(a: TranslationBlock, b: TranslationBlock): Boolean {
        if (shareSameConfirmedBalloonInstance(a, b)) return false
        val lA = a.layoutRegion ?: a.sourceRegion()
        val lB = b.layoutRegion ?: b.sourceRegion()
        val sharedRatio = intersectionArea(lA, lB) / minOf(lA.area(), lB.area()).coerceAtLeast(1f)
        return sharedRatio < 0.22f && areStaggeredRects(lA.x, lA.width, lB.x, lB.width)
    }

    private fun minOfNullable(a: Int?, b: Int?): Int? = when {
        a == null -> b
        b == null -> a
        else -> minOf(a, b)
    }

    private fun mergeWithDetectedLayout(
        detected: TranslationBlock,
        other: TranslationBlock,
    ): TranslationRegion {
        val detectedLayout = detected.layoutRegion ?: detected.defaultLayoutRegion()
        val otherCenterX = other.x + other.width / 2f
        val otherCenterY = other.y + other.height / 2f
        val centerInsideDetected = otherCenterX in detectedLayout.x..(detectedLayout.x + detectedLayout.width) &&
            otherCenterY in detectedLayout.y..(detectedLayout.y + detectedLayout.height)
        if (centerInsideDetected) return detectedLayout
        val otherLayout = other.layoutRegion ?: other.defaultLayoutRegion()
        return enclosing(detectedLayout, otherLayout)
    }

    private fun isAdjacentToDetectedBalloon(
        candidate: TranslationBlock,
        detected: TranslationBlock,
        detectedLayout: TranslationRegion,
        maxGlyphGap: Float,
    ): Boolean {
        val marginX = maxOf(candidate.symWidth * 1.5f, 12f)
        val horizontallyContained = candidate.x >= detectedLayout.x - marginX &&
            candidate.x + candidate.width <= detectedLayout.x + detectedLayout.width + marginX
        if (!horizontallyContained) return false
        return shouldMergeByProximity(candidate, detected, maxGlyphGap)
    }

    private fun weightedAverage(first: Float, firstWeight: Int, second: Float, secondWeight: Int): Float { val w1 = firstWeight.coerceAtLeast(1); val w2 = secondWeight.coerceAtLeast(1); return (first * w1 + second * w2) / (w1 + w2) }
    private fun colorsAreCompatible(first: Int?, second: Int?): Boolean { if (first == null || second == null) return true; val r = first.red() - second.red(); val g = first.green() - second.green(); val b = first.blue() - second.blue(); return r * r + g * g + b * b <= MAX_COLOR_DISTANCE_SQUARED }
    private fun averageColor(first: Int?, second: Int?): Int? = when { first == null -> second; second == null -> first; else -> ((average(first.alpha(), second.alpha()) shl 24) or (average(first.red(), second.red()) shl 16) or (average(first.green(), second.green()) shl 8) or average(first.blue(), second.blue())) }
    private fun average(first: Int, second: Int) = (first + second) / 2
    private fun Int.alpha() = ushr(24) and 0xff; private fun Int.red() = ushr(16) and 0xff; private fun Int.green() = ushr(8) and 0xff; private fun Int.blue() = this and 0xff
    private fun TranslationRegion.area() = width.coerceAtLeast(0f) * height.coerceAtLeast(0f)
    private fun intersectionArea(first: TranslationRegion, second: TranslationRegion): Float { val w = (minOf(first.x + first.width, second.x + second.width) - maxOf(first.x, second.x)).coerceAtLeast(0f); val h = (minOf(first.y + first.height, second.y + second.height) - maxOf(first.y, second.y)).coerceAtLeast(0f); return w * h }
    private fun enclosingNullable(first: TranslationRegion?, second: TranslationRegion?): TranslationRegion? = when { first == null -> second; second == null -> first; else -> enclosing(first, second) }
    private fun enclosing(first: TranslationRegion, second: TranslationRegion): TranslationRegion { val l = minOf(first.x, second.x); val t = minOf(first.y, second.y); val r = maxOf(first.x + first.width, second.x + second.width); val b = maxOf(first.y + first.height, second.y + second.height); return TranslationRegion(l, t, r - l, b - t) }
    internal fun resolveOrderComparator(
        blocks: List<TranslationBlock>,
        readingOrderMode: Int,
    ): Comparator<TranslationBlock> {
        if (readingOrderMode == 0 && blocks.isNotEmpty() && blocks.all { it.readingOrder != null }) {
            return serverOrder
        }
        val useRtl = when (readingOrderMode) {
            1 -> true
            2 -> false
            else -> blocks.count { it.height > it.width * 1.45f } * 2 >= blocks.size.coerceAtLeast(1)
        }
        if (!useRtl) return readingOrder
        // Strict transitive row-band RTL comparator (fixes TimSort non-transitivity on staggered layouts)
        val bandPx = (blocks.map { it.symHeight.coerceAtLeast(16f) }.sorted().let {
            if (it.isEmpty()) 90f else it[it.size / 2] * 3.8f
        }).coerceIn(48f, 140f)
        return compareBy<TranslationBlock>(
            { (it.y / bandPx).toInt() },
            { -(it.x + it.width) },
            { it.y },
        )
    }

    private val readingOrder = compareBy<TranslationBlock> { it.y }.thenBy { it.x }
    private val serverOrder = compareBy<TranslationBlock> { it.readingOrder ?: Int.MAX_VALUE }.thenBy { it.y }.thenBy { it.x }
    private const val MAX_ANGLE_DIFFERENCE = 12f; private const val MIN_SHARED_BALLOON_RATIO = 0.15f; private const val DIAGONAL_SHARED_BALLOON_RATIO = 0.55f; private const val MAX_DIAGONAL_LOBE_OVERLAP = 0.25f; private const val MIN_DIAGONAL_CENTER_SHIFT_RATIO = 0.55f; private const val MAX_STAGGERED_LOBE_OVERLAP = 0.50f; private const val MIN_STAGGERED_CENTER_SHIFT_RATIO = 0.38f; private const val MAX_CENTER_OFFSET_RATIO = 0.65f; private const val MAX_GLYPH_GAP = 2.0f; private const val MAX_COMIC_PARAGRAPH_GLYPH_GAP = 2.8f; private const val MAX_PADDLE_PARAGRAPH_GLYPH_GAP = 2.6f; private const val MAX_CONNECTOR_GLYPH_GAP = 3.8f; private const val MAX_DETECTED_LAYOUT_GLYPH_GAP = 0.85f; private const val MIN_HORIZONTAL_OVERLAP = 0.15f; private const val MAX_COLOR_DISTANCE_SQUARED = 4_900; private const val MAX_VISUAL_SIZE_RATIO = 2.2f; private const val MAX_SAME_BALLOON_SIZE_RATIO = 2.35f; private const val INSTANCE_REGION_TOLERANCE = 0.65f
    private val continuationConnectors = setOf("a", "an", "the", "of", "to", "in", "on", "at", "from", "for", "with", "by", "and", "or", "but", "my", "your", "his", "her", "our", "their", "this", "that", "o", "os", "as", "um", "uma", "uns", "umas", "de", "do", "da", "dos", "das", "em", "no", "na", "nos", "nas", "ao", "aos", "à", "às", "para", "por", "com", "sem", "pelo", "pela", "num", "numa", "e", "ou", "mas", "meu", "minha", "seu", "sua", "nosso", "nossa", "que")
}
