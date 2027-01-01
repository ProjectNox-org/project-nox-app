package eu.kanade.domain.ui.model

import android.app.ActivityManager
import android.content.Context
import android.os.Build

enum class PerformanceProfile {
    AUTO,
    MAX_PERFORMANCE,
    BALANCED,
    VISUAL_QUALITY,
    CUSTOM,
}

enum class BackgroundAnimationMode {
    DISABLED,
    REDUCED,
    FULL,
}

enum class HardwareTier {
    ENTRY,
    MID,
    HIGH,
}

data class HardwareAdaptiveProfile(
    val tier: HardwareTier,
    val memoryCachePercent: Double,
    val diskCacheBytes: Long,
    val coilFetcherParallelism: Int,
    val coilDecoderParallelism: Int,
    val allowCoverCrossfade: Boolean,
    val readerPrefetchPages: Int,
    val ocrMaxConcurrency: Int,
)

object DevicePerformanceTier {
    private const val ULTRA_LOW_RAM_THRESHOLD_BYTES = 2_048L * 1024L * 1024L // 2 GB
    private const val ENTRY_RAM_THRESHOLD_BYTES = 3_072L * 1024L * 1024L // 3 GB
    private const val MID_RAM_THRESHOLD_BYTES = 6_144L * 1024L * 1024L // 6 GB

    @Volatile
    private var cachedIsEntryLevel: Boolean? = null

    @Volatile
    private var cachedTotalRamBytes: Long? = null

    fun totalRamBytes(context: Context): Long {
        cachedTotalRamBytes?.let { return it }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val totalMem = if (activityManager != null) {
            runCatching {
                activityManager.getMemoryInfo(memInfo)
                memInfo.totalMem
            }.getOrDefault(0L)
        } else {
            0L
        }
        if (totalMem > 0L) cachedTotalRamBytes = totalMem
        return totalMem
    }

    fun isSoftwareRenderer(): Boolean {
        val eglProp = runCatching {
            val sysProp = Class.forName("android.os.SystemProperties")
            sysProp.getMethod("get", String::class.java, String::class.java)
                .invoke(null, "ro.hardware.egl", "") as? String ?: ""
        }.getOrDefault("")
        return isSoftwareRenderer(
            hardware = Build.HARDWARE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
            fingerprint = Build.FINGERPRINT.orEmpty(),
            model = Build.MODEL.orEmpty(),
            eglHardware = eglProp,
        )
    }

    internal fun isSoftwareRenderer(
        hardware: String,
        product: String,
        fingerprint: String,
        model: String,
        eglHardware: String,
    ): Boolean {
        val joined = "$hardware $product $fingerprint $model $eglHardware".lowercase()
        return joined.contains("swiftshader") ||
            joined.contains("ranchu") ||
            joined.contains("goldfish") ||
            joined.contains("cuttlefish") ||
            joined.contains("emulator") ||
            joined.contains("sdk_gphone")
    }

    fun resolveAmbientFrameIntervalMs(isSoftwareRenderer: Boolean, reducedQuality: Boolean): Long = when {
        isSoftwareRenderer -> 33L
        reducedQuality -> 16L
        else -> 0L
    }

    fun isEntryLevelDevice(context: Context): Boolean {
        cachedIsEntryLevel?.let { return it }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = activityManager?.isLowRamDevice == true
        val totalMem = totalRamBytes(context)
        val result = isLowRam || (totalMem in 1L..ULTRA_LOW_RAM_THRESHOLD_BYTES)
        cachedIsEntryLevel = result
        return result
    }

    fun resolveHardwareTier(totalRamBytes: Long, isLowRamDevice: Boolean): HardwareTier = when {
        isLowRamDevice || (totalRamBytes in 1L..ENTRY_RAM_THRESHOLD_BYTES) -> HardwareTier.ENTRY
        totalRamBytes in (ENTRY_RAM_THRESHOLD_BYTES + 1L)..MID_RAM_THRESHOLD_BYTES -> HardwareTier.MID
        else -> HardwareTier.HIGH
    }

