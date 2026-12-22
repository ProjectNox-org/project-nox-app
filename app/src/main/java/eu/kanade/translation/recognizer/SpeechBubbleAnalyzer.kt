package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.Color
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationColors
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.clamped
import eu.kanade.translation.model.defaultCleanupRegion
import eu.kanade.translation.model.defaultLayoutRegion
import eu.kanade.translation.model.inset
import eu.kanade.translation.model.sourceRegion
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SpeechBubbleAnalysis(
    val cleanupRegion: TranslationRegion,
    val layoutRegion: TranslationRegion,
    val backgroundColor: Int?,
    val foregroundColor: Int? = null,
    val balloonDetected: Boolean = false,
    val regionType: String = TranslationBlock.REGION_TYPE_DIALOGUE,
    val contourLeftFractions: List<Float> = emptyList(),
    val contourRightFractions: List<Float> = emptyList(),
    val cleanupMask: DbnetCleanupMask? = null,
    val balloonInstanceRegions: List<TranslationRegion> = emptyList(),
    val balloonInstanceKeys: List<String> = emptyList(),
)

class SpeechBubbleAnalyzer(
    private val bitmap: Bitmap,
    private val pageWidth: Int,
    private val pageHeight: Int,
    textRegions: List<TranslationRegion> = emptyList(),
    private val bubblePopMask: BubblePopMask? = null,
    private val useBubblePopCleanupMask: Boolean = true,
    private val bubblePopInstanceScope: String = "page",
) {
    private var yoloBubbleMap: YoloBubbleMap? = null

    internal fun setYoloBubbleMap(map: YoloBubbleMap?) {
        yoloBubbleMap = map
    }
    private val scaleX = bitmap.width / pageWidth.coerceAtLeast(1).toFloat()
    private val scaleY = bitmap.height / pageHeight.coerceAtLeast(1).toFloat()
    private val pixels = IntArray(bitmap.width * bitmap.height).apply { bitmap.getPixels(this, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    internal val sharedPixels: IntArray get() = pixels
    // Original OCR footprints, before grouping. A neighboring line of lettering
    // is not a balloon outline, but the space between the footprints still is
    // inspected normally so separate balloons cannot join through this mask.
    private val textBounds = textRegions.map {
        intArrayOf(toBitmapX(it.x), toBitmapY(it.y), toBitmapX(it.x + it.width), toBitmapY(it.y + it.height))
    }
    private val safeTextBoundsByColor = mutableMapOf<Int, List<IntArray>>()

    fun analyze(block: TranslationBlock): SpeechBubbleAnalysis {
        val cleanup = block.defaultCleanupRegion(pageWidth.toFloat(), pageHeight.toFloat())
        val fallbackLayout = block.defaultLayoutRegion(pageWidth.toFloat(), pageHeight.toFloat())
        val backgroundSample = sampleBackgroundColor(block)
        val originalSources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        val yoloMatches = originalSources.mapNotNull { source -> yoloBubbleMap?.match(source) }
        val bubblePopConfirmed = originalSources.any { source ->
            bubblePopMask?.contains(source, pageWidth, pageHeight) == true
        }
        val yoloConfirmed = yoloMatches.isNotEmpty()
        val detected = backgroundSample?.takeIf { it.confidence >= MIN_DETECTION_CONFIDENCE }?.let {
            detectBalloonInterior(block, it.color, externallyConfirmed = bubblePopConfirmed || yoloConfirmed)
        } ?: if ((bubblePopConfirmed || yoloConfirmed) && backgroundSample != null) {
            recoverMultiScaleContour(block, backgroundSample.color, originalSources)
        } else {
            null
        }
        val overlayColor = backgroundSample?.takeIf { it.confidence >= MIN_OVERLAY_CONFIDENCE }?.color
        // YOLO's region is an instance-segmentation AABB that can span pinched connected
        // lobes; NEVER assign yoloMatches.region to detectedLayout (Yomotsu 3f98e93).
        val detectedLayout = detected?.region
        val balloonInstanceRegions = buildList<TranslationRegion> {
            detected?.separatedLobeRegion?.let(::add)
            originalSources.forEach { source ->
                bubblePopMask?.instanceRegion(source, pageWidth, pageHeight)?.let(::add)
            }
            yoloMatches.forEach { match -> add(match.region) }
        }.distinct()
        val bubblePopInstanceKeys = originalSources.mapNotNull { source ->
            bubblePopMask?.instanceId(source, pageWidth, pageHeight)?.let { instanceId ->
                "$bubblePopInstanceScope|$instanceId"
            }
        }.distinct()
        val yoloInstanceKeys = yoloMatches.map { match ->
            "$bubblePopInstanceScope|yolo|${match.instanceId}"
        }.distinct()
        val balloonInstanceKeys = (bubblePopInstanceKeys + yoloInstanceKeys).distinct()
        val isConfirmedBalloon = detectedLayout != null || bubblePopConfirmed || yoloConfirmed ||
            balloonInstanceRegions.isNotEmpty() || balloonInstanceKeys.isNotEmpty()
        val resolvedFallbackLayout = if (detectedLayout == null && overlayColor != null) {
            val constrained = constrainToVisibleBoundary(fallbackLayout, block.sourceRegion(), overlayColor, originalSources)
            val src = block.sourceRegion()
            val maxShiftX = max(12f, block.width * 0.18f)
            val maxShiftY = max(12f, block.height * 0.18f)
            val centerShiftX = abs((constrained.x + constrained.width * 0.5f) - (src.x + src.width * 0.5f))
            val centerShiftY = abs((constrained.y + constrained.height * 0.5f) - (src.y + src.height * 0.5f))
            if (constrained.width >= block.width * 0.85f &&
                constrained.height >= block.height * 0.85f &&
                centerShiftX <= maxShiftX &&
                centerShiftY <= maxShiftY
            ) {
                constrained
            } else {
                fallbackLayout
            }
        } else {
            fallbackLayout
        }
        val resolvedLayoutInitial = (detectedLayout ?: resolvedFallbackLayout).clamped(pageWidth.toFloat(), pageHeight.toFloat())
        val isConnectedLobe = detected?.separatedLobeRegion != null || balloonInstanceRegions.size > 1
        val isBrightSpeechFill = overlayColor != null && run {
            val r = (overlayColor ushr 16) and 0xFF
            val g = (overlayColor ushr 8) and 0xFF
            val b = overlayColor and 0xFF
            (r * 299 + g * 587 + b * 114) / 1000 >= 215
        }
        val provisionalCaptionCandidate = detected != null && overlayColor != null && !detected.curvedOuterCorners &&
            !isConnectedLobe &&
            !(isBrightSpeechFill && bubblePopConfirmed) &&
            (resolvedLayoutInitial.width / resolvedLayoutInitial.height.coerceAtLeast(1f)) !in 0.85f..1.18f &&
            (detected.region.width / detected.region.height.coerceAtLeast(1f)).let { it >= 1.25f || it <= 0.80f } &&
            block.text.length >= 22

        val rawContour2d = if (detectedLayout != null && overlayColor != null) {
            analyzeContour2D(
                region = resolvedLayoutInitial,
                backgroundColor = overlayColor,
                originalSources = originalSources,
                uniformBox = false,
                symHeightPx = (block.symHeight * scaleY).coerceAtLeast(10f),
            )
        } else if (isConfirmedBalloon && overlayColor != null) {
            // Multi-scale fallback for giant B&W scans and dark-on-dark ovals where 1x scan hit ctr=0.
            recoverMultiScaleContour2D(
                region = resolvedLayoutInitial,
                backgroundColor = overlayColor,
                originalSources = originalSources,
                symHeightPx = (block.symHeight * scaleY).coerceAtLeast(10f),
            )
        } else {
            Contour2DResult(
                trimmedRegion = resolvedLayoutInitial,
                leftFractions = emptyList(),
                rightFractions = emptyList(),
                jaggedShoutRatio = 0f,
            )
        }
        val hasUniformRectContour = rawContour2d.leftFractions.size >= 5 &&
            rawContour2d.leftFractions.size == rawContour2d.rightFractions.size &&
            run {
                val spans = rawContour2d.leftFractions.indices.map { idx ->
                    (rawContour2d.rightFractions[idx] - rawContour2d.leftFractions[idx]).coerceAtLeast(0f)
                }
                val n = spans.size
                val midSpan = spans[n / 2].coerceAtLeast(0.01f)
                val topSpan = spans[1.coerceAtMost(n - 1)]
                val botSpan = spans[(n - 2).coerceAtLeast(0)]
                topSpan / midSpan >= 0.85f && botSpan / midSpan >= 0.85f
            }
        val isCaptionBox = provisionalCaptionCandidate &&
            !isConnectedLobe &&
            hasUniformRectContour &&
            !block.text.contains('!') &&
            !block.text.contains('?')
        val contour2d = if (isCaptionBox) {
            val uniformN = rawContour2d.leftFractions.size.coerceAtLeast(3)
            rawContour2d.copy(
                leftFractions = List(uniformN) { 0.03f },
                rightFractions = List(uniformN) { 0.97f },
            )
        } else {
            rawContour2d
        }
        val resolvedLayout = contour2d.trimmedRegion.clamped(pageWidth.toFloat(), pageHeight.toFloat())
        val strongShoutText = block.text.count { it == '!' || it == '！' } >= 2 ||
            block.text.contains("?!") ||
            block.text.contains("!?")
        val shoutTextSignal = strongShoutText || block.text.contains('!') || block.text.contains('！')
        val pageArea = (pageWidth.toFloat() * pageHeight.toFloat()).coerceAtLeast(1f)
        val blockArea = block.width.coerceAtLeast(1f) * block.height.coerceAtLeast(1f)
        val ownPxX0 = toBitmapX(block.x)
        val ownPxY0 = toBitmapY(block.y)
        val ownPxX1 = toBitmapX(block.x + block.width)
        val ownPxY1 = toBitmapY(block.y + block.height)
        val symPxH = (toBitmapY(block.symHeight) - toBitmapY(0f)).coerceAtLeast(10).toFloat()
        val isLexicalTrueSfx = isTrueLexicalSfx(block.text)
        val hasVerticalColumnSibling = textBounds.any { peer ->
            val pX0 = peer[0]
            val pY0 = peer[1]
            val pX1 = peer[2]
            val pY1 = peer[3]
            val sameBox = pX0 >= ownPxX0 - 3 && pX1 <= ownPxX1 + 3 && pY0 >= ownPxY0 - 3 && pY1 <= ownPxY1 + 3
            if (sameBox) return@any false
            val hOv = (minOf(ownPxX1, pX1) - maxOf(ownPxX0, pX0)).coerceAtLeast(0)
            val minW = minOf(ownPxX1 - ownPxX0, pX1 - pX0).coerceAtLeast(1)
            val vGap = maxOf(0, maxOf(ownPxY0, pY0) - minOf(ownPxY1, pY1))
            hOv >= minW * 0.35f && vGap <= symPxH * 2.2f
        }
        val isolatedArtworkNoise = !isConfirmedBalloon &&
            !hasVerticalColumnSibling &&
            block.sourceRegions.size <= 1 &&
            block.text.trim().length <= 3 &&
            block.text.trim().all { it.isLetterOrDigit() } &&
            !block.text.trim().equals("NO", ignoreCase = true) &&
            !block.text.trim().equals("OK", ignoreCase = true) &&
            !block.text.trim().equals("HI", ignoreCase = true) &&
            !block.text.trim().equals("YES", ignoreCase = true)
        val wordsTrimmed = block.text.trim().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        val smallNonBalloonLabel = !isConfirmedBalloon &&
            !hasVerticalColumnSibling &&
            !isLexicalTrueSfx &&
            block.sourceRegions.size <= 1 &&
            abs(block.angle) < 12f &&
            block.text.trim().length <= 12 &&
            wordsTrimmed.size <= 1 &&
            blockArea < pageArea * 0.0055f &&
            minOf(block.width, block.height) < 64f &&
            !block.text.any { it in ".!?。！？…" }
        val oversizedStylizedNonBalloonSfx = !isConfirmedBalloon &&
            !hasVerticalColumnSibling &&
            block.sourceRegions.size <= 1 &&
            wordsTrimmed.size == 1 &&
            block.text.trim().length <= 7 &&
            block.height >= 95f &&
            (block.text.none(Char::isUpperCase) || !block.text.any { it in ".?!…" })
        val isSystemPanel = isSystemWindowPanel(
            text = block.text,
            overlayColor = overlayColor,
            isCaptionBox = isCaptionBox,
            hasUniformRectContour = hasUniformRectContour,
            isConfirmedBalloon = isConfirmedBalloon,
        )
        val regionType = when {
            isSystemPanel -> TranslationBlock.REGION_TYPE_SYSTEM
            (isLexicalTrueSfx || isolatedArtworkNoise || oversizedStylizedNonBalloonSfx) && !isConfirmedBalloon -> TranslationBlock.REGION_TYPE_SFX
            smallNonBalloonLabel -> TranslationBlock.REGION_TYPE_LABEL
            isCaptionBox && !isConfirmedBalloon -> TranslationBlock.REGION_TYPE_CAPTION
            (contour2d.jaggedShoutRatio >= 0.042f && (strongShoutText || block.text.contains('!'))) ||
                contour2d.jaggedShoutRatio >= 0.075f -> TranslationBlock.REGION_TYPE_SHOUT
            contour2d.jaggedShoutRatio in 0.030f..0.074f &&
                !shoutTextSignal &&
                block.text.contains("...") -> TranslationBlock.REGION_TYPE_THOUGHT
            else -> TranslationBlock.REGION_TYPE_DIALOGUE
        }
        return SpeechBubbleAnalysis(
            cleanupRegion = overlayColor?.let {
                constrainToVisibleBoundary(cleanup, block.sourceRegion(), it, containSource = true)
            } ?: cleanup,
            layoutRegion = resolvedLayout,
            backgroundColor = overlayColor,
            foregroundColor = overlayColor?.let(TranslationColors::contrastingForeground) ?: Color.BLACK,
            balloonDetected = isConfirmedBalloon,
            regionType = regionType,
            contourLeftFractions = contour2d.leftFractions,
            contourRightFractions = contour2d.rightFractions,
            cleanupMask = if (useBubblePopCleanupMask && bubblePopConfirmed && overlayColor != null) {
                buildBubbleCleanupMask(originalSources, overlayColor)
            } else {
                null
            },
            balloonInstanceRegions = balloonInstanceRegions,
            balloonInstanceKeys = balloonInstanceKeys,
        )
    }

    private fun buildBubbleCleanupMask(
        sources: List<TranslationRegion>,
        backgroundColor: Int,
    ): DbnetCleanupMask? {
        if (pageWidth <= 0 || pageHeight <= 0 || bitmap.isRecycled) return null
        val rangesByRow = sortedMapOf<Int, MutableList<Pair<Int, Int>>>()
        var scannedPixels = 0L
        var textPixels = 0L

        for (source in sources) {
            val left = (source.x * scaleX).roundToInt().coerceIn(0, bitmap.width)
            val top = (source.y * scaleY).roundToInt().coerceIn(0, bitmap.height)
            val right = ((source.x + source.width) * scaleX).roundToInt().coerceIn(0, bitmap.width)
            val bottom = ((source.y + source.height) * scaleY).roundToInt().coerceIn(0, bitmap.height)
            if (right <= left || bottom <= top) continue
            scannedPixels += (right - left).toLong() * (bottom - top).toLong()
            if (scannedPixels > MAX_BUBBLE_MASK_SCAN_PIXELS) return null

            for (bitmapY in top until bottom) {
                var runStart = -1
                val rowOffset = bitmapY * bitmap.width
                for (bitmapX in left until right) {
                    val pixel = pixels[rowOffset + bitmapX]
                    val isInkPixel = argbAlpha(pixel) >= MIN_ALPHA &&
                        (colorDistanceSquared(pixel, backgroundColor) >= MIN_CLEANUP_COLOR_DISTANCE_SQUARED ||
                            abs(luminance(pixel) - luminance(backgroundColor)) >= MIN_CLEANUP_LUMINANCE_DELTA)
                    if (isInkPixel) {
                        if (runStart < 0) runStart = bitmapX
                        textPixels++
                    } else if (runStart >= 0) {
                        addPageMaskRun(rangesByRow, bitmapY, runStart, bitmapX)
                        runStart = -1
                    }
                }
                if (runStart >= 0) addPageMaskRun(rangesByRow, bitmapY, runStart, right)
            }
        }

        if (textPixels < MIN_BUBBLE_MASK_PIXELS || rangesByRow.isEmpty()) return null
        val encodedRuns = ArrayList<Int>()
        var erasedPixels = 0L
        for ((y, intervals) in rangesByRow) {
            intervals.sortBy { it.first }
            var start = -1
            var end = -1
            for ((nextStartRaw, nextEndRaw) in intervals) {
                val nextStart = nextStartRaw.coerceIn(0, pageWidth)
                val nextEnd = nextEndRaw.coerceIn(nextStart, pageWidth)
                if (nextEnd <= nextStart) continue
                if (start < 0) {
                    start = nextStart
                    end = nextEnd
                } else if (nextStart <= end) {
                    end = maxOf(end, nextEnd)
                } else {
                    val length = end - start
                    encodedRuns += y
                    encodedRuns += start
                    encodedRuns += length
                    erasedPixels += length
                    if (encodedRuns.size / 3 > DbnetCleanupMask.MAX_RUNS ||
                        erasedPixels > DbnetCleanupMask.MAX_ERASED_PIXELS
                    ) return null
                    start = nextStart
                    end = nextEnd
                }
            }
            if (start >= 0 && end > start) {
                val length = end - start
                encodedRuns += y
                encodedRuns += start
                encodedRuns += length
                erasedPixels += length
                if (encodedRuns.size / 3 > DbnetCleanupMask.MAX_RUNS ||
                    erasedPixels > DbnetCleanupMask.MAX_ERASED_PIXELS
                ) return null
            }
        }
        if (encodedRuns.isEmpty()) return null
        val mask = DbnetCleanupMask.fromRuns(pageWidth, pageHeight, encodedRuns.toIntArray())
        return mask.takeIf { it.forEachRun(pageWidth, pageHeight) { _, _, _ -> } }
    }

    private fun addPageMaskRun(
        rangesByRow: MutableMap<Int, MutableList<Pair<Int, Int>>>,
        bitmapY: Int,
        bitmapStartX: Int,
        bitmapEndX: Int,
    ) {
        val row = (bitmapY / scaleY.coerceAtLeast(0.0001f)).toInt().coerceIn(0, pageHeight - 1)
        val start = floor(bitmapStartX / scaleX.coerceAtLeast(0.0001f)).toInt().coerceIn(0, pageWidth)
        val end = ceil(bitmapEndX / scaleX.coerceAtLeast(0.0001f)).toInt().coerceIn(start, pageWidth)
        if (end > start) rangesByRow.getOrPut(row) { mutableListOf() }.add(start to end)
    }

    private data class Contour2DResult(
        val trimmedRegion: TranslationRegion,
        val leftFractions: List<Float>,
        val rightFractions: List<Float>,
        val jaggedShoutRatio: Float,
    )

    private fun analyzeContour2D(
        region: TranslationRegion,
        backgroundColor: Int,
        originalSources: List<TranslationRegion>,
        uniformBox: Boolean,
        symHeightPx: Float = 16f,
    ): Contour2DResult {
        if (uniformBox) {
            return Contour2DResult(
                trimmedRegion = region,
                leftFractions = List(CONTOUR_SLICE_COUNT) { 0.03f },
                rightFractions = List(CONTOUR_SLICE_COUNT) { 0.97f },
                jaggedShoutRatio = 0f,
            )
        }
        val left = toBitmapX(region.x)
        val right = toBitmapX(region.x + region.width)
        val top = toBitmapY(region.y)
        val bottom = toBitmapY(region.y + region.height)
        val w = (right - left + 1).coerceAtLeast(1)
        val h = (bottom - top + 1).coerceAtLeast(1)
        if (w < 6 || h < 6) {
            return Contour2DResult(
                trimmedRegion = region,
                leftFractions = List(CONTOUR_SLICE_COUNT) { 0.04f },
                rightFractions = List(CONTOUR_SLICE_COUNT) { 0.96f },
                jaggedShoutRatio = 0f,
            )
        }

        val originalBounds = originalSources.map {
            intArrayOf(toBitmapX(it.x), toBitmapY(it.y), toBitmapX(it.x + it.width), toBitmapY(it.y + it.height))
        }
        fun isClearPixel(gx: Int, gy: Int): Boolean {
            if (originalBounds.any { gx in it[0]..it[2] && gy in it[1]..it[3] }) return true
            if (isTextPixel(gx, gy, backgroundColor)) return true
            return colorsMatch(getPixel(gx, gy), backgroundColor)
        }

        // 1. Build 2D connected clear-interior mask seeded from the original OCR footprints.
        // Filter out isolated anti-aliased glyph specks inside the bubble that are not
        // 8-connected to the outer crop perimeter so they never fragment interior scanlines.
        val clear = BooleanArray(w * h)
        for (ry in 0 until h) {
            val gy = top + ry
            val rowOff = ry * w
            for (rx in 0 until w) {
                clear[rowOff + rx] = isClearPixel(left + rx, gy)
            }
        }

        val queue = IntArray(w * h)
        val perimeterWall = BooleanArray(w * h)
        var wallHead = 0
        var wallTail = 0
        fun enqueueWall(rx: Int, ry: Int) {
            if (rx !in 0 until w || ry !in 0 until h) return
            val idx = ry * w + rx
            if (!clear[idx] && !perimeterWall[idx]) {
                perimeterWall[idx] = true
                queue[wallTail++] = idx
            }
        }
        for (rx in 0 until w) {
            enqueueWall(rx, 0)
            enqueueWall(rx, h - 1)
        }
        for (ry in 1 until h - 1) {
            enqueueWall(0, ry)
            enqueueWall(w - 1, ry)
        }
        while (wallHead < wallTail) {
            val idx = queue[wallHead++]
            val rx = idx % w
            val ry = idx / w
            for (ny in maxOf(0, ry - 1)..minOf(h - 1, ry + 1)) {
                for (nx in maxOf(0, rx - 1)..minOf(w - 1, rx + 1)) {
                    enqueueWall(nx, ny)
                }
            }
        }
        for (idx in clear.indices) {
            if (!clear[idx] && !perimeterWall[idx]) {
                clear[idx] = true
            }
        }

        val connected = BooleanArray(w * h)
        var qHead = 0
        var qTail = 0
        fun enqueue(rx: Int, ry: Int) {
            if (rx !in 0 until w || ry !in 0 until h) return
            val idx = ry * w + rx
            if (clear[idx] && !connected[idx]) {
                connected[idx] = true
                queue[qTail++] = idx
            }
        }
        for (b in originalBounds) {
            val bx0 = (b[0] - left).coerceIn(0, w - 1)
            val bx1 = (b[2] - left).coerceIn(bx0, w - 1)
            val by0 = (b[1] - top).coerceIn(0, h - 1)
            val by1 = (b[3] - top).coerceIn(by0, h - 1)
            enqueue((bx0 + bx1) / 2, (by0 + by1) / 2)
            for (sy in by0..by1 step max(1, (by1 - by0) / 4)) {
                for (sx in bx0..bx1 step max(1, (bx1 - bx0) / 4)) enqueue(sx, sy)
            }
        }
        if (qTail == 0) enqueue(w / 2, h / 2)
        while (qHead < qTail) {
            val idx = queue[qHead++]
            val rx = idx % w
            val ry = idx / w
            enqueue(rx - 1, ry)
            enqueue(rx + 1, ry)
            enqueue(rx, ry - 1)
            enqueue(rx, ry + 1)
        }

        // 1b. Connected multi-compartment balloon segmentation:
        // Prefer 2D Chamfer Distance-Transform Watershed across clustered OCR seeds so curved
        // dividers, diagonal necks, unequal lobes, and 3+ connected bubbles isolate accurately;
        // fall back to valley-locked 1D axis pinch cuts when no peer OCR seeds are present.
        val peerClusters = ConnectedBubblePartitioner.clusterPeerSeedBoxes(
            connected = connected,
            w = w,
            h = h,
            left = left,
            top = top,
            ownBounds = originalBounds,
            allTextBounds = textBounds,
            symHeightPx = symHeightPx,
        )
        val pinchedPeerClusters = ConnectedBubblePartitioner.filterPinchedPeerClusters(
            connected = connected,
            w = w,
            h = h,
            left = left,
            top = top,
            ownBounds = originalBounds,
            peerClusters = peerClusters,
        )
        var segmentedByPinch = false
        if (pinchedPeerClusters.isNotEmpty()) {
            segmentedByPinch = ConnectedBubblePartitioner.partitionByDistanceWatershed(
                connected = connected,
                w = w,
                h = h,
                ownBounds = originalBounds,
                peerClusters = pinchedPeerClusters,
                left = left,
                top = top,
            )
        }

        val srcX0 = (originalBounds.minOfOrNull { it[0] }?.minus(left) ?: (w / 3)).coerceIn(0, w - 1)
        val srcX1 = (originalBounds.maxOfOrNull { it[2] }?.minus(left) ?: ((w * 2) / 3)).coerceIn(srcX0, w - 1)
        val srcY0 = (originalBounds.minOfOrNull { it[1] }?.minus(top) ?: (h / 3)).coerceIn(0, h - 1)
        val srcY1 = (originalBounds.maxOfOrNull { it[3] }?.minus(top) ?: ((h * 2) / 3)).coerceIn(srcY0, h - 1)
        val ownCx = (srcX0 + srcX1) * 0.5f
        val ownCy = (srcY0 + srcY1) * 0.5f

        if (!segmentedByPinch) {
            val rawColSpan = IntArray(w)
            val rawRowSpan = IntArray(h)
            for (ry in 0 until h) {
                val off = ry * w
                var cnt = 0
                for (rx in 0 until w) {
                    if (connected[off + rx]) {
                        cnt++
                        rawColSpan[rx]++
                    }
                }
                rawRowSpan[ry] = cnt
            }

            data class HalfPlaneCut(val px: Float, val py: Float, val ux: Float, val uy: Float)
            val cuts = mutableListOf<HalfPlaneCut>()

            // Peer chord check when watershed couldn't seed cleanly
            val peerMinDist = max(8f, ((srcY1 - srcY0) * 0.25f))
            for (tb in textBounds) {
                val bx0 = tb[0] - left
                val by0 = tb[1] - top
                val bx1 = tb[2] - left
                val by1 = tb[3] - top
                if (bx1 < 0 || by1 < 0 || bx0 >= w || by0 >= h) continue
                val overlapsSelf = originalBounds.any { ob ->
                    val ox0 = ob[0] - left - 4
                    val oy0 = ob[1] - top - 4
                    val ox1 = ob[2] - left + 4
                    val oy1 = ob[3] - top + 4
                    bx0 <= ox1 && bx1 >= ox0 && by0 <= oy1 && by1 >= oy0
                }
                if (overlapsSelf) continue
                val px = ((bx0 + bx1) * 0.5f).coerceIn(0f, (w - 1).toFloat())
                val py = ((by0 + by1) * 0.5f).coerceIn(0f, (h - 1).toFloat())
                if (!connected[py.roundToInt().coerceIn(0, h - 1) * w + px.roundToInt().coerceIn(0, w - 1)]) continue
                val dx = px - ownCx
                val dy = py - ownCy
                val dist = kotlin.math.hypot(dx, dy)
                if (dist < peerMinDist) continue
                val ux = dx / dist
                val uy = dy / dist
                val nx = -uy
                val ny = ux
                val steps = 24
                val chords = IntArray(steps + 1)
                val maxReach = max(w, h)
                for (i in 0..steps) {
                    val mx = ownCx + dx * (i.toFloat() / steps)
                    val my = ownCy + dy * (i.toFloat() / steps)
                    var posSteps = 0
                    for (k in 1..maxReach) {
                        val sx = (mx + nx * k).roundToInt()
                        val sy = (my + ny * k).roundToInt()
                        if (sx !in 0 until w || sy !in 0 until h || !connected[sy * w + sx]) break
                        posSteps++
                    }
                    var negSteps = 0
                    for (k in 1..maxReach) {
                        val sx = (mx - nx * k).roundToInt()
                        val sy = (my - ny * k).roundToInt()
                        if (sx !in 0 until w || sy !in 0 until h || !connected[sy * w + sx]) break
                        negSteps++
                    }
                    val centerRx = mx.roundToInt().coerceIn(0, w - 1)
                    val centerRy = my.roundToInt().coerceIn(0, h - 1)
                    chords[i] = if (connected[centerRy * w + centerRx]) posSteps + negSteps + 1 else 0
                }
                val ownLobe = (0..5).maxOf { chords[it] }
                val peerLobe = (19..24).maxOf { chords[it] }
                var bestIdx = -1
                var minChord = Int.MAX_VALUE
                for (i in 3..21) {
                    if (chords[i] < minChord) {
                        minChord = chords[i]
                        bestIdx = i
                    }
                }
                val minLobe = minOf(ownLobe, peerLobe)
                if (bestIdx in 3..21 && minLobe > 0 && minChord <= minLobe * 0.80f && ownLobe >= minChord * 1.20f && peerLobe >= minChord * 1.20f) {
                    val tCut = bestIdx.toFloat() / steps
                    cuts += HalfPlaneCut(ownCx + dx * tCut, ownCy + dy * tCut, ux, uy)
                }
            }

            // Valley-locked axis-pinch detector (stops before second lobe outer dome!)
            val ownRowMax = (srcY0..srcY1).maxOfOrNull { rawRowSpan[it] } ?: 0
            ConnectedBubblePartitioner.scanValleyLockedPinch(rawRowSpan, srcY0, 2, -1, ownRowMax)?.let { cutY ->
                cuts += HalfPlaneCut(ownCx, cutY.toFloat(), 0f, -1f)
            }
            ConnectedBubblePartitioner.scanValleyLockedPinch(rawRowSpan, srcY1, h - 3, 1, ownRowMax)?.let { cutY ->
                cuts += HalfPlaneCut(ownCx, cutY.toFloat(), 0f, 1f)
            }
            val ownColMax = (srcX0..srcX1).maxOfOrNull { rawColSpan[it] } ?: 0
            ConnectedBubblePartitioner.scanValleyLockedPinch(rawColSpan, srcX0, 2, -1, ownColMax)?.let { cutX ->
                cuts += HalfPlaneCut(cutX.toFloat(), ownCy, -1f, 0f)
            }
            ConnectedBubblePartitioner.scanValleyLockedPinch(rawColSpan, srcX1, w - 3, 1, ownColMax)?.let { cutX ->
                cuts += HalfPlaneCut(cutX.toFloat(), ownCy, 1f, 0f)
            }

            if (cuts.isNotEmpty()) {
                segmentedByPinch = true
                val isolated = BooleanArray(w * h)
                qHead = 0
                qTail = 0
                fun enqueueIsolated(rx: Int, ry: Int) {
                    if (rx !in 0 until w || ry !in 0 until h) return
                    val idx = ry * w + rx
                    if (!clear[idx] || isolated[idx]) return
                    for (c in cuts) {
                        if ((rx - c.px) * c.ux + (ry - c.py) * c.uy > 0f) return
                    }
                    isolated[idx] = true
                    queue[qTail++] = idx
                }
                for (b in originalBounds) {
                    val bx0 = (b[0] - left).coerceIn(0, w - 1)
                    val bx1 = (b[2] - left).coerceIn(bx0, w - 1)
                    val by0 = (b[1] - top).coerceIn(0, h - 1)
                    val by1 = (b[3] - top).coerceIn(by0, h - 1)
                    enqueueIsolated((bx0 + bx1) / 2, (by0 + by1) / 2)
                    for (sy in by0..by1 step max(1, (by1 - by0) / 4)) {
                        for (sx in bx0..bx1 step max(1, (bx1 - bx0) / 4)) enqueueIsolated(sx, sy)
                    }
                }
                if (qTail == 0) enqueueIsolated(ownCx.roundToInt().coerceIn(0, w - 1), ownCy.roundToInt().coerceIn(0, h - 1))
                while (qHead < qTail) {
                    val idx = queue[qHead++]
                    val rx = idx % w
                    val ry = idx / w
                    enqueueIsolated(rx - 1, ry)
                    enqueueIsolated(rx + 1, ry)
                    enqueueIsolated(rx, ry - 1)
                    enqueueIsolated(rx, ry + 1)
                }
                if (qTail >= 16) {
                    System.arraycopy(isolated, 0, connected, 0, connected.size)
                } else {
                    segmentedByPinch = false
                }
            }
        }

        // 2. Per-row spans + 2D Chamfer wall-clearance erosion for spiky/jagged/connected outlines.
        // First compute raw spans to detect spiky/sawtooth perimeter jaggedness.
        val rawSpanLeft = IntArray(h) { -1 }
        val rawSpanRight = IntArray(h) { -1 }
        val rawRowWidth = IntArray(h) { 0 }
        for (ry in 0 until h) {
            val off = ry * w
            var bestL = 0
            var bestR = -1
            var curL = -1
            for (rx in 0 until w) {
                if (connected[off + rx]) {
                    if (curL < 0) curL = rx
                } else if (curL >= 0) {
                    if (rx - 1 - curL > bestR - bestL) {
                        bestL = curL
                        bestR = rx - 1
                    }
                    curL = -1
                }
            }
            if (curL >= 0 && w - 1 - curL > bestR - bestL) {
                bestL = curL
                bestR = w - 1
            }
            if (bestR >= bestL) {
                rawSpanLeft[ry] = bestL
                rawSpanRight[ry] = bestR
                rawRowWidth[ry] = bestR - bestL + 1
            }
        }
        var spikeTransitions = 0
        var spikeMeasuredRows = 0
        var prevRawL = -1
        var prevRawR = -1
        for (ry in 0 until h) {
            if (rawRowWidth[ry] <= 0) continue
            if (prevRawL >= 0) {
                val edgeDelta = max(abs(rawSpanLeft[ry] - prevRawL), abs(rawSpanRight[ry] - prevRawR))
                if (edgeDelta >= 3) spikeTransitions++
                spikeMeasuredRows++
            }
            prevRawL = rawSpanLeft[ry]
            prevRawR = rawSpanRight[ry]
        }
        val spikyWall = (spikeMeasuredRows >= 8 && spikeTransitions.toFloat() / spikeMeasuredRows >= 0.28f)
        val wallDist = IntArray(w * h)
        val infWall = 1_000_000
        for (ry in 0 until h) {
            val row = ry * w
            for (rx in 0 until w) {
                val idx = row + rx
                if (!connected[idx]) {
                    wallDist[idx] = 0
                } else {
                    var d = infWall
                    if (rx > 0) d = minOf(d, wallDist[idx - 1] + 3)
                    if (ry > 0) d = minOf(d, wallDist[idx - w] + 3)
                    if (rx > 0 && ry > 0) d = minOf(d, wallDist[idx - w - 1] + 4)
                    if (rx + 1 < w && ry > 0) d = minOf(d, wallDist[idx - w + 1] + 4)
                    wallDist[idx] = d
                }
            }
        }
        var maxWallDist = 0
        for (ry in h - 1 downTo 0) {
            val row = ry * w
            for (rx in w - 1 downTo 0) {
                val idx = row + rx
                val cur = wallDist[idx]
                if (cur == 0) continue
                var d = cur
                if (rx + 1 < w) d = minOf(d, wallDist[idx + 1] + 3)
                if (ry + 1 < h) d = minOf(d, wallDist[idx + w] + 3)
                if (rx > 0 && ry + 1 < h) d = minOf(d, wallDist[idx + w - 1] + 4)
                if (rx + 1 < w && ry + 1 < h) d = minOf(d, wallDist[idx + w + 1] + 4)
                wallDist[idx] = d
                if (d > maxWallDist) maxWallDist = d
            }
        }
        val desiredErosionPx = when {
            maxWallDist >= infWall -> 0
            spikyWall && segmentedByPinch -> maxOf(5f, minOf(minOf(w, h) * 0.085f, symHeightPx * 0.34f)).roundToInt()
            spikyWall -> maxOf(4f, minOf(minOf(w, h) * 0.075f, symHeightPx * 0.30f)).roundToInt()
            segmentedByPinch -> maxOf(3f, minOf(minOf(w, h) * 0.055f, symHeightPx * 0.22f)).roundToInt()
            else -> 0
        }
        val minRequiredSafePixels = max(16, (srcX1 - srcX0 + 1) * (srcY1 - srcY0 + 1) / 3)
        var chosenThreshold = desiredErosionPx * 3
        val safeInterior = BooleanArray(w * h)
        if (desiredErosionPx > 0) {
            while (chosenThreshold > 3) {
                var count = 0
                for (i in safeInterior.indices) {
                    val ok = connected[i] && wallDist[i] >= chosenThreshold
                    safeInterior[i] = ok
                    if (ok) count++
                }
                if (count >= minRequiredSafePixels) break
                chosenThreshold -= 3
            }
        }
        if (chosenThreshold <= 3) {
            System.arraycopy(connected, 0, safeInterior, 0, connected.size)
        }

        val rowLeft = IntArray(h) { -1 }
        val rowRight = IntArray(h) { -1 }
        val rowSpan = IntArray(h) { 0 }
        for (ry in 0 until h) {
            val off = ry * w
            var l = 0
            while (l < w && !safeInterior[off + l]) l++
            var r = w - 1
            while (r >= l && !safeInterior[off + r]) r--
            if (l <= r) {
                // Keep longest contiguous horizontal segment so spikes or tails never create side pockets.
                var bestL = l
                var bestR = l - 1
                var curL = -1
                for (rx in l..r) {
                    if (safeInterior[off + rx]) {
                        if (curL < 0) curL = rx
                    } else if (curL >= 0) {
                        if (rx - 1 - curL > bestR - bestL) {
                            bestL = curL
                            bestR = rx - 1
                        }
                        curL = -1
                    }
                }
                if (curL >= 0 && r - curL > bestR - bestL) {
                    bestL = curL
                    bestR = r
                }
                if (bestR >= bestL) {
                    rowLeft[ry] = bestL
                    rowRight[ry] = bestR
                    rowSpan[ry] = bestR - bestL + 1
                }
            }
        }

        // Compute core body width across central rows so narrow balloon tails/tips can be trimmed
        val middleSpans = (h / 4..((h * 3) / 4).coerceAtLeast(h / 4)).map { rowSpan[it] }.filter { it > 0 }.sorted()
        val coreWidth = if (middleSpans.isNotEmpty()) middleSpans[middleSpans.size / 2] else w
        val minBodySpan = max(8, (coreWidth * 0.33f).roundToInt())
        val minSrcYRel = (originalBounds.minOfOrNull { it[1] }?.minus(top) ?: (h / 4)).coerceIn(0, h - 1)
        val maxSrcYRel = (originalBounds.maxOfOrNull { it[3] }?.minus(top) ?: ((h * 3) / 4)).coerceIn(minSrcYRel, h - 1)

        var trimTop = 0
        while (trimTop < minSrcYRel && rowSpan[trimTop] < minBodySpan) trimTop++
        var trimBottom = h - 1
        while (trimBottom > maxSrcYRel && rowSpan[trimBottom] < minBodySpan) trimBottom--
        if (trimBottom - trimTop < max(8, h / 3) && !segmentedByPinch) {
            trimTop = 0
            trimBottom = h - 1
        }
        if (trimBottom - trimTop < 6) {
            trimTop = 0
            trimBottom = h - 1
        }

        var trimLeft = 0
        var trimRight = w - 1
        if (segmentedByPinch) {
            var segL = w - 1
            var segR = 0
            for (ry in trimTop..trimBottom) {
                if (rowSpan[ry] > 0) {
                    if (rowLeft[ry] < segL) segL = rowLeft[ry]
                    if (rowRight[ry] > segR) segR = rowRight[ry]
                }
            }
            // Anchor guard: keep own OCR source bounds covered and never allow watershed trim
            // to collapse away from the bubble's own OCR footprint.
            val clampedL = minOf(segL, srcX0).coerceIn(0, w - 2)
            val clampedR = maxOf(segR, srcX1).coerceIn(clampedL + 1, w - 1)
            if (clampedR - clampedL >= max(8, (srcX1 - srcX0))) {
                trimLeft = clampedL
                trimRight = clampedR
            }
            trimTop = minOf(trimTop, minSrcYRel).coerceIn(0, h - 2)
            trimBottom = maxOf(trimBottom, maxSrcYRel).coerceIn(trimTop + 1, h - 1)
        } else {
            // Trim narrow horizontal balloon tails outside the core speech-bubble body.
            val colBodySpan = IntArray(w)
            for (ry in trimTop..trimBottom) {
                if (rowSpan[ry] >= minBodySpan) {
                    val l = rowLeft[ry].coerceIn(0, w - 1)
                    val r = rowRight[ry].coerceIn(l, w - 1)
                    for (rx in l..r) {
                        if (safeInterior[ry * w + rx]) colBodySpan[rx]++
                    }
                }
            }
            val bodySliceH = (trimBottom - trimTop + 1).coerceAtLeast(1)
            val centralColSpans = (w / 4..((w * 3) / 4).coerceAtLeast(w / 4)).map { colBodySpan[it] }.filter { it > 0 }.sorted()
            val coreColH = if (centralColSpans.isNotEmpty()) centralColSpans[centralColSpans.size / 2] else bodySliceH
            val minColBodySpan = max(6, (coreColH * 0.33f).roundToInt())
            var candidateL = 0
            while (candidateL < srcX0 && colBodySpan[candidateL] < minColBodySpan) candidateL++
            var candidateR = w - 1
            while (candidateR > srcX1 && colBodySpan[candidateR] < minColBodySpan) candidateR--
            if (candidateR - candidateL >= max(8, max(w / 3, srcX1 - srcX0))) {
                trimLeft = candidateL
                trimRight = candidateR
            }
        }

        val trimmedRegion = if (trimTop > 0 || trimBottom < h - 1 || trimLeft > 0 || trimRight < w - 1) {
            val nLeft = fromBitmapX(left + trimLeft)
            val nRight = fromBitmapX(left + trimRight + 1)
            val nTop = fromBitmapY(top + trimTop)
            val nBot = fromBitmapY(top + trimBottom + 1)
            TranslationRegion(nLeft, nTop, (nRight - nLeft).coerceAtLeast(4f), (nBot - nTop).coerceAtLeast(4f))
        } else {
            region
        }

        val bodyW = (trimRight - trimLeft + 1).coerceAtLeast(1)
        val bodyH = (trimBottom - trimTop + 1).coerceAtLeast(1)
        val leftFracs = MutableList(CONTOUR_SLICE_COUNT) { 0.05f }
        val rightFracs = MutableList(CONTOUR_SLICE_COUNT) { 0.95f }
        val sliceFilled = BooleanArray(CONTOUR_SLICE_COUNT)
        var totalEdgeJitter = 0f
        var prevLf = -1f
        var prevRf = -1f

        for (sliceIdx in 0 until CONTOUR_SLICE_COUNT) {
            val sStart = trimTop + ((bodyH * sliceIdx) / CONTOUR_SLICE_COUNT)
            val sEnd = (trimTop + ((bodyH * (sliceIdx + 1)) / CONTOUR_SLICE_COUNT) - 1).coerceIn(sStart, trimBottom)
            var maxLeft = trimLeft
            var minRight = trimRight
            var any = false
            for (ry in sStart..sEnd) {
                if (rowSpan[ry] >= minBodySpan) {
                    val rl = rowLeft[ry].coerceIn(trimLeft, trimRight)
                    val rr = rowRight[ry].coerceIn(rl, trimRight)
                    if (!any) {
                        maxLeft = rl
                        minRight = rr
                        any = true
                    } else {
                        if (rl > maxLeft) maxLeft = rl
                        if (rr < minRight) minRight = rr
                    }
                }
            }
            if (any && minRight > maxLeft) {
                val rawL = ((maxLeft - trimLeft).toFloat() / bodyW) + CONTOUR_INSET_MARGIN
                val rawR = ((minRight - trimLeft + 1).toFloat() / bodyW) - CONTOUR_INSET_MARGIN
                val lf = rawL.coerceIn(0.02f, 0.84f)
                val rf = rawR.coerceIn((lf + 0.14f).coerceAtMost(0.98f), 0.98f)
                leftFracs[sliceIdx] = lf
                rightFracs[sliceIdx] = rf
                sliceFilled[sliceIdx] = true
                if (prevLf >= 0f && prevRf >= 0f) {
                    totalEdgeJitter += (abs(lf - prevLf) + abs(rf - prevRf)) * 0.5f
                }
                prevLf = lf
                prevRf = rf
            } else if (sliceIdx > 0 && sliceFilled[sliceIdx - 1]) {
                leftFracs[sliceIdx] = leftFracs[sliceIdx - 1]
                rightFracs[sliceIdx] = rightFracs[sliceIdx - 1]
                sliceFilled[sliceIdx] = true
            }
        }
        // Backfill any unfilled leading/trailing slices from the nearest measured slice
        val firstValidIdx = (0 until CONTOUR_SLICE_COUNT).firstOrNull { sliceFilled[it] }
        if (firstValidIdx != null) {
            for (i in 0 until firstValidIdx) {
                leftFracs[i] = leftFracs[firstValidIdx]
                rightFracs[i] = rightFracs[firstValidIdx]
                sliceFilled[i] = true
            }
            val lastValidIdx = (CONTOUR_SLICE_COUNT - 1 downTo 0).first { sliceFilled[it] }
            for (i in (lastValidIdx + 1) until CONTOUR_SLICE_COUNT) {
                leftFracs[i] = leftFracs[lastValidIdx]
                rightFracs[i] = rightFracs[lastValidIdx]
                sliceFilled[i] = true
            }
        }
        // Physical-reality source-footprint floor: a balloon contour slice can never collapse
        // narrower than the original printed text that already fit inside this lobe.
        if (originalBounds.isNotEmpty() && bodyW > 1) {
            for (sliceIdx in 0 until CONTOUR_SLICE_COUNT) {
                val sStart = trimTop + ((bodyH * sliceIdx) / CONTOUR_SLICE_COUNT)
                val sEnd = (trimTop + ((bodyH * (sliceIdx + 1)) / CONTOUR_SLICE_COUNT) - 1).coerceIn(sStart, trimBottom)
                var srcL = Int.MAX_VALUE
                var srcR = Int.MIN_VALUE
                for (b in originalBounds) {
                    val bTopRel = b[1] - top
                    val bBotRel = b[3] - top
                    if (bTopRel <= sEnd && bBotRel >= sStart) {
                        val bLeftRel = (b[0] - left).coerceIn(trimLeft, trimRight)
                        val bRightRel = (b[2] - left).coerceIn(trimLeft, trimRight)
                        if (bLeftRel < srcL) srcL = bLeftRel
                        if (bRightRel > srcR) srcR = bRightRel
                    }
                }
                if (srcR > srcL) {
                    val srcLeftF = ((srcL - trimLeft).toFloat() / bodyW).coerceIn(0.02f, 0.84f)
                    val srcRightF = ((srcR - trimLeft + 1).toFloat() / bodyW).coerceIn((srcLeftF + 0.14f).coerceAtMost(0.98f), 0.98f)
                    leftFracs[sliceIdx] = minOf(leftFracs[sliceIdx], srcLeftF)
                    rightFracs[sliceIdx] = maxOf(rightFracs[sliceIdx], srcRightF)
                }
            }
        }

        val avgJitter = totalEdgeJitter / (CONTOUR_SLICE_COUNT - 1).coerceAtLeast(1)
        return Contour2DResult(
            trimmedRegion = trimmedRegion,
            leftFractions = leftFracs,
            rightFractions = rightFracs,
            jaggedShoutRatio = avgJitter,
        )
    }

    private fun sampleBackgroundColor(block: TranslationBlock): BackgroundSample? {
        val samples = mutableListOf<Int>()
        val horizontal = mutableListOf<Int>()
        val vertical = mutableListOf<Int>()
        sampleRing(
            samples, block.sourceRegion(),
            max(2, (block.symWidth * scaleX * 0.65f).roundToInt()),
            max(2, (block.symHeight * scaleY * 0.65f).roundToInt()),
            horizontal, vertical,
        )
        val outer = dominantBackground(samples)
        val nearby = mutableListOf<Int>()
        for (source in block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }) {
            for (margin in 1..2) sampleRing(nearby, source, margin, margin)
        }
        val dominantNearby = dominantBackground(nearby)

        // Preserve established samples supported on both axes. A nearby collar
        // alone can be a tight caption outline rather than its background.
        // However, on spiky shout balloons over dark panels, the outer 0.65*symHeight
        // ring can step past the jagged contour onto the black panel while the interior
        // between glyphs is bright white. Reject dark outer samples contradicted by
        // bright nearby/interior evidence without affecting real dark balloons.
        if (outer != null && hasColorSupport(horizontal, outer.color) && hasColorSupport(vertical, outer.color)) {
            val outerLum = luminance(outer.color)
            if (outerLum < DARK_OUTER_LUMINANCE_THRESHOLD) {
                if (dominantNearby != null &&
                    dominantNearby.confidence >= MIN_BACKGROUND_RATIO &&
                    luminance(dominantNearby.color) >= BRIGHT_INTERIOR_MIN_LUMINANCE &&
                    !colorsMatch(dominantNearby.color, outer.color)
                ) {
                    return dominantNearby
                }
                // Only reject very dark solid borders (outerLum <= 42) if interior bright evidence is overwhelming (>= 0.74),
                // otherwise large white letters inside black narration/impact boxes ("YES.", "SHUT UP!") stay BLACK.
                val reqBrightRatio = if (outerLum <= 42) 0.74f else MIN_INTERIOR_BRIGHT_RATIO
                val brightInterior = sampleBrightInterior(block, nearby, outer.color, minRatio = reqBrightRatio)
                if (brightInterior != null) return brightInterior
            } else if (outerLum < BRIGHT_PANEL_CHECK_THRESHOLD) {
                // Light-grey/pastel outer panels (e.g. #c9d0dc) around tight white bubbles can catch
                // sampleRing() outside a narrow border. If the nearby collar already matches outer,
                // outer IS the true balloon fill (e.g. #DEDFDE gray hexagons); never snap it to white.
                val nearbyMatchesOuter = dominantNearby != null &&
                    dominantNearby.confidence >= 0.45f &&
                    colorsMatch(dominantNearby.color, outer.color)
                if (!nearbyMatchesOuter) {
                    val brightInterior = sampleBrightInterior(
                        block = block,
                        nearby = nearby,
                        darkCandidate = outer.color,
                        minRatio = 0.44f,
                        requirePureWhiteMedian = true,
                    )
                    if (brightInterior != null && luminance(brightInterior.color) >= outerLum + 20) {
                        return brightInterior
                    }
                }
            }
            return outer
        }

        // Peer OCR lines can mask the inner samples, leaving only lateral page
        // color outside the balloon. Recover evidence close to each ORIGINAL
        // source; the enclosing paragraph corners can also cross the contour.
        val sampledNearby = dominantNearby?.takeIf { it.confidence >= MIN_BACKGROUND_RATIO } ?: outer
        if (sampledNearby != null) {
            val nearbyLum = luminance(sampledNearby.color)
            if (nearbyLum < DARK_OUTER_LUMINANCE_THRESHOLD) {
                val brightInterior = sampleBrightInterior(block, nearby, sampledNearby.color)
                if (brightInterior != null) return brightInterior
            } else if (nearbyLum < BRIGHT_PANEL_CHECK_THRESHOLD) {
                val brightInterior = sampleBrightInterior(
                    block = block,
                    nearby = nearby,
                    darkCandidate = sampledNearby.color,
                    minRatio = 0.44f,
                    requirePureWhiteMedian = true,
                )
                if (brightInterior != null && luminance(brightInterior.color) >= nearbyLum + 20) {
                    return brightInterior
                }
            }
            return sampledNearby
        }

        // Fallback for shout/jagged balloons where outer ring hits dark contour spikes:
        // Sample non-text interior pixels between glyphs inside the bounding box.
        return sampleBrightInterior(block, nearby = emptyList(), darkCandidate = null, minRatio = 0.40f)
    }

    private fun sampleBrightInterior(
        block: TranslationBlock,
        nearby: List<Int>,
        darkCandidate: Int?,
        minRatio: Float = MIN_INTERIOR_BRIGHT_RATIO,
        requirePureWhiteMedian: Boolean = false,
    ): BackgroundSample? {
        val bright = mutableListOf<Int>()
        val nonInkLums = if (requirePureWhiteMedian) mutableListOf<Int>() else null
        var totalSamples = 0
        for (source in block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }) {
            val left = toBitmapX(source.x)
            val right = toBitmapX(source.x + source.width)
            val top = toBitmapY(source.y)
            val bottom = toBitmapY(source.y + source.height)
            if (right <= left || bottom <= top) continue
            val stepX = maxOf(1, (right - left) / 12)
            val stepY = maxOf(1, (bottom - top) / 12)
            for (y in top..bottom step stepY) {
                for (x in left..right step stepX) {
                    if (x in 0 until bitmap.width && y in 0 until bitmap.height) {
                        val pixel = pixels[y * bitmap.width + x]
                        if ((pixel ushr 24 and 0xff) < MIN_ALPHA) continue
                        totalSamples++
                        val lum = luminance(pixel)
                        if (nonInkLums != null && lum >= 140) {
                            nonInkLums.add(lum)
                        }
                        if (lum >= BRIGHT_INTERIOR_MIN_LUMINANCE) {
                            bright.add(pixel)
                        }
                    }
                }
            }
        }
        if (totalSamples < MIN_COLOR_SAMPLES) return null
        if (requirePureWhiteMedian && nonInkLums != null) {
            if (nonInkLums.size < MIN_COLOR_SAMPLES) return null
            val sortedLums = nonInkLums.sorted()
            val medianLum = sortedLums[sortedLums.size / 2]
            val pureWhiteRatio = sortedLums.count { it >= 238 } / sortedLums.size.toFloat()
            if (medianLum < 240 || pureWhiteRatio < 0.60f) return null
        }
        val brightRatio = bright.size / totalSamples.toFloat()
        if (darkCandidate != null) {
            val nearbySupportsDark = nearby.size >= MIN_COLOR_SAMPLES &&
                nearby.count { colorsMatch(it, darkCandidate) } / nearby.size.toFloat() >= DARK_NEARBY_CONFIRM_RATIO
            if (nearbySupportsDark && brightRatio < STRONG_INTERIOR_BRIGHT_RATIO) return null
        }
        if (brightRatio < minRatio) return null
        val dominantBright = dominantBackground(bright) ?: return null
        if (darkCandidate != null &&
            colorsMatch(dominantBright.color, darkCandidate) &&
            luminance(dominantBright.color) - luminance(darkCandidate) < 20
        ) {
            return null
        }
        return dominantBright.copy(confidence = maxOf(dominantBright.confidence, brightRatio))
    }

    private fun hasColorSupport(samples: List<Int>, color: Int): Boolean =
        samples.size >= MIN_COLOR_SAMPLES && samples.count { colorsMatch(it, color) } / samples.size.toFloat() >= MIN_BACKGROUND_RATIO

    private fun sampleRing(
        samples: MutableList<Int>, source: TranslationRegion, marginX: Int, marginY: Int,
        horizontal: MutableList<Int>? = null, vertical: MutableList<Int>? = null,
    ) {
        val left = toBitmapX(source.x); val right = toBitmapX(source.x + source.width)
        val top = toBitmapY(source.y); val bottom = toBitmapY(source.y + source.height)
        repeat(LINE_SAMPLE_COUNT) { index ->
            val fraction = index / (LINE_SAMPLE_COUNT - 1f); val x = lerp(left, right, fraction); val y = lerp(top, bottom, fraction)
            addPixel(samples, x, top - marginY)?.let { horizontal?.add(it) }
            addPixel(samples, x, bottom + marginY)?.let { horizontal?.add(it) }
            addPixel(samples, left - marginX, y)?.let { vertical?.add(it) }
            addPixel(samples, right + marginX, y)?.let { vertical?.add(it) }
        }
        // Corners still contribute to the original color cluster, but cannot
        // stand in for a missing axis after neighboring OCR samples are removed.
        addPixel(samples, left - marginX, top - marginY); addPixel(samples, right + marginX, top - marginY); addPixel(samples, left - marginX, bottom + marginY); addPixel(samples, right + marginX, bottom + marginY)
    }

    private fun dominantBackground(samples: List<Int>): BackgroundSample? {
        if (samples.size < MIN_COLOR_SAMPLES) return null
        val dominantBucket = samples.groupBy(::colorBucket).maxByOrNull { it.value.size }?.value.orEmpty()
        if (dominantBucket.size < MIN_DOMINANT_SAMPLES) return null
        val seed = packRgb(dominantBucket.map(::argbRed).median(), dominantBucket.map(::argbGreen).median(), dominantBucket.map(::argbBlue).median())
        val backgroundSamples = samples.filter { colorDistanceSquared(it, seed) <= MAX_CLUSTER_DISTANCE_SQUARED }
        if (backgroundSamples.size < MIN_DOMINANT_SAMPLES) return null
        val color = packRgb(backgroundSamples.map(::argbRed).median(), backgroundSamples.map(::argbGreen).median(), backgroundSamples.map(::argbBlue).median())
        return BackgroundSample(color, backgroundSamples.size / samples.size.toFloat())
    }

    private data class BalloonDetection(
        val region: TranslationRegion,
        val curvedOuterCorners: Boolean,
        val separatedLobeRegion: TranslationRegion? = null,
    )

    /**
     * Multi-scale normalized contour recovery for giant scans (>4 MP / broken hairline ovals)
     * and dark-on-dark bubbles where single-scale axis scanning missed the balloon walls (`ctr=0`).
     * Downsamples a local ROI, closes 1–2px micro-gaps morphologically, runs exterior-barrier
     * interior BFS, and projects the recovered region back to page coordinates.
     */
    private fun recoverMultiScaleContour(
        block: TranslationBlock,
        backgroundColor: Int,
        originalSources: List<TranslationRegion>,
    ): BalloonDetection? {
        val src = block.sourceRegion()
        val expW = maxOf(src.width * 1.6f, 160f)
        val expH = maxOf(src.height * 1.8f, 200f)
        val roiL = toBitmapX((src.x - expW).coerceAtLeast(0f))
        val roiT = toBitmapY((src.y - expH).coerceAtLeast(0f))
        val roiR = toBitmapX((src.x + src.width + expW).coerceAtMost(pageWidth.toFloat()))
        val roiB = toBitmapY((src.y + src.height + expH).coerceAtMost(pageHeight.toFloat()))
        val roiW = roiR - roiL
        val roiH = roiB - roiT
        if (roiW < 24 || roiH < 24) return null

        val targetScale = when {
            pageWidth > 1600 -> 1400f / pageWidth.toFloat()
            maxOf(roiW, roiH) > 420 -> 360f / maxOf(roiW, roiH).toFloat()
            else -> 1f
        }.coerceIn(0.25f, 1f)
        val dw = (roiW * targetScale).roundToInt().coerceIn(20, 420)
        val dh = (roiH * targetScale).roundToInt().coerceIn(20, 420)
        val bgLum = luminance(backgroundColor)
        val isDarkBubble = bgLum <= 60
        val srcBounds = originalSources.map {
            intArrayOf(
                ((toBitmapX(it.x) - roiL) * dw / roiW).coerceIn(0, dw - 1),
                ((toBitmapY(it.y) - roiT) * dh / roiH).coerceIn(0, dh - 1),
                ((toBitmapX(it.x + it.width) - roiL) * dw / roiW).coerceIn(0, dw - 1),
                ((toBitmapY(it.y + it.height) - roiT) * dh / roiH).coerceIn(0, dh - 1),
            )
        }

        // Build foreground/bg binary map where true = balloon interior match (or seed glyph box)
        val rawClear = BooleanArray(dw * dh)
        val maxDistSq = if (bgLum >= 220) 3600 else if (isDarkBubble) 2800 else 5600
        val maxLumDelta = if (bgLum >= 220) 36 else if (isDarkBubble) 32 else 48
        val bgR = backgroundColor ushr 16 and 0xFF
        val bgG = backgroundColor ushr 8 and 0xFF
        val bgB = backgroundColor and 0xFF
        for (y in 0 until dh) {
            val sy = (roiT + (y.toLong() * roiH / dh).toInt()).coerceIn(0, bitmap.height - 1)
            val sRow = sy * bitmap.width
            val dRow = y * dw
            for (x in 0 until dw) {
                val sx = (roiL + (x.toLong() * roiW / dw).toInt()).coerceIn(0, bitmap.width - 1)
                val px = pixels[sRow + sx]
                val dr = (px ushr 16 and 0xFF) - bgR
                val dg = (px ushr 8 and 0xFF) - bgG
                val db = (px and 0xFF) - bgB
                val lum = luminance(px)
                rawClear[dRow + x] = (dr * dr + dg * dg + db * db) <= maxDistSq && abs(lum - bgLum) <= maxLumDelta
            }
        }
        // Gentle 3x3 closing of 1–2px micro-gaps along hairline comic borders:
        // a barrier pixel stays barrier if it has >= 2 barrier neighbors in 3x3.
        val barrier = BooleanArray(dw * dh) { !rawClear[it] }
        val closedBarrier = barrier.copyOf()
        for (y in 1 until dh - 1) {
            val rOff = y * dw
            for (x in 1 until dw - 1) {
                val idx = rOff + x
                if (barrier[idx]) continue
                var bCount = 0
                if (barrier[idx - 1]) bCount++
                if (barrier[idx + 1]) bCount++
                if (barrier[idx - dw]) bCount++
                if (barrier[idx + dw]) bCount++
                if (bCount >= 3) closedBarrier[idx] = true
            }
        }
        // Clear seed glyph footprints so lettering inside doesn't choke interior BFS.
        for (sb in srcBounds) {
            for (y in sb[1]..sb[3]) {
                val rOff = y * dw
                for (x in sb[0]..sb[2]) closedBarrier[rOff + x] = false
            }
        }

        val visited = BooleanArray(dw * dh)
        val queue = IntArray(dw * dh)
        var head = 0
        var tail = 0
        fun enqueue(x: Int, y: Int) {
            if (x !in 0 until dw || y !in 0 until dh) return
            val i = y * dw + x
            if (!visited[i] && !closedBarrier[i]) {
                visited[i] = true
                queue[tail++] = i
            }
        }
        val cx = ((srcBounds.minOf { it[0] } + srcBounds.maxOf { it[2] }) / 2).coerceIn(0, dw - 1)
        val cy = ((srcBounds.minOf { it[1] } + srcBounds.maxOf { it[3] }) / 2).coerceIn(0, dh - 1)
        enqueue(cx, cy)
        for (sb in srcBounds) {
            enqueue((sb[0] + sb[2]) / 2, (sb[1] + sb[3]) / 2)
        }
        var touchesOuter = false
        while (head < tail) {
            val i = queue[head++]
            val x = i % dw
            val y = i / dw
            if (x == 0 || x == dw - 1 || y == 0 || y == dh - 1) {
                touchesOuter = true
            }
            enqueue(x - 1, y); enqueue(x + 1, y); enqueue(x, y - 1); enqueue(x, y + 1)
        }
        if (touchesOuter || tail < 40) return null

        var minX = dw; var maxX = 0; var minY = dh; var maxY = 0
        for (i in 0 until tail) {
            val x = queue[i] % dw
            val y = queue[i] / dw
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val detL = fromBitmapX(roiL + (minX.toLong() * roiW / dw).toInt())
        val detR = fromBitmapX(roiL + ((maxX + 1).toLong() * roiW / dw).toInt())
        val detT = fromBitmapY(roiT + (minY.toLong() * roiH / dh).toInt())
        val detB = fromBitmapY(roiT + ((maxY + 1).toLong() * roiH / dh).toInt())
        val detected = TranslationRegion(detL, detT, detR - detL, detB - detT)
            .clamped(pageWidth.toFloat(), pageHeight.toFloat())
        if (detected.width < src.width * 0.9f || detected.height < src.height * 0.9f) return null
        if (!SpeechBubbleSizePolicy.accepts(src.width, src.height, detected.width, detected.height, externallyConfirmed = true)) {
            return null
        }
        val safeLayout = detected.inset(
            horizontalInset = max(block.symWidth * 0.35f, detected.width * 0.06f),
            verticalInset = max(block.symHeight * 0.30f, detected.height * 0.06f),
        )
        return BalloonDetection(
            region = safeLayout,
            curvedOuterCorners = true,
            separatedLobeRegion = null,
        )
    }

    private fun recoverMultiScaleContour2D(
        region: TranslationRegion,
        backgroundColor: Int,
        originalSources: List<TranslationRegion>,
        symHeightPx: Float,
    ): Contour2DResult {
        val base = analyzeContour2D(
            region = region,
            backgroundColor = backgroundColor,
            originalSources = originalSources,
            uniformBox = false,
            symHeightPx = symHeightPx,
        )
        if (base.leftFractions.size >= 3) return base
        val n = 12
        val aspect = region.width / region.height.coerceAtLeast(1f)
        if (aspect !in 0.35f..2.6f) return base
        // Provide smooth elliptical fallback profile bounded inside the confirmed balloon region.
        val left = ArrayList<Float>(n)
        val right = ArrayList<Float>(n)
        for (i in 0 until n) {
            val ny = ((i + 0.5f) / n) * 2f - 1f
            val halfChord = kotlin.math.sqrt((1f - ny * ny).coerceAtLeast(0.08f)) * 0.48f
            left += (0.5f - halfChord).coerceIn(0.02f, 0.42f)
            right += (0.5f + halfChord).coerceIn(0.58f, 0.98f)
        }
        return base.copy(leftFractions = left, rightFractions = right)
    }

    private fun detectBalloonInterior(
        block: TranslationBlock,
        backgroundColor: Int,
        externallyConfirmed: Boolean = false,
    ): BalloonDetection? {
        val source = block.sourceRegion()
        val sourceLeft = toBitmapX(source.x); val sourceRight = toBitmapX(source.x + source.width); val sourceTop = toBitmapY(source.y); val sourceBottom = toBitmapY(source.y + source.height)
        val horizontalReach = maxOf(block.width * 1.6f, block.symWidth * 14f, pageWidth * 0.32f)
        val verticalReach = maxOf(block.height * 1.8f, block.symHeight * BALLOON_VERTICAL_REACH_IN_GLYPHS)
        val left = scanAxisForBalloon(sourceLeft - 1, toBitmapX(source.x - horizontalReach), -1, bitmap.width - 1, backgroundColor) { verticalMatchRatio(it, sourceTop, sourceBottom, backgroundColor) }
        val right = scanAxisForBalloon(sourceRight + 1, toBitmapX(source.x + source.width + horizontalReach), 1, bitmap.width - 1, backgroundColor) { verticalMatchRatio(it, sourceTop, sourceBottom, backgroundColor) }
        val top = scanAxisForBalloon(sourceTop - 1, toBitmapY(source.y - verticalReach), -1, bitmap.height - 1, backgroundColor) { horizontalMatchRatio(it, sourceLeft, sourceRight, backgroundColor) }
        val bottom = scanAxisForBalloon(sourceBottom + 1, toBitmapY(source.y + source.height + verticalReach), 1, bitmap.height - 1, backgroundColor) { horizontalMatchRatio(it, sourceLeft, sourceRight, backgroundColor) }
        if (listOf(left, right, top, bottom).count(ScanResult::foundBoundary) < MIN_REQUIRED_BOUNDARIES) return null
        val fallback = block.defaultLayoutRegion(pageWidth.toFloat(), pageHeight.toFloat())
        val fallbackLeft = toBitmapX(fallback.x); val fallbackRight = toBitmapX(fallback.x + fallback.width); val fallbackTop = toBitmapY(fallback.y); val fallbackBottom = toBitmapY(fallback.y + fallback.height)
        val mirroredLeft = (sourceLeft - (right.lastMatch - sourceRight).coerceAtLeast(0)).coerceIn(0, bitmap.width - 1)
        val mirroredRight = (sourceRight + (sourceLeft - left.lastMatch).coerceAtLeast(0)).coerceIn(0, bitmap.width - 1)
        val mirroredTop = (sourceTop - (bottom.lastMatch - sourceBottom).coerceAtLeast(0)).coerceIn(0, bitmap.height - 1)
        val mirroredBottom = (sourceBottom + (sourceTop - top.lastMatch).coerceAtLeast(0)).coerceIn(0, bitmap.height - 1)
        val detectedLeft = when { left.foundBoundary -> left.lastMatch; right.foundBoundary -> minOf(fallbackLeft, mirroredLeft); else -> fallbackLeft }
        val detectedRight = when { right.foundBoundary -> right.lastMatch; left.foundBoundary -> maxOf(fallbackRight, mirroredRight); else -> fallbackRight }
        val detectedTop = when { top.foundBoundary -> top.lastMatch; bottom.foundBoundary -> minOf(fallbackTop, mirroredTop); else -> fallbackTop }
        val detectedBottom = when { bottom.foundBoundary -> bottom.lastMatch; top.foundBoundary -> maxOf(fallbackBottom, mirroredBottom); else -> fallbackBottom }
        val detected = TranslationRegion(fromBitmapX(detectedLeft), fromBitmapY(detectedTop), fromBitmapX(detectedRight) - fromBitmapX(detectedLeft), fromBitmapY(detectedBottom) - fromBitmapY(detectedTop)).clamped(pageWidth.toFloat(), pageHeight.toFloat())
        if (detected.width < source.width || detected.height < source.height) return null
        if (!SpeechBubbleSizePolicy.accepts(source.width, source.height, detected.width, detected.height, externallyConfirmed = externallyConfirmed)) return null

        // A rectangle inset by ~(1 - 1/sqrt(2))/2 on EACH SIDE is the largest
        // centered rectangle whose corners stay inside an ellipse. Use that
        // only for rounded detected balloons; ordinary wide/tall balloons keep
        // the established conservative inset so existing paragraph fit is not
        // globally reduced.
        val aspect = detected.width / detected.height.coerceAtLeast(1f)
        val curvedCorners = hasCurvedOuterCorners(
            left = detectedLeft,
            right = detectedRight,
            top = detectedTop,
            bottom = detectedBottom,
            backgroundColor = backgroundColor,
        )
        val horizontalRatio = BALLOON_HORIZONTAL_INSET_RATIO
        val verticalRatio = BALLOON_VERTICAL_INSET_RATIO
        val safeLayout = detected.inset(
            horizontalInset = max(block.symWidth * 0.45f, detected.width * horizontalRatio),
            verticalInset = max(block.symHeight * 0.38f, detected.height * verticalRatio),
        )
        val minimumWidth = max(block.symWidth * 2.5f, source.width * MIN_SOURCE_DIMENSION_RATIO)
        val minimumHeight = max(block.symHeight * 2f, source.height * MIN_SOURCE_DIMENSION_RATIO)
        if (safeLayout.width < minimumWidth || safeLayout.height < minimumHeight) return null
        val originalSources = block.sourceRegions.ifEmpty { listOf(source) }
        // Once accepted, keep the measured contour even if pixel rounding makes
        // it fractionally smaller. Falling back would expand outside this balloon.
        val constrainedLayout = constrainToVisibleBoundary(safeLayout, source, backgroundColor, originalSources)
        if (!isUniformBalloonInterior(constrainedLayout, originalSources, backgroundColor)) return null
        val separatedLobe = splitConnectedBalloonAtPinch(block, constrainedLayout, backgroundColor)
        return BalloonDetection(
            region = separatedLobe ?: constrainedLayout,
            curvedOuterCorners = curvedCorners,
            separatedLobeRegion = separatedLobe,
        )
    }

    /**
     * Separates adjacent balloon interiors connected through a narrow waist (ported from Yomotsu).
     * Runs alongside contour2D/watershed and keeps farthest-peer + cutPeers verification so connected
     * figure-8 balloons split cleanly without enclosing both lobes.
     */
    private fun splitConnectedBalloonAtPinch(
        block: TranslationBlock,
        region: TranslationRegion,
        backgroundColor: Int,
    ): TranslationRegion? {
        val left = toBitmapX(region.x)
        val right = toBitmapX(region.x + region.width)
        val top = toBitmapY(region.y)
        val bottom = toBitmapY(region.y + region.height)
        val width = (right - left + 1).coerceAtLeast(1)
        val height = (bottom - top + 1).coerceAtLeast(1)
        val areaLong = width.toLong() * height
        if (width < 10 || height < 10 ||
            max(width, height) > MAX_BALLOON_PINCH_DIMENSION ||
            areaLong > MAX_BALLOON_PINCH_PIXELS
        ) return null
        val area = areaLong.toInt()

        val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        val sourceBounds = sources.map {
            intArrayOf(toBitmapX(it.x), toBitmapY(it.y), toBitmapX(it.x + it.width), toBitmapY(it.y + it.height))
        }
        val sourceLeft = sourceBounds.minOf { it[0] }
        val sourceRight = sourceBounds.maxOf { it[2] }
        val sourceTop = sourceBounds.minOf { it[1] }
        val sourceBottom = sourceBounds.maxOf { it[3] }
        if (sourceRight < left || sourceLeft > right || sourceBottom < top || sourceTop > bottom) return null

        val srcX0 = (sourceLeft - left).coerceIn(0, width - 1)
        val srcX1 = (sourceRight - left).coerceIn(srcX0, width - 1)
        val srcY0 = (sourceTop - top).coerceIn(0, height - 1)
        val srcY1 = (sourceBottom - top).coerceIn(srcY0, height - 1)
        val ownCenterX = (srcX0 + srcX1) * 0.5f
        val ownCenterY = (srcY0 + srcY1) * 0.5f

        data class PeerCandidate(val x: Float, val y: Float, val distance: Float)
        val peerMinDistance = max(8f, (srcY1 - srcY0) * 0.25f)
        val peerCandidates = textBounds.mapNotNull { peer ->
            val peerLeft = peer[0] - left
            val peerTop = peer[1] - top
            val peerRight = peer[2] - left
            val peerBottom = peer[3] - top
            if (peerRight < 0 || peerBottom < 0 || peerLeft >= width || peerTop >= height) return@mapNotNull null

            val overlapsOwnText = sourceBounds.any { own ->
                val ownLeft = own[0] - left - 4
                val ownTop = own[1] - top - 4
                val ownRight = own[2] - left + 4
                val ownBottom = own[3] - top + 4
                peerLeft <= ownRight && peerRight >= ownLeft && peerTop <= ownBottom && peerBottom >= ownTop
            }
            if (overlapsOwnText) return@mapNotNull null

            val centerX = (peerLeft + peerRight) * 0.5f
            val centerY = (peerTop + peerBottom) * 0.5f
            if (centerX < 0f || centerX > width - 1f || centerY < 0f || centerY > height - 1f) return@mapNotNull null
            val dx = centerX - ownCenterX
            val dy = centerY - ownCenterY
            val distance = sqrt(dx * dx + dy * dy)
            if (distance < peerMinDistance || distance <= 0f) return@mapNotNull null
            PeerCandidate(centerX, centerY, distance)
        }.sortedBy { it.distance }

        val nearestPeers = peerCandidates.take(MAX_BALLOON_PINCH_PEERS)
        val farthestPeer = peerCandidates.lastOrNull()
        val peers = if (farthestPeer != null && farthestPeer !in nearestPeers) {
            nearestPeers + farthestPeer
        } else {
            nearestPeers
        }
        if (peers.isEmpty()) return null

        val clear = BooleanArray(area)
        for (y in 0 until height) {
            val bitmapRow = (top + y) * bitmap.width + left
            val rowOffset = y * width
            for (x in 0 until width) {
                clear[rowOffset + x] = colorsMatch(pixels[bitmapRow + x], backgroundColor)
            }
        }
        fun markBounds(bounds: IntArray) {
            if (bounds[2] < left || bounds[0] > right || bounds[3] < top || bounds[1] > bottom) return
            val x0 = (bounds[0] - left).coerceIn(0, width - 1)
            val x1 = (bounds[2] - left).coerceIn(x0, width - 1)
            val y0 = (bounds[1] - top).coerceIn(0, height - 1)
            val y1 = (bounds[3] - top).coerceIn(y0, height - 1)
            for (y in y0..y1) {
                val rowOffset = y * width
                for (x in x0..x1) clear[rowOffset + x] = true
            }
        }
        sourceBounds.forEach(::markBounds)
        safeTextBoundsForColor(backgroundColor).forEach(::markBounds)

        val connected = BooleanArray(area)
        val queue = IntArray(area)
        var head = 0
        var tail = 0
        fun enqueueConnected(x: Int, y: Int) {
            if (x !in 0 until width || y !in 0 until height) return
            val index = y * width + x
            if (clear[index] && !connected[index]) {
                connected[index] = true
                queue[tail++] = index
            }
        }
        for (bounds in sourceBounds) {
            val x0 = (bounds[0] - left).coerceIn(0, width - 1)
            val x1 = (bounds[2] - left).coerceIn(x0, width - 1)
            val y0 = (bounds[1] - top).coerceIn(0, height - 1)
            val y1 = (bounds[3] - top).coerceIn(y0, height - 1)
            enqueueConnected((x0 + x1) / 2, (y0 + y1) / 2)
            val stepX = max(1, (x1 - x0) / 4)
            val stepY = max(1, (y1 - y0) / 4)
            for (y in y0..y1 step stepY) {
                for (x in x0..x1 step stepX) enqueueConnected(x, y)
            }
        }
        if (tail == 0) return null
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            enqueueConnected(x - 1, y)
            enqueueConnected(x + 1, y)
            enqueueConnected(x, y - 1)
            enqueueConnected(x, y + 1)
        }

        val connectedPeers = peers.filter { peer ->
            connected[peer.y.roundToInt() * width + peer.x.roundToInt()]
        }
        if (connectedPeers.isEmpty()) return null

        data class PinchCut(val x: Float, val y: Float, val directionX: Float, val directionY: Float)
        val cuts = mutableListOf<PinchCut>()
        val cutPeers = mutableListOf<Pair<Float, Float>>()
        val maxReach = max(width, height)
        val steps = 24

        for (peer in connectedPeers) {
            val dx = peer.x - ownCenterX
            val dy = peer.y - ownCenterY
            val directionX = dx / peer.distance
            val directionY = dy / peer.distance
            val normalX = -directionY
            val normalY = directionX
            val chords = IntArray(steps + 1)
            for (step in 0..steps) {
                val fraction = step / steps.toFloat()
                val midX = ownCenterX + dx * fraction
                val midY = ownCenterY + dy * fraction
                var positiveSpan = 0
                for (offset in 1..maxReach) {
                    val x = (midX + normalX * offset).roundToInt()
                    val y = (midY + normalY * offset).roundToInt()
                    if (x !in 0 until width || y !in 0 until height || !connected[y * width + x]) break
                    positiveSpan++
                }
                var negativeSpan = 0
                for (offset in 1..maxReach) {
                    val x = (midX - normalX * offset).roundToInt()
                    val y = (midY - normalY * offset).roundToInt()
                    if (x !in 0 until width || y !in 0 until height || !connected[y * width + x]) break
                    negativeSpan++
                }
                val centerX = midX.roundToInt().coerceIn(0, width - 1)
                val centerY = midY.roundToInt().coerceIn(0, height - 1)
                chords[step] = if (connected[centerY * width + centerX]) positiveSpan + negativeSpan + 1 else 0
            }

            val ownLobeWidth = (0..5).maxOf { chords[it] }
            val peerLobeWidth = (19..24).maxOf { chords[it] }
            var narrowestIndex = -1
            var narrowestWidth = Int.MAX_VALUE
            for (step in 4..20) {
                if (chords[step] < narrowestWidth) {
                    narrowestWidth = chords[step]
                    narrowestIndex = step
                }
            }
            val smallerLobeWidth = minOf(ownLobeWidth, peerLobeWidth)
            if (narrowestIndex in 4..20 &&
                narrowestWidth > 0 &&
                smallerLobeWidth > 0 &&
                narrowestWidth <= smallerLobeWidth * 0.85f &&
                ownLobeWidth >= narrowestWidth * 1.16f &&
                peerLobeWidth >= narrowestWidth * 1.16f
            ) {
                val fraction = narrowestIndex / steps.toFloat()
                cuts += PinchCut(
                    x = ownCenterX + dx * fraction,
                    y = ownCenterY + dy * fraction,
                    directionX = directionX,
                    directionY = directionY,
                )
                cutPeers += peer.x to peer.y
            }
        }
        if (cuts.isEmpty()) return null

        val isolated = BooleanArray(area)
        head = 0
        tail = 0
        fun enqueueIsolated(x: Int, y: Int) {
            if (x !in 0 until width || y !in 0 until height) return
            val index = y * width + x
            if (!clear[index] || isolated[index]) return
            if (cuts.any { cut ->
                    (x - cut.x) * cut.directionX + (y - cut.y) * cut.directionY > 0f
                }
            ) return
            isolated[index] = true
            queue[tail++] = index
        }
        for (bounds in sourceBounds) {
            val x0 = (bounds[0] - left).coerceIn(0, width - 1)
            val x1 = (bounds[2] - left).coerceIn(x0, width - 1)
            val y0 = (bounds[1] - top).coerceIn(0, height - 1)
            val y1 = (bounds[3] - top).coerceIn(y0, height - 1)
            enqueueIsolated((x0 + x1) / 2, (y0 + y1) / 2)
            val stepX = max(1, (x1 - x0) / 4)
            val stepY = max(1, (y1 - y0) / 4)
            for (y in y0..y1 step stepY) {
                for (x in x0..x1 step stepX) enqueueIsolated(x, y)
            }
        }
        if (tail == 0) return null
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            enqueueIsolated(x - 1, y)
            enqueueIsolated(x + 1, y)
            enqueueIsolated(x, y - 1)
            enqueueIsolated(x, y + 1)
        }
        if (tail < 16) return null

        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1
        for (index in isolated.indices) {
            if (!isolated[index]) continue
            val x = index % width
            val y = index / width
            minX = minOf(minX, x)
            maxX = maxOf(maxX, x)
            minY = minOf(minY, y)
            maxY = maxOf(maxY, y)
        }
        if (maxX < minX || maxY < minY) return null

        val source = block.sourceRegion()
        val cropLeft = fromBitmapX(left + minX)
        val cropRight = fromBitmapX(left + maxX + 1)
        val cropTop = fromBitmapY(top + minY)
        val cropBottom = fromBitmapY(top + maxY + 1)
        val segmented = TranslationRegion(
            x = cropLeft,
            y = cropTop,
            width = (cropRight - cropLeft).coerceAtLeast(4f),
            height = (cropBottom - cropTop).coerceAtLeast(4f),
        ).clamped(pageWidth.toFloat(), pageHeight.toFloat())
        if (segmented.x > source.x + 1f ||
            segmented.y > source.y + 1f ||
            segmented.x + segmented.width < source.x + source.width - 1f ||
            segmented.y + segmented.height < source.y + source.height - 1f
        ) return null
        if (segmented.width < max(6f, source.width * 0.85f) ||
            segmented.height < max(6f, source.height * 0.85f)
        ) return null
        val originalArea = (region.width * region.height).coerceAtLeast(1f)
        if (segmented.width * segmented.height >= originalArea * 0.98f) return null
        if (cutPeers.any { (peerX, peerY) ->
                val x = fromBitmapX(left + peerX.roundToInt())
                val y = fromBitmapY(top + peerY.roundToInt())
                x in segmented.x..(segmented.x + segmented.width) &&
                    y in segmented.y..(segmented.y + segmented.height)
            }
        ) return null
        return segmented
    }

    private fun hasCurvedOuterCorners(
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
        backgroundColor: Int,
    ): Boolean {
        val w = right - left
        val h = bottom - top
        if (w < 10 || h < 10) return false
        val cornerSigns = arrayOf(
            intArrayOf(1, 1, left, top),
            intArrayOf(-1, 1, right, top),
            intArrayOf(1, -1, left, bottom),
            intArrayOf(-1, -1, right, bottom),
        )
        var curvedCorners = 0
        for (corner in cornerSigns) {
            val sx = corner[0]
            val sy = corner[1]
            val ox = corner[2]
            val oy = corner[3]
            var blocked = false
            for (step in 0..10) {
                val frac = 0.025f + step * 0.015f
                val cx = (ox + sx * (w * frac).roundToInt()).coerceIn(0, bitmap.width - 1)
                val cy = (oy + sy * (h * frac).roundToInt()).coerceIn(0, bitmap.height - 1)
                if (!isTextPixel(cx, cy, backgroundColor) && !colorsMatch(getPixel(cx, cy), backgroundColor)) {
                    blocked = true
                    break
                }
            }
            if (blocked) curvedCorners++
        }
        return curvedCorners >= 2
    }

    /**
     * Rejects gradient, speed-line, or glowing skill/aura bubbles from being treated as flat
     * solid-color speech balloons so opaque rectangular fills never destroy gradient effects.
     */
    private fun isUniformBalloonInterior(
        region: TranslationRegion,
        originalSources: List<TranslationRegion>,
        backgroundColor: Int,
    ): Boolean {
        val left = toBitmapX(region.x)
        val right = toBitmapX(region.x + region.width)
        val top = toBitmapY(region.y)
        val bottom = toBitmapY(region.y + region.height)
        if (right - left < 6 || bottom - top < 6) return true

        val expandedSources = originalSources.map {
            intArrayOf(
                (toBitmapX(it.x) - 2).coerceAtLeast(0),
                (toBitmapY(it.y) - 2).coerceAtLeast(0),
                (toBitmapX(it.x + it.width) + 2).coerceAtMost(bitmap.width - 1),
                (toBitmapY(it.y + it.height) + 2).coerceAtMost(bitmap.height - 1),
            )
        }
        val midX = (left + right) / 2
        val midY = (top + bottom) / 2
        var count = 0
        var sumLum = 0.0
        var sumLum2 = 0.0
        var topSum = 0.0; var topCount = 0
        var bottomSum = 0.0; var bottomCount = 0
        var leftSum = 0.0; var leftCount = 0
        var rightSum = 0.0; var rightCount = 0

        repeat(INTERIOR_GRID_SAMPLES) { gy ->
            val y = lerp(top, bottom, gy / (INTERIOR_GRID_SAMPLES - 1f))
            repeat(INTERIOR_GRID_SAMPLES) { gx ->
                val x = lerp(left, right, gx / (INTERIOR_GRID_SAMPLES - 1f))
                if (expandedSources.any { x in it[0]..it[2] && y in it[1]..it[3] }) return@repeat
                if (isTextPixel(x, y)) return@repeat
                val px = getPixel(x, y)
                if (!colorsMatch(px, backgroundColor)) return@repeat
                val lum = luminance(px).toDouble()
                count++
                sumLum += lum
                sumLum2 += lum * lum
                if (y <= midY) { topSum += lum; topCount++ } else { bottomSum += lum; bottomCount++ }
                if (x <= midX) { leftSum += lum; leftCount++ } else { rightSum += lum; rightCount++ }
            }
        }
        if (count < MIN_INTERIOR_UNIFORM_SAMPLES) return true
        val mean = sumLum / count
        val std = sqrt((sumLum2 / count - mean * mean).coerceAtLeast(0.0))
        if (std > MAX_INTERIOR_LUMINANCE_STD) return false
        if (topCount >= 4 && bottomCount >= 4 && abs(topSum / topCount - bottomSum / bottomCount) > MAX_INTERIOR_GRADIENT_DELTA) {
            return false
        }
        if (leftCount >= 4 && rightCount >= 4 && abs(leftSum / leftCount - rightSum / rightCount) > MAX_INTERIOR_GRADIENT_DELTA) {
            return false
        }
        return true
    }

    private fun constrainToVisibleBoundary(
        layout: TranslationRegion,
        source: TranslationRegion,
        color: Int,
        originalSources: List<TranslationRegion> = listOf(source),
        containSource: Boolean = false,
    ): TranslationRegion {
        val left = ceil(layout.x * scaleX).toInt().coerceIn(0, bitmap.width - 1)
        val top = ceil(layout.y * scaleY).toInt().coerceIn(0, bitmap.height - 1)
        val right = floor((layout.x + layout.width) * scaleX).toInt().coerceIn(left, bitmap.width - 1)
        val bottom = floor((layout.y + layout.height) * scaleY).toInt().coerceIn(top, bitmap.height - 1)
        val width = right - left + 1
        val height = bottom - top + 1
        val originalBounds = originalSources.map {
            intArrayOf(toBitmapX(it.x), toBitmapY(it.y), toBitmapX(it.x + it.width), toBitmapY(it.y + it.height))
        }
        val red = color ushr 16 and 0xff
        val green = color ushr 8 and 0xff
        val blue = color and 0xff
        val referenceLuminance = (red * 0.299f + green * 0.587f + blue * 0.114f).roundToInt()
        val nearWhiteRef = referenceLuminance >= NEAR_WHITE_REFERENCE_LUMINANCE
        val maxDistSq = if (nearWhiteRef) NEAR_WHITE_MAX_COLOR_DISTANCE_SQUARED else MAX_COLOR_DISTANCE_SQUARED
        val maxLumDelta = if (nearWhiteRef) NEAR_WHITE_MAX_LUMINANCE_DELTA else MAX_LUMINANCE_DELTA
        fun isBackground(x: Int, y: Int): Boolean {
            if (originalBounds.any { x in it[0]..it[2] && y in it[1]..it[3] }) return true
            if (!containSource && isTextPixel(x, y, color)) return true
            // The candidate bounds above already clamp every coordinate.
            val pixel = pixels[y * bitmap.width + x]
            val r = pixel ushr 16 and 0xff
            val g = pixel ushr 8 and 0xff
            val b = pixel and 0xff
            val distance = (r - red) * (r - red) + (g - green) * (g - green) + (b - blue) * (b - blue)
            return (pixel ushr 24 and 0xff) >= MIN_ALPHA && distance <= maxDistSq &&
                abs((r * 0.299f + g * 0.587f + b * 0.114f).roundToInt() - referenceLuminance) <= maxLumDelta
        }

        // Keep the existing Y17 layout exactly when its perimeter is already safe.
        // Axis probes alone miss a diagonal/curved border near a neighboring balloon.
        val perimeterIsClear = (left..right).all { isBackground(it, top) && isBackground(it, bottom) } &&
            (top..bottom).all { isBackground(left, it) && isBackground(right, it) }
        if (perimeterIsClear && !containSource) return layout

        val background = BooleanArray(width * height) { index -> isBackground(left + index % width, top + index / width) }
        // Cleanup may cover its source glyphs only. Every non-background pixel
        // outside that source is protected, including isolated art/other text.
        val boundary = BooleanArray(background.size) { containSource && !background[it] }
        val queue = IntArray(background.size)
        var head = 0
        var tail = 0
        fun enqueue(x: Int, y: Int) {
            val index = y * width + x
            if (!background[index] && !boundary[index]) {
                boundary[index] = true
                queue[tail++] = index
            }
        }
        for (x in 0 until width) { enqueue(x, 0); enqueue(x, height - 1) }
        for (y in 0 until height) { enqueue(0, y); enqueue(width - 1, y) }
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            for (ny in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) enqueue(nx, ny)
            }
        }

        // Text layout ignores isolated interior ink; cleanup protects it outside
        // its source. Find the largest clear rectangle containing the source
        // center (layout) or its whole box (cleanup), weighted lightly toward the
        // true interior body centroid so horizontal/vertical balloon tails never pull centering off.
        val anchorX = (toBitmapX(source.x + source.width / 2f) - left).coerceIn(0, width - 1)
        val anchorY = (toBitmapY(source.y + source.height / 2f) - top).coerceIn(0, height - 1)
        var bodyCenterX = anchorX.toFloat()
        var bodyCenterY = anchorY.toFloat()
        if (!containSource) {
            val visited = BooleanArray(background.size)
            var bfsHead = 0
            var bfsTail = 0
            var sumX = 0L
            var sumY = 0L
            fun visit(x: Int, y: Int) {
                val index = y * width + x
                if (!boundary[index] && !visited[index]) {
                    visited[index] = true
                    sumX += x
                    sumY += y
                    queue[bfsTail++] = index
                }
            }
            visit(anchorX, anchorY)
            if (bfsTail == 0) {
                for (bounds in originalBounds) {
                    val bx0 = (bounds[0] - left).coerceIn(0, width - 1)
                    val bx1 = (bounds[2] - left).coerceIn(0, width - 1)
                    val by0 = (bounds[1] - top).coerceIn(0, height - 1)
                    val by1 = (bounds[3] - top).coerceIn(0, height - 1)
                    for (by in by0..by1) {
                        for (bx in bx0..bx1) visit(bx, by)
                    }
                }
            }
            if (bfsTail > 0) {
                while (bfsHead < bfsTail) {
                    val index = queue[bfsHead++]
                    val x = index % width
                    val y = index / width
                    if (x > 0) visit(x - 1, y)
                    if (x + 1 < width) visit(x + 1, y)
                    if (y > 0) visit(x, y - 1)
                    if (y + 1 < height) visit(x, y + 1)
                }
                // Partition connected double/multi-lobe bubbles BEFORE computing body centroid
                // and largest inscribed rect so no rectangle spans across a connected bubble waist.
                val peerClusters = ConnectedBubblePartitioner.clusterPeerSeedBoxes(
                    connected = visited,
                    w = width,
                    h = height,
                    left = left,
                    top = top,
                    ownBounds = originalBounds,
                    allTextBounds = textBounds,
                    symHeightPx = (source.height * scaleY).coerceAtLeast(12f),
                )
                val pinchedPeerClusters = ConnectedBubblePartitioner.filterPinchedPeerClusters(
                    connected = visited,
                    w = width,
                    h = height,
                    left = left,
                    top = top,
                    ownBounds = originalBounds,
                    peerClusters = peerClusters,
                )
                val watershedCut = pinchedPeerClusters.isNotEmpty() && ConnectedBubblePartitioner.partitionByDistanceWatershed(
                    connected = visited,
                    w = width,
                    h = height,
                    ownBounds = originalBounds,
                    peerClusters = pinchedPeerClusters,
                    left = left,
                    top = top,
                )
                if (!watershedCut) {
                    // Valley-locked 1D axis pinch guard inside constrainToVisibleBoundary
                    val vRowSpan = IntArray(height)
                    val vColSpan = IntArray(width)
                    for (ry in 0 until height) {
                        for (rx in 0 until width) {
                            if (visited[ry * width + rx]) {
                                vRowSpan[ry]++
                                vColSpan[rx]++
                            }
                        }
                    }
                    val sX0 = (originalBounds.minOfOrNull { it[0] }?.minus(left) ?: (width / 3)).coerceIn(0, width - 1)
                    val sX1 = (originalBounds.maxOfOrNull { it[2] }?.minus(left) ?: ((width * 2) / 3)).coerceIn(sX0, width - 1)
                    val sY0 = (originalBounds.minOfOrNull { it[1] }?.minus(top) ?: (height / 3)).coerceIn(0, height - 1)
                    val sY1 = (originalBounds.maxOfOrNull { it[3] }?.minus(top) ?: ((height * 2) / 3)).coerceIn(sY0, height - 1)
                    val ownR = (sY0..sY1).maxOfOrNull { vRowSpan[it] } ?: 0
                    val ownC = (sX0..sX1).maxOfOrNull { vColSpan[it] } ?: 0
                    val cutTop = ConnectedBubblePartitioner.scanValleyLockedPinch(vRowSpan, sY0, 2, -1, ownR)
                    val cutBot = ConnectedBubblePartitioner.scanValleyLockedPinch(vRowSpan, sY1, height - 3, 1, ownR)
                    val cutLft = ConnectedBubblePartitioner.scanValleyLockedPinch(vColSpan, sX0, 2, -1, ownC)
                    val cutRgt = ConnectedBubblePartitioner.scanValleyLockedPinch(vColSpan, sX1, width - 3, 1, ownC)
                    if (cutTop != null || cutBot != null || cutLft != null || cutRgt != null) {
                        for (ry in 0 until height) {
                            for (rx in 0 until width) {
                                val clipped = (cutTop != null && ry < cutTop) ||
                                    (cutBot != null && ry > cutBot) ||
                                    (cutLft != null && rx < cutLft) ||
                                    (cutRgt != null && rx > cutRgt)
                                if (clipped) visited[ry * width + rx] = false
                            }
                        }
                    }
                }
                sumX = 0L
                sumY = 0L
                var finalCount = 0
                for (index in boundary.indices) {
                    if (!visited[index]) {
                        boundary[index] = true
                    } else {
                        sumX += index % width
                        sumY += index / width
                        finalCount++
                    }
                }
                if (finalCount > 0) {
                    val rawBodyCx = sumX.toFloat() / finalCount
                    val rawBodyCy = sumY.toFloat() / finalCount
                    // Prevent an adjacent connected lobe or long curved tail from pulling
                    // the target rectangle center far off the source dialogue cluster.
                    val maxPullX = (source.width * scaleX * 0.25f).coerceAtLeast(10f)
                    val maxPullY = (source.height * scaleY * 0.25f).coerceAtLeast(10f)
                    bodyCenterX = rawBodyCx.coerceIn(anchorX - maxPullX, anchorX + maxPullX)
                    bodyCenterY = rawBodyCy.coerceIn(anchorY - maxPullY, anchorY + maxPullY)
                }
            }
        }
        val heights = IntArray(width)
        val stack = IntArray(width)
        var bestScore = -1f
        var best = if (containSource) source.clamped(pageWidth.toFloat(), pageHeight.toFloat()) else layout
        for (y in 0 until height) {
            for (x in 0 until width) heights[x] = if (boundary[y * width + x]) 0 else heights[x] + 1
            var size = 0
            for (x in 0..width) {
                val currentHeight = if (x == width) 0 else heights[x]
                while (size > 0 && heights[stack[size - 1]] > currentHeight) {
                    val rectangleHeight = heights[stack[--size]]
                    val rectangleLeft = if (size == 0) 0 else stack[size - 1] + 1
                    val rectangleTop = y - rectangleHeight + 1
                    val rectW = x - rectangleLeft - 1
                    val rectH = rectangleHeight - 1
                    val area = rectW * rectH
                    val containsRequiredSource = if (containSource) {
                        left + rectangleLeft <= source.x * scaleX && left + x - 1 >= (source.x + source.width) * scaleX &&
                            top + rectangleTop <= source.y * scaleY && top + y >= (source.y + source.height) * scaleY
                    } else {
                        anchorX in rectangleLeft until x && anchorY in rectangleTop..y
                    }
                    val score = if (containSource) {
                        area.toFloat()
                    } else {
                        val rectCx = rectangleLeft + rectW * 0.5f
                        val rectCy = rectangleTop + rectH * 0.5f
                        val distNorm = (
                            abs(rectCx - bodyCenterX) / width.coerceAtLeast(1) +
                                abs(rectCy - bodyCenterY) / height.coerceAtLeast(1)
                            ).coerceIn(0f, 1f)
                        val rPageLeft = fromBitmapX(left + rectangleLeft)
                        val rPageTop = fromBitmapY(top + rectangleTop)
                        val rPageRight = rPageLeft + rectW / scaleX
                        val rPageBot = rPageTop + rectH / scaleY
                        val xCov = (minOf(rPageRight, source.x + source.width) - maxOf(rPageLeft, source.x)) /
                            source.width.coerceAtLeast(1f)
                        val yCov = (minOf(rPageBot, source.y + source.height) - maxOf(rPageTop, source.y)) /
                            source.height.coerceAtLeast(1f)
                        val srcCoverageBoost = if (xCov >= 0.75f && yCov >= 0.75f) 1.15f else 1f
                        area * (1f - 0.26f * distNorm) * srcCoverageBoost
                    }
                    if (area > 0 && score > bestScore && containsRequiredSource) {
                        bestScore = score
                        best = TranslationRegion(
                            fromBitmapX(left + rectangleLeft), fromBitmapY(top + rectangleTop),
                            rectW / scaleX, rectH / scaleY,
                        )
                    }
                }
                if (x < width) stack[size++] = x
            }
        }
        if (!containSource && (best.width < source.width * 0.85f || best.height < source.height * 0.85f)) {
            val cover = TranslationRegion(
                minOf(best.x, source.x),
                minOf(best.y, source.y),
                maxOf(best.x + best.width, source.x + source.width) - minOf(best.x, source.x),
                maxOf(best.y + best.height, source.y + source.height) - minOf(best.y, source.y),
            )
            return cover.clamped(pageWidth.toFloat(), pageHeight.toFloat())
        }
        // Guard against corner collapse: if the chosen rectangle center shifted excessively
        // relative to the source text box center inside an asymmetric/connected lobe, recenter it.
        if (!containSource) {
            val srcCx = source.x + source.width * 0.5f
            val srcCy = source.y + source.height * 0.5f
            val bestCx = best.x + best.width * 0.5f
            val bestCy = best.y + best.height * 0.5f
            val maxShiftX = source.width * 0.45f
            val maxShiftY = source.height * 0.45f
            if (abs(bestCx - srcCx) > maxShiftX || abs(bestCy - srcCy) > maxShiftY) {
                val halfW = maxOf(best.width * 0.5f, source.width * 0.58f)
                val halfH = maxOf(best.height * 0.5f, source.height * 0.58f)
                val clampedCx = bestCx.coerceIn(srcCx - maxShiftX * 0.6f, srcCx + maxShiftX * 0.6f)
                val clampedCy = bestCy.coerceIn(srcCy - maxShiftY * 0.6f, srcCy + maxShiftY * 0.6f)
                return TranslationRegion(
                    clampedCx - halfW,
                    clampedCy - halfH,
                    halfW * 2f,
                    halfH * 2f,
                ).clamped(pageWidth.toFloat(), pageHeight.toFloat())
            }
        }
        return best
    }

    private fun scanAxis(start: Int, limit: Int, step: Int, maximum: Int, matchRatio: (Int) -> Float): ScanResult {
        var coordinate = start.coerceIn(0, maximum); val safeLimit = limit.coerceIn(0, maximum); var lastMatch = coordinate; var consecutiveMisses = 0
        while (if (step < 0) coordinate >= safeLimit else coordinate <= safeLimit) {
            if (matchRatio(coordinate) >= MIN_BACKGROUND_RATIO) { lastMatch = coordinate; consecutiveMisses = 0 } else if (++consecutiveMisses >= REQUIRED_BOUNDARY_LINES) return ScanResult(lastMatch, true)
            coordinate += step
        }
        return ScanResult(lastMatch, false)
    }
    private fun scanAxisForBalloon(start: Int, limit: Int, step: Int, maximum: Int, backgroundColor: Int, matchRatio: (Int) -> Float): ScanResult {
        val isNearWhite = luminance(backgroundColor) >= 235
        if (!isNearWhite) return scanAxis(start, limit, step, maximum, matchRatio)
        var coordinate = start.coerceIn(0, maximum)
        val safeLimit = limit.coerceIn(0, maximum)
        var lastMatch = coordinate
        var consecutiveMisses = 0
        while (if (step < 0) coordinate >= safeLimit else coordinate <= safeLimit) {
            val ratio = matchRatio(coordinate)
            if (ratio >= MIN_BACKGROUND_RATIO) {
                lastMatch = coordinate
                consecutiveMisses = 0
            } else {
                val threshold = if (ratio <= 0.42f) 1 else REQUIRED_BOUNDARY_LINES
                if (++consecutiveMisses >= threshold) return ScanResult(lastMatch, true)
            }
            coordinate += step
        }
        return ScanResult(lastMatch, false)
    }
    private fun verticalMatchRatio(x: Int, top: Int, bottom: Int, color: Int) = lineMatchRatio(top, bottom) { y -> isTextPixel(x, y, color) || colorsMatch(getPixel(x, y), color) }
    private fun horizontalMatchRatio(y: Int, left: Int, right: Int, color: Int) = lineMatchRatio(left, right) { x -> isTextPixel(x, y, color) || colorsMatch(getPixel(x, y), color) }
    private inline fun lineMatchRatio(start: Int, end: Int, matches: (Int) -> Boolean): Float { var matching = 0; repeat(LINE_SAMPLE_COUNT) { if (matches(lerp(start, end, it / (LINE_SAMPLE_COUNT - 1f)))) matching++ }; return matching / LINE_SAMPLE_COUNT.toFloat() }
    private fun safeTextBoundsForColor(color: Int): List<IntArray> =
        safeTextBoundsByColor.getOrPut(color) {
            var candidates = textBounds
            while (true) {
                val safe = candidates.filter { hasBackgroundCollar(it, color, candidates) }
                if (safe.size == candidates.size) break
                candidates = safe
            }
            candidates
        }

    private fun isTextPixel(x: Int, y: Int, color: Int? = null): Boolean {
        val bounds = if (color == null) textBounds else safeTextBoundsForColor(color)
        return bounds.any { x in it[0]..it[2] && y in it[1]..it[3] }
    }

    private fun hasBackgroundCollar(bounds: IntArray, color: Int, candidates: List<IntArray>): Boolean {
        // A rectangular OCR box may include an empty corner outside its balloon.
        // Only mask it when the surrounding pixels confirm an interior island;
        // otherwise its pixels remain visible to the contour detector.
        // Adjacent OCR lines can share that collar. Validate them together, and
        // recheck dependencies after rejecting a box which crosses a contour.
        val darkBg = luminance(color) <= 50
        fun clear(x: Int, y: Int): Boolean {
            if (candidates.any { x in it[0]..it[2] && y in it[1]..it[3] }) return true
            val px = pixels[y * bitmap.width + x]
            return colorsMatch(px, color) || (darkBg && argbAlpha(px) >= MIN_ALPHA && luminance(px) <= 95)
        }
        val maxMargin = if (darkBg) 4 else 2
        for (margin in 1..maxMargin) {
            val left = bounds[0] - margin
            val top = bounds[1] - margin
            val right = bounds[2] + margin
            val bottom = bounds[3] + margin
            if (left < 0 || top < 0 || right >= bitmap.width || bottom >= bitmap.height) {
                if (darkBg && margin > 2) return true
                return false
            }
            val clearAll = (left..right).all { clear(it, top) && clear(it, bottom) } &&
                (top..bottom).all { clear(left, it) && clear(right, it) }
            if (clearAll) {
                if (darkBg) return true
            } else if (!darkBg) {
                return false
            }
        }
        return !darkBg
    }
    private fun argbAlpha(color: Int) = color ushr 24 and 0xff
    private fun argbRed(color: Int) = color ushr 16 and 0xff
    private fun argbGreen(color: Int) = color ushr 8 and 0xff
    private fun argbBlue(color: Int) = color and 0xff
    private fun packRgb(r: Int, g: Int, b: Int) = (0xff shl 24) or ((r and 0xff) shl 16) or ((g and 0xff) shl 8) or (b and 0xff)

    private fun colorsMatch(pixel: Int, reference: Int): Boolean {
        if (argbAlpha(pixel) < MIN_ALPHA) return false
        val r = argbRed(pixel) - argbRed(reference)
        val g = argbGreen(pixel) - argbGreen(reference)
        val b = argbBlue(pixel) - argbBlue(reference)
        val distSq = r * r + g * g + b * b
        if (distSq > MAX_COLOR_DISTANCE_SQUARED) return false
        val refLum = luminance(reference)
        if (refLum >= NEAR_WHITE_REFERENCE_LUMINANCE) {
            return distSq <= NEAR_WHITE_MAX_COLOR_DISTANCE_SQUARED && abs(luminance(pixel) - refLum) <= NEAR_WHITE_MAX_LUMINANCE_DELTA
        }
        return abs(luminance(pixel) - refLum) <= MAX_LUMINANCE_DELTA
    }
    private fun colorBucket(color: Int) = ((argbRed(color)/COLOR_BUCKET_SIZE) shl 8) or ((argbGreen(color)/COLOR_BUCKET_SIZE) shl 4) or (argbBlue(color)/COLOR_BUCKET_SIZE)
    private fun colorDistanceSquared(first:Int, second:Int):Int { val r=argbRed(first)-argbRed(second); val g=argbGreen(first)-argbGreen(second); val b=argbBlue(first)-argbBlue(second); return r*r+g*g+b*b }
    private fun addPixel(target: MutableList<Int>, x: Int, y: Int): Int? {
        if (x !in 0 until bitmap.width || y !in 0 until bitmap.height || isTextPixel(x, y)) return null
        val pixel = pixels[y * bitmap.width + x]
        if (argbAlpha(pixel) < MIN_ALPHA) return null
        target += pixel
        return pixel
    }
    private fun getPixel(x:Int,y:Int)=pixels[y.coerceIn(0,bitmap.height-1) * bitmap.width + x.coerceIn(0,bitmap.width-1)]
    private fun toBitmapX(value:Float)=(value*scaleX).roundToInt().coerceIn(0,bitmap.width-1); private fun toBitmapY(value:Float)=(value*scaleY).roundToInt().coerceIn(0,bitmap.height-1)
    private fun fromBitmapX(value:Int)=value/scaleX.coerceAtLeast(0.0001f); private fun fromBitmapY(value:Int)=value/scaleY.coerceAtLeast(0.0001f)
    private fun luminance(color:Int)=(argbRed(color)*0.299f+argbGreen(color)*0.587f+argbBlue(color)*0.114f).roundToInt()
    private fun List<Int>.median()=sorted()[size/2]; private fun lerp(start:Int,end:Int,fraction:Float)=(start+(end-start)*fraction).roundToInt()
    private data class ScanResult(val lastMatch:Int,val foundBoundary:Boolean); private data class BackgroundSample(val color:Int,val confidence:Float)
    internal companion object {
        private val systemWindowTextRegex = Regex(
            pattern = """(?iu)(?:\[\s*(?:system|sistema|quest|miss[aã]o|skill|habilidade|status|notification|notifica[cç][aã]o|alert|alerta|warning|aviso|reward|recompensa|title|t[ií]tulo|class|classe|inventory|invent[aá]rio|dungeon|guild|party|stats|atributo)\b|\b(?:lv\.?|lvl\.?|level|hp|mp|sp|xp|exp|str|agi|vit|int|dex|luk|def|atk|rank)\s*[:.]?\s*(?:[+-]?\d|ex|sss|ss|[sabcdef]\b)|level\s+up)""",
        )

        internal fun isSystemWindowPanel(
            text: String,
            overlayColor: Int?,
            isCaptionBox: Boolean,
            hasUniformRectContour: Boolean,
            isConfirmedBalloon: Boolean,
        ): Boolean {
            val hasSystemText = systemWindowTextRegex.containsMatchIn(text)
            val hasBracketHeader = text.trimStart().startsWith('[') && text.contains(']')
            if (hasSystemText && (isCaptionBox || hasUniformRectContour || hasBracketHeader || !isConfirmedBalloon)) {
                return true
            }
            if (hasBracketHeader && (isCaptionBox || hasUniformRectContour) && text.length in 6..160) {
                return true
            }
            if (overlayColor != null && (isCaptionBox || hasUniformRectContour)) {
                val r = (overlayColor ushr 16) and 0xFF
                val g = (overlayColor ushr 8) and 0xFF
                val b = overlayColor and 0xFF
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                // Recognize cool HUD blue/cyan, dark-purple RPG panels, dark-gold frames, and neon-green system boxes
                val isCoolHudBlue = b >= 90 && b >= r + 24 && (g >= r + 6 || b >= 140) && lum in 22..205
                val isHudPurple = b >= 85 && r >= 65 && g < minOf(r, b) - 18 && lum in 24..165
                val isHudNeonGreen = g >= 115 && g >= r + 28 && g >= b + 28 && lum in 32..190
                if (isCoolHudBlue || isHudPurple || isHudNeonGreen) return true
            }
            return false
        }

        private val PURE_REPEATED_SFX_REGEX = Regex("""(?i)^[\p{L}]*([\p{L}])\1{2,}[\p{L}!?~～ー….]*$""")
        private val KANA_OR_HANGUL_SFX_REGEX = Regex("""^[\u3040-\u30FF\uAC00-\uD7AFーっッ!?~～…\s]{1,10}$""")
        private val EXPLICIT_LATIN_SFX = setOf(
            "bam", "bang", "boom", "bzz", "bzzz", "clank", "clang", "clap", "crack", "crash",
            "creak", "crunch", "ding", "drip", "fwoosh", "gasp", "glug", "grr", "grrr", "gulp",
            "hiss", "huff", "ka-boom", "kaboom", "klang", "knock", "pant", "poof", "pop",
            "pow", "roar", "rumble", "rustle", "shing", "shhh", "sigh", "slam", "slash",
            "slurp", "smack", "smash", "snap", "sniff", "snort", "splash", "splat", "squeak",
            "stab", "stomp", "swish", "swoosh", "tap", "tat", "thud", "thump", "tick", "tock",
            "twang", "wham", "whirr", "whoosh", "zap", "zip", "zoom",
        )

        private val EXPRESSIVE_DIALOGUE_EXCLAMATION_REGEX =
            Regex("""(?i)^(?:wo+w+|whoa+|no+|ye+s+|wa+i+t+|sto+p+|he+y+|o+h+|a+h+|u+g+h+)$""")

        fun isTrueLexicalSfx(rawText: String): Boolean {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.any { it in "?\"'" } || trimmed.endsWith('.')) return false
            val words = trimmed.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
            if (words.isEmpty() || words.size > 2) return false
            if (KANA_OR_HANGUL_SFX_REGEX.matches(trimmed)) return true
            if (words.size == 1 && trimmed.contains('!') && EXPRESSIVE_DIALOGUE_EXCLAMATION_REGEX.matches(words[0])) {
                return false
            }
            if (words.size == 1 && PURE_REPEATED_SFX_REGEX.matches(words[0])) return true
            return words.all { it in EXPLICIT_LATIN_SFX }
        }
        const val LINE_SAMPLE_COUNT=13; const val MIN_COLOR_SAMPLES=8; const val MIN_DOMINANT_SAMPLES=4; const val MIN_ALPHA=180; const val REQUIRED_BOUNDARY_LINES=2; const val MIN_REQUIRED_BOUNDARIES=3
        const val MIN_BACKGROUND_RATIO=0.62f; const val MIN_DETECTION_CONFIDENCE=0.42f; const val MIN_OVERLAY_CONFIDENCE=0.42f
        const val BALLOON_HORIZONTAL_INSET_RATIO=0.08f; const val BALLOON_VERTICAL_INSET_RATIO=0.08f
        const val ROUNDED_SAFE_LAYOUT_INSET_RATIO=0.1465f; const val ROUNDED_SAFE_LAYOUT_MIN_ASPECT=0.75f; const val ROUNDED_SAFE_LAYOUT_MAX_ASPECT=1.8f
        const val BALLOON_VERTICAL_REACH_IN_GLYPHS=18f; const val MIN_SOURCE_DIMENSION_RATIO=0.55f; const val MAX_COLOR_DISTANCE_SQUARED=6400; const val MAX_CLUSTER_DISTANCE_SQUARED=4900; const val MAX_LUMINANCE_DELTA=58; const val COLOR_BUCKET_SIZE=32
        const val NEAR_WHITE_REFERENCE_LUMINANCE=245; const val NEAR_WHITE_MAX_COLOR_DISTANCE_SQUARED=2800; const val NEAR_WHITE_MAX_LUMINANCE_DELTA=32
        const val INTERIOR_GRID_SAMPLES=12; const val MIN_INTERIOR_UNIFORM_SAMPLES=12; const val MAX_INTERIOR_LUMINANCE_STD=6.5; const val MAX_INTERIOR_GRADIENT_DELTA=11.0
        const val DARK_OUTER_LUMINANCE_THRESHOLD=100; const val BRIGHT_PANEL_CHECK_THRESHOLD=236; const val BRIGHT_INTERIOR_MIN_LUMINANCE=150; const val MIN_INTERIOR_BRIGHT_RATIO=0.56f; const val STRONG_INTERIOR_BRIGHT_RATIO=0.65f; const val DARK_NEARBY_CONFIRM_RATIO=0.78f
        const val CONTOUR_SLICE_COUNT=24; const val CONTOUR_INSET_MARGIN=0.012f
        const val MAX_BALLOON_PINCH_PIXELS = 350_000L
        const val MAX_BALLOON_PINCH_DIMENSION = 1_800
        const val MAX_BALLOON_PINCH_PEERS = 6
        const val MAX_BUBBLE_MASK_SCAN_PIXELS = 3_000_000L
        const val MIN_BUBBLE_MASK_PIXELS = 12L
        const val MIN_CLEANUP_COLOR_DISTANCE_SQUARED = 3_600
        const val MIN_CLEANUP_LUMINANCE_DELTA = 38
    }
}

