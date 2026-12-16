// Adapted from Tadami (https://github.com/andarcanum/Tadami-Aniyomi-fork), Apache-2.0.
package eu.kanade.presentation.theme.background

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private fun bgHash(seed: Float): Float = abs(sin(seed * 127.1f + 311.7f) * 43758.5453f) % 1f

private fun bgPingPong(timeMs: Long, durationMs: Long, from: Float, to: Float): Float {
    if (durationMs <= 0L) return from
    val cycle = durationMs * 2L
    val pos = ((timeMs % cycle) + cycle) % cycle
    val raw = if (pos <= durationMs) pos.toFloat() / durationMs else (cycle - pos).toFloat() / durationMs
    val eased = raw * raw * (3f - 2f * raw)
    return from + (to - from) * eased
}

@Composable
private fun rememberTadamiClockState(animate: Boolean, reduced: Boolean) = rememberBackgroundClockState(
    animate = animate,
    intervalMs = if (reduced) BACKGROUND_REDUCED_FRAME_INTERVAL_MS else BACKGROUND_FRAME_INTERVAL_MS,
)

@Composable
internal fun TadamiAuroraAmbientBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val glowOne = scheme.primary
    val glowTwo = scheme.tertiary
    val glowThree = scheme.secondary
    val baseBg = scheme.background
    val gradStart = glowOne.copy(alpha = if (isDark) 0.14f else 0.10f).compositeOver(baseBg)

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.verticalGradient(listOf(gradStart, baseBg))
                val r1 = (size.minDimension * 0.50f).coerceAtLeast(1f)
                val r2 = (size.minDimension * 0.44f).coerceAtLeast(1f)
                val r3 = (size.minDimension * 0.52f).coerceAtLeast(1f)
                val b1 = Brush.radialGradient(listOf(glowOne, Color.Transparent), Offset(r1, r1), r1)
                val b2 = Brush.radialGradient(listOf(glowTwo, Color.Transparent), Offset(r2, r2), r2)
                val b3 = Brush.radialGradient(listOf(glowThree, Color.Transparent), Offset(r3, r3), r3)
                val baseAlpha = if (isDark) 1f else 0.42f

                onDrawBehind {
                    drawRect(brush = bgBrush)
                    val t = if (animate) timeMs.longValue else 0L
                    val dx1 = bgPingPong(t, 26_000L, -0.08f, 0.10f)
                    val dy1 = bgPingPong(t, 30_000L, -0.05f, 0.04f)
                    val dx2 = bgPingPong(t, 22_000L, 0.08f, -0.06f)
                    val dy2 = bgPingPong(t, 28_000L, 0.02f, -0.08f)
                    val dx3 = bgPingPong(t, 20_000L, -0.03f, 0.05f)
                    val dy3 = bgPingPong(t, 24_000L, 0.06f, -0.04f)

                    val a1 = bgPingPong(t, 18_000L, 0.20f, 0.30f) * baseAlpha
                    val a2 = bgPingPong(t, 20_000L, 0.12f, 0.22f) * baseAlpha
                    val a3 = bgPingPong(t, 24_000L, 0.10f, 0.18f) * baseAlpha

                    withTransform({
                        translate(size.width * (0.22f + dx1) - r1, size.height * (0.20f + dy1) - r1)
                    }) { drawCircle(brush = b1, radius = r1, center = Offset(r1, r1), alpha = a1) }

                    withTransform({
                        translate(size.width * (0.82f + dx2) - r2, size.height * (0.45f + dy2) - r2)
                    }) { drawCircle(brush = b2, radius = r2, center = Offset(r2, r2), alpha = a2) }

                    withTransform({
                        translate(size.width * (0.35f + dx3) - r3, size.height * (0.78f + dy3) - r3)
                    }) { drawCircle(brush = b3, radius = r3, center = Offset(r3, r3), alpha = a3) }
                }
            },
    )
}

