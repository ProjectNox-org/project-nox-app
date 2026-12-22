package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Splits multi-fragment [OcrTextBlock]s spanning connected/figure-8 double balloons BEFORE
 * whole-balloon contour & pinch analysis runs, using actual bitmap background/outline geometry
 * across consecutive fragment gaps.
 */
internal object BalloonPinchFragmentSplitter {

    fun splitBlocks(
        blocks: List<OcrTextBlock>,
        bitmap: Bitmap?,
        pageWidth: Int,
        pageHeight: Int,
    ): List<OcrTextBlock> {
        if (blocks.isEmpty() || bitmap == null || bitmap.isRecycled ||
            bitmap.width <= 0 || bitmap.height <= 0 || pageWidth <= 0 || pageHeight <= 0
        ) {
            return blocks
        }
        val scaleX = bitmap.width / pageWidth.toFloat()
        val scaleY = bitmap.height / pageHeight.toFloat()
        val out = ArrayList<OcrTextBlock>(blocks.size + 4)
        for (block in blocks) {
            if (block.fragments.size < 2) {
                out += block
            } else {
                val sorted = block.fragments
                    .filter { it.text.isNotBlank() && it.width > 0f && it.height > 0f }
                    .sortedWith(compareBy<OcrTextFragment> { it.y + it.height * 0.5f }.thenBy { it.x })
                if (sorted.size < 2) {
                    out += block
                } else {
                    splitRecursive(block, sorted, bitmap, scaleX, scaleY, out)
                }
            }
        }
        return out
    }

