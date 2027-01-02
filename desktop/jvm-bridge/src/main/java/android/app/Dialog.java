package android.app;

import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebView;
import android.webkit.WebViewRpcBridge;

/**
 * Desktop Dialog shim backed by {@link WebViewRpcBridge#setInteractiveVisible}.
 * When an extension presents a {@link WebView} inside a visible, interactive Dialog
 * (e.g. Cloudflare Turnstile {@code before-interactive-callback}), the host desktop
 * promotes that isolated WebView window visibly so the user can complete verification
 * legitimately, and hides it again on dismiss/cancel or {@code FLAG_NOT_FOCUSABLE}/alpha=0.
 */
public class Dialog implements DialogInterface {
    private final Window window;
    private volatile View contentView;
    private volatile String title;
    private volatile boolean showing = false;
    private volatile boolean cancelled = false;
    private volatile boolean interactivePresented = false;
    private volatile WebView presentedWebView;
    private volatile DialogInterface.OnShowListener onShowListener;
    private volatile DialogInterface.OnDismissListener onDismissListener;
    private volatile DialogInterface.OnCancelListener onCancelListener;

    public Dialog(Context context) {
        this(context, 0);
    }

    public Dialog(Context context, int themeResId) {
        this.window = new Window(this::syncInteractiveVisibility);
    }

    public Window getWindow() {
        return window;
    }

    public void show() {
        if (showing) {
            syncInteractiveVisibility();
            return;
        }
        showing = true;
        cancelled = false;
        syncInteractiveVisibility();
        DialogInterface.OnShowListener l = onShowListener;
        if (l != null) {
            try { l.onShow(this); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void dismiss() {
        if (!showing) {
            syncInteractiveVisibility();
            return;
        }
        showing = false;
        syncInteractiveVisibility();
        DialogInterface.OnDismissListener l = onDismissListener;
        if (l != null) {
            try { l.onDismiss(this); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void cancel() {
        if (!cancelled && showing) {
            cancelled = true;
            DialogInterface.OnCancelListener l = onCancelListener;
            if (l != null) {
                try { l.onCancel(this); } catch (Throwable ignored) {}
            }
        }
        dismiss();
    }

    public boolean isShowing() {
        return showing;
    }

    public void setContentView(View view) {
        this.contentView = view;
        syncInteractiveVisibility();
    }

    public void setTitle(CharSequence title) {
        this.title = title != null ? title.toString() : null;
    }

    public void setOnShowListener(DialogInterface.OnShowListener l) {
        this.onShowListener = l;
    }

    public void setOnDismissListener(DialogInterface.OnDismissListener l) {
        this.onDismissListener = l;
    }

    public void setOnCancelListener(DialogInterface.OnCancelListener l) {
        this.onCancelListener = l;
    }

    private static WebView findWebView(View v) {
        if (v == null) return null;
        if (v instanceof WebView) return (WebView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                WebView found = findWebView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private synchronized void syncInteractiveVisibility() {
        boolean wantVisible = showing && window.isInteractiveVisible();
        WebView wv = findWebView(contentView);
        if (wantVisible && wv != null && !wv.isDestroyed()) {
            if (!interactivePresented || presentedWebView != wv) {
                if (presentedWebView != null && presentedWebView != wv) {
                    presentedWebView.setOnInteractiveClosed(null);
                    WebViewRpcBridge.setInteractiveVisible(presentedWebView, false, null);
                }
                presentedWebView = wv;
                interactivePresented = true;
                wv.setOnInteractiveClosed(this::cancel);
                WebViewRpcBridge.setInteractiveVisible(wv, true, title);
            }
        } else if (interactivePresented) {
            WebView prev = presentedWebView;
            presentedWebView = null;
            interactivePresented = false;
            if (prev != null) {
                prev.setOnInteractiveClosed(null);
                if (!prev.isDestroyed()) {
                    WebViewRpcBridge.setInteractiveVisible(prev, false, null);
                }
            }
        }
    }
}
