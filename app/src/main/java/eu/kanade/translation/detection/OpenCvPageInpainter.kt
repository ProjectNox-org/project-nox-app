package eu.kanade.translation.detection

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.resolvedCleanupPatches
import eu.kanade.translation.model.sourceRegion
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withPermit
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Local offline OpenCV Telea inpainter for non-uniform backgrounds (gradients, textured scenery,
 * floating SFX, semi-transparent speech bubbles) that works across both `arm64-v8a` and `x86_64`
 * without requiring optional AOT-GAN downloads or adding extra native libraries to the APK.
 */
object OpenCvPageInpainter {

    fun isEligibleForLocalInpaint(block: TranslationBlock): Boolean {
        if (block.translation.isBlank()) return false
        if (block.captionOnly || block.eraseOnly) return false
        if (!block.aotPatchBase64.isNullOrBlank()) return false
        if (block.regionType == TranslationBlock.REGION_TYPE_LABEL) return false
        if (block.balloonDetected && isUniformNearWhiteBalloon(block)) return false
        return !block.balloonDetected ||
            block.backgroundColor == null ||
            block.regionType == TranslationBlock.REGION_TYPE_SFX ||
            midToneBalloon(block)
    }

    private fun isUniformNearWhiteBalloon(block: TranslationBlock): Boolean {
        val c = block.backgroundColor ?: return false
        if (((c ushr 24) and 0xFF) < 240) return false
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        val luma = (r * 299 + g * 587 + b * 114) / 1000
        return luma >= 220
    }

    /**
     * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only):
     * A balloon whose measured fill is mid-tone (neither clean light nor dark fill) is usually a gradient
     * or textured balloon; painting its average color covers the art, so inpaint it cleanly instead.
     */
    private fun midToneBalloon(block: TranslationBlock): Boolean {
        val c = block.backgroundColor ?: return false
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        val luma = (r * 299 + g * 587 + b * 114) / 1000
        return luma in 56..199
    }

