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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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

    val isDark = isSystemInDarkTheme()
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
                )
                AppBackgroundStyle.CUSTOM_GIF -> CustomGifBackground(
                    gifPath = uiPreferences.customBackgroundGifPath.collectAsState().value,
                    isDark = isDark,
                    isAmoled = amoled,
                    animate = shouldAnimateGif,
                    maxDimensionPx = customGifMaxDimPx,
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
@Composable
private fun NoxCosmicBackground(
    isDark: Boolean,
    isAmoled: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    // Drive flake motion at native display VSync (0ms artificial throttle) inside an isolated
    // leaf Canvas with zero per-frame allocations so Balanced mode stays butter-smooth at 60/90/120 Hz.
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs = 0L)

    val particleCount = if (reduced) 30 else 44
    val field = remember(isDark, particleCount) {
        CosmicParticleField.create(particleCount, isDark)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Static gradient backdrop cached on its own GPU layer so particle ticks never re-rasterize gradients.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    // Restored from stable v0.3.7: deep AMOLED black with subtle cosmic purple atmosphere.
                    val baseColors = if (isDark) {
                        if (isAmoled) {
                            listOf(Color.Black, Color(0xFF040208), Color.Black)
                        } else {
                            listOf(Color(0xFF090611), Color(0xFF07050D), Color(0xFF0D0916))
                        }
                    } else {
                        listOf(Color(0xFFFAF8FF), Color(0xFFF3ECFF), Color(0xFFFAF8FF))
                    }
                    val bgBrush = Brush.linearGradient(
                        colors = baseColors,
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    )
                    val topGlowCenter = Offset(size.width * 0.5f, size.height * 0.05f)
                    val topGlowRadius = (size.maxDimension * 0.58f).coerceAtLeast(1f)
                    val topGlowBrush = Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(Color(0x2A8B5CF6), Color(0x106366F1), Color.Transparent)
                        } else {
                            listOf(Color(0x149333EA), Color(0x06C4B5FD), Color.Transparent)
                        },
                        center = topGlowCenter,
                        radius = topGlowRadius,
                    )
                    val sideGlowCenter = Offset(size.width * 0.92f, size.height * 0.34f)
                    val sideGlowRadius = (size.minDimension * 0.72f).coerceAtLeast(1f)
                    val sideGlowBrush = Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(Color(0x249333EA), Color(0x0C4F46E5), Color.Transparent)
                        } else {
                            listOf(Color(0x0E7C3AED), Color.Transparent)
                        },
                        center = sideGlowCenter,
                        radius = sideGlowRadius,
                    )
                    val bottomGlowCenter = Offset(size.width * 0.14f, size.height * 0.88f)
                    val bottomGlowRadius = (size.minDimension * 0.72f).coerceAtLeast(1f)
                    val bottomGlowBrush = Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(Color(0x227C3AED), Color(0x0D30174B), Color.Transparent)
                        } else {
                            listOf(Color(0x0CFBBF24), Color.Transparent)
                        },
                        center = bottomGlowCenter,
                        radius = bottomGlowRadius,
                    )
                    val vignetteBrush = if (isDark && !isAmoled) {
                        Brush.radialGradient(
                            colors = listOf(Color.Transparent, Color(0x70040309)),
                            center = Offset(size.width * 0.5f, size.height * 0.45f),
                            radius = (size.maxDimension * 0.78f).coerceAtLeast(1f),
                        )
                    } else {
                        null
                    }

                    onDrawBehind {
                        drawRect(brush = bgBrush)
                        drawCircle(brush = topGlowBrush, radius = topGlowRadius, center = topGlowCenter)
                        drawCircle(brush = sideGlowBrush, radius = sideGlowRadius, center = sideGlowCenter)
                        drawCircle(brush = bottomGlowBrush, radius = bottomGlowRadius, center = bottomGlowCenter)
                        if (vignetteBrush != null) {
                            drawRect(brush = vignetteBrush)
                        }
                    }
                },
        )

        // Zero-allocation primitive-array Canvas: never allocates Color/Offset/List objects per frame.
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
        Canvas(modifier = Modifier.fillMaxSize()) {
            val tSec = if (animate) timeMillisState.longValue * 0.001f else 8.5f
            val w = size.width
            val h = size.height
            val densityPx = density
            val canvas = drawContext.canvas.nativeCanvas
            val n = field.count
            for (i in 0 until n) {
                val rawY = (field.startY[i] + tSec * field.speedY[i]) % 1.06f
                val y = (rawY - 0.03f) * h
                val swayPx = sin(tSec * field.angularSpeed[i] + field.phase[i]) * (field.swayAmplitudeDp[i] * densityPx)
                var rawX = (field.startX[i] + tSec * field.driftX[i]) % 1f
                if (rawX < 0f) rawX += 1f
                val x = rawX * w + swayPx
                val twinkle = 0.82f + 0.18f * sin(tSec * field.angularSpeed[i] * 1.6f + field.phase[i])
                val alphaByte = ((field.baseAlpha[i] * twinkle) * 255f).toInt().coerceIn(0, 255)
                val rPx = field.radiusDp[i] * densityPx

                if (field.depthLayer[i] >= 1) {
                    val haloAlpha = ((alphaByte * if (field.depthLayer[i] == 2) 0.30f else 0.16f)).toInt().coerceIn(0, 255)
                    haloPaint.color = (field.haloRgb[i] and 0x00FFFFFF) or (haloAlpha shl 24)
                    canvas.drawCircle(x, y, rPx * 2.4f, haloPaint)
                }
                fillPaint.color = (field.toneRgb[i] and 0x00FFFFFF) or (alphaByte shl 24)
                canvas.drawCircle(x, y, rPx, fillPaint)
            }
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
                val hueRoll = halton(idx + 17, 7)
                val (tColor, hColor) = if (isDark) {
                    when {
                        hueRoll < 0.44f -> 0xF8FAFC to 0xE2D9F5
                        hueRoll < 0.76f -> 0xDEC8FF to 0xA855F7
                        hueRoll < 0.89f -> 0xC7D2FE to 0x818CF8
                        else -> 0xFEF08A to 0xFBBF24
                    }
                } else {
                    when {
                        hueRoll < 0.65f -> 0x7C3AED to 0xC4B5FD
                        hueRoll < 0.88f -> 0x6B21A8 to 0xDDD6FE
                        else -> 0xD97706 to 0xFDE68A
                    }
                }
                sx[idx] = h1
                sy[idx] = h2
                layer[idx] = l
                tone[idx] = tColor
                halo[idx] = hColor
                when (l) {
                    0 -> {
                        rad[idx] = 0.95f + h1 * 0.45f
                        alpha[idx] = if (isDark) 0.36f + h2 * 0.24f else 0.10f + h2 * 0.08f
                        spY[idx] = 0.011f + h3 * 0.009f
                    }
                    1 -> {
                        rad[idx] = 1.35f + h1 * 0.55f
                        alpha[idx] = if (isDark) 0.58f + h2 * 0.26f else 0.14f + h2 * 0.10f
                        spY[idx] = 0.020f + h3 * 0.015f
                    }
                    else -> {
                        rad[idx] = 1.85f + h1 * 0.65f
                        alpha[idx] = if (isDark) 0.76f + h2 * 0.22f else 0.20f + h2 * 0.12f
                        spY[idx] = 0.030f + h3 * 0.020f
                    }
                }
                drX[idx] = (h3 - 0.5f) * 0.006f
                sway[idx] = (l + 1) * 5.0f
                ph[idx] = h1 * (2f * PI.toFloat())
                ang[idx] = 0.45f + h2 * 0.65f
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
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs = 0L)
    val starCount = if (reduced) 26 else 38
    val starXs = remember(starCount) { FloatArray(starCount) { halton(it + 3, 2) } }
    val starYs = remember(starCount) { FloatArray(starCount) { halton(it + 3, 3) } }
    val starPhases = remember(starCount) { FloatArray(starCount) { halton(it + 3, 5) * 6.283185f } }
    val starRadiiDp = remember(starCount) { FloatArray(starCount) { 0.95f + halton(it + 3, 7) * 1.45f } }
    val baseColor = if (isDark) Color.Black else MaterialTheme.colorScheme.background
    val starRgb = if (isDark) 0xE9D5FF else MaterialTheme.colorScheme.primary.toArgb() and 0x00FFFFFF
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(baseColor)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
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
) {
    val context = LocalContext.current
    val imageFile = remember(filePath) {
        filePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() in 1L..(16L * 1024L * 1024L) }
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
            .crossfade(false)
            .allowHardware(true)
            .memoryCacheKey("png_${imageFile.name}")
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
private fun CustomGifBackground(
    gifPath: String,
    isDark: Boolean,
    isAmoled: Boolean,
    animate: Boolean,
    maxDimensionPx: Int = 900,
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

    Box(modifier = Modifier.fillMaxSize()) {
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
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) Color.Black.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.45f)),
        )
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
