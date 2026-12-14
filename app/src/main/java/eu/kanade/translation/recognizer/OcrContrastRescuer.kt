package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Adaptive crop-level contrast normalization and dark-bubble polarity inversion for [MegaOcrEngine].
 * Only runs on low-confidence blocks (< 0.72) or non-blank pages that yielded 0 blocks, avoiding
 * overhead on crisp standard balloons while rescuing white-on-black / low-contrast / shaded boxes.
 */
internal object OcrContrastRescuer {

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
}
