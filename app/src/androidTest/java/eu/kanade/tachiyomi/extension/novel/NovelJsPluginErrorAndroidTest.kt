package eu.kanade.tachiyomi.extension.novel

import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class NovelJsPluginErrorAndroidTest {

    private fun fakeNativeApi(capturedUrls: MutableList<String>): NovelJsRuntime.NativeApi {
        return Proxy.newProxyInstance(
            NovelJsRuntime.NativeApi::class.java.classLoader,
            arrayOf(NovelJsRuntime.NativeApi::class.java),
        ) { _, method, args ->
            when (method.name) {
                "fetch" -> {
                    val url = args?.firstOrNull()?.toString().orEmpty()
                    capturedUrls += url
                    """{"status":200,"ok":true,"url":"$url","body":"<html><body>ok</body></html>","headers":{}}"""
                }
                "resolveUrl" -> args?.firstOrNull()?.toString().orEmpty()
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> false
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> 0
                    Double::class.javaPrimitiveType, java.lang.Double::class.java -> 0.0
                    String::class.java -> ""
                    else -> null
                }
            }
        } as NovelJsRuntime.NativeApi
    }

    @Test
    fun quickJsResolvesPluginErrorAliasesHelpersAndAllNovelPattern() {
        val fetchedUrls = mutableListOf<String>()
        NovelJsRuntime("test-allnovel-compat", fakeNativeApi(fetchedUrls)).use { runtime ->
            val result = runtime.evaluate(
                listOf(
                    "(function() {",
                    "  var pe1 = require('@libs/pluginError');",
                    "  var pe2 = require('@/lib/pluginError');",
                    "  var pe3 = require('@/libs/pluginError.js');",
                    "  if (pe1 !== pe2 || pe1 !== pe3) return 'alias_mismatch';",
                    "  var tc = require('@/types/constants');",
                    "  if (tc.PluginError !== pe1.PluginError) return 'types_constants_mismatch';",
                    "  var ns = require('@libs/novelStatus').NovelStatus;",
                    "  if (ns.STUB !== 'Stub' || ns.Inactive !== 'Inactive') return 'novel_status_mismatch';",
                    "  var err = pe1.httpError(429, 'rate limited', 'https://allnovel.org');",
                    "  if (!(err instanceof pe1.PluginError) || !pe1.isPluginError(err) || err.code !== pe1.PluginError.RateLimited || err.recoverable !== true) return 'http_error_fail';",
                    "  if (pe1.PluginError.ChapterNotFound !== 'CHAPTER_NOT_FOUND') return 'plugin_error_enum_fail';",
                    "  if (!pe1.isChallengeHtml('<html><title>Just a moment...</title></html>')) return 'challenge_detect_fail';",
                    "  var threw = false;",
                    "  try { pe1.assertNoChallenge('cf_chl_otp', 'https://allnovel.org'); } catch (e) { threw = pe1.isPluginError(e) && e.code === 'CHALLENGE'; }",
                    "  if (!threw) return 'assert_no_challenge_fail';",
                    "  var okRes = pe1.checkResponse({ ok: true, status: 200 });",
                    "  if (!okRes || okRes.status !== 200) return 'check_response_ok_fail';",
                    "  var badThrew = false;",
                    "  try { pe1.checkResponse({ ok: false, status: 404, url: 'https://allnovel.org/x' }); } catch (e) { badThrew = e.status === 404; }",
                    "  if (!badThrew) return 'check_response_bad_fail';",
                    "  var hp2 = require('htmlparser2');",
                    "  var parser = new hp2.Parser({});",
                    "  if (typeof parser.isVoidElement !== 'function' || typeof parser.pause !== 'function' || typeof parser.resume !== 'function' || !parser.isVoidElement('br') || parser.isVoidElement('div')) return 'htmlparser2_void_fail';",
                    "  var f = require('@libs/fetch');",
                    "  if (typeof f.fetchViaWebview !== 'function') return 'missing_fetch_webview';",
                    "  f.fetchViaWebview('https://allnovel.org/test-webview').then(function(r) { globalThis.__wvStatus = r.status; });",
                    "  return 'ok';",
                    "})()",
                ).joinToString("\n"),
            )
            assertEquals("ok", result)
            assertTrue(fetchedUrls.contains("https://allnovel.org/test-webview"))
            assertEquals(200, runtime.evaluate("if (typeof __drainJobs === 'function') __drainJobs(500); globalThis.__wvStatus"))
        }
    }
}
