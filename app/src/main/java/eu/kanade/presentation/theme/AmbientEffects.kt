/*
 * Adapted selectively from kiritsuguxs/yomotsu v0.24.0 (Apache License 2.0)
 * https://github.com/kiritsuguxs/yomotsu
 */
package eu.kanade.presentation.theme

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import kotlinx.coroutines.isActive
import tachiyomi.i18n.MR
import tachiyomi.i18n.ambient_aurora
import tachiyomi.i18n.ambient_embers
import tachiyomi.i18n.ambient_fireflies
import tachiyomi.i18n.ambient_fireworks
import tachiyomi.i18n.ambient_level_high
import tachiyomi.i18n.ambient_level_low
import tachiyomi.i18n.ambient_level_medium
import tachiyomi.i18n.ambient_off
import tachiyomi.i18n.ambient_rain
import tachiyomi.i18n.ambient_sakura
import tachiyomi.i18n.ambient_shooting_stars
import tachiyomi.i18n.ambient_snow
import tachiyomi.i18n.ambient_strength
import tachiyomi.i18n.ambient_title
import tachiyomi.presentation.core.components.material.LocalScreenBackdrop
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Allows opaque full-screen overlays (reader, player, modal) to suppress ambient rendering. */
val LocalAmbientEffectsSuppressed = staticCompositionLocalOf { false }

internal const val AMBIENT_MAX_FRAME_DELTA_NANOS = 50_000_000L

internal fun advanceEffectClockSeconds(currentSeconds: Float, lastNanos: Long, frameNanos: Long): Float {
    if (lastNanos == 0L || frameNanos <= lastNanos) return currentSeconds
    val dtNanos = (frameNanos - lastNanos).coerceIn(0L, AMBIENT_MAX_FRAME_DELTA_NANOS)
    return currentSeconds + dtNanos / 1_000_000_000f
}

internal fun resolveAmbientParticleCount(
    effect: Int,
    intensity: Int,
    preview: Boolean,
    reducedQuality: Boolean,
    softwareRenderer: Boolean = false,
): Int {
    if (preview) return if (effect == 5) 22 else 20
    val lvl = intensity.coerceIn(1, 3)
    val base = if (effect == 5) 24 + 18 * lvl else 14 + 14 * lvl
    val qualityFactor = when {
        softwareRenderer && reducedQuality -> 0.45f
        softwareRenderer -> 0.55f
        reducedQuality -> 0.65f
        else -> 1f
    }
    val scaled = (base * qualityFactor).roundToInt()
    val minCount = if (effect == 5 && softwareRenderer) 14 else 10
    return scaled.coerceIn(minCount, 60)
}

@Composable
internal fun WithEffects(content: @Composable () -> Unit) {
    val prefs = remember { Injekt.get<UiPreferences>() }
    val effect by prefs.ambientEffect.collectAsState()
    val animationsEnabled by prefs.backgroundAnimationsEnabled.collectAsState()
    val suppressed = LocalAmbientEffectsSuppressed.current
    val layer: (@Composable () -> Unit)? = if (effect in 1..8 && animationsEnabled && !suppressed) {
        val intensity by prefs.ambientIntensity.collectAsState()
        val profile by prefs.performanceProfile.collectAsState()
        val customMode by prefs.backgroundAnimationMode.collectAsState()
        val context = LocalContext.current
        val softwareRenderer = remember { DevicePerformanceTier.isSoftwareRenderer() }
        val reducedQuality = remember(profile, customMode, animationsEnabled, context) {
            DevicePerformanceTier.resolveAnimationMode(
                profile = profile,
                customMode = customMode,
                animationsEnabled = animationsEnabled,
                context = context,
            ) == BackgroundAnimationMode.REDUCED
        }
        val frameIntervalMs = remember(softwareRenderer, reducedQuality) {
            DevicePerformanceTier.resolveAmbientFrameIntervalMs(softwareRenderer, reducedQuality)
        }
        val clock = effectClock(minIntervalMs = frameIntervalMs)
        val draw: @Composable () -> Unit = remember(effect, intensity, reducedQuality, softwareRenderer, clock) {
            {
                Particles(
                    effect = effect,
                    level = intensity,
                    clock = clock,
                    preview = false,
                    reducedQuality = reducedQuality,
                    softwareRenderer = softwareRenderer,
                )
            }
        }
        draw
    } else {
        null
    }
    CompositionLocalProvider(LocalScreenBackdrop provides layer, content = content)
}