internal object SpeechBubbleSizePolicy {
    fun accepts(
        sourceWidth: Float,
        sourceHeight: Float,
        detectedWidth: Float,
        detectedHeight: Float,
        externallyConfirmed: Boolean = false,
    ): Boolean {
        val sourceArea = (sourceWidth * sourceHeight).coerceAtLeast(1f)
        val detectedArea = detectedWidth * detectedHeight
        val maxStandard = if (externallyConfirmed) STANDARD_MAX_AREA_RATIO * 2.2f else STANDARD_MAX_AREA_RATIO
        if (detectedArea <= sourceArea * maxStandard) return true
        val aspectRatio = detectedWidth / detectedHeight.coerceAtLeast(1f)
        val minAspect = if (externallyConfirmed) 0.30f else ROUND_BALLOON_MIN_ASPECT_RATIO
        val maxAspect = if (externallyConfirmed) 3.0f else ROUND_BALLOON_MAX_ASPECT_RATIO
        val resemblesRoundBalloon = aspectRatio in minAspect..maxAspect
        val maxRound = if (externallyConfirmed) LARGE_ROUND_BALLOON_MAX_AREA_RATIO * 1.5f else LARGE_ROUND_BALLOON_MAX_AREA_RATIO
        return resemblesRoundBalloon && detectedArea <= sourceArea * maxRound
    }
    private const val STANDARD_MAX_AREA_RATIO=14f; private const val LARGE_ROUND_BALLOON_MAX_AREA_RATIO=180f; private const val ROUND_BALLOON_MIN_ASPECT_RATIO=0.45f; private const val ROUND_BALLOON_MAX_ASPECT_RATIO=2.2f
}
