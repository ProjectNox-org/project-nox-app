package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Snaps webtoon strip cuts onto flat-color blank gutters so balloons are never sliced in half.
 */
internal object BlankRowCuts {

    fun uniformRows(width: Int, height: Int, step: Int = 1, tolerance: Int = ROW_TOLERANCE, row: (Int, IntArray) -> Unit): BooleanArray {
        val pixels = IntArray(width)
        return BooleanArray(height) { y ->
            row(y, pixels)
            var lo = 255
            var hi = 0
            var x = 0
            while (x < width) {
                val c = pixels[x]
                val luma = (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
                if (luma < lo) lo = luma
                if (luma > hi) hi = luma
                x += step
            }
            hi - lo <= tolerance
        }
    }

    fun expand(uniform: BooleanArray, height: Int): BooleanArray {
        if (uniform.isEmpty() || height <= 0) return BooleanArray(height.coerceAtLeast(0))
        return BooleanArray(height) { y -> uniform[(y.toLong() * uniform.size / height).toInt().coerceIn(0, uniform.size - 1)] }
    }

    fun nearestCut(uniform: BooleanArray, target: Int, lo: Int, hi: Int, minBand: Int = MIN_BAND_ROWS): Int? {
        val from = lo.coerceAtLeast(0)
        val to = hi.coerceAtMost(uniform.size - 1)
        if (from > to) return null
        var best: Int? = null
        var y = from
        while (y <= to) {
            if (!uniform[y]) {
                y++
                continue
            }
            var end = y
            while (end + 1 < uniform.size && uniform[end + 1]) end++
            var start = y
            while (start - 1 >= 0 && uniform[start - 1]) start--
            val a = maxOf(start, from)
            val b = minOf(end, to)
            if (end - start + 1 >= minBand && a <= b) {
                val mid = (a + b) / 2
                if (best == null || kotlin.math.abs(mid - target) < kotlin.math.abs(best - target)) best = mid
            }
            y = end + 1
        }
        return best
    }

    fun snapBottom(uniform: BooleanArray?, top: Int, maxHeight: Int, window: Int): Int? {
        if (uniform == null) return null
        val target = top + maxHeight
        val lo = maxOf(top + maxHeight - window, top + maxHeight / 2)
        return nearestCut(uniform, target, lo, target - 1)
    }

    private const val ROW_TOLERANCE = 24
    const val MIN_BAND_ROWS = 8
}

internal object BlankRowSampler {
    fun measure(open: () -> InputStream, width: Int, height: Int): BooleanArray? = runCatching {
        if (width <= 0 || height <= 0) return null
        var sample = 1
        while (width / (sample * 2) >= MIN_SAMPLED_WIDTH) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = open().use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        try {
            val scaled = BlankRowCuts.uniformRows(bitmap.width, bitmap.height) { y, row ->
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            }
            BlankRowCuts.expand(scaled, height)
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    private const val MIN_SAMPLED_WIDTH = 160
}
