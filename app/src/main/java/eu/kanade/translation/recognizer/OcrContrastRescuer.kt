package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Adaptive crop-level contrast normalization, local tile contrast equalization, small-text
 * 2x unsharp upscaling, deskewing, and dark-bubble polarity inversion for [MegaOcrEngine].
 * Runs selectively on low-confidence, small-glyph, tilted, or zero-block regions so clean pages
 * incur zero overhead while hard scenes (dark bubbles, colored gradients, tilted SFX, small fonts)
 * gain high recognition accuracy.
 */
internal object OcrContrastRescuer {

    data class EnhancedVariant(
        val tag: String,
        val bitmap: Bitmap,
        val scaleFactor: Float = 1f,
    )

    data class LuminanceStats(
        val meanLum: Float,
        val stdDev: Float,
        val p5: Int,
        val p95: Int,
        val darkBubble: Boolean,
        val lowContrast: Boolean,
    ) {
        val needsRescue: Boolean get() = darkBubble || lowContrast
    }

    internal const val DARK_BUBBLE_MEAN_LUM = 108f
    internal const val LOW_CONTRAST_STDDEV = 38f
    internal const val LOW_CONTRAST_SPAN = 90

    fun computeLuminanceStats(pixels: IntArray): LuminanceStats {
        if (pixels.isEmpty()) {
            return LuminanceStats(255f, 0f, 255, 255, darkBubble = false, lowContrast = false)
        }
        val hist = IntArray(256)
        var sum = 0.0
        var sumSq = 0.0
        for (px in pixels) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val lum = ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
            hist[lum]++
            sum += lum
            sumSq += lum.toDouble() * lum.toDouble()
        }
        val n = pixels.size.toDouble()
        val mean = (sum / n).toFloat()
        val variance = ((sumSq / n) - (mean * mean)).coerceAtLeast(0.0)
        val stdDev = sqrt(variance).toFloat()