@Composable
internal fun TadamiVoidWeepingRedBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val timeMs = rememberTadamiClockState(animate, reduced)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) NoxWeepingVoidShader.getInstance() else null
    }
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val fallbackBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                    null
                } else {
                    val boxCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(Color(0xFF3A000A), Color(0xFF140004), Color(0xFF070001))
                        } else {
                            listOf(Color(0x55B00020), Color(0x1AB00020), Color(0xFFE9E1DC))
                        },
                        center = boxCenter,
                        radius = (size.minDimension * 0.75f).coerceAtLeast(1f),
                    )
                }
                onDrawBehind {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                        val t = if (animate) timeMs.longValue / 1000f else 0f
                        with(shader) { drawWeepingVoid(light = !isDark, time = t) }
                    } else if (fallbackBrush != null) {
                        drawRect(brush = fallbackBrush)
                    }
                }
            },
    )
}

@Composable
internal fun TadamiInkWaterBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) NoxInkWaterShader.getInstance() else null
    }
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val palette = inkWaterPalette(
                    accent = scheme.primary,
                    accentVariant = scheme.primaryContainer,
                    background = scheme.background,
                    dark = isDark,
                )
                onDrawBehind {
                    drawRect(color = palette.background)
                    val t = if (animate) timeMs.longValue / 1000f else 20f
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                        with(shader) {
                            drawInkWater(
                                timeSec = t,
                                deepColor = palette.deep,
                                midColor = palette.mid,
                                accentColor = palette.accent,
                                density = if (isDark) 0.67f else 0.40f,
                            )
                        }
                    } else {
                        drawInkWaterFallback(palette.accent, scheme.primaryContainer, dark = isDark)
                    }
                    drawInkWaterVignette(palette.deep, palette.background, dark = isDark)
                }
            },
    )
}

@Composable
internal fun TadamiEventHorizonBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) NoxEventHorizonShader() else null
    }
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val fallbackBrush = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                    null
                } else {
                    val boxCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(Color.Black, Color(0xFF1A0320), Color(0xFF3A0640))
                        } else {
                            listOf(Color(0xFFF6F2FF), Color(0xFFE9D5FF), Color(0xFFFDF4FF))
                        },
                        center = boxCenter,
                        radius = (size.minDimension * 0.7f).coerceAtLeast(1f),
                    )
                }
                onDrawBehind {
                    val t = if (animate) timeMs.longValue / 1000f else 0f
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                        with(shader) { drawEventHorizon(scheme.primary, t) }
                    } else if (fallbackBrush != null) {
                        drawRect(brush = fallbackBrush)
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val horizonR = size.minDimension * 0.14f
                        val orbitR = size.minDimension * 0.34f
                        val angleBase = t * 1.1f
                        for (ringIdx in 0..2) {
                            val r = orbitR * (0.62f + ringIdx * 0.18f)
                            drawCircle(
                                color = scheme.primary.copy(alpha = 0.24f - ringIdx * 0.05f),
                                radius = r,
                                center = Offset(cx, cy),
                                style = Stroke(width = (3.5f - ringIdx * 0.8f).dp.toPx()),
                            )
                        }
                        for (i in 0 until 8) {
                            val a = angleBase + i * (PI.toFloat() * 2f / 8f)
                            val px = cx + cos(a) * orbitR * 0.85f
                            val py = cy + sin(a) * orbitR * 0.32f
                            drawCircle(
                                color = Color(0xFFFFA94D).copy(alpha = 0.72f),
                                radius = 3.5.dp.toPx(),
                                center = Offset(px, py),
                            )
                        }
                        drawCircle(color = Color.Black, radius = horizonR, center = Offset(cx, cy))
                        drawCircle(
                            color = Color(0xFFFFC078).copy(alpha = 0.65f),
                            radius = horizonR * 1.03f,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }
            },
    )
}

private data class PetalSpec(
    val xFrac: Float,
    val yFrac: Float,
    val speedFrac: Float,
    val sizeScale: Float,
    val swayAmp: Float,
    val rotSpeed: Float,
    val phase: Float,
)

