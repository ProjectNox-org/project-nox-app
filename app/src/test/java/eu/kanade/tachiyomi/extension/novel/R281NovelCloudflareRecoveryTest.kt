package eu.kanade.tachiyomi.extension.novel

import eu.kanade.tachiyomi.extension.novel.runtime.NovelNativeApi
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class R281NovelCloudflareRecoveryTest {

    private class CloudflareBypassException(message: String) : IOException(message)

    @Test
    fun `isChallengeResponse detects 403 and 503 challenge headers and body markers`() {
        assertTrue(NovelNativeApi.isChallengeResponse(403, mapOf("CF-Mitigated" to "challenge"), ""))
        assertTrue(NovelNativeApi.isChallengeResponse(503, mapOf("x-antibot" to "challenge"), ""))
        assertTrue(NovelNativeApi.isChallengeResponse(403, emptyMap(), "<div class='cf-turnstile'></div>"))
        assertTrue(NovelNativeApi.isChallengeResponse(403, emptyMap(), "<title>Just a moment...</title>"))
        assertTrue(NovelNativeApi.isChallengeResponse(503, emptyMap(), "Só um instante"))
        assertTrue(NovelNativeApi.isChallengeResponse(403, emptyMap(), "<form id='ddp-desafio-form'></form>"))
        assertTrue(NovelNativeApi.isChallengeResponse(403, emptyMap(), "/cdn-cgi/challenge-platform/"))

        assertFalse(NovelNativeApi.isChallengeResponse(200, mapOf("cf-mitigated" to "challenge"), "Just a moment"))
        assertFalse(NovelNativeApi.isChallengeResponse(404, emptyMap(), "Not Found"))
        assertFalse(NovelNativeApi.isChallengeResponse(500, emptyMap(), "Internal Server Error"))
    }

    @Test
    fun `classifyFetchException returns 403 challenge metadata for cloudflare causes`() {
        val url = "https://example.org/novel/ch-1"
        val cfEx = CloudflareBypassException("Bypass failed")
        val wrapped = RuntimeException("wrapper", cfEx)
        val res = NovelNativeApi.classifyFetchException(wrapped, url)
        assertEquals(403, res["status"]?.jsonPrimitive?.int)
        assertEquals("Cloudflare verification required", res["statusText"]?.jsonPrimitive?.content)
        val headers = res["headers"]?.jsonObject
        assertEquals("challenge", headers?.get("x-antibot")?.jsonPrimitive?.content)
        assertEquals("challenge", headers?.get("cf-mitigated")?.jsonPrimitive?.content)

        val msgRes = NovelNativeApi.classifyFetchException(IOException("cf-mitigated turnstile challenge"), url)
        assertEquals(403, msgRes["status"]?.jsonPrimitive?.int)

        val netRes = NovelNativeApi.classifyFetchException(IOException("Connection reset by peer"), url)
        assertEquals(0, netRes["status"]?.jsonPrimitive?.int)
        assertTrue(netRes["headers"]?.jsonObject?.isEmpty() == true)
    }

    @Test
    fun `resolveAbsoluteChallengeUrl resolves relative protocol-relative and absolute urls`() {
        assertEquals(
            "https://novel.example/ch/1",
            resolveAbsoluteChallengeUrl("https://novel.example", "/ch/1"),
        )
        assertEquals(
            "https://cdn.example/check",
            resolveAbsoluteChallengeUrl("https://novel.example", "//cdn.example/check"),
        )
        assertEquals(
            "https://other.example/cap",
            resolveAbsoluteChallengeUrl("https://novel.example", "https://other.example/cap"),
        )
        assertEquals(
            "https://novel.example",
            resolveAbsoluteChallengeUrl("https://novel.example", "   "),
        )
    }

    @Test
    fun `isWebViewChallengeError detects challenge errors without flagging generic timeouts`() {
        assertTrue(isWebViewChallengeError("Cloudflare verification required"))
        assertTrue(isWebViewChallengeError("x-antibot: challenge"))
        assertTrue(isWebViewChallengeError("Please open in WebView"))
        assertTrue(isWebViewChallengeError("HTTP 403 challenge"))
        assertTrue(isWebViewChallengeError("503 anti-bot active"))
        assertTrue(isWebViewChallengeError("ddp-desafio-form detected"))
        assertTrue(isWebViewChallengeError("Só um instante"))
        assertTrue(isWebViewChallengeError("Just a moment"))

        assertFalse(isWebViewChallengeError(null))
        assertFalse(isWebViewChallengeError(""))
        assertFalse(isWebViewChallengeError("SocketTimeoutException: timeout"))
        assertFalse(isWebViewChallengeError("Could not reach site (0)"))
        assertFalse(isWebViewChallengeError("HTTP 500 Internal Server Error"))
    }

    @Test
    fun `NovelWebViewChallengeException preserves message and challengeUrl`() {
        val ex = NovelWebViewChallengeException("Verify in WebView", "https://novel.example/ch/1")
        assertTrue(ex is IOException)
        assertEquals("Verify in WebView", ex.message)
        assertEquals("https://novel.example/ch/1", ex.challengeUrl)
    }

    @Test
    fun `fetch GET fallback via WebViewFetcher returns 200 HTML when OkHttp throws CloudflareBypassException`() {
        val url = "https://blnovels.example/cap-47"
        val failingClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { throw CloudflareBypassException("Falha ao contornar o Cloudflare") }
            .build()
        var wvCalls = 0
        val api = NovelNativeApi(
            pluginId = "blnovels",
            client = failingClient,
            webViewFetcher = NovelNativeApi.WebViewFetcher { req ->
                wvCalls++
                assertEquals("GET", req.method)
                assertEquals(url, req.url)
                """{"status":200,"statusText":"OK","url":"$url","body":"<p>Dong Zheng virou uma página.</p>","headers":{"content-type":"text/html"}}"""
            },
        )
        val raw = api.fetch(url, null)
        assertEquals(1, wvCalls)
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(raw).jsonObject
        assertEquals(200, obj["status"]?.jsonPrimitive?.int)
        assertTrue(obj["body"]?.jsonPrimitive?.content.orEmpty().contains("Dong Zheng"))
    }

    @Test
    fun `fetch GET fallback via WebViewFetcher preserves 403 challenge when WebView still hits Turnstile`() {
        val url = "https://drivedepobre.example/livro"
        val failingClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { throw CloudflareBypassException("Falha ao contornar o Cloudflare") }
            .build()
        var wvCalls = 0
        val api = NovelNativeApi(
            pluginId = "drivedepobre",
            client = failingClient,
            webViewFetcher = NovelNativeApi.WebViewFetcher {
                wvCalls++
                """{"status":403,"statusText":"Challenge","url":"$url","body":"<div class='cf-turnstile'></div>","headers":{"x-antibot":"challenge","cf-mitigated":"challenge"}}"""
            },
        )
        val raw = api.fetch(url, null)
        assertEquals(1, wvCalls)
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(raw).jsonObject
        assertEquals(403, obj["status"]?.jsonPrimitive?.int)
        assertEquals("challenge", obj["headers"]?.jsonObject?.get("x-antibot")?.jsonPrimitive?.content)
        assertEquals("challenge", obj["headers"]?.jsonObject?.get("cf-mitigated")?.jsonPrimitive?.content)
    }
}