    fun resolveAdaptiveProfile(
        context: Context,
        profile: PerformanceProfile,
        customReducedCache: Boolean,
        customLowConcurrency: Boolean,
        animationsEnabled: Boolean = true,
    ): HardwareAdaptiveProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return resolveAdaptiveProfile(
            totalRamBytes = totalRamBytes(context),
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2),
            isLowRamDevice = am?.isLowRamDevice == true,
            profile = profile,
            customReducedCache = customReducedCache,
            customLowConcurrency = customLowConcurrency,
            animationsEnabled = animationsEnabled,
        )
    }

    fun resolveAdaptiveProfile(
        totalRamBytes: Long,
        cpuCores: Int,
        isLowRamDevice: Boolean,
        profile: PerformanceProfile,
        customReducedCache: Boolean,
        customLowConcurrency: Boolean,
        animationsEnabled: Boolean = true,
    ): HardwareAdaptiveProfile {
        val hwTier = resolveHardwareTier(totalRamBytes, isLowRamDevice)
        val effectiveTier = when (profile) {
            PerformanceProfile.MAX_PERFORMANCE -> HardwareTier.ENTRY
            PerformanceProfile.VISUAL_QUALITY -> HardwareTier.HIGH
            PerformanceProfile.BALANCED -> if (hwTier == HardwareTier.ENTRY) HardwareTier.ENTRY else HardwareTier.MID
            PerformanceProfile.CUSTOM -> when {
                customReducedCache && customLowConcurrency -> HardwareTier.ENTRY
                customReducedCache || customLowConcurrency -> HardwareTier.MID
                else -> hwTier
            }
            PerformanceProfile.AUTO -> hwTier
        }
        val cores = cpuCores.coerceAtLeast(2)
        return when (effectiveTier) {
            HardwareTier.ENTRY -> HardwareAdaptiveProfile(
                tier = HardwareTier.ENTRY,
                memoryCachePercent = 0.16,
                diskCacheBytes = 128L * 1024 * 1024,
                coilFetcherParallelism = 3,
                // Never starve cover grid decoding down to 1 thread
                coilDecoderParallelism = 2,
                allowCoverCrossfade = false,
                readerPrefetchPages = 2,
                ocrMaxConcurrency = 1,
            )
            HardwareTier.MID -> HardwareAdaptiveProfile(
                tier = HardwareTier.MID,
                memoryCachePercent = 0.22,
                diskCacheBytes = 256L * 1024 * 1024,
                coilFetcherParallelism = 4,
                coilDecoderParallelism = (cores / 2).coerceIn(2, 3),
                allowCoverCrossfade = false,
                readerPrefetchPages = 4,
                ocrMaxConcurrency = 2,
            )
            HardwareTier.HIGH -> HardwareAdaptiveProfile(
                tier = HardwareTier.HIGH,
                memoryCachePercent = 0.28,
                diskCacheBytes = 320L * 1024 * 1024,
                coilFetcherParallelism = 6,
                coilDecoderParallelism = (cores / 2).coerceIn(2, 4),
                allowCoverCrossfade = animationsEnabled && profile == PerformanceProfile.VISUAL_QUALITY,
                readerPrefetchPages = 6,
                ocrMaxConcurrency = (cores / 2).coerceIn(2, 3),
            )
        }
    }

    fun resolveAnimationMode(
        profile: PerformanceProfile,
        customMode: BackgroundAnimationMode,
        animationsEnabled: Boolean,
        context: Context,
    ): BackgroundAnimationMode {
        if (!animationsEnabled) return BackgroundAnimationMode.DISABLED
        return when (profile) {
            PerformanceProfile.AUTO -> {
                if (isEntryLevelDevice(context)) BackgroundAnimationMode.DISABLED else BackgroundAnimationMode.REDUCED
            }
            PerformanceProfile.MAX_PERFORMANCE -> BackgroundAnimationMode.DISABLED
            PerformanceProfile.BALANCED -> BackgroundAnimationMode.REDUCED
            PerformanceProfile.VISUAL_QUALITY -> BackgroundAnimationMode.FULL
            PerformanceProfile.CUSTOM -> customMode
        }
    }

    /**
     * All backgrounds listed in the Animated/GIF tab must continue animating smoothly (at least in
     * [BackgroundAnimationMode.REDUCED]) even under MAX_PERFORMANCE or entry-level AUTO unless
     * the user explicitly disabled animations.
     */
    fun resolveAnimationModeForStyle(
        style: eu.kanade.domain.ui.model.AppBackgroundStyle,
        profile: PerformanceProfile,
        customMode: BackgroundAnimationMode,
        animationsEnabled: Boolean,
        context: Context,
    ): BackgroundAnimationMode {
        if (!animationsEnabled) return BackgroundAnimationMode.DISABLED
        val base = resolveAnimationMode(profile, customMode, animationsEnabled, context)
        val isAnimatedTabItem = style.category == eu.kanade.domain.ui.model.AppBackgroundCategory.ANIMATED ||
            style == eu.kanade.domain.ui.model.AppBackgroundStyle.CUSTOM_GIF
        return if (isAnimatedTabItem && base == BackgroundAnimationMode.DISABLED) {
            BackgroundAnimationMode.REDUCED
        } else {
            base
        }
    }

    /**
     * Resolves whether an explicitly user-selected custom GIF should animate.
     * Device tier classification (`AUTO`) or `MAX_PERFORMANCE` must never silently
     * freeze an explicit custom GIF into a static image; only explicit user actions
     * (disabling animations or choosing `CUSTOM` + `DISABLED`) stop it.
     */
    fun shouldAnimateCustomGif(
        profile: PerformanceProfile,
        customMode: BackgroundAnimationMode,
        animationsEnabled: Boolean,
    ): Boolean {
        if (!animationsEnabled) return false
        return !(profile == PerformanceProfile.CUSTOM && customMode == BackgroundAnimationMode.DISABLED)
    }

    fun customGifMaxDimensionPx(
        profile: PerformanceProfile,
        customMode: BackgroundAnimationMode,
        context: Context,
    ): Int {
        return when {
            profile == PerformanceProfile.VISUAL_QUALITY -> 1080
            profile == PerformanceProfile.CUSTOM && customMode == BackgroundAnimationMode.FULL -> 1080
            isEntryLevelDevice(context) || profile == PerformanceProfile.MAX_PERFORMANCE -> 720
            else -> 900
        }
    }

    fun shouldUseReducedImageCache(profile: PerformanceProfile, customReduced: Boolean, context: Context): Boolean {
        return when (profile) {
            PerformanceProfile.AUTO -> isEntryLevelDevice(context)
            PerformanceProfile.MAX_PERFORMANCE -> true
            PerformanceProfile.BALANCED -> isEntryLevelDevice(context)
            PerformanceProfile.VISUAL_QUALITY -> false
            PerformanceProfile.CUSTOM -> customReduced
        }
    }

    fun shouldUseLowConcurrency(profile: PerformanceProfile, customLowConcurrency: Boolean, context: Context): Boolean {
        return when (profile) {
            PerformanceProfile.AUTO -> isEntryLevelDevice(context)
            PerformanceProfile.MAX_PERFORMANCE -> true
            PerformanceProfile.BALANCED -> isEntryLevelDevice(context)
            PerformanceProfile.VISUAL_QUALITY -> false
            PerformanceProfile.CUSTOM -> customLowConcurrency
        }
    }
}
