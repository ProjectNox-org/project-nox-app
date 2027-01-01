package eu.kanade.presentation.theme.background

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.PowerManager
import android.widget.ImageView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.gif.MovieDrawable
import coil3.gif.repeatCount
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Size as CoilSize
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.PI
import kotlin.math.sin

/**
 * Indicates whether a custom ambient background is currently drawn behind main screens so
 * inner [Scaffold] containers can use [Color.Transparent] and avoid covering it.
 */
val LocalNoxBackgroundActive = staticCompositionLocalOf { false }

internal const val BACKGROUND_FRAME_INTERVAL_MS = 33L
internal const val BACKGROUND_REDUCED_FRAME_INTERVAL_MS = 66L

@Composable
fun rememberBackgroundClockState(
    animate: Boolean,
    intervalMs: Long = 0L,
): LongState {
    val timeMillisState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(animate, intervalMs) {
        if (!animate) return@LaunchedEffect
        val baseTimeMs = timeMillisState.longValue
        val startNanos = withFrameNanos { it }
        var lastDispatchedNanos = startNanos
        val minIntervalNanos = intervalMs.coerceAtLeast(0L) * 1_000_000L
        while (true) {
            withFrameNanos { frameNanos ->
                if (minIntervalNanos <= 0L || (frameNanos - lastDispatchedNanos) >= minIntervalNanos) {
                    timeMillisState.longValue = baseTimeMs + ((frameNanos - startNanos) / 1_000_000L)
                    lastDispatchedNanos = frameNanos
                }
            }
        }
    }
    return timeMillisState
}

@Composable
fun NoxAppBackground(
    modifier: Modifier = Modifier,
    styleOverride: AppBackgroundStyle? = null,
    animationsOverride: Boolean? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val savedStyle by uiPreferences.appBackgroundStyle.collectAsState()
    val savedAnimations by uiPreferences.backgroundAnimationsEnabled.collectAsState()
    val savedProfile by uiPreferences.performanceProfile.collectAsState()
    val savedAnimMode by uiPreferences.backgroundAnimationMode.collectAsState()
    val amoled by uiPreferences.themeDarkAmoled.collectAsState()
    val style = styleOverride ?: savedStyle
    val userAnimate = animationsOverride ?: savedAnimations

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycleOwner.lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            isLifecycleResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    val isPowerSave = powerManager?.isPowerSaveMode == true
    val effectiveMode = if (animationsOverride == false) {
        BackgroundAnimationMode.DISABLED
    } else {
        DevicePerformanceTier.resolveAnimationModeForStyle(
            style = style,
            profile = savedProfile,
            customMode = savedAnimMode,
            animationsEnabled = userAnimate,
            context = context,
        )
    }
    val shouldAnimate = effectiveMode != BackgroundAnimationMode.DISABLED &&
        style.supportsAnimation &&
        isLifecycleResumed &&
        !isPowerSave &&
        ValueAnimator.areAnimatorsEnabled()
    val shouldAnimateGif = animationsOverride != false &&
        isLifecycleResumed &&
        DevicePerformanceTier.shouldAnimateCustomGif(
            profile = savedProfile,
            customMode = savedAnimMode,
            animationsEnabled = userAnimate,
        )
    val customGifMaxDimPx = remember(savedProfile, savedAnimMode, context) {
        DevicePerformanceTier.customGifMaxDimensionPx(
            profile = savedProfile,
            customMode = savedAnimMode,
            context = context,
        )
    }
    val isReduced = effectiveMode == BackgroundAnimationMode.REDUCED

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                if (isDark && amoled && style == AppBackgroundStyle.NONE) {
                    Color.Black
                } else {
                    MaterialTheme.colorScheme.background
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .semantics { invisibleToUser() },
        ) {
            when (style) {
                AppBackgroundStyle.NONE -> Unit
                AppBackgroundStyle.NOX_COSMIC -> NoxCosmicBackground(
                    isDark = isDark,
                    isAmoled = amoled,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.AMOLED_STARS -> AmoledStarsBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.AURORA_AMBIENT -> TadamiAuroraAmbientBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.PETAL_STORM -> TadamiPetalStormBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.NEON_ORBIT -> TadamiNeonOrbitBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.TRINITY_CONSTELLATION -> TadamiTrinityConstellationBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.DEEP_SPACE_ARCHIVE -> TadamiDeepSpaceArchiveBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.SHADOW_REALM -> TadamiShadowRealmBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.EVENT_HORIZON -> TadamiEventHorizonBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.VOID_WEEPING_RED -> TadamiVoidWeepingRedBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.INK_WATER -> TadamiInkWaterBackground(
                    isDark = isDark,
                    animate = shouldAnimate,
                    reduced = isReduced,
                )
                AppBackgroundStyle.PNG_LATTICE_CITADEL -> StaticImageBackground(
                    resId = R.drawable.nox_bg_lattice_citadel,
                    isDark = isDark,
                )
                AppBackgroundStyle.PNG_OBSIDIAN_NEBULA -> StaticImageBackground(
                    resId = R.drawable.nox_bg_obsidian_nebula,
                    isDark = isDark,
                )
                AppBackgroundStyle.PNG_GOLD_ECLIPSE -> StaticImageBackground(
                    resId = R.drawable.nox_bg_gold_eclipse,
                    isDark = isDark,
                )
                AppBackgroundStyle.PNG_AMETHYST_HORIZON -> StaticImageBackground(
                    resId = R.drawable.nox_bg_amethyst_horizon,
                    isDark = isDark,
                )
                AppBackgroundStyle.PNG_MIDNIGHT_PRISM -> StaticImageBackground(
                    resId = R.drawable.nox_bg_midnight_prism,
                    isDark = isDark,
                )
                AppBackgroundStyle.CUSTOM_PNG -> StaticFileImageBackground(
                    filePath = uiPreferences.customBackgroundPngPath.collectAsState().value,
                    isDark = isDark,
                    isAmoled = amoled,
                    dimAlphaPercent = uiPreferences.customBackgroundDimAlpha.collectAsState().value,
                    blurRadiusDp = uiPreferences.customBackgroundBlurRadius.collectAsState().value,
                )
                AppBackgroundStyle.CUSTOM_GIF -> CustomGifBackground(
                    gifPath = uiPreferences.customBackgroundGifPath.collectAsState().value,
                    isDark = isDark,
                    isAmoled = amoled,
                    animate = shouldAnimateGif,
                    maxDimensionPx = customGifMaxDimPx,
                    dimAlphaPercent = uiPreferences.customBackgroundDimAlpha.collectAsState().value,
                    blurRadiusDp = uiPreferences.customBackgroundBlurRadius.collectAsState().value,
                )
            }
        }
        content()
    }
}

