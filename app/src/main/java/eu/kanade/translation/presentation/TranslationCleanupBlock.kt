package eu.kanade.translation.presentation

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import eu.kanade.translation.model.AotPatchCleanup
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.DbnetMaskCleanup
import eu.kanade.translation.model.LegacyCleanup
import eu.kanade.translation.model.NoCleanup
import eu.kanade.translation.model.ResolvedBlockLayout
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.clamped
import eu.kanade.translation.model.resolveCleanup
import eu.kanade.translation.model.sourceRegion
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun TranslationCleanupBlock(
    block: TranslationBlock,
    scaleFactor: Float,
    pageWidth: Float,
    pageHeight: Float,
    experimentalMaskPageValid: Boolean = true,
    fontFamily: FontFamily = FontFamily.Default,
    layoutOverride: ResolvedBlockLayout? = null,
) {
    if (block.captionOnly || (block.eraseOnly && block.aotPatchBase64.isNullOrBlank())) {
        return
    }
    if (block.regionType == TranslationBlock.REGION_TYPE_LABEL && !block.layoutCustomized && !block.eraseOnly) {
        return
    }
    val cleanup = block.resolveCleanup(pageWidth, pageHeight, experimentalMaskPageValid)
    if (cleanup is NoCleanup) {
        if (!block.balloonDetected && block.regionType != TranslationBlock.REGION_TYPE_SFX) {
            val fallbackBg = block.backgroundColor?.let { Color(it) }
                ?: if ((block.foregroundColor ?: android.graphics.Color.BLACK) == android.graphics.Color.WHITE) {
                    Color(0xD90E1016)
                } else {
                    Color(0xD9F6F6F8)
                }
            val r = block.sourceRegion()
            Box(
                modifier = Modifier
                    .absoluteOffset(((r.x - 3f).coerceAtLeast(0f) * scaleFactor).pxToDp(), ((r.y - 3f).coerceAtLeast(0f) * scaleFactor).pxToDp())
                    .requiredSize(((r.width + 6f) * scaleFactor).pxToDp(), ((r.height + 6f) * scaleFactor).pxToDp())
                    .background(fallbackBg, RoundedCornerShape((4f * scaleFactor).pxToDp())),
            )
        }
        return
    }
    if (!block.layoutCustomized &&
        block.translation.isNotBlank() &&
        (cleanup !is DbnetMaskCleanup || (block.width > 8f && block.height > 8f))
    ) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val baseTextStyle = LocalTextStyle.current
        val contourFittingEnabled = remember {
            runCatching { Injekt.get<TranslationPreferences>().balloonContourFitting().get() }.getOrDefault(true)
        }
        val canRenderCleanly = remember(
            block,
            pageWidth,
            pageHeight,
            density.density,
            density.fontScale,
            fontFamily,
            baseTextStyle,
            contourFittingEnabled,
        ) {
            TranslationBlockFitGuard.canRenderCleanly(
                block = block,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                densityPx = density.density,
                fontScale = density.fontScale,
                fontFamily = fontFamily,
                baseTextStyle = baseTextStyle,
                textMeasurer = textMeasurer,
                contourFittingEnabled = contourFittingEnabled,
            )
        }
        if (!canRenderCleanly) {
            return
        }
    }
    when (cleanup) {
        is LegacyCleanup -> {
            val inferredLooseBg = if (!block.balloonDetected && block.regionType != TranslationBlock.REGION_TYPE_CAPTION) {
                block.backgroundColor?.let { Color(it) }
                    ?: if ((block.foregroundColor ?: android.graphics.Color.BLACK) == android.graphics.Color.WHITE) {
                        Color(0xD90E1016)
                    } else {
                        null
                    }
            } else {
                null
            }
            val color = block.backgroundColor?.let { Color(it) }
                ?: inferredLooseBg
                ?: if (block.balloonDetected) Color.White else return
            if (color.alpha == 0f) return

            // When an unedited speech balloon is detected, clean its safe inner layout region
            // to erase any un-OCR'd lines or line gaps. Once the user moves/resizes the text box,
            // keep cleanup strictly anchored to the original text patches so white background never grows.
            if (block.balloonDetected && !block.layoutCustomized && block.layoutRegion != null) {
                val layout = (layoutOverride?.region ?: block.layoutRegion!!).clamped(pageWidth, pageHeight)
                val effectiveLeft = layoutOverride?.contourLeftFractions ?: block.contourLeftFractions
                val effectiveRight = layoutOverride?.contourRightFractions ?: block.contourRightFractions
                val hasContours = effectiveLeft.size >= 3 &&
                    effectiveLeft.size == effectiveRight.size &&
                    block.regionType != TranslationBlock.REGION_TYPE_CAPTION
                if (hasContours) {
                    val contourPath = remember(effectiveLeft, effectiveRight, layout, scaleFactor) {
                        Path().apply {
                            val w = layout.width * scaleFactor
                            val h = layout.height * scaleFactor
                            val n = effectiveLeft.size
                            val topSpan = BalloonTextShaper.interpolateSlice(effectiveLeft, effectiveRight, 0f)
                            moveTo(topSpan.centerFraction * w, 0f)
                            lineTo(topSpan.leftFraction * w, h * 0.02f)
                            for (i in 0 until n) {
                                val y = ((i + 0.5f) / n) * h
                                lineTo(effectiveLeft[i].coerceIn(0f, 0.90f) * w, y)
                            }
                            val bottomSpan = BalloonTextShaper.interpolateSlice(effectiveLeft, effectiveRight, 1f)
                            lineTo(bottomSpan.leftFraction * w, h * 0.98f)
                            lineTo(bottomSpan.centerFraction * w, h)
                            lineTo(bottomSpan.rightFraction * w, h * 0.98f)
                            for (i in n - 1 downTo 0) {
                                val y = ((i + 0.5f) / n) * h
                                lineTo(effectiveRight[i].coerceIn(0.10f, 1f) * w, y)
                            }
                            lineTo(topSpan.rightFraction * w, h * 0.02f)
                            close()
                        }
                    }
                    Canvas(
                        modifier = Modifier
                            .absoluteOffset((layout.x * scaleFactor).pxToDp(), (layout.y * scaleFactor).pxToDp())
                            .requiredSize(
                                (layout.width * scaleFactor).pxToDp(),
                                (layout.height * scaleFactor).pxToDp(),
                            ),
                    ) {
                        drawPath(path = contourPath, color = color)
                    }
                } else {
                    val safeCornerRadius = minOf(layout.width, layout.height) * 0.35f
                    val shape = RoundedCornerShape((safeCornerRadius * scaleFactor).pxToDp())
                    Box(
                        modifier = Modifier
                            .absoluteOffset((layout.x * scaleFactor).pxToDp(), (layout.y * scaleFactor).pxToDp())
                            .requiredSize(
                                (layout.width * scaleFactor).pxToDp(),
                                (layout.height * scaleFactor).pxToDp(),
                            )
                            .background(color, shape),
                    )
                }
            }

            val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
            val boundaryMeasured = block.geometryVersion >= CURRENT_TRANSLATION_GEOMETRY_VERSION &&
                block.backgroundColor != null

            cleanup.patches.forEachIndexed { index, patch ->
                val region = patch.region
                val source = sources.getOrNull(index)
                val basePadX = when {
                    boundaryMeasured -> 2.2f
                    block.balloonDetected -> maxOf(block.symWidth * 0.35f, (pageWidth * 0.006f).coerceAtLeast(4f))
                    else -> (pageWidth * 0.003f).coerceAtLeast(2f)
                }
                val basePadY = when {
                    boundaryMeasured -> 2.2f
                    block.balloonDetected -> maxOf(block.symHeight * 0.28f, (pageWidth * 0.005f).coerceAtLeast(4f))
                    else -> (pageWidth * 0.003f).coerceAtLeast(2f)
                }
                val leftPad = if (boundaryMeasured && source != null && source.x - region.x < 1.5f) 0f else basePadX
                val rightPad = if (boundaryMeasured && source != null &&
                    (region.x + region.width) - (source.x + source.width) < 1.5f
                ) {
                    0f
                } else {
                    basePadX
                }
                val topPad = if (boundaryMeasured && source != null && source.y - region.y < 1.5f) 0f else basePadY
                val bottomPad = if (boundaryMeasured && source != null &&
                    (region.y + region.height) - (source.y + source.height) < 1.5f
                ) {
                    0f
                } else {
                    basePadY
                }

                val adjustedX = (region.x - leftPad).coerceAtLeast(0f)
                val adjustedY = (region.y - topPad).coerceAtLeast(0f)
                val adjustedRight = minOf(pageWidth, region.x + region.width + rightPad)
                val adjustedBottom = minOf(pageHeight, region.y + region.height + bottomPad)
                val adjustedWidth = (adjustedRight - adjustedX).coerceAtLeast(1f)
                val adjustedHeight = (adjustedBottom - adjustedY).coerceAtLeast(1f)
                val safeRadius = if (patch.cornerRadius.isFinite()) patch.cornerRadius else 0f
                val capsuleRadius = minOf(adjustedWidth, adjustedHeight) * 0.24f
                val effectiveRadius = maxOf(safeRadius, capsuleRadius)
                val cleanupShape = RoundedCornerShape((effectiveRadius * scaleFactor).pxToDp())
                Box(
                    modifier = Modifier
                        .absoluteOffset((adjustedX * scaleFactor).pxToDp(), (adjustedY * scaleFactor).pxToDp())
                        .requiredSize(
                            (adjustedWidth * scaleFactor).pxToDp(),
                            (adjustedHeight * scaleFactor).pxToDp(),
                        )
                        // OCR bounds are axis-aligned. Rotating the eraser exposed their corners
                        // in Y8, so cleanup intentionally stays axis-aligned in Y9.
                        .background(color, cleanupShape),
                )
            }
        }
        is DbnetMaskCleanup -> {
            val maskColor = block.backgroundColor?.let { Color(it) }
                ?: if (block.balloonDetected) Color.White else return
            if (maskColor.alpha == 0f) return
            val width = cleanup.mask.pageWidth
            val height = cleanup.mask.pageHeight
            val padding = (width * 0.003f).coerceAtLeast(2f)
            val bounds = remember(cleanup.mask, width, height, padding) {
                var minX = Float.POSITIVE_INFINITY
                var minY = Float.POSITIVE_INFINITY
                var maxX = Float.NEGATIVE_INFINITY
                var maxY = Float.NEGATIVE_INFINITY
                val valid = cleanup.mask.forEachRun(width, height) { y, x, length ->
                    if (x - padding < minX) minX = x - padding
                    if (y - padding < minY) minY = y - padding
                    if (x + length + padding > maxX) maxX = x + length + padding
                    if (y + 1 + padding > maxY) maxY = y + 1 + padding
                }
                if (!valid || !minX.isFinite() || !minY.isFinite()) {
                    null
                } else {
                    val left = minX.coerceAtLeast(0f)
                    val top = minY.coerceAtLeast(0f)
                    val right = maxX.coerceAtMost(pageWidth).coerceAtLeast(left + 1f)
                    val bottom = maxY.coerceAtMost(pageHeight).coerceAtLeast(top + 1f)
                    floatArrayOf(left, top, right - left, bottom - top)
                }
            } ?: return
            val paint = remember(maskColor) {
                Paint().apply {
                    color = maskColor
                    isAntiAlias = false
                }
            }
            val originX = bounds[0]
            val originY = bounds[1]
            Canvas(
                modifier = Modifier
                    .absoluteOffset((originX * scaleFactor).pxToDp(), (originY * scaleFactor).pxToDp())
                    .requiredSize(
                        (bounds[2] * scaleFactor).pxToDp(),
                        (bounds[3] * scaleFactor).pxToDp(),
                    ),
            ) {
                cleanup.mask.forEachRun(width, height) { y, x, length ->
                    drawContext.canvas.drawRect(
                        (x - padding - originX) * scaleFactor,
                        (y - padding - originY) * scaleFactor,
                        (x + length + padding - originX) * scaleFactor,
                        (y + 1 + padding - originY) * scaleFactor,
                        paint,
                    )
                }
            }
        }
        is AotPatchCleanup -> {
            val cached = remember(cleanup.patchBase64) { aotPatchBitmapCache[cleanup.patchBase64] }
            val patchBitmap by produceState(initialValue = cached, cleanup.patchBase64) {
                if (value == null) value = withContext(Dispatchers.Default) { decodeCachedAotPatch(cleanup.patchBase64) }
            }
            val region = cleanup.region
            if (patchBitmap != null) {
                Image(
                    bitmap = patchBitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier
                        .absoluteOffset((region.x * scaleFactor).pxToDp(), (region.y * scaleFactor).pxToDp())
                        .requiredSize(
                            (region.width * scaleFactor).pxToDp(),
                            (region.height * scaleFactor).pxToDp(),
                        ),
                )
            } else if (cached == null) {
                Unit
            } else {
                val fallbackColor = block.backgroundColor?.let { Color(it) }
                    ?: if (block.balloonDetected) Color.White else Color.Transparent
                if (fallbackColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .absoluteOffset((region.x * scaleFactor).pxToDp(), (region.y * scaleFactor).pxToDp())
                            .requiredSize(
                                (region.width * scaleFactor).pxToDp(),
                                (region.height * scaleFactor).pxToDp(),
                            )
                            .background(fallbackColor),
                    )
                }
            }
        }
        NoCleanup -> Unit
    }
}

private val aotPatchBitmapCache: MutableMap<String, androidx.compose.ui.graphics.ImageBitmap> =
    java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, androidx.compose.ui.graphics.ImageBitmap>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, androidx.compose.ui.graphics.ImageBitmap>?,
            ): Boolean = size > 48
        },
    )

internal fun decodeCachedAotPatch(patchBase64: String): androidx.compose.ui.graphics.ImageBitmap? {
    aotPatchBitmapCache[patchBase64]?.let { return it }
    val decoded = runCatching {
        val bytes = Base64.decode(patchBase64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull() ?: return null
    if (patchBase64.length <= 262_144) {
        aotPatchBitmapCache[patchBase64] = decoded
    }
    return decoded
}