@Composable
internal fun TadamiPetalStormBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val petalPath = remember {
        Path().apply {
            moveTo(0f, -0.5f)
            quadraticTo(0.45f, -0.28f, 0.275f, 0.1f)
            quadraticTo(0.1f, 0.5f, 0f, 0.5f)
            quadraticTo(-0.1f, 0.5f, -0.275f, 0.1f)
            quadraticTo(-0.45f, -0.28f, 0f, -0.5f)
            close()
        }
    }
    val petals = remember {
        List(24) { i ->
            val s = i + 1f
            PetalSpec(
                xFrac = bgHash(s * 1.3f),
                yFrac = bgHash(s * 2.7f),
                speedFrac = 0.025f + bgHash(s * 3.1f) * 0.03f,
                sizeScale = 0.65f + bgHash(s * 4.9f) * 0.55f,
                swayAmp = 14f + bgHash(s * 5.7f) * 18f,
                rotSpeed = (bgHash(s * 6.3f) - 0.5f) * 90f,
                phase = bgHash(s * 7.9f) * 6.28f,
            )
        }
    }
    val petalColor = if (isDark) {
        blendBgColor(Color(0xFFFFB7C5), scheme.primary, 0.28f)
    } else {
        blendBgColor(Color(0xFFE8799B), scheme.primary, 0.25f)
    }
    val bgTop = blendBgColor(scheme.background, petalColor, if (isDark) 0.10f else 0.08f)
    val bgBottom = scheme.background

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.verticalGradient(listOf(bgTop, bgBottom))
                val alpha = if (isDark) 0.34f else 0.28f
                val tintedPetalColor = petalColor.copy(alpha = alpha)
                val basePetalPx = 11.dp.toPx()
                onDrawBehind {
                    drawRect(brush = bgBrush)
                    val t = if (animate) timeMs.longValue / 1000f else 4f
                    for (p in petals) {
                        val y = (((p.yFrac + t * p.speedFrac) % 1.12f) - 0.06f) * size.height
                        val x = (((p.xFrac + t * p.speedFrac * 0.35f) % 1.12f) - 0.06f) * size.width +
                            sin(t * 1.3f + p.phase) * p.swayAmp.dp.toPx()
                        val sz = basePetalPx * p.sizeScale
                        withTransform({
                            translate(x, y)
                            rotate(t * p.rotSpeed + p.phase * 57f, Offset.Zero)
                            scale(sz, sz, Offset.Zero)
                        }) {
                            drawPath(path = petalPath, color = tintedPetalColor)
                        }
                    }
                }
            },
    )
}

@Composable
internal fun TadamiTrinityConstellationBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val trianglePath = remember { Path() }
    val cyan = Color(0xFF00D4FF)
    val purple = scheme.primary
    val gold = Color(0xFFFFC107)
    val baseBg = scheme.background

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.verticalGradient(
                    listOf(blendBgColor(baseBg, purple, if (isDark) 0.14f else 0.06f), baseBg),
                )
                val lineStroke = Stroke(width = 1.4.dp.toPx())
                val coreR = (size.minDimension * 0.045f).coerceAtLeast(1f)
                val glow = if (isDark) 1f else 0.45f
                val haloR = coreR * 2.6f
                val halos = arrayOf(
                    Brush.radialGradient(listOf(cyan.copy(alpha = 0.45f * glow), Color.Transparent), Offset.Zero, haloR),
                    Brush.radialGradient(listOf(purple.copy(alpha = 0.45f * glow), Color.Transparent), Offset.Zero, haloR),
                    Brush.radialGradient(listOf(gold.copy(alpha = 0.45f * glow), Color.Transparent), Offset.Zero, haloR),
                )
                onDrawBehind {
                    drawRect(brush = bgBrush)
                    val t = if (animate) timeMs.longValue / 1000f else 1.5f
                    val orbitR = size.minDimension * 0.28f
                    val pts = Array(3) { i ->
                        val a = t * 0.22f + i * (2f * PI.toFloat() / 3f)
                        Triple(
                            center.x + cos(a) * orbitR,
                            center.y + sin(a) * orbitR,
                            when (i) {
                                0 -> cyan
                                1 -> purple
                                else -> gold
                            },
                        )
                    }

                    trianglePath.reset()
                    trianglePath.moveTo(pts[0].first, pts[0].second)
                    trianglePath.lineTo(pts[1].first, pts[1].second)
                    trianglePath.lineTo(pts[2].first, pts[2].second)
                    trianglePath.close()
                    drawPath(
                        path = trianglePath,
                        color = purple.copy(alpha = 0.22f * glow),
                        style = lineStroke,
                    )

                    repeat(48) { idx ->
                        val s = idx + 1f
                        val u = (bgHash(s * 1.1f) + t * 0.12f * (0.6f + bgHash(s * 2.3f))) % 1f
                        val seg = (idx % 3)
                        val c1 = pts[seg]
                        val c2 = pts[(seg + 1) % 3]
                        val px = c1.first + (c2.first - c1.first) * u
                        val py = c1.second + (c2.second - c1.second) * u
                        val alpha = sin(u * PI.toFloat()) * 0.65f * glow
                        drawCircle(
                            color = c1.third.copy(alpha = alpha),
                            radius = (1.1f + bgHash(s * 4.5f) * 1.2f).dp.toPx(),
                            center = Offset(px, py),
                        )
                    }

                    pts.forEachIndexed { idx, (cx, cy, col) ->
                        withTransform({ translate(cx, cy) }) {
                            drawCircle(brush = halos[idx], radius = haloR, center = Offset.Zero)
                        }
                        drawCircle(
                            color = col.copy(alpha = 0.85f * glow),
                            radius = coreR * 0.55f,
                            center = Offset(cx, cy),
                        )
                    }
                }
            },
    )
}

