package android.webkit;

import android.content.Context;
import android.view.ViewGroup;
import org.projectnox.desktop.bridge.UnsupportedDesktopApiException;
import java.util.Map;

/**
 * Desktop WebView bridge shim.
 * When the desktop host provides reverse-RPC WebView execution (NOX_WEBVIEW_RPC=1),
 * calls execute inside a real hidden WebKitGTK (Linux) or WebView2 (Windows) window
 * (or headless Chromium CDP in standalone audits) and dispatch callbacks/cookies back.
 * Otherwise throws UnsupportedDesktopApiException clearly.
 */
public class WebView extends ViewGroup {
    private final String instanceId = "wv-" + java.util.UUID.randomUUID().toString().substring(0, 8);
    private volatile String profileKey = "";
    private WebViewClient client = new WebViewClient();
    private WebChromeClient chromeClient = new WebChromeClient();
    private WebSettings settings = new WebSettings();
    private volatile String currentUrl = "";
    private volatile boolean destroyed = false;
    private volatile boolean interactiveVisible = false;
    private volatile boolean lastLoadChallengeDetected = false;
    private volatile boolean lastLoadInteractiveChallenge = false;
    private volatile Runnable onInteractiveClosed = null;
    private volatile boolean capturingInitScripts = false;
    private final java.util.List<String> pendingInitScripts = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.Map<String, Object> jsInterfaces = new java.util.concurrent.ConcurrentHashMap<>();

    void beginCaptureInitScripts() {
        pendingInitScripts.clear();
        capturingInitScripts = true;
    }

    java.util.List<String> endCaptureInitScripts() {
        capturingInitScripts = false;
        java.util.List<String> out = new java.util.ArrayList<>(pendingInitScripts);
        pendingInitScripts.clear();
        return out;
    }

    public WebView(Context context) {
        if (!WebViewRpcBridge.isAvailable()) {
            throw new UnsupportedDesktopApiException("android.webkit.WebView", "Use the integrated desktop WebView window for interactive login");
        }
    }

