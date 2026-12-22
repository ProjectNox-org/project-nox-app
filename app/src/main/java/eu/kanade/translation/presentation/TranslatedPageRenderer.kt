package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.Base64
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.AotPatchCleanup
import eu.kanade.translation.model.DbnetMaskCleanup
import eu.kanade.translation.model.LegacyCleanup
import eu.kanade.translation.model.NoCleanup
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.clamped
import eu.kanade.translation.model.clampedHorizontal
import eu.kanade.translation.model.crossesPageEdge
import eu.kanade.translation.model.fontSourceSymHeight
import eu.kanade.translation.model.isSeamSpanning
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.resolveCleanup
import eu.kanade.translation.model.resolvedLayoutRegion
import eu.kanade.translation.model.sourceRegion
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class OverlayPatch(
    val destRectImg: RectF,
    val bitmap: Bitmap,
)

/**
 * Off-UI pre-rasterized translation overlay patches (with Picture fallback).
 *
 * Rendered once per page on a background dispatcher into tight viewport-culled ARGB_8888 bitmaps
 * and blitted directly by [WebtoonTranslationOverlayView] without inflating Jetpack Compose views
 * or replaying Skia vector display lists during Webtoon scroll.
 */
data class PreparedTranslationOverlay(
    val imgWidth: Float,
    val imgHeight: Float,
    val picture: Picture,
    val blocksRendered: Int,
    val retainedBitmaps: List<Bitmap> = emptyList(),
    val patches: List<OverlayPatch> = emptyList(),
)

/**
 * Pure off-main-thread bitmap + Canvas + StaticLayout renderer for downloaded chapters (Point 03.5)
 * and Arabic/RTL visual evaluation (Point 03.4.1).
 *
 * Uses Android's native `StaticLayout.Builder` + HarfBuzz for contextual Arabic ligatures and
 * bidirectional ordering, `NotoSansArabic-Bold` for Arabic/RTL blocks, `BalloonTextShaper` for
 * contour-guided line wrapping inside polygons, and never erases artwork when text cannot fit cleanly.
 */
object TranslatedPageRenderer {

    data class RenderOptions(
        val font: TranslationFont = TranslationFont.DEFAULT,
        val fontPerBalloonType: Boolean = true,
        val contourFitting: Boolean = true,
        val blendLettering: Boolean = false,
        val maxRenderPixels: Long = 18_000_000L,
    )

    data class RenderedBlockMetrics(
        val blockIndex: Int,
        val text: String,
        val isRtl: Boolean,
        val fontSizePx: Float,
        val bounds: RectF,
        val textBounds: RectF,
        val fitsInsideBubble: Boolean,
        val rendered: Boolean,
    )

    data class RenderResult(
        val bitmap: Bitmap,
        val blocksTotal: Int,
        val blocksRendered: Int,
        val blockMetrics: List<RenderedBlockMetrics>,
    )