    private fun splitRecursive(
        template: OcrTextBlock,
        fragments: List<OcrTextFragment>,
        bitmap: Bitmap,
        scaleX: Float,
        scaleY: Float,
        out: MutableList<OcrTextBlock>,
    ) {
        if (fragments.size < 2) {
            out += buildBlockFromFragments(template, fragments)
            return
        }
        // Split heterogeneous giant SFX vs speech-bubble fragments before vertical pinch analysis
        // (e.g. Solo Leveling 073.jpg "PSSHAH" 249px dark SFX glued to 23px white "BUT THIS PLACE...").
        val n = fragments.size
        val bgs = Array(n) { i ->
            val f = fragments[i]
            sampleInteriorBg(bitmap, f.x, f.y, f.x + f.width, f.y + f.height, scaleX, scaleY)
        }
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        fun union(a: Int, b: Int) {
            val ra = find(a); val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        for (i in 0 until n) {
            val fi = fragments[i]
            val hi = fi.height.coerceAtLeast(1f)
            val shi = fi.symbolHeight.coerceAtLeast(1f)
            val bgi = bgs[i]
            for (j in i + 1 until n) {
                val fj = fragments[j]
                val hj = fj.height.coerceAtLeast(1f)
                val shj = fj.symbolHeight.coerceAtLeast(1f)
                val hRatio = max(hi, hj) / min(hi, hj)
                val shRatio = max(shi, shj) / min(shi, shj)
                if (hRatio >= 2.6f || shRatio >= 2.6f) continue
                val bgj = bgs[j]
                if (bgi != null && bgj != null && colorDistSq(bgi, bgj) > 6400 && abs(luma(bgi) - luma(bgj)) >= 65) {
                    continue
                }
                union(i, j)
            }
        }
        val components = LinkedHashMap<Int, MutableList<OcrTextFragment>>()
        for (i in 0 until n) {
            components.getOrPut(find(i)) { mutableListOf() }.add(fragments[i])
        }
        if (components.size >= 2) {
            for (comp in components.values) {
                val sortedComp = comp.sortedWith(compareBy<OcrTextFragment> { it.y + it.height * 0.5f }.thenBy { it.x })
                splitRecursive(template, sortedComp, bitmap, scaleX, scaleY, out)
            }
            return
        }
        val splitIndex = findBestSplitBoundary(fragments, bitmap, scaleX, scaleY)
        if (splitIndex == null || splitIndex !in 0 until fragments.lastIndex) {
            out += buildBlockFromFragments(template, fragments)
            return
        }
        splitRecursive(template, fragments.subList(0, splitIndex + 1), bitmap, scaleX, scaleY, out)
        splitRecursive(template, fragments.subList(splitIndex + 1, fragments.size), bitmap, scaleX, scaleY, out)
    }

    private fun findBestSplitBoundary(
        fragments: List<OcrTextFragment>,
        bitmap: Bitmap,
        scaleX: Float,
        scaleY: Float,
    ): Int? {
        val bw = bitmap.width
        val bh = bitmap.height
        for (k in 0 until fragments.lastIndex) {
            val upper = fragments.subList(0, k + 1)
            val lower = fragments.subList(k + 1, fragments.size)

            val uLeft = upper.minOf { it.x }
            val uTop = upper.minOf { it.y }
            val uRight = upper.maxOf { it.x + it.width }
            val uBottom = upper.maxOf { it.y + it.height }
            val uWidth = (uRight - uLeft).coerceAtLeast(1f)
            val uCenterX = (uLeft + uRight) * 0.5f

            val lLeft = lower.minOf { it.x }
            val lTop = lower.minOf { it.y }
            val lRight = lower.maxOf { it.x + it.width }
            val lBottom = lower.maxOf { it.y + it.height }
            val lWidth = (lRight - lLeft).coerceAtLeast(1f)
            val lCenterX = (lLeft + lRight) * 0.5f

            val gapY = lTop - uBottom
            val centerShift = abs(uCenterX - lCenterX)
            val minW = min(uWidth, lWidth)
            val symH = maxOf(upper.last().symbolHeight, lower.first().symbolHeight, 12f)
            val bgColor = sampleInteriorBg(bitmap, uLeft, uTop, uRight, uBottom, scaleX, scaleY)
                ?: sampleInteriorBg(bitmap, lLeft, lTop, lRight, lBottom, scaleX, scaleY)

            // Criterion (a): offset diagonal lobes with opposite dark/exterior corners in the union bbox
            if (centerShift > minW * 0.28f && bgColor != null) {
                val unionLeft = min(uLeft, lLeft)
                val unionTop = min(uTop, lTop)
                val unionRight = max(uRight, lRight)
                val unionBottom = max(uBottom, lBottom)
                val oppositeCornerIsExterior = if (uCenterX < lCenterX) {
                    // Upper-left -> lower-right: check top-right and bottom-left corners
                    isExteriorPixel(bitmap, unionRight, unionTop, bgColor, scaleX, scaleY) ||
                        isExteriorPixel(bitmap, unionLeft, unionBottom, bgColor, scaleX, scaleY)
                } else {
                    // Upper-right -> lower-left: check top-left and bottom-right corners
                    isExteriorPixel(bitmap, unionLeft, unionTop, bgColor, scaleX, scaleY) ||
                        isExteriorPixel(bitmap, unionRight, unionBottom, bgColor, scaleX, scaleY)
                }
                val lastEndsClause = upper.last().text.trimEnd().let {
                    it.endsWith(',') || it.endsWith('.') || it.endsWith('!') || it.endsWith('?') || it.endsWith('…')
                }
                if (oppositeCornerIsExterior && (gapY >= -4f || lastEndsClause || centerShift > minW * 0.42f)) {
                    return k
                }
            }

            if (gapY <= 2f || bgColor == null) continue

            // Scan rows between uBottom and lTop on the actual bitmap for dark barriers or interior pinch waists.
            val yStart = (uBottom * scaleY).roundToInt().coerceIn(0, bh - 1)
            val yEnd = (lTop * scaleY).roundToInt().coerceIn(yStart, bh - 1)
            val unionBx0 = ((min(uLeft, lLeft) - 60f) * scaleX).roundToInt().coerceIn(0, bw - 1)
            val unionBx1 = ((max(uRight, lRight) + 60f) * scaleX).roundToInt().coerceIn(unionBx0, bw - 1)
            val overlapBx0 = (max(uLeft, lLeft) * scaleX).roundToInt().coerceIn(0, bw - 1)
            val overlapBx1 = (min(uRight, lRight) * scaleX).roundToInt().coerceIn(0, bw - 1)

            // Criterion (c): dark outline divider spanning >= 35% of the horizontal overlap, or >= 2 curved intrusion rows
            // between staggered white/dark connected lobes after a completed sentence.
            val lastClosedSentence = upper.last().text.trimEnd()
                .dropLastWhile { it in "\"'”’)]}" }
                .lastOrNull()?.let { it in charArrayOf('.', '!', '?', '…') } == true
            var intruderRows = 0
            if (overlapBx1 > overlapBx0 + 4) {
                val bgLuma = luma(bgColor)
                val overlapW = (overlapBx1 - overlapBx0 + 1).toFloat()
                for (by in yStart..yEnd) {
                    var barrierPx = 0
                    for (bx in overlapBx0..overlapBx1) {
                        val px = bitmap.getPixel(bx, by)
                        if (abs(luma(px) - bgLuma) >= 55 && colorDistSq(px, bgColor) > 3200) {
                            barrierPx++
                        }
                    }
                    if (barrierPx / overlapW >= 0.35f) {
                        return k
                    }
                    if (barrierPx >= max(6, (overlapW * 0.08f).roundToInt())) {
                        intruderRows++
                    }
                }
            }

            // Criterion (d): separated stacked/staggered white-gutter speech chambers after sentence end
            if (gapY >= symH * 2.1f && lastClosedSentence &&
                (gapY >= symH * 3.0f || centerShift > minW * 0.14f || intruderRows >= 2)
            ) {
                return k
            }

            // Criterion (b): balloon-interior row pinch waist < 78% of smaller lobe width
            // Require a meaningful vertical gap (or horizontal lobe shift) so tight same-paragraph
            // lines never split mid-sentence due to 1-2px row-span jitter.
            if (gapY < symH * 0.65f && centerShift <= minW * 0.25f) continue
            val uMidY = (((uTop + uBottom) * 0.5f) * scaleY).roundToInt().coerceIn(0, bh - 1)
            val lMidY = (((lTop + lBottom) * 0.5f) * scaleY).roundToInt().coerceIn(0, bh - 1)
            val uSpan = measureInteriorSpanAtRow(bitmap, uMidY, (uLeft * scaleX).roundToInt().coerceIn(0, bw - 1), (uRight * scaleX).roundToInt().coerceIn(0, bw - 1), unionBx0, unionBx1, bgColor)
            val lSpan = measureInteriorSpanAtRow(bitmap, lMidY, (lLeft * scaleX).roundToInt().coerceIn(0, bw - 1), (lRight * scaleX).roundToInt().coerceIn(0, bw - 1), unionBx0, unionBx1, bgColor)
            val minLobeSpan = min(uSpan, lSpan)
            if (minLobeSpan >= 24) {
                val ySpan = (yEnd - yStart).coerceAtLeast(1).toFloat()
                var minPinchSpan = Int.MAX_VALUE
                for (by in yStart..yEnd) {
                    val t = (by - yStart) / ySpan
                    val interpCx = uCenterX + (lCenterX - uCenterX) * t
                    val midX = (interpCx * scaleX).roundToInt().coerceIn(unionBx0, unionBx1)
                    val rowSpan = measureInteriorSpanAtRow(bitmap, by, midX - 8, midX + 8, unionBx0, unionBx1, bgColor)
                    if (rowSpan < minPinchSpan) minPinchSpan = rowSpan
                }
                if (minPinchSpan < minLobeSpan * 0.78f) {
                    return k
                }
            }
        }
        return null
    }

    private fun buildBlockFromFragments(
        template: OcrTextBlock,
        fragments: List<OcrTextFragment>,
    ): OcrTextBlock {
        if (fragments.size == template.fragments.size) return template
        val minX = fragments.minOf { it.x }
        val minY = fragments.minOf { it.y }
        val maxX = fragments.maxOf { it.x + it.width }
        val maxY = fragments.maxOf { it.y + it.height }
        val symW = fragments.map { it.symbolWidth }.filter { it > 0f }.sorted()
            .let { if (it.isNotEmpty()) it[it.size / 2] else template.symbolWidth }
        val symH = fragments.map { it.symbolHeight }.filter { it > 0f }.sorted()
            .let { if (it.isNotEmpty()) it[it.size / 2] else template.symbolHeight }
        return OcrTextBlock(
            text = fragments.joinToString("\n") { it.text.trim() },
            x = minX,
            y = minY,
            width = (maxX - minX).coerceAtLeast(1f),
            height = (maxY - minY).coerceAtLeast(1f),
            symbolWidth = symW,
            symbolHeight = symH,
            angle = fragments.firstOrNull()?.angle ?: template.angle,
            confidence = template.confidence,
            fragments = fragments.toList(),
        )
    }

    private fun sampleInteriorBg(
        bitmap: Bitmap,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        scaleX: Float,
        scaleY: Float,
    ): Int? {
        val bx0 = (left * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
        val by0 = (top * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
        val bx1 = (right * scaleX).roundToInt().coerceIn(bx0, bitmap.width - 1)
        val by1 = (bottom * scaleY).roundToInt().coerceIn(by0, bitmap.height - 1)
        val samples = intArrayOf(
            bitmap.getPixel((bx0 - 5).coerceAtLeast(0), (by0 + by1) / 2),
            bitmap.getPixel((bx1 + 5).coerceAtMost(bitmap.width - 1), (by0 + by1) / 2),
            bitmap.getPixel((bx0 + bx1) / 2, (by0 - 5).coerceAtLeast(0)),
            bitmap.getPixel((bx0 + bx1) / 2, (by1 + 5).coerceAtMost(bitmap.height - 1)),
        )
        // Only treat solid light/dark balloon fills as valid balloon interiors
        val best = samples.maxByOrNull { px ->
            val lum = luma(px)
            if (lum >= 220 || lum <= 40) 2 else 0
        } ?: return null
        val lum = luma(best)
        return best.takeIf { lum >= 200 || lum <= 55 }
    }

    private fun isExteriorPixel(
        bitmap: Bitmap,
        pageX: Float,
        pageY: Float,
        bgColor: Int,
        scaleX: Float,
        scaleY: Float,
    ): Boolean {
        val bx = (pageX * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
        val by = (pageY * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
        val px = bitmap.getPixel(bx, by)
        return colorDistSq(px, bgColor) > 3600
    }

    private fun measureInteriorSpanAtRow(
        bitmap: Bitmap,
        by: Int,
        seedX0: Int,
        seedX1: Int,
        boundX0: Int,
        boundX1: Int,
        bgColor: Int,
    ): Int {
        var l = ((seedX0 + seedX1) / 2).coerceIn(boundX0, boundX1)
        var r = l
        while (l > boundX0) {
            val px = bitmap.getPixel(l - 1, by)
            val inSeed = (l - 1) in seedX0..seedX1
            if (!inSeed && colorDistSq(px, bgColor) > 3200) break
            l--
        }
        while (r < boundX1) {
            val px = bitmap.getPixel(r + 1, by)
            val inSeed = (r + 1) in seedX0..seedX1
            if (!inSeed && colorDistSq(px, bgColor) > 3200) break
            r++
        }
        return (r - l + 1).coerceAtLeast(0)
    }

    private fun luma(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    private fun colorDistSq(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return dr * dr + dg * dg + db * db
    }
}
