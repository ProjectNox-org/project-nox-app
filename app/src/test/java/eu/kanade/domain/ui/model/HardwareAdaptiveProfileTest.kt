package eu.kanade.domain.ui.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HardwareAdaptiveProfileTest {

    private companion object {
        const val GIB = 1024L * 1024L * 1024L
    }

    @Test
    fun `entry device resolves ENTRY tier without starving cover decoder`() {
        val adaptive = DevicePerformanceTier.resolveAdaptiveProfile(
            totalRamBytes = 2L * GIB,
            cpuCores = 4,
            isLowRamDevice = false,
            profile = PerformanceProfile.AUTO,
            customReducedCache = false,
            customLowConcurrency = false,
            animationsEnabled = true,
        )
        assertEquals(HardwareTier.ENTRY, adaptive.tier)
        assertTrue(adaptive.coilDecoderParallelism >= 2, "Must keep >= 2 decoders to prevent cover starvation")
        assertTrue(adaptive.memoryCachePercent in 0.14..0.18)
        assertFalse(adaptive.allowCoverCrossfade)
        assertEquals(1, adaptive.ocrMaxConcurrency)
        assertEquals(2, adaptive.readerPrefetchPages)
    }

    @Test
    fun `mid device balances cache and multi-core parallelism`() {
        val adaptive = DevicePerformanceTier.resolveAdaptiveProfile(
            totalRamBytes = 4L * GIB,
            cpuCores = 8,
            isLowRamDevice = false,
            profile = PerformanceProfile.AUTO,
            customReducedCache = false,
            customLowConcurrency = false,
            animationsEnabled = true,
        )
        assertEquals(HardwareTier.MID, adaptive.tier)
        assertEquals(3, adaptive.coilDecoderParallelism)
        assertEquals(4, adaptive.coilFetcherParallelism)
        assertTrue(adaptive.memoryCachePercent >= 0.20)
        assertEquals(4, adaptive.readerPrefetchPages)
        assertEquals(2, adaptive.ocrMaxConcurrency)
    }

    @Test
    fun `high device enables higher cache budget while grid crossfade stays off unless visual quality`() {
        val autoHigh = DevicePerformanceTier.resolveAdaptiveProfile(
            totalRamBytes = 8L * GIB,
            cpuCores = 8,
            isLowRamDevice = false,
            profile = PerformanceProfile.AUTO,
            customReducedCache = false,
            customLowConcurrency = false,
            animationsEnabled = true,
        )
        assertEquals(HardwareTier.HIGH, autoHigh.tier)
        assertEquals(4, autoHigh.coilDecoderParallelism)
        assertEquals(6, autoHigh.coilFetcherParallelism)
        assertFalse(autoHigh.allowCoverCrossfade)

        val visualHigh = DevicePerformanceTier.resolveAdaptiveProfile(
            totalRamBytes = 8L * GIB,
            cpuCores = 8,
            isLowRamDevice = false,
            profile = PerformanceProfile.VISUAL_QUALITY,
            customReducedCache = false,
            customLowConcurrency = false,
            animationsEnabled = true,
        )
        assertTrue(visualHigh.allowCoverCrossfade)
    }
}
