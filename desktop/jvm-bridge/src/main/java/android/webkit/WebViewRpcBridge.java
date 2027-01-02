package android.webkit;

import eu.kanade.tachiyomi.network.DesktopCookieJar;
import java.util.Locale;
import java.util.Map;

/**
 * Reverse-RPC transport for android.webkit.WebView backed by host WebKitGTK/WebView2
 * (or optional headless Chromium CDP in standalone audits).
 * Protocol uses stderr-free framed lines on stdout prefixed with "__NOX_WV_REQ__:"
 * and host replies delivered via a local loopback HTTP endpoint specified in NOX_WEBVIEW_RPC_URL.
 * Using loopback HTTP avoids deadlocking the synchronous JSON-RPC stdin/stdout loop!
 */
public final class WebViewRpcBridge {
    private static String rpcUrl() {
        return firstNonEmpty(System.getProperty("nox.wv.rpc.url"), System.getenv("NOX_WEBVIEW_RPC_URL"));
    }

    private static String rpcToken() {
        return firstNonEmpty(System.getProperty("nox.wv.rpc.token"), System.getenv("NOX_WEBVIEW_RPC_TOKEN"));
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicBoolean> ACTIVE_POLLERS =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> POLLER_DEADLINES =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final long INTERACTIVE_TIMEOUT_MS = 180_000L;
    private static final long DEFAULT_JS_POLLER_MS = 25_000L;
    private static final long DEFAULT_PASSIVE_POLLER_MS = 10_000L;

    // R10-03/04: Multiplexed stdio reverse-RPC transport (bypasses Windows AppContainer loopback WFP block).
    private static volatile java.util.function.Consumer<String> STDIO_SENDER = null;
    private static final java.util.concurrent.atomic.AtomicLong STDIO_SEQ = new java.util.concurrent.atomic.AtomicLong(0);
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<org.json.JSONObject>> PENDING_STDIO =
        new java.util.concurrent.ConcurrentHashMap<>();

    public static void registerStdioSender(java.util.function.Consumer<String> sender) {
        STDIO_SENDER = sender;
    }

    public static void deliverStdioResponse(String reqId, String respJson) {
        if (reqId == null) return;
        java.util.concurrent.CompletableFuture<org.json.JSONObject> cf = PENDING_STDIO.remove(reqId);
        if (cf == null) return;
        try {
            String safe = (respJson == null || respJson.trim().isEmpty()) ? "{}" : respJson;
            cf.complete(new org.json.JSONObject(safe));
        } catch (Throwable t) {
            cf.completeExceptionally(t);
        }
    }

    public static void failAllStdio(String reason) {
        java.util.Iterator<java.util.Map.Entry<String, java.util.concurrent.CompletableFuture<org.json.JSONObject>>> it =
            PENDING_STDIO.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, java.util.concurrent.CompletableFuture<org.json.JSONObject>> e = it.next();
            it.remove();
            e.getValue().completeExceptionally(new java.io.IOException(reason != null ? reason : "WebView stdio closed"));
        }
    }

    /**
     * Permanently disables reverse-RPC transport during bridge shutdown/EOF so any late
     * `wv.destroy()` calls cannot re-enter `PENDING_STDIO` and deadlock for 35 seconds.
     */
    public static void shutdownTransport() {
        STDIO_SENDER = null;
        failAllStdio("Bridge shutting down");
        java.util.Iterator<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicBoolean>> pit =
            ACTIVE_POLLERS.entrySet().iterator();
        while (pit.hasNext()) {
            java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicBoolean> e = pit.next();
            pit.remove();
            e.getValue().set(false);
        }
    }

    private static boolean isStdioActive() {
        if (STDIO_SENDER == null) return false;
        String flag = firstNonEmpty(System.getProperty("nox.wv.rpc.stdio"), System.getenv("NOX_WEBVIEW_RPC_STDIO"));
        return "true".equalsIgnoreCase(flag);
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        return null;
    }

    private WebViewRpcBridge() {}

    public static boolean isAvailable() {
        if (isStdioActive()) return true;
        String u = rpcUrl();
        return u != null && !u.trim().isEmpty();
    }

    public static boolean isInteractiveAllowed() {
        if (!isAvailable()) return false;
        String flag = firstNonEmpty(System.getProperty("nox.wv.no.interactive"), System.getenv("NOX_WEBVIEW_NO_INTERACTIVE"));
        return !("1".equals(flag) || "true".equalsIgnoreCase(flag));
    }

