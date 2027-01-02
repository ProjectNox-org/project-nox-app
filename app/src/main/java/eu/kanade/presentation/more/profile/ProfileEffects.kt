/*
 * Adapted selectively from kiritsuguxs/yomotsu v0.24.0 (Apache License 2.0)
 * https://github.com/kiritsuguxs/yomotsu
 */
package eu.kanade.presentation.more.profile

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.theme.effectClock
import eu.kanade.presentation.theme.powerSaving
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.cos
import kotlin.math.sin

internal val LocalProfileClock = staticCompositionLocalOf<State<Float>?> { null }

@Composable
internal fun profileClock(): State<Float>? {
    val enabled by remember { Injekt.get<UiPreferences>() }.profileEffects.collectAsState()
    return if (enabled && ValueAnimator.areAnimatorsEnabled() && !powerSaving()) effectClock(saving = false) else null
}

internal data class ProfileEvents(val levelUp: Boolean, val trophies: Set<String>)

@Composable
internal fun profileEvents(level: Int, ids: Set<String>): ProfileEvents {
    val store = remember { Injekt.get<PreferenceStore>() }
    val highest = remember { store.getInt("profile_highest_seen_level", -1) }
    val seen = remember { store.getStringSet("profile_seen_trophies", emptySet()) }
    // Establish baseline on first visit so download fluctuations never spam unlock FX.
    val events = remember(level, ids) {
        val previous = highest.get()
        ProfileEvents(
            levelUp = previous >= 0 && level > previous,
            trophies = if (previous < 0) emptySet() else ids - seen.get(),
        )
    }
    LaunchedEffect(level, ids) {
        val old = seen.get()
        if (!old.containsAll(ids)) seen.set(old + ids)
        if (level > highest.get()) highest.set(level)
    }
    return events
}

@Composable
internal fun profileInk(colorStart: Color, colorEnd: Color): Brush {
    val background = MaterialTheme.colorScheme.background
    return remember(colorStart, colorEnd, background) {
        val dark = background.luminance() < 0.18f
        val stops = listOf(colorStart, colorEnd)
        val adjustPair = if (dark) stops.all { it.luminance() < 0.10f } else stops.all { it.luminance() > 0.28f }
        Brush.horizontalGradient(
            stops.map { it.adjustTitleContrast(dark, adjustPair) },
        )
    }
}

private fun Color.adjustTitleContrast(dark: Boolean, adjustPair: Boolean): Color {
    val light = luminance()
    val shift = when {
        adjustPair -> if (dark) 0.32f else -0.42f
        dark && light < 0.10f -> 0.34f * (1f - light / 0.10f)
        !dark && light > 0.28f -> -0.46f * (light - 0.28f) / 0.72f
        else -> return this
    }
    return copy(
        red = (red + shift).coerceIn(0f, 1f),
        green = (green + shift).coerceIn(0f, 1f),
        blue = (blue + shift).coerceIn(0f, 1f),
    )
}

internal fun Modifier.aura(clock: State<Float>?, color: Color, levelUp: Boolean): Modifier {
    if (clock == null) return this
    return drawBehind {
        val t = clock.value
        val radius = size.minDimension * 0.5f
        if (radius <= 0f) return@drawBehind
        val extent = radius * (1.48f + 0.08f * sin(t * 2f))
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.54f), Color.Transparent), radius = extent), extent)
        repeat(12) { i ->
            val phase = (i * 0.37f + t * 0.24f) % 1f
            val x = (if (i % 2 == 0) 1f else -1f) * radius * (1.1f + 0.32f * sin(i * 4f + t))
            drawCircle(color, 1.4.dp.toPx(), center + Offset(x, radius * (0.65f - phase * 2)), alpha = sin(phase * 3.14159f) * 0.8f)
        }
        if (levelUp && t < 1.6f) {
            val p = t / 1.6f
            repeat(28) { i ->
                val angle = i * 2.4f
                val distance = radius * (1f + p * (1f + i % 4 * 0.23f))
                drawCircle(lerp(color, Color.White, 0.45f), 2.dp.toPx(), center + Offset(cos(angle), sin(angle)) * distance, alpha = 1f - p)
            }
        }
    }
}

internal fun Modifier.avatarRing(clock: State<Float>?, brush: Brush, visible: Boolean): Modifier {
    if (!visible) return this
    return drawWithContent {
        drawContent()
        val width = 4.dp.toPx()
        rotate((clock?.value ?: 0f) * 22f) {
            drawCircle(brush, (size.minDimension - width) / 2, style = Stroke(width))
        }
    }
}

internal fun Modifier.sheen(clock: State<Float>?, strength: Float = 0.32f): Modifier {
    if (clock == null) return this
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val phase = (clock.value % 5f) / 1.4f
        if (phase < 1f) {
            val x = size.width * (phase * 1.6f - 0.3f)
            val w = size.width * 0.24f
            drawRect(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = strength), Color.Transparent),
                    x - w,
                    x + w,
                ),
                blendMode = BlendMode.SrcAtop,
            )
        }
    }
}

@Composable
internal fun entryFraction(): State<Float> {
    val active = LocalProfileClock.current != null
    val progress = remember(active) { Animatable(if (active) 0f else 1f) }
    LaunchedEffect(progress) { if (active) progress.animateTo(1f, tween(680)) }
    return progress.asState()
}

@Composable
internal fun countedValue(value: String): String {
    val match = Regex("^(\\d+)(\\s*/\\s*.*)$").find(value) ?: return value
    val count = match.groupValues[1].toIntOrNull() ?: return value
    val suffix = match.groupValues[2]
    val fraction by entryFraction()
    if (fraction >= 1f) return value
    return (count * fraction).toInt().toString() + suffix
}
