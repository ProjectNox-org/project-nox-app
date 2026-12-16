package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import androidx.core.view.isVisible

/**
 * Lightweight native [View] for displaying live translation overlays prepared off the UI thread.
 *
 * Avoids inflating ComposeView / Recomposer instances on every recycled WebtoonPageHolder during
 * continuous scroll, cutting UI-thread frame cost down to a single scaled Skia Picture draw.
 */
class WebtoonTranslationOverlayView(context: Context) : View(context) {

    private var overlay: PreparedTranslationOverlay? = null
    private var showOverlay: Boolean = true

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
    }

    fun setPreparedOverlay(prepared: PreparedTranslationOverlay?) {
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
        overlay = null
        isVisible = false
    }

    private fun updateVisibility() {
        val hasContent = overlay != null && showOverlay && (overlay?.blocksRendered ?: 0) > 0
        isVisible = hasContent
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onDraw(canvas: Canvas) {
        val current = overlay ?: return
        if (!showOverlay || current.imgWidth <= 0f || current.imgHeight <= 0f || width <= 0) return
        val scale = width.toFloat() / current.imgWidth
        if (!scale.isFinite() || scale <= 0f) return
        canvas.save()
        canvas.scale(scale, scale)
        canvas.drawPicture(current.picture)
        canvas.restore()
    }
}