private data class CosmicParticle(
    val startXFraction: Float,
    val startYFraction: Float,
    val radiusDp: Float,
    val baseAlpha: Float,
    val speedYFractionPerSec: Float,
    val driftXFractionPerSec: Float,
    val swayAmplitudeDp: Float,
    val phase: Float,
    val angularSpeed: Float,
    val depthLayer: Int, // 0=distant, 1=mid, 2=near with halo
    val tone: Color,
    val haloTone: Color,
)

private fun halton(index: Int, base: Int): Float {
    var f = 1f
    var r = 0f
    var i = index
    while (i > 0) {
        f /= base.toFloat()
        r += f * (i % base)
        i /= base
    }
    return r
}

/**
 * Exclusive Project Nox cosmic background inspired directly by `projectnox.org` and
 * `identidade-mestre.json`: obsidian diagonal gradient, soft purple/indigo glows,
 * night vignette, and 38 three-depth cosmic snow/star particles.
 */
private val cosmicBackdropCache = ConcurrentHashMap<Int, ImageBitmap>(3)
private val cosmicParticleFieldCache = ConcurrentHashMap<Int, CosmicParticleField>(4)

@Composable
private fun NoxCosmicBackground(
    isDark: Boolean,
    isAmoled: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    // Pre-bake and share the 3 cosmic purple gradient bitmaps (~128 KB each) across screens so
    // pushing MangaScreen, SettingsScreen, or SupportUsScreen allocates 0 bitmaps mid-transition.
    val cachedBackdrop = remember(isDark, isAmoled) {
        val key = (if (isDark) 2 else 0) or (if (isAmoled) 1 else 0)
        cosmicBackdropCache.getOrPut(key) {
            buildCosmicBackdropBitmap(isDark = isDark, isAmoled = isAmoled)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val dstSize = IntSize(
                        width = size.width.roundToInt().coerceAtLeast(1),
                        height = size.height.roundToInt().coerceAtLeast(1),
                    )
                    onDrawBehind {
                        drawImage(
                            image = cachedBackdrop,
                            dstSize = dstSize,
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                },
        )

        // Dedicated leaf hardware layer for delicate white site-style flakes so 60 Hz ticks
        // never invalidate or recompose parent backgrounds, tabs, lists, or bottom bar.
        NoxCosmicParticlesLayer(
            isDark = isDark,
            animate = animate,
            reduced = reduced,
        )
    }
}

private fun buildCosmicBackdropBitmap(
    isDark: Boolean,
    isAmoled: Boolean,
): ImageBitmap {
    val w = 128
    val h = 256
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)

    val baseColors = if (isDark) {
        if (isAmoled) {
            // Preserve true AMOLED only when user selects solid NONE; for NOX_COSMIC keep the
            // approved v0.4.0 deep obsidian-purple nebula luminosity so the backdrop never crushes to pure black.
            intArrayOf(0xFF06030E.toInt(), 0xFF0E061C.toInt(), 0xFF070310.toInt())
        } else {
            intArrayOf(0xFF080412.toInt(), 0xFF100720.toInt(), 0xFF090414.toInt())
        }
    } else {
        intArrayOf(0xFFFAF8FF.toInt(), 0xFFF3ECFF.toInt(), 0xFFFAF8FF.toInt())
    }
    paint.shader = android.graphics.LinearGradient(
        0f, 0f, w.toFloat(), h.toFloat(),
        baseColors,
        null,
        android.graphics.Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

    val maxDim = h.toFloat()
    val minDim = w.toFloat()

    // Top cosmic purple nebula (restore approved v0.4.0 vibrant obsidian-purple glow)
    paint.shader = android.graphics.RadialGradient(
        w * 0.5f, h * 0.04f, maxDim * 0.56f,
        if (isDark) {
            if (isAmoled) {
                intArrayOf(0x387C3AED.toInt(), 0x1A4C1D95.toInt(), 0x00000000)
            } else {
                intArrayOf(0x3E7C3AED.toInt(), 0x1C4C1D95.toInt(), 0x00000000)
            }
        } else {
            intArrayOf(0x149333EA.toInt(), 0x06C4B5FD.toInt(), 0x00000000)
        },
        null,
        android.graphics.Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

    // Right-mid cosmic purple nebula
    paint.shader = android.graphics.RadialGradient(
        w * 0.94f, h * 0.42f, minDim * 0.62f,
        if (isDark) {
            if (isAmoled) {
                intArrayOf(0x329333EA.toInt(), 0x16581C87.toInt(), 0x00000000)
            } else {
                intArrayOf(0x369333EA.toInt(), 0x18581C87.toInt(), 0x00000000)
            }
        } else {
            intArrayOf(0x0E7C3AED.toInt(), 0x00000000)
        },
        null,
        android.graphics.Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

    // Bottom-left cosmic purple nebula
    paint.shader = android.graphics.RadialGradient(
        w * 0.08f, h * 0.88f, minDim * 0.62f,
        if (isDark) {
            if (isAmoled) {
                intArrayOf(0x2E7C3AED.toInt(), 0x143B0764.toInt(), 0x00000000)
            } else {
                intArrayOf(0x327C3AED.toInt(), 0x163B0764.toInt(), 0x00000000)
            }
        } else {
            intArrayOf(0x0CFBBF24.toInt(), 0x00000000)
        },
        null,
        android.graphics.Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

    if (isDark && !isAmoled) {
        paint.shader = android.graphics.RadialGradient(
            w * 0.5f, h * 0.45f, maxDim * 0.78f,
            intArrayOf(0x00000000, 0x60040309.toInt()),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    }

    return bmp.asImageBitmap()
}

@Composable
private fun NoxCosmicParticlesLayer(
    isDark: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    // Run particle ticks on native VSync cadence (0L) so slow-drifting flakes stay locked to
    // 60/90/120/144 Hz panels without artificial 16 ms frame skipping (0-alloc, leaf graphicsLayer).
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs = 0L)
    // Preserve full v0.4.0 particle density (42 particles + glowing halos) for NOX_COSMIC so
    // reduced power/background mode doesn't wash out the signature starfield presence.
    val particleCount = if (reduced) 36 else 42
    val field = remember(isDark, particleCount) {
        val key = (particleCount shl 1) or (if (isDark) 1 else 0)
        cosmicParticleFieldCache.getOrPut(key) {
            CosmicParticleField.create(particleCount, isDark)
        }
    }
    val fillPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
        }
    }
    val haloPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
        }
    }
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {},
    ) {
        val tSec = if (animate) timeMillisState.longValue * 0.001f else 8.5f
        val w = size.width
        val h = size.height
        val densityPx = density
        val canvas = drawContext.canvas.nativeCanvas
        val n = field.count
        var halosDrawn = 0
        for (i in 0 until n) {
            val rawY = (field.startY[i] + tSec * field.speedY[i]) % 1.06f
            val y = (rawY - 0.03f) * h
            val swayPx = sin(tSec * field.angularSpeed[i] + field.phase[i]) * (field.swayAmplitudeDp[i] * densityPx)
            var rawX = (field.startX[i] + tSec * field.driftX[i]) % 1f
            if (rawX < 0f) rawX += 1f
            val x = rawX * w + swayPx
            val twinkle = 0.84f + 0.16f * sin(tSec * field.angularSpeed[i] * 1.4f + field.phase[i])
            val alphaByte = ((field.baseAlpha[i] * twinkle) * 255f).toInt().coerceIn(0, 255)
            val rPx = field.radiusDp[i] * densityPx

            if (!reduced && field.depthLayer[i] == 2 && halosDrawn < 6) {
                halosDrawn++
                val haloAlpha = (alphaByte * 0.18f).toInt().coerceIn(0, 255)
                haloPaint.color = (field.haloRgb[i] and 0x00FFFFFF) or (haloAlpha shl 24)
                canvas.drawCircle(x, y, rPx * 1.9f, haloPaint)
            }
            fillPaint.color = (field.toneRgb[i] and 0x00FFFFFF) or (alphaByte shl 24)
            canvas.drawCircle(x, y, rPx, fillPaint)
        }
    }
}