    public String getInstanceId() { return instanceId; }
    public String getProfileKey() { return profileKey; }
    public void setProfileKey(String pk) { if (pk != null && !pk.trim().isEmpty()) this.profileKey = pk.trim(); }
    public String getUrl() { return currentUrl; }
    public boolean isDestroyed() { return destroyed; }
    public boolean isInteractiveVisible() { return interactiveVisible; }
    public void setInteractiveVisible(boolean visible) { this.interactiveVisible = visible; }
    public boolean isLastLoadChallengeDetected() { return lastLoadChallengeDetected; }
    public boolean isLastLoadInteractiveChallenge() { return lastLoadInteractiveChallenge; }
    public void setLastLoadChallengeState(boolean challengeDetected, boolean interactiveChallenge) {
        this.lastLoadChallengeDetected = challengeDetected;
        this.lastLoadInteractiveChallenge = interactiveChallenge;
    }
    public void setOnInteractiveClosed(Runnable callback) { this.onInteractiveClosed = callback; }
    public void notifyInteractiveWindowClosed() {
        this.interactiveVisible = false;
        Runnable cb = this.onInteractiveClosed;
        this.onInteractiveClosed = null;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        }
    }
    public void setWebViewClient(WebViewClient client) { this.client = client != null ? client : new WebViewClient(); }
    WebViewClient getClient() { return this.client; }
    public void setWebChromeClient(WebChromeClient client) { this.chromeClient = client != null ? client : new WebChromeClient(); }
    public WebSettings getSettings() { return settings; }
    public void addJavascriptInterface(Object object, String name) {
        if (object == null || name == null || name.trim().isEmpty()) return;
        jsInterfaces.put(name, object);
    }
    public void removeJavascriptInterface(String name) {
        if (name == null) return;
        jsInterfaces.remove(name);
    }
    Map<String, Object> getJsInterfaces() {
        return jsInterfaces;
    }
    org.json.JSONObject describeJsInterfaces() {
        org.json.JSONObject out = new org.json.JSONObject();
        for (Map.Entry<String, Object> entry : jsInterfaces.entrySet()) {
            Object obj = entry.getValue();
            if (obj == null) continue;
            java.util.LinkedHashSet<String> annotated = new java.util.LinkedHashSet<>();
            java.util.LinkedHashSet<String> allPublic = new java.util.LinkedHashSet<>();
            for (java.lang.reflect.Method m : obj.getClass().getMethods()) {
                if (m.getDeclaringClass() == Object.class) continue;
                String mName = m.getName();
                allPublic.add(mName);
                for (java.lang.annotation.Annotation ann : m.getAnnotations()) {
                    String annName = ann.annotationType().getName();
                    if ("android.webkit.JavascriptInterface".equals(annName) || annName.endsWith(".JavascriptInterface")) {
                        annotated.add(mName);
                        break;
                    }
                }
            }
            java.util.Set<String> chosen = annotated.isEmpty() ? allPublic : annotated;
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String mName : chosen) arr.put(mName);
            out.put(entry.getKey(), arr);
        }
        return out;
    }
    public void setLayerType(int layerType, Object paint) {}
    public void clearCache(boolean includeDiskFiles) {}
    public void clearHistory() {}
    public static void setWebContentsDebuggingEnabled(boolean enabled) {}
    public void resumeTimers() {}
    public void pauseTimers() {}
    public void onPause() {}
    public void onResume() {}

    public void loadUrl(String url) {
        loadUrl(url, null);
    }

    public void loadUrl(String url, Map<String, String> additionalHttpHeaders) {
        if (destroyed || url == null || url.isEmpty()) return;
        this.currentUrl = url;
        String derived = WebViewRpcBridge.deriveProfileKey(url);
        if (!"default".equals(derived) || this.profileKey.isEmpty()) {
            this.profileKey = derived;
        }
        String effUa = settings.isUserAgentExplicitlySet() ? settings.getUserAgentString() : "";
        WebViewRpcBridge.loadUrl(this, client, chromeClient, instanceId, this.profileKey, url, effUa, additionalHttpHeaders);
    }

    public void loadDataWithBaseURL(String baseUrl, String data, String mimeType, String encoding, String historyUrl) {
        if (destroyed) return;
        this.currentUrl = baseUrl != null ? baseUrl : "about:blank";
        String derived = WebViewRpcBridge.deriveProfileKey(baseUrl);
        if (!"default".equals(derived) || this.profileKey.isEmpty()) {
            this.profileKey = derived;
        }
        java.util.List<String> initScripts = java.util.Collections.emptyList();
        if (client != null) {
            beginCaptureInitScripts();
            try {
                client.onPageStarted(this, this.currentUrl, null);
            } catch (Throwable ignored) {
            } finally {
                initScripts = endCaptureInitScripts();
            }
        }
        WebViewRpcBridge.loadData(this, client, chromeClient, instanceId, this.profileKey, baseUrl, data, mimeType, encoding, initScripts);
    }

    public void evaluateJavascript(String script, ValueCallback<String> resultCallback) {
        if (destroyed) {
            if (resultCallback != null) resultCallback.onReceiveValue("null");
            return;
        }
        if (capturingInitScripts) {
            if (script != null && !script.trim().isEmpty()) {
                pendingInitScripts.add(script);
            }
            if (resultCallback != null) resultCallback.onReceiveValue("null");
            return;
        }
        String res = WebViewRpcBridge.evalJs(this, instanceId, script);
        if (resultCallback != null) resultCallback.onReceiveValue(res);
    }

    public static ClassLoader getWebViewClassLoader() {
        return WebView.class.getClassLoader();
    }

    public void stopLoading() {
        WebViewRpcBridge.stop(instanceId, profileKey);
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        interactiveVisible = false;
        onInteractiveClosed = null;
        WebViewRpcBridge.unregisterView(this);
        WebViewRpcBridge.destroy(instanceId, profileKey);
    }

    /**
     * Non-blocking variant safe to call from the stdin RPC reader thread (`cancel_request`)
     * or shutdown paths without deadlocking on `wvRespId`.
     */
    public void destroyNonBlocking() {
        if (destroyed) return;
        destroyed = true;
        interactiveVisible = false;
        onInteractiveClosed = null;
        WebViewRpcBridge.unregisterView(this);
        WebViewRpcBridge.destroyFireAndForget(instanceId, profileKey);
    }
}
