package eu.kanade.tachiyomi.ui.reader.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import okio.Buffer
import okio.BufferedSource
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Tadami-style image levels & processing configuration (Issue #77).
 * All sliders default to `0` so pages incur zero processing overhead when unused.
 */
data class ImageEnhancementConfig(
    val whitePoint: Int = 0,
    val midtoneGamma: Int = 0,
    val blackPoint: Int = 0,
    val sharpening: Int = 0,
    val denoise: Int = 0,
    val adaptiveBinarization: Int = 0,
) {
    val hasLevels: Boolean
        get() = whitePoint != 0 || midtoneGamma != 0 || blackPoint != 0

    val needsPixelProcessing: Boolean
        get() = sharpening > 0 || denoise > 0 || adaptiveBinarization > 0 || midtoneGamma != 0

    val isActive: Boolean
        get() = hasLevels || needsPixelProcessing
}

/**
 * Pure, deterministic reader image levels & enhancement engine:
 * - Instant GPU [ColorMatrix] for Black/White point + linear midtone contrast preview;
 * - Off-UI pixel pipeline (edge-preserving 3x3 denoise, exact 256-entry nonlinear gamma LUT,
 *   unsharp-mask sharpening, and O(1)/pixel integral-image adaptive E-Ink binarization).
 *
 * Zero double-application: GPU [buildLevelsColorMatrix] applies white/black point stretching,
 * while [enhanceBitmap] applies nonlinear gamma, denoise, sharpening, and adaptive binarization
 * only when [ImageEnhancementConfig.needsPixelProcessing] is true.
 */
object ReaderImageEnhancer {

    private const val MAX_PROCESS_PIXELS = 12_000_000L

    /**
     * Real-time GPU ColorMatrix for White Point (0..100%) and Black Point (0..100%),
     * plus linear contrast feedback when dragging Midtone Gamma without re-decoding.
     */
    fun buildLevelsColorMatrix(
        whitePoint: Int,
        blackPoint: Int,
    ): ColorMatrix {
        val bp = (blackPoint.coerceIn(0, 100) / 100f) * 90f
        val wp = 255f - (whitePoint.coerceIn(0, 100) / 100f) * 90f
        val range = (wp - bp).coerceAtLeast(16f)
        val scale = 255f / range
        val translate = -bp * scale
        return ColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, translate,
                0f, scale, 0f, 0f, translate,
                0f, 0f, scale, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    /**
     * Exact 256-entry LUT mapping `[0..255]` through nonlinear midtone gamma (`-100..100`).
     * Positive values brighten/lift contrast crisply; negative values deepen midtones.
     */
    fun buildGammaLut(midtoneGamma: Int): IntArray {
        val g = midtoneGamma.coerceIn(-100, 100)
        if (g == 0) return IntArray(256) { it }
        // g > 0 -> gamma < 1 (brighter midtones); g < 0 -> gamma > 1 (darker/richer midtones)
        val exponent = if (g > 0) 1.0 - (g / 100.0) * 0.52 else 1.0 + (-g / 100.0) * 1.10
        return IntArray(256) { v ->
            val norm = v / 255.0
            (norm.pow(exponent) * 255.0).roundToInt().coerceIn(0, 255)
        }
    }

    /**
     * Exact combined Levels LUT (Black Point + White Point + Midtone Gamma) for direct inspection/tests.
     */
    fun buildLevelsLut(whitePoint: Int, midtoneGamma: Int, blackPoint: Int): IntArray {
        val bp = (blackPoint.coerceIn(0, 100) / 100f) * 90f
        val wp = 255f - (whitePoint.coerceIn(0, 100) / 100f) * 90f
        val range = (wp - bp).coerceAtLeast(16f)
        val gammaLut = buildGammaLut(midtoneGamma)
        return IntArray(256) { v ->
            val stretched = (((v - bp) / range) * 255f).roundToInt().coerceIn(0, 255)
            gammaLut[stretched]
        }
    }

    fun enhancePixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        config: ImageEnhancementConfig,
    ): IntArray {
        if (!config.needsPixelProcessing || width < 3 || height < 3 || pixels.size < width * height) {
            return pixels
        }
        var work = pixels.copyOf()
        val n = width * height

        // 1. Edge-preserving 3x3 denoise (smooths JPEG grain while protecting crisp ink lines)
        if (config.denoise > 0) {
            val strength = config.denoise.coerceIn(0, 100) / 100f
            val threshold = 16 + (strength * 34f).roundToInt()
            val out = IntArray(n)
            for (y in 0 until height) {
                val yOff = y * width
                for (x in 0 until width) {
                    val idx = yOff + x
                    if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                        out[idx] = work[idx]
                        continue
                    }
                    val c = work[idx]
                    val cr = (c ushr 16) and 0xFF
                    val cg = (c ushr 8) and 0xFF
                    val cb = c and 0xFF
                    var sr = cr
                    var sg = cg
                    var sb = cb
                    var cnt = 1
                    for (dy in -1..1) {
                        val row = (y + dy) * width
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nb = work[row + x + dx]
                            val nr = (nb ushr 16) and 0xFF
                            val ng = (nb ushr 8) and 0xFF
                            val nbB = nb and 0xFF
                            if (abs(nr - cr) <= threshold && abs(ng - cg) <= threshold && abs(nbB - cb) <= threshold) {
                                sr += nr
                                sg += ng
                                sb += nbB
                                cnt++
                            }
                        }
                    }
                    val avgR = sr / cnt
                    val avgG = sg / cnt
                    val avgB = sb / cnt
                    val r = (cr + (avgR - cr) * strength).roundToInt().coerceIn(0, 255)
                    val g = (cg + (avgG - cg) * strength).roundToInt().coerceIn(0, 255)
                    val b = (cb + (avgB - cb) * strength).roundToInt().coerceIn(0, 255)
                    out[idx] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
                }
            }
            work = out
        }

        // 2. Nonlinear Midtone Gamma LUT (White/Black point stays in GPU ColorMatrix -> zero double-apply)
        if (config.midtoneGamma != 0) {
            val lut = buildGammaLut(config.midtoneGamma)
            for (i in 0 until n) {
                val c = work[i]
                val r = lut[(c ushr 16) and 0xFF]
                val g = lut[(c ushr 8) and 0xFF]
                val b = lut[c and 0xFF]
                work[i] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
            }
        }

        // 3. Fast 3x3 unsharp-mask sharpening
        if (config.sharpening > 0) {
            val amount = (config.sharpening.coerceIn(0, 100) / 100f) * 1.45f
            val out = IntArray(n)
            for (y in 0 until height) {
                val yOff = y * width
                for (x in 0 until width) {
                    val idx = yOff + x
                    if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                        out[idx] = work[idx]
                        continue
                    }
                    val c = work[idx]
                    val cr = (c ushr 16) and 0xFF
                    val cg = (c ushr 8) and 0xFF
                    val cb = c and 0xFF
                    val t = work[idx - width]
                    val bPx = work[idx + width]
                    val l = work[idx - 1]
                    val rPx = work[idx + 1]
                    val avgR = (((t ushr 16) and 0xFF) + ((bPx ushr 16) and 0xFF) + ((l ushr 16) and 0xFF) + ((rPx ushr 16) and 0xFF)) * 0.25f
                    val avgG = (((t ushr 8) and 0xFF) + ((bPx ushr 8) and 0xFF) + ((l ushr 8) and 0xFF) + ((rPx ushr 8) and 0xFF)) * 0.25f
                    val avgB = ((t and 0xFF) + (bPx and 0xFF) + (l and 0xFF) + (rPx and 0xFF)) * 0.25f
                    val nr = (cr + (cr - avgR) * amount).roundToInt().coerceIn(0, 255)
                    val ng = (cg + (cg - avgG) * amount).roundToInt().coerceIn(0, 255)
                    val nb = (cb + (cb - avgB) * amount).roundToInt().coerceIn(0, 255)
                    out[idx] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
            }
            work = out
        }

        // 4. Adaptive local-mean E-Ink binarization via O(1)/pixel integral image
        if (config.adaptiveBinarization > 0) {
            val blend = config.adaptiveBinarization.coerceIn(0, 100) / 100f
            val iw = width + 1
            val integral = LongArray(iw * (height + 1))
            val lumaBuf = IntArray(n)
            for (y in 0 until height) {
                var rowSum = 0L
                val yOff = y * width
                val iRow = (y + 1) * iw
                val pRow = y * iw
                for (x in 0 until width) {
                    val c = work[yOff + x]
                    val lum = (((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                    lumaBuf[yOff + x] = lum
                    rowSum += lum
                    integral[iRow + x + 1] = integral[pRow + x + 1] + rowSum
                }
            }
            val radius = max(6, min(width, height) / 48).coerceAtMost(24)
            val bias = 10
            for (y in 0 until height) {
                val y0 = max(0, y - radius)
                val y1 = min(height, y + radius + 1)
                val yOff = y * width
                for (x in 0 until width) {
                    val x0 = max(0, x - radius)
                    val x1 = min(width, x + radius + 1)
                    val area = ((x1 - x0) * (y1 - y0)).coerceAtLeast(1)
                    val sum = integral[y1 * iw + x1] - integral[y0 * iw + x1] - integral[y1 * iw + x0] + integral[y0 * iw + x0]
                    val localMean = (sum / area).toInt()
                    val lum = lumaBuf[yOff + x]
                    val target = if (lum < localMean - bias) 0 else 255
                    val c = work[yOff + x]
                    val nr = (((c ushr 16) and 0xFF) * (1f - blend) + target * blend).roundToInt().coerceIn(0, 255)
                    val ng = (((c ushr 8) and 0xFF) * (1f - blend) + target * blend).roundToInt().coerceIn(0, 255)
                    val nb = ((c and 0xFF) * (1f - blend) + target * blend).roundToInt().coerceIn(0, 255)
                    work[yOff + x] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
        return work
    }

    fun enhanceBitmap(src: Bitmap, config: ImageEnhancementConfig): Bitmap {
        if (!config.needsPixelProcessing) return src
        val w = src.width
        val h = src.height
        if (w < 3 || h < 3 || w.toLong() * h.toLong() > MAX_PROCESS_PIXELS) return src
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val processed = enhancePixels(pixels, w, h, config)
        return Bitmap.createBitmap(processed, w, h, Bitmap.Config.ARGB_8888)
    }

    fun enhanceStreamIfNeeded(source: BufferedSource, config: ImageEnhancementConfig): BufferedSource {
        if (!config.needsPixelProcessing) return source
        val bytes = source.readByteArray()
        val decoded = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull() ?: return Buffer().write(bytes)
        if (decoded.width.toLong() * decoded.height.toLong() > MAX_PROCESS_PIXELS) {
            decoded.recycle()
            return Buffer().write(bytes)
        }
        val enhanced = try {
            enhanceBitmap(decoded, config)
        } catch (_: Throwable) {
            decoded
        }
        val out = Buffer()
        try {
            @Suppress("DEPRECATION")
            val format = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            enhanced.compress(format, 92, out.outputStream())
        } finally {
            if (enhanced !== decoded) enhanced.recycle()
            decoded.recycle()
        }
        return out
    }
}