private class CosmicParticleField(
    val count: Int,
    val startX: FloatArray,
    val startY: FloatArray,
    val radiusDp: FloatArray,
    val baseAlpha: FloatArray,
    val speedY: FloatArray,
    val driftX: FloatArray,
    val swayAmplitudeDp: FloatArray,
    val phase: FloatArray,
    val angularSpeed: FloatArray,
    val depthLayer: IntArray,
    val toneRgb: IntArray,
    val haloRgb: IntArray,
) {
    companion object {
        fun create(count: Int, isDark: Boolean): CosmicParticleField {
            val sx = FloatArray(count)
            val sy = FloatArray(count)
            val rad = FloatArray(count)
            val alpha = FloatArray(count)
            val spY = FloatArray(count)
            val drX = FloatArray(count)
            val sway = FloatArray(count)
            val ph = FloatArray(count)
            val ang = FloatArray(count)
            val layer = IntArray(count)
            val tone = IntArray(count)
            val halo = IntArray(count)

            for (idx in 0 until count) {
                val h1 = halton(idx + 5, 2)
                val h2 = halton(idx + 5, 3)
                val h3 = halton(idx + 5, 5)
                val l = when {
                    h3 < 0.38f -> 0
                    h3 < 0.78f -> 1
                    else -> 2
                }
                val (tColor, hColor) = if (isDark) {
                    // Exclusively white site-style delicate flakes on dark/AMOLED backgrounds.
                    0xFFFFFF to 0xFFFFFF
                } else {
                    0x6B21A8 to 0x6B21A8
                }
                sx[idx] = h1
                sy[idx] = h2
                layer[idx] = l
                tone[idx] = tColor
                halo[idx] = hColor
                when (l) {
                    0 -> {
                        rad[idx] = 0.55f + h1 * 0.30f
                        alpha[idx] = if (isDark) 0.28f + h2 * 0.22f else 0.10f + h2 * 0.08f
                        spY[idx] = 0.010f + h3 * 0.008f
                    }
                    1 -> {
                        rad[idx] = 0.80f + h1 * 0.35f
                        alpha[idx] = if (isDark) 0.48f + h2 * 0.24f else 0.14f + h2 * 0.10f
                        spY[idx] = 0.018f + h3 * 0.012f
                    }
                    else -> {
                        rad[idx] = 1.05f + h1 * 0.40f
                        alpha[idx] = if (isDark) 0.68f + h2 * 0.24f else 0.20f + h2 * 0.12f
                        spY[idx] = 0.026f + h3 * 0.016f
                    }
                }
                drX[idx] = (h3 - 0.5f) * 0.005f
                sway[idx] = (l + 1) * 3.2f
                ph[idx] = h1 * (2f * PI.toFloat())
                ang[idx] = 0.40f + h2 * 0.55f
            }
            return CosmicParticleField(count, sx, sy, rad, alpha, spY, drX, sway, ph, ang, layer, tone, halo)
        }
    }
}

