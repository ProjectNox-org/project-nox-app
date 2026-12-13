package eu.kanade.translation.presentation

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.resolvedLayoutRegion
import eu.kanade.translation.model.withReliableSourceMetrics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Shared fit verifier used by both [SmartTranslationBlock] and [TranslationCleanupBlock] so
 * translated blocks never suffer partial-line bottom clipping and original artwork is preserved
 * untouched whenever clean legible rendering inside the available bounds is impossible.
 */
object TranslationBlockFitGuard {

    const val MIN_READABLE_FONT_SIZE_SP = 7
    const val EMERGENCY_MIN_FONT_SIZE_SP = 5
    const val SAFE_LINE_HEIGHT_MULTIPLIER = 1.12f

    fun isSmallPreserveCandidate(
        block: TranslationBlock,
        outerWidthPx: Int,
        outerHeightPx: Int,
    ): Boolean = block.regionType == TranslationBlock.REGION_TYPE_LABEL ||
        (block.regionType == TranslationBlock.REGION_TYPE_SFX && !block.balloonDetected && (outerWidthPx < 76 || outerHeightPx < 44))

    /**
     * Pure non-Compose verifier for unit tests and benchmark checks: returns true if the wrapped
     * result fits within [boxHeightPx] with zero truncated lines or chord overflow.
     */
    fun verifyResultFitsWithoutClipping(
        shaped: BalloonTextShaper.ShapedResult,
        boxHeightPx: Float,
    ): Boolean {
        if (shaped.lines.isEmpty() || !shaped.fitsInside || shaped.overflowRequiresInspector) return false
        val totalRenderedHeight = shaped.lines.size * shaped.lineHeightPx
        return shaped.yOffsetPx + totalRenderedHeight <= boxHeightPx + 0.5f
    }

    /**
     * Evaluates using Compose's [textMeasurer] whether [block]'s translation can fit completely
     * inside its available region without clipping or dropping lines at or above the safe floor.
     */
    fun canRenderCleanly(
        block: TranslationBlock,
        pageWidth: Float,
        pageHeight: Float,
        densityPx: Float,
        fontScale: Float,
        fontFamily: FontFamily,
        baseTextStyle: TextStyle,
        textMeasurer: TextMeasurer,
        contourFittingEnabled: Boolean = true,
    ): Boolean {
        if (block.layoutCustomized || block.eraseOnly || block.captionOnly) return true
        val cleanText = normalizeTranslationText(block.translation)
        if (cleanText.isEmpty()) return true
        val isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText)
        val effectiveFontFamily = TranslationTypeFonts.familyFor(
            regionType = block.regionType,
            dialogue = fontFamily,
            fontStyle = block.fontStyle,
            text = cleanText,
        )
        val hyphens = if (isRtl) Hyphens.None else Hyphens.Auto
        val heightSample = TranslationScriptHelper.lineHeightSampleFor(cleanText)
        val region = block.resolvedLayoutRegion(pageWidth, pageHeight)
        val scalePx = (densityPx * fontScale).coerceAtLeast(0.0001f)
        val outerWidthPx = region.width.roundToInt()
        val outerHeightPx = region.height.roundToInt()
        if (outerWidthPx <= 8 || outerHeightPx <= 8) return false

        val isSmall = isSmallPreserveCandidate(block, outerWidthPx, outerHeightPx)
        val minSp = if (isSmall) MIN_READABLE_FONT_SIZE_SP else EMERGENCY_MIN_FONT_SIZE_SP
        val minFloorPx = minSp * scalePx
        val sourceSymbolHeightSp = block.withReliableSourceMetrics().symHeight / scalePx
        val sourceCeiling = (sourceSymbolHeightSp * 1.45f).roundToInt().coerceIn(minSp, 48)
        val fontSizeCeiling = TranslationTextFit.maximumFontSize(sourceCeiling, block.balloonDetected)

