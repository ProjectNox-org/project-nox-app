package eu.kanade.translation.presentation

import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Pure scan-grain estimation and stroke scaling math for lettering integration.
 */
internal object LetteringBlendMath {

    const val MIN_GRAIN_STD = 3f
    const val MAX_GRAIN_ALPHA = 0.10f
    const val GRAIN_LEVELS = 10
    private const val EDGE_RANGE = 100
    private const val MIN_LUMA = 40
    private const val MIN_SAMPLES = 64

    fun estimateGrainStd(argb: IntArray, width: Int, height: Int): Float? {
        if (width < 3 || height < 3 || argb.size < width * height) return null
        val luma = IntArray(width * height) { i ->
            val c = argb[i]
            if ((c ushr 24) < 128) {
                -1
            } else {
                (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
            }
        }
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val center = luma[y * width + x]
                if (center < MIN_LUMA) continue
                var sum = 0
                var lo = 255
                var hi = 0
                var valid = true
                for (dy in -1..1) {
                    val row = (y + dy) * width
                    for (dx in -1..1) {
                        val v = luma[row + x + dx]
                        if (v < 0) {
                            valid = false
                            break
                        }
                        sum += v
                        if (v < lo) lo = v
                        if (v > hi) hi = v
                    }
                    if (!valid) break
                }
                if (!valid || hi - lo > EDGE_RANGE) continue
                val r = center - sum / 9.0
                sumSq += r * r
                count++
            }
        }
        if (count < MIN_SAMPLES) return null
        return sqrt(sumSq / count * 9.0 / 8.0).toFloat()
    }

    fun grainAlpha(grainStd: Float?): Float {
        if (grainStd == null || !grainStd.isFinite() || grainStd < MIN_GRAIN_STD) return 0f
        return (grainStd / 255f * 2.5f).coerceAtMost(MAX_GRAIN_ALPHA)
    }

    fun grainLevel(alpha: Float): Int {
        if (!alpha.isFinite() || alpha <= 0f) return 0
        return ceil(alpha / MAX_GRAIN_ALPHA * GRAIN_LEVELS - 1e-4f).toInt().coerceIn(1, GRAIN_LEVELS)
    }

    fun levelAlpha(level: Int): Float = MAX_GRAIN_ALPHA * level.coerceIn(0, GRAIN_LEVELS) / GRAIN_LEVELS

    fun grainNoise(size: Int, seed: Long): FloatArray {
        val rnd = Random(seed)
        val raw = FloatArray(size * size) { (rnd.nextGaussian().toFloat() / 2.5f).coerceIn(-1f, 1f) }
        val out = FloatArray(size * size)
        var maxAbs = 0f
        for (y in 0 until size) {
            for (x in 0 until size) {
                var acc = 0f
                for (dy in -1..1) {
                    val yy = (y + dy + size) % size
                    val wy = if (dy == 0) 2f else 1f
                    for (dx in -1..1) {
                        val xx = (x + dx + size) % size
                        val wx = if (dx == 0) 2f else 1f
                        acc += raw[yy * size + xx] * wx * wy
                    }
                }
                val v = 0.5f * raw[y * size + x] + 0.5f * acc / 16f
                out[y * size + x] = v
                if (abs(v) > maxAbs) maxAbs = abs(v)
            }
        }
        if (maxAbs > 0f) for (i in out.indices) out[i] /= maxAbs
        return out
    }

    fun matchedOutlineStrokePx(
        contornoPx: Float?,
        fontPx: Float,
        sourceFontPx: Float,
        minPx: Float,
        maxPx: Float,
    ): Float? {
        if (contornoPx == null || !contornoPx.isFinite() || contornoPx <= 0f) return null
        if (!fontPx.isFinite() || fontPx <= 0f) return null
        val ratio = if (sourceFontPx.isFinite() && sourceFontPx > 0f) (fontPx / sourceFontPx).coerceIn(0.5f, 1f) else 1f
        return (2f * contornoPx * ratio).coerceIn(minPx, maxOf(minPx, maxPx))
    }
}