@Composable
private fun AmoledStarsBackground(
    isDark: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    val baseColor = if (isDark) Color.Black else MaterialTheme.colorScheme.background
    Box(modifier = Modifier.fillMaxSize().background(baseColor)) {
        AmoledStarsParticlesLayer(
            isDark = isDark,
            animate = animate,
            reduced = reduced,
        )
    }
}

@Composable
private fun AmoledStarsParticlesLayer(
    isDark: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs = 0L)
    val starCount = if (reduced) 26 else 38
    val starXs = remember(starCount) { FloatArray(starCount) { halton(it + 3, 2) } }
    val starYs = remember(starCount) { FloatArray(starCount) { halton(it + 3, 3) } }
    val starPhases = remember(starCount) { FloatArray(starCount) { halton(it + 3, 5) * 6.283185f } }
    val starRadiiDp = remember(starCount) { FloatArray(starCount) { 0.60f + halton(it + 3, 7) * 0.75f } }
    val starRgb = if (isDark) 0xFFFFFF else MaterialTheme.colorScheme.primary.toArgb() and 0x00FFFFFF
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
        }
    }
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {},
    ) {
        val tSec = if (animate) timeMillisState.longValue * 0.001f else 8.5f
        val w = size.width
        val h = size.height
        val densityPx = density
        val canvas = drawContext.canvas.nativeCanvas
        for (i in 0 until starCount) {
            val twinkle = 0.42f + 0.54f * (0.5f + 0.5f * sin(tSec * 1.4f + starPhases[i]))
            val alpha = if (isDark) twinkle else twinkle * 0.24f
            val alphaByte = (alpha * 255f).toInt().coerceIn(0, 255)
            paint.color = starRgb or (alphaByte shl 24)
            canvas.drawCircle(starXs[i] * w, starYs[i] * h, starRadiiDp[i] * densityPx, paint)
        }
    }
}

