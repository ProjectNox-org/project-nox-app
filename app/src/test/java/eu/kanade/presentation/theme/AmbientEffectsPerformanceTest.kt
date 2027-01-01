package eu.kanade.presentation.theme

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AmbientEffectsPerformanceTest {

    @Test
    fun `frame-rate independent clock produces identical elapsed time across 60Hz 90Hz and 120Hz`() {
        fun simulate(fps: Int, durationSec: Double): Float {
            var seconds = 0f
            var last = 0L
            val stepNanos = (1_000_000_000.0 / fps).toLong()
            val frames = (fps * durationSec).toInt()
            for (i in 0..frames) {
                val now = i * stepNanos + 1_000_000_000L
                seconds = advanceEffectClockSeconds(seconds, last, now)
                last = now
            }
            return seconds
        }

        val t60 = simulate(60, 2.0)
        val t90 = simulate(90, 2.0)
        val t120 = simulate(120, 2.0)

        assertEquals(2.0f, t60, 0.02f)
        assertEquals(t60, t90, 0.02f)
        assertEquals(t60, t120, 0.02f)
    }

    @Test
    fun `frame drop delta is clamped to 50ms to prevent jarring particle jumps`() {
        val after = advanceEffectClockSeconds(1.0f, 1_000_000_000L, 1_500_000_000L)
        assertEquals(1.05f, after, 0.0001f)
    }

    @Test
    fun `adaptive particle counts preserve visibility in reduced quality mode`() {
        val fullHigh = resolveAmbientParticleCount(effect = 5, intensity = 3, preview = false, reducedQuality = false)
        val reducedHigh = resolveAmbientParticleCount(effect = 5, intensity = 3, preview = false, reducedQuality = true)
        assertTrue(fullHigh in 45..60)
        assertTrue(reducedHigh in 30 until fullHigh)

        val previewCount = resolveAmbientParticleCount(effect = 5, intensity = 1, preview = true, reducedQuality = true)
        assertEquals(22, previewCount)
    }

    @Test
    fun `clock does not move backwards or jump on first frame`() {
        assertEquals(3.0f, advanceEffectClockSeconds(3.0f, 0L, 5_000_000_000L), 0.0001f)
        assertEquals(3.0f, advanceEffectClockSeconds(3.0f, 5_000_000_000L, 4_000_000_000L), 0.0001f)
    }

    @Test
    fun `all 8 ambient effects produce bounded counts for all intensities`() {
        for (effect in 1..8) {
            for (intensity in 1..3) {
                val full = resolveAmbientParticleCount(effect, intensity, preview = false, reducedQuality = false)
                val reduced = resolveAmbientParticleCount(effect, intensity, preview = false, reducedQuality = true)
                val sw = resolveAmbientParticleCount(effect, intensity, preview = false, reducedQuality = true, softwareRenderer = true)
                val preview = resolveAmbientParticleCount(effect, intensity, preview = true, reducedQuality = false)
                assertTrue(full in 10..60, "effect=$effect intensity=$intensity full=$full")
                assertTrue(reduced in 10..full, "effect=$effect intensity=$intensity reduced=$reduced")
                assertTrue(sw in 10..reduced, "effect=$effect intensity=$intensity sw=$sw")
                assertTrue(preview in 18..24, "effect=$effect preview=$preview")
            }
        }
    }

    @Test
    fun `software renderer detection and adaptive frame pacing reduce SwiftShader load without disabling rain`() {
        assertTrue(eu.kanade.domain.ui.model.DevicePerformanceTier.isSoftwareRenderer("ranchu", "sdk_gphone64_x86_64", "google/emu", "Pixel", "swiftshader"))
        assertTrue(!eu.kanade.domain.ui.model.DevicePerformanceTier.isSoftwareRenderer("qcom", "edge20", "motorola/release", "motorola edge 20", "adreno"))
        assertEquals(33L, eu.kanade.domain.ui.model.DevicePerformanceTier.resolveAmbientFrameIntervalMs(true, false))
        assertEquals(16L, eu.kanade.domain.ui.model.DevicePerformanceTier.resolveAmbientFrameIntervalMs(false, true))
        assertEquals(0L, eu.kanade.domain.ui.model.DevicePerformanceTier.resolveAmbientFrameIntervalMs(false, false))
        val swRainLow = resolveAmbientParticleCount(effect = 5, intensity = 1, preview = false, reducedQuality = true, softwareRenderer = true)
        assertTrue(swRainLow >= 14, "Rain must remain clearly visible on software renderer: $swRainLow")
    }
}
