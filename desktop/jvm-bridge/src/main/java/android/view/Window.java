package android.view;

import android.graphics.drawable.Drawable;

/**
 * Minimal Android Window shim that tracks visibility flags and alpha so
 * extensions using a transparent Dialog overlay (e.g. KeiyoushiWebView Turnstile)
 * can promote/hide the host desktop WebView window cleanly.
 */
public class Window {
    private WindowManager.LayoutParams attributes = new WindowManager.LayoutParams();
    private Drawable backgroundDrawable;
    private int width = ViewGroup.LayoutParams.MATCH_PARENT;
    private int height = ViewGroup.LayoutParams.MATCH_PARENT;
    private Runnable onVisibilityChanged;

    public Window() {
        this(null);
    }

    public Window(Runnable onVisibilityChanged) {
        this.onVisibilityChanged = onVisibilityChanged;
    }

    public void setOnVisibilityChanged(Runnable callback) {
        this.onVisibilityChanged = callback;
    }

    public void setLayout(int width, int height) {
        this.width = width;
        this.height = height;
        if (attributes != null) {
            attributes.width = width;
            attributes.height = height;
        }
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void setBackgroundDrawable(Drawable drawable) {
        this.backgroundDrawable = drawable;
    }

    public Drawable getBackgroundDrawable() {
        return backgroundDrawable;
    }

    public void addFlags(int flags) {
        if (attributes == null) attributes = new WindowManager.LayoutParams();
        attributes.flags |= flags;
        notifyChanged();
    }

    public void clearFlags(int flags) {
        if (attributes == null) attributes = new WindowManager.LayoutParams();
        attributes.flags &= ~flags;
        notifyChanged();
    }

    public void setFlags(int flags, int mask) {
        if (attributes == null) attributes = new WindowManager.LayoutParams();
        attributes.flags = (attributes.flags & ~mask) | (flags & mask);
        notifyChanged();
    }

    public void setDimAmount(float amount) {
        if (attributes == null) attributes = new WindowManager.LayoutParams();
        attributes.dimAmount = amount;
    }

    public WindowManager.LayoutParams getAttributes() {
        if (attributes == null) attributes = new WindowManager.LayoutParams();
        return attributes;
    }

    public void setAttributes(WindowManager.LayoutParams a) {
        if (a != null) {
            this.attributes = a;
        }
        notifyChanged();
    }

    public boolean isInteractiveVisible() {
        if (attributes == null) return false;
        int nonInteractiveMask =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        return attributes.alpha > 0.05f && (attributes.flags & nonInteractiveMask) == 0;
    }

    private void notifyChanged() {
        Runnable cb = this.onVisibilityChanged;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        }
    }
}