@Composable
private fun StaticImageBackground(
    resId: Int,
    isDark: Boolean,
) {
    val context = LocalContext.current
    val request = remember(resId, context) {
        ImageRequest.Builder(context)
            .data(resId)
            .allowHardware(true)
            .build()
    }
    Box(modifier = Modifier.fillMaxSize()) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) Color.Black.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.45f)),
        )
    }
}

@Composable
private fun StaticFileImageBackground(
    filePath: String,
    isDark: Boolean,
    isAmoled: Boolean,
    dimAlphaPercent: Int = 45,
    blurRadiusDp: Int = 0,
) {
    val context = LocalContext.current
    val imageFile = remember(filePath) {
        filePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() in 1L..(24L * 1024L * 1024L) }
    }
    if (imageFile == null) {
        NoxCosmicBackground(
            isDark = isDark,
            isAmoled = isAmoled,
            animate = false,
            reduced = true,
        )
        return
    }
    val request = remember(imageFile, context) {
        ImageRequest.Builder(context)
            .data(imageFile)
            .size(CoilSize(1920, 1920))
            .precision(Precision.INEXACT)
            .crossfade(false)
            .allowHardware(true)
            .memoryCacheKey("png_${imageFile.name}_${imageFile.lastModified()}")
            .build()
    }
    val scrimAlpha = (dimAlphaPercent.coerceIn(0, 85)) / 100f
    val blurDp = blurRadiusDp.coerceIn(0, 16)
    val imgMod = if (blurDp > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.fillMaxSize().blur(blurDp.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle)
    } else {
        Modifier.fillMaxSize()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isDark && isAmoled) Color.Black else MaterialTheme.colorScheme.background),
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = imgMod,
        )
        if (scrimAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (isDark) Color.Black.copy(alpha = scrimAlpha)
                        else Color.White.copy(alpha = scrimAlpha),
                    ),
            )
        }
    }
}

