package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.Color
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.sourceRegion
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pixel-level barrier detector between two candidate OCR/balloon blocks.
 * Detects:
 * 1. Continuous dark panel divider strokes spanning the gap axis.
 * 2. Panel gutters (uniform strip flanked by frame borders or stark luminance shift).
 * 3. Distinct speech-balloon outline walls between two separate balloon interiors.
 *
 * Works across traditional framed manga/manhua panels AND borderless webtoons without
 * mutating or retaining the bitmap.
 */
class PanelBarrierDetector(
    private val bitmap: Bitmap,
    private val pageWidth: Int,
    private val pageHeight: Int,
    private val allTextRegions: List<TranslationRegion> = emptyList(),
    sharedPixels: IntArray? = null,
) {
    private val scaleX = bitmap.width / pageWidth.coerceAtLeast(1).toFloat()
    private val scaleY = bitmap.height / pageHeight.coerceAtLeast(1).toFloat()
    private val pixels = sharedPixels?.takeIf { it.size == bitmap.width * bitmap.height }
        ?: IntArray(bitmap.width * bitmap.height).apply {
            bitmap.getPixels(this, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

    private fun pixelAt(x: Int, y: Int): Int =
        pixels[y.coerceIn(0, bitmap.height - 1) * bitmap.width + x.coerceIn(0, bitmap.width - 1)]

    fun hasBarrierBetween(a: TranslationBlock, b: TranslationBlock): Boolean {
        if (a.balloonCompartmentId != null && b.balloonCompartmentId != null && a.balloonCompartmentId != b.balloonCompartmentId) {
            return true
        }
        if (bitmap.width < 8 || bitmap.height < 8) return false
        val regA = a.sourceRegion()
        val regB = b.sourceRegion()
        val glyH = maxOf(a.symHeight, b.symHeight).coerceAtLeast(8f)

        val overlapX0 = maxOf(regA.x, regB.x)
        val overlapX1 = minOf(regA.x + regA.width, regB.x + regB.width)
        val overlapY0 = maxOf(regA.y, regB.y)
        val overlapY1 = minOf(regA.y + regA.height, regB.y + regB.height)

        val verticalGap = maxOf(regA.y - (regB.y + regB.height), regB.y - (regA.y + regA.height), 0f)
        val horizontalGap = maxOf(regA.x - (regB.x + regB.width), regB.x - (regA.x + regA.width), 0f)

        // Stacked blocks sharing horizontal span: scan strictly inside the open gap when gap >= 4px.
        if (verticalGap >= maxOf(4f, glyH * 0.18f) && overlapX1 - overlapX0 > 0f) {
            val topBlock = if (regA.y <= regB.y) regA else regB
            val bottomBlock = if (regA.y <= regB.y) regB else regA
            val gapStartY = topBlock.y + topBlock.height
            val gapEndY = bottomBlock.y
            val xStart = maxOf(overlapX0 - glyH * 0.2f, minOf(regA.x, regB.x))
            val xEnd = minOf(overlapX1 + glyH * 0.2f, maxOf(regA.x + regA.width, regB.x + regB.width))
            if (hasHorizontalPanelOrOutlineBarrier(xStart, xEnd, gapStartY, gapEndY, a, b)) {
                return true
            }
        }

        // Side-by-side blocks sharing vertical span: scan strictly inside the open gap when gap >= 4px.
        if (horizontalGap >= maxOf(4f, glyH * 0.18f) && overlapY1 - overlapY0 > 0f) {
            val leftBlock = if (regA.x <= regB.x) regA else regB
            val rightBlock = if (regA.x <= regB.x) regB else regA
            val gapStartX = leftBlock.x + leftBlock.width
            val gapEndX = rightBlock.x
            val yStart = maxOf(overlapY0 - glyH * 0.2f, minOf(regA.y, regB.y))
            val yEnd = minOf(overlapY1 + glyH * 0.2f, maxOf(regA.y + regA.height, regB.y + regB.height))
            if (hasVerticalPanelOrOutlineBarrier(gapStartX, gapEndX, yStart, yEnd, a, b)) {
                return true
            }
        }

        // Diagonal separation without axis overlap: trace rays between nearest edges + centers.
        if (verticalGap >= 1f && horizontalGap >= 1f) {
            if (hasRayBarrierBetweenCenters(regA, regB, a, b)) return true
        }

        // Stacked lines tightly aligned in one column belong to the same paragraph/gradient box,
        // never treat gradient shading shifts between them as a connected balloon pinch.
        val hOverlapPx = (minOf(regA.x + regA.width, regB.x + regB.width) - maxOf(regA.x, regB.x)).coerceAtLeast(0f)
        val minWPage = minOf(regA.width, regB.width).coerceAtLeast(1f)
        val vGapPage = maxOf(regA.y - (regB.y + regB.height), regB.y - (regA.y + regA.height), 0f)
        val centerDiffXPage = kotlin.math.abs((regA.x + regA.width * 0.5f) - (regB.x + regB.width * 0.5f))
        if (hOverlapPx >= minWPage * 0.55f && vGapPage <= glyH * 0.85f && centerDiffXPage <= minWPage * 0.25f) {
            return false
        }

        // Connected figure-8 / multi-compartment balloon waist check: two lobes joined by a clear
        // neck (vertical, horizontal, or diagonal) belong to separate dialogue compartments.
        if (hasConnectedBalloonPinch(regA, regB, a, b, glyH)) return true

        return false
    }

    private fun hasConnectedBalloonPinch(
        regA: TranslationRegion,
        regB: TranslationRegion,
        a: TranslationBlock,
        b: TranslationBlock,
        glyH: Float,
    ): Boolean {
        val bgA = a.backgroundColor ?: return false
        val bgB = b.backgroundColor ?: return false
        if (!nearColor(bgA, bgB) && !(isLightColor(bgA) && isLightColor(bgB))) return false

        val cxA = (regA.x + regA.width * 0.5f) * scaleX
        val cyA = (regA.y + regA.height * 0.5f) * scaleY
        val cxB = (regB.x + regB.width * 0.5f) * scaleX
        val cyB = (regB.y + regB.height * 0.5f) * scaleY
        val dx = cxB - cxA
        val dy = cyB - cyA
        val dist = kotlin.math.hypot(dx, dy)
        if (dist < 16f) return false
        val vGapEarly = maxOf(regA.y - (regB.y + regB.height), regB.y - (regA.y + regA.height), 0f)
        val hGapEarly = maxOf(regA.x - (regB.x + regB.width), regB.x - (regA.x + regA.width), 0f)
        if (vGapEarly > maxOf(glyH * 6.5f, minOf(regA.height, regB.height) * 2.2f)) return false
        if (hGapEarly > maxOf(glyH * 6.5f, minOf(regA.width, regB.width) * 1.8f)) return false
        val ux = dx / dist
        val uy = dy / dist
        val nx = -uy
        val ny = ux

        val maxSearch = minOf(
            maxOf(bitmap.width, bitmap.height) / 2,
            (maxOf(regA.width, regB.width, regA.height, regB.height) * maxOf(scaleX, scaleY) * 1.5f)
                .roundToInt()
                .coerceAtLeast(180),
        )
        val padPage = maxSearch / minOf(scaleX, scaleY).coerceAtLeast(0.01f)
        val corrL = minOf(regA.x, regB.x) - padPage
        val corrT = minOf(regA.y, regB.y) - padPage
        val corrR = maxOf(regA.x + regA.width, regB.x + regB.width) + padPage
        val corrB = maxOf(regA.y + regA.height, regB.y + regB.height) + padPage
        val nearbyTextRegions = allTextRegions.filter { r ->
            r.x + r.width >= corrL && r.x <= corrR && r.y + r.height >= corrT && r.y <= corrB
        }
        val kStep = if (maxSearch > 200) 2 else 1
        val steps = 24
        fun isClearInterior(px: Int, py: Int, midColor: Int): Boolean {
            if (px !in 0 until bitmap.width || py !in 0 until bitmap.height) return false
            val pageX = px / scaleX
            val pageY = py / scaleY
            if (containsPoint(regA, pageX, pageY) || containsPoint(regB, pageX, pageY) ||
                nearbyTextRegions.any { containsPoint(it, pageX, pageY) }
            ) {
                return true
            }
            val c = pixelAt(px, py)
            if (nearColor(c, bgA) || nearColor(c, bgB)) return true
            // Dark glyph ink inside neighboring text can sit inside the clear lobe; stop only on border/exterior
            return luminance(c) >= BUBBLE_OUTLINE_LUMA && nearColor(c, midColor)
        }

        val midBg = Color.rgb(
            (Color.red(bgA) + Color.red(bgB)) / 2,
            (Color.green(bgA) + Color.green(bgB)) / 2,
            (Color.blue(bgA) + Color.blue(bgB)) / 2,
        )
        val chords = LinkedHashMap<Int, Int>(45)
        fun chordAtStep(i: Int): Int? {
            val t = i.toFloat() / steps
            val mx = cxA + dx * t
            val my = cyA + dy * t
            val cx = mx.roundToInt()
            val cy = my.roundToInt()
            if (!isClearInterior(cx, cy, midBg)) return null
            var pos = 0
            for (k in kStep..maxSearch step kStep) {
                val sx = (mx + nx * k).roundToInt()
                val sy = (my + ny * k).roundToInt()
                if (!isClearInterior(sx, sy, midBg)) break
                pos += kStep
            }
            var neg = 0
            for (k in kStep..maxSearch step kStep) {
                val sx = (mx - nx * k).roundToInt()
                val sy = (my - ny * k).roundToInt()
                if (!isClearInterior(sx, sy, midBg)) break
                neg += kStep
            }
            return pos + neg + 1
        }
        for (i in 0..steps) {
            chords[i] = chordAtStep(i) ?: 0
        }
        for (i in -1 downTo -10) {
            val ch = chordAtStep(i) ?: break
            chords[i] = ch
        }
        for (i in (steps + 1)..(steps + 10)) {
            val ch = chordAtStep(i) ?: break
            chords[i] = ch
        }
        val lobeA = chords.entries.filter { it.key <= 5 }.maxOfOrNull { it.value } ?: 0
        val lobeB = chords.entries.filter { it.key >= 19 }.maxOfOrNull { it.value } ?: 0
        val waistMin = (2..22).minOf { chords[it] ?: 0 }
        val minLobe = minOf(lobeA, lobeB)
        if (minLobe >= 14 && waistMin <= minLobe * 0.75f && lobeA >= waistMin * 1.25f && lobeB >= waistMin * 1.25f) {
            return true
        }

        // Diagonal figure-8 exterior-corner + horizontal row-span waist guard
        val (upperBlock, lowerBlock) = if (regA.y + regA.height * 0.5f <= regB.y + regB.height * 0.5f) a to b else b to a
        val upperReg = if (upperBlock === a) regA else regB
        val lowerReg = if (lowerBlock === a) regA else regB
        val vGap = lowerReg.y - (upperReg.y + upperReg.height)
        val upperCx = upperReg.x + upperReg.width * 0.5f
        val lowerCx = lowerReg.x + lowerReg.width * 0.5f
        val centerShift = kotlin.math.abs(upperCx - lowerCx)
        val minW = minOf(upperReg.width, lowerReg.width).coerceAtLeast(1f)
        val upperEndsSentence = upperBlock.text.trimEnd()
            .dropLastWhile { it in "\"'”’)]}" }
            .lastOrNull()?.let { it == '.' || it == '!' || it == '?' || it == '…' } == true
        if (vGap >= glyH * 0.65f && centerShift >= minW * 0.25f && upperEndsSentence) {
            val uLeft = (minOf(upperReg.x, lowerReg.x) * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val uTop = (minOf(upperReg.y, lowerReg.y) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val uRight = (maxOf(upperReg.x + upperReg.width, lowerReg.x + lowerReg.width) * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val uBottom = (maxOf(upperReg.y + upperReg.height, lowerReg.y + lowerReg.height) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val midLum = luminance(midBg)
            fun isExteriorCorner(px: Int, py: Int): Boolean {
                if (isClearInterior(px, py, midBg)) return false
                val c = pixelAt(px.coerceIn(0, bitmap.width - 1), py.coerceIn(0, bitmap.height - 1))
                return kotlin.math.abs(luminance(c) - midLum) >= 45
            }
            val bothOppositeExterior = if (upperCx > lowerCx) {
                isExteriorCorner(uLeft, uTop) && isExteriorCorner(uRight, uBottom)
            } else {
                isExteriorCorner(uRight, uTop) && isExteriorCorner(uLeft, uBottom)
            }
            if (bothOppositeExterior) {
                val searchPad = maxOf(60, ((uRight - uLeft) * 0.25f).roundToInt())
                val bx0 = (uLeft - searchPad).coerceIn(0, bitmap.width - 1)
                val bx1 = (uRight + searchPad).coerceIn(bx0, bitmap.width - 1)
                fun rowClearSpan(by: Int, seedX: Int): Int {
                    val y = by.coerceIn(0, bitmap.height - 1)
                    val sx = seedX.coerceIn(bx0, bx1)
                    var bestStart = -1
                    var bestLen = 0
                    var curStart = -1
                    var curLen = 0
                    var hitSeed = false
                    var fallbackBest = 0
                    for (x in bx0..bx1) {
                        if (isClearInterior(x, y, midBg)) {
                            if (curStart < 0) curStart = x
                            curLen++
                            if (x == sx) hitSeed = true
                        } else if (curStart >= 0) {
                            if (curLen > fallbackBest) fallbackBest = curLen
                            if (hitSeed && curLen > bestLen) {
                                bestStart = curStart
                                bestLen = curLen
                            }
                            curStart = -1
                            curLen = 0
                            hitSeed = false
                        }
                    }
                    if (curStart >= 0) {
                        if (curLen > fallbackBest) fallbackBest = curLen
                        if (hitSeed && curLen > bestLen) {
                            bestStart = curStart
                            bestLen = curLen
                        }
                    }
                    return if (bestStart >= 0) bestLen else fallbackBest
                }
                val uMidY = ((upperReg.y + upperReg.height * 0.5f) * scaleY).roundToInt()
                val lMidY = ((lowerReg.y + lowerReg.height * 0.5f) * scaleY).roundToInt()
                val uRowSpan = rowClearSpan(uMidY, (upperCx * scaleX).roundToInt())
                val lRowSpan = rowClearSpan(lMidY, (lowerCx * scaleX).roundToInt())
                val minLobeSpan = minOf(uRowSpan, lRowSpan)
                if (minLobeSpan >= 24) {
                    val gapY0 = ((upperReg.y + upperReg.height) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
                    val gapY1 = (lowerReg.y * scaleY).roundToInt().coerceIn(gapY0, bitmap.height - 1)
                    val gapSpan = (gapY1 - gapY0).coerceAtLeast(1).toFloat()
                    var minGapRowSpan = Int.MAX_VALUE
                    for (by in gapY0..gapY1) {
                        val t = (by - gapY0) / gapSpan
                        val seedX = ((upperCx + (lowerCx - upperCx) * t) * scaleX).roundToInt()
                        val s = rowClearSpan(by, seedX)
                        if (s < minGapRowSpan) minGapRowSpan = s
                    }
                    if (minGapRowSpan <= minLobeSpan * 0.80f) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun hasHorizontalPanelOrOutlineBarrier(
        pageX0: Float,
        pageX1: Float,
        gapTopPage: Float,
        gapBottomPage: Float,
        a: TranslationBlock,
        b: TranslationBlock,
    ): Boolean {
        val x0 = toBitmapX(pageX0)
        val x1 = toBitmapX(pageX1)
        if (x1 - x0 < 6) return false
        val y0 = (toBitmapY(gapTopPage) + 1).coerceIn(0, bitmap.height - 1)
        val y1 = (toBitmapY(gapBottomPage) - 1).coerceIn(0, bitmap.height - 1)
        if (y1 <= y0) return false

        val stepX = maxOf(1, (x1 - x0) / 28)
        var strokeRows = 0
        var borderBandDarkRows = 0
        val bothLightBalloons = isLightColor(a.backgroundColor) && isLightColor(b.backgroundColor)
        val bothDarkBalloons = isMatchingDarkBalloonPair(a.backgroundColor, b.backgroundColor)
        var darkGutterRows = 0
        var brightBorderRows = 0
        var checkedRows = 0

        for (y in y0..y1) {
            var total = 0
            var darkCount = 0
            var midDarkCount = 0
            var brightBorderCount = 0
            var lumSum = 0L
            for (x in x0..x1 step stepX) {
                val pixel = pixelAt(x, y)
                val lum = luminance(pixel)
                total++
                lumSum += lum
                if (lum < DARK_FRAME_LUMA) darkCount++
                if (lum < BUBBLE_OUTLINE_LUMA) midDarkCount++
                if (bothDarkBalloons && lum >= BRIGHT_BORDER_LUMA &&
                    !nearColor(pixel, a.backgroundColor!!) && !nearColor(pixel, b.backgroundColor!!)
                ) {
                    brightBorderCount++
                }
            }
            if (total == 0) continue
            checkedRows++
            if (bothDarkBalloons) {
                val brightRatio = brightBorderCount.toFloat() / total
                if (brightRatio >= PANEL_LINE_COVERAGE) return true
                if (brightRatio >= BUBBLE_WALL_COVERAGE) brightBorderRows++
                continue
            }
            val darkRatio = darkCount.toFloat() / total
            val outlineRatio = midDarkCount.toFloat() / total
            val avgLum = lumSum.toFloat() / total

            if (darkRatio >= PANEL_LINE_COVERAGE) return true
            if (outlineRatio >= BUBBLE_WALL_COVERAGE) strokeRows++
            if (darkRatio >= 0.35f) borderBandDarkRows++
            if (bothLightBalloons && avgLum < SCENERY_GUTTER_LUMA) darkGutterRows++
        }

        if (bothDarkBalloons) {
            if (brightBorderRows >= 2) return true
            return a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion) &&
                hasRayBarrierBetweenCenters(a.sourceRegion(), b.sourceRegion(), a, b)
        }
        if (strokeRows >= 1 && (a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion))) {
            return true
        }
        if (borderBandDarkRows >= 2 || strokeRows >= 2) return true
        if (bothLightBalloons && checkedRows >= 4 && darkGutterRows * 2 >= checkedRows) return true
        // Also check center-to-center ray in the vertical gap in case the overlap span missed a curved bubble boundary
        return a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion) &&
            hasRayBarrierBetweenCenters(a.sourceRegion(), b.sourceRegion(), a, b)
    }

    private fun hasVerticalPanelOrOutlineBarrier(
        gapLeftPage: Float,
        gapRightPage: Float,
        pageY0: Float,
        pageY1: Float,
        a: TranslationBlock,
        b: TranslationBlock,
    ): Boolean {
        val y0 = toBitmapY(pageY0)
        val y1 = toBitmapY(pageY1)
        if (y1 - y0 < 6) return false
        val x0 = (toBitmapX(gapLeftPage) + 1).coerceIn(0, bitmap.width - 1)
        val x1 = (toBitmapX(gapRightPage) - 1).coerceIn(0, bitmap.width - 1)
        if (x1 <= x0) return false

        val stepY = maxOf(1, (y1 - y0) / 28)
        var strokeCols = 0
        var borderBandDarkCols = 0
        val bothLightBalloons = isLightColor(a.backgroundColor) && isLightColor(b.backgroundColor)
        val bothDarkBalloons = isMatchingDarkBalloonPair(a.backgroundColor, b.backgroundColor)
        var darkGutterCols = 0
        var brightBorderCols = 0
        var checkedCols = 0

        for (x in x0..x1) {
            var total = 0
            var darkCount = 0
            var midDarkCount = 0
            var brightBorderCount = 0
            var lumSum = 0L
            for (y in y0..y1 step stepY) {
                val pixel = pixelAt(x, y)
                val lum = luminance(pixel)
                total++
                lumSum += lum
                if (lum < DARK_FRAME_LUMA) darkCount++
                if (lum < BUBBLE_OUTLINE_LUMA) midDarkCount++
                if (bothDarkBalloons && lum >= BRIGHT_BORDER_LUMA &&
                    !nearColor(pixel, a.backgroundColor!!) && !nearColor(pixel, b.backgroundColor!!)
                ) {
                    brightBorderCount++
                }
            }
            if (total == 0) continue
            checkedCols++
            if (bothDarkBalloons) {
                val brightRatio = brightBorderCount.toFloat() / total
                if (brightRatio >= PANEL_LINE_COVERAGE) return true
                if (brightRatio >= BUBBLE_WALL_COVERAGE) brightBorderCols++
                continue
            }
            val darkRatio = darkCount.toFloat() / total
            val outlineRatio = midDarkCount.toFloat() / total
            val avgLum = lumSum.toFloat() / total

            if (darkRatio >= PANEL_LINE_COVERAGE) return true
            if (outlineRatio >= BUBBLE_WALL_COVERAGE) strokeCols++
            if (darkRatio >= 0.35f) borderBandDarkCols++
            if (bothLightBalloons && avgLum < SCENERY_GUTTER_LUMA) darkGutterCols++
        }

        if (bothDarkBalloons) {
            if (brightBorderCols >= 2) return true
            return a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion) &&
                hasRayBarrierBetweenCenters(a.sourceRegion(), b.sourceRegion(), a, b)
        }
        if (strokeCols >= 1 && (a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion))) {
            return true
        }
        if (borderBandDarkCols >= 2 || strokeCols >= 2) return true
        if (bothLightBalloons && checkedCols >= 4 && darkGutterCols * 2 >= checkedCols) return true
        return a.balloonDetected && b.balloonDetected && disjointLayouts(a.layoutRegion, b.layoutRegion) &&
            hasRayBarrierBetweenCenters(a.sourceRegion(), b.sourceRegion(), a, b)
    }

    private fun hasRayBarrierBetweenCenters(
        regA: TranslationRegion,
        regB: TranslationRegion,
        a: TranslationBlock,
        b: TranslationBlock,
    ): Boolean {
        val cxA = regA.x + regA.width * 0.5f
        val cyA = regA.y + regA.height * 0.5f
        val cxB = regB.x + regB.width * 0.5f
        val cyB = regB.y + regB.height * 0.5f

        val bgA = a.backgroundColor
        val bgB = b.backgroundColor
        val bothDarkBalloons = isMatchingDarkBalloonPair(bgA, bgB)
        val samples = 24
        var hitRays = 0
        val offsets = floatArrayOf(-0.22f, 0f, 0.22f)
        for (off in offsets) {
            val sx = toBitmapX(cxA + regA.width * off * 0.5f)
            val sy = toBitmapY(cyA + regA.height * off * 0.5f)
            val ex = toBitmapX(cxB + regB.width * off * 0.5f)
            val ey = toBitmapY(cyB + regB.height * off * 0.5f)
            var darkBarrierSteps = 0
            for (i in 1 until samples) {
                val t = i.toFloat() / samples
                val px = (sx + (ex - sx) * t).roundToInt().coerceIn(0, bitmap.width - 1)
                val py = (sy + (ey - sy) * t).roundToInt().coerceIn(0, bitmap.height - 1)
                val pageX = px / scaleX
                val pageY = py / scaleY
                // Ignore glyph ink inside source boxes; inspect only the space outside known source text rects
                if (containsPoint(regA, pageX, pageY) || containsPoint(regB, pageX, pageY) ||
                    allTextRegions.any { containsPoint(it, pageX, pageY) }
                ) continue
                val color = pixelAt(px, py)
                val lum = luminance(color)
                if (bothDarkBalloons) {
                    if (lum >= BRIGHT_BORDER_LUMA && !nearColor(color, bgA!!) && !nearColor(color, bgB!!)) {
                        darkBarrierSteps++
                    }
                } else if (lum < BUBBLE_OUTLINE_LUMA) {
                    darkBarrierSteps++
                } else if (bgA != null && bgB != null &&
                    !nearColor(color, bgA) && !nearColor(color, bgB)
                ) {
                    darkBarrierSteps++
                }
            }
            if (darkBarrierSteps >= 2) hitRays++
        }
        return hitRays >= 2
    }

    private fun disjointLayouts(first: TranslationRegion?, second: TranslationRegion?): Boolean {
        if (first == null || second == null) return false
        val iw = (minOf(first.x + first.width, second.x + second.width) - maxOf(first.x, second.x)).coerceAtLeast(0f)
        val ih = (minOf(first.y + first.height, second.y + second.height) - maxOf(first.y, second.y)).coerceAtLeast(0f)
        val interArea = iw * ih
        val smaller = minOf(first.width * first.height, second.width * second.height).coerceAtLeast(1f)
        return interArea / smaller < 0.12f
    }

    private fun containsPoint(r: TranslationRegion, x: Float, y: Float): Boolean =
        x in r.x..(r.x + r.width) && y in r.y..(r.y + r.height)

    private fun nearColor(c1: Int, c2: Int): Boolean {
        val dr = Color.red(c1) - Color.red(c2)
        val dg = Color.green(c1) - Color.green(c2)
        val db = Color.blue(c1) - Color.blue(c2)
        return dr * dr + dg * dg + db * db <= 2_800
    }

    private fun isLightColor(color: Int?): Boolean = color != null && luminance(color) >= 175

    private fun isMatchingDarkBalloonPair(bgA: Int?, bgB: Int?): Boolean =
        bgA != null && bgB != null &&
            luminance(bgA) <= DARK_BALLOON_BG_LUMA &&
            luminance(bgB) <= DARK_BALLOON_BG_LUMA &&
            nearColor(bgA, bgB)

    private fun toBitmapX(pageX: Float): Int =
        (pageX * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)

    private fun toBitmapY(pageY: Float): Int =
        (pageY * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)

    private fun luminance(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    companion object {
        private const val DARK_FRAME_LUMA = 85
        private const val DARK_BALLOON_BG_LUMA = 70
        private const val BUBBLE_OUTLINE_LUMA = 120
        private const val BRIGHT_BORDER_LUMA = 135
        private const val SCENERY_GUTTER_LUMA = 148
        private const val PANEL_LINE_COVERAGE = 0.55f
        private const val BUBBLE_WALL_COVERAGE = 0.45f
    }
}