    fun renderPage(
        context: Context,
        openSourceStream: () -> InputStream,
        page: PageTranslation,
        options: RenderOptions = RenderOptions(),
    ): RenderResult? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSourceStream().use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        while ((srcW / sampleSize).toLong() * (srcH / sampleSize).toLong() > options.maxRenderPixels) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = openSourceStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) } ?: return null
        val targetBitmap = if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy ?: return null
        }

        val scaleX = targetBitmap.width.toFloat() / page.imgWidth.coerceAtLeast(1f)
        val scaleY = targetBitmap.height.toFloat() / page.imgHeight.coerceAtLeast(1f)
        val result = renderOntoBitmap(
            context = context,
            bitmap = targetBitmap,
            page = page,
            scaleX = scaleX,
            scaleY = scaleY,
            options = options,
        )
        return result
    }

    fun prepareLiveOverlay(
        context: Context,
        page: PageTranslation,
        openSourceStream: (() -> InputStream)?,
        options: RenderOptions = RenderOptions(),
    ): PreparedTranslationOverlay? {
        val pageW = page.imgWidth.takeIf { it > 0f } ?: return null
        val pageH = page.imgHeight.takeIf { it > 0f } ?: return null
        val hasRenderable = page.blocks.any {
            normalizeTranslationText(it.translation).isNotEmpty() ||
                (it.eraseOnly && !it.aotPatchBase64.isNullOrBlank())
        }
        if (!hasRenderable) return null

        val experimentalMaskValid = DbnetCleanupMask.areValidForPage(
            page.blocks.asSequence().mapNotNull { it.dbnetCleanupMask },
            pageW,
            pageH,
        )
        val needsSourcePixels = openSourceStream != null && page.blocks.any { block ->
            val cleanText = normalizeTranslationText(block.translation)
            cleanText.isNotEmpty() && !block.captionOnly &&
                when (block.resolveCleanup(pageW, pageH, experimentalMaskValid)) {
                    is LegacyCleanup -> true
                    NoCleanup -> !block.balloonDetected && !block.eraseOnly
                    else -> false
                }
        }

        var sourceBitmap: Bitmap? = null
        if (needsSourcePixels && openSourceStream != null) {
            sourceBitmap = runCatching {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                openSourceStream().use { BitmapFactory.decodeStream(it, null, boundsOpts) }
                val srcW = boundsOpts.outWidth
                val srcH = boundsOpts.outHeight
                if (srcW <= 0 || srcH <= 0) return@runCatching null
                var sampleSize = 1
                while ((srcW / sampleSize).toLong() * (srcH / sampleSize).toLong() > options.maxRenderPixels) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inMutable = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                openSourceStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            }.getOrNull()
        }

        val recordW = (sourceBitmap?.width ?: min(1080f, pageW).roundToInt()).coerceAtLeast(1)
        val recordH = (sourceBitmap?.height ?: (pageH * (recordW.toFloat() / pageW)).roundToInt()).coerceAtLeast(1)
        val scaleX = recordW.toFloat() / pageW
        val scaleY = recordH.toFloat() / pageH
        val patches = ArrayList<OverlayPatch>()
        val tempRetained = ArrayList<Bitmap>()
        var renderedCount = 0
        try {
            val resolvedLayouts = TranslationLayoutCollisionResolver.resolveLayoutsAndContours(
                page.blocks,
                pageW,
                pageH,
            )
            data class PlannedEntry(
                val index: Int,
                val block: TranslationBlock,
                val cleanText: String,
                val region: TranslationRegion,
                val leftFracs: List<Float>,
                val rightFracs: List<Float>,
                val boxRect: RectF,
                val plan: PlannedText?,
                val approxBounds: RectF,
            )
            val entries = ArrayList<PlannedEntry>(page.blocks.size)
            val padPx = 28f
            page.blocks.forEachIndexed { index, block ->
                val cleanText = normalizeTranslationText(block.translation)
                val resolved = resolvedLayouts.getOrNull(index)
                val rawRegion = resolved?.region ?: block.resolvedLayoutRegion(pageW, pageH)
                val region = if (block.crossesPageEdge(pageH) || rawRegion.isSeamSpanning(pageH)) {
                    rawRegion.clampedHorizontal(pageW)
                } else {
                    rawRegion.clamped(pageW, pageH)
                }
                if (cleanText.isEmpty()) {
                    if (block.eraseOnly && !block.aotPatchBase64.isNullOrBlank()) {
                        val b = RectF(
                            (region.x * scaleX - padPx).coerceAtLeast(0f),
                            (region.y * scaleY - padPx).coerceAtLeast(0f),
                            (region.x + region.width) * scaleX + padPx,
                            (region.y + region.height) * scaleY + padPx,
                        )
                        entries += PlannedEntry(index, block, cleanText, region, block.contourLeftFractions, block.contourRightFractions, b, null, b)
                    }
                    return@forEachIndexed
                }
                if (shouldSkipIdenticalNonSpeechRender(block, cleanText)) return@forEachIndexed
                if (block.captionOnly && !block.layoutCustomized) {
                    val estW = max(region.width * 1.25f, 180f) * scaleX
                    val estH = max(region.height * 1.5f, 96f) * scaleY
                    val cx = (region.x + region.width * 0.5f) * scaleX
                    val top = (region.y + region.height + 6f) * scaleY
                    val b = RectF(
                        (cx - estW * 0.5f - padPx).coerceAtLeast(0f),
                        (top - 12f).coerceAtLeast(0f),
                        (cx + estW * 0.5f + padPx).coerceAtMost(recordW.toFloat()),
                        (top + estH + padPx).coerceAtMost(recordH.toFloat()),
                    )
                    entries += PlannedEntry(index, block, cleanText, region, emptyList(), emptyList(), b, null, b)
                    return@forEachIndexed
                }
                val leftFracs = resolved?.contourLeftFractions?.takeIf { it.isNotEmpty() } ?: block.contourLeftFractions
                val rightFracs = resolved?.contourRightFractions?.takeIf { it.isNotEmpty() } ?: block.contourRightFractions
                val boxRect = RectF(
                    region.x * scaleX,
                    region.y * scaleY,
                    (region.x + region.width) * scaleX,
                    (region.y + region.height) * scaleY,
                )
                val plan = planBlockText(
                    context = context,
                    block = block,
                    cleanText = cleanText,
                    region = region,
                    leftFracs = leftFracs,
                    rightFracs = rightFracs,
                    scaleX = scaleX,
                    scaleY = scaleY,
                    options = options,
                )
                val srcTinyImpossible = !block.layoutCustomized &&
                    (block.width * scaleX < 28f || block.height * scaleY < 22f)
                val isTinyImpossibleBox = srcTinyImpossible ||
                    boxRect.width() < 36f ||
                    boxRect.height() < 30f ||
                    TranslationBlockFitGuard.isSmallPreserveCandidate(
                        block,
                        boxRect.width().roundToInt(),
                        boxRect.height().roundToInt(),
                    )
                if (plan == null || srcTinyImpossible || (!plan.fitsInsideBubble && (isTinyImpossibleBox || (block.balloonDetected && cleanText.length > 80)))) {
                    return@forEachIndexed
                }
                val b = RectF(boxRect)
                for (src in block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }) {
                    b.union(
                        src.x * scaleX - padPx,
                        src.y * scaleY - padPx,
                        (src.x + src.width) * scaleX + padPx,
                        (src.y + src.height) * scaleY + padPx,
                    )
                }
                b.inset(-padPx, -padPx)
                b.intersect(0f, 0f, recordW.toFloat(), recordH.toFloat())
                if (b.width() >= 4f && b.height() >= 4f) {
                    entries += PlannedEntry(index, block, cleanText, region, leftFracs, rightFracs, boxRect, plan, b)
                }
            }

            // Cluster nearby blocks vertically/spatially so connected double balloons preserve strict
            // two-pass rendering (all cleanups first, then all texts) inside compact tight bitmaps.
            val mergeGap = 36f
            val sortedEntries = entries.sortedBy { it.approxBounds.top }
            val clusters = ArrayList<Pair<RectF, MutableList<PlannedEntry>>>()
            for (entry in sortedEntries) {
                val targetCluster = clusters.firstOrNull { (rect, _) ->
                    val expanded = RectF(rect).apply { inset(-mergeGap, -mergeGap) }
                    RectF.intersects(expanded, entry.approxBounds)
                }
                if (targetCluster != null) {
                    targetCluster.first.union(entry.approxBounds)
                    targetCluster.second += entry
                } else {
                    clusters += RectF(entry.approxBounds) to mutableListOf(entry)
                }
            }

            val capScale = min(1f, 2_400_000f / (clusters.sumOf { (r, _) -> r.width().toDouble() * r.height().toDouble() }.coerceAtLeast(1.0).toFloat()))
            for ((clusterRect, clusterEntries) in clusters) {
                val x0 = floor(clusterRect.left).toInt().coerceIn(0, recordW - 1)
                val y0 = floor(clusterRect.top).toInt().coerceIn(0, recordH - 1)
                val x1 = ceil(clusterRect.right).toInt().coerceIn(x0 + 1, recordW)
                val y1 = ceil(clusterRect.bottom).toInt().coerceIn(y0 + 1, recordH)
                val cw = (x1 - x0).coerceAtLeast(1)
                val ch = (y1 - y0).coerceAtLeast(1)
                val bmpW = (cw * capScale).roundToInt().coerceAtLeast(1)
                val bmpH = (ch * capScale).roundToInt().coerceAtLeast(1)
                val patchBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val patchCanvas = Canvas(patchBmp)
                if (capScale < 0.999f) {
                    patchCanvas.scale(bmpW.toFloat() / cw.toFloat(), bmpH.toFloat() / ch.toFloat())
                }
                patchCanvas.translate(-x0.toFloat(), -y0.toFloat())

                for (entry in clusterEntries) {
                    if (entry.cleanText.isEmpty() && entry.block.eraseOnly) {
                        drawBlockCleanupOnly(sourceBitmap, patchCanvas, entry.block, entry.region, pageW, pageH, scaleX, scaleY, experimentalMaskValid, tempRetained)
                    } else if (entry.plan != null) {
                        drawBlockCleanup(
                            bitmap = sourceBitmap,
                            canvas = patchCanvas,
                            block = entry.block,
                            region = entry.region,
                            leftFracs = entry.leftFracs,
                            rightFracs = entry.rightFracs,
                            pageW = pageW,
                            pageH = pageH,
                            scaleX = scaleX,
                            scaleY = scaleY,
                            experimentalMaskValid = experimentalMaskValid,
                            retainBitmaps = tempRetained,
                        )
                    }
                }
                for (entry in clusterEntries) {
                    if (entry.cleanText.isEmpty()) continue
                    if (entry.block.captionOnly && !entry.block.layoutCustomized) {
                        drawCaptionPill(
                            context = context,
                            canvas = patchCanvas,
                            block = entry.block,
                            cleanText = entry.cleanText,
                            pageW = pageW,
                            pageH = pageH,
                            scaleX = scaleX,
                            scaleY = scaleY,
                            options = options,
                            pageCanvasW = recordW.toFloat(),
                            pageCanvasH = recordH.toFloat(),
                        )
                        renderedCount++
                    } else if (entry.plan != null) {
                        drawPlannedText(patchCanvas, entry.block, entry.boxRect, entry.plan, options, backdropBitmap = sourceBitmap)
                        renderedCount++
                    }
                }
                runCatching { patchBmp.prepareToDraw() }
                patches += OverlayPatch(
                    destRectImg = RectF(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat()),
                    bitmap = patchBmp,
                )
            }
        } finally {
            sourceBitmap?.recycle()
            for (tmp in tempRetained) {
                if (!tmp.isRecycled) tmp.recycle()
            }
        }
        return PreparedTranslationOverlay(
            imgWidth = recordW.toFloat(),
            imgHeight = recordH.toFloat(),
            picture = Picture(),
            blocksRendered = renderedCount,
            retainedBitmaps = emptyList(),
            patches = patches,
        )
    }

    fun renderOntoBitmap(
        context: Context,
        bitmap: Bitmap,
        page: PageTranslation,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        options: RenderOptions = RenderOptions(),
    ): RenderResult {
        val canvas = Canvas(bitmap)
        val pageW = page.imgWidth.takeIf { it > 0f } ?: bitmap.width.toFloat()
        val pageH = page.imgHeight.takeIf { it > 0f } ?: bitmap.height.toFloat()
        val experimentalMaskValid = DbnetCleanupMask.areValidForPage(
            page.blocks.asSequence().mapNotNull { it.dbnetCleanupMask },
            pageW,
            pageH,
        )
        return renderInternal(
            context = context,
            bitmap = bitmap,
            canvas = canvas,
            page = page,
            pageW = pageW,
            pageH = pageH,
            scaleX = scaleX,
            scaleY = scaleY,
            options = options,
            experimentalMaskValid = experimentalMaskValid,
            retainBitmaps = null,
        )
    }

    private fun renderInternal(
        context: Context,
        bitmap: Bitmap?,
        canvas: Canvas,
        page: PageTranslation,
        pageW: Float,
        pageH: Float,
        scaleX: Float,
        scaleY: Float,
        options: RenderOptions,
        experimentalMaskValid: Boolean,
        retainBitmaps: MutableList<Bitmap>?,
    ): RenderResult {
        val resolvedLayouts = TranslationLayoutCollisionResolver.resolveLayoutsAndContours(
            page.blocks,
            pageW,
            pageH,
        )

        var renderedCount = 0
        val metricsByIndex = arrayOfNulls<RenderedBlockMetrics>(page.blocks.size)
        val pendingRender = ArrayList<PendingRenderBlock>(page.blocks.size)

        page.blocks.forEachIndexed { index, block ->
            val cleanText = normalizeTranslationText(block.translation)
            if (cleanText.isEmpty()) {
                if (block.eraseOnly && !block.aotPatchBase64.isNullOrBlank()) {
                    drawBlockCleanupOnly(bitmap, canvas, block, resolvedLayouts.getOrNull(index)?.region, pageW, pageH, scaleX, scaleY, experimentalMaskValid, retainBitmaps)
                }
                return@forEachIndexed
            }
            if (shouldSkipIdenticalNonSpeechRender(block, cleanText)) {
                return@forEachIndexed
            }

            if (block.captionOnly && !block.layoutCustomized) {
                val rect = drawCaptionPill(context, canvas, block, cleanText, pageW, pageH, scaleX, scaleY, options)
                renderedCount++
                metricsByIndex[index] = RenderedBlockMetrics(
                    blockIndex = index,
                    text = cleanText,
                    isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText),
                    fontSizePx = rect.height() * 0.45f,
                    bounds = rect,
                    textBounds = rect,
                    fitsInsideBubble = true,
                    rendered = true,
                )
                return@forEachIndexed
            }

            val resolved = resolvedLayouts.getOrNull(index)
            val rawRegion = resolved?.region ?: block.resolvedLayoutRegion(pageW, pageH)
            val region = if (block.crossesPageEdge(pageH) || rawRegion.isSeamSpanning(pageH)) {
                rawRegion.clampedHorizontal(pageW)
            } else {
                rawRegion.clamped(pageW, pageH)
            }
            val leftFracs = resolved?.contourLeftFractions?.takeIf { it.isNotEmpty() } ?: block.contourLeftFractions
            val rightFracs = resolved?.contourRightFractions?.takeIf { it.isNotEmpty() } ?: block.contourRightFractions
            val boxRect = RectF(
                region.x * scaleX,
                region.y * scaleY,
                (region.x + region.width) * scaleX,
                (region.y + region.height) * scaleY,
            )

            val plan = planBlockText(
                context = context,
                block = block,
                cleanText = cleanText,
                region = region,
                leftFracs = leftFracs,
                rightFracs = rightFracs,
                scaleX = scaleX,
                scaleY = scaleY,
                options = options,
            )

            val srcTinyImpossible = !block.layoutCustomized &&
                (block.width * scaleX < 28f || block.height * scaleY < 22f)
            val isTinyImpossibleBox = srcTinyImpossible ||
                boxRect.width() < 36f ||
                boxRect.height() < 30f ||
                TranslationBlockFitGuard.isSmallPreserveCandidate(
                    block,
                    boxRect.width().roundToInt(),
                    boxRect.height().roundToInt(),
                )
            if (plan == null || srcTinyImpossible || (!plan.fitsInsideBubble && (isTinyImpossibleBox || !block.balloonDetected))) {
                metricsByIndex[index] = RenderedBlockMetrics(
                    blockIndex = index,
                    text = cleanText,
                    isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText),
                    fontSizePx = 0f,
                    bounds = boxRect,
                    textBounds = boxRect,
                    fitsInsideBubble = false,
                    rendered = false,
                )
                return@forEachIndexed
            }

            pendingRender += PendingRenderBlock(
                index = index,
                block = block,
                cleanText = cleanText,
                region = region,
                leftFracs = leftFracs,
                rightFracs = rightFracs,
                boxRect = boxRect,
                plan = plan,
            )
        }

        // Strict two-pass rendering: erase original text across ALL blocks before drawing ANY
        // translated lettering so adjacent connected balloons never paint white over sibling text.
        resolveFinalRenderedBoxCollisions(pendingRender)
        pendingRender.forEach { item ->
            drawBlockCleanup(
                bitmap = bitmap,
                canvas = canvas,
                block = item.block,
                region = item.region,
                leftFracs = item.leftFracs,
                rightFracs = item.rightFracs,
                pageW = pageW,
                pageH = pageH,
                scaleX = scaleX,
                scaleY = scaleY,
                experimentalMaskValid = experimentalMaskValid,
                retainBitmaps = retainBitmaps,
            )
        }
        pendingRender.forEach { item ->
            val textBounds = drawPlannedText(canvas, item.block, item.boxRect, item.plan, options, backdropBitmap = bitmap)
            renderedCount++
            metricsByIndex[item.index] = RenderedBlockMetrics(
                blockIndex = item.index,
                text = item.cleanText,
                isRtl = item.plan.isRtl,
                fontSizePx = item.plan.fontSizePx,
                bounds = item.boxRect,
                textBounds = textBounds,
                fitsInsideBubble = item.plan.fitsInsideBubble,
                rendered = true,
            )
        }

        return RenderResult(
            bitmap = bitmap ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
            blocksTotal = page.blocks.count { normalizeTranslationText(it.translation).isNotEmpty() },
            blocksRendered = renderedCount,
            blockMetrics = metricsByIndex.filterNotNull(),
        )
    }

    private fun resolveFinalRenderedBoxCollisions(pending: List<PendingRenderBlock>) {
        if (pending.size <= 1) return
        repeat(2) {
            for (i in 0 until pending.size) {
                val a = pending[i]
                if (a.block.layoutCustomized) continue
                for (j in i + 1 until pending.size) {
                    val b = pending[j]
                    if (b.block.layoutCustomized) continue
                    val ra = a.boxRect
                    val rb = b.boxRect
                    val iw = (min(ra.right, rb.right) - max(ra.left, rb.left)).coerceAtLeast(0f)
                    val ih = (min(ra.bottom, rb.bottom) - max(ra.top, rb.top)).coerceAtLeast(0f)
                    val inter = iw * ih
                    if (inter <= 0f) continue
                    val minArea = min(ra.width() * ra.height(), rb.width() * rb.height()).coerceAtLeast(1f)
                    if (inter / minArea <= 0.08f) continue
                    val gap = 2f
                    val cay = ra.centerY()
                    val cby = rb.centerY()
                    val cax = ra.centerX()
                    val cbx = rb.centerX()
                    if (abs(cby - cay) >= abs(cbx - cax) * 0.45f) {
                        val (top, bot) = if (cay <= cby) ra to rb else rb to ra
                        val mid = (top.bottom + bot.top) * 0.5f
                        if (mid - gap > top.top + 18f && bot.bottom > mid + gap + 18f) {
                            top.bottom = mid - gap
                            bot.top = mid + gap
                        }
                    } else {
                        val (left, right) = if (cax <= cbx) ra to rb else rb to ra
                        val mid = (left.right + right.left) * 0.5f
                        if (mid - gap > left.left + 24f && right.right > mid + gap + 24f) {
                            left.right = mid - gap
                            right.left = mid + gap
                        }
                    }
                }
            }
        }
    }

    private data class PendingRenderBlock(
        val index: Int,
        val block: TranslationBlock,
        val cleanText: String,
        val region: TranslationRegion,
        val leftFracs: List<Float>,
        val rightFracs: List<Float>,
        val boxRect: RectF,
        val plan: PlannedText,
    )

    private data class PlannedText(
        val lines: List<String>,
        val fontSizePx: Float,
        val lineHeightPx: Float,
        val yOffsetPx: Float,
        val isRtl: Boolean,
        val useContourSlices: Boolean,
        val leftFracs: List<Float>,
        val rightFracs: List<Float>,
        val typeface: android.graphics.Typeface,
        val fitsInsideBubble: Boolean,
        val rotationDeg: Float,
        val boxLeftFraction: Float = 0f,
        val boxRightFraction: Float = 1f,
        val boxTopFraction: Float = 0f,
        val boxBottomFraction: Float = 1f,
    )

    private fun planBlockText(
        context: Context,
        block: TranslationBlock,
        cleanText: String,
        region: TranslationRegion,
        leftFracs: List<Float>,
        rightFracs: List<Float>,
        scaleX: Float,
        scaleY: Float,
        options: RenderOptions,
    ): PlannedText? {
        val boxW = region.width * scaleX
        val boxH = region.height * scaleY
        if (boxW < 28f || boxH < 22f) return null

        val isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText)
        val typeface = TranslationTypeFonts.typefaceFor(
            context = context,
            regionType = block.regionType,
            dialogueFont = options.font,
            fontStyle = block.fontStyle,
            text = cleanText,
            fontPerBalloonType = options.fontPerBalloonType,
        )
        val baseSymH = block.fontSourceSymHeight() * scaleY
        val symH = if (!block.balloonDetected) baseSymH * 1.15f else baseSymH
        val sourceCeiling = (symH * if (block.balloonDetected) 1.65f else 1.45f).coerceIn(12f, 96f)
        val isSmallPreserve = TranslationBlockFitGuard.isSmallPreserveCandidate(block, boxW.roundToInt(), boxH.roundToInt())
        val areaCeiling = if (block.balloonDetected && !isSmallPreserve) {
            kotlin.math.sqrt((boxW * boxH * 0.62f) / cleanText.length.coerceAtLeast(1).toFloat())
                .coerceIn(sourceCeiling, min(boxH * 0.50f, 92f).coerceAtLeast(sourceCeiling))
        } else {
            sourceCeiling
        }
        val maxFontPx = if (block.balloonDetected) areaCeiling.coerceAtMost(92f) else min(sourceCeiling, 62f)
        val minFontPx = if (isSmallPreserve) {
            max(10f, boxH.coerceAtMost(24f) * 0.35f)
        } else {
            9f
        }.coerceAtMost(maxFontPx)

        // Only apply 2D perspective rotation on true SYSTEM windows, rectangular captions,
        // or short floating non-balloon signs — NEVER tilt normal rounded speech bubbles.
        val isSystemOrTiltedHud = block.regionType == TranslationBlock.REGION_TYPE_SYSTEM ||
            block.fontStyle == "sistema" ||
            (block.regionType == TranslationBlock.REGION_TYPE_CAPTION && !block.balloonDetected && abs(block.angle) in 7f..55f)
        val allowRotation = isSystemOrTiltedHud || (!block.balloonDetected && cleanText.length <= 22 && block.text.lines().size <= 2)
        val rotation = if (allowRotation) {
            val minAng = if (isSystemOrTiltedHud) 7f else 12f
            block.angle.takeIf { abs(it) in minAng..55f } ?: 0f
        } else {
            0f
        }
        val hasContour = options.contourFitting &&
            !block.layoutCustomized &&
            rotation == 0f &&
            leftFracs.size >= 3 &&
            leftFracs.size == rightFracs.size &&
            block.regionType != TranslationBlock.REGION_TYPE_CAPTION &&
            block.regionType != TranslationBlock.REGION_TYPE_SYSTEM

        val minEdgeInset = if (block.regionType == TranslationBlock.REGION_TYPE_SHOUT) 0.07f else 0.055f
        var effLeft = if (hasContour) leftFracs.map { it.coerceIn(minEdgeInset, 0.85f) } else listOf(0.055f, 0.055f, 0.055f)
        var effRight = if (hasContour) rightFracs.map { it.coerceIn(0.15f, 1f - minEdgeInset) } else listOf(0.945f, 0.945f, 0.945f)
        if (hasContour && block.balloonDetected && cleanText.length >= 35 && region.width > 1f && block.width >= region.width * 0.72f) {
            val n = effLeft.size
            val midSpans = (n / 4..(n * 3) / 4).map { idx ->
                val i = idx.coerceIn(0, n - 1)
                (effRight[i] - effLeft[i]).coerceAtLeast(0f)
            }.sorted()
            val medianSpan = midSpans.getOrNull(midSpans.size / 2) ?: 1f
            if (medianSpan < 0.55f) {
                val srcLeftF = ((block.x - region.x) / region.width).coerceIn(0.04f, 0.40f)
                val srcRightF = (((block.x + block.width) - region.x) / region.width).coerceIn(0.60f, 0.96f)
                effLeft = effLeft.map { minOf(it, srcLeftF) }
                effRight = effRight.map { maxOf(it, srcRightF) }
            }
        }
        val padRatio = if (block.regionType == TranslationBlock.REGION_TYPE_SHOUT) 0.07f else 0.052f
        val padPx = if (hasContour) max(boxW * padRatio, 5.5f) else max(boxW * 0.045f, 4.5f)
        val anchorY = if (block.balloonDetected && hasContour) {
            null
        } else if (hasContour && region.height > 1f) {
            ((block.y + block.height * 0.5f - region.y) / region.height)
                .takeIf { it.isFinite() }
                ?.coerceIn(0.25f, 0.75f)
        } else {
            null
        }

        val noBubbleBg = !block.balloonDetected && (block.backgroundColor == null || block.regionType != TranslationBlock.REGION_TYPE_CAPTION)
        val isOutlined = block.outlineColor?.takeIf { usefulOutline(block, it) } != null ||
            noBubbleBg ||
            (!block.aotPatchBase64.isNullOrBlank() && !block.balloonDetected)

        val probePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            if (isRtl) textLocale = TranslationScriptHelper.localeForText(cleanText)
        }

        fun measureWidth(sample: String, fontSizePx: Float): Float {
            probePaint.textSize = fontSizePx
            val strokeExtra = if (isOutlined) (fontSizePx * 0.16f).coerceIn(2f, 8f) else 0f
            return probePaint.measureText(sample) * 1.06f + strokeExtra
        }

        fun measureLineHeight(fontSizePx: Float, nominalLh: Float): Float {
            probePaint.textSize = fontSizePx
            val fm = probePaint.fontMetrics
            val glyphH = (fm.descent - fm.ascent) + if (isRtl) fontSizePx * 0.14f else 0f
            val strokeExtra = if (isOutlined) (fontSizePx * 0.10f).coerceIn(1f, 4f) else 0f
            return max(nominalLh, glyphH + strokeExtra)
        }

        val lhMult = if (isRtl) 1.22f else TranslationBlockFitGuard.SAFE_LINE_HEIGHT_MULTIPLIER

        fun solveContourWith(floorPx: Float, allowWordSplit: Boolean) = BalloonTextShaper.solve(
            text = cleanText,
            boxWidthPx = boxW,
            boxHeightPx = boxH,
            contourLeftFractions = effLeft,
            contourRightFractions = effRight,
            minFontSizePx = floorPx.coerceAtMost(maxFontPx),
            maxFontSizePx = maxFontPx,
            lineHeightMultiplier = lhMult,
            horizontalPaddingPx = padPx,
            anchorYFraction = anchorY,
            measureLineHeight = ::measureLineHeight,
            allowWordSplit = allowWordSplit,
            measureWidth = ::measureWidth,
        )

        val readableFloorPx = (if (isRtl) max(minFontPx, 9f) else max(minFontPx, 8f)).coerceAtMost(maxFontPx)
        val noSplitReadable = solveContourWith(readableFloorPx, allowWordSplit = false).takeIf {
            TranslationBlockFitGuard.verifyResultFitsWithoutClipping(it, boxH)
        }
        // Only prefer split/hyphenated wrap over intact-word wrap when avoiding splits would shrink text unreadably tiny (< 60% of split size), and NEVER hyphenate RTL/Arabic.
        val withSplit = if (!isRtl && (noSplitReadable == null || noSplitReadable.fontSizePx < maxFontPx * 0.58f)) {
            solveContourWith(readableFloorPx, allowWordSplit = true).takeIf {
                TranslationBlockFitGuard.verifyResultFitsWithoutClipping(it, boxH)
            }
        } else {
            null
        }
        val shaped = when {
            noSplitReadable != null && withSplit != null && withSplit.fontSizePx >= noSplitReadable.fontSizePx * 1.25f -> withSplit
            noSplitReadable != null -> noSplitReadable
            else -> solveContourWith(minFontPx, allowWordSplit = false).takeIf {
                TranslationBlockFitGuard.verifyResultFitsWithoutClipping(it, boxH)
            } ?: solveContourWith(readableFloorPx, allowWordSplit = true)
        }

        if (TranslationBlockFitGuard.verifyResultFitsWithoutClipping(shaped, boxH)) {
            return PlannedText(
                lines = shaped.lines,
                fontSizePx = shaped.fontSizePx,
                lineHeightPx = shaped.lineHeightPx,
                yOffsetPx = shaped.yOffsetPx,
                isRtl = isRtl,
                useContourSlices = hasContour,
                leftFracs = effLeft,
                rightFracs = effRight,
                typeface = typeface,
                fitsInsideBubble = true,
                rotationDeg = rotation,
            )
        }

        // Cronos wallbox fallback with strict 6% inner margin and iterative shrink to guarantee 0% vertical/horizontal overflow.
        val wallRect = if (hasContour) BalloonTextShaper.inscribedRect(effLeft, effRight) else null
        val wallL = wallRect?.get(0)?.coerceIn(0.06f, 0.45f) ?: 0.06f
        val wallR = wallRect?.get(1)?.coerceIn((wallL + 0.20f).coerceAtMost(0.94f), 0.94f) ?: 0.94f
        val wallT = wallRect?.get(2)?.coerceIn(0.06f, 0.45f) ?: 0.06f
        val wallB = wallRect?.get(3)?.coerceIn((wallT + 0.20f).coerceAtMost(0.94f), 0.94f) ?: 0.94f
        val wallW = (boxW * (wallR - wallL)).coerceAtLeast(8f)
        val wallH = (boxH * (wallB - wallT)).coerceAtLeast(8f)
        val rectLeftFracs = listOf(0.06f, 0.06f, 0.06f)
        val rectRightFracs = listOf(0.94f, 0.94f, 0.94f)
        val wallShaped = BalloonTextShaper.solve(
            text = cleanText,
            boxWidthPx = wallW,
            boxHeightPx = wallH,
            contourLeftFractions = rectLeftFracs,
            contourRightFractions = rectRightFracs,
            minFontSizePx = readableFloorPx,
            maxFontSizePx = maxFontPx,
            lineHeightMultiplier = lhMult,
            horizontalPaddingPx = max(wallW * 0.04f, 2f),
            anchorYFraction = null,
            measureLineHeight = ::measureLineHeight,
            allowWordSplit = true,
            measureWidth = ::measureWidth,
        )
        var wallFits = TranslationBlockFitGuard.verifyResultFitsWithoutClipping(wallShaped, wallH)
        var finalShaped = wallShaped
        val isTinyBox = wallW < 36f || wallH < 30f ||
            TranslationBlockFitGuard.isSmallPreserveCandidate(block, wallW.roundToInt(), wallH.roundToInt())
        if (wallW < 28f || wallH < 22f) {
            wallFits = false
        }
        if (!wallFits && !isTinyBox && block.regionType != TranslationBlock.REGION_TYPE_SFX) {
            var shrinkMax = (readableFloorPx - 0.5f).coerceAtLeast(5.5f)
            while (!wallFits && shrinkMax >= 5.5f) {
                val rescue = BalloonTextShaper.solve(
                    text = cleanText,
                    boxWidthPx = wallW,
                    boxHeightPx = wallH,
                    contourLeftFractions = rectLeftFracs,
                    contourRightFractions = rectRightFracs,
                    minFontSizePx = 5.5f,
                    maxFontSizePx = shrinkMax,
                    lineHeightMultiplier = 1.08f,
                    horizontalPaddingPx = max(wallW * 0.03f, 2f),
                    anchorYFraction = null,
                    measureLineHeight = ::measureLineHeight,
                    allowWordSplit = true,
                    measureWidth = ::measureWidth,
                )
                finalShaped = rescue
                wallFits = TranslationBlockFitGuard.verifyResultFitsWithoutClipping(rescue, wallH)
                if (wallFits || shrinkMax <= 5.5f) break
                shrinkMax = (shrinkMax - 1.0f).coerceAtLeast(5.5f)
            }
        }
        return PlannedText(
            lines = finalShaped.lines,
            fontSizePx = finalShaped.fontSizePx,
            lineHeightPx = finalShaped.lineHeightPx,
            yOffsetPx = finalShaped.yOffsetPx,
            isRtl = isRtl,
            useContourSlices = false,
            leftFracs = rectLeftFracs,
            rightFracs = rectRightFracs,
            typeface = typeface,
            fitsInsideBubble = wallFits,
            rotationDeg = rotation,
            boxLeftFraction = wallL,
            boxRightFraction = wallR,
            boxTopFraction = wallT,
            boxBottomFraction = wallB,
        )
    }

    private fun emergencyPlanBlockText(
        context: Context,
        block: TranslationBlock,
        cleanText: String,
        region: TranslationRegion,
        scaleX: Float,
        scaleY: Float,
        options: RenderOptions,
    ): PlannedText? {
        if (cleanText.isBlank() || block.eraseOnly) return null
        val boxW = (region.width * scaleX).coerceAtLeast(18f)
        val boxH = (region.height * scaleY).coerceAtLeast(14f)
        val isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText)
        val typeface = TranslationTypeFonts.typefaceFor(
            context = context,
            regionType = block.regionType,
            dialogueFont = options.font,
            fontStyle = block.fontStyle,
            text = cleanText,
            fontPerBalloonType = options.fontPerBalloonType,
        )
        val rectLeftFracs = listOf(0.03f, 0.03f, 0.03f)
        val rectRightFracs = listOf(0.97f, 0.97f, 0.97f)
        val minEmergencyPx = 5.5f
        val maxEmergencyPx = max(minEmergencyPx, min(boxH * 0.55f, 16f))
        val probePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            if (isRtl) textLocale = TranslationScriptHelper.localeForText(cleanText)
        }
        val shaped = BalloonTextShaper.solve(
            text = cleanText,
            boxWidthPx = boxW,
            boxHeightPx = boxH,
            contourLeftFractions = rectLeftFracs,
            contourRightFractions = rectRightFracs,
            minFontSizePx = minEmergencyPx,
            maxFontSizePx = maxEmergencyPx,
            lineHeightMultiplier = if (isRtl) 1.20f else 1.10f,
            horizontalPaddingPx = 2f,
            allowWordSplit = true,
            measureLineHeight = { px, nom ->
                probePaint.textSize = px
                val fm = probePaint.fontMetrics
                max(nom, fm.descent - fm.ascent)
            },
            measureWidth = { s, px ->
                probePaint.textSize = px
                probePaint.measureText(s) * 1.04f
            },
        )
        val isEmergencySystemOrTilted = block.regionType == TranslationBlock.REGION_TYPE_SYSTEM ||
            block.fontStyle == "sistema" ||
            (block.regionType == TranslationBlock.REGION_TYPE_CAPTION && abs(block.angle) in 4f..45f)
        return PlannedText(
            lines = shaped.lines,
            fontSizePx = shaped.fontSizePx,
            lineHeightPx = shaped.lineHeightPx,
            yOffsetPx = shaped.yOffsetPx,
            isRtl = isRtl,
            useContourSlices = false,
            leftFracs = rectLeftFracs,
            rightFracs = rectRightFracs,
            typeface = typeface,
            fitsInsideBubble = shaped.fitsInside,
            rotationDeg = if (isEmergencySystemOrTilted) {
                block.angle.takeIf { abs(it) in 4f..55f } ?: 0f
            } else if (!block.balloonDetected && cleanText.length <= 24) {
                block.angle.takeIf { abs(it) in 12f..55f } ?: 0f
            } else {
                0f
            },
        )
    }

    private fun drawPlannedText(
        canvas: Canvas,
        block: TranslationBlock,
        boxRect: RectF,
        plan: PlannedText,
        options: RenderOptions,
        backdropBitmap: Bitmap? = null,
    ): RectF {
        val uncontainedOverArt = !block.balloonDetected &&
            block.regionType != TranslationBlock.REGION_TYPE_CAPTION &&
            block.aotPatchBase64.isNullOrBlank()
        val noBubbleBg = (!block.balloonDetected && block.backgroundColor == null) || uncontainedOverArt
        val fgInt = block.foregroundColor ?: if (noBubbleBg) Color.WHITE else Color.BLACK
        val fgLum = (Color.red(fgInt) * 299 + Color.green(fgInt) * 587 + Color.blue(fgInt) * 114) / 1000
        val defaultContrastOutline = if (fgLum < 128) Color.WHITE else Color.BLACK
        // Sample actual underlying pixel luminance (zero-alloc 5x3 grid) ONLY when the block
        // is not a clean confirmed solid balloon (e.g. loose text over black hair/shadow, AOT patch,
        // or missing background color) so solid balloons stay fast and dark art always gets a crisp outline.
        val needsBackdropProbe = !block.balloonDetected ||
            block.backgroundColor == null ||
            !block.aotPatchBase64.isNullOrBlank() ||
            block.eraseOnly
        var forceContrastOutline = false
        if (needsBackdropProbe && backdropBitmap != null && !backdropBitmap.isRecycled && backdropBitmap.width > 8 && backdropBitmap.height > 8) {
            val sx0 = (boxRect.left + boxRect.width() * plan.boxLeftFraction).roundToInt().coerceIn(0, backdropBitmap.width - 1)
            val sy0 = (boxRect.top + boxRect.height() * plan.boxTopFraction).roundToInt().coerceIn(0, backdropBitmap.height - 1)
            val sx1 = (boxRect.left + boxRect.width() * plan.boxRightFraction).roundToInt().coerceIn(sx0 + 1, backdropBitmap.width)
            val sy1 = (boxRect.top + boxRect.height() * plan.boxBottomFraction).roundToInt().coerceIn(sy0 + 1, backdropBitmap.height)
            var darkCount = 0
            var brightCount = 0
            for (gy in 0 until 3) {
                val py = (sy0 + ((sy1 - sy0 - 1) * gy) / 2).coerceIn(0, backdropBitmap.height - 1)
                for (gx in 0 until 5) {
                    val px = (sx0 + ((sx1 - sx0 - 1) * gx) / 4).coerceIn(0, backdropBitmap.width - 1)
                    val c = backdropBitmap.getPixel(px, py)
                    val l = (((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                    if (l < 115) darkCount++
                    if (l > 165) brightCount++
                }
            }
            forceContrastOutline = if (fgLum < 128) {
                !block.balloonDetected || darkCount >= 3
            } else {
                !block.balloonDetected || brightCount >= 3
            }
        }
        val needsDarkBrushCaptionOutline = fgLum >= 170 &&
            (!block.balloonDetected ||
                block.regionType == TranslationBlock.REGION_TYPE_CAPTION ||
                !block.aotPatchBase64.isNullOrBlank())
        val outlineInt = block.outlineColor?.takeIf { usefulOutline(block, it) }
            ?: if (noBubbleBg || needsDarkBrushCaptionOutline || forceContrastOutline) defaultContrastOutline else null
        val isOutlined = outlineInt != null || uncontainedOverArt || forceContrastOutline || (!block.aotPatchBase64.isNullOrBlank() && !block.balloonDetected)

        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = plan.typeface
            textSize = plan.fontSizePx
            color = fgInt
            if (plan.isRtl) textLocale = TranslationScriptHelper.localeForText(plan.lines.firstOrNull().orEmpty())
        }

        val grad = gradientInk(block)
        val grainStd = if (options.blendLettering && !block.aotPatchBase64.isNullOrBlank()) {
            measurePatchGrain(block.aotPatchBase64!!)
        } else {
            null
        }
        val blockH = (plan.lines.size * plan.lineHeightPx).coerceAtLeast(1f)
        val customShader: Shader? = when {
            grainStd != null && grainStd > 0f -> grainShaderForCanvas(
                grad?.first ?: fgInt,
                grad?.second ?: fgInt,
                blockH,
                grainStd,
            )
            grad != null -> LinearGradient(
                0f,
                boxRect.top + plan.yOffsetPx,
                0f,
                boxRect.top + plan.yOffsetPx + blockH,
                grad.first,
                grad.second,
                Shader.TileMode.CLAMP,
            )
            else -> null
        }
        if (customShader != null) {
            fillPaint.shader = customShader
        }

        val strokePaint = if (isOutlined) {
            val luma = (0.299f * Color.red(fgInt) + 0.587f * Color.green(fgInt) + 0.114f * Color.blue(fgInt)) / 255f
            val fallbackStroke = if (luma < 0.5f) Color.WHITE else Color.BLACK
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = plan.typeface
                textSize = plan.fontSizePx
                color = outlineInt ?: fallbackStroke
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = (block.outlineWidthPx ?: (plan.fontSizePx * if (!block.balloonDetected) 0.20f else 0.16f)).coerceIn(2.5f, 9f)
                if (plan.isRtl) textLocale = TranslationScriptHelper.localeForText(plan.lines.firstOrNull().orEmpty())
            }
        } else {
            null
        }

        val targetRect = RectF(
            boxRect.left + boxRect.width() * plan.boxLeftFraction,
            boxRect.top + boxRect.height() * plan.boxTopFraction,
            boxRect.left + boxRect.width() * plan.boxRightFraction,
            boxRect.top + boxRect.height() * plan.boxBottomFraction,
        )
        val boxW = targetRect.width().coerceAtLeast(4f)
        val boxH = targetRect.height().coerceAtLeast(4f)
        val vertPad = if (plan.useContourSlices) (boxH * 0.06f).coerceIn(2f, 14f) else (boxH * 0.04f).coerceIn(1f, 10f)
        val usableH = (boxH - 2f * vertPad).coerceAtLeast(4f)
        val fmDraw = fillPaint.fontMetrics
        val singleLineInkH = (fmDraw.descent - fmDraw.ascent).coerceAtLeast(plan.fontSizePx * 0.85f)
        val rawInkH = (((plan.lines.size - 1).coerceAtLeast(0) * plan.lineHeightPx) + singleLineInkH).coerceAtLeast(1f)
        val heightScale = if (block.balloonDetected && rawInkH > usableH) {
            (usableH / rawInkH).coerceIn(0.45f, 1f)
        } else {
            1f
        }
        if (heightScale < 0.999f) {
            fillPaint.textSize = plan.fontSizePx * heightScale
            strokePaint?.textSize = (strokePaint?.textSize ?: plan.fontSizePx) * heightScale
        }
        val effLineH = plan.lineHeightPx * heightScale
        val capBounds = Rect()
        fillPaint.getTextBounds("HÁÇ", 0, 3, capBounds)
        val fmEff = fillPaint.fontMetrics
        val topWhitespace = if (capBounds.height() > 0) {
            (-fmEff.ascent + capBounds.top).coerceAtLeast(0f)
        } else {
            (-fmEff.ascent * 0.18f).coerceAtLeast(0f)
        }
        val visibleSingleInkH = capBounds.height().toFloat().coerceAtLeast(fillPaint.textSize * 0.65f)
        val visibleBlockH = (((plan.lines.size - 1).coerceAtLeast(0) * effLineH) + visibleSingleInkH).coerceAtLeast(1f)
        val visualCenterYFraction = if (plan.useContourSlices) {
            BalloonTextShaper.computeVisualCenterYFraction(plan.leftFracs, plan.rightFracs)
        } else {
            0.5f
        }
        val maxInkTopOffset = (boxH - vertPad - visibleBlockH).coerceAtLeast(0f)
        val minInkTopOffset = vertPad.coerceAtMost(maxInkTopOffset)
        val desiredInkTop = if (plan.useContourSlices) {
            (visualCenterYFraction * boxH - visibleBlockH * 0.5f).coerceIn(minInkTopOffset, maxInkTopOffset)
        } else {
            ((boxH - visibleBlockH) * 0.5f).coerceIn(minInkTopOffset, maxInkTopOffset)
        }
        val startY = targetRect.top + desiredInkTop - topWhitespace

        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY

        val dir = if (plan.isRtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
        canvas.save()
        val isSystemOrCaption = block.regionType == TranslationBlock.REGION_TYPE_SYSTEM ||
            block.regionType == TranslationBlock.REGION_TYPE_CAPTION
        if (plan.rotationDeg != 0f) {
            canvas.rotate(plan.rotationDeg, targetRect.centerX(), targetRect.centerY())
        }
        if ((block.balloonDetected || isSystemOrCaption) && !block.layoutCustomized) {
            canvas.clipRect(
                targetRect.left + 1f,
                targetRect.top + 1f,
                (targetRect.right - 1f).coerceAtLeast(targetRect.left + 2f),
                (targetRect.bottom - 1f).coerceAtLeast(targetRect.top + 2f),
            )
        }

        val sliceSpans = plan.lines.indices.map { idx ->
            val yTop = startY + idx * effLineH
            val yTopFrac = ((yTop - targetRect.top) / boxH).coerceIn(0f, 1f)
            val yBotFrac = ((yTop + effLineH - targetRect.top) / boxH).coerceIn(0f, 1f)
            BalloonTextShaper.bandSpan(plan.leftFracs, plan.rightFracs, yTopFrac, yBotFrac)
        }
        val measuredLines = plan.lines.map { line ->
            maxOf(
                fillPaint.measureText(line),
                strokePaint?.measureText(line) ?: 0f,
            ) + (strokePaint?.strokeWidth ?: 0f) + 4f
        }
        var safeCenterMin = targetRect.left
        var safeCenterMax = targetRect.right
        plan.lines.indices.forEach { idx ->
            val slice = sliceSpans[idx]
            val sLeft = targetRect.left + boxW * slice.leftFraction
            val sRight = targetRect.left + boxW * slice.rightFraction
            val lw = measuredLines[idx]
            if (sRight - sLeft >= lw) {
                safeCenterMin = max(safeCenterMin, sLeft + lw * 0.5f)
                safeCenterMax = min(safeCenterMax, sRight - lw * 0.5f)
            }
        }
        // Compute visual center X over the actual vertical band occupied by the rendered text
        // (avoids tail / connected-balloon neck skew in side-by-side double balloons).
        val visualCenterXFraction = if (plan.useContourSlices && sliceSpans.isNotEmpty()) {
            var weighted = 0f
            var totalW = 0f
            sliceSpans.forEach { s ->
                val spanW = (s.rightFraction - s.leftFraction).coerceAtLeast(0f)
                weighted += ((s.leftFraction + s.rightFraction) * 0.5f) * spanW
                totalW += spanW
            }
            if (totalW > 0f) {
                (weighted / totalW).coerceIn(0.15f, 0.85f)
            } else {
                BalloonTextShaper.computeVisualCenterXFraction(plan.leftFracs, plan.rightFracs)
            }
        } else {
            0.5f
        }
        val avgSliceCenterX = if (sliceSpans.isNotEmpty()) {
            targetRect.left + boxW * (sliceSpans.map { (it.leftFraction + it.rightFraction) * 0.5f }.average().toFloat())
        } else {
            targetRect.centerX()
        }
        val desiredCenterX = targetRect.left + boxW * visualCenterXFraction
        val commonCenterX = if (safeCenterMin <= safeCenterMax) {
            desiredCenterX.coerceIn(safeCenterMin, safeCenterMax)
        } else if (plan.useContourSlices) {
            avgSliceCenterX
        } else {
            desiredCenterX
        }

        val baseFillTextSize = fillPaint.textSize
        val baseStrokeTextSize = strokePaint?.textSize ?: baseFillTextSize
        plan.lines.forEachIndexed { idx, line ->
            val yTop = startY + idx * effLineH
            val slice = sliceSpans[idx]
            val sliceLeft = targetRect.left + boxW * slice.leftFraction
            val sliceRight = targetRect.left + boxW * slice.rightFraction
            val sliceW = (sliceRight - sliceLeft).roundToInt().coerceAtLeast(4)
            val measuredLinePx = measuredLines[idx]
            val fitScale = if (plan.useContourSlices && measuredLinePx > sliceW && sliceW > 8) {
                ((sliceW - 2f) / measuredLinePx).coerceIn(0.45f, 1f)
            } else {
                1f
            }
            fillPaint.textSize = baseFillTextSize * fitScale
            strokePaint?.textSize = baseStrokeTextSize * fitScale
            val maxAllowedW = if (plan.useContourSlices) sliceW else boxW.roundToInt().coerceAtLeast(4)
            val drawW = ceil(measuredLinePx * fitScale * 1.04f + 4f).toInt().coerceIn(4, maxAllowedW)
            val minLeftBound = if (plan.useContourSlices || drawW <= sliceW) sliceLeft else targetRect.left
            val maxLeftBound = if (plan.useContourSlices || drawW <= sliceW) {
                (sliceRight - drawW).coerceAtLeast(sliceLeft)
            } else {
                (targetRect.right - drawW).coerceAtLeast(targetRect.left)
            }
            val drawLeft = (commonCenterX - drawW * 0.5f).coerceIn(minLeftBound, maxLeftBound)

            if (strokePaint != null) {
                val strokeLayout = StaticLayout.Builder
                    .obtain(line, 0, line.length, strokePaint, drawW)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(dir)
                    .setMaxLines(1)
                    .setIncludePad(false)
                    .build()
                canvas.save()
                canvas.translate(drawLeft, yTop)
                strokeLayout.draw(canvas)
                canvas.restore()
            }

            val fillLayout = StaticLayout.Builder
                .obtain(line, 0, line.length, fillPaint, drawW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setTextDirection(dir)
                .setMaxLines(1)
                .setIncludePad(false)
                .build()
            canvas.save()
            canvas.translate(drawLeft, yTop)
            fillLayout.draw(canvas)
            canvas.restore()

            if (fillLayout.lineCount > 0) {
                val lineLeft = drawLeft + fillLayout.getLineLeft(0)
                val lineRight = drawLeft + fillLayout.getLineRight(0)
                minLeft = min(minLeft, lineLeft)
                maxRight = max(maxRight, lineRight)
                minTop = min(minTop, yTop)
                maxBottom = max(maxBottom, yTop + fillLayout.height)
            }
        }
        canvas.restore()

        return if (minLeft.isFinite()) {
            RectF(minLeft, minTop, maxRight, maxBottom)
        } else {
            boxRect
        }
    }

    internal fun shouldUseSolidDarkBubbleErasure(
        balloonDetected: Boolean,
        layoutCustomized: Boolean,
        backgroundColor: Int?,
    ): Boolean = balloonDetected &&
        !layoutCustomized &&
        backgroundColor != null &&
        luminance(backgroundColor) <= 112

    internal fun shouldUseSolidWhiteBubbleErasure(
        balloonDetected: Boolean,
        layoutCustomized: Boolean,
        backgroundColor: Int?,
    ): Boolean = balloonDetected &&
        !layoutCustomized &&
        backgroundColor != null &&
        luminance(backgroundColor) >= 235

    private fun drawBlockCleanup(
        bitmap: Bitmap?,
        canvas: Canvas,
        block: TranslationBlock,
        region: TranslationRegion,
        leftFracs: List<Float>,
        rightFracs: List<Float>,
        pageW: Float,
        pageH: Float,
        scaleX: Float,
        scaleY: Float,
        experimentalMaskValid: Boolean,
        retainBitmaps: MutableList<Bitmap>? = null,
    ) {
        when (val cleanup = block.resolveCleanup(pageW, pageH, experimentalMaskValid)) {
            is AotPatchCleanup -> {
                val decoded = runCatching {
                    val bytes = Base64.decode(cleanup.patchBase64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
                val bg = block.backgroundColor
                // Never run closed-balloon dark BFS on loose text over scenery (blocks at line 1 and leaves English exposed).
                val solidDarkBubble = bitmap != null && shouldUseSolidDarkBubbleErasure(block.balloonDetected, block.layoutCustomized, bg)
                val solidWhiteBubble = bitmap != null && shouldUseSolidWhiteBubbleErasure(block.balloonDetected, block.layoutCustomized, bg)
                var handledSolidBubble = false
                if (solidWhiteBubble && bg != null) {
                    val safeX = max(5f, block.symHeight * 0.24f)
                    val safeY = max(5f, block.symHeight * 0.26f)
                    val rects = (block.sourceRegions + block.sourceRegion() + cleanup.region).distinct().map { s ->
                        RectF(
                            (s.x - safeX).coerceAtLeast(0f) * scaleX,
                            (s.y - safeY).coerceAtLeast(0f) * scaleY,
                            min(pageW, s.x + s.width + safeX) * scaleX,
                            min(pageH, s.y + s.height + safeY) * scaleY,
                        )
                    }
                    handledSolidBubble = erasePatchesInsideBalloonInterior(
                        bitmap = bitmap!!,
                        canvas = canvas,
                        bg = bg,
                        region = region,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        patchRects = rects,
                        retainBitmaps = retainBitmaps,
                    )
                } else if (solidDarkBubble && decoded != null && decoded.width >= 3 && decoded.height >= 3) {
                    val cleanFill = sampleCleanDarkFillColor(bitmap!!, region, block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }, scaleX, scaleY) ?: bg!!
                    val bgR = Color.red(cleanFill)
                    val bgG = Color.green(cleanFill)
                    val bgB = Color.blue(cleanFill)
                    val bgLum = luminance(cleanFill)
                    var maxChanDiff = 0
                    var sumLumDiff = 0
                    val sampleFracs = floatArrayOf(0.2f, 0.5f, 0.8f)
                    for (fy in sampleFracs) {
                        val sy = (decoded.height * fy).toInt().coerceIn(0, decoded.height - 1)
                        for (fx in sampleFracs) {
                            val sx = (decoded.width * fx).toInt().coerceIn(0, decoded.width - 1)
                            val px = decoded.getPixel(sx, sy)
                            maxChanDiff = maxOf(
                                maxChanDiff,
                                abs(Color.red(px) - bgR),
                                abs(Color.green(px) - bgG),
                                abs(Color.blue(px) - bgB),
                            )
                            sumLumDiff += abs(luminance(px) - bgLum)
                        }
                    }
                    if (bgLum <= 85 && (maxChanDiff > 12 || sumLumDiff > 8 * 9)) {
                        val safeX = max(4f, block.symHeight * 0.20f)
                        val safeY = max(4f, block.symHeight * 0.22f)
                        val rects = (block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) } + cleanup.region).map { s ->
                            RectF(
                                (s.x - safeX).coerceAtLeast(0f) * scaleX,
                                (s.y - safeY).coerceAtLeast(0f) * scaleY,
                                min(pageW, s.x + s.width + safeX) * scaleX,
                                min(pageH, s.y + s.height + safeY) * scaleY,
                            )
                        }
                        handledSolidBubble = erasePatchesInsideBalloonInterior(
                            bitmap = bitmap!!,
                            canvas = canvas,
                            bg = cleanFill,
                            region = region,
                            scaleX = scaleX,
                            scaleY = scaleY,
                            patchRects = rects,
                            retainBitmaps = retainBitmaps,
                        )
                    }
                }
                if (handledSolidBubble) {
                    decoded?.recycle()
                } else if (decoded != null) {
                    val cr = cleanup.region
                    val srcBox = block.sourceRegion()
                    val isGiantNonBalloonArtPatch = !block.balloonDetected &&
                        !block.layoutCustomized &&
                        (cr.width * cr.height) > (pageW * pageH * 0.055f) &&
                        block.text.length <= 32 &&
                        run {
                            // Allow transparent stroke-level SFX patches (e.g. outlined "LAND" -> "TERRA");
                            // only drop giant opaque solid boxes covering > 60% of the patch area.
                            val stepX = max(1, decoded.width / 24)
                            val stepY = max(1, decoded.height / 24)
                            var totalSamples = 0
                            var opaqueSamples = 0
                            var sy = 0
                            while (sy < decoded.height) {
                                var sx = 0
                                while (sx < decoded.width) {
                                    totalSamples++
                                    if (Color.alpha(decoded.getPixel(sx, sy)) >= 200) opaqueSamples++
                                    sx += stepX
                                }
                                sy += stepY
                            }
                            totalSamples > 0 && opaqueSamples.toFloat() / totalSamples.toFloat() > 0.78f
                        }
                    if (isGiantNonBalloonArtPatch) {
                        decoded.recycle()
                        return
                    }
                    val missesSource = srcBox.x < cr.x + 2f ||
                        srcBox.y < cr.y + 2f ||
                        srcBox.x + srcBox.width > cr.x + cr.width - 2f ||
                        srcBox.y + srcBox.height > cr.y + cr.height - 2f
                    if (!block.balloonDetected && !block.layoutCustomized && bitmap != null && missesSource) {
                        drawLooseTextBackdropErasure(bitmap, canvas, block, scaleX, scaleY, retainBitmaps)
                    }
                    if (block.balloonDetected && !block.layoutCustomized && bitmap != null && block.backgroundColor != null) {
                        val safeX = max(5f, block.symHeight * 0.24f)
                        val safeY = max(5f, block.symHeight * 0.26f)
                        val allSources = (block.sourceRegions + srcBox).distinct()
                        val uncoveredSources = allSources.filter { s ->
                            s.x < cr.x + 2.5f ||
                                s.y < cr.y + 2.5f ||
                                s.x + s.width > cr.x + cr.width - 2.5f ||
                                s.y + s.height > cr.y + cr.height - 2.5f
                        }.map { s ->
                            RectF(
                                (s.x - safeX).coerceAtLeast(0f) * scaleX,
                                (s.y - safeY).coerceAtLeast(0f) * scaleY,
                                min(pageW, s.x + s.width + safeX) * scaleX,
                                min(pageH, s.y + s.height + safeY) * scaleY,
                            )
                        }
                        if (uncoveredSources.isNotEmpty()) {
                            erasePatchesInsideBalloonInterior(
                                bitmap = bitmap,
                                canvas = canvas,
                                bg = block.backgroundColor!!,
                                region = region,
                                scaleX = scaleX,
                                scaleY = scaleY,
                                patchRects = uncoveredSources,
                                retainBitmaps = retainBitmaps,
                            )
                        }
                    }
                    val dst = RectF(
                        cleanup.region.x * scaleX,
                        cleanup.region.y * scaleY,
                        (cleanup.region.x + cleanup.region.width) * scaleX,
                        (cleanup.region.y + cleanup.region.height) * scaleY,
                    )
                    canvas.drawBitmap(decoded, null, dst, null)
                    if (retainBitmaps != null) {
                        retainBitmaps += decoded
                    } else {
                        decoded.recycle()
                    }
                } else {
                    fillFallbackColor(canvas, cleanup.region, block.backgroundColor, scaleX, scaleY)
                }
            }
            is DbnetMaskCleanup -> {
                val bg = block.backgroundColor ?: if (block.balloonDetected) Color.WHITE else return
                if (Color.alpha(bg) == 0) return
                val paint = Paint().apply {
                    color = bg
                    style = Paint.Style.FILL
                    isAntiAlias = false
                }
                val pad = (cleanup.mask.pageWidth * 0.003f).coerceAtLeast(2f)
                cleanup.mask.forEachRun(cleanup.mask.pageWidth, cleanup.mask.pageHeight) { y, x, length ->
                    canvas.drawRect(
                        (x - pad).coerceAtLeast(0f) * scaleX,
                        (y - pad).coerceAtLeast(0f) * scaleY,
                        (x + length + pad).coerceAtMost(pageW) * scaleX,
                        (y + 1 + pad).coerceAtMost(pageH) * scaleY,
                        paint,
                    )
                }
            }
            is LegacyCleanup -> {
                val isOversizedSfx = block.regionType == TranslationBlock.REGION_TYPE_SFX &&
                    !block.layoutCustomized &&
                    (region.width * region.height) > (pageW * pageH * 0.035f)
                if ((!block.balloonDetected && block.regionType != TranslationBlock.REGION_TYPE_CAPTION) || isOversizedSfx) {
                    // Never draw opaque white rectangles over oversized SFX or translated lettering over un-erased loose glyphs.
                    drawLooseTextBackdropErasure(bitmap, canvas, block, scaleX, scaleY, retainBitmaps)
                    return
                }
                val bg = block.backgroundColor ?: if (block.balloonDetected) Color.WHITE else return
                if (Color.alpha(bg) == 0) return
                val effectiveBg = if (bitmap != null && !block.layoutCustomized && luminance(bg) <= 112) {
                    sampleCleanDarkFillColor(bitmap, region, block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }, scaleX, scaleY) ?: bg
                } else {
                    bg
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = effectiveBg
                    style = Paint.Style.FILL
                }
                val hasContours = block.balloonDetected &&
                    !block.layoutCustomized &&
                    leftFracs.size >= 3 &&
                    leftFracs.size == rightFracs.size &&
                    block.regionType != TranslationBlock.REGION_TYPE_CAPTION
                val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
                val boundaryMeasured = block.geometryVersion >= eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION &&
                    block.backgroundColor != null
                val minSafePadX = if (block.balloonDetected && !block.layoutCustomized) max(5f, block.symHeight * 0.22f) else 0f
                val minSafePadY = if (block.balloonDetected && !block.layoutCustomized) max(5f, block.symHeight * 0.24f) else 0f
                val patchRects = cleanup.patches.mapIndexed { idx, patch ->
                    val r = patch.region
                    val src = sources.getOrNull(idx)
                    val isCaption = block.regionType == TranslationBlock.REGION_TYPE_CAPTION
                    val basePad = when {
                        isCaption && boundaryMeasured -> 0.5f
                        boundaryMeasured -> 1.8f
                        block.balloonDetected -> max(block.symWidth * 0.35f, (pageW * 0.006f).coerceAtLeast(4f))
                        else -> (pageW * 0.003f).coerceAtLeast(2f)
                    }
                    val padL = if (boundaryMeasured && src != null && src.x - r.x < 1.5f) minSafePadX else max(basePad, minSafePadX)
                    val padR = if (boundaryMeasured && src != null && (r.x + r.width) - (src.x + src.width) < 1.5f) minSafePadX else max(basePad, minSafePadX)
                    val padT = if (boundaryMeasured && src != null && src.y - r.y < 1.5f) minSafePadY else max(basePad, minSafePadY)
                    val padB = if (boundaryMeasured && src != null && (r.y + r.height) - (src.y + src.height) < 1.5f) minSafePadY else max(basePad, minSafePadY)
                    RectF(
                        (r.x - padL).coerceAtLeast(0f) * scaleX,
                        (r.y - padT).coerceAtLeast(0f) * scaleY,
                        min(pageW, r.x + r.width + padR) * scaleX,
                        min(pageH, r.y + r.height + padB) * scaleY,
                    )
                }
                val interiorErased = block.balloonDetected &&
                    !block.layoutCustomized &&
                    patchRects.isNotEmpty() &&
                    bitmap != null &&
                    erasePatchesInsideBalloonInterior(
                        bitmap = bitmap,
                        canvas = canvas,
                        bg = effectiveBg,
                        region = region,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        patchRects = patchRects,
                        retainBitmaps = retainBitmaps,
                    )
                if (!interiorErased && !block.balloonDetected) {
                    cleanup.patches.forEachIndexed { idx, patch ->
                        val cr = if (block.regionType == TranslationBlock.REGION_TYPE_CAPTION) 0f else patch.cornerRadius
                        canvas.drawRoundRect(patchRects[idx], cr, cr, paint)
                    }
                }
                // For confirmed solid-white contoured balloons, always clear the safe inner contour
                // so partial OCR misses (e.g. thin italic serif fonts) never leave original fragments behind.
                if (hasContours &&
                    (
                        !interiorErased ||
                            shouldUseSolidWhiteBubbleErasure(block.balloonDetected, block.layoutCustomized, effectiveBg) ||
                            shouldUseSolidDarkBubbleErasure(block.balloonDetected, block.layoutCustomized, effectiveBg)
                        )
                ) {
                    val insetX = min(region.width * scaleX * 0.045f, 5f)
                    val insetY = min(region.height * scaleY * 0.045f, 5f)
                    val rx = region.x * scaleX + insetX
                    val ry = region.y * scaleY + insetY
                    val rw = (region.width * scaleX - insetX * 2f).coerceAtLeast(4f)
                    val rh = (region.height * scaleY - insetY * 2f).coerceAtLeast(4f)
                    val path = Path()
                    val n = leftFracs.size
                    val topSpan = BalloonTextShaper.interpolateSlice(leftFracs, rightFracs, 0f)
                    path.moveTo(rx + topSpan.centerFraction * rw, ry)
                    path.lineTo(rx + topSpan.leftFraction * rw, ry + rh * 0.02f)
                    for (i in 0 until n) {
                        val py = ry + ((i + 0.5f) / n) * rh
                        path.lineTo(rx + leftFracs[i].coerceIn(0f, 0.90f) * rw, py)
                    }
                    val botSpan = BalloonTextShaper.interpolateSlice(leftFracs, rightFracs, 1f)
                    path.lineTo(rx + botSpan.leftFraction * rw, ry + rh * 0.98f)
                    path.lineTo(rx + botSpan.centerFraction * rw, ry + rh)
                    path.lineTo(rx + botSpan.rightFraction * rw, ry + rh * 0.98f)
                    for (i in n - 1 downTo 0) {
                        val py = ry + ((i + 0.5f) / n) * rh
                        path.lineTo(rx + rightFracs[i].coerceIn(0.10f, 1f) * rw, py)
                    }
                    path.lineTo(rx + topSpan.rightFraction * rw, ry + rh * 0.02f)
                    path.close()
                    canvas.drawPath(path, paint)
                } else if (!hasContours && block.balloonDetected && !block.layoutCustomized) {
                    // Hybrid stroke-level cleanup gated by BalloonBorderProtector:
                    // erases 100% of original glyph ink (including lateral tips past the oval)
                    // without ever biting the balloon outline or painting blind rectangles over borders.
                    val isWhiteNoCtr = shouldUseSolidWhiteBubbleErasure(true, false, effectiveBg)
                    val isDarkNoCtr = luminance(effectiveBg) <= 112
                    if ((isWhiteNoCtr || isDarkNoCtr) && bitmap != null) {
                        eraseBalloonStrokesWithBorderGuard(
                            bitmap = bitmap,
                            canvas = canvas,
                            bg = effectiveBg,
                            isLightBubble = !isDarkNoCtr,
                            sourceRects = patchRects + RectF(
                                region.x * scaleX,
                                region.y * scaleY,
                                (region.x + region.width) * scaleX,
                                (region.y + region.height) * scaleY,
                            ),
                            retainBitmaps = retainBitmaps,
                        )
                    } else if (!interiorErased) {
                        cleanup.patches.forEachIndexed { idx, patch ->
                            val cr = if (block.regionType == TranslationBlock.REGION_TYPE_CAPTION) 0f else patch.cornerRadius
                            canvas.drawRoundRect(patchRects[idx], cr, cr, paint)
                        }
                    }
                }
            }
            NoCleanup -> {
                if (!block.balloonDetected && !block.eraseOnly && !block.captionOnly && block.translation.isNotBlank()) {
                    drawLooseTextBackdropErasure(bitmap, canvas, block, scaleX, scaleY, retainBitmaps)
                }
            }
        }
    }

    /**
     * Directional perimeter-matched erasure for loose text on dark/radial/textured backgrounds when
     * no AOT/DBNet neural patch exists, preventing translated lettering from drawing over raw English.
     */
    private fun drawLooseTextBackdropErasure(
        bitmap: Bitmap?,
        canvas: Canvas,
        block: TranslationBlock,
        scaleX: Float,
        scaleY: Float,
        retainBitmaps: MutableList<Bitmap>? = null,
    ) {
        if (bitmap == null) return
        if (block.eraseOnly || block.captionOnly || block.translation.isBlank()) return
        val baseSource = block.sourceRegion()
        // Always include the full enclosing block.sourceRegion() so loose multi-line captions
        // whose partial sourceRegions miss the top/side line never leave raw English exposed.
        val sources = (block.sourceRegions + baseSource).distinct()
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return
        val margin = 4
        val srcPad = max(5, (block.symHeight * scaleY * 0.30f).roundToInt()).coerceAtMost(18)
        for (src in sources) {
            val l = (src.x * scaleX - srcPad).roundToInt().coerceIn(margin, w - margin - 1)
            val t = (src.y * scaleY - srcPad).roundToInt().coerceIn(margin, h - margin - 1)
            val r = ((src.x + src.width) * scaleX + srcPad).roundToInt().coerceIn(l + 1, w - margin)
            val b = ((src.y + src.height) * scaleY + srcPad).roundToInt().coerceIn(t + 1, h - margin)
            val pw = r - l
            val ph = b - t
            if (pw < 4 || ph < 4) continue
            val outerL = (l - margin).coerceAtLeast(0)
            val outerT = (t - margin).coerceAtLeast(0)
            val outerR = (r + margin).coerceAtMost(w)
            val outerB = (b + margin).coerceAtMost(h)
            val ow = outerR - outerL
            val oh = outerB - outerT
            val buf = IntArray(ow * oh)
            bitmap.getPixels(buf, 0, ow, outerL, outerT, ow, oh)

            val ringLumas = ArrayList<Int>(ow * 2 + oh * 2)
            val leftEdgeLumas = ArrayList<Int>(oh)
            val rightEdgeLumas = ArrayList<Int>(oh)
            val topEdgeLumas = ArrayList<Int>(ow)
            val botEdgeLumas = ArrayList<Int>(ow)
            for (x in 0 until ow) {
                val tl = luminance(buf[x])
                val bl = luminance(buf[(oh - 1) * ow + x])
                ringLumas += tl
                ringLumas += bl
                topEdgeLumas += tl
                botEdgeLumas += bl
            }
            for (y in 0 until oh) {
                val ll = luminance(buf[y * ow])
                val rl = luminance(buf[y * ow + (ow - 1)])
                ringLumas += ll
                ringLumas += rl
                leftEdgeLumas += ll
                rightEdgeLumas += rl
            }
            ringLumas.sort()
            val ringMedianLum = if (ringLumas.isNotEmpty()) ringLumas[ringLumas.size / 2] else 20
            // Guard Caso A: if opposite edges diverge sharply or ring spread is high on floating non-balloon
            // art (e.g. face/hair/sand portrait boundary), NEVER smear a directional rectangle over artwork!
            if (!block.balloonDetected) {
                val p10 = ringLumas.getOrElse((ringLumas.size * 10) / 100) { ringMedianLum }
                val p90 = ringLumas.getOrElse((ringLumas.size * 90) / 100) { ringMedianLum }
                val horizDiv = kotlin.math.abs(leftEdgeLumas.average() - rightEdgeLumas.average())
                val vertDiv = kotlin.math.abs(topEdgeLumas.average() - botEdgeLumas.average())
                if ((p90 - p10) >= 85 || horizDiv >= 55.0 || vertDiv >= 55.0) {
                    val darkBackdrop = ringMedianLum < 120
                    if (block.foregroundColor == null) {
                        block.foregroundColor = if (darkBackdrop) Color.WHITE else Color.BLACK
                    }
                    if (block.outlineColor == null) {
                        block.outlineColor = if (darkBackdrop) Color.BLACK else Color.WHITE
                    }
                    continue
                }
            }
            val darkBackdrop = ringMedianLum < 120
            val fgIsLight = block.foregroundColor?.let { luminance(it) > 150 } ?: darkBackdrop

            val bgRGrid = IntArray(ow * oh)
            val bgGGrid = IntArray(ow * oh)
            val bgBGrid = IntArray(ow * oh)
            val glyphMask = BooleanArray(ow * oh)
            val topRowPxOffset = (margin - 1) * ow
            val botRowPxOffset = (oh - margin) * ow
            for (y in margin until oh - margin) {
                val rowLeftPx = buf[y * ow + (margin - 1)]
                val rowRightPx = buf[y * ow + (ow - margin)]
                val dy = y - margin
                val invT = 1f / (dy + 1)
                val invB = 1f / (ph - dy).coerceAtLeast(1)
                for (x in margin until ow - margin) {
                    val idx = y * ow + x
                    val px = buf[idx]
                    val topEdge = buf[topRowPxOffset + x]
                    val botEdge = buf[botRowPxOffset + x]
                    val dx = x - margin
                    val invL = 1f / (dx + 1)
                    val invR = 1f / (pw - dx).coerceAtLeast(1)
                    val wSum = invT + invB + invL + invR
                    val rr = ((Color.red(topEdge) * invT + Color.red(botEdge) * invB + Color.red(rowLeftPx) * invL + Color.red(rowRightPx) * invR) / wSum).roundToInt().coerceIn(0, 255)
                    val gg = ((Color.green(topEdge) * invT + Color.green(botEdge) * invB + Color.green(rowLeftPx) * invL + Color.green(rowRightPx) * invR) / wSum).roundToInt().coerceIn(0, 255)
                    val bb = ((Color.blue(topEdge) * invT + Color.blue(botEdge) * invB + Color.blue(rowLeftPx) * invL + Color.blue(rowRightPx) * invR) / wSum).roundToInt().coerceIn(0, 255)
                    bgRGrid[idx] = rr
                    bgGGrid[idx] = gg
                    bgBGrid[idx] = bb

                    val lum = luminance(px)
                    val localBgLum = (rr * 299 + gg * 587 + bb * 114) / 1000
                    val refLum = if (fgIsLight) minOf(ringMedianLum, localBgLum) else maxOf(ringMedianLum, localBgLum)
                    val lumHit = if (fgIsLight) {
                        lum >= maxOf(115, refLum + 32)
                    } else {
                        lum <= minOf(135, refLum - 32)
                    }
                    val dr = Color.red(px) - rr
                    val dg = Color.green(px) - gg
                    val db = Color.blue(px) - bb
                    val chromaHit = (dr * dr + dg * dg + db * db) >= 2200
                    if (lumHit || chromaHit) {
                        glyphMask[idx] = true
                    }
                }
            }

            val haloRadius = if (darkBackdrop) 3 else 2
            val out = if (retainBitmaps != null) IntArray(ow * oh) else buf.copyOf()
            for (y in margin until oh - margin) {
                for (x in margin until ow - margin) {
                    val idx = y * ow + x
                    var erase = glyphMask[idx]
                    if (!erase) {
                        val nyMin = maxOf(margin, y - haloRadius)
                        val nyMax = minOf(oh - margin - 1, y + haloRadius)
                        val nxMin = maxOf(margin, x - haloRadius)
                        val nxMax = minOf(ow - margin - 1, x + haloRadius)
                        loop@ for (ny in nyMin..nyMax) {
                            val rowOff = ny * ow
                            for (nx in nxMin..nxMax) {
                                if (glyphMask[rowOff + nx]) {
                                    erase = true
                                    break@loop
                                }
                            }
                        }
                    }
                    if (erase) {
                        out[idx] = Color.rgb(bgRGrid[idx], bgGGrid[idx], bgBGrid[idx])
                    }
                }
            }
            if (retainBitmaps != null) {
                val cutout = Bitmap.createBitmap(out, ow, oh, Bitmap.Config.ARGB_8888)
                retainBitmaps += cutout
                val copyPaint = Paint().apply {
                    isFilterBitmap = false
                    isAntiAlias = false
                }
                canvas.drawBitmap(
                    cutout,
                    null,
                    RectF(outerL.toFloat(), outerT.toFloat(), outerR.toFloat(), outerB.toFloat()),
                    copyPaint,
                )
            } else {
                bitmap.setPixels(out, 0, ow, outerL, outerT, ow, oh)
            }
            if (block.foregroundColor == null) {
                block.foregroundColor = if (darkBackdrop) Color.WHITE else Color.BLACK
            }
            if (block.outlineColor == null) {
                block.outlineColor = if (darkBackdrop) Color.BLACK else Color.WHITE
            }
        }
        if (retainBitmaps == null) {
            canvas.setBitmap(bitmap)
        }
    }

    private fun eraseBalloonStrokesWithBorderGuard(
        bitmap: Bitmap,
        canvas: Canvas,
        bg: Int,
        isLightBubble: Boolean,
        sourceRects: List<RectF>,
        retainBitmaps: MutableList<Bitmap>? = null,
    ) {
        if (sourceRects.isEmpty() || bitmap.width < 8 || bitmap.height < 8) return
        var minL = bitmap.width.toFloat()
        var minT = bitmap.height.toFloat()
        var maxR = 0f
        var maxB = 0f
        for (r in sourceRects) {
            if (r.left < minL) minL = r.left
            if (r.top < minT) minT = r.top
            if (r.right > maxR) maxR = r.right
            if (r.bottom > maxB) maxB = r.bottom
        }
        val bx0 = floor(minL - 8f).toInt().coerceIn(0, bitmap.width - 1)
        val by0 = floor(minT - 8f).toInt().coerceIn(0, bitmap.height - 1)
        val bx1 = ceil(maxR + 8f).toInt().coerceIn(bx0 + 1, bitmap.width)
        val by1 = ceil(maxB + 8f).toInt().coerceIn(by0 + 1, bitmap.height)
        val bw = bx1 - bx0
        val bh = by1 - by0
        if (bw < 6 || bh < 6) return

        val rawPixels = IntArray(bw * bh)
        bitmap.getPixels(rawPixels, 0, bw, bx0, by0, bw, bh)
        val bgLum = luminance(bg)
        val mask = ByteArray(bw * bh)
        val darkCutoff = (bgLum - 26).coerceIn(45, 224)
        val lightCutoff = (bgLum + 26).coerceIn(40, 225)
        for (rect in sourceRects) {
            val l = (floor(rect.left).toInt() - bx0).coerceIn(0, bw - 1)
            val t = (floor(rect.top).toInt() - by0).coerceIn(0, bh - 1)
            val r = (ceil(rect.right).toInt() - 1 - bx0).coerceIn(l, bw - 1)
            val b = (ceil(rect.bottom).toInt() - 1 - by0).coerceIn(t, bh - 1)
            for (y in t..b) {
                val off = y * bw
                for (x in l..r) {
                    val lum = luminance(rawPixels[off + x])
                    if ((isLightBubble && lum <= darkCutoff) || (!isLightBubble && lum >= lightCutoff)) {
                        mask[off + x] = 255.toByte()
                    }
                }
            }
        }
        // Dilate 2px to cover anti-aliasing glyph halos before border subtraction.
        val dilated = mask.copyOf()
        for (y in 1 until bh - 1) {
            val off = y * bw
            for (x in 1 until bw - 1) {
                if (mask[off + x] != 0.toByte()) {
                    for (dy in -2..2) {
                        val ny = y + dy
                        if (ny !in 0 until bh) continue
                        val nOff = ny * bw
                        for (dx in -2..2) {
                            val nx = x + dx
                            if (nx in 0 until bw) dilated[nOff + nx] = 255.toByte()
                        }
                    }
                }
            }
        }
        eu.kanade.translation.detection.BalloonBorderProtector.subtractStructuralBalloonBorder(
            rawPixels = rawPixels,
            maskBytes = dilated,
            width = bw,
            height = bh,
            isLightBubble = isLightBubble,
            ringLuma = bgLum,
        )
        val out = if (retainBitmaps != null) IntArray(bw * bh) else rawPixels.copyOf()
        val fillColor = (0xFF shl 24) or (bg and 0x00FFFFFF)
        var changed = false
        for (i in dilated.indices) {
            if (dilated[i] != 0.toByte()) {
                out[i] = fillColor
                changed = true
            }
        }
        if (!changed) return
        if (retainBitmaps != null) {
            val cutout = Bitmap.createBitmap(out, bw, bh, Bitmap.Config.ARGB_8888)
            retainBitmaps += cutout
            val copyPaint = Paint().apply {
                isFilterBitmap = false
                isAntiAlias = false
            }
            canvas.drawBitmap(cutout, null, RectF(bx0.toFloat(), by0.toFloat(), bx1.toFloat(), by1.toFloat()), copyPaint)
        } else {
            bitmap.setPixels(out, 0, bw, bx0, by0, bw, bh)
            canvas.setBitmap(bitmap)
        }
    }

    private fun luminance(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    /**
     * Samples the true median RGB of clean dark non-glyph background pixels around the block's
     * source regions so solid/near-black speech bubbles are erased seamlessly without navy tinting
     * or smudged AOT halos. Returns null when the interior is not uniformly dark (std > 18).
     */
    private fun sampleCleanDarkFillColor(
        bitmap: Bitmap,
        region: TranslationRegion,
        sources: List<TranslationRegion>,
        scaleX: Float,
        scaleY: Float,
    ): Int? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return null
        val rs = ArrayList<Int>(64)
        val gs = ArrayList<Int>(64)
        val bs = ArrayList<Int>(64)
        val lums = ArrayList<Int>(64)
        fun collect(px: Int) {
            if ((px ushr 24 and 0xFF) < 180) return
            val lum = luminance(px)
            if (lum > 110) return // skip light text strokes
            rs += Color.red(px)
            gs += Color.green(px)
            bs += Color.blue(px)
            lums += lum
        }
        val pad = 4
        for (src in sources) {
            val l = (src.x * scaleX - pad).roundToInt().coerceIn(0, w - 1)
            val t = (src.y * scaleY - pad).roundToInt().coerceIn(0, h - 1)
            val r = ((src.x + src.width) * scaleX + pad).roundToInt().coerceIn(l, w - 1)
            val b = ((src.y + src.height) * scaleY + pad).roundToInt().coerceIn(t, h - 1)
            val stepX = max(1, (r - l) / 8)
            val stepY = max(1, (b - t) / 6)
            for (x in l..r step stepX) {
                collect(bitmap.getPixel(x, t))
                collect(bitmap.getPixel(x, b))
            }
            for (y in t..b step stepY) {
                collect(bitmap.getPixel(l, y))
                collect(bitmap.getPixel(r, y))
            }
        }
        if (lums.size < 10) return null
        val mean = lums.average()
        val variance = lums.sumOf { (it - mean) * (it - mean) } / lums.size
        val std = kotlin.math.sqrt(variance)
        if (std > 18.0) return null
        rs.sort()
        gs.sort()
        bs.sort()
        lums.sort()
        val medLum = lums[lums.size / 2]
        if (medLum > 85) return null
        return Color.rgb(rs[rs.size / 2], gs[gs.size / 2], bs[bs.size / 2])
    }

    /**
     * Flood-fills only pixels matching the balloon's background fill [bg] starting inside [region],
     * then constrains rectangular cleanup [patchRects] on each scanline strictly within the
     * flooded interior `[rowLeft..rowRight]`. Prevents wide rectangular corners from biting into
     * curved oval/shout outlines while still erasing edge characters all the way to the inner moat.
     */
    private fun erasePatchesInsideBalloonInterior(
        bitmap: Bitmap,
        canvas: Canvas,
        bg: Int,
        region: TranslationRegion,
        scaleX: Float,
        scaleY: Float,
        patchRects: List<RectF>,
        retainBitmaps: MutableList<Bitmap>? = null,
    ): Boolean {
        val regLeftPx = region.x * scaleX
        val regTopPx = region.y * scaleY
        val regRightPx = (region.x + region.width) * scaleX
        val regBotPx = (region.y + region.height) * scaleY

        var minX = regLeftPx
        var minY = regTopPx
        var maxX = regRightPx
        var maxY = regBotPx
        for (r in patchRects) {
            if (r.left < minX) minX = r.left
            if (r.top < minY) minY = r.top
            if (r.right > maxX) maxX = r.right
            if (r.bottom > maxY) maxY = r.bottom
        }
        val bx0 = floor(minX - 6f).toInt().coerceIn(0, bitmap.width - 1)
        val by0 = floor(minY - 6f).toInt().coerceIn(0, bitmap.height - 1)
        val bx1 = ceil(maxX + 6f).toInt().coerceIn(bx0 + 1, bitmap.width)
        val by1 = ceil(maxY + 6f).toInt().coerceIn(by0 + 1, bitmap.height)
        val bw = bx1 - bx0
        val bh = by1 - by0
        if (bw < 6 || bh < 6) return false

        val pixels = IntArray(bw * bh)
        bitmap.getPixels(pixels, 0, bw, bx0, by0, bw, bh)

        val bgR = bg ushr 16 and 0xff
        val bgG = bg ushr 8 and 0xff
        val bgB = bg and 0xff
        val bgLum = (bgR * 0.299f + bgG * 0.587f + bgB * 0.114f).roundToInt()
        val nearWhite = bgLum >= 245
        val maxDistSq = if (nearWhite) 2000 else 4400
        val maxLumDelta = if (nearWhite) 24 else 42

        fun matchesBg(px: Int): Boolean {
            if ((px ushr 24 and 0xff) < 180) return false
            val pr = px ushr 16 and 0xff
            val pg = px ushr 8 and 0xff
            val pb = px and 0xff
            val dr = pr - bgR
            val dg = pg - bgG
            val db = pb - bgB
            val distSq = dr * dr + dg * dg + db * db
            if (distSq > maxDistSq) return false
            val lum = (pr * 0.299f + pg * 0.587f + pb * 0.114f).roundToInt()
            if (bgLum >= 165 && lum < 135) return false
            return abs(lum - bgLum) <= maxLumDelta
        }

        val visited = BooleanArray(bw * bh)
        val queue = IntArray(bw * bh)
        var qHead = 0
        var qTail = 0
        fun enqueue(rx: Int, ry: Int) {
            if (rx !in 0 until bw || ry !in 0 until bh) return
            val idx = ry * bw + rx
            if (visited[idx] || !matchesBg(pixels[idx])) return
            visited[idx] = true
            queue[qTail++] = idx
        }

        // Seed BFS strictly from the inner core of the detected balloon [region] (and never from
        // bounding-box corners such as (rl, rt)/(rr, rb), which sit outside curved ovals in white
        // exterior margins and would flood across the oval border).
        val regW = (regRightPx - regLeftPx).coerceAtLeast(4f)
        val regH = (regBotPx - regTopPx).coerceAtLeast(4f)
        val coreL = ((regLeftPx + regW * 0.28f).roundToInt() - bx0).coerceIn(0, bw - 1)
        val coreR = ((regRightPx - regW * 0.28f).roundToInt() - bx0).coerceIn(coreL, bw - 1)
        val coreT = ((regTopPx + regH * 0.22f).roundToInt() - by0).coerceIn(0, bh - 1)
        val coreB = ((regBotPx - regH * 0.22f).roundToInt() - by0).coerceIn(coreT, bh - 1)
        for (ry in coreT..coreB step max(1, (coreB - coreT) / 6)) {
            for (rx in coreL..coreR step max(1, (coreR - coreL) / 6)) {
                enqueue(rx, ry)
            }
        }
        enqueue((coreL + coreR) / 2, (coreT + coreB) / 2)
        if (qTail == 0) {
            for (rect in patchRects) {
                val rw = rect.width().coerceAtLeast(2f)
                val rh = rect.height().coerceAtLeast(2f)
                val rl = ((rect.left + rw * 0.30f).roundToInt() - bx0).coerceIn(0, bw - 1)
                val rr = ((rect.right - rw * 0.30f).roundToInt() - bx0).coerceIn(rl, bw - 1)
                val rt = ((rect.top + rh * 0.30f).roundToInt() - by0).coerceIn(0, bh - 1)
                val rb = ((rect.bottom - rh * 0.30f).roundToInt() - by0).coerceIn(rt, bh - 1)
                for (ry in rt..rb step max(1, (rb - rt) / 4)) {
                    for (rx in rl..rr step max(1, (rr - rl) / 4)) {
                        enqueue(rx, ry)
                    }
                }
            }
        }

        while (qHead < qTail) {
            val idx = queue[qHead++]
            val rx = idx % bw
            val ry = idx / bw
            enqueue(rx - 1, ry)
            enqueue(rx + 1, ry)
            enqueue(rx, ry - 1)
            enqueue(rx, ry + 1)
        }
        if (qTail < 16) return false

        val rowLeft = IntArray(bh) { -1 }
        val rowRight = IntArray(bh) { -1 }
        for (ry in 0 until bh) {
            val off = ry * bw
            var l = 0
            while (l < bw && !visited[off + l]) l++
            var r = bw - 1
            while (r >= l && !visited[off + r]) r--
            if (l <= r) {
                rowLeft[ry] = l
                rowRight[ry] = r
            }
        }

        // Reclaim tiny enclosed interior background pockets (e.g., narrow gaps trapped between
        // border-hugging outermost glyphs like 'Y' or '!' and the balloon outline) that cannot
        // reach the crop perimeter and sit immediately beside patchRects / [rowLeft..rowRight].
        val compSeen = BooleanArray(bw * bh)
        val compBuf = IntArray(bw * bh)
        for (rect in patchRects) {
            val pL = (floor(rect.left - 5f).toInt() - bx0).coerceIn(1, bw - 2)
            val pT = (floor(rect.top - 3f).toInt() - by0).coerceIn(1, bh - 2)
            val pR = (ceil(rect.right + 5f).toInt() - 1 - bx0).coerceIn(pL, bw - 2)
            val pB = (ceil(rect.bottom + 3f).toInt() - 1 - by0).coerceIn(pT, bh - 2)
            for (sy in pT..pB) {
                val rl = rowLeft[sy]
                val rr = rowRight[sy]
                if (rl < 0) continue
                for (sx in pL..pR) {
                    val sIdx = sy * bw + sx
                    if (visited[sIdx] || compSeen[sIdx] || !matchesBg(pixels[sIdx])) continue
                    val nearL = sx < rl && rl - sx <= 14
                    val nearR = sx > rr && sx - rr <= 14
                    if (!nearL && !nearR) continue
                    var cHead = 0
                    var cTail = 0
                    var touchesEdge = false
                    compSeen[sIdx] = true
                    compBuf[cTail++] = sIdx
                    while (cHead < cTail) {
                        val cIdx = compBuf[cHead++]
                        val cx = cIdx % bw
                        val cy = cIdx / bw
                        if (cx == 0 || cx == bw - 1 || cy == 0 || cy == bh - 1) touchesEdge = true
                        for ((nx, ny) in arrayOf(cx - 1 to cy, cx + 1 to cy, cx to cy - 1, cx to cy + 1)) {
                            if (nx !in 0 until bw || ny !in 0 until bh) continue
                            val nIdx = ny * bw + nx
                            if (!visited[nIdx] && !compSeen[nIdx] && matchesBg(pixels[nIdx])) {
                                compSeen[nIdx] = true
                                compBuf[cTail++] = nIdx
                            }
                        }
                    }
                    if (!touchesEdge && cTail in 1..400) {
                        for (k in 0 until cTail) {
                            val cIdx = compBuf[k]
                            visited[cIdx] = true
                            val cx = cIdx % bw
                            val cy = cIdx / bw
                            if (rowLeft[cy] < 0 || cx < rowLeft[cy]) rowLeft[cy] = cx
                            if (cx > rowRight[cy]) rowRight[cy] = cx
                        }
                    }
                }
            }
        }

        // Bridge inward glyph indentations (where outermost letters kiss the balloon outline
        // and block the background BFS) via smooth bounded pocket secant chords between above/below clear rows,
        // without jumping wide concave pinched double-bubble waists or monotonic dividers.
        val bridgedLeft = rowLeft.copyOf()
        val bridgedRight = rowRight.copyOf()
        val halfWin = 18
        for (ry in 1 until bh - 1) {
            if (rowLeft[ry] < 0) continue
            val yStart = max(0, ry - halfWin)
            val yEnd = min(bh - 1, ry + halfWin)
            var bestL = rowLeft[ry]
            var bestR = rowRight[ry]
            for (y1 in yStart until ry) {
                val l1 = rowLeft[y1]
                val r1 = rowRight[y1]
                if (l1 < 0) continue
                for (y2 in (ry + 1)..yEnd) {
                    val l2 = rowLeft[y2]
                    val r2 = rowRight[y2]
                    if (l2 < 0) continue
                    val t = (ry - y1).toFloat() / (y2 - y1)
                    if (rowLeft[ry] - l1 >= 3 && rowLeft[ry] - l2 >= 3 && abs(l1 - l2) <= 14) {
                        val cl = (l1 + (l2 - l1) * t).roundToInt()
                        if (cl < bestL && rowLeft[ry] - cl <= 18) bestL = cl
                    }
                    if (r1 - rowRight[ry] >= 3 && r2 - rowRight[ry] >= 3 && abs(r1 - r2) <= 14) {
                        val cr = (r1 + (r2 - r1) * t).roundToInt()
                        if (cr > bestR && cr - rowRight[ry] <= 18) bestR = cr
                    }
                }
            }
            bridgedLeft[ry] = bestL
            bridgedRight[ry] = bestR
        }

        // Enforce 2D interior containment so neither top/bottom horizontal borders nor
        // left/right vertical borders (ovals, vertical bubbles, rectangular narration boxes) can be nibbled.
        val colTop = IntArray(bw) { -1 }
        val colBottom = IntArray(bw) { -1 }
        for (rx in 0 until bw) {
            var t = 0
            while (t < bh && !visited[t * bw + rx]) t++
            var b = bh - 1
            while (b >= t && !visited[b * bw + rx]) b--
            if (t <= b) {
                colTop[rx] = t
                colBottom[rx] = b
            }
        }
        // Extend top/bottom bounds cleanly to the image edge when a split-slice seam cuts
        // mid-letter inside an open balloon interior (so seam characters are never stranded).
        if (by0 == 0 && bridgedLeft[0] >= 0) {
            for (rx in bridgedLeft[0]..bridgedRight[0]) {
                if (colTop[rx] > 0) colTop[rx] = 0
            }
        }
        if (by1 == bitmap.height && bridgedLeft[bh - 1] >= 0) {
            for (rx in bridgedLeft[bh - 1]..bridgedRight[bh - 1]) {
                if (colTop[rx] >= 0 && colBottom[rx] < bh - 1) colBottom[rx] = bh - 1
            }
        }
        val bridgedTop = colTop.copyOf()
        val bridgedBottom = colBottom.copyOf()
        for (rx in 1 until bw - 1) {
            if (colTop[rx] < 0) continue
            val lNb = (rx - 3).coerceAtLeast(0)
            val rNb = (rx + 3).coerceAtMost(bw - 1)
            val lT = colTop[lNb]; val rT = colTop[rNb]
            if (lT in 0 until colTop[rx] && rT in 0 until colTop[rx] && abs(lT - rT) <= 6) {
                val midT = (lT + rT) / 2
                if (colTop[rx] - midT <= 14) bridgedTop[rx] = midT
            }
            val lB = colBottom[lNb]; val rB = colBottom[rNb]
            if (lB > colBottom[rx] && rB > colBottom[rx] && abs(lB - rB) <= 6) {
                val midB = (lB + rB) / 2
                if (midB - colBottom[rx] <= 14) bridgedBottom[rx] = midB
            }
        }

        var totalPatchPx = 0L
        var coveredPatchPx = 0L
        for (rect in patchRects) {
            val pL = (floor(rect.left - 3f).toInt() - bx0).coerceIn(0, bw - 1)
            val pT = (floor(rect.top - 2f).toInt() - by0).coerceIn(0, bh - 1)
            val pR = (ceil(rect.right + 3f).toInt() - 1 - bx0).coerceIn(pL, bw - 1)
            val pB = (ceil(rect.bottom + 2f).toInt() - 1 - by0).coerceIn(pT, bh - 1)
            for (ry in pT..pB) {
                val rl = bridgedLeft[ry]
                val rr = bridgedRight[ry]
                totalPatchPx += (pR - pL + 1)
                if (rl < 0 || rr - rl < 3) continue
                val fillL = max(pL, rl)
                val fillR = min(pR, rr)
                if (fillL <= fillR) {
                    for (rx in fillL..fillR) {
                        val ct = bridgedTop[rx]
                        val cb = bridgedBottom[rx]
                        if (ct >= 0 && ry in ct..cb) {
                            coveredPatchPx++
                        }
                    }
                }
            }
        }
        // If interior BFS left >28% of text patches un-erased (e.g. dark bubbles broken by white lettering),
        // fall back cleanly to solid round-rect + contour cleanup so zero original glyphs bleed through.
        if (totalPatchPx > 0L && coveredPatchPx.toFloat() / totalPatchPx.toFloat() < 0.72f) {
            return false
        }

        val outOverlay = if (retainBitmaps != null) IntArray(bw * bh) else null
        for (rect in patchRects) {
            val pL = (floor(rect.left - 3f).toInt() - bx0).coerceIn(0, bw - 1)
            val pT = (floor(rect.top - 2f).toInt() - by0).coerceIn(0, bh - 1)
            val pR = (ceil(rect.right + 3f).toInt() - 1 - bx0).coerceIn(pL, bw - 1)
            val pB = (ceil(rect.bottom + 2f).toInt() - 1 - by0).coerceIn(pT, bh - 1)
            for (ry in pT..pB) {
                val rl = bridgedLeft[ry]
                val rr = bridgedRight[ry]
                if (rl < 0 || rr - rl < 3) continue
                val fillL = max(pL, rl)
                val fillR = min(pR, rr)
                if (fillL <= fillR) {
                    val off = ry * bw
                    for (rx in fillL..fillR) {
                        val ct = bridgedTop[rx]
                        val cb = bridgedBottom[rx]
                        if (ct >= 0 && ry in ct..cb) {
                            if (outOverlay != null) {
                                outOverlay[off + rx] = bg
                            } else {
                                pixels[off + rx] = bg
                            }
                        }
                    }
                }
            }
        }

        if (retainBitmaps != null && outOverlay != null) {
            val cutout = Bitmap.createBitmap(outOverlay, bw, bh, Bitmap.Config.ARGB_8888)
            retainBitmaps += cutout
            val copyPaint = Paint().apply {
                isFilterBitmap = false
                isAntiAlias = false
            }
            canvas.drawBitmap(
                cutout,
                null,
                RectF(bx0.toFloat(), by0.toFloat(), bx1.toFloat(), by1.toFloat()),
                copyPaint,
            )
        } else {
            bitmap.setPixels(pixels, 0, bw, bx0, by0, bw, bh)
        }
        return true
    }

    private fun drawBlockCleanupOnly(
        bitmap: Bitmap?,
        canvas: Canvas,
        block: TranslationBlock,
        regionOverride: TranslationRegion?,
        pageW: Float,
        pageH: Float,
        scaleX: Float,
        scaleY: Float,
        experimentalMaskValid: Boolean,
        retainBitmaps: MutableList<Bitmap>? = null,
    ) {
        val region = (regionOverride ?: block.resolvedLayoutRegion(pageW, pageH)).clamped(pageW, pageH)
        drawBlockCleanup(
            bitmap = bitmap,
            canvas = canvas,
            block = block,
            region = region,
            leftFracs = block.contourLeftFractions,
            rightFracs = block.contourRightFractions,
            pageW = pageW,
            pageH = pageH,
            scaleX = scaleX,
            scaleY = scaleY,
            experimentalMaskValid = experimentalMaskValid,
            retainBitmaps = retainBitmaps,
        )
    }

    private fun fillFallbackColor(
        canvas: Canvas,
        region: TranslationRegion,
        bgColor: Int?,
        scaleX: Float,
        scaleY: Float,
    ) {
        val bg = bgColor ?: return
        if (Color.alpha(bg) == 0) return
        val paint = Paint().apply {
            color = bg
            style = Paint.Style.FILL
        }
        canvas.drawRect(
            region.x * scaleX,
            region.y * scaleY,
            (region.x + region.width) * scaleX,
            (region.y + region.height) * scaleY,
            paint,
        )
    }

    private fun drawCaptionPill(
        context: Context,
        canvas: Canvas,
        block: TranslationBlock,
        cleanText: String,
        pageW: Float,
        pageH: Float,
        scaleX: Float,
        scaleY: Float,
        options: RenderOptions,
        pageCanvasW: Float = canvas.width.toFloat(),
        pageCanvasH: Float = canvas.height.toFloat(),
    ): RectF {
        val isRtl = TranslationScriptHelper.containsArabicOrRtl(cleanText)
        val typeface = TranslationTypeFonts.typefaceFor(
            context = context,
            regionType = TranslationBlock.REGION_TYPE_CAPTION,
            dialogueFont = options.font,
            fontStyle = null,
            text = cleanText,
            fontPerBalloonType = options.fontPerBalloonType,
        )
        val region = block.resolvedLayoutRegion(pageW, pageH)
        val captionMaxW = max(region.width * 1.15f, 150f).coerceAtMost((pageW - 16f).coerceAtLeast(80f)) * scaleX
        val fontSizePx = (13f * sqrt(scaleX * scaleY)).coerceIn(14f, 32f)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = fontSizePx
            color = Color.WHITE
            if (isRtl) textLocale = TranslationScriptHelper.localeForText(cleanText)
        }
        val staticLayout = StaticLayout.Builder
            .obtain(cleanText, 0, cleanText.length, paint, captionMaxW.roundToInt().coerceAtLeast(40))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(if (isRtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .build()
        val padX = 12f
        val padY = 6f
        val pillW = min(captionMaxW, (0 until staticLayout.lineCount).maxOfOrNull { staticLayout.getLineWidth(it) } ?: captionMaxW) + padX * 2f
        val pillH = staticLayout.height + padY * 2f
        val left = ((region.x + region.width * 0.5f) * scaleX - pillW * 0.5f)
            .coerceIn(8f, (pageCanvasW - pillW - 8f).coerceAtLeast(8f))
        val top = ((region.y + region.height + 6f) * scaleY)
            .coerceIn(8f, (pageCanvasH - pillH - 8f).coerceAtLeast(8f))
        val pillRect = RectF(left, top, left + pillW, top + pillH)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(204, 15, 15, 20)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(pillRect, 10f, 10f, bgPaint)
        canvas.save()
        canvas.translate(left + (pillW - staticLayout.width) * 0.5f, top + padY)
        staticLayout.draw(canvas)
        canvas.restore()
        return pillRect
    }

    private fun bitmapWidth(canvas: Canvas): Float = canvas.width.toFloat()
    private fun bitmapHeight(canvas: Canvas): Float = canvas.height.toFloat()

    internal fun shouldSkipIdenticalNonSpeechRender(
        block: TranslationBlock,
        cleanTranslation: String,
    ): Boolean {
        if (block.manuallyEdited || block.eraseOnly) return false
        val isPreservableKind = !block.balloonDetected ||
            block.regionType == TranslationBlock.REGION_TYPE_LABEL ||
            block.regionType == TranslationBlock.REGION_TYPE_SFX ||
            (abs(block.angle) >= 6f && block.text.trim().length <= 12)
        if (!isPreservableKind) return false
        val srcNorm = normalizeIdenticalCompare(block.text)
        val trNorm = normalizeIdenticalCompare(cleanTranslation)
        return srcNorm.isNotEmpty() && srcNorm.equals(trNorm, ignoreCase = true)
    }

    private fun normalizeIdenticalCompare(raw: String): String {
        val decomposed = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+"), "")
        return decomposed.lowercase().filter { it.isLetterOrDigit() }
    }
}