@Composable
internal fun TadamiDeepSpaceArchiveBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val stars = remember {
        List(56) { i ->
            val s = i + 1f
            Triple(Offset(bgHash(s * 1.7f), bgHash(s * 3.1f)), 0.7f + bgHash(s * 5.3f) * 1.4f, bgHash(s * 7.1f) * 6.28f)
        }
    }
    val base = if (isDark) Color(0xFF050711) else scheme.background
    val nebula = blendBgColor(scheme.primary, Color(0xFF4F46E5), 0.4f)

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.linearGradient(
                    listOf(base, blendBgColor(base, nebula, if (isDark) 0.16f else 0.08f), base),
                )
                val nebulaCenter = Offset(size.width * 0.3f, size.height * 0.35f)
                val nebulaR = (size.minDimension * 0.65f).coerceAtLeast(1f)
                val nebulaBrush = Brush.radialGradient(
                    listOf(nebula.copy(alpha = if (isDark) 0.22f else 0.10f), Color.Transparent),
                    center = nebulaCenter,
                    radius = nebulaR,
                )
                onDrawBehind {
                    drawRect(brush = bgBrush)
                    drawCircle(brush = nebulaBrush, radius = nebulaR, center = nebulaCenter)
                    val t = if (animate) timeMs.longValue / 1000f else 0f
                    for ((idx, star) in stars.withIndex()) {
                        val (pos, rDp, phase) = star
                        val blink = 0.45f + 0.55f * sin(t * 1.3f + phase)
                        val col = when (idx % 4) {
                            0 -> Color(0xFF22D3EE)
                            1 -> scheme.primary
                            2 -> Color(0xFFFBBF24)
                            else -> if (isDark) Color(0xFFEAFDFF) else scheme.onBackground
                        }
                        val driftY = ((pos.y + t * 0.005f) % 1f)
                        drawCircle(
                            color = col.copy(alpha = (if (isDark) 0.55f else 0.20f) * blink),
                            radius = rDp.dp.toPx(),
                            center = Offset(pos.x * size.width, driftY * size.height),
                        )
                    }
                }
            },
    )
}

