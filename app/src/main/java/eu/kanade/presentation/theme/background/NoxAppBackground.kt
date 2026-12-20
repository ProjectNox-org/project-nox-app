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
    intervalMs: Long = BACKGROUND_FRAME_INTERVAL_MS,
): LongState {
    val timeMillisState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(animate, intervalMs) {
        if (!animate) return@LaunchedEffect
        val baseTimeMs = timeMillisState.longValue
        val startNanos = withFrameNanos { it }
        var lastDispatchedNanos = startNanos
        val minIntervalNanos = intervalMs.coerceAtLeast(16L) * 1_000_000L
        while (true) {
            withFrameNanos { frameNanos ->
                val deltaNanos = frameNanos - lastDispatchedNanos
                if (deltaNanos >= minIntervalNanos) {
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
    val intervalMs = if (reduced) BACKGROUND_REDUCED_FRAME_INTERVAL_MS else BACKGROUND_FRAME_INTERVAL_MS
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs)

    val particleCount = if (reduced) 14 else 38
    val particles = remember(isDark, particleCount) {
        List(particleCount) { idx ->
            val h1 = halton(idx + 5, 2)
            val h2 = halton(idx + 5, 3)
            val h3 = halton(idx + 5, 5)
            val layer = when {
                h3 < 0.42f -> 0
                h3 < 0.82f -> 1
                else -> 2
            }
            val hueRoll = halton(idx + 17, 7)
            val (tone, halo) = if (isDark) {
                when {
                    hueRoll < 0.50f -> Color(0xFFF1F5F9) to Color(0xFFE2D9F5)
                    hueRoll < 0.82f -> Color(0xFFD8C6FF) to Color(0xFFB59AF5)
                    hueRoll < 0.94f -> Color(0xFFC7D2FE) to Color(0xFF818CF8)
                    else -> Color(0xFFFEF08A) to Color(0xFFFBBF24)
                }
            } else {
                when {
                    hueRoll < 0.65f -> Color(0xFF7C3AED) to Color(0xFFC4B5FD)
                    hueRoll < 0.88f -> Color(0xFF6B21A8) to Color(0xFFDDD6FE)
                    else -> Color(0xFFD97706) to Color(0xFFFDE68A)
                }
            }
            val (radius, alpha, speed) = when (layer) {
                0 -> Triple(0.55f + h1 * 0.35f, if (isDark) 0.20f + h2 * 0.22f else 0.08f + h2 * 0.08f, 0.008f + h3 * 0.008f)
                1 -> Triple(0.90f + h1 * 0.50f, if (isDark) 0.38f + h2 * 0.28f else 0.12f + h2 * 0.10f, 0.015f + h3 * 0.014f)
                else -> Triple(1.25f + h1 * 0.55f, if (isDark) 0.58f + h2 * 0.30f else 0.16f + h2 * 0.12f, 0.024f + h3 * 0.018f)
            }
            CosmicParticle(
                startXFraction = h1,
                startYFraction = h2,
                radiusDp = radius,
                baseAlpha = alpha,
                speedYFractionPerSec = speed,
                driftXFractionPerSec = (h3 - 0.5f) * 0.005f,
                swayAmplitudeDp = (layer + 1) * 4.5f,
                phase = h1 * (2f * PI.toFloat()),
                angularSpeed = 0.45f + h2 * 0.65f,
                depthLayer = layer,
                tone = tone,
                haloTone = halo,
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Static gradient backdrop cached on its own GPU layer so particle ticks never re-rasterize gradients.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val baseColors = if (isDark) {
                        if (isAmoled) {
                            listOf(Color.Black, Color.Black, Color.Black)
                        } else {
                            listOf(Color(0xFF140C26), Color(0xFF110A20), Color(0xFF1D1134))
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
                            listOf(Color(0x228B5CF6), Color(0x0D6366F1), Color.Transparent)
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
                            listOf(Color(0x1C9333EA), Color(0x0A4F46E5), Color.Transparent)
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
                            listOf(Color(0x1A7C3AED), Color(0x0A30174B), Color.Transparent)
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
                        if (!isAmoled) {
                            drawCircle(brush = topGlowBrush, radius = topGlowRadius, center = topGlowCenter)
                            drawCircle(brush = sideGlowBrush, radius = sideGlowRadius, center = sideGlowCenter)
                            drawCircle(brush = bottomGlowBrush, radius = bottomGlowRadius, center = bottomGlowCenter)
                            if (vignetteBrush != null) {
                                drawRect(brush = vignetteBrush)
                            }
                        }
                    }
                },
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val tSec = if (animate) timeMillisState.longValue / 1000f else 8.5f
            val w = size.width
            val h = size.height
            val densityPx = density
            for (p in particles) {
                val rawY = (p.startYFraction + tSec * p.speedYFractionPerSec) % 1.04f
                val y = (rawY - 0.02f) * h
                val swayPx = sin(tSec * p.angularSpeed + p.phase) * (p.swayAmplitudeDp * densityPx)
                val rawX = ((p.startXFraction + tSec * p.driftXFractionPerSec) % 1f + 1f) % 1f
                val x = rawX * w + swayPx
                val twinkle = 0.84f + 0.16f * sin(tSec * p.angularSpeed * 1.8f + p.phase)
                val alpha = (p.baseAlpha * twinkle).coerceIn(0f, 1f)
                val rPx = p.radiusDp * densityPx

                if (!reduced && p.depthLayer == 2) {
                    drawCircle(
                        color = p.haloTone.copy(alpha = (alpha * 0.24f).coerceIn(0f, 1f)),
                        radius = rPx * 2.2f,
                        center = Offset(x, y),
                    )
                }
                drawCircle(
                    color = p.tone.copy(alpha = alpha),
                    radius = rPx,
                    center = Offset(x, y),
                )
            }
        }
    }
}

@Composable
private fun AmoledStarsBackground(
    isDark: Boolean,
    animate: Boolean,
    reduced: Boolean,
) {
    val intervalMs = if (reduced) BACKGROUND_REDUCED_FRAME_INTERVAL_MS else BACKGROUND_FRAME_INTERVAL_MS
    val timeMillisState = rememberBackgroundClockState(animate, intervalMs)
    val starCount = if (reduced) 14 else 32
    val stars = remember(starCount) {
        List(starCount) { idx ->
            val x = halton(idx + 3, 2)
            val y = halton(idx + 3, 3)
            val phase = halton(idx + 3, 5) * 6.28f
            val r = 0.65f + halton(idx + 3, 7) * 1.15f
            Triple(Offset(x, y), r, phase)
        }
    }
    val baseColor = if (isDark) Color.Black else MaterialTheme.colorScheme.background
    val starColor = if (isDark) Color(0xFFE9D5FF) else MaterialTheme.colorScheme.primary

    Box(modifier = Modifier.fillMaxSize().background(baseColor)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val tSec = if (animate) timeMillisState.longValue / 1000f else 8.5f
            for ((pos, radiusDp, phase) in stars) {
                val twinkle = 0.35f + 0.55f * (0.5f + 0.5f * sin(tSec * 1.4f + phase))
                val alpha = if (isDark) twinkle else twinkle * 0.22f
                drawCircle(
                    color = starColor.copy(alpha = alpha),
                    radius = radiusDp.dp.toPx(),
                    center = Offset(pos.x * size.width, pos.y * size.height),
                )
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
