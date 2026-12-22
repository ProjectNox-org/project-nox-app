package eu.kanade.translation.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.fontSourceSymHeight
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.resolvedLayoutRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import tachiyomi.i18n.action_close
import tachiyomi.i18n.translation_full_bubble_title

@Composable
fun SmartTranslationBlock(
    modifier: Modifier = Modifier,
    block: TranslationBlock,
    scaleFactor: Float,
    pageWidth: Float,
    pageHeight: Float,
    fontFamily: FontFamily,
    layoutRegionOverride: TranslationRegion? = null,
    contourLeftOverride: List<Float>? = null,
    contourRightOverride: List<Float>? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val region = layoutRegionOverride ?: block.resolvedLayoutRegion(pageWidth, pageHeight)
    val effectiveLeftFracs = contourLeftOverride?.takeIf { it.isNotEmpty() } ?: block.contourLeftFractions
    val effectiveRightFracs = contourRightOverride?.takeIf { it.isNotEmpty() } ?: block.contourRightFractions
    val xPx = region.x * scaleFactor
    val yPx = region.y * scaleFactor
    val width = region.width.pxToDp()
    val height = region.height.pxToDp()
    val rotation = block.angle.takeIf { abs(it) in 12f..78f } ?: 0f
    val cleanText = normalizeTranslationText(block.translation)
    val textMeasurer = rememberTextMeasurer()
    val baseTextStyle = LocalTextStyle.current
    val contourFittingEnabled = remember {
        runCatching { Injekt.get<TranslationPreferences>().balloonContourFitting().get() }.getOrDefault(true)
    }
    if (cleanText.isEmpty() || block.eraseOnly) {
        return
    }
    val isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText)
    val hyphensMode = if (isRtl) Hyphens.None else Hyphens.Auto
    val heightSample = TranslationScriptHelper.lineHeightSampleFor(cleanText)
    val typeFonts = remember {
        runCatching { Injekt.get<TranslationPreferences>().fontPerBalloonType().get() }.getOrDefault(true)
    }
    @Suppress("NAME_SHADOWING")
    val fontFamily = if (typeFonts || isRtl) {
        TranslationTypeFonts.familyFor(block.regionType, fontFamily, block.fontStyle, cleanText)
    } else {
        fontFamily
    }

    if (block.captionOnly && !block.layoutCustomized) {
        val captionFont = if (isRtl) fontFamily else TranslationTypeFonts.familyFor(TranslationBlock.REGION_TYPE_CAPTION, fontFamily, null, cleanText)
        val captionMaxW = maxOf(region.width * 1.15f, 140f).coerceAtMost((pageWidth - 16f).coerceAtLeast(80f))
        val captionX = (region.x + region.width * 0.5f - captionMaxW * 0.5f).coerceIn(8f, (pageWidth - captionMaxW - 8f).coerceAtLeast(8f))
        val nearBottom = region.y + region.height + 40f > pageHeight
        val captionY = if (nearBottom) {
            (region.y - 28f).coerceAtLeast(4f)
        } else {
            (region.y + region.height + 4f).coerceAtMost((pageHeight - 36f).coerceAtLeast(8f))
        }
        Box(
            modifier = modifier
                .absoluteOffset((captionX * scaleFactor).pxToDp(), (captionY * scaleFactor).pxToDp())
                .width(captionMaxW.pxToDp())
                .graphicsLayer {
                    scaleX = scaleFactor
                    scaleY = scaleFactor
                    transformOrigin = TransformOrigin(0f, 0f)
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.80f),
            ) {
                Text(
                    text = cleanText,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = translationTextStyle(baseTextStyle, 11, captionFont, hyphensMode),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        return
    }

    if (TranslationRecoveryPolicy.isSidewaysLine(block, region) && !block.layoutCustomized && !isRtl) {
        SidewaysLineBlock(
            block = block,
            region = region,
            cleanText = cleanText.lines().joinToString(" "),
            scaleFactor = scaleFactor,
            fontFamily = fontFamily,
            modifier = modifier,
        )
        return
    }

    val outlineColor = block.outlineColor?.takeIf { usefulOutline(block, it) }?.let { Color(it) }
    val blendLettering = remember { blendLetteringEnabled() }
    val grainPatch = block.aotPatchBase64?.takeIf { blendLettering && it.isNotBlank() }
    val grainStd by produceState(initialValue = grainPatch?.let(::cachedPatchGrainStd), grainPatch) {
        value = grainPatch?.let { p -> cachedPatchGrainStd(p) ?: withContext(Dispatchers.Default) { measurePatchGrain(p) } }
    }
    val gradient = remember(block) { gradientInk(block) }
    val plainInk = block.foregroundColor ?: 0xFF000000.toInt()
    val inkBrush = remember(gradient, plainInk, grainStd, blendLettering) {
        val top = gradient?.first ?: plainInk
        val bottom = gradient?.second ?: plainInk
        when {
            blendLettering && grainStd != null -> grainInkBrush(top, bottom, grainStd)
            gradient != null -> Brush.verticalGradient(listOf(Color(top), Color(bottom)))
            else -> null
        }
    }

    val hasContourClip = contourFittingEnabled &&
        !block.layoutCustomized &&
        block.balloonDetected &&
        rotation == 0f &&
        effectiveLeftFracs.size >= 3 &&
        effectiveLeftFracs.size == effectiveRightFracs.size &&
        block.regionType != TranslationBlock.REGION_TYPE_CAPTION

    val clipModifier = if (hasContourClip) {
        val contourClipShape = remember(effectiveLeftFracs, effectiveRightFracs) {
            GenericShape { size, _ ->
                val w = size.width
                val h = size.height
                val leftF = effectiveLeftFracs
                val rightF = effectiveRightFracs
                val n = leftF.size
                val topSpan = BalloonTextShaper.interpolateSlice(leftF, rightF, 0f)
                moveTo(topSpan.centerFraction * w, 0f)
                lineTo(topSpan.leftFraction * w, h * 0.02f)
                for (i in 0 until n) {
                    val y = ((i + 0.5f) / n) * h
                    lineTo(leftF[i].coerceIn(0f, 0.90f) * w, y)
                }
                val botSpan = BalloonTextShaper.interpolateSlice(leftF, rightF, 1f)
                lineTo(botSpan.leftFraction * w, h * 0.98f)
                lineTo(botSpan.centerFraction * w, h)
                lineTo(botSpan.rightFraction * w, h * 0.98f)
                for (i in n - 1 downTo 0) {
                    val y = ((i + 0.5f) / n) * h
                    lineTo(rightF[i].coerceIn(0.10f, 1f) * w, y)
                }
                lineTo(topSpan.rightFraction * w, h * 0.02f)
                close()
            }
        }
        Modifier.clip(contourClipShape)
    } else {
        Modifier.clipToBounds()
    }

    var showFullTextDialog by remember { mutableStateOf(false) }
    if (showFullTextDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFullTextDialog = false },
            title = { Text(stringResource(MR.strings.translation_full_bubble_title)) },
            text = { Text(cleanText) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showFullTextDialog = false }) {
                    Text(stringResource(MR.strings.action_close))
                }
            },
        )
    }

    Box(
        modifier = modifier
            .absoluteOffset(xPx.pxToDp(), yPx.pxToDp())
            .requiredSize(width, height)
            .graphicsLayer {
                scaleX = scaleFactor
                scaleY = scaleFactor
                transformOrigin = TransformOrigin(0f, 0f)
            }
            .then(clipModifier),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val shaperCache = remember(
            cleanText,
            fontFamily,
            baseTextStyle,
            effectiveLeftFracs,
            effectiveRightFracs,
            block.regionType,
            block.balloonDetected,
            block.symHeight,
            block.pageFontSymHeight,
        ) {
            HashMap<Long, BalloonTextShaper.ShapedResult>(2)
        }
        SubcomposeLayout { _ ->
            val outerWidthPx = with(density) { width.roundToPx() }
            val outerHeightPx = with(density) { height.roundToPx() }
            val scalePx = (density.density * density.fontScale).coerceAtLeast(0.0001f)
            val baseSymH = block.fontSourceSymHeight()
            val artAdjustedSymH = if (!block.balloonDetected) baseSymH * ART_FONT_SIZE_MULTIPLIER else baseSymH
            val sourceSymbolHeightSp = artAdjustedSymH / scalePx
            val sourceFontSizeCeiling = (sourceSymbolHeightSp * SOURCE_FONT_SIZE_MULTIPLIER)
                .roundToInt()
                .coerceIn(ABSOLUTE_MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
            val areaCeilingSp = if (block.balloonDetected && outerWidthPx > 24 && outerHeightPx > 24) {
                val areaPx = kotlin.math.sqrt((outerWidthPx.toFloat() * outerHeightPx.toFloat() * 0.34f) / cleanText.length.coerceAtLeast(1).toFloat())
                (areaPx / scalePx).roundToInt().coerceIn(sourceFontSizeCeiling, MAX_FONT_SIZE_SP)
            } else {
                sourceFontSizeCeiling
            }
            val fontSizeCeiling = TranslationTextFit.maximumFontSize(areaCeilingSp, block.balloonDetected)

            val canUseShapedLayout = !block.layoutCustomized &&
                rotation == 0f &&
                outerWidthPx > 8 &&
                outerHeightPx > 8
            val hasRealContour = contourFittingEnabled &&
                effectiveLeftFracs.size >= 3 &&
                effectiveLeftFracs.size == effectiveRightFracs.size
            val shapingLeftFracs = if (hasRealContour) effectiveLeftFracs else listOf(0.04f, 0.04f, 0.04f)
            val shapingRightFracs = if (hasRealContour) effectiveRightFracs else listOf(0.96f, 0.96f, 0.96f)
            val wallRect = if (hasRealContour && canUseShapedLayout) {
                BalloonTextShaper.inscribedRect(shapingLeftFracs, shapingRightFracs)
            } else {
                null
            }
            val wallW = wallRect?.let { (it[1] - it[0]).coerceAtLeast(0.25f) } ?: 1f
            val wallH = wallRect?.let { (it[3] - it[2]).coerceAtLeast(0.25f) } ?: 1f
            val boxAlignment = wallRect?.let { r ->
                Alignment { size, space, _ ->
                    androidx.compose.ui.unit.IntOffset(
                        ((r[0] + r[1]) * 0.5f * space.width - size.width * 0.5f).roundToInt(),
                        ((r[2] + r[3]) * 0.5f * space.height - size.height * 0.5f).roundToInt(),
                    )
                }
            } ?: Alignment.Center

            val typeWeight = when (block.regionType) {
                TranslationBlock.REGION_TYPE_SFX -> FontWeight.Black
                TranslationBlock.REGION_TYPE_SHOUT -> FontWeight.ExtraBold
                else -> FontWeight.Bold
            }
            val typeStyle = if (block.regionType == TranslationBlock.REGION_TYPE_THOUGHT) FontStyle.Italic else FontStyle.Normal

            // Small non-balloon labels/SFX that cannot fit at legible 7sp stay untouched on artwork with tap-to-inspect badge
            val isSmallPreserveCandidate = TranslationBlockFitGuard.isSmallPreserveCandidate(block, outerWidthPx, outerHeightPx)
            if (isSmallPreserveCandidate) {
                val minFloorPx = MIN_READABLE_FONT_SIZE_SP * scalePx
                val testMeasure = textMeasurer.measure(
                    text = cleanText,
                    style = translationTextStyle(baseTextStyle, MIN_READABLE_FONT_SIZE_SP, fontFamily, hyphensMode),
                    constraints = Constraints(maxWidth = (outerWidthPx - 1).coerceAtLeast(16)),
                    softWrap = true,
                    maxLines = (outerHeightPx / minFloorPx.coerceAtLeast(8f)).toInt().coerceAtLeast(1),
                )
                val lastBot = if (testMeasure.lineCount > 0) ceil(testMeasure.getLineBottom(testMeasure.lineCount - 1)).toInt() else testMeasure.size.height
                if (testMeasure.hasVisualOverflow || testMeasure.didOverflowHeight || lastBot > outerHeightPx) {
                    val inspectorChip = subcompose("label_inspector") {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.68f),
                            modifier = Modifier
                                .clickable { onLongClick?.invoke() ?: run { showFullTextDialog = true } },
                        ) {
                            Text(
                                text = "Aa",
                                color = Color.White,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }[0].measure(Constraints(maxWidth = outerWidthPx.coerceAtLeast(24), maxHeight = outerHeightPx.coerceAtLeast(20)))
                    return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                        inspectorChip.place(
                            x = (outerWidthPx - inspectorChip.width).coerceAtLeast(0),
                            y = (outerHeightPx - inspectorChip.height).coerceAtLeast(0),
                        )
                    }
                }
            }

            if (canUseShapedLayout) {
                val isOutlinedText = outlineColor != null || (!block.aotPatchBase64.isNullOrBlank() && !block.balloonDetected)
                fun measureContourLineHeight(fontPx: Float, nominalLh: Float): Float {
                    val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                    val strokeExtraPx = if (isOutlinedText) {
                        with(density) { (candidateSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx() }
                    } else {
                        0f
                    }
                    val measured = textMeasurer.measure(
                        text = heightSample,
                        style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), fontFamily, hyphensMode)
                            .copy(
                                fontSize = candidateSp.sp,
                                lineHeight = (nominalLh / scalePx).sp,
                                fontWeight = typeWeight,
                                fontStyle = typeStyle,
                            ),
                        softWrap = false,
                        maxLines = 1,
                    )
                    val visualHeight = if (measured.lineCount > 0) {
                        ceil(measured.getLineBottom(0) - measured.getLineTop(0)).toFloat()
                    } else {
                        measured.size.height.toFloat()
                    }
                    return maxOf(nominalLh, measured.size.height.toFloat(), visualHeight) + strokeExtraPx
                }

                fun measureShapedWidth(sample: String, fontPx: Float): Float {
                    val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                    val strokeExtraPx = if (isOutlinedText) {
                        with(density) { (candidateSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx() }
                    } else {
                        0f
                    }
                    val measured = textMeasurer.measure(
                        text = sample,
                        style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), fontFamily, hyphensMode)
                            .copy(fontSize = candidateSp.sp, fontWeight = typeWeight, fontStyle = typeStyle),
                        softWrap = false,
                        maxLines = 1,
                    )
                    val renderedLineW = if (measured.lineCount > 0) {
                        ceil(measured.getLineRight(0) - measured.getLineLeft(0))
                    } else {
                        0f
                    }
                    // 6% safety factor keeps edge letters/diacritics from clipping on Compose canvas vs measurement.
                    return maxOf(measured.size.width.toFloat(), renderedLineW) * SHAPED_WIDTH_SAFETY + strokeExtraPx
                }

                val safeHorizontalPaddingPx = if (hasRealContour) {
                    maxOf(outerWidthPx * 0.03f, 3f)
                } else {
                    maxOf(outerWidthPx * 0.04f, 4f)
                }
                val anchorYFraction = if (hasRealContour && !block.balloonDetected && region.height > 1f) {
                    ((block.y + block.height * 0.5f - region.y) / region.height).takeIf { it.isFinite() }?.coerceIn(0.25f, 0.75f)
                } else {
                    null
                }

                fun solveContour(
                    minFloorSp: Float,
                    maxCeilingSp: Float = fontSizeCeiling * scalePx,
                    allowWordSplit: Boolean = true,
                ) = BalloonTextShaper.solve(
                    text = cleanText,
                    boxWidthPx = outerWidthPx.toFloat(),
                    boxHeightPx = outerHeightPx.toFloat(),
                    contourLeftFractions = shapingLeftFracs,
                    contourRightFractions = shapingRightFracs,
                    minFontSizePx = minFloorSp.coerceAtMost(maxCeilingSp),
                    maxFontSizePx = maxCeilingSp,
                    lineHeightMultiplier = if (block.regionType == TranslationBlock.REGION_TYPE_SHOUT) 1.12f else TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER,
                    horizontalPaddingPx = safeHorizontalPaddingPx,
                    measureLineHeight = ::measureContourLineHeight,
                    allowWordSplit = allowWordSplit,
                    anchorYFraction = anchorYFraction,
                    measureWidth = ::measureShapedWidth,
                )

                val sizeKey = (outerWidthPx.toLong() shl 32) or (outerHeightPx.toLong() and 0xffffffffL)
                var shaped = shaperCache.getOrPut(sizeKey) {
                    // Whole words first (shrinking down before splitting words), matching Cronos quality policy.
                    val fits = { r: BalloonTextShaper.ShapedResult ->
                        TranslationBlockFitGuard.verifyResultFitsWithoutClipping(r, outerHeightPx.toFloat())
                    }
                    solveContour(MIN_READABLE_FONT_SIZE_SP * scalePx, allowWordSplit = false).takeIf(fits)
                        ?: solveContour(SMALL_WHOLE_WORD_FONT_SIZE_SP * scalePx, allowWordSplit = false).takeIf(fits)
                        ?: solveContour(EMERGENCY_MIN_FONT_SIZE_SP * scalePx, allowWordSplit = true)
                }

                if (TranslationBlockFitGuard.verifyResultFitsWithoutClipping(shaped, outerHeightPx.toFloat())) {
                    var shapedSp = (shaped.fontSizePx / scalePx).coerceAtLeast(2f)
                    var lineHeightSp = (shaped.lineHeightPx / scalePx).coerceAtLeast(2f)
                    var passIdx = 0
                    var finalPlaceable: androidx.compose.ui.layout.Placeable? = null
                    while (passIdx < 4) {
                        val currentLines = shaped.lines
                        val currentYOff = shaped.yOffsetPx
                        val currentLineHPx = shaped.lineHeightPx
                        val placeable = subcompose("shaped_$passIdx") {
                            ShapedContourLines(
                                lines = currentLines,
                                leftFracs = shapingLeftFracs,
                                rightFracs = shapingRightFracs,
                                outerWidthPx = outerWidthPx,
                                outerHeightPx = outerHeightPx,
                                yOffsetPx = currentYOff,
                                lineHeightPx = currentLineHPx,
                                fontSizeSp = shapedSp,
                                lineHeightSp = lineHeightSp,
                                fontFamily = fontFamily,
                                fontWeight = typeWeight,
                                fontStyle = typeStyle,
                                hyphens = hyphensMode,
                                color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                                inkBrush = inkBrush,
                                outlineColor = outlineColor,
                                outlineWidthPx = block.outlineWidthPx,
                                outlined = isOutlinedText,
                            )
                        }[0].measure(Constraints(maxWidth = outerWidthPx))
                        if (placeable.height <= outerHeightPx && placeable.width <= outerWidthPx) {
                            finalPlaceable = placeable
                            break
                        }
                        if (shapedSp <= EMERGENCY_MIN_FONT_SIZE_SP.toFloat()) {
                            break
                        }
                        shapedSp = (shapedSp - 0.8f).coerceAtLeast(EMERGENCY_MIN_FONT_SIZE_SP.toFloat())
                        shaped = solveContour(
                            minFloorSp = EMERGENCY_MIN_FONT_SIZE_SP * scalePx,
                            maxCeilingSp = shapedSp * scalePx,
                        )
                        shapedSp = (shaped.fontSizePx / scalePx).coerceAtLeast(2f)
                        lineHeightSp = (shaped.lineHeightPx / scalePx).coerceAtLeast(2f)
                        passIdx++
                    }

                    if (finalPlaceable != null) {
                        val maxPlaceableY = (outerHeightPx - finalPlaceable.height).coerceAtLeast(0)
                        val placedY = if (hasRealContour) {
                            shaped.yOffsetPx.roundToInt().coerceIn(0, maxPlaceableY)
                        } else {
                            maxPlaceableY / 2
                        }
                        return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                            finalPlaceable.place(x = 0, y = placedY)
                        }
                    }
                }
                // Fall through cleanly to the inscribed-rect plain-box solver below before giving up to an "Aa" badge.
            }

            var fitted: FittedTranslationText? = null
            var splitWordFallback: FittedTranslationText? = null
            var readableFloorFallback: FittedTranslationText? = null
            val profiles = TranslationFitPolicy.progressiveProfiles(block)
            for (profile in profiles) {
                if (fitted != null) break
                val envelopeWidthPx = (outerWidthPx * wallW * profile.widthRatio).toInt().coerceAtLeast(1)
                val envelopeHeightPx = (outerHeightPx * wallH * profile.heightRatio).toInt().coerceAtLeast(1)
                val rotationScale = TranslationRotationFit.scaleToFit(
                    outerWidth = envelopeWidthPx.toFloat(),
                    outerHeight = envelopeHeightPx.toFloat(),
                    contentWidth = envelopeWidthPx.toFloat(),
                    contentHeight = envelopeHeightPx.toFloat(),
                    angleDegrees = rotation,
                )
                val innerWidthPx = ((envelopeWidthPx * rotationScale).toInt() - 1).coerceAtLeast(1)
                val innerHeightPx = (envelopeHeightPx * rotationScale).toInt().coerceAtLeast(1)
                val minimum = profile.minimumFontSizeSp.coerceAtMost(fontSizeCeiling)
                val selection = TranslationTextFit.select(
                    minimum = minimum,
                    maximum = fontSizeCeiling,
                ) { candidate ->
                    val paragraph = textMeasurer.measure(
                        text = cleanText,
                        style = translationTextStyle(baseTextStyle, candidate, fontFamily, hyphensMode),
                        constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                    )
                    val lastLineBottom = if (paragraph.lineCount > 0) {
                        ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                    } else {
                        paragraph.size.height
                    }
                    TranslationTextFit.Measurement(
                        fits = !paragraph.hasVisualOverflow &&
                            !paragraph.didOverflowHeight &&
                            !paragraph.didOverflowWidth &&
                            lastLineBottom <= innerHeightPx,
                        keepsWords = TranslationTextFit.keepsWords(
                            cleanText,
                            (0 until paragraph.lineCount - 1).map { paragraph.getLineEnd(it, visibleEnd = true) },
                        ),
                    )
                }
                val candidate = FittedTranslationText(innerWidthPx, innerHeightPx, selection.fontSizeSp)
                if (selection.fits && selection.keepsWords) {
                    fitted = candidate
                } else if (selection.fits) {
                    // Try the remaining existing safe envelopes before accepting
                    // an emergency word split; retain the original fitting fallback.
                    if (splitWordFallback == null) splitWordFallback = candidate
                } else {
                    readableFloorFallback = candidate
                }
            }

            var rectOverflow = false
            val selected = fitted ?: splitWordFallback ?: run {
                val floorFallback = requireNotNull(readableFloorFallback)
                val emergencyMax = (floorFallback.fontSizeSp - 1).coerceAtLeast(EMERGENCY_MIN_FONT_SIZE_SP)
                val widestProfile = profiles.last()
                val envelopeWidthPx = (outerWidthPx * wallW * widestProfile.widthRatio).toInt().coerceAtLeast(1)
                val envelopeHeightPx = (outerHeightPx * wallH * widestProfile.heightRatio).toInt().coerceAtLeast(1)
                val rotationScale = TranslationRotationFit.scaleToFit(
                    outerWidth = envelopeWidthPx.toFloat(),
                    outerHeight = envelopeHeightPx.toFloat(),
                    contentWidth = envelopeWidthPx.toFloat(),
                    contentHeight = envelopeHeightPx.toFloat(),
                    angleDegrees = rotation,
                )
                val innerWidthPx = ((envelopeWidthPx * rotationScale).toInt() - 1).coerceAtLeast(1)
                val innerHeightPx = (envelopeHeightPx * rotationScale).toInt().coerceAtLeast(1)
                val emergencySelection = TranslationTextFit.select(
                    minimum = EMERGENCY_MIN_FONT_SIZE_SP,
                    maximum = emergencyMax,
                ) { candidate ->
                    val paragraph = textMeasurer.measure(
                        text = cleanText,
                        style = translationTextStyle(baseTextStyle, candidate, fontFamily, hyphensMode),
                        constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                    )
                    val lastLineBottom = if (paragraph.lineCount > 0) {
                        ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                    } else {
                        paragraph.size.height
                    }
                    TranslationTextFit.Measurement(
                        fits = !paragraph.hasVisualOverflow &&
                            !paragraph.didOverflowHeight &&
                            !paragraph.didOverflowWidth &&
                            lastLineBottom <= innerHeightPx,
                        keepsWords = TranslationTextFit.keepsWords(
                            cleanText,
                            (0 until paragraph.lineCount - 1).map { paragraph.getLineEnd(it, visibleEnd = true) },
                        ),
                    )
                }
                if (emergencySelection.fits) {
                    FittedTranslationText(innerWidthPx, innerHeightPx, emergencySelection.fontSizeSp)
                } else {
                    val tinySelection = TranslationTextFit.select(
                        minimum = TINY_FONT_SIZE_SP,
                        maximum = EMERGENCY_MIN_FONT_SIZE_SP,
                    ) { candidate ->
                        val paragraph = textMeasurer.measure(
                            text = cleanText,
                            style = translationTextStyle(baseTextStyle, candidate, fontFamily, hyphensMode),
                            constraints = Constraints(minWidth = innerWidthPx, maxWidth = innerWidthPx),
                            softWrap = true,
                            overflow = TextOverflow.Clip,
                        )
                        val lastLineBottom = if (paragraph.lineCount > 0) {
                            ceil(paragraph.getLineBottom(paragraph.lineCount - 1)).toInt()
                        } else {
                            paragraph.size.height
                        }
                        TranslationTextFit.Measurement(
                            fits = !paragraph.didOverflowWidth && lastLineBottom <= innerHeightPx,
                            keepsWords = true,
                        )
                    }
                    if (tinySelection.fits) {
                        FittedTranslationText(innerWidthPx, innerHeightPx, tinySelection.fontSizeSp)
                    } else {
                        rectOverflow = true
                        floorFallback
                    }
                }
            }
            if (rectOverflow && !block.layoutCustomized) {
                val inspectorChip = subcompose("rect_preserve_inspector") {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier
                            .clickable { onLongClick?.invoke() ?: run { showFullTextDialog = true } },
                    ) {
                        Text(
                            text = "Aa",
                            color = Color.White,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }[0].measure(Constraints(maxWidth = outerWidthPx.coerceAtLeast(24), maxHeight = outerHeightPx.coerceAtLeast(20)))
                return@SubcomposeLayout layout(outerWidthPx, outerHeightPx) {
                    inspectorChip.place(
                        x = (outerWidthPx - inspectorChip.width).coerceAtLeast(0),
                        y = (outerHeightPx - inspectorChip.height).coerceAtLeast(0),
                    )
                }
            }
            val innerWidth = with(density) { (selected.widthPx / density.density).dp }

            var finalFontSp = selected.fontSizeSp
            val isRectOutlined = outlineColor != null || (!block.aotPatchBase64.isNullOrBlank() && !block.balloonDetected)
            var placeable = subcompose("final_0") {
                Box(
                    modifier = Modifier.requiredSize(width, height),
                    contentAlignment = boxAlignment,
                ) {
                    TranslationText(
                        text = cleanText,
                        fontSizeSp = finalFontSp,
                        fontFamily = fontFamily,
                        hyphens = hyphensMode,
                        color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                        inkBrush = inkBrush,
                        outlineColor = outlineColor,
                        outlineWidthPx = block.outlineWidthPx,
                        width = innerWidth,
                        outlined = isRectOutlined,
                        modifier = Modifier.rotate(rotation),
                    )
                    if (rectOverflow) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 2.dp)
                                .clickable {
                                    onLongClick?.invoke() ?: run { showFullTextDialog = true }
                                },
                        ) {
                            Text(
                                text = "•••",
                                color = Color.White,
                                fontSize = 9.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }[0].measure(Constraints(maxWidth = outerWidthPx, maxHeight = outerHeightPx))
            var stepAttempt = 1
            while (placeable.height > outerHeightPx && finalFontSp > EMERGENCY_MIN_FONT_SIZE_SP && stepAttempt <= 3) {
                finalFontSp = (finalFontSp - 1).coerceAtLeast(EMERGENCY_MIN_FONT_SIZE_SP)
                placeable = subcompose("final_$stepAttempt") {
                    Box(
                        modifier = Modifier.requiredSize(width, height),
                        contentAlignment = Alignment.Center,
                    ) {
                        TranslationText(
                            text = cleanText,
                            fontSizeSp = finalFontSp,
                            fontFamily = fontFamily,
                            hyphens = hyphensMode,
                            color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
                            inkBrush = inkBrush,
                            outlineColor = outlineColor,
                            outlineWidthPx = block.outlineWidthPx,
                            width = innerWidth,
                            outlined = isRectOutlined,
                            modifier = Modifier.rotate(rotation),
                        )
                    }
                }[0].measure(Constraints(maxWidth = outerWidthPx, maxHeight = outerHeightPx))
                stepAttempt++
            }

            layout(outerWidthPx, outerHeightPx) {
                placeable.place(x = 0, y = 0)
            }
        }
    }
}