@Composable
internal fun TadamiShadowRealmBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val shadowViolet = blendBgColor(Color(0xFF6D28D9), scheme.primary, 0.45f)
    val dust = remember {
        List(44) { i ->
            val s = i + 1f
            Triple(0.35f + bgHash(s * 2.1f) * 0.65f, bgHash(s * 3.7f) * 6.28f, 0.8f + bgHash(s * 5.9f) * 1.2f)
        }
    }

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val boxCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                val bgBrush = Brush.radialGradient(
                    colors = if (isDark) {
                        listOf(Color(0xFF140B24), Color(0xFF07040D), Color(0xFF020105))
                    } else {
                        listOf(Color(0xFFF4EEFF), Color(0xFFE8DDFB), Color(0xFFFAF8FF))
                    },
                    center = boxCenter,
                    radius = (size.maxDimension * 0.78f).coerceAtLeast(1f),
                )
                val holeR = (size.minDimension * 0.14f).coerceAtLeast(1f)
                val ringStroke = Stroke(width = 1.2.dp.toPx())
                val coronaBrush = Brush.radialGradient(
                    listOf(
                        Color.Transparent,
                        shadowViolet.copy(alpha = if (isDark) 0.34f else 0.18f),
                        scheme.tertiary.copy(alpha = 0.12f),
                        Color.Transparent,
                    ),
                    center = boxCenter,
                    radius = holeR * 2.1f,
                )
                onDrawBehind {
                    drawRect(brush = bgBrush)
                    val t = if (animate) timeMs.longValue / 1000f else 0f
                    val pulse = 0.88f + 0.12f * sin(t * 1.8f)

                    drawCircle(
                        brush = coronaBrush,
                        radius = holeR * 2.1f,
                        center = center,
                        alpha = pulse,
                    )
                    drawCircle(
                        color = (if (isDark) Color.Black else Color(0xFF1A0F2E)).copy(alpha = if (isDark) 0.92f else 0.18f),
                        radius = holeR,
                        center = center,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = if (isDark) 0.35f * pulse else 0.25f),
                        radius = holeR * 1.08f,
                        center = center,
                        style = ringStroke,
                    )

                    for ((idx, item) in dust.withIndex()) {
                        val (band, theta0, rDp) = item
                        val orbit = holeR * (1.25f + band * 1.7f)
                        val theta = theta0 - t * (0.35f / band)
                        val x = center.x + orbit * cos(theta)
                        val y = center.y + orbit * sin(theta) * 0.72f
                        val col = if (idx % 5 == 0) scheme.tertiary else shadowViolet
                        drawCircle(
                            color = col.copy(alpha = if (isDark) 0.48f else 0.22f),
                            radius = rDp.dp.toPx(),
                            center = Offset(x, y),
                        )
                    }
                }
            },
    )
}

@Composable
internal fun TadamiNeonOrbitBackground(isDark: Boolean, animate: Boolean, reduced: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val timeMs = rememberTadamiClockState(animate, reduced)
    val cyan = Color(0xFF00E5FF)
    val pink = Color(0xFFFF3CAC)
    val gold = Color(0xFFFBBF24)

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val bgColor = if (isDark) Color(0xFF070812) else scheme.background
                val minDim = size.minDimension.coerceAtLeast(1f)
                val coreR = minDim * 0.065f
                val glow = if (isDark) 1f else 0.42f
                val boxCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                val coreBrush = Brush.radialGradient(
                    listOf(gold.copy(alpha = 0.26f * glow), scheme.primary.copy(alpha = 0.12f * glow), Color.Transparent),
                    center = boxCenter,
                    radius = coreR * 3.8f,
                )
                val ringStroke = Stroke(width = 1.6.dp.toPx())
                val particleR = 3.dp.toPx()
                val ringSpecs = listOf(
                    Triple(minDim * 0.22f, 18f, cyan),
                    Triple(minDim * 0.32f, -35f, pink),
                    Triple(minDim * 0.42f, 52f, scheme.primary),
                )
                onDrawBehind {
                    drawRect(color = bgColor)
                    val t = if (animate) timeMs.longValue / 1000f else 0.5f

                    drawCircle(
                        brush = coreBrush,
                        radius = coreR * 3.8f,
                        center = center,
                    )

                    for ((idx, ring) in ringSpecs.withIndex()) {
                        val (r, baseDeg, col) = ring
                        val deg = when (idx) {
                            0 -> baseDeg + t * 14f
                            1 -> baseDeg - t * 10f
                            else -> baseDeg + t * 7f
                        }
                        withTransform({
                            rotate(deg, pivot = center)
                            scale(1f, 0.58f + idx * 0.1f, pivot = center)
                        }) {
                            drawCircle(
                                color = col.copy(alpha = 0.34f * glow),
                                radius = r,
                                center = center,
                                style = ringStroke,
                            )
                            val pAng = t * (0.9f + idx * 0.35f) + idx * 2.1f
                            val px = center.x + cos(pAng) * r
                            val py = center.y + sin(pAng) * r
                            drawCircle(
                                color = col.copy(alpha = 0.85f * glow),
                                radius = particleR,
                                center = Offset(px, py),
                            )
                        }
                    }

                    drawCircle(
                        color = Color.White.copy(alpha = 0.5f * glow),
                        radius = coreR * 0.45f,
                        center = center,
                    )
                }
            },
    )
}