        val rotation = block.angle.takeIf { abs(it) in 12f..78f } ?: 0f
        val canUseContour = contourFittingEnabled &&
            rotation == 0f &&
            block.contourLeftFractions.size >= 3 &&
            block.contourLeftFractions.size == block.contourRightFractions.size

        if (canUseContour) {
            val typeWeight = when (block.regionType) {
                TranslationBlock.REGION_TYPE_SFX -> FontWeight.Black
                TranslationBlock.REGION_TYPE_SHOUT -> FontWeight.ExtraBold
                else -> FontWeight.Bold
            }
            val typeStyle = if (block.regionType == TranslationBlock.REGION_TYPE_THOUGHT) FontStyle.Italic else FontStyle.Normal
            val shaped = BalloonTextShaper.solve(
                text = cleanText,
                boxWidthPx = outerWidthPx.toFloat(),
                boxHeightPx = outerHeightPx.toFloat(),
                contourLeftFractions = block.contourLeftFractions,
                contourRightFractions = block.contourRightFractions,
                minFontSizePx = minFloorPx.coerceAtMost(fontSizeCeiling * scalePx),
                maxFontSizePx = fontSizeCeiling * scalePx,
                lineHeightMultiplier = SAFE_LINE_HEIGHT_MULTIPLIER,
                horizontalPaddingPx = (outerWidthPx * 0.05f).coerceAtLeast(4f),
                measureLineHeight = { fontPx, nominalLh ->
                    val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                    val sampleMeasured = textMeasurer.measure(
                        text = heightSample,
                        style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), effectiveFontFamily, hyphens)
                            .copy(
                                fontSize = candidateSp.sp,
                                lineHeight = (nominalLh / scalePx).sp,
                                fontWeight = typeWeight,
                                fontStyle = typeStyle,
                            ),
                        softWrap = false,
                        maxLines = 1,
                    )
                    maxOf(nominalLh, sampleMeasured.size.height.toFloat())
                },
            ) { sample, fontPx ->
                val candidateSp = (fontPx / scalePx).coerceAtLeast(2f)
                textMeasurer.measure(
                    text = sample,
                    style = translationTextStyle(baseTextStyle, candidateSp.roundToInt().coerceAtLeast(2), effectiveFontFamily, hyphens)
                        .copy(fontSize = candidateSp.sp, fontWeight = typeWeight, fontStyle = typeStyle),
                    softWrap = false,
                    maxLines = 1,
                ).size.width.toFloat()
            }
            return verifyResultFitsWithoutClipping(shaped, outerHeightPx.toFloat())
        }

        val widestProfile = TranslationFitPolicy.progressiveProfiles(block).last()
        val envelopeW = (outerWidthPx * widestProfile.widthRatio).toInt().coerceAtLeast(1)
        val envelopeH = (outerHeightPx * widestProfile.heightRatio).toInt().coerceAtLeast(1)
        val rotScale = TranslationRotationFit.scaleToFit(
            outerWidth = envelopeW.toFloat(),
            outerHeight = envelopeH.toFloat(),
            contentWidth = envelopeW.toFloat(),
            contentHeight = envelopeH.toFloat(),
            angleDegrees = rotation,
        )
        val innerW = ((envelopeW * rotScale).toInt() - 1).coerceAtLeast(1)
        val innerH = (envelopeH * rotScale).toInt().coerceAtLeast(1)
        val para = textMeasurer.measure(
            text = cleanText,
            style = translationTextStyle(baseTextStyle, minSp, effectiveFontFamily, hyphens),
            constraints = Constraints(maxWidth = innerW),
            softWrap = true,
            overflow = TextOverflow.Clip,
        )
        val lastLineBot = if (para.lineCount > 0) ceil(para.getLineBottom(para.lineCount - 1)).toInt() else para.size.height
        return !para.hasVisualOverflow && !para.didOverflowHeight && !para.didOverflowWidth && lastLineBot <= innerH
    }
}