@Composable
private fun ShapedContourLines(
    lines: List<String>,
    leftFracs: List<Float>,
    rightFracs: List<Float>,
    outerWidthPx: Int,
    outerHeightPx: Int,
    yOffsetPx: Float,
    lineHeightPx: Float,
    fontSizeSp: Float,
    lineHeightSp: Float,
    fontFamily: FontFamily,
    fontWeight: FontWeight,
    fontStyle: FontStyle,
    hyphens: Hyphens,
    color: Color,
    inkBrush: Brush?,
    outlineColor: Color?,
    outlineWidthPx: Float?,
    outlined: Boolean,
) {
    val density = LocalDensity.current
    val outerWidthDp = with(density) { outerWidthPx.toDp() }
    val baseStyle = translationTextStyle(LocalTextStyle.current, fontSizeSp.roundToInt().coerceAtLeast(2), fontFamily, hyphens)
        .copy(
            fontSize = fontSizeSp.sp,
            lineHeight = lineHeightSp.sp,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
        )
    val luminance = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
    val strokeColor = outlineColor ?: if (luminance < 0.5f) Color.White else Color.Black
    val strokeWidthPx = outlineWidthPx?.takeIf { it > 0f }
        ?: with(density) { (fontSizeSp * 0.22f).coerceIn(2.0f, 6.0f).sp.toPx() }
    val safeHeight = outerHeightPx.coerceAtLeast(1).toFloat()
    val startY = yOffsetPx.coerceIn(0f, (safeHeight - lines.size * lineHeightPx).coerceAtLeast(0f))

    val visualCenterX = BalloonTextShaper.computeVisualCenterXFraction(leftFracs, rightFracs)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = Modifier.width(outerWidthDp),
            horizontalAlignment = Alignment.Start,
        ) {
            lines.forEachIndexed { idx, line ->
                val yTopFrac = ((startY + idx * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
                val yBotFrac = ((startY + (idx + 1) * lineHeightPx) / safeHeight).coerceIn(0f, 1f)
                val slice = BalloonTextShaper.bandSpan(leftFracs, rightFracs, yTopFrac, yBotFrac)
                val sliceCenterRatio = (visualCenterX - slice.leftFraction) / slice.widthFraction.coerceAtLeast(0.08f)
                val sliceLeftDp = with(density) { (outerWidthPx * slice.leftFraction).toDp() }
                val sliceWidthDp = with(density) { (outerWidthPx * slice.widthFraction).coerceAtLeast(4f).toDp() }
                val lineBias = ((sliceCenterRatio - 0.5f) * 2f).coerceIn(-0.45f, 0.45f)
                Box(
                    modifier = Modifier
                        .absoluteOffset(x = sliceLeftDp)
                        .width(sliceWidthDp),
                    contentAlignment = androidx.compose.ui.BiasAlignment(lineBias, 0f),
                ) {
                    if (outlined) {
                        Text(
                            text = line,
                            color = strokeColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            textAlign = TextAlign.Center,
                            style = baseStyle.copy(
                                drawStyle = Stroke(width = strokeWidthPx, join = StrokeJoin.Round),
                            ),
                        )
                    }
                    if (inkBrush != null) {
                        Text(
                            text = line,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            textAlign = TextAlign.Center,
                            style = baseStyle.copy(brush = inkBrush),
                        )
                    } else {
                        Text(
                            text = line,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            textAlign = TextAlign.Center,
                            style = baseStyle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationText(
    text: String,
    fontSizeSp: Int,
    fontFamily: FontFamily,
    hyphens: Hyphens,
    color: Color,
    inkBrush: Brush?,
    outlineColor: Color?,
    outlineWidthPx: Float?,
    width: Dp,
    outlined: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val style = translationTextStyle(LocalTextStyle.current, fontSizeSp, fontFamily, hyphens)
    if (outlined) {
        val density = LocalDensity.current
        val strokeWidthPx = outlineWidthPx?.takeIf { it > 0f }
            ?: with(density) { (fontSizeSp * 0.22f).coerceIn(2.2f, 6.5f).sp.toPx() }
        val luminance = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
        val strokeColor = outlineColor ?: if (luminance < 0.5f) Color.White else Color.Black
        Box(modifier = modifier.width(width), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
                fontFamily = fontFamily,
                color = strokeColor,
                softWrap = true,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
                style = style.copy(
                    drawStyle = Stroke(
                        width = strokeWidthPx,
                        join = StrokeJoin.Round,
                    ),
                ),
                modifier = Modifier.width(width),
            )
            if (inkBrush != null) {
                Text(
                    text = text,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
                    fontFamily = fontFamily,
                    softWrap = true,
                    overflow = TextOverflow.Clip,
                    textAlign = TextAlign.Center,
                    style = style.copy(brush = inkBrush),
                    modifier = Modifier.width(width),
                )
            } else {
                Text(
                    text = text,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
                    fontFamily = fontFamily,
                    color = color,
                    softWrap = true,
                    overflow = TextOverflow.Clip,
                    textAlign = TextAlign.Center,
                    style = style,
                    modifier = Modifier.width(width),
                )
            }
        }
    } else if (inkBrush != null) {
        Text(
            text = text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
            fontFamily = fontFamily,
            softWrap = true,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center,
            style = style.copy(brush = inkBrush),
            modifier = modifier.width(width),
        )
    } else {
        Text(
            text = text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
            fontFamily = fontFamily,
            color = color,
            softWrap = true,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center,
            style = style,
            modifier = modifier.width(width),
        )
    }
}

internal fun translationTextStyle(
    base: TextStyle,
    fontSizeSp: Int,
    fontFamily: FontFamily,
    hyphens: Hyphens = Hyphens.Auto,
): TextStyle = base.copy(
    fontSize = fontSizeSp.sp,
    lineHeight = (fontSizeSp * TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER).sp,
    fontFamily = fontFamily,
    textAlign = TextAlign.Center,
    textDirection = TextDirection.Content,
    lineBreak = LineBreak.Paragraph,
    hyphens = hyphens,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    ),
)

private data class FittedTranslationText(
    val widthPx: Int,
    val heightPx: Int,
    val fontSizeSp: Int,
)

private const val MAX_FONT_SIZE_SP = 48
private const val ABSOLUTE_MIN_FONT_SIZE_SP = 6
private const val MIN_READABLE_FONT_SIZE_SP = 7
private const val EMERGENCY_MIN_FONT_SIZE_SP = 5
private const val SMALL_WHOLE_WORD_FONT_SIZE_SP = 4
private const val TINY_FONT_SIZE_SP = 3
private const val SHAPED_WIDTH_SAFETY = 1.02f
private const val ART_FONT_SIZE_MULTIPLIER = 1.15f
private const val SOURCE_FONT_SIZE_MULTIPLIER = 1.45f

@Composable
private fun SidewaysLineBlock(
    block: TranslationBlock,
    region: TranslationRegion,
    cleanText: String,
    scaleFactor: Float,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val thickPx = minOf(region.width, block.width * 1.2f) * scaleFactor
    val longPx = (region.height * scaleFactor).coerceAtLeast(16f)
    val baseSp = with(density) { (thickPx * 0.62f).toSp() }
    val style = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        color = block.foregroundColor?.let { Color(it) } ?: Color.Black,
        fontSize = baseSp,
    )
    val lineWidth = remember(cleanText, baseSp, fontFamily) {
        measurer.measure(cleanText, style, maxLines = 1, softWrap = false).size.width.toFloat()
    }
    val fit = (longPx * 0.96f / lineWidth.coerceAtLeast(1f)).coerceIn(0.35f, 1f)
    Box(
        modifier = modifier
            .absoluteOffset((region.x * scaleFactor).pxToDp(), (region.y * scaleFactor).pxToDp())
            .requiredSize((region.width * scaleFactor).pxToDp(), longPx.pxToDp()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = cleanText,
            style = style.copy(fontSize = baseSp * fit),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.requiredSize(longPx.pxToDp(), (region.width * scaleFactor).pxToDp()).rotate(90f),
            textAlign = TextAlign.Center,
        )
    }
}