@Composable
private fun CustomGifBackground(
    gifPath: String,
    isDark: Boolean,
    isAmoled: Boolean,
    animate: Boolean,
    maxDimensionPx: Int = 900,
    dimAlphaPercent: Int = 45,
    blurRadiusDp: Int = 0,
) {
    val context = LocalContext.current
    val gifFile = remember(gifPath) {
        gifPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() in 1L..(24L * 1024L * 1024L) }
    }
    if (gifFile == null) {
        NoxCosmicBackground(
            isDark = isDark,
            isAmoled = isAmoled,
            animate = false,
            reduced = true,
        )
        return
    }

    // Decode once per (file, maxDimensionPx) off the main thread and keep the same Drawable across
    // pause/resume transitions so navigating between screens resumes immediately without re-decoding.
    val decodedDrawable by produceState<Drawable?>(initialValue = null, gifFile, maxDimensionPx) {
        value = withContext(Dispatchers.IO) {
            decodeCustomGifDrawable(context = context, file = gifFile, maxDimensionPx = maxDimensionPx)
        }
    }

    val drawable = decodedDrawable
    if (drawable == null) {
        NoxCosmicBackground(
            isDark = isDark,
            isAmoled = isAmoled,
            animate = false,
            reduced = true,
        )
        return
    }

    LaunchedEffect(drawable, animate) {
        val animatable = drawable as? Animatable ?: return@LaunchedEffect
        if (animate) {
            if (!animatable.isRunning) animatable.start()
        } else {
            if (animatable.isRunning) animatable.stop()
        }
    }

    DisposableEffect(drawable) {
        onDispose {
            (drawable as? Animatable)?.stop()
            drawable.callback = null
        }
    }

    val scrimAlpha = (dimAlphaPercent.coerceIn(0, 85)) / 100f
    val blurDp = blurRadiusDp.coerceIn(0, 16)
    val gifMod = if (blurDp > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.fillMaxSize().blur(blurDp.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle)
    } else {
        Modifier.fillMaxSize()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isDark && isAmoled) Color.Black else MaterialTheme.colorScheme.background),
    ) {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageDrawable(drawable)
                    if (animate) (drawable as? Animatable)?.start()
                }
            },
            update = { view ->
                if (view.drawable !== drawable) {
                    view.setImageDrawable(drawable)
                }
                val animatable = drawable as? Animatable
                if (animate) {
                    if (animatable != null && !animatable.isRunning) animatable.start()
                } else {
                    if (animatable != null && animatable.isRunning) animatable.stop()
                }
            },
            onRelease = { view ->
                (view.drawable as? Animatable)?.stop()
                view.setImageDrawable(null)
            },
            modifier = gifMod,
        )
        if (scrimAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (isDark) Color.Black.copy(alpha = scrimAlpha)
                        else Color.White.copy(alpha = scrimAlpha),
                    ),
            )
        }
    }
}

private suspend fun decodeCustomGifDrawable(
    context: Context,
    file: File,
    maxDimensionPx: Int,
): Drawable? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(file)
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0 && (w > maxDimensionPx || h > maxDimensionPx)) {
                    val scale = maxDimensionPx.toFloat() / maxOf(w, h).toFloat()
                    val targetW = (w * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (h * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        }.getOrNull()
        if (decoded != null) {
            if (decoded is AnimatedImageDrawable) {
                decoded.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            return decoded
        }
    }
    return runCatching {
        val loader = SingletonImageLoader.get(context)
        val req = ImageRequest.Builder(context)
            .data(file)
            .size(maxDimensionPx)
            .crossfade(false)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .repeatCount(MovieDrawable.REPEAT_INFINITE)
            .build()
        val res = loader.execute(req)
        res.image?.asDrawable(context.resources)
    }.getOrNull()
}
