package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.sourceRegion
import eu.kanade.translation.model.withReliableSourceMetrics
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Surgical rescue pass for stylized/bold/italic comic header or footer lines sitting INSIDE a
 * detected solid-background speech balloon that primary full-page OCR skipped (leaving the top
 * line both untranslated and un-erased above the translated block).
 *
 * Scans only inside enclosed background corridors directly above/below already detected balloons
 * (0ms OCR overhead when no uncovered interior ink is found).
 */
internal object BalloonInteriorInkRescuer {

    data class UncoveredInkBand(
        val bitmapLeft: Int,
        val bitmapTop: Int,
        val bitmapRight: Int,
        val bitmapBottom: Int,
        val bgColor: Int,
        val hostBlockIndex: Int,
    )

    fun findUncoveredInteriorBands(
        bitmap: Bitmap,
        pageWidth: Int,
        pageHeight: Int,
        blocks: List<TranslationBlock>,
    ): List<UncoveredInkBand> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return emptyList()
        }
        val scaleX = bitmap.width / pageWidth.toFloat()
        val scaleY = bitmap.height / pageHeight.toFloat()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

        val allSources = blocks.flatMap { blk ->
            (blk.sourceRegions.ifEmpty { listOf(blk.sourceRegion()) }).map { r ->
                intArrayOf(
                    (r.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1),
                    (r.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1),
                    ((r.x + r.width) * scaleX).roundToInt().coerceIn(0, bitmap.width),
                    ((r.y + r.height) * scaleY).roundToInt().coerceIn(0, bitmap.height),
                )
            }
        }

        val bands = ArrayList<UncoveredInkBand>()
        for ((idx, block) in blocks.withIndex()) {
            val bg = block.backgroundColor ?: continue
            if (!block.balloonDetected && block.regionType != TranslationBlock.REGION_TYPE_DIALOGUE) continue
            val src = block.sourceRegion()
            val srcL = (src.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val srcR = ((src.x + src.width) * scaleX).roundToInt().coerceIn(srcL + 1, bitmap.width)
            val srcT = (src.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val srcB = ((src.y + src.height) * scaleY).roundToInt().coerceIn(srcT + 1, bitmap.height)
            val symHPx = (block.symHeight * scaleY).coerceAtLeast(10f)
            val symWPx = (block.symWidth * scaleX).coerceAtLeast(6f)
            val minBandW = max(12, (symWPx * 1.6f).roundToInt())
            val minBandH = max(7, (symHPx * 0.55f).roundToInt())

            for (stepDir in listOf(-1, 1)) {
                val startEdge = if (stepDir < 0) srcT - 2 else srcB + 2
                scanDirectionForBand(
                    pixels = pixels,
                    imgW = bitmap.width,
                    imgH = bitmap.height,
                    bg = bg,
                    srcL = srcL,
                    srcR = srcR,
                    startY = startEdge,
                    stepY = stepDir,
                    maxSteps = max(symHPx * 5.2f, 136f).roundToInt(),
                    minBandW = minBandW,
                    minBandH = minBandH,
                    allSources = allSources,
                )?.let { (bL, bT, bR, bB) ->
                    val dup = bands.any { existing ->
                        overlapRatio(existing, bL, bT, bR, bB) >= 0.35f
                    }
                    if (!dup) bands += UncoveredInkBand(bL, bT, bR, bB, bg, idx)
                }
            }
        }
        return bands
    }

    suspend fun rescueBlocks(
        bitmap: Bitmap,
        pageWidth: Int,
        pageHeight: Int,
        blocks: MutableList<TranslationBlock>,
        recognizeCrop: suspend (crop: Bitmap) -> List<OcrTextBlock>,
    ): Int {
        val bands = findUncoveredInteriorBands(bitmap, pageWidth, pageHeight, blocks)
        if (bands.isEmpty()) return 0

        val scaleX = bitmap.width / pageWidth.toFloat()
        val scaleY = bitmap.height / pageHeight.toFloat()
        var added = 0

        for (band in bands) {
            val cropW = (band.bitmapRight - band.bitmapLeft).coerceAtLeast(1)
            val cropH = (band.bitmapBottom - band.bitmapTop).coerceAtLeast(1)
            val pad = max(18, (cropH * 0.55f).roundToInt()).coerceAtMost(36)
            val outW = cropW + pad * 2
            val outH = cropH + pad * 2
            val padded = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            var inputBitmap = padded
            try {
                Canvas(padded).apply {
                    drawColor(band.bgColor or (0xff shl 24))
                    drawBitmap(
                        bitmap,
                        Rect(band.bitmapLeft, band.bitmapTop, band.bitmapRight, band.bitmapBottom),
                        Rect(pad, pad, pad + cropW, pad + cropH),
                        null,
                    )
                }
                val upscaleFactor = if (cropH < 72) 2 else 1
                if (upscaleFactor > 1) {
                    inputBitmap = Bitmap.createScaledBitmap(padded, outW * upscaleFactor, outH * upscaleFactor, true)
                }
                val recognized = runCatching { recognizeCrop(inputBitmap) }.getOrDefault(emptyList())
                val host = blocks.getOrNull(band.hostBlockIndex) ?: continue
                for (raw in recognized) {
                    val text = raw.text.trim()
                    if (text.count(Char::isLetter) < 2) continue
                    if (TranslationRecoveryPolicy.isWatermarkOrCredit(text)) continue
                    val localX = (raw.x / upscaleFactor - pad).coerceIn(0f, cropW.toFloat())
                    val localY = (raw.y / upscaleFactor - pad).coerceIn(0f, cropH.toFloat())
                    val localW = (raw.width / upscaleFactor).coerceIn(4f, cropW.toFloat())
                    val localH = (raw.height / upscaleFactor).coerceIn(4f, cropH.toFloat())
                    val pageX = ((band.bitmapLeft + localX) / scaleX).coerceIn(0f, pageWidth.toFloat())
                    val pageY = ((band.bitmapTop + localY) / scaleY).coerceIn(0f, pageHeight.toFloat())
                    val pageW = (localW / scaleX).coerceIn(4f, (pageWidth - pageX).coerceAtLeast(4f))
                    val pageH = (localH / scaleY).coerceIn(4f, (pageHeight - pageY).coerceAtLeast(4f))
                    val newRegion = TranslationRegion(pageX, pageY, pageW, pageH)
                    val normNew = text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "")
                    val newTokens = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.toSet()
                    val sameBalloonKey = host.balloonInstanceKeys.firstOrNull()
                    val alreadyCovered = blocks.any { existing ->
                        val exRegion = existing.sourceRegion()
                        val newArea = (newRegion.width * newRegion.height).coerceAtLeast(1f)
                        val exArea = (exRegion.width * exRegion.height).coerceAtLeast(1f)
                        val overlap = intersectionArea(exRegion, newRegion)
                        if (overlap / min(newArea, exArea) >= 0.20f) return@any true

                        val exNorm = existing.text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "")
                        val vertDist = maxOf(
                            existing.y - (newRegion.y + newRegion.height),
                            newRegion.y - (existing.y + existing.height),
                            0f,
                        )
                        val horizDist = maxOf(
                            existing.x - (newRegion.x + newRegion.width),
                            newRegion.x - (existing.x + existing.width),
                            0f,
                        )
                        val closeOrSameBalloon = (sameBalloonKey != null && sameBalloonKey in existing.balloonInstanceKeys) ||
                            (vertDist <= existing.symHeight.coerceAtLeast(14f) * 3f && horizDist <= existing.symWidth.coerceAtLeast(10f) * 4f)
                        if (!closeOrSameBalloon) return@any false

                        val containment = normNew.length >= 3 && exNorm.length >= 3 &&
                            (exNorm.contains(normNew) || normNew.contains(exNorm))
                        if (containment) return@any true

                        val exTokens = existing.text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.toSet()
                        if (newTokens.isNotEmpty() && exTokens.isNotEmpty()) {
                            val inter = newTokens.intersect(exTokens).size
                            val union = newTokens.union(exTokens).size
                            if (union > 0 && inter.toFloat() / union.toFloat() >= 0.50f) return@any true
                        }
                        false
                    }
                    if (alreadyCovered) continue

                    val candidate = TranslationBlock(
                        text = text,
                        width = pageW,
                        height = pageH,
                        symWidth = (raw.symbolWidth / upscaleFactor / scaleX).coerceAtLeast(6f),
                        symHeight = (raw.symbolHeight / upscaleFactor / scaleY).coerceAtLeast(8f),
                        angle = raw.angle,
                        x = pageX,
                        y = pageY,
                        backgroundColor = host.backgroundColor,
                        foregroundColor = host.foregroundColor,
                        balloonDetected = true,
                        regionType = host.regionType,
                        sourceTexts = listOf(text),
                        balloonInstanceRegions = host.balloonInstanceRegions,
                        balloonInstanceKeys = host.balloonInstanceKeys,
                    ).withReliableSourceMetrics()
                    blocks += candidate
                    added++
                }
            } finally {
                if (inputBitmap !== padded) inputBitmap.recycle()
                padded.recycle()
            }
        }
        return added
    }

    private fun scanDirectionForBand(
        pixels: IntArray,
        imgW: Int,
        imgH: Int,
        bg: Int,
        srcL: Int,
        srcR: Int,
        startY: Int,
        stepY: Int,
        maxSteps: Int,
        minBandW: Int,
        minBandH: Int,
        allSources: List<IntArray>,
    ): IntArray? {
        val midX = (srcL + srcR) / 2
        val minCorridorW = max(12, ((srcR - srcL) * 0.35f).roundToInt())
        var wallConfirmCount = 0
        var corridorMissingCount = 0

        var bandMinX = imgW
        var bandMaxX = -1
        var bandMinY = imgH
        var bandMaxY = -1
        var inkRowCount = 0

        for (step in 0 until maxSteps) {
            val y = startY + step * stepY
            if (y !in 0 until imgH) break
            val rowOff = y * imgW

            // Measure continuous background+ink corridor centered around midX bounded by dark walls
            val leftLimit = max(0, srcL - (srcR - srcL))
            var leftWall = -1
            var leftHitEdge = false
            var bgSeenLeft = 0
            var darkStreak = 0
            for (x in midX downTo leftLimit) {
                val px = pixels[rowOff + x]
                if (bgDistanceMatch(px, bg) || coveredBySource(x, y, allSources)) {
                    if (bgDistanceMatch(px, bg)) bgSeenLeft++
                    darkStreak = 0
                } else {
                    darkStreak++
                    if (darkStreak >= 3) {
                        var bgAhead = 0
                        if (darkStreak < 14) {
                            for (px in (x - 1) downTo max(0, x - 16)) {
                                if (bgDistanceMatch(pixels[rowOff + px], bg)) bgAhead++
                            }
                        }
                        if (bgAhead >= 3 && darkStreak < 14) {
                            darkStreak = 0
                        } else {
                            leftWall = x + darkStreak
                            break
                        }
                    }
                }
            }
            if (leftWall < 0 && leftLimit == 0 && bgSeenLeft >= 4) {
                leftWall = 0
                leftHitEdge = true
            }
            val rightLimit = min(imgW - 1, srcR + (srcR - srcL))
            var rightWall = -1
            var rightHitEdge = false
            var bgSeenRight = 0
            darkStreak = 0
            for (x in midX..rightLimit) {
                val px = pixels[rowOff + x]
                if (bgDistanceMatch(px, bg) || coveredBySource(x, y, allSources)) {
                    if (bgDistanceMatch(px, bg)) bgSeenRight++
                    darkStreak = 0
                } else {
                    darkStreak++
                    if (darkStreak >= 3) {
                        var bgAhead = 0
                        if (darkStreak < 14) {
                            for (px in (x + 1)..min(imgW - 1, x + 16)) {
                                if (bgDistanceMatch(pixels[rowOff + px], bg)) bgAhead++
                            }
                        }
                        if (bgAhead >= 3 && darkStreak < 14) {
                            darkStreak = 0
                        } else {
                            rightWall = x - darkStreak
                            break
                        }
                    }
                }
            }
            if (rightWall < 0 && rightLimit == imgW - 1 && bgSeenRight >= 4) {
                rightWall = imgW - 1
                rightHitEdge = true
            }

            if (leftWall >= 0 && rightWall > leftWall && !(leftHitEdge && rightHitEdge)) {
                wallConfirmCount++
                corridorMissingCount = 0
            } else {
                corridorMissingCount++
                if (corridorMissingCount >= 4) break
                continue
            }

            // Use the OCR horizontal anchor span expanded cleanly inside verified walls
            val scanL = max(leftWall + 2, srcL - max(18, (srcR - srcL) / 2))
            val scanR = min(rightWall - 2, srcR + max(18, (srcR - srcL) / 2))
            if (scanR - scanL < minCorridorW) {
                corridorMissingCount++
                if (corridorMissingCount >= 4) break
                continue
            }

            var rowInkMin = imgW
            var rowInkMax = -1
            var rowInkCount = 0
            for (x in scanL..scanR) {
                if (coveredBySource(x, y, allSources)) continue
                val px = pixels[rowOff + x]
                if (!bgDistanceMatch(px, bg) && isDarkGlyphInk(px, bg)) {
                    rowInkCount++
                    if (x < rowInkMin) rowInkMin = x
                    if (x > rowInkMax) rowInkMax = x
                }
            }
            if (rowInkCount >= 3 && rowInkMax - rowInkMin >= minBandW / 3) {
                inkRowCount++
                bandMinX = min(bandMinX, rowInkMin)
                bandMaxX = max(bandMaxX, rowInkMax)
                bandMinY = min(bandMinY, y)
                bandMaxY = max(bandMaxY, y)
                corridorMissingCount = 0
            } else if (inkRowCount >= minBandH && ++corridorMissingCount >= 4) {
                // Stop once we pass the clean header line gap above/below
                break
            }
        }

        if (wallConfirmCount < 4 || inkRowCount < minBandH || bandMaxX - bandMinX + 1 < minBandW) {
            return null
        }
        return intArrayOf(
            (bandMinX - 4).coerceAtLeast(0),
            (bandMinY - 3).coerceAtLeast(0),
            (bandMaxX + 5).coerceAtMost(imgW),
            (bandMaxY + 4).coerceAtMost(imgH),
        )
    }

    private fun coveredBySource(x: Int, y: Int, sources: List<IntArray>): Boolean =
        sources.any { x in (it[0] - 2)..(it[2] + 2) && y in (it[1] - 2)..(it[3] + 2) }

    private fun bgDistanceMatch(pixel: Int, bg: Int): Boolean {
        val dr = ((pixel ushr 16) and 0xff) - ((bg ushr 16) and 0xff)
        val dg = ((pixel ushr 8) and 0xff) - ((bg ushr 8) and 0xff)
        val db = (pixel and 0xff) - (bg and 0xff)
        return dr * dr + dg * dg + db * db <= 3_600
    }

    private fun isDarkGlyphInk(pixel: Int, bg: Int): Boolean {
        val pLum = 0.299f * ((pixel ushr 16) and 0xff) + 0.587f * ((pixel ushr 8) and 0xff) + 0.114f * (pixel and 0xff)
        val bLum = 0.299f * ((bg ushr 16) and 0xff) + 0.587f * ((bg ushr 8) and 0xff) + 0.114f * (bg and 0xff)
        return abs(pLum - bLum) >= 48f
    }

    private fun overlapRatio(existing: UncoveredInkBand, l: Int, t: Int, r: Int, b: Int): Float {
        val iw = (min(existing.bitmapRight, r) - max(existing.bitmapLeft, l)).coerceAtLeast(0)
        val ih = (min(existing.bitmapBottom, b) - max(existing.bitmapTop, t)).coerceAtLeast(0)
        val minArea = min(
            (existing.bitmapRight - existing.bitmapLeft) * (existing.bitmapBottom - existing.bitmapTop),
            (r - l) * (b - t),
        ).coerceAtLeast(1)
        return (iw * ih) / minArea.toFloat()
    }

    private fun intersectionArea(a: TranslationRegion, b: TranslationRegion): Float {
        val iw = (min(a.x + a.width, b.x + b.width) - max(a.x, b.x)).coerceAtLeast(0f)
        val ih = (min(a.y + a.height, b.y + b.height) - max(a.y, b.y)).coerceAtLeast(0f)
        return iw * ih
    }
}