        val p5Target = (pixels.size * 0.05).toInt()
        val p95Target = (pixels.size * 0.95).toInt()
        var accum = 0
        var p5 = 0
        var p95 = 255
        var foundP5 = false
        for (i in 0..255) {
            accum += hist[i]
            if (!foundP5 && accum >= p5Target) {
                p5 = i
                foundP5 = true
            }
            if (accum >= p95Target) {
                p95 = i
                break
            }
        }
        val darkBubble = mean < DARK_BUBBLE_MEAN_LUM && (p95 - p5) >= 24
        val lowContrast = !darkBubble && (stdDev < LOW_CONTRAST_STDDEV || (p95 - p5) < LOW_CONTRAST_SPAN) && (p95 - p5) >= 12
        return LuminanceStats(
            meanLum = mean,
            stdDev = stdDev,
            p5 = p5,
            p95 = p95,
            darkBubble = darkBubble,
            lowContrast = lowContrast,
        )
    }

    /**
     * Produces contrast-enhanced / polarity-inverted ARGB pixels for dark or low-contrast crops,
     * or returns `null` when the crop already has healthy light-bubble contrast.
     */
    fun enhancePixelsForOcr(pixels: IntArray): IntArray? {
        val stats = computeLuminanceStats(pixels)
        if (!stats.needsRescue) return null
        val lo = stats.p5
        val hi = stats.p95
        val span = (hi - lo).coerceAtLeast(16)
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val lum = ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
            val stretched = (((lum - lo) * 255f) / span).roundToInt().coerceIn(0, 255)
            val finalVal = if (stats.darkBubble) {
                255 - stretched
            } else {
                // Mild gamma push away from mid-gray for low-contrast tinted narration boxes
                when {
                    stretched < 110 -> (stretched * 0.78f).roundToInt().coerceIn(0, 255)
                    stretched > 165 -> (255 - ((255 - stretched) * 0.78f)).roundToInt().coerceIn(0, 255)
                    else -> stretched
                }
            }
            out[i] = (0xFF shl 24) or (finalVal shl 16) or (finalVal shl 8) or finalVal
        }
        return out
    }

    fun enhanceBitmapCropIfNeeded(crop: Bitmap): Bitmap? {
        val w = crop.width
        val h = crop.height
        if (w < 8 || h < 8) return null
        val pixels = IntArray(w * h)
        crop.getPixels(pixels, 0, w, 0, 0, w, h)
        val enhanced = enhancePixelsForOcr(pixels) ?: return null
        return Bitmap.createBitmap(enhanced, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Generates targeted enhanced variants for hard crops (upscaled + sharpened for tiny fonts,
     * deskewed for tilted SFX/bubbles, local tile contrast stretched + polarity-inverted for dark or
     * gradient backgrounds). Caller must recycle every returned [EnhancedVariant.bitmap].
     */
    fun generateAdaptiveRescueVariants(
        crop: Bitmap,
        symbolHeight: Float,
        angleDeg: Float,
        allowHeavyProbes: Boolean,
        forceEmptyPageRescue: Boolean = false,
    ): List<EnhancedVariant> {
        val w = crop.width
        val h = crop.height
        if (w < 8 || h < 8) return emptyList()

        val variants = ArrayList<EnhancedVariant>(3)
        val workingBase = if (abs(angleDeg) in 5f..38f) {
            deskewCrop(crop, -angleDeg)
        } else {
            null
        }
        val activeSrc = workingBase ?: crop
        val aw = activeSrc.width
        val ah = activeSrc.height
        val activePixels = IntArray(aw * ah)
        activeSrc.getPixels(activePixels, 0, aw, 0, 0, aw, ah)
        val stats = computeLuminanceStats(activePixels)

        // Variant 1: 2x sharpened upscale when glyphs are tiny (< 15.5px), crop is small, or page came back empty
        val maxUpscaleSide = if (forceEmptyPageRescue) 760 else 720
        val needsUpscale = (forceEmptyPageRescue || symbolHeight in 1f..15.5f || min(aw, ah) < 44) && max(aw, ah) <= maxUpscaleSide
        if (needsUpscale) {
            val baseScaled = if (stats.needsRescue) {
                enhancePixelsLocallyOrGlobal(activePixels, aw, ah, stats)?.let {
                    Bitmap.createBitmap(it, aw, ah, Bitmap.Config.ARGB_8888)
                }
            } else {
                null
            }
            val srcForScale = baseScaled ?: activeSrc
            val up = upscaleAndSharpen(srcForScale, 2)
            baseScaled?.recycle()
            if (up != null) {
                variants += EnhancedVariant("mega_upscale_sharp", up, scaleFactor = 2f)
            }
        }

        // Variant 2: Adaptive contrast / local tile normalization + dark-bubble polarity inversion
        if (stats.needsRescue) {
            val enhancedPx = enhancePixelsLocallyOrGlobal(activePixels, aw, ah, stats)
            if (enhancedPx != null) {
                variants += EnhancedVariant(
                    if (stats.darkBubble) "mega_dark_invert" else "mega_local_contrast",
                    Bitmap.createBitmap(enhancedPx, aw, ah, Bitmap.Config.ARGB_8888),
                    scaleFactor = 1f,
                )
            }
        } else if (workingBase != null && !needsUpscale) {
            // Standalone deskewed variant when original lighting was good but angle hurt recognition
            variants += EnhancedVariant(
                "mega_deskew",
                workingBase.copy(Bitmap.Config.ARGB_8888, false),
                scaleFactor = 1f,
            )
        }

        // Variant 3 (high/mid tier heavy probe or empty-page rescue): polarity-invert bright text over dark/gradient scenery
        if ((forceEmptyPageRescue && !stats.darkBubble) || (allowHeavyProbes && !stats.darkBubble && stats.meanLum < 156f && (stats.p95 - stats.p5) >= 64)) {
            val invertedPx = enhanceInvertedBrightInk(activePixels, stats)
            variants += EnhancedVariant(
                "mega_bright_ink_invert",
                Bitmap.createBitmap(invertedPx, aw, ah, Bitmap.Config.ARGB_8888),
                scaleFactor = 1f,
            )
        }

        workingBase?.recycle()
        return variants
    }

    internal fun enhancePixelsLocallyOrGlobal(
        pixels: IntArray,
        w: Int,
        h: Int,
        stats: LuminanceStats = computeLuminanceStats(pixels),
    ): IntArray? {
        if (!stats.needsRescue) return null
        if (stats.darkBubble || w < 48 || h < 48) {
            return enhancePixelsForOcr(pixels)
        }
        // 3x3 overlapping tile local range normalization handles gradient boxes without blowing out highlights
        val out = IntArray(pixels.size)
        val cols = 3
        val rows = 3
        val cellW = max(8, w / cols)
        val cellH = max(8, h / rows)
        val tileLo = IntArray(cols * rows)
        val tileHi = IntArray(cols * rows)
        for (ty in 0 until rows) {
            val y0 = (ty * cellH).coerceIn(0, h - 1)
            val y1 = if (ty == rows - 1) h else min(h, (ty + 1) * cellH)
            for (tx in 0 until cols) {
                val x0 = (tx * cellW).coerceIn(0, w - 1)
                val x1 = if (tx == cols - 1) w else min(w, (tx + 1) * cellW)
                var lo = 255
                var hi = 0
                for (y in y0 until y1) {
                    val off = y * w
                    for (x in x0 until x1) {
                        val lum = lumOf(pixels[off + x])
                        if (lum < lo) lo = lum
                        if (lum > hi) hi = lum
                    }
                }
                if (hi - lo < 22) {
                    // Uniform local tile without local ink contrast: anchor lo below hi so
                    // bright background gradients stay bright white (~235..255) instead of darkening to gray.
                    lo = min(lo - 40, stats.p5).coerceAtLeast(0)
                    hi = max(lo + 20, hi)
                }
                tileLo[ty * cols + tx] = lo
                tileHi[ty * cols + tx] = max(lo + 20, hi)
            }
        }
        for (y in 0 until h) {
            val ty = ((y * rows) / h).coerceIn(0, rows - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val tx = ((x * cols) / w).coerceIn(0, cols - 1)
                val tid = ty * cols + tx
                val lo = tileLo[tid]
                val hi = tileHi[tid]
                val span = (hi - lo).coerceAtLeast(20)
                val lum = lumOf(pixels[rowOff + x])
                val stretched = (((lum - lo) * 255f) / span).roundToInt().coerceIn(0, 255)
                val midThreshold = 135
                val boosted = when {
                    stretched < 95 -> (stretched * 0.45f).roundToInt().coerceIn(0, 255)
                    stretched >= midThreshold -> 255 - (((255 - stretched) * 0.35f).roundToInt().coerceIn(0, 255))
                    else -> stretched
                }
                out[rowOff + x] = (0xFF shl 24) or (boosted shl 16) or (boosted shl 8) or boosted
            }
        }
        return out
    }

    private fun enhanceInvertedBrightInk(pixels: IntArray, stats: LuminanceStats): IntArray {
        val lo = stats.p5
        val span = (stats.p95 - lo).coerceAtLeast(20)
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val lum = ((px ushr 16 and 0xFF) * 299 + (px ushr 8 and 0xFF) * 587 + (px and 0xFF) * 114) / 1000
            val stretched = (((lum - lo) * 255f) / span).roundToInt().coerceIn(0, 255)
            val inv = 255 - stretched
            out[i] = (0xFF shl 24) or (inv shl 16) or (inv shl 8) or inv
        }
        return out
    }

    private fun deskewCrop(src: Bitmap, angleDeg: Float): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 12 || h < 12) return null
        val c00 = src.getPixel(0, 0)
        val c11 = src.getPixel(w - 1, h - 1)
        val bg = Color.rgb(
            (Color.red(c00) + Color.red(c11)) / 2,
            (Color.green(c00) + Color.green(c11)) / 2,
            (Color.blue(c00) + Color.blue(c11)) / 2,
        )
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(bg)
        val m = Matrix().apply { postRotate(angleDeg, w * 0.5f, h * 0.5f) }
        canvas.drawBitmap(src, m, null)
        return out
    }

    private fun upscaleAndSharpen(src: Bitmap, factor: Int): Bitmap? {
        val dstW = src.width * factor
        val dstH = src.height * factor
        if (dstW <= 0 || dstH <= 0 || dstW.toLong() * dstH.toLong() > 1_200_000L) return null
        val scaled = Bitmap.createScaledBitmap(src, dstW, dstH, true)
        val px = IntArray(dstW * dstH)
        scaled.getPixels(px, 0, dstW, 0, 0, dstW, dstH)
        val sharp = px.copyOf()
        for (y in 1 until dstH - 1) {
            val row = y * dstW
            for (x in 1 until dstW - 1) {
                val idx = row + x
                val c = lumOf(px[idx])
                val avg = (lumOf(px[idx - 1]) + lumOf(px[idx + 1]) + lumOf(px[idx - dstW]) + lumOf(px[idx + dstW])) / 4
                val v = (c + ((c - avg) * 0.65f).roundToInt()).coerceIn(0, 255)
                sharp[idx] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        scaled.setPixels(sharp, 0, dstW, 0, 0, dstW, dstH)
        return scaled
    }

    private fun lumOf(px: Int): Int =
        ((px ushr 16 and 0xFF) * 299 + (px ushr 8 and 0xFF) * 587 + (px and 0xFF) * 114) / 1000

    fun decodeBoundedCrop(
        image: OcrImage,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Bitmap? {
        if (right - left < 8 || bottom - top < 8) return null
        val regionDecoder = runCatching {
            image.openInputStream().use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(input)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(input, false)
                }
            }
        }.getOrNull()
        if (regionDecoder != null) {
            return try {
                val clamped = Rect(
                    left.coerceIn(0, max(0, regionDecoder.width - 2)),
                    top.coerceIn(0, max(0, regionDecoder.height - 2)),
                    right.coerceIn(1, regionDecoder.width),
                    bottom.coerceIn(1, regionDecoder.height),
                )
                if (clamped.width() < 8 || clamped.height() < 8) null
                else regionDecoder.decodeRegion(clamped, null)
            } finally {
                regionDecoder.recycle()
            }
        }
        val full = runCatching { image.openInputStream().use { BitmapFactory.decodeStream(it) } }.getOrNull()
            ?: return null
        return try {
            val l = left.coerceIn(0, max(0, full.width - 2))
            val t = top.coerceIn(0, max(0, full.height - 2))
            val r = right.coerceIn(l + 1, full.width)
            val b = bottom.coerceIn(t + 1, full.height)
            if (r - l < 8 || b - t < 8) null else Bitmap.createBitmap(full, l, t, r - l, b - t)
        } finally {
            full.recycle()
        }
    }

    /**
     * Converts bright ink on a dark or crimson-glow background into black strokes on a crisp
     * white background so Paddle/MLKit can recognize short shouted or boxed captions (e.g. "YES.",
     * "SHUT UP!", "BRING IT ON!").
     */
    fun invertBrightInkBitmap(crop: Bitmap): Bitmap? {
        val w = crop.width
        val h = crop.height
        if (w < 8 || h < 8) return null
        val pixels = IntArray(w * h)
        crop.getPixels(pixels, 0, w, 0, 0, w, h)
        val stats = computeLuminanceStats(pixels)
        if (stats.p95 - stats.p5 < 28) return null
        val inverted = enhanceInvertedBrightInk(pixels, stats)
        return Bitmap.createBitmap(inverted, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Fast downsampled spatial scan locating uncovered compact bright-ink clusters inside dark or
     * red-glow regions (e.g. white text in black narration boxes or crimson spike bubbles) when
     * full-page OCR already found normal white balloons elsewhere on the page.
     */
    fun findUncoveredBrightOnDarkRegions(
        image: OcrImage,
        pageWidth: Int,
        pageHeight: Int,
        coveredBlocks: List<OcrTextBlock>,
        maxRegions: Int = 3,
    ): List<Rect> {
        if (pageWidth < 160 || pageHeight < 160) return emptyList()
        val sample = if (pageWidth >= 900 || pageHeight >= 1800) 4 else 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val thumb = runCatching {
            image.openInputStream().use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return emptyList()
        return try {
            val sw = thumb.width
            val sh = thumb.height
            if (sw < 32 || sh < 32) return emptyList()
            val scaleX = sw / pageWidth.toFloat()
            val scaleY = sh / pageHeight.toFloat()
            val px = IntArray(sw * sh)
            thumb.getPixels(px, 0, sw, 0, 0, sw, sh)

            val cellSize = max(14, min(sw, sh) / 22)
            val cols = max(1, (sw + cellSize - 1) / cellSize)
            val rows = max(1, (sh + cellSize - 1) / cellSize)
            val active = BooleanArray(cols * rows)

            for (gy in 0 until rows) {
                val y0 = gy * cellSize
                val y1 = min(sh, y0 + cellSize)
                for (gx in 0 until cols) {
                    val x0 = gx * cellSize
                    val x1 = min(sw, x0 + cellSize)
                    val cxPage = ((x0 + x1) * 0.5f) / scaleX
                    val cyPage = ((y0 + y1) * 0.5f) / scaleY
                    val alreadyCovered = coveredBlocks.any { b ->
                        cxPage in (b.x - 6f)..(b.x + b.width + 6f) &&
                            cyPage in (b.y - 6f)..(b.y + b.height + 6f)
                    }
                    if (alreadyCovered) continue

                    var bright = 0
                    var dark = 0
                    var total = 0
                    var transitions = 0
                    for (y in y0 until y1) {
                        val rowOff = y * sw
                        var prevBright = false
                        for (x in x0 until x1) {
                            val p = px[rowOff + x]
                            val r = (p ushr 16) and 0xFF
                            val g = (p ushr 8) and 0xFF
                            val b = p and 0xFF
                            val lum = (r * 299 + g * 587 + b * 114) / 1000
                            val isBright = lum >= 192 || (r >= 205 && g >= 205 && b >= 205)
                            val isDarkOrGlow = lum <= 78 || (r in 55..205 && g <= 52 && b <= 52 && lum <= 105)
                            if (isBright) bright++ else if (isDarkOrGlow) dark++
                            if (x > x0 && isBright != prevBright) transitions++
                            prevBright = isBright
                            total++
                        }
                    }
                    if (total < 16) continue
                    val brightFrac = bright.toFloat() / total
                    val darkFrac = dark.toFloat() / total
                    if (brightFrac in 0.035f..0.62f && darkFrac >= 0.42f && transitions >= 6) {
                        active[gy * cols + gx] = true
                    }
                }
            }

            // Merge 8-connected active cells into tight clusters, then pad generously in page space.
            val visited = BooleanArray(cols * rows)
            val clusters = ArrayList<Rect>()
            val queue = IntArray(cols * rows)
            for (sy in 0 until rows) {
                for (sx in 0 until cols) {
                    val startIdx = sy * cols + sx
                    if (!active[startIdx] || visited[startIdx]) continue
                    var head = 0
                    var tail = 0
                    queue[tail++] = startIdx
                    visited[startIdx] = true
                    var minGx = sx
                    var maxGx = sx
                    var minGy = sy
                    var maxGy = sy
                    while (head < tail) {
                        val cur = queue[head++]
                        val cx = cur % cols
                        val cy = cur / cols
                        if (cx < minGx) minGx = cx
                        if (cx > maxGx) maxGx = cx
                        if (cy < minGy) minGy = cy
                        if (cy > maxGy) maxGy = cy
                        for (dy in -1..1) {
                            for (dx in -1..1) {
                                if (dx == 0 && dy == 0) continue
                                val nx = cx + dx
                                val ny = cy + dy
                                if (nx in 0 until cols && ny in 0 until rows) {
                                    val nIdx = ny * cols + nx
                                    if (active[nIdx] && !visited[nIdx]) {
                                        visited[nIdx] = true
                                        queue[tail++] = nIdx
                                    }
                                }
                            }
                        }
                    }
                    val padX = max(28, (pageWidth * 0.038f).roundToInt())
                    val padY = max(24, (pageHeight * 0.018f).roundToInt())
                    val left = (((minGx * cellSize) / scaleX) - padX).roundToInt().coerceIn(0, max(0, pageWidth - 32))
                    val top = (((minGy * cellSize) / scaleY) - padY).roundToInt().coerceIn(0, max(0, pageHeight - 32))
                    val right = ((((maxGx + 1) * cellSize) / scaleX) + padX).roundToInt().coerceIn(left + 24, pageWidth)
                    val bottom = ((((maxGy + 1) * cellSize) / scaleY) + padY).roundToInt().coerceIn(top + 24, pageHeight)
                    if (right - left <= pageWidth * 0.85f && bottom - top <= pageHeight * 0.45f) {
                        clusters += Rect(left, top, right, bottom)
                    }
                }
            }
            clusters.take(maxRegions)
        } finally {
            thumb.recycle()
        }
    }
}