@Composable
internal fun powerSaving(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                saving = power?.isPowerSaveMode == true
            }
        }
        context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }
    return saving
}

@Composable
internal fun effectClock(
    saving: Boolean = powerSaving(),
    active: Boolean = true,
    minIntervalMs: Long = 0L,
): State<Float> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val seconds = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lifecycle, saving, active, minIntervalMs) {
        if (!saving && active) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var lastTickNanos = 0L
                var lastFrameNanos = 0L
                var emaFrameMs = 16.6f
                while (isActive) {
                    if (!ValueAnimator.areAnimatorsEnabled()) {
                        lastTickNanos = 0L
                        lastFrameNanos = 0L
                        kotlinx.coroutines.delay(500L)
                        continue
                    }
                    // Adaptive frame pacing: prevent saturating software renderers / slow GPUs.
                    val adaptiveIntervalMs = when {
                        minIntervalMs >= 33L -> minIntervalMs
                        emaFrameMs > 30f -> 40L
                        emaFrameMs > 24f -> 33L
                        else -> minIntervalMs
                    }
                    if (adaptiveIntervalMs > 0L && lastTickNanos > 0L) {
                        val elapsedMs = (System.nanoTime() - lastTickNanos) / 1_000_000L
                        val waitMs = adaptiveIntervalMs - elapsedMs - 2L
                        if (waitMs > 4L) {
                            kotlinx.coroutines.delay(waitMs)
                        }
                    }
                    val now = withFrameNanos { it }
                    if (lastFrameNanos > 0L && now > lastFrameNanos) {
                        val dtMs = ((now - lastFrameNanos) / 1_000_000f).coerceIn(1f, 200f)
                        emaFrameMs = emaFrameMs * 0.85f + dtMs * 0.15f
                    }
                    lastFrameNanos = now
                    val minNanos = adaptiveIntervalMs * 1_000_000L
                    if (minNanos <= 0L || lastTickNanos == 0L || (now - lastTickNanos) >= minNanos) {
                        seconds.floatValue = advanceEffectClockSeconds(seconds.floatValue, lastTickNanos, now)
                        lastTickNanos = now
                    }
                }
            }
        }
    }
    return seconds
}

