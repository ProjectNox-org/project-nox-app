package org.projectnox.desktop.bridge

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.DialogInterface
import android.graphics.Point
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewRpcBridge
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class R27CompatibilityRegressionTest {

    @Test
    fun `application immediately delivers active foreground activity to lifecycle callbacks`() {
        val dir = Files.createTempDirectory("r27_1_app_").toFile()
        try {
            val app = Application(dir)
            val seen = AtomicReference<Activity?>(null)
            val cb = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityResumed(activity: Activity) { seen.set(activity) }
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle?) {}
                override fun onActivityDestroyed(activity: Activity) {}
            }
            app.registerActivityLifecycleCallbacks(cb)
            val act = seen.get()
            assertNotNull(act)
            assertFalse(act.isFinishing)
            assertFalse(act.isDestroyed)
            assertEquals(app, act.application)
            assertEquals(1, app.lifecycleCallbackCount)
            app.unregisterActivityLifecycleCallbacks(cb)
            assertEquals(0, app.lifecycleCallbackCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `dialog and window flags promote and hide interactive webview cleanly`() {
        val ops = CopyOnWriteArrayList<JSONObject>()
        val server = startStubRpcServer { req ->
            ops.add(req)
            JSONObject().put("ok", true).put("visible", req.optBoolean("visible", false))
        }
        val prevUrl = System.getProperty("nox.wv.rpc.url")
        val prevTok = System.getProperty("nox.wv.rpc.token")
        val prevNoInt = System.getProperty("nox.wv.no.interactive")
        try {
            System.setProperty("nox.wv.rpc.url", "http://127.0.0.1:${server.address.port}/wv-rpc")
            System.setProperty("nox.wv.rpc.token", "tok")
            System.clearProperty("nox.wv.no.interactive")

            val wv = WebView(null)
            val dialog = Dialog(Application(), 0)
            val cancelCount = AtomicInteger(0)
            val dismissCount = AtomicInteger(0)
            dialog.setOnCancelListener(DialogInterface.OnCancelListener { cancelCount.incrementAndGet() })
            dialog.setOnDismissListener(DialogInterface.OnDismissListener { dismissCount.incrementAndGet() })
            dialog.setContentView(wv)

            // Match KeiyoushiWebView hidden init: FLAG_NOT_FOCUSABLE|FLAG_NOT_TOUCHABLE (24) + alpha=0.0f
            val win = dialog.window!!
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.addFlags(24)
            val attrs = win.attributes
            attrs.alpha = 0f
            win.attributes = attrs
            dialog.show()
            assertFalse(win.isInteractiveVisible)
            assertTrue(ops.none { it.optString("op") == "set_visible" && it.optBoolean("visible") })

            // Match KeiyoushiWebView 'show': clearFlags(24) + alpha=1.0f
            win.clearFlags(24)
            attrs.alpha = 1f
            win.attributes = attrs
            assertTrue(win.isInteractiveVisible)
            assertTrue(ops.any { it.optString("op") == "set_visible" && it.optBoolean("visible") })

            // cancel() fires onCancel once and onDismiss once, and hides the window
            dialog.cancel()
            dialog.cancel()
            assertEquals(1, cancelCount.get())
            assertEquals(1, dismissCount.get())
            assertFalse(dialog.isShowing)
            assertTrue(ops.any { it.optString("op") == "set_visible" && !it.optBoolean("visible") })

            // Verify Point shim constructors & equality
            val p = Point(10, 20)
            p.set(30, 40)
            assertEquals(Point(30, 40), p)
            assertEquals(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, 8)
            assertEquals(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, 16)
        } finally {
            restoreProp("nox.wv.rpc.url", prevUrl)
            restoreProp("nox.wv.rpc.token", prevTok)
            restoreProp("nox.wv.no.interactive", prevNoInt)
            server.stop(0)
        }
    }

    @Test
    fun `js call poller survives interactive show and delivers delayed token then honors user close`() {
        val pollCount = AtomicInteger(0)
        val tokenReceived = AtomicReference<String?>(null)
        val tokenLatch = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)

        val server = startStubRpcServer { req ->
            when (req.optString("op")) {
                "load_data" -> JSONObject()
                    .put("ok", true)
                    .put("finalUrl", "https://example.test/")
                    .put("jsCalls", JSONArray().put(
                        JSONObject().put("iface", "turnstileBridge").put("method", "postMessage").put("args", JSONArray().put("show"))
                    ))
                "set_visible" -> JSONObject().put("ok", true).put("visible", req.optBoolean("visible"))
                "poll_js_calls" -> {
                    val n = pollCount.incrementAndGet()
                    when {
                        n == 5 -> JSONObject().put("jsCalls", JSONArray().put(
                            JSONObject().put("iface", "turnstileBridge").put("method", "postMessage").put("args", JSONArray().put("token:abc-delayed"))
                        ))
                        n >= 8 -> JSONObject().put("userClosed", true).put("jsCalls", JSONArray())
                        else -> JSONObject().put("jsCalls", JSONArray())
                    }
                }
                else -> JSONObject().put("ok", true)
            }
        }
        val prevUrl = System.getProperty("nox.wv.rpc.url")
        val prevTok = System.getProperty("nox.wv.rpc.token")
        val prevNoInt = System.getProperty("nox.wv.no.interactive")
        try {
            System.setProperty("nox.wv.rpc.url", "http://127.0.0.1:${server.address.port}/wv-rpc")
            System.setProperty("nox.wv.rpc.token", "tok")
            System.clearProperty("nox.wv.no.interactive")

            val wv = WebView(null)
            wv.setOnInteractiveClosed { closedLatch.countDown() }
            wv.addJavascriptInterface(object {
                fun postMessage(msg: String) {
                    if (msg.startsWith("token:")) {
                        tokenReceived.set(msg.removePrefix("token:"))
                        tokenLatch.countDown()
                    }
                }
            }, "turnstileBridge")

            wv.loadDataWithBaseURL("https://example.test/", "<html><body></body></html>", "text/html", "UTF-8", null)
            assertTrue(WebViewRpcBridge.setInteractiveVisible(wv, true, "Verify"))
            assertTrue(tokenLatch.await(8, TimeUnit.SECONDS), "Delayed token must be delivered while interactive")
            assertEquals("abc-delayed", tokenReceived.get())
            assertTrue(closedLatch.await(8, TimeUnit.SECONDS), "userClosed must trigger interactive closed callback")
            wv.destroy()
        } finally {
            restoreProp("nox.wv.rpc.url", prevUrl)
            restoreProp("nox.wv.rpc.token", prevTok)
            restoreProp("nox.wv.no.interactive", prevNoInt)
            server.stop(0)
        }
    }

    @Test
    fun `linux websettings does not advertise spoofed android chrome ua by default`() {
        val prevNative = WebSettings.getNativeHostUserAgent()
        try {
            val os = System.getProperty("os.name", "").lowercase()
            val settings = WebSettings()
            if (os.contains("linux") && prevNative == null) {
                assertFalse(settings.userAgentString.contains("Chrome/"), "Default Linux WebKit UA must not contain Chrome/<major>")
                assertFalse(settings.isUserAgentExplicitlySet)
            }
            settings.userAgentString = "CustomAgent/1.0"
            assertTrue(settings.isUserAgentExplicitlySet)
            assertEquals("CustomAgent/1.0", settings.userAgentString)
        } finally {
            if (prevNative != null) WebSettings.setNativeHostUserAgent(prevNative)
        }
    }

    @Test
    fun `classifyBridgeError categorizes captcha cancelled and failed accurately`() {
        val (cancelCode, cancelMsg) = classifyBridgeError(Exception("Captcha cancelled"))
        assertEquals("CANCELLED", cancelCode)
        assertTrue(cancelMsg.contains("cancelada", ignoreCase = true))

        val (cfCode, cfMsg) = classifyBridgeError(Exception("Captcha Failed! Challenge not solved (code: 600010)"))
        assertEquals("SOURCE_CLOUDFLARE_INTERACTIVE", cfCode)
        assertTrue(cfMsg.contains("600010"))
    }

    @Test
    fun `desktop cookie jar repairs legacy hostOnly cf_clearance and preserves __Host- cookies`() {
        val tmpDir = Files.createTempDirectory("r27_1_jar_").toFile()
        val cookieFile = File(tmpDir, "cookies.json")
        try {
            val legacy = JSONObject()
                .put("cookies", JSONArray()
                    .put(JSONObject()
                        .put("name", "cf_clearance")
                        .put("value", "test-cf-val")
                        .put("domain", "apenasmaisumyaoi.com")
                        .put("hostOnly", true)
                        .put("path", "/")
                        .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                        .put("secure", true)
                        .put("httpOnly", true))
                    .put(JSONObject()
                        .put("name", "__Host-tl_reader")
                        .put("value", "test-tl-val")
                        .put("domain", "toonlivre.net")
                        .put("hostOnly", true)
                        .put("path", "/")
                        .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                        .put("secure", true)
                        .put("httpOnly", true)))
                .put("agents", JSONObject()
                    .put("www.apenasmaisumyaoi.com", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15"))
            cookieFile.writeText(legacy.toString(), StandardCharsets.UTF_8)

            eu.kanade.tachiyomi.network.DesktopCookieJar.init(cookieFile)

            assertTrue(eu.kanade.tachiyomi.network.DesktopCookieJar.getCookieHeader("https://apenasmaisumyaoi.com/manga/").contains("cf_clearance=test-cf-val"))
            assertTrue(eu.kanade.tachiyomi.network.DesktopCookieJar.getCookieHeader("https://www.apenasmaisumyaoi.com/manga/").contains("cf_clearance=test-cf-val"))
            assertTrue(eu.kanade.tachiyomi.network.DesktopCookieJar.getCookieHeader("https://toonlivre.net/api/reader").contains("__Host-tl_reader=test-tl-val"))
            assertFalse(eu.kanade.tachiyomi.network.DesktopCookieJar.getCookieHeader("https://www.toonlivre.net/api/reader").contains("__Host-tl_reader="))
            assertEquals(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15",
                eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent("apenasmaisumyaoi.com"),
            )

            val repairedJson = cookieFile.readText(StandardCharsets.UTF_8)
            val repairedArr = JSONObject(repairedJson).getJSONArray("cookies")
            var cfRepaired = false
            var hostPreserved = false
            for (i in 0 until repairedArr.length()) {
                val c = repairedArr.getJSONObject(i)
                if (c.getString("name") == "cf_clearance") cfRepaired = !c.getBoolean("hostOnly")
                if (c.getString("name") == "__Host-tl_reader") hostPreserved = c.getBoolean("hostOnly") && c.getBoolean("secure")
            }
            assertTrue(cfRepaired, "Legacy cf_clearance must be auto-repaired to hostOnly=false")
            assertTrue(hostPreserved, "__Host- cookie must remain hostOnly=true and secure=true")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `looksLikeCloudflareChallenge ignores json api 403 and catches real cf html`() {
        val req = okhttp3.Request.Builder().url("https://toonlivre.net/api/reader/chapter/access").build()
        val json403 = okhttp3.Response.Builder()
            .request(req)
            .protocol(okhttp3.Protocol.HTTP_2)
            .code(403)
            .message("Forbidden")
            .header("Server", "cloudflare")
            .header("Content-Type", "application/json; charset=utf-8")
            .body(okhttp3.ResponseBody.create(null, """{"error":"Reader verification required","requiresTurnstile":true}"""))
            .build()
        assertFalse(eu.kanade.tachiyomi.network.CloudflareInterceptor.looksLikeCloudflareChallenge(json403))

        val cfHtml403 = okhttp3.Response.Builder()
            .request(req)
            .protocol(okhttp3.Protocol.HTTP_2)
            .code(403)
            .message("Forbidden")
            .header("Server", "cloudflare")
            .header("Content-Type", "text/html; charset=UTF-8")
            .body(okhttp3.ResponseBody.create(null, "<html><title>Just a moment...</title></html>"))
            .build()
        assertTrue(eu.kanade.tachiyomi.network.CloudflareInterceptor.looksLikeCloudflareChallenge(cfHtml403))

        val mitigated = okhttp3.Response.Builder()
            .request(req)
            .protocol(okhttp3.Protocol.HTTP_2)
            .code(403)
            .message("Forbidden")
            .header("cf-mitigated", "challenge")
            .body(okhttp3.ResponseBody.create(null, "{}"))
            .build()
        assertTrue(eu.kanade.tachiyomi.network.CloudflareInterceptor.looksLikeCloudflareChallenge(mitigated))
    }

    @Test
    fun `cloudflare interceptor detects pt-br interactive markers and skips media assets`() {
        assertTrue(eu.kanade.tachiyomi.network.CloudflareInterceptor.hasInteractiveChallenge("<html><title>Um momento…</title><div>Confirme que você é humano</div></html>"))
        assertTrue(eu.kanade.tachiyomi.network.CloudflareInterceptor.hasInteractiveChallenge("<div id=\"challenge-stage\"></div>"))
        assertFalse(eu.kanade.tachiyomi.network.CloudflareInterceptor.hasInteractiveChallenge("<html><title>Catalog</title><div class=\"manga\">Item</div></html>"))

        val imgReq = okhttp3.Request.Builder()
            .url("https://www.apenasmaisumyaoi.com/wp-content/uploads/2023/06/cover.png")
            .header("Accept", "image/webp,*/*")
            .build()
        assertTrue(eu.kanade.tachiyomi.network.CloudflareInterceptor.isNonNavigableMediaOrAsset(imgReq))

        val pageReq = okhttp3.Request.Builder()
            .url("https://www.apenasmaisumyaoi.com/manga/?m_orderby=views")
            .header("Accept", "text/html")
            .build()
        assertFalse(eu.kanade.tachiyomi.network.CloudflareInterceptor.isNonNavigableMediaOrAsset(pageReq))
    }

    @Test
    fun `desktop cookie jar serves paired webkit ua for apex and www cover hosts`() {
        val ua = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/60.5 Safari/605.1.15"
        eu.kanade.tachiyomi.network.DesktopCookieJar.setUserAgent("apenasmaisumyaoi.com", ua)
        assertEquals(ua, eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent("www.apenasmaisumyaoi.com"))
        assertEquals(ua, eu.kanade.tachiyomi.network.DesktopCookieJar.getUserAgent("apenasmaisumyaoi.com"))
    }

    private fun startStubRpcServer(handler: (JSONObject) -> JSONObject): HttpServer {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/wv-rpc") { ex ->
            val raw = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val req = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            val resp = handler(req).toString().toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        srv.start()
        return srv
    }

    private fun restoreProp(key: String, prev: String?) {
        if (prev == null) System.clearProperty(key) else System.setProperty(key, prev)
    }
}
