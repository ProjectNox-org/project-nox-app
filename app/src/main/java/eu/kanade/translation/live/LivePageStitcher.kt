package eu.kanade.translation.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.recognizer.BlankRowCuts
import java.io.File
import java.io.InputStream

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Glues blank-row-aware neighbour strips above and below split webtoon slices so balloons
 * sitting across slice boundaries are recognized whole during live reading.
 */
object LivePageStitcher {

    data class Stitch(
        val top: Int,
        val height: Int,
        val width: Int,
        val previousHeight: Int?,
        val nextHeight: Int?,
    )

    private class Strip(val bitmap: Bitmap, val pageHeight: Int)

    private const val CONTEXT_WIDTH_RATIO = 0.5f
    private const val MAX_STITCH_PAGE_HEIGHT = 6000
    private const val EDGE_ROWS = 4
    private const val PLAIN_EDGE_RANGE = 30
    private const val MAX_CONTEXT_WIDTH_RATIO = 0.9f
    private const val MIN_CONTEXT_WIDTH_RATIO = 0.2f

    fun write(page: ReaderPage, previous: ReaderPage?, next: ReaderPage?, out: File): Stitch? =
        writeFromStreams(
            mainStream = page.stream,
            previousStream = previous?.stream,
            nextStream = next?.stream,
            out = out,
        )

    fun writeFromStreams(
        mainStream: (() -> InputStream)?,
        previousStream: (() -> InputStream)?,
        nextStream: (() -> InputStream)?,
        out: File,
    ): Stitch? {
        val stream = mainStream ?: return null
        val bytes = stream().use { it.readBytes() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || height < width * 1.85f || height > MAX_STITCH_PAGE_HEIGHT || (previousStream == null && nextStream == null)) {
            out.writeBytes(bytes)
            return null
        }
        val main = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (main == null) {
            out.writeBytes(bytes)
            return null
        }
        val contextSize = (width * CONTEXT_WIDTH_RATIO).toInt().coerceAtLeast(64)
        val aboveStrip = previousStream?.takeUnless { edgeIsPlain(main, top = true) }
            ?.let { strip(it, width, contextSize, fromBottom = true) }
        val belowStrip = nextStream?.takeUnless { edgeIsPlain(main, top = false) }
            ?.let { strip(it, width, contextSize, fromBottom = false) }
        val above = aboveStrip?.bitmap
        val below = belowStrip?.bitmap
        if (above == null && below == null) {
            main.recycle()
            out.writeBytes(bytes)
            return null
        }
        val top = above?.height ?: 0
        val total = top + main.height + (below?.height ?: 0)
        val joined = Bitmap.createBitmap(width, total, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(joined)
            canvas.drawColor(android.graphics.Color.WHITE)
            above?.let { canvas.drawBitmap(it, 0f, 0f, null) }
            canvas.drawBitmap(main, 0f, top.toFloat(), null)
            below?.let { canvas.drawBitmap(it, 0f, (top + main.height).toFloat(), null) }
            out.outputStream().use { joined.compress(Bitmap.CompressFormat.JPEG, 93, it) }
            return Stitch(top, main.height, width, aboveStrip?.pageHeight, belowStrip?.pageHeight)
        } finally {
            joined.recycle()
            main.recycle()
            above?.recycle()
            below?.recycle()
        }
    }

    internal fun edgeIsPlainLumaRange(lumaValues: IntArray): Boolean {
        if (lumaValues.isEmpty()) return true
        var lo = 255
        var hi = 0
        for (luma in lumaValues) {
            if (luma < lo) lo = luma
            if (luma > hi) hi = luma
        }
        return hi - lo <= PLAIN_EDGE_RANGE
    }

    private fun edgeIsPlain(page: Bitmap, top: Boolean): Boolean {
        val rows = minOf(EDGE_ROWS, page.height)
        val pixels = IntArray(page.width * rows)
        page.getPixels(pixels, 0, page.width, 0, if (top) 0 else page.height - rows, page.width, rows)
        var lo = 255
        var hi = 0
        for (c in pixels) {
            val luma = (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
            if (luma < lo) lo = luma
            if (luma > hi) hi = luma
        }
        return hi - lo <= PLAIN_EDGE_RANGE
    }

    private fun strip(streamFn: () -> InputStream, width: Int, size: Int, fromBottom: Boolean): Strip? = runCatching {
        streamFn().use { input ->
            val decoder = newDecoder(input) ?: return null
            try {
                if (decoder.width != width) return null
                val reach = minOf(maxOf(size, (width * MAX_CONTEXT_WIDTH_RATIO).toInt()), decoder.height)
                val rect = if (fromBottom) {
                    Rect(0, decoder.height - reach, width, decoder.height)
                } else {
                    Rect(0, 0, width, reach)
                }
                val big = decoder.decodeRegion(rect, null) ?: return null
                val uniform = BlankRowCuts.uniformRows(big.width, big.height, step = 2) { y, row ->
                    big.getPixels(row, 0, big.width, 0, y, big.width, 1)
                }
                val fromEdge = BooleanArray(big.height) { d -> uniform[if (fromBottom) big.height - 1 - d else d] }
                val minRows = (width * MIN_CONTEXT_WIDTH_RATIO).toInt()
                val rows = (BlankRowCuts.nearestCut(fromEdge, size, lo = minRows, hi = big.height - 1) ?: size)
                    .coerceIn(1, big.height)
                if (rows == big.height) return Strip(big, decoder.height)
                val y0 = if (fromBottom) big.height - rows else 0
                val cropped = Bitmap.createBitmap(big, 0, y0, big.width, rows)
                if (cropped !== big) big.recycle()
                Strip(cropped, decoder.height)
            } finally {
                decoder.recycle()
            }
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun newDecoder(input: InputStream): BitmapRegionDecoder? = if (Build.VERSION.SDK_INT >= 31) {
        BitmapRegionDecoder.newInstance(input)
    } else {
        BitmapRegionDecoder.newInstance(input, false)
    }
}
