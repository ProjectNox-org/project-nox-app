package eu.kanade.presentation.theme.background

import android.content.Context
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import eu.kanade.domain.ui.model.PerformanceProfile
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AnimatedBackgroundModeTest {

    private val mockContext = mockk<Context>(relaxed = true)

    @Test
    fun `animated backgrounds stay active in REDUCED mode under MAX_PERFORMANCE`() {
        val eventHorizon = DevicePerformanceTier.resolveAnimationModeForStyle(
            style = AppBackgroundStyle.EVENT_HORIZON,
            profile = PerformanceProfile.MAX_PERFORMANCE,
            customMode = BackgroundAnimationMode.DISABLED,
            animationsEnabled = true,
            context = mockContext,
        )
        assertEquals(BackgroundAnimationMode.REDUCED, eventHorizon)

        val customGif = DevicePerformanceTier.resolveAnimationModeForStyle(
            style = AppBackgroundStyle.CUSTOM_GIF,
            profile = PerformanceProfile.MAX_PERFORMANCE,
            customMode = BackgroundAnimationMode.DISABLED,
            animationsEnabled = true,
            context = mockContext,
        )
        assertEquals(BackgroundAnimationMode.REDUCED, customGif)
    }

    @Test
    fun `animated backgrounds respect explicit global animationsEnabled false`() {
        val mode = DevicePerformanceTier.resolveAnimationModeForStyle(
            style = AppBackgroundStyle.EVENT_HORIZON,
            profile = PerformanceProfile.VISUAL_QUALITY,
            customMode = BackgroundAnimationMode.FULL,
            animationsEnabled = false,
            context = mockContext,
        )
        assertEquals(BackgroundAnimationMode.DISABLED, mode)
    }

    @Test
    fun `static style resolves to DISABLED under MAX_PERFORMANCE`() {
        val mode = DevicePerformanceTier.resolveAnimationModeForStyle(
            style = AppBackgroundStyle.NONE,
            profile = PerformanceProfile.MAX_PERFORMANCE,
            customMode = BackgroundAnimationMode.DISABLED,
            animationsEnabled = true,
            context = mockContext,
        )
        assertEquals(BackgroundAnimationMode.DISABLED, mode)
    }
}