@Composable
internal fun EffectPicker(prefs: UiPreferences) {
    val selected by prefs.ambientEffect.collectAsState()
    val strength by prefs.ambientIntensity.collectAsState()
    val names = listOf(
        stringResource(MR.strings.ambient_off),
        stringResource(MR.strings.ambient_snow),
        stringResource(MR.strings.ambient_sakura),
        stringResource(MR.strings.ambient_aurora),
        stringResource(MR.strings.ambient_fireflies),
        stringResource(MR.strings.ambient_rain),
        stringResource(MR.strings.ambient_shooting_stars),
        stringResource(MR.strings.ambient_embers),
        stringResource(MR.strings.ambient_fireworks),
    )
    val levels = listOf(
        stringResource(MR.strings.ambient_level_low),
        stringResource(MR.strings.ambient_level_medium),
        stringResource(MR.strings.ambient_level_high),
    )
    val still = remember { mutableFloatStateOf(1.3f) }
    val clock = effectClock(active = selected != 0)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(
            stringResource(MR.strings.ambient_title),
            Modifier.padding(horizontal = 16.dp),
            color = colors.primary,
            style = MaterialTheme.typography.titleSmall,
        )
        LazyRow(
            modifier = Modifier.selectableGroup(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(names.size) { i ->
                val active = selected == i
                val shape = RoundedCornerShape(16.dp)
                Column(
                    Modifier
                        .width(94.dp)
                        .clip(shape)
                        .selectable(active, role = Role.RadioButton) { prefs.ambientEffect.set(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(112.dp)
                            .clip(shape)
                            .background(colors.background)
                            .border(
                                if (active) 2.dp else 1.dp,
                                if (active) colors.primary else colors.outlineVariant,
                                shape,
                            ),
                    ) {
                        if (i != 0) Particles(i, strength, if (active) clock else still, preview = true, reducedQuality = false)
                    }
                    Text(
                        names[i],
                        Modifier.padding(vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) colors.primary else colors.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
        if (selected != 0) {
            Text(
                stringResource(MR.strings.ambient_strength),
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.labelLarge,
            )
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                levels.forEachIndexed { index, label ->
                    FilterChip(
                        selected = strength == index + 1,
                        onClick = { prefs.ambientIntensity.set(index + 1) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

private class AuroraShaderCache {
    var width: Float = -1f
    var accentRgb: Int = 0
    var alphaScale: Float = -1f
    val shaders = arrayOfNulls<RadialGradient>(3)

    fun ensure(w: Float, accentRgb: Int, alphaScale: Float) {
        if (width == w && this.accentRgb == accentRgb && alphaScale == this.alphaScale && shaders[0] != null) return
        width = w
        this.accentRgb = accentRgb
        this.alphaScale = alphaScale
        val radius = (w * 0.82f).coerceAtLeast(1f)
        val peakAlpha = ((alphaScale * 0.48f) * 255f).roundToInt().coerceIn(0, 255)
        for (i in 0 until 3) {
            val rgb = if (i == 1) 0x21C9B0 else (accentRgb and 0x00FFFFFF)
            shaders[i] = RadialGradient(
                0f,
                0f,
                radius,
                intArrayOf((peakAlpha shl 24) or rgb, rgb),
                null,
                Shader.TileMode.CLAMP,
            )
        }
    }
}

private class AmbientDrawBuffers {
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    val auroraCache = AuroraShaderCache()
    // 3 depth buckets for batched nativeCanvas.drawLines (max 60 drops * 4 floats = 240 floats)
    val rainLines0 = FloatArray(60 * 4)
    val rainLines1 = FloatArray(60 * 4)
    val rainLines2 = FloatArray(60 * 4)
}

@Composable
private fun Particles(
    effect: Int,
    level: Int,
    clock: State<Float>,
    preview: Boolean = false,
    reducedQuality: Boolean = false,
    softwareRenderer: Boolean = false,
) {
    val seed = remember { Random(2027).let { r -> FloatArray(320) { r.nextFloat() } } }
    val buffers = remember { AmbientDrawBuffers() }
    val colors = MaterialTheme.colorScheme
    val isDarkSurface = colors.background.luminance() < 0.5f
    val inkRgb = colors.onBackground.toArgb() and 0x00FFFFFF
    val accentRgb = colors.primary.toArgb() and 0x00FFFFFF
    val secondaryRgb = LocalNoxSecondaryAccent.current.toArgb() and 0x00FFFFFF
    val rainRgb = if (isDarkSurface) 0xBFD8FE else 0x475569
    val starRgb = if (isDarkSurface) 0xFFFFFF else accentRgb
    val count = remember(effect, level, preview, reducedQuality, softwareRenderer) {
        resolveAmbientParticleCount(effect, level, preview, reducedQuality, softwareRenderer)
    }

    Canvas(
        if (softwareRenderer) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .graphicsLayer {}
        },
    ) {
        if (size.minDimension <= 0f) return@Canvas
        val t = clock.value
        val w = size.width
        val h = size.height
        val intensity = level.coerceIn(1, 3)
        val opacity = if (preview) 0.84f else 0.18f + 0.10f * intensity
        val unit = if (preview) 0.72.dp.toPx() else 1.dp.toPx()
        val canvas = drawContext.canvas.nativeCanvas
        val fill = buffers.fillPaint
        val stroke = buffers.strokePaint

        if (effect == 3) {
            buffers.auroraCache.ensure(w, accentRgb, opacity)
            val radius = w * 0.82f
            for (i in 0 until 3) {
                val cx = w * (0.5f + 0.42f * sin(t * 0.24f + i * 2f))
                val cy = h * (0.2f + 0.23f * i)
                fill.shader = buffers.auroraCache.shaders[i]
                canvas.save()
                canvas.translate(cx, cy)
                canvas.drawCircle(0f, 0f, radius, fill)
                canvas.restore()
            }
            fill.shader = null
            return@Canvas
        }

        if (effect == 5) {
            // Batched 3-depth Rain matching Desktop physical speed (0.85..1.30 screens/sec) — 3 drawLines calls total.
            var n0 = 0
            var n1 = 0
            var n2 = 0
            val l0 = buffers.rainLines0
            val l1 = buffers.rainLines1
            val l2 = buffers.rainLines2
            for (i in 0 until count) {
                val a = seed[i * 4]
                val b = seed[i * 4 + 1]
                val c = seed[i * 4 + 2]
                val speed = 0.85f + c * 0.45f
                val top = h * (((b + t * speed) % 1f + 1f) % 1f) - (16f * unit)
                val xRaw = a * w + top * 0.12f
                val left = ((xRaw % w) + w) % w
                val len = (if (preview) 10f + c * 7f else 15f + c * 11f) * unit
                val x2 = left + len * 0.12f
                val y2 = top + len
                when {
                    c < 0.33f -> {
                        l0[n0++] = left; l0[n0++] = top; l0[n0++] = x2; l0[n0++] = y2
                    }
                    c < 0.67f -> {
                        l1[n1++] = left; l1[n1++] = top; l1[n1++] = x2; l1[n1++] = y2
                    }
                    else -> {
                        l2[n2++] = left; l2[n2++] = top; l2[n2++] = x2; l2[n2++] = y2
                    }
                }
            }
            val rgb = if (preview) rainRgb else rainRgb
            stroke.strokeWidth = (if (preview) 0.9f else 1.2f) * unit
            if (n0 > 0) {
                stroke.color = ((opacity * 0.48f * 255f).roundToInt().coerceIn(0, 255) shl 24) or rgb
                canvas.drawLines(l0, 0, n0, stroke)
            }
            stroke.strokeWidth = (if (preview) 1.05f else 1.35f) * unit
            if (n1 > 0) {
                stroke.color = ((opacity * 0.72f * 255f).roundToInt().coerceIn(0, 255) shl 24) or rgb
                canvas.drawLines(l1, 0, n1, stroke)
            }
            stroke.strokeWidth = (if (preview) 1.25f else 1.55f) * unit
            if (n2 > 0) {
                stroke.color = ((opacity * 0.96f * 255f).roundToInt().coerceIn(0, 255) shl 24) or rgb
                canvas.drawLines(l2, 0, n2, stroke)
            }
            return@Canvas
        }

        if (effect == 6) {
            // Twinkling starfield + glowing meteors (zero allocations per frame)
            for (i in 0 until count) {
                val a = seed[i * 4]
                val b = seed[i * 4 + 1]
                val c = seed[i * 4 + 2]
                val phase = seed[i * 4 + 3] * 6.283185f
                val r = (0.65f + c * 1.15f) * unit
                val twinkle = (0.45f + 0.55f * sin(t * (1.1f + c * 1.3f) + phase)).coerceIn(0f, 1f)
                val alphaByte = (opacity * (0.4f + 0.6f * c) * twinkle * 255f).roundToInt().coerceIn(0, 255)
                fill.color = (alphaByte shl 24) or starRgb
                canvas.drawCircle(a * w, b * h, r * 0.65f, fill)
            }
            val meteorCount = if (preview) 2 else (2 + intensity).coerceAtMost(5)
            val segments = 6
            for (i in 0 until meteorCount) {
                val cycle = (t * 0.34f + i * 0.37f) % 1f
                if (cycle < 0.48f) {
                    val prog = cycle / 0.48f
                    val headX = w * (0.12f + (i * 0.19f) % 0.58f + prog * 0.46f)
                    val headY = h * (0.06f + (i % 3) * 0.16f + prog * 0.34f)
                    val tailLen = (if (preview) 42f else 112f) * unit * (1f - prog * 0.3f)
                    val tailDx = tailLen
                    val tailDy = tailLen * 0.62f
                    val fade = ((1f - prog) * if (prog < 0.12f) prog / 0.12f else 1f).coerceIn(0f, 1f)
                    val mRgb = if (i % 3 == 2) secondaryRgb else starRgb
                    stroke.strokeWidth = (if (preview) 1.5f else 2.2f) * unit
                    for (s in 0 until segments) {
                        val f0 = s.toFloat() / segments
                        val f1 = (s + 1).toFloat() / segments
                        val segAlpha = (fade * opacity.coerceAtLeast(0.65f) * f1 * f1 * 255f).roundToInt().coerceIn(0, 255)
                        stroke.color = (segAlpha shl 24) or mRgb
                        canvas.drawLine(
                            headX - tailDx * (1f - f0),
                            headY - tailDy * (1f - f0),
                            headX - tailDx * (1f - f1),
                            headY - tailDy * (1f - f1),
                            stroke,
                        )
                    }
                    val headAlpha = (fade * (opacity * 1.4f).coerceAtMost(1f) * 255f).roundToInt().coerceIn(0, 255)
                    fill.color = (headAlpha shl 24) or starRgb
                    canvas.drawCircle(headX, headY, (if (preview) 2.2f else 3.3f) * unit, fill)
                }
            }
            return@Canvas
        }

        if (effect == 8) {
            // Fireworks (zero allocations)
            val bursts = if (preview) 2 else (intensity + 1).coerceAtMost(4)
            stroke.strokeWidth = 1.4f * unit
            for (i in 0 until bursts) {
                val a = seed[i * 4]
                val b = seed[i * 4 + 1]
                val c = seed[i * 4 + 2]
                val phase = seed[i * 4 + 3] * 6.283185f
                val f = (t * 0.45f + a) % 1f
                if (f < 0.72f) {
                    val radius = size.minDimension * 0.26f * sqrt(f)
                    val ox = w * (0.16f + 0.68f * b)
                    val oy = h * (0.12f + 0.62f * c + 0.13f * f * f)
                    val aByte = (opacity * (1f - f / 0.72f) * 255f).roundToInt().coerceIn(0, 255)
                    stroke.color = (aByte shl 24) or (if (i % 2 == 0) accentRgb else secondaryRgb)
                    for (k in 0 until 16) {
                        val angle = k * 0.392699f + phase
                        val dx = cos(angle) * radius
                        val dy = sin(angle) * radius
                        canvas.drawLine(ox + dx * 0.78f, oy + dy * 0.78f, ox + dx, oy + dy, stroke)
                    }
                }
            }
            return@Canvas
        }

        for (i in 0 until count) {
            val a = seed[i * 4]
            val b = seed[i * 4 + 1]
            val c = seed[i * 4 + 2]
            val phase = seed[i * 4 + 3] * 6.283185f
            val r = (0.65f + c * 1.35f) * unit
            val alpha = opacity * (0.4f + 0.6f * c)
            val x = ((w * a + sin(t * 0.7f + phase) * unit * 12f) % w + w) % w
            val y = h * (((b + t * (0.042f + c * 0.06f)) % 1f + 1f) % 1f)
            when (effect) {
                1 -> {
                    fill.color = ((alpha * 255f).roundToInt().coerceIn(0, 255) shl 24) or inkRgb
                    canvas.drawCircle(x, y, r, fill)
                }
                2 -> {
                    fill.color = ((alpha * 255f).roundToInt().coerceIn(0, 255) shl 24) or 0xEF88B5
                    canvas.save()
                    canvas.translate(x, y)
                    canvas.rotate(phase * 60f + t * 48f)
                    canvas.drawOval(-r, -2f * r, r, 2f * r, fill)
                    canvas.restore()
                }
                4 -> {
                    val py = h * b + sin(t + phase) * 10f * unit
                    val glow = alpha * (0.55f + 0.45f * sin(phase + t * 1.6f))
                    fill.color = ((glow * 0.22f * 255f).roundToInt().coerceIn(0, 255) shl 24) or 0xE9CF52
                    canvas.drawCircle(x, py, 3f * r, fill)
                    fill.color = ((glow * 255f).roundToInt().coerceIn(0, 255) shl 24) or 0xE9CF52
                    canvas.drawCircle(x, py, r, fill)
                }
                7 -> {
                    val fadeY = (y / h.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    fill.color = ((alpha * fadeY * 255f).roundToInt().coerceIn(0, 255) shl 24) or 0xFF8643
                    canvas.drawCircle(x, h - y, r, fill)
                }
            }
        }
    }
}
