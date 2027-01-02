package com.lagradost.nicehttp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/**
 * Clean-room HTTP contract matching NiceHttp public signatures used by CloudStream plugins.
 */
interface ResponseParser {
    fun <T : Any> parse(text: String, kClass: KClass<T>): T
    fun <T : Any> parseSafe(text: String, kClass: KClass<T>): T?
    fun writeValueAsString(obj: Any): String
}

object DefaultResponseParser : ResponseParser {
    override fun <T : Any> parse(text: String, kClass: KClass<T>): T =
        com.lagradost.cloudstream3.mapper.readValue(text, kClass.java)

    override fun <T : Any> parseSafe(text: String, kClass: KClass<T>): T? =
        runCatching { parse(text, kClass) }.getOrNull()

    override fun writeValueAsString(obj: Any): String =
        com.lagradost.cloudstream3.mapper.writeValueAsString(obj)
}

class NiceResponse(
    val url: String,
    val code: Int,
    val text: String,
    val headers: okhttp3.Headers = okhttp3.Headers.Builder().build(),
    val body: okhttp3.ResponseBody = text.toResponseBody("text/html; charset=utf-8".toMediaType()),
    val okhttpResponse: okhttp3.Response? = null,
) {
    var parser: ResponseParser = DefaultResponseParser
    val document: Document by lazy { Jsoup.parse(text, url) }
    val isSuccessful: Boolean get() = code in 200..299
    val cookies: Map<String, String> by lazy {
        val out = LinkedHashMap<String, String>()
        headers.values("Set-Cookie").forEach { v ->
            val pair = v.substringBefore(';')
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val ck = pair.substring(0, eq).trim()
                val cv = pair.substring(eq + 1).trim()
                if (ck.isNotEmpty()) out[ck] = cv
            }
        }
        out
    }
    inline fun <reified T : Any> parsed(): T = parser.parse(text, T::class)
    inline fun <reified T : Any> parsedSafe(): T? = parser.parseSafe(text, T::class)
}

open class Requests(
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .dns(eu.kanade.tachiyomi.network.NoxDns)
        .cookieJar(eu.kanade.tachiyomi.network.DesktopCookieJar)
        .addInterceptor(eu.kanade.tachiyomi.network.UserAgentInterceptor {
            "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36"
        })
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    private fun buildClient(
        allowRedirects: Boolean,
        timeout: Long,
        interceptor: Interceptor?,
    ): OkHttpClient {
        if (allowRedirects && timeout <= 0L && interceptor == null) return baseClient
        return baseClient.newBuilder().apply {
            followRedirects(allowRedirects)
            followSslRedirects(allowRedirects)
            if (timeout > 0L) {
                callTimeout(timeout, TimeUnit.SECONDS)
                readTimeout(timeout, TimeUnit.SECONDS)
            }
            if (interceptor != null) addInterceptor(interceptor)
        }.build()
    }

    private fun buildUrlWithParams(rawUrl: String, params: Map<String, String>): String {
        if (params.isEmpty()) return rawUrl
        val sep = if (rawUrl.contains('?')) '&' else '?'
        val qs = params.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        return "$rawUrl$sep$qs"
    }

    private fun applyHeadersAndCookies(
        builder: Request.Builder,
        headers: Map<String, String>,
        referer: String?,
        cookies: Map<String, String>,
    ) {
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (!referer.isNullOrBlank() && headers.keys.none { it.equals("referer", ignoreCase = true) }) {
            builder.header("Referer", referer)
        }
        if (cookies.isNotEmpty() && headers.keys.none { it.equals("cookie", ignoreCase = true) }) {
            builder.header("Cookie", cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" })
        }
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = mapOf(),
        referer: String? = null,
        params: Map<String, String> = mapOf(),
        cookies: Map<String, String> = mapOf(),
        allowRedirects: Boolean = true,
        cacheTime: Int = 0,
        cacheUnit: TimeUnit = TimeUnit.MINUTES,
        timeout: Long = 0L,
        interceptor: Interceptor? = null,
        verify: Boolean = true,
        responseParser: ResponseParser? = null,
    ): NiceResponse = withContext(Dispatchers.IO) {
        val fullUrl = buildUrlWithParams(url, params)
        val reqBuilder = Request.Builder().url(fullUrl).get()
        applyHeadersAndCookies(reqBuilder, headers, referer, cookies)
        val cli = buildClient(allowRedirects, timeout, interceptor)
        cli.newCall(reqBuilder.build()).execute().use { r ->
            NiceResponse(
                url = r.request.url.toString(),
                code = r.code,
                text = r.body.string(),
                headers = r.headers,
            ).apply {
                if (responseParser != null) parser = responseParser
            }
        }
    }

    suspend fun post(
        url: String,
        headers: Map<String, String> = mapOf(),
        referer: String? = null,
        params: Map<String, String> = mapOf(),
        cookies: Map<String, String> = mapOf(),
        data: Map<String, String> = mapOf(),
        files: List<Any> = listOf(),
        json: Any? = null,
        requestBody: RequestBody? = null,
        allowRedirects: Boolean = true,
        cacheTime: Int = 0,
        cacheUnit: TimeUnit = TimeUnit.MINUTES,
        timeout: Long = 0L,
        interceptor: Interceptor? = null,
        verify: Boolean = true,
        responseParser: ResponseParser? = null,
    ): NiceResponse = withContext(Dispatchers.IO) {
        val fullUrl = buildUrlWithParams(url, params)
        val body: RequestBody = when {
            requestBody != null -> requestBody
            json != null -> {
                val jsonStr = if (json is String) json else com.lagradost.cloudstream3.mapper.writeValueAsString(json)
                jsonStr.toRequestBody("application/json; charset=utf-8".toMediaType())
            }
            data.isNotEmpty() -> FormBody.Builder().apply {
                data.forEach { (k, v) -> add(k, v) }
            }.build()
            else -> ByteArray(0).toRequestBody(null)
        }
        val reqBuilder = Request.Builder().url(fullUrl).post(body)
        applyHeadersAndCookies(reqBuilder, headers, referer, cookies)
        val cli = buildClient(allowRedirects, timeout, interceptor)
        cli.newCall(reqBuilder.build()).execute().use { r ->
            NiceResponse(
                url = r.request.url.toString(),
                code = r.code,
                text = r.body.string(),
                headers = r.headers,
            ).apply {
                if (responseParser != null) parser = responseParser
            }
        }
    }
}