    fun inpaintPage(bitmap: Bitmap, page: PageTranslation): Int {
        if (bitmap.width < 8 || bitmap.height < 8) return 0
        val targets = page.blocks.filter(::isEligibleForLocalInpaint)
        if (targets.isEmpty()) return 0

        val pageW = page.imgWidth.takeIf { it > 0f } ?: bitmap.width.toFloat()
        val pageH = page.imgHeight.takeIf { it > 0f } ?: bitmap.height.toFloat()
        val scaleX = bitmap.width / pageW
        val scaleY = bitmap.height / pageH

        val untranslatedRects = page.blocks
            .filter { it.translation.isBlank() }
            .flatMap { b ->
                b.sourceRegions.ifEmpty { listOf(b.sourceRegion()) }.map { r ->
                    Rect(
                        (r.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1),
                        (r.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1),
                        ((r.x + r.width) * scaleX).roundToInt().coerceIn(1, bitmap.width),
                        ((r.y + r.height) * scaleY).roundToInt().coerceIn(1, bitmap.height),
                    )
                }
            }

        var updated = 0
        if (targets.size >= 4) {
            val semaphore = kotlinx.coroutines.sync.Semaphore(2)
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Default) {
                targets.map { block ->
                    async {
                        semaphore.acquire()
                        try {
                            val patch = inpaintSingleBlock(bitmap, block, scaleX, scaleY, pageW, pageH, untranslatedRects)
                            if (patch != null) {
                                block.aotPatchBase64 = patch.first
                                block.aotPatchRegion = patch.second
                                1
                            } else {
                                0
                            }
                        } finally {
                            semaphore.release()
                        }
                    }
                }.sumOf { it.await() }
            }.also { updated = it }
        } else {
            for (block in targets) {
                val patch = inpaintSingleBlock(bitmap, block, scaleX, scaleY, pageW, pageH, untranslatedRects)
                if (patch != null) {
                    block.aotPatchBase64 = patch.first
                    block.aotPatchRegion = patch.second
                    updated++
                }
            }
        }
        return updated
    }

    internal fun inpaintSingleBlock(
        pageBitmap: Bitmap,
        block: TranslationBlock,
        scaleX: Float,
        scaleY: Float,
        pageW: Float,
        pageH: Float,
        untranslatedRects: List<Rect> = emptyList(),
    ): Pair<String, TranslationRegion>? {
        val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        val allRegions = sources
        val symHRaw = (block.symHeight * scaleY).coerceAtLeast(10f)
        val glyphGuard = (symHRaw * 0.14f).roundToInt().coerceIn(2, 5)
        val pad = (symHRaw * 0.28f).roundToInt().coerceIn(8, 16)

        var left = pageBitmap.width
        var top = pageBitmap.height
        var right = 0
        var bottom = 0
        for (r in allRegions) {
            left = minOf(left, (r.x * scaleX).roundToInt() - pad)
            top = minOf(top, (r.y * scaleY).roundToInt() - pad)
            right = maxOf(right, ((r.x + r.width) * scaleX).roundToInt() + pad)
            bottom = maxOf(bottom, ((r.y + r.height) * scaleY).roundToInt() + pad)
        }
        left = left.coerceIn(0, pageBitmap.width - 2)
        top = top.coerceIn(0, pageBitmap.height - 2)
        right = right.coerceIn(left + 2, pageBitmap.width)
        bottom = bottom.coerceIn(top + 2, pageBitmap.height)
        val rawPw = right - left
        val rawPh = bottom - top
        if (rawPw < 8 || rawPh < 8) return null

        // Safe mirror-border padding when text touches the image boundary (x=0, y=0, right=W, bottom=H):
        // never disable glyph erasure on edge-touching SFX (e.g. "GLANCE" at x=0).
        val touchesEdgeL = left == 0
        val touchesEdgeT = top == 0
        val touchesEdgeR = right == pageBitmap.width
        val touchesEdgeB = bottom == pageBitmap.height
        val edgePad = 12
        val padL = if (touchesEdgeL) minOf(edgePad, rawPw - 1) else 0
        val padT = if (touchesEdgeT) minOf(edgePad, rawPh - 1) else 0
        val padR = if (touchesEdgeR) minOf(edgePad, rawPw - 1) else 0
        val padB = if (touchesEdgeB) minOf(edgePad, rawPh - 1) else 0
        val pw = rawPw + padL + padR
        val ph = rawPh + padT + padB

        val rawSubBmp = Bitmap.createBitmap(pageBitmap, left, top, rawPw, rawPh)
        val subBmp = if (padL > 0 || padT > 0 || padR > 0 || padB > 0) {
            val rawMat = Mat()
            val paddedMat = Mat()
            try {
                Utils.bitmapToMat(rawSubBmp, rawMat)
                Core.copyMakeBorder(rawMat, paddedMat, padT, padB, padL, padR, Core.BORDER_REFLECT_101)
                Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(paddedMat, it) }
            } finally {
                rawMat.release()
                paddedMat.release()
                rawSubBmp.recycle()
            }
        } else {
            rawSubBmp
        }
        val maskMat = Mat.zeros(ph, pw, CvType.CV_8UC1)
        val srcRgba = Mat()
        val srcBgr = Mat()
        val dstBgr = Mat()
        try {
            // Paint only text-footprint pixels inside an interior margin so patch edges match untouched art 100%
            val rawPixels = IntArray(pw * ph)
            subBmp.getPixels(rawPixels, 0, pw, 0, 0, pw, ph)
            val maskBytes = ByteArray(pw * ph)
            val borderMargin = 2
            val marginL = if (touchesEdgeL) 0 else borderMargin
            val marginT = if (touchesEdgeT) 0 else borderMargin
            val marginR = if (touchesEdgeR) 0 else borderMargin
            val marginB = if (touchesEdgeB) 0 else borderMargin
            val bgBorderLuma = block.backgroundColor?.let { c ->
                (((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            } ?: 255
            val clipGuardMargin = if (block.balloonDetected && bgBorderLuma >= 150) 3 else borderMargin
            val balloonGuard = if (block.balloonDetected) block.cleanupRegion else null
            val minRelX = balloonGuard?.let { ((it.x * scaleX).roundToInt() - left + padL + 1).coerceIn(clipGuardMargin, pw - clipGuardMargin) } ?: marginL
            val minRelY = balloonGuard?.let { ((it.y * scaleY).roundToInt() - top + padT + 1).coerceIn(clipGuardMargin, ph - clipGuardMargin) } ?: marginT
            val maxRelX = balloonGuard?.let { (((it.x + it.width) * scaleX).roundToInt() - left + padL - 1).coerceIn(minRelX, pw - clipGuardMargin) } ?: (pw - marginR)
            val maxRelY = balloonGuard?.let { (((it.y + it.height) * scaleY).roundToInt() - top + padT - 1).coerceIn(minRelY, ph - clipGuardMargin) } ?: (ph - marginB)

            val blockRingBg = estimateRingMedianColor(rawPixels, pw, ph, 2, 2, pw - 3, ph - 3)
            val ringLuma = (Color.red(blockRingBg) * 299 + Color.green(blockRingBg) * 587 + Color.blue(blockRingBg) * 114) / 1000
            val isKnownLightBubble = block.backgroundColor != null &&
                ((block.backgroundColor!! ushr 24) and 0xFF) >= 240 &&
                bgBorderLuma >= 215 &&
                block.regionType != TranslationBlock.REGION_TYPE_SFX
            val isUniformLightBlock = isKnownLightBubble ||
                (
                    (block.balloonDetected || ringLuma >= 232) &&
                        isUniformLightRing(rawPixels, pw, ph, 2, 2, pw - 3, ph - 3, blockRingBg, minMatchPct = 88)
                    )
            var allRegionsUniformLight = isUniformLightBlock && allRegions.isNotEmpty()

            for (r in allRegions) {
                val rl = ((r.x * scaleX).roundToInt() - left + padL - glyphGuard).coerceIn(minRelX, maxRelX)
                val rt = ((r.y * scaleY).roundToInt() - top + padT - glyphGuard).coerceIn(minRelY, maxRelY)
                val rr = (((r.x + r.width) * scaleX).roundToInt() - left + padL + glyphGuard).coerceIn(rl, maxRelX)
                val rb = (((r.y + r.height) * scaleY).roundToInt() - top + padT + glyphGuard).coerceIn(rt, maxRelY)
                // Estimate local exterior background color along a 2px ring around this source box (or full crop for multi-line uniform bubbles)
                val rawBg = if (isUniformLightBlock) blockRingBg else estimateRingMedianColor(rawPixels, pw, ph, rl, rt, rr, rb)
                val rawBgLuma = (Color.red(rawBg) * 299 + Color.green(rawBg) * 587 + Color.blue(rawBg) * 114) / 1000
                val bg = if (isKnownLightBubble && (rawBgLuma < 200 || (isUniformLightBlock && ringLuma < 200))) {
                    block.backgroundColor!!
                } else {
                    rawBg
                }
                val isUniformLightBubble = isUniformLightBlock || (
                    (block.balloonDetected || rawBgLuma >= 232) &&
                        isUniformLightRing(rawPixels, pw, ph, rl, rt, rr, rb, bg, minMatchPct = 88)
                    )
                if (!isUniformLightBubble) {
                    allRegionsUniformLight = false
                }
                val paperLuma85 = if (isUniformLightBubble) {
                    estimatePercentileLuma(rawPixels, pw, ph, rl, rt, rr, rb, 85)
                } else {
                    255
                }
                val lightCutoff = (paperLuma85 - 16).coerceAtLeast(185)
                val haloDiffThreshold = when {
                    isUniformLightBubble -> 12
                    block.balloonDetected -> 22
                    else -> 28
                }
                for (y in rt until rb) {
                    val rowOff = y * pw
                    for (x in rl until rr) {
                        val absX = left + (x - padL)
                        val absY = top + (y - padT)
                        if (absX in 0 until pageBitmap.width && absY in 0 until pageBitmap.height &&
                            untranslatedRects.any { absX in it.left until it.right && absY in it.top until it.bottom }
                        ) {
                            continue
                        }
                        val px = rawPixels[rowOff + x]
                        val dist = colorDiff(px, bg)
                        val pxLuma = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                        // Inpaint foreground glyph ink + anti-aliasing halo, including subtle gradient fringe inside light bubbles
                        if (dist > haloDiffThreshold || (isUniformLightBubble && pxLuma < lightCutoff)) {
                            maskBytes[rowOff + x] = 255.toByte()
                        }
                    }
                }
            }

            // Check ring color spread AND mean RGB chroma for heterogeneous backgrounds on !balloonDetected:
            // Color portrait/scenery backgrounds keep the strict 42% cap (zero face/nose/hair blur), while
            // monochrome B&W manga bold display lettering (low chroma) allows up to 68% stroke erasure.
            var ringMeanChroma = 0.0
            val isHeterogeneousArtRing = !block.balloonDetected && !isUniformLightBlock && run {
                var sumL = 0.0
                var sumR = 0.0
                var sumG = 0.0
                var sumB = 0.0
                var sumC = 0.0
                var count = 0
                for (x in 0 until pw step 2) {
                    for (y in intArrayOf(1, ph - 2)) {
                        val px = rawPixels[y * pw + x]
                        val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                        sumR += r; sumG += g; sumB += b
                        sumC += (maxOf(r, g, b) - minOf(r, g, b))
                        sumL += (r * 299 + g * 587 + b * 114) / 1000.0
                        count++
                    }
                }
                for (y in 0 until ph step 2) {
                    for (x in intArrayOf(1, pw - 2)) {
                        val px = rawPixels[y * pw + x]
                        val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                        sumR += r; sumG += g; sumB += b
                        sumC += (maxOf(r, g, b) - minOf(r, g, b))
                        sumL += (r * 299 + g * 587 + b * 114) / 1000.0
                        count++
                    }
                }
                if (count < 4) return@run false
                ringMeanChroma = sumC / count
                val mL = sumL / count; val mR = sumR / count; val mG = sumG / count; val mB = sumB / count
                var vSum = 0.0
                for (x in 0 until pw step 2) {
                    for (y in intArrayOf(1, ph - 2)) {
                        val px = rawPixels[y * pw + x]
                        val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                        val l = (r * 299 + g * 587 + b * 114) / 1000.0
                        val dl = l - mL; val dr = r - mR; val dg = g - mG; val db = b - mB
                        vSum += dl * dl * 0.5 + (dr * dr + dg * dg + db * db) * 0.166
                    }
                }
                kotlin.math.sqrt(vSum / (count / 2.0).coerceAtLeast(1.0)) >= 32.0
            }

            var detectedBrightInk = false
            var detectedDarkInkStroke = false
            // Refine complex multi-toned scenery/speedline backgrounds: when > 34% of a floating non-balloon
            // patch is flagged OR when the outer ring is heterogeneous (portrait face/hair/background),
            // restrict the mask strictly to compact foreground glyph ink strokes instead of scenery/skin.
            val coarseRatio = maskBytes.count { it != 0.toByte() } / (pw * ph).toFloat().coerceAtLeast(1f)
            if (!block.balloonDetected && (!allRegionsUniformLight || coarseRatio > 0.65f) && (coarseRatio > 0.34f || isHeterogeneousArtRing)) {
                var darkInkCount = 0
                var brightInkCount = 0
                val ringMaxLuma = maxOf(ringLuma, 36)
                val brightFloor = maxOf(138, ringMaxLuma + 52).coerceAtMost(212)
                var adaptiveBrightCount = 0
                for (r in allRegions) {
                    val rl = ((r.x * scaleX).roundToInt() - left + padL).coerceIn(marginL, pw - marginR)
                    val rt = ((r.y * scaleY).roundToInt() - top + padT).coerceIn(marginT, ph - marginB)
                    val rr = (((r.x + r.width) * scaleX).roundToInt() - left + padL).coerceIn(rl, pw - marginR)
                    val rb = (((r.y + r.height) * scaleY).roundToInt() - top + padT).coerceIn(rt, ph - marginB)
                    for (y in rt until rb) {
                        val rowOff = y * pw
                        for (x in rl until rr) {
                            val px = rawPixels[rowOff + x]
                            val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
                            val lum = (pr * 299 + pg * 587 + pb * 114) / 1000
                            val chroma = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
                            // Chroma-aware dark lettering isolation: excludes colored helmets, hair, and skin tones.
                            if (lum < 84 && chroma <= 42) darkInkCount++
                            if (lum > 218) brightInkCount++
                            if (lum >= brightFloor) adaptiveBrightCount++
                        }
                    }
                }
                val preferBrightInk = (
                    brightInkCount in 16..((pw * ph * 0.44f).toInt()) ||
                        (ringLuma < 90 && adaptiveBrightCount in 16..((pw * ph * 0.48f).toInt()))
                    ) &&
                    (
                        block.foregroundColor == Color.WHITE ||
                            darkInkCount > (pw * ph * 0.28f).toInt() ||
                            maxOf(brightInkCount, adaptiveBrightCount) >= darkInkCount * 0.40f
                        )
                detectedBrightInk = preferBrightInk
                val preferDarkInk = !preferBrightInk && darkInkCount in 16..((pw * ph * 0.48f).toInt())
                detectedDarkInkStroke = preferDarkInk
                val activeBrightCutoff = if (brightInkCount >= 16) 205 else brightFloor
                if (preferBrightInk || preferDarkInk) {
                    java.util.Arrays.fill(maskBytes, 0.toByte())
                    for (r in allRegions) {
                        val rl = ((r.x * scaleX).roundToInt() - left + padL - 1).coerceIn(marginL, pw - marginR)
                        val rt = ((r.y * scaleY).roundToInt() - top + padT - 1).coerceIn(marginT, ph - marginB)
                        val rr = (((r.x + r.width) * scaleX).roundToInt() - left + padL + 1).coerceIn(rl, pw - marginR)
                        val rb = (((r.y + r.height) * scaleY).roundToInt() - top + padT + 1).coerceIn(rt, ph - marginB)
                        for (y in rt until rb) {
                            val rowOff = y * pw
                            for (x in rl until rr) {
                                val absX = left + (x - padL)
                                val absY = top + (y - padT)
                                if (absX in 0 until pageBitmap.width && absY in 0 until pageBitmap.height &&
                                    untranslatedRects.any { absX in it.left until it.right && absY in it.top until it.bottom }
                                ) {
                                    continue
                                }
                                val px = rawPixels[rowOff + x]
                                val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
                                val lum = (pr * 299 + pg * 587 + pb * 114) / 1000
                                val chroma = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
                                if ((preferBrightInk && lum >= activeBrightCutoff) || (preferDarkInk && lum < 84 && chroma <= 42)) {
                                    maskBytes[rowOff + x] = 255.toByte()
                                }
                            }
                        }
                    }
                    // For white outlined text over scenery (e.g. IMPOSSÍVEL / LAND / MOVE FASTER OR), expand dark
                    // outline halo cleanup radius to +/- 5px and lift max luminance for JPEG-compressed outlines.
                    if (preferBrightInk) {
                        val outlineMaxLum = minOf(92, (ringLuma * 0.62f).roundToInt().coerceAtLeast(24))
                        val brightSnapshot = maskBytes.copyOf()
                        for (y in marginT until ph - marginB) {
                            val rowOff = y * pw
                            for (x in marginL until pw - marginR) {
                                if (brightSnapshot[rowOff + x] != 0.toByte()) continue
                                val px = rawPixels[rowOff + x]
                                val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                                if (lum >= outlineMaxLum) continue
                                var nearBright = false
                                val y0 = maxOf(0, y - 5)
                                val y1 = minOf(ph - 1, y + 5)
                                val x0 = maxOf(0, x - 5)
                                val x1 = minOf(pw - 1, x + 5)
                                for (ny in y0..y1) {
                                    val nOff = ny * pw
                                    for (nx in x0..x1) {
                                        if (brightSnapshot[nOff + nx] != 0.toByte()) {
                                            nearBright = true
                                            break
                                        }
                                    }
                                    if (nearBright) break
                                }
                                if (nearBright) {
                                    maskBytes[rowOff + x] = 255.toByte()
                                }
                            }
                        }
                    } else if (preferDarkInk) {
                        // Symmetric bright-outline halo cleanup for dark-fill SFX with white outlines (e.g. GLANCE)
                        val haloMinLum = maxOf(212, ringLuma + 28).coerceAtMost(246)
                        val darkSnapshot = maskBytes.copyOf()
                        for (y in marginT until ph - marginB) {
                            val rowOff = y * pw
                            for (x in marginL until pw - marginR) {
                                if (darkSnapshot[rowOff + x] != 0.toByte()) continue
                                val px = rawPixels[rowOff + x]
                                val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
                                val lum = (pr * 299 + pg * 587 + pb * 114) / 1000
                                val chroma = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
                                if (lum < haloMinLum || chroma > 36) continue
                                var nearDark = false
                                val y0 = maxOf(0, y - 4)
                                val y1 = minOf(ph - 1, y + 4)
                                val x0 = maxOf(0, x - 4)
                                val x1 = minOf(pw - 1, x + 4)
                                for (ny in y0..y1) {
                                    val nOff = ny * pw
                                    for (nx in x0..x1) {
                                        if (darkSnapshot[nOff + nx] != 0.toByte()) {
                                            nearDark = true
                                            break
                                        }
                                    }
                                    if (nearDark) break
                                }
                                if (nearDark) {
                                    maskBytes[rowOff + x] = 255.toByte()
                                }
                            }
                        }
                        // Clean dark-gray anti-alias fringe around bold dark display titles on monochrome light/mid backgrounds
                        if (ringLuma >= 120 && ringMeanChroma <= 18.0) {
                            val aaMaxLum = minOf(132, ringLuma - 20)
                            for (y in marginT until ph - marginB) {
                                val rowOff = y * pw
                                for (x in marginL until pw - marginR) {
                                    if (darkSnapshot[rowOff + x] != 0.toByte() || maskBytes[rowOff + x] != 0.toByte()) continue
                                    val px = rawPixels[rowOff + x]
                                    val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
                                    val lum = (pr * 299 + pg * 587 + pb * 114) / 1000
                                    val chroma = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
                                    if (lum >= aaMaxLum || chroma > 36) continue
                                    var nearDarkAa = false
                                    val y0 = maxOf(0, y - 2)
                                    val y1 = minOf(ph - 1, y + 2)
                                    val x0 = maxOf(0, x - 2)
                                    val x1 = minOf(pw - 1, x + 2)
                                    for (ny in y0..y1) {
                                        val nOff = ny * pw
                                        for (nx in x0..x1) {
                                            if (darkSnapshot[nOff + nx] != 0.toByte()) {
                                                nearDarkAa = true
                                                break
                                            }
                                        }
                                        if (nearDarkAa) break
                                    }
                                    if (nearDarkAa) {
                                        maskBytes[rowOff + x] = 255.toByte()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Connected-component stroke filter: strip long border-spanning speed-lines and frame edges
            // so radial backgrounds (e.g. p024/p025) are not smeared into flat blobs alongside glyphs.
            maskMat.put(0, 0, maskBytes)
            filterOutBackgroundLineComponents(
                maskMat = maskMat,
                maskBytes = maskBytes,
                pw = pw,
                ph = ph,
                symH = symHRaw,
            )

            // Safety valve: abort destructive inpainting when mask covers too much of a floating non-balloon
            // patch (strict 42% cap on colored portrait/art backgrounds so noses/hair stay 100% intact;
            // up to 68% on monochrome B&W manga bold display lettering so black letters erase cleanly).
            val activeCount = maskBytes.count { it != 0.toByte() }
            val maxRatio = when {
                !isHeterogeneousArtRing -> 0.78f
                detectedBrightInk -> 0.66f
                detectedDarkInkStroke -> 0.62f
                ringMeanChroma <= 14.0 -> 0.68f
                else -> 0.42f
            }
            if (!block.balloonDetected && activeCount > pw * ph * maxRatio && pw * ph > 600) {
                return null
            }

            // On heterogeneous art, if no compact glyph strokes could be isolated, preserve original art cleanly.
            if (activeCount == 0 && isHeterogeneousArtRing) {
                return null
            }

            // Ensure sufficient coverage even on ultra-faint glyphs; if sparse, fallback to mild box core
            if (activeCount == 0) {
                for (r in sources) {
                    val rl = ((r.x * scaleX).roundToInt() - left + padL).coerceIn(marginL, pw - marginR)
                    val rt = ((r.y * scaleY).roundToInt() - top + padT).coerceIn(marginT, ph - marginB)
                    val rr = (((r.x + r.width) * scaleX).roundToInt() - left + padL).coerceIn(rl, pw - marginR)
                    val rb = (((r.y + r.height) * scaleY).roundToInt() - top + padT).coerceIn(rt, ph - marginB)
                    for (y in rt until rb) {
                        for (x in rl until rr) {
                            maskBytes[y * pw + x] = 255.toByte()
                        }
                    }
                }
            }

            maskMat.put(0, 0, maskBytes)
            val isDiagonalLettering = !block.balloonDetected && abs(block.angle) >= 6f && ringMeanChroma <= 14.0
            val isRotatedDarkSfx = !block.balloonDetected && abs(block.angle) >= 6f && !detectedBrightInk
            val kernelSize = when {
                allRegionsUniformLight -> 7.0
                isDiagonalLettering || isRotatedDarkSfx -> 5.0
                !block.balloonDetected -> 3.0
                symHRaw < 22f -> 3.0
                else -> 5.0
            }
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kernelSize, kernelSize))
            try {
                Imgproc.dilate(maskMat, maskMat, kernel)
            } finally {
                kernel.release()
            }
            // Clip dilated cleanup strictly inside detected balloon bounds so borders & curved dividers stay crisp
            val clearedMask = ByteArray(pw * ph)
            maskMat.get(0, 0, clearedMask)
            if (balloonGuard != null) {
                for (y in 0 until ph) {
                    val rowOff = y * pw
                    if (y < minRelY || y >= maxRelY) {
                        java.util.Arrays.fill(clearedMask, rowOff, rowOff + pw, 0.toByte())
                    } else {
                        for (x in 0 until minRelX) clearedMask[rowOff + x] = 0
                        for (x in maxRelX until pw) clearedMask[rowOff + x] = 0
                    }
                }
            }
            if (!touchesEdgeT) {
                for (x in 0 until pw) {
                    for (b in 0 until minOf(borderMargin, ph)) clearedMask[b * pw + x] = 0
                }
            }
            if (!touchesEdgeB) {
                for (x in 0 until pw) {
                    for (b in 0 until minOf(borderMargin, ph)) clearedMask[(ph - 1 - b) * pw + x] = 0
                }
            }
            if (!touchesEdgeL) {
                for (y in 0 until ph) {
                    for (b in 0 until minOf(borderMargin, pw)) clearedMask[y * pw + b] = 0
                }
            }
            if (!touchesEdgeR) {
                for (y in 0 until ph) {
                    for (b in 0 until minOf(borderMargin, pw)) clearedMask[y * pw + (pw - 1 - b)] = 0
                }
            }
            // Protect structural balloon outlines (dark stroke around light bubble / light stroke around dark bubble)
            // so Telea never blurs or punches holes in comic speech-balloon borders or double-balloon dividers.
            if (block.balloonDetected) {
                BalloonBorderProtector.subtractStructuralBalloonBorder(
                    rawPixels = rawPixels,
                    maskBytes = clearedMask,
                    width = pw,
                    height = ph,
                    isLightBubble = ringLuma >= 140,
                    ringLuma = ringLuma,
                )
            }
            maskMat.put(0, 0, clearedMask)

            val outPixels = IntArray(pw * ph)
            val outBmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            try {
                // Uniform-balloon fast path: skip OpenCV Telea completely when background ring is flat white/black.
                // Never paint a flat white box over large non-balloon artwork or SFX (preserve speedlines/art behind e.g. TERRA).
                val allowFlatFill = block.balloonDetected ||
                    (block.regionType != TranslationBlock.REGION_TYPE_SFX && (rawPw.toLong() * rawPh.toLong()) <= (pageW * pageH * 0.03f).toLong())
                if (allRegionsUniformLight && isKnownLightBubble && allowFlatFill) {
                    System.arraycopy(rawPixels, 0, outPixels, 0, rawPixels.size)
                    for (i in clearedMask.indices) {
                        if (clearedMask[i] != 0.toByte()) {
                            outPixels[i] = blockRingBg
                        }
                    }
                } else if (block.balloonDetected && allowFlatFill && ringLuma < 52 && !isHeterogeneousArtRing) {
                    // Clean uniform dark-balloon fast path: skip OpenCV Telea PDE on solid black balloons
                    System.arraycopy(rawPixels, 0, outPixels, 0, rawPixels.size)
                    for (i in clearedMask.indices) {
                        if (clearedMask[i] != 0.toByte()) {
                            outPixels[i] = blockRingBg
                        }
                    }
                } else {
                    val inpaintMethod = if (allRegionsUniformLight) {
                        Photo.INPAINT_TELEA
                    } else {
                        chooseInpaintMethod(rawPixels, clearedMask, pw, ph)
                    }
                    val teleaRadius = when {
                        allRegionsUniformLight -> 7.0
                        isDiagonalLettering || isRotatedDarkSfx -> (symHRaw * 0.16).coerceIn(3.2, 5.4)
                        !block.balloonDetected -> (symHRaw * 0.10).coerceIn(2.0, 3.6)
                        else -> (symHRaw * 0.14).coerceIn(2.5, 6.0)
                    }
                    Utils.bitmapToMat(subBmp, srcRgba)
                    Imgproc.cvtColor(srcRgba, srcBgr, Imgproc.COLOR_RGBA2BGR)
                    Photo.inpaint(srcBgr, maskMat, dstBgr, teleaRadius, inpaintMethod)
                    val outRgba = Mat()
                    try {
                        Imgproc.cvtColor(dstBgr, outRgba, Imgproc.COLOR_BGR2RGBA)
                        Utils.matToBitmap(outRgba, outBmp)
                        outBmp.getPixels(outPixels, 0, pw, 0, 0, pw, ph)
                    } finally {
                        outRgba.release()
                    }
                    val clearedMaskRatio = clearedMask.count { it != 0.toByte() } / (pw * ph).toFloat().coerceAtLeast(1f)
                    if (isHeterogeneousArtRing && ringMeanChroma > 14.0 && clearedMaskRatio > 0.55f) {
                        BalloonBorderProtector.clampPostInpaintArtDrift(
                            rawPixels = rawPixels,
                            outPixels = outPixels,
                            maskBytes = clearedMask,
                            width = pw,
                            height = ph,
                        )
                    }
                }
                // Feather 1px boundary ring slightly so inpainted colored/gradient patches blend
                // smoothly into surrounding untouched artwork without hard pixel steps.
                var lumSum = 0L
                var lumCount = 0
                var bgLumSum = 0L
                var bgLumCount = 0
                for (y in 0 until ph) {
                    val rowOff = y * pw
                    for (x in 0 until pw) {
                        val i = rowOff + x
                        val px = outPixels[i]
                        val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                        if (clearedMask[i] == 0.toByte()) {
                            bgLumSum += lum
                            bgLumCount++
                            outPixels[i] = Color.TRANSPARENT
                        } else {
                            lumSum += lum
                            lumCount++
                            val onEdge = (x > 0 && clearedMask[i - 1] == 0.toByte()) ||
                                (x + 1 < pw && clearedMask[i + 1] == 0.toByte()) ||
                                (y > 0 && clearedMask[i - pw] == 0.toByte()) ||
                                (y + 1 < ph && clearedMask[i + pw] == 0.toByte())
                            if (onEdge) {
                                val r = (px ushr 16) and 0xFF
                                val g = (px ushr 8) and 0xFF
                                val b = px and 0xFF
                                val orig = rawPixels[i]
                                val mr = (r * 3 + Color.red(orig)) / 4
                                val mg = (g * 3 + Color.green(orig)) / 4
                                val mb = (b * 3 + Color.blue(orig)) / 4
                                outPixels[i] = (0xE0 shl 24) or (mr shl 16) or (mg shl 8) or mb
                            }
                        }
                    }
                }
                outBmp.setPixels(outPixels, 0, pw, 0, 0, pw, ph)
                // Base foreground polarity on the inpainted bubble interior rather than
                // dark surrounding artwork so pastel/cream gradient bubbles keep black ink.
                val surfaceLum = when {
                    lumCount > 0 -> lumSum / lumCount
                    bgLumCount > 0 -> bgLumSum / bgLumCount
                    else -> 255L
                }
                if (!block.balloonDetected || block.backgroundColor == null) {
                    // Never place white foreground text on bright white or pale pastel backgrounds.
                    val useLightFg = surfaceLum < 155 && (detectedBrightInk || surfaceLum < 140)
                    block.foregroundColor = if (useLightFg) Color.WHITE else Color.BLACK
                    if (block.outlineColor == null || block.outlineColor == block.foregroundColor) {
                        block.outlineColor = if (useLightFg) Color.BLACK else Color.WHITE
                    }
                } else if (block.foregroundColor == null) {
                    block.foregroundColor = if (surfaceLum < 128) Color.WHITE else Color.BLACK
                }

                val finalBmp = if (padL > 0 || padT > 0 || padR > 0 || padB > 0) {
                    Bitmap.createBitmap(outBmp, padL, padT, rawPw, rawPh)
                } else {
                    outBmp
                }
                val baos = ByteArrayOutputStream()
                val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    Bitmap.CompressFormat.PNG
                }
                try {
                    finalBmp.compress(format, 100, baos)
                } finally {
                    if (finalBmp !== outBmp) finalBmp.recycle()
                }
                val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                val patchRegion = TranslationRegion(
                    x = left / scaleX,
                    y = top / scaleY,
                    width = rawPw / scaleX,
                    height = rawPh / scaleY,
                )
                return base64 to patchRegion
            } finally {
                outBmp.recycle()
            }
        } finally {
            subBmp.recycle()
            maskMat.release()
            srcRgba.release()
            srcBgr.release()
            dstBgr.release()
        }
    }

    private fun estimateRingMedianColor(pixels: IntArray, w: Int, h: Int, l: Int, t: Int, r: Int, b: Int): Int {
        val rs = ArrayList<Int>(64)
        val gs = ArrayList<Int>(64)
        val bs = ArrayList<Int>(64)
        val rx0 = (l - 2).coerceIn(0, w - 1)
        val rx1 = (r + 2).coerceIn(0, w - 1)
        val ry0 = (t - 2).coerceIn(0, h - 1)
        val ry1 = (b + 2).coerceIn(0, h - 1)
        fun sample(x: Int, y: Int) {
            val px = pixels[y * w + x]
            rs += Color.red(px)
            gs += Color.green(px)
            bs += Color.blue(px)
        }
        val stepX = maxOf(1, (rx1 - rx0) / 12)
        val stepY = maxOf(1, (ry1 - ry0) / 12)
        for (x in rx0..rx1 step stepX) {
            sample(x, ry0)
            sample(x, ry1)
        }
        for (y in ry0..ry1 step stepY) {
            sample(rx0, y)
            sample(rx1, y)
        }
        if (rs.isEmpty()) return Color.WHITE
        rs.sort(); gs.sort(); bs.sort()
        return Color.rgb(rs[rs.size / 2], gs[gs.size / 2], bs[bs.size / 2])
    }

    private fun isUniformLightRing(
        pixels: IntArray,
        w: Int,
        h: Int,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
        bg: Int,
        minMatchPct: Int = 72,
    ): Boolean {
        val bgLuma = (Color.red(bg) * 299 + Color.green(bg) * 587 + Color.blue(bg) * 114) / 1000
        if (bgLuma < 210) return false
        val rx0 = (l - 2).coerceIn(0, w - 1)
        val rx1 = (r + 2).coerceIn(0, w - 1)
        val ry0 = (t - 2).coerceIn(0, h - 1)
        val ry1 = (b + 2).coerceIn(0, h - 1)
        val stepX = maxOf(1, (rx1 - rx0) / 12)
        val stepY = maxOf(1, (ry1 - ry0) / 12)
        var total = 0
        var matching = 0
        fun check(x: Int, y: Int) {
            total++
            if (colorDiff(pixels[y * w + x], bg) <= 22) matching++
        }
        for (x in rx0..rx1 step stepX) {
            check(x, ry0)
            check(x, ry1)
        }
        for (y in ry0..ry1 step stepY) {
            check(rx0, y)
            check(rx1, y)
        }
        return total > 0 && matching * 100 >= total * minMatchPct
    }

    private fun estimatePercentileLuma(
        pixels: IntArray,
        w: Int,
        h: Int,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
        percentile: Int,
    ): Int {
        val x0 = l.coerceIn(0, w - 1)
        val x1 = r.coerceIn(x0 + 1, w)
        val y0 = t.coerceIn(0, h - 1)
        val y1 = b.coerceIn(y0 + 1, h)
        val stepX = maxOf(1, (x1 - x0) / 24)
        val stepY = maxOf(1, (y1 - y0) / 16)
        val lumas = ArrayList<Int>(400)
        for (y in y0 until y1 step stepY) {
            val rowOff = y * w
            for (x in x0 until x1 step stepX) {
                val px = pixels[rowOff + x]
                lumas += (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
            }
        }
        if (lumas.isEmpty()) return 255
        lumas.sort()
        val idx = ((lumas.size - 1) * percentile / 100).coerceIn(0, lumas.size - 1)
        return lumas[idx]
    }

    private fun filterOutBackgroundLineComponents(
        maskMat: Mat,
        maskBytes: ByteArray,
        pw: Int,
        ph: Int,
        symH: Float,
    ) {
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        try {
            val nLabels = Imgproc.connectedComponentsWithStats(maskMat, labels, stats, centroids)
            if (nLabels <= 2) return
            val rejected = BooleanArray(nLabels)
            var keptCount = 0
            for (lbl in 1 until nLabels) {
                val cw = stats.get(lbl, Imgproc.CC_STAT_WIDTH)[0]
                val ch = stats.get(lbl, Imgproc.CC_STAT_HEIGHT)[0]
                val cx = stats.get(lbl, Imgproc.CC_STAT_LEFT)[0]
                val cy = stats.get(lbl, Imgproc.CC_STAT_TOP)[0]
                val area = stats.get(lbl, Imgproc.CC_STAT_AREA)[0]
                val touchesLeft = cx <= 3.0
                val touchesRight = cx + cw >= pw - 3.0
                val touchesTop = cy <= 3.0
                val touchesBottom = cy + ch >= ph - 3.0
                val spansCropAcross = (touchesLeft && touchesRight) || (touchesTop && touchesBottom)
                val extremeLineAspect = maxOf(cw, ch) > symH * 3.8 &&
                    (area / (cw * ch).coerceAtLeast(1.0)) < 0.28
                if ((spansCropAcross && extremeLineAspect) || (spansCropAcross && minOf(cw, ch) <= 5.0)) {
                    rejected[lbl] = true
                } else {
                    keptCount++
                }
            }
            if (keptCount == 0 || rejected.none { it }) return
            val labelData = IntArray(pw * ph)
            labels.get(0, 0, labelData)
            for (i in maskBytes.indices) {
                val lbl = labelData[i]
                if (lbl in 1 until nLabels && rejected[lbl]) {
                    maskBytes[i] = 0
                }
            }
        } finally {
            labels.release()
            stats.release()
            centroids.release()
        }
    }

    /**
     * Selects Navier-Stokes (`INPAINT_NS`) when untouched context pixels form smooth colored/luma
     * gradients (low high-frequency step density), and Telea (`INPAINT_TELEA`) when sharp edges or
     * textures dominate.
     */
    private fun chooseInpaintMethod(
        rawPixels: IntArray,
        clearedMask: ByteArray,
        pw: Int,
        ph: Int,
    ): Int {
        var edgeHits = 0
        var bgSamples = 0
        for (y in 0 until ph) {
            val rowOff = y * pw
            for (x in 1 until pw) {
                val i = rowOff + x
                if (clearedMask[i] != 0.toByte() || clearedMask[i - 1] != 0.toByte()) continue
                val cur = rawPixels[i]
                val prev = rawPixels[i - 1]
                val diff = abs(Color.red(cur) - Color.red(prev)) +
                    abs(Color.green(cur) - Color.green(prev)) +
                    abs(Color.blue(cur) - Color.blue(prev))
                bgSamples++
                if (diff > 48) edgeHits++
            }
        }
        val edgeRatio = if (bgSamples > 0) edgeHits.toFloat() / bgSamples else 0.5f
        return if (edgeRatio < 0.08f) Photo.INPAINT_NS else Photo.INPAINT_TELEA
    }

    private fun colorDiff(a: Int, b: Int): Int {
        return abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))
    }
}
