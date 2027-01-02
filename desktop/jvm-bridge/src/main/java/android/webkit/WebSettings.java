package android.webkit;

import android.content.Context;

public class WebSettings {
    public static final int MIXED_CONTENT_ALWAYS_ALLOW = 0;
    public static final int MIXED_CONTENT_NEVER_ALLOW = 1;
    public static final int MIXED_CONTENT_COMPATIBILITY_MODE = 2;
    public static final String DEFAULT_DESKTOP_UA =
        "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36";
    public static final String DEFAULT_LINUX_WEBKIT_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/60.5 Safari/605.1.15";
    private static volatile String nativeHostUserAgent = null;

    public static void setNativeHostUserAgent(String ua) {
        if (ua != null && !ua.trim().isEmpty()) {
            nativeHostUserAgent = ua.trim();
        }
    }

    public static String getNativeHostUserAgent() {
        return nativeHostUserAgent;
    }

    private static boolean isLinuxHost() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(java.util.Locale.ROOT).contains("linux");
    }

    private static String resolveDefaultUserAgent() {
        String nativeUa = nativeHostUserAgent;
        if (nativeUa != null && !nativeUa.isEmpty()) return nativeUa;
        String envUa = System.getProperty("nox.wv.native.ua");
        if (envUa == null || envUa.trim().isEmpty()) envUa = System.getenv("NOX_WEBVIEW_NATIVE_UA");
        if (envUa != null && !envUa.trim().isEmpty()) return envUa.trim();
        // On Linux WebKitGTK, never advertise a synthetic Android Chrome UA by default:
        // extensions such as KeiyoushiWebView rewrite Chrome/<major> into Android Client-Hints UAs,
        // creating an engine mismatch inside WebKitGTK that breaks interactive verification widgets.
        return isLinuxHost() ? DEFAULT_LINUX_WEBKIT_UA : DEFAULT_DESKTOP_UA;
    }

    private String userAgent = resolveDefaultUserAgent();
    private boolean userAgentExplicitlySet = false;

    public static String getDefaultUserAgent(Context context) {
        return resolveDefaultUserAgent();
    }

    public void setJavaScriptEnabled(boolean flag) {}
    public void setDomStorageEnabled(boolean flag) {}
    public void setDatabaseEnabled(boolean flag) {}
    public void setCacheMode(int mode) {}
    public void setMixedContentMode(int mode) {}
    public void setMediaPlaybackRequiresUserGesture(boolean require) {}
    public void setBlockNetworkImage(boolean flag) {}
    public void setLoadsImagesAutomatically(boolean flag) {}
    public void setAllowFileAccess(boolean allow) {}
    public void setAllowContentAccess(boolean allow) {}
    public void setSupportMultipleWindows(boolean support) {}
    public void setJavaScriptCanOpenWindowsAutomatically(boolean flag) {}
    public void setBuiltInZoomControls(boolean enabled) {}
    public void setDisplayZoomControls(boolean enabled) {}
    public String getUserAgentString() { return userAgent; }
    public void setUserAgentString(String ua) {
        if (ua != null && !ua.isEmpty()) {
            this.userAgent = ua;
            this.userAgentExplicitlySet = true;
        }
    }
    public boolean isUserAgentExplicitlySet() { return userAgentExplicitlySet; }
    public void setUseWideViewPort(boolean use) {}
    public void setLoadWithOverviewMode(boolean overview) {}
}
