package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.core.view.isVisible

/**
 * Lightweight native [View] for displaying live translation overlays prepared off the UI thread.
 *
 * Avoids inflating ComposeView / Recomposer instances on every recycled WebtoonPageHolder during
 * continuous scroll and performs zero-allocation viewport-culled bitmap blits onDraw.
 */
class WebtoonTranslationOverlayView(context: Context) : View(context) {

    private var overlay: PreparedTranslationOverlay? = null
    val currentOverlay: PreparedTranslationOverlay? get() = overlay
    private var showOverlay: Boolean = true
    private val scratchClip = Rect()
    private val scratchDst = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        visibility = INVISIBLE
    }

    fun setPreparedOverlay(prepared: PreparedTranslationOverlay?) {
        if (overlay === prepared) {
            updateVisibility()
            return
        }
        overlay = prepared
        updateVisibility()
        invalidate()
    }

    fun setRenderOverlay(enabled: Boolean) {
        if (showOverlay != enabled) {
            showOverlay = enabled
            updateVisibility()
            invalidate()
        }
    }

    fun clearOverlay() {
        if (overlay == null && visibility == INVISIBLE) return
        overlay = null
        // Use INVISIBLE (draw-only) instead of GONE to avoid RecyclerView measure/layout passes on recycle.
        visibility = INVISIBLE
    }

    private fun updateVisibility() {
        val hasContent = overlay != null && showOverlay && (overlay?.blocksRendered ?: 0) > 0
        val next = if (hasContent) VISIBLE else INVISIBLE
        if (visibility != next) visibility = next
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onDraw(canvas: Canvas) {
        val current = overlay ?: return
        if (!showOverlay || current.imgWidth <= 0f || current.imgHeight <= 0f || width <= 0) return
        val scale = width.toFloat() / current.imgWidth
        if (!scale.isFinite() || scale <= 0f) return
        val patches = current.patches
        if (patches.isNotEmpty()) {
            val hasClip = canvas.getClipBounds(scratchClip)
            for (i in 0 until patches.size) {
                val p = patches[i]
                if (p.bitmap.isRecycled) continue
                val d = p.destRectImg
                scratchDst.set(d.left * scale, d.top * scale, d.right * scale, d.bottom * scale)
                if (hasClip && (scratchDst.bottom < scratchClip.top || scratchDst.top > scratchClip.bottom)) {
                    continue
                }
                canvas.drawBitmap(p.bitmap, null, scratchDst, bitmapPaint)
            }
            return
        }
        canvas.save()
        canvas.scale(scale, scale)
        canvas.drawPicture(current.picture)
        canvas.restore()
    }
}
