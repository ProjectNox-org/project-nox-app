package eu.kanade.tachiyomi.ui.reader.viewer

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ReaderImageEnhancerTest {

    @Test
    fun `default config is inactive and returns input pixels unchanged`() {
        val cfg = ImageEnhancementConfig()
        assertFalse(cfg.isActive)
        assertFalse(cfg.needsPixelProcessing)
        val pixels = IntArray(25) { 0xFF808080.toInt() }
        val out = ReaderImageEnhancer.enhancePixels(pixels, 5, 5, cfg)
        assertArrayEquals(pixels, out)
    }

    @Test
    fun `levels LUT is monotonic and shifts white and black points as expected`() {
        val lut = ReaderImageEnhancer.buildLevelsLut(whitePoint = 40, midtoneGamma = 25, blackPoint = 40)
        assertEquals(256, lut.size)
        for (i in 1 until 256) {
            assertTrue(lut[i] >= lut[i - 1], "LUT must be monotonic at $i: ${lut[i - 1]} -> ${lut[i]}")
        }
        // Dark gray crushed deeper toward black
        assertTrue(lut[30] < 30, "Expected dark gray darkened, got ${lut[30]}")
        // Light gray lifted cleanly toward white paper
        assertTrue(lut[225] > 225, "Expected light gray whitened, got ${lut[225]}")
    }

    @Test
    fun `sharpening increases edge contrast while denoise smooths mild noise`() {
        val w = 10
        val h = 10
        val edge = IntArray(w * h) { idx ->
            val x = idx % w
            val v = if (x < 5) 90 else 160
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val sharp = ReaderImageEnhancer.enhancePixels(edge, w, h, ImageEnhancementConfig(sharpening = 80))
        val leftDiffBefore = (edge[5 * w + 5] and 0xFF) - (edge[5 * w + 4] and 0xFF)
        val leftDiffAfter = (sharp[5 * w + 5] and 0xFF) - (sharp[5 * w + 4] and 0xFF)
        assertTrue(leftDiffAfter > leftDiffBefore, "Sharpening must increase edge jump: $leftDiffBefore -> $leftDiffAfter")

        val noisy = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val v = if ((x + y) % 2 == 0) 122 else 134
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val denoised = ReaderImageEnhancer.enhancePixels(noisy, w, h, ImageEnhancementConfig(denoise = 100))
        val diffBefore = abs((noisy[5 * w + 5] and 0xFF) - (noisy[5 * w + 6] and 0xFF))
        val diffAfter = abs((denoised[5 * w + 5] and 0xFF) - (denoised[5 * w + 6] and 0xFF))
        assertTrue(diffAfter < diffBefore, "Denoise must reduce mild checkerboard noise: $diffBefore -> $diffAfter")
    }

    @Test
    fun `adaptive binarization outputs crisp black ink on white paper`() {
        val w = 24
        val h = 24
        val paperWithStroke = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val v = if (x in 11..12 && y in 4..19) 70 else 210
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val bin = ReaderImageEnhancer.enhancePixels(
            paperWithStroke,
            w,
            h,
            ImageEnhancementConfig(adaptiveBinarization = 100),
        )
        assertEquals(0, bin[12 * w + 11] and 0xFF)
        assertEquals(255, bin[12 * w + 3] and 0xFF)
    }
}