    public static void refreshEngineInfo() {
        if (!isAvailable()) return;
        try {
            org.json.JSONObject req = new org.json.JSONObject();
            req.put("op", "engine_info");
            org.json.JSONObject resp = post(req);
            if (resp != null) {
                String ua = resp.optString("nativeUserAgent", "").trim();
                if (!ua.isEmpty()) {
                    WebSettings.setNativeHostUserAgent(ua);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static boolean setInteractiveVisible(WebView view, boolean visible, String title) {
        if (!isAvailable() || view == null || view.isDestroyed()) return false;
        if (visible && !isInteractiveAllowed()) return false;
        String id = view.getInstanceId();
        String pk = resolveProfileKey(view, null, view.getUrl());
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "set_visible");
        req.put("id", id);
        if (!"default".equals(pk)) req.put("profileKey", pk);
        req.put("visible", visible);
        if (title != null && !title.trim().isEmpty()) req.put("title", title.trim());
        if (view.getUrl() != null && !view.getUrl().trim().isEmpty()) req.put("url", view.getUrl());
        org.json.JSONObject resp = post(req);
        boolean ok = resp != null && resp.optBoolean("ok", false);
        if (visible) {
            if (ok) {
                view.setInteractiveVisible(true);
                extendJsCallPoller(view, id, pk, INTERACTIVE_TIMEOUT_MS);
            } else {
                view.setInteractiveVisible(false);
            }
        } else {
            view.setInteractiveVisible(false);
        }
        return ok;
    }

    public static org.json.JSONObject pollInteractiveSession(WebView view, String url) {
        if (!isAvailable() || view == null || view.isDestroyed()) return null;
        String id = view.getInstanceId();
        String pk = resolveProfileKey(view, null, url);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "poll_js_calls");
        req.put("id", id);
        if (!"default".equals(pk)) req.put("profileKey", pk);
        req.put("includeCookies", true);
        req.put("includeChallengeProbe", true);
        if (url != null && !url.trim().isEmpty()) req.put("url", url);
        org.json.JSONObject resp = post(req);
        if (resp != null && !resp.has("error")) {
            if (resp.optBoolean("userClosed", false)) {
                view.notifyInteractiveWindowClosed();
                return resp;
            }
            if (url != null && !url.trim().isEmpty()) {
                syncResponseCookies(url, resp.optString("finalUrl", url), resp, true);
            }
            dispatchJsCalls(view, resp.optJSONArray("jsCalls"));
            replayInterceptedRequests(view, view.getClient(), resp.optJSONArray("requests"));
        }
        return resp;
    }

    /**
     * Derives a stable, filesystem-safe WebView profile key from the URL origin/host
     * so cookies persist across WebView lifecycles without reusing random instance IDs.
     */
    public static String deriveProfileKey(String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return "default";
        try {
            java.net.URI uri = java.net.URI.create(urlStr.trim());
            String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "https";
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return "default";
            host = host.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            boolean includePort = port > 0 && !(("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80));
            String raw = includePort ? (host + "_" + port) : host;
            String safe = raw.replaceAll("[^a-z0-9-]", "_").replaceAll("_+", "_");
            if (safe.startsWith("_")) safe = safe.substring(1);
            if (safe.endsWith("_")) safe = safe.substring(0, safe.length() - 1);
            if (safe.length() > 32) {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (int i = 0; i < 4; i++) hex.append(String.format("%02x", digest[i]));
                safe = safe.substring(0, 23) + "_" + hex;
            }
            return safe.isEmpty() ? "default" : safe;
        } catch (Throwable ignored) {
            return "default";
        }
    }

    private static String resolveProfileKey(WebView view, String explicitProfileKey, String fallbackUrl) {
        if (explicitProfileKey != null && !explicitProfileKey.trim().isEmpty() && !"default".equals(explicitProfileKey)) {
            return explicitProfileKey.trim();
        }
        if (view != null) {
            String vp = view.getProfileKey();
            if (vp != null && !vp.trim().isEmpty() && !"default".equals(vp)) {
                return vp.trim();
            }
        }
        return deriveProfileKey(fallbackUrl);
    }

    private static void syncResponseCookies(String initialUrl, String finalUrl, org.json.JSONObject resp) {
        syncResponseCookies(initialUrl, finalUrl, resp, false);
    }

    private static void syncResponseCookies(String initialUrl, String finalUrl, org.json.JSONObject resp, boolean syncUa) {
        String target = (finalUrl != null && !finalUrl.isEmpty()) ? finalUrl : initialUrl;
        org.json.JSONArray cookieList = resp.optJSONArray("cookieList");
        boolean syncedStructured = false;
        boolean earnedClearance = false;
        if (cookieList != null && cookieList.length() > 0) {
            for (int i = 0; i < cookieList.length(); i++) {
                org.json.JSONObject co = cookieList.optJSONObject(i);
                if (co == null) continue;
                String cName = co.optString("name", "").trim();
                if (cName.isEmpty()) continue;
                String cValue = co.isNull("value") ? "" : co.optString("value", "");
                String cDomain = co.isNull("domain") ? "" : co.optString("domain", "");
                String cPath = co.isNull("path") ? "/" : co.optString("path", "/");
                boolean cSecure = co.optBoolean("secure", false);
                boolean cHttpOnly = co.optBoolean("httpOnly", false);
                long cExpiresAt = (co.has("expiresAt") && !co.isNull("expiresAt"))
                    ? co.optLong("expiresAt", 253402300799999L)
                    : 253402300799999L;
                Boolean cHostOnly = (co.has("hostOnly") && !co.isNull("hostOnly"))
                    ? Boolean.valueOf(co.optBoolean("hostOnly"))
                    : null;
                boolean stored = DesktopCookieJar.setCookieStructured(
                    target, cName, cValue, cDomain, cPath, cSecure, cHttpOnly, cExpiresAt, cHostOnly
                );
                if (!stored && initialUrl != null && !initialUrl.equals(target)) {
                    stored = DesktopCookieJar.setCookieStructured(
                        initialUrl, cName, cValue, cDomain, cPath, cSecure, cHttpOnly, cExpiresAt, cHostOnly
                    );
                }
                if (stored) {
                    syncedStructured = true;
                    if ("cf_clearance".equals(cName)) earnedClearance = true;
                }
            }
        }
        if (!syncedStructured) {
            String newCookies = resp.optString("cookies", "");
            if (!newCookies.isEmpty()) {
                for (String part : newCookies.split(";")) {
                    String p = part.trim();
                    if (!p.isEmpty()) {
                        CookieManager.getInstance().setCookie(target, p);
                        if (p.startsWith("cf_clearance=")) earnedClearance = true;
                    }
                }
            }
        }
        // Only overwrite the host User-Agent on full navigation / interactive polling or when cf_clearance
        // was earned — never clobber OkHttp's Chrome UA with WebKitGTK's Safari UA during inline Turnstile dialogs.
        if (syncUa || earnedClearance) {
            String respUa = resp.optString("userAgent", "").trim();
            if (!respUa.isEmpty()) {
                DesktopCookieJar.setUserAgent(target, respUa);
                if (initialUrl != null && !initialUrl.isEmpty() && !initialUrl.equals(target)) {
                    DesktopCookieJar.setUserAgent(initialUrl, respUa);
                }
            }
        }
    }

    private static org.json.JSONObject post(org.json.JSONObject payload) {
        if (isStdioActive()) {
            java.util.function.Consumer<String> sender = STDIO_SENDER;
            if (sender != null) {
                String reqId = "wv-" + STDIO_SEQ.incrementAndGet();
                java.util.concurrent.CompletableFuture<org.json.JSONObject> cf = new java.util.concurrent.CompletableFuture<>();
                PENDING_STDIO.put(reqId, cf);
                try {
                    org.json.JSONObject env = new org.json.JSONObject();
                    env.put("wvReqId", reqId);
                    env.put("wvRpc", payload);
                    sender.accept(env.toString());
                    return cf.get(35, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Throwable t) {
                    System.err.println("[WV-RPC-STDIO] error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                    return null;
                } finally {
                    PENDING_STDIO.remove(reqId);
                }
            }
        }
        String url = rpcUrl();
        if (url == null || url.isEmpty()) return null;
        String token = rpcToken();
        try {
            java.net.URL u = java.net.URI.create(url).toURL();
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(35000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("X-Nox-Wv-Token", token);
            }
            byte[] body = payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }
            int code = conn.getResponseCode();
            java.io.InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return null;
            byte[] resp = is.readAllBytes();
            is.close();
            if (resp.length == 0) return null;
            return new org.json.JSONObject(new String(resp, java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable t) {
            System.err.println("[WV-RPC] error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return null;
        }
    }

    public static void loadUrl(WebView view, WebViewClient client, WebChromeClient chromeClient, String id, String url, String ua, Map<String, String> headers) {
        loadUrl(view, client, chromeClient, id, resolveProfileKey(view, null, url), url, ua, headers);
    }

    // R16 §06: Active WebView lifecycle hook so Main.kt cancel_request can immediately destroy WebViews.
    private static volatile java.util.function.Consumer<WebView> ACTIVE_WV_REGISTER = null;
    private static volatile java.util.function.Consumer<WebView> ACTIVE_WV_UNREGISTER = null;

    public static void setWebViewLifecycleHooks(
        java.util.function.Consumer<WebView> onRegister,
        java.util.function.Consumer<WebView> onUnregister
    ) {
        ACTIVE_WV_REGISTER = onRegister;
        ACTIVE_WV_UNREGISTER = onUnregister;
    }

    private static void notifyRegister(WebView view) {
        if (view == null) return;
        java.util.function.Consumer<WebView> hook = ACTIVE_WV_REGISTER;
        if (hook != null) {
            try { hook.accept(view); } catch (Throwable ignored) {}
        }
    }

    private static void notifyUnregister(WebView view) {
        if (view == null) return;
        java.util.function.Consumer<WebView> hook = ACTIVE_WV_UNREGISTER;
        if (hook != null) {
            try { hook.accept(view); } catch (Throwable ignored) {}
        }
    }

    public static void loadUrl(WebView view, WebViewClient client, WebChromeClient chromeClient, String id, String profileKey, String url, String ua, Map<String, String> headers) {
        notifyRegister(view);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "load_url");
        req.put("id", id);
        req.put("profileKey", resolveProfileKey(view, profileKey, url));
        req.put("url", url);
        req.put("userAgent", ua != null ? ua : "");
        if (headers != null && !headers.isEmpty()) {
            org.json.JSONObject hObj = new org.json.JSONObject();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null) {
                    hObj.put(e.getKey().trim(), e.getValue());
                }
            }
            if (hObj.length() > 0) req.put("headers", hObj);
        }
        if (view != null) {
            org.json.JSONObject ifaces = view.describeJsInterfaces();
            if (ifaces.length() > 0) req.put("jsInterfaces", ifaces);
        }
        String ck = CookieManager.getInstance().getCookie(url);
        if (ck != null && !ck.isEmpty()) req.put("cookies", ck);

        java.util.List<String> initScripts = java.util.Collections.emptyList();
        if (client != null) {
            if (view != null) view.beginCaptureInitScripts();
            try {
                client.onPageStarted(view, url, null);
            } catch (Throwable ignored) {
            } finally {
                if (view != null) initScripts = view.endCaptureInitScripts();
            }
            // Honor synthetic main-frame HTML responses returned by WebViewClient.shouldInterceptRequest
            // (e.g. streambetter /__sb_embed_wrapper) instead of fetching a remote 404 page.
            try {
                final java.util.Map<String, String> reqHdrs = headers != null ? new java.util.HashMap<>(headers) : new java.util.HashMap<>();
                WebResourceRequest mainWr = new WebResourceRequest() {
                    @Override public android.net.Uri getUrl() { return android.net.Uri.parse(url); }
                    @Override public boolean isForMainFrame() { return true; }
                    @Override public boolean isRedirect() { return false; }
                    @Override public boolean hasGesture() { return false; }
                    @Override public String getMethod() { return "GET"; }
                    @Override public Map<String, String> getRequestHeaders() { return reqHdrs; }
                };
                WebResourceResponse intercepted = client.shouldInterceptRequest(view, mainWr);
                if (intercepted == null) intercepted = client.shouldInterceptRequest(view, url);
                if (intercepted != null && intercepted.getData() != null) {
                    java.io.InputStream in = intercepted.getData();
                    java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int total = 0;
                    int n;
                    while ((n = in.read(buf)) >= 0 && total < 4 * 1024 * 1024) {
                        baos.write(buf, 0, n);
                        total += n;
                    }
                    try { in.close(); } catch (Throwable ignored) {}
                    String mime = intercepted.getMimeType() != null ? intercepted.getMimeType() : "text/html";
                    String enc = intercepted.getEncoding() != null ? intercepted.getEncoding() : "UTF-8";
                    String body = new String(baos.toByteArray(), java.nio.charset.Charset.forName(enc));
                    loadData(view, client, chromeClient, id, resolveProfileKey(view, profileKey, url), url, body, mime, enc, initScripts);
                    return;
                }
            } catch (Throwable ignored) {}
        }
        if (!initScripts.isEmpty()) {
            req.put("initScripts", new org.json.JSONArray(initScripts));
        }
        org.json.JSONObject resp = post(req);
        if (resp == null || (resp.has("error") && !resp.optBoolean("ok", true))) {
            String errMsg = resp == null ? "WebView RPC timeout or unavailable" : resp.optString("error", "WebView RPC error");
            if (client != null) {
                try { client.onReceivedError(view, -1, errMsg, url); } catch (Throwable ignored) {}
                try { client.onPageFinished(view, url); } catch (Throwable ignored) {}
            }
            return;
        }
        if (view != null) {
            view.setLastLoadChallengeState(
                resp.optBoolean("challengeDetected", false),
                resp.optBoolean("interactiveChallenge", false)
            );
            dispatchJsCalls(view, resp.optJSONArray("jsCalls"));
        }

        // Sync cookies learned by real WebView back into OkHttp DesktopCookieJar (structured preferred, legacy fallback)
        String finalUrl = resp.optString("finalUrl", url);
        syncResponseCookies(url, finalUrl, resp, true);
        // Replay intercepted subresource requests to WebViewClient.shouldInterceptRequest (e.g. animeq m3u8 / mangafire tokens!)
        replayInterceptedRequests(view, client, resp.optJSONArray("requests"));
        // Replay console messages to WebChromeClient.onConsoleMessage
        org.json.JSONArray consoleArr = resp.optJSONArray("console");
        if (consoleArr != null && chromeClient != null) {
            for (int i = 0; i < consoleArr.length(); i++) {
                org.json.JSONObject c = consoleArr.optJSONObject(i);
                if (c == null) continue;
                String msg = c.optString("message", "");
                String src = c.optString("sourceId", finalUrl);
                int line = c.optInt("line", 0);
                String lvlRaw = c.optString("level", "LOG").toUpperCase();
                ConsoleMessage.MessageLevel lvl = ConsoleMessage.MessageLevel.LOG;
                try {
                    if ("WARNING".equals(lvlRaw) || "WARN".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.WARNING;
                    else if ("ERROR".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.ERROR;
                    else if ("DEBUG".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.DEBUG;
                    else if ("TIP".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.TIP;
                } catch (Throwable ignored) {}
                try {
                    chromeClient.onConsoleMessage(new ConsoleMessage(msg, src, line, lvl));
                } catch (Throwable ignored) {}
            }
        }
        if (client != null) {
            try { client.onPageFinished(view, finalUrl); } catch (Throwable ignored) {}
        }
        if (view != null && (view.describeJsInterfaces().length() > 0 || client != null)) {
            startJsCallPoller(view, id, resolveProfileKey(view, profileKey, url));
        }
    }

    public static void loadData(WebView view, WebViewClient client, String id, String baseUrl, String data, String mime, String encoding) {
        loadData(view, client, id, resolveProfileKey(view, null, baseUrl), baseUrl, data, mime, encoding);
    }

    public static void loadData(WebView view, WebViewClient client, String id, String profileKey, String baseUrl, String data, String mime, String encoding) {
        loadData(view, client, null, id, profileKey, baseUrl, data, mime, encoding);
    }

    public static void loadData(WebView view, WebViewClient client, WebChromeClient chromeClient, String id, String profileKey, String baseUrl, String data, String mime, String encoding) {
        loadData(view, client, chromeClient, id, profileKey, baseUrl, data, mime, encoding, java.util.Collections.emptyList());
    }

    public static void loadData(WebView view, WebViewClient client, WebChromeClient chromeClient, String id, String profileKey, String baseUrl, String data, String mime, String encoding, java.util.List<String> initScripts) {
        notifyRegister(view);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "load_data");
        req.put("id", id);
        req.put("profileKey", resolveProfileKey(view, profileKey, baseUrl));
        req.put("baseUrl", baseUrl != null ? baseUrl : "about:blank");
        req.put("data", data != null ? data : "");
        req.put("mimeType", mime != null ? mime : "text/html");
        req.put("encoding", encoding != null ? encoding : "UTF-8");
        if (initScripts != null && !initScripts.isEmpty()) {
            req.put("initScripts", new org.json.JSONArray(initScripts));
        }
        if (view != null) {
            org.json.JSONObject ifaces = view.describeJsInterfaces();
            if (ifaces.length() > 0) req.put("jsInterfaces", ifaces);
            if (view.getSettings().isUserAgentExplicitlySet()) {
                String ua = view.getSettings().getUserAgentString();
                if (ua != null && !ua.trim().isEmpty()) req.put("userAgent", ua);
            }
        }
        String ck = baseUrl != null ? CookieManager.getInstance().getCookie(baseUrl) : null;
        if (ck != null && !ck.isEmpty()) req.put("cookies", ck);
        org.json.JSONObject resp = post(req);
        String safeBase = baseUrl != null ? baseUrl : "about:blank";
        if (resp == null || (resp.has("error") && !resp.optBoolean("ok", true))) {
            String errMsg = resp == null ? "WebView RPC timeout or unavailable" : resp.optString("error", "WebView RPC error");
            if (client != null) {
                try { client.onReceivedError(view, -1, errMsg, safeBase); } catch (Throwable ignored) {}
                try { client.onPageFinished(view, safeBase); } catch (Throwable ignored) {}
            }
            return;
        }
        if (baseUrl != null && !baseUrl.trim().isEmpty()) {
            syncResponseCookies(baseUrl, resp.optString("finalUrl", baseUrl), resp, false);
        }
        if (view != null) {
            dispatchJsCalls(view, resp.optJSONArray("jsCalls"));
            replayInterceptedRequests(view, client, resp.optJSONArray("requests"));
            org.json.JSONArray consoleArr = resp.optJSONArray("console");
            if (consoleArr != null && chromeClient != null) {
                for (int i = 0; i < consoleArr.length(); i++) {
                    org.json.JSONObject c = consoleArr.optJSONObject(i);
                    if (c == null) continue;
                    String msg = c.optString("message", "");
                    String src = c.optString("sourceId", baseUrl != null ? baseUrl : "about:blank");
                    int line = c.optInt("line", 0);
                    String lvlRaw = c.optString("level", "LOG").toUpperCase();
                    ConsoleMessage.MessageLevel lvl = ConsoleMessage.MessageLevel.LOG;
                    try {
                        if ("WARNING".equals(lvlRaw) || "WARN".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.WARNING;
                        else if ("ERROR".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.ERROR;
                        else if ("DEBUG".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.DEBUG;
                        else if ("TIP".equals(lvlRaw)) lvl = ConsoleMessage.MessageLevel.TIP;
                    } catch (Throwable ignored) {}
                    try {
                        chromeClient.onConsoleMessage(new ConsoleMessage(msg, src, line, lvl));
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (client != null) {
            try { client.onPageFinished(view, baseUrl != null ? baseUrl : "about:blank"); } catch (Throwable ignored) {}
        }
        if (view != null && (view.describeJsInterfaces().length() > 0 || client != null)) {
            startJsCallPoller(view, id, resolveProfileKey(view, profileKey, baseUrl));
        }
    }

    public static void dispatchJsCalls(WebView view, org.json.JSONArray jsCalls) {
        if (view == null || jsCalls == null || jsCalls.length() == 0) return;
        Map<String, Object> ifaces = view.getJsInterfaces();
        if (ifaces == null || ifaces.isEmpty()) return;
        for (int i = 0; i < jsCalls.length(); i++) {
            org.json.JSONObject call = jsCalls.optJSONObject(i);
            if (call == null) continue;
            String ifaceName = call.optString("iface", "");
            String methodName = call.optString("method", "");
            if (ifaceName.isEmpty() || methodName.isEmpty()) continue;
            Object target = ifaces.get(ifaceName);
            if (target == null) continue;
            org.json.JSONArray rawArgs = call.optJSONArray("args");
            int argc = rawArgs != null ? rawArgs.length() : 0;
            for (java.lang.reflect.Method m : target.getClass().getMethods()) {
                if (!m.getName().equals(methodName) || m.getParameterCount() != argc) continue;
                try {
                    Class<?>[] pts = m.getParameterTypes();
                    Object[] coerced = new Object[argc];
                    boolean ok = true;
                    for (int j = 0; j < argc; j++) {
                        Object v = rawArgs.isNull(j) ? null : rawArgs.opt(j);
                        Class<?> pt = pts[j];
                        if (v == null) {
                            if (pt.isPrimitive()) { ok = false; break; }
                            coerced[j] = null;
                        } else if (pt == String.class) {
                            coerced[j] = String.valueOf(v);
                        } else if (pt == int.class || pt == Integer.class) {
                            coerced[j] = (v instanceof Number) ? ((Number) v).intValue() : Integer.parseInt(String.valueOf(v));
                        } else if (pt == long.class || pt == Long.class) {
                            coerced[j] = (v instanceof Number) ? ((Number) v).longValue() : Long.parseLong(String.valueOf(v));
                        } else if (pt == boolean.class || pt == Boolean.class) {
                            coerced[j] = (v instanceof Boolean) ? v : Boolean.parseBoolean(String.valueOf(v));
                        } else if (pt == double.class || pt == Double.class) {
                            coerced[j] = (v instanceof Number) ? ((Number) v).doubleValue() : Double.parseDouble(String.valueOf(v));
                        } else if (pt == float.class || pt == Float.class) {
                            coerced[j] = (v instanceof Number) ? ((Number) v).floatValue() : Float.parseFloat(String.valueOf(v));
                        } else if (pt.isAssignableFrom(v.getClass())) {
                            coerced[j] = v;
                        } else {
                            coerced[j] = String.valueOf(v);
                        }
                    }
                    if (!ok) continue;
                    m.setAccessible(true);
                    m.invoke(target, coerced);
                    break;
                } catch (Throwable ignored) {}
            }
        }
    }

    public static String evalJs(String id, String script) {
        return evalJs(null, id, script);
    }

    private static void replayInterceptedRequests(WebView view, WebViewClient client, org.json.JSONArray intercepted) {
        if (intercepted == null || client == null) return;
        for (int i = 0; i < intercepted.length(); i++) {
            org.json.JSONObject r = intercepted.optJSONObject(i);
            if (r == null) continue;
            final String rUrl = r.optString("url", "");
            final String rMethod = r.optString("method", "GET");
            final boolean rMain = r.optBoolean("mainFrame", false);
            if (rUrl.isEmpty()) continue;
            final java.util.Map<String, String> rHeaders = new java.util.HashMap<>();
            org.json.JSONObject ho = r.optJSONObject("headers");
            if (ho != null) {
                for (String k : ho.keySet()) rHeaders.put(k, ho.optString(k, ""));
            }
            WebResourceRequest wr = new WebResourceRequest() {
                @Override public android.net.Uri getUrl() { return android.net.Uri.parse(rUrl); }
                @Override public boolean isForMainFrame() { return rMain; }
                @Override public boolean isRedirect() { return false; }
                @Override public boolean hasGesture() { return false; }
                @Override public String getMethod() { return rMethod; }
                @Override public Map<String, String> getRequestHeaders() { return rHeaders; }
            };
            try { client.shouldInterceptRequest(view, wr); } catch (Throwable ignored) {}
            try { client.shouldInterceptRequest(view, rUrl); } catch (Throwable ignored) {}
        }
    }

    public static String evalJs(WebView view, String id, String script) {
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "eval_js");
        req.put("id", id);
        String pk = resolveProfileKey(view, null, view != null ? view.getUrl() : null);
        if (!"default".equals(pk)) req.put("profileKey", pk);
        req.put("script", script != null ? script : "");
        if (view != null) {
            org.json.JSONObject ifaces = view.describeJsInterfaces();
            if (ifaces.length() > 0) req.put("jsInterfaces", ifaces);
        }
        org.json.JSONObject resp = post(req);
        if (resp == null) return "null";
        if (view != null) {
            dispatchJsCalls(view, resp.optJSONArray("jsCalls"));
            replayInterceptedRequests(view, view.getClient(), resp.optJSONArray("requests"));
            if (view.describeJsInterfaces().length() > 0) {
                startJsCallPoller(view, id, pk);
            }
        }
        return resp.optString("value", "null");
    }

    private static void extendJsCallPoller(WebView view, String id, String profileKey, long durationMs) {
        if (!isAvailable() || view == null || id == null || id.isEmpty()) return;
        long nextDeadline = System.currentTimeMillis() + durationMs;
        java.util.concurrent.atomic.AtomicLong dl = POLLER_DEADLINES.computeIfAbsent(
            id, k -> new java.util.concurrent.atomic.AtomicLong(nextDeadline)
        );
        dl.updateAndGet(cur -> Math.max(cur, nextDeadline));
        java.util.concurrent.atomic.AtomicBoolean running = ACTIVE_POLLERS.get(id);
        if (running == null || !running.get()) {
            startJsCallPoller(view, id, profileKey);
        }
    }

    private static void startJsCallPoller(WebView view, String id, String profileKey) {
        if (!isAvailable() || view == null || id == null || id.isEmpty()) return;
        long initialMs = view.isInteractiveVisible()
            ? INTERACTIVE_TIMEOUT_MS
            : (view.describeJsInterfaces().length() > 0 ? DEFAULT_JS_POLLER_MS : DEFAULT_PASSIVE_POLLER_MS);
        long initialDeadline = System.currentTimeMillis() + initialMs;
        java.util.concurrent.atomic.AtomicLong deadline = POLLER_DEADLINES.computeIfAbsent(
            id, k -> new java.util.concurrent.atomic.AtomicLong(initialDeadline)
        );
        deadline.updateAndGet(cur -> Math.max(cur, initialDeadline));
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicBoolean prev = ACTIVE_POLLERS.put(id, running);
        if (prev != null) prev.set(false);
        Thread t = new Thread(() -> {
            try {
                int quietAfterHit = 0;
                boolean sawCall = false;
                while (running.get() && !view.isDestroyed() && !Thread.currentThread().isInterrupted() && System.currentTimeMillis() < deadline.get()) {
                    long sleepMs = view.isInteractiveVisible() ? 350L : 150L;
                    try { Thread.sleep(sleepMs); } catch (InterruptedException ie) { break; }
                    if (!running.get() || view.isDestroyed()) break;
                    org.json.JSONObject req = new org.json.JSONObject();
                    req.put("op", "poll_js_calls");
                    req.put("id", id);
                    if (profileKey != null && !profileKey.trim().isEmpty() && !"default".equals(profileKey)) {
                        req.put("profileKey", profileKey.trim());
                    }
                    boolean interactive = view.isInteractiveVisible();
                    if (interactive) {
                        req.put("includeCookies", true);
                    }
                    org.json.JSONObject resp = post(req);
                    if (resp == null || resp.has("error")) break;
                    if (resp.optBoolean("userClosed", false)) {
                        view.notifyInteractiveWindowClosed();
                        break;
                    }
                    if (interactive && view.getUrl() != null && !view.getUrl().trim().isEmpty()) {
                        syncResponseCookies(view.getUrl(), resp.optString("finalUrl", view.getUrl()), resp, false);
                    }
                    org.json.JSONArray calls = resp.optJSONArray("jsCalls");
                    org.json.JSONArray reqs = resp.optJSONArray("requests");
                    boolean hasCalls = calls != null && calls.length() > 0;
                    boolean hasReqs = reqs != null && reqs.length() > 0;
                    if (hasCalls) dispatchJsCalls(view, calls);
                    if (hasReqs) replayInterceptedRequests(view, view.getClient(), reqs);
                    if (view.isInteractiveVisible()) {
                        // Never stop early while the user is interacting with a visible verification dialog.
                        quietAfterHit = 0;
                        sawCall = sawCall || hasCalls || hasReqs;
                        continue;
                    }
                    if (hasCalls || hasReqs) {
                        sawCall = true;
                        quietAfterHit = 0;
                    } else if (sawCall && view.describeJsInterfaces().length() > 0) {
                        // Wait generously after intermediate events (e.g. postMessage('show') / 'hide')
                        // so a delayed token callback still reaches the extension cleanly.
                        if (++quietAfterHit >= 100) break;
                    } else if (sawCall && ++quietAfterHit >= 3) {
                        break;
                    } else if (!sawCall && view.describeJsInterfaces().length() == 0 && ++quietAfterHit >= 8) {
                        break;
                    }
                }
            } finally {
                ACTIVE_POLLERS.remove(id, running);
                POLLER_DEADLINES.remove(id, deadline);
            }
        }, "nox-wv-poll-" + id);
        t.setDaemon(true);
        t.start();
    }

    private static void stopJsCallPoller(String id) {
        if (id == null) return;
        java.util.concurrent.atomic.AtomicBoolean running = ACTIVE_POLLERS.remove(id);
        POLLER_DEADLINES.remove(id);
        if (running != null) running.set(false);
    }

    public static void stop(String id) {
        stop(id, null);
    }

    public static void stop(String id, String profileKey) {
        stopJsCallPoller(id);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "stop");
        req.put("id", id);
        if (profileKey != null && !profileKey.trim().isEmpty() && !"default".equals(profileKey)) {
            req.put("profileKey", profileKey.trim());
        }
        post(req);
    }

    public static void destroy(String id) {
        destroy(id, null);
    }

    public static void destroy(String id, String profileKey) {
        stopJsCallPoller(id);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "destroy");
        req.put("id", id);
        if (profileKey != null && !profileKey.trim().isEmpty() && !"default".equals(profileKey)) {
            req.put("profileKey", profileKey.trim());
        }
        post(req);
    }

    /**
     * Sends a destroy request asynchronously without waiting on `wvRespId`, safe from
     * `cancel_request` on the stdin reader thread and during shutdown.
     */
    public static void destroyFireAndForget(String id, String profileKey) {
        stopJsCallPoller(id);
        java.util.function.Consumer<String> sender = STDIO_SENDER;
        if (sender == null) return;
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("op", "destroy");
        req.put("id", id);
        if (profileKey != null && !profileKey.trim().isEmpty() && !"default".equals(profileKey)) {
            req.put("profileKey", profileKey.trim());
        }
        try {
            org.json.JSONObject env = new org.json.JSONObject();
            env.put("wvReqId", "wv-ff-" + STDIO_SEQ.incrementAndGet());
            env.put("wvRpc", req);
            sender.accept(env.toString());
        } catch (Throwable ignored) {}
    }

    public static void unregisterView(WebView view) {
        notifyUnregister(view);
    }
}
