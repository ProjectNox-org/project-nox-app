package org.projectnox.desktop.bridge

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.webkit.WebView
import android.webkit.WebViewRpcBridge
import android.widget.ScrollView
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.network.CloudflareChallengeException
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import rx.Observable
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class R27BridgeRegressionTest {

    @Test
    fun `converter version bumped to 3 for strict frame and R8 ctor fixes`() {
        assertTrue(ApkConverter.CURRENT_CONVERTER_VERSION >= 3)
    }

    @Test
    fun `Preference exposes persistent and order shims needed by Anistream`() {
        val pref: Preference = EditTextPreference(Context())
        assertTrue(pref.isPersistent)
        pref.setPersistent(false)
        assertFalse(pref.isPersistent)
        assertEquals(0, pref.order)
        pref.setOrder(7)
        assertEquals(7, pref.order)
    }

    @Test
    fun `ScrollView shim supports viewport and scroll methods needed by Project Schicksal`() {
        val sv = ScrollView(Context())
        assertFalse(sv.isFillViewport)
        sv.setFillViewport(true)
        assertTrue(sv.isFillViewport)
        assertTrue(sv.fullScroll(0))
        sv.smoothScrollTo(0, 100)
        sv.scrollTo(0, 50)
        val gd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))
        gd.setShape(GradientDrawable.RECTANGLE)
        gd.setColor(0xFF112233.toInt())
        gd.setCornerRadius(12f)
        gd.setStroke(2, 0xFF445566.toInt())
        assertEquals(GradientDrawable.RECTANGLE, gd.shape)
        assertEquals(12f, gd.cornerRadius)
    }

    @Test
    fun `classifyBridgeError runs 2-pass inspection so wrapped causes are never masked as IOException`() {
        val cfWrapped = IOException("canceled", CloudflareChallengeException("Challenge required"))
        assertEquals("SOURCE_CLOUDFLARE_INTERACTIVE", classifyBridgeError(cfWrapped).first)

        val wvWrapped = IOException("canceled due to org.projectnox.desktop.bridge.UnsupportedDesktopApiException: android.webkit.WebView")
        assertEquals("UNSUPPORTED_API", classifyBridgeError(wvWrapped).first)

        val verifyWrapped = IOException("loader", VerifyError("Bad <init> method call"))
        assertEquals("SOURCE_INCOMPATIBLE_RUNTIME", classifyBridgeError(verifyWrapped).first)

        val httpWrapped = IOException("wrap", HttpException(404))
        assertEquals("SOURCE_HTTP_4XX", classifyBridgeError(httpWrapped).first)

        val http401 = HttpException(401)
        assertEquals("SOURCE_AUTH_REQUIRED", classifyBridgeError(http401).first)

        val loginPt1 = IOException("A Coruja exige login para abrir capítulos.")
        assertEquals("SOURCE_AUTH_REQUIRED", classifyBridgeError(loginPt1).first)

        val loginPt2 = IOException("Configure e-mail e senha nas preferências da extensão")
        assertEquals("SOURCE_AUTH_REQUIRED", classifyBridgeError(loginPt2).first)

        val loginPt3 = IOException("Faça o login na WebView")
        assertEquals("SOURCE_AUTH_REQUIRED", classifyBridgeError(loginPt3).first)

        val vipAuth = Exception("Acesso negado. É necessário estar autenticado e ter VIP ativo para acessar este conteúdo.")
        assertEquals("SOURCE_AUTH_REQUIRED", classifyBridgeError(vipAuth).first)

        val wvVersion = IOException("Atualize o Android System WebView (versão 142 ou superior) nas configurações do aparelho para passar pela verificação do site")
        assertEquals("SOURCE_CLOUDFLARE_INTERACTIVE", classifyBridgeError(wvVersion).first)

        val emptyImg = IOException("BlitzToons: nenhuma imagem válida encontrada para este capítulo.")
        assertEquals("SOURCE_EMPTY_RESULTS", classifyBridgeError(emptyImg).first)

        val plainHttp404 = IOException("HTTP 404")
        assertEquals("SOURCE_HTTP_4XX", classifyBridgeError(plainHttp404).first)

        val plainHttp502 = IOException("Unexpected HTTP 502 Bad Gateway")
        assertEquals("SOURCE_HTTP_5XX", classifyBridgeError(plainHttp502).first)

        val dns = UnknownHostException("www.mangalivre.net")
        assertEquals("SOURCE_DNS_FAILED", classifyBridgeError(dns).first)

        val tls = SSLException("handshake failed")
        assertEquals("SOURCE_TLS_FAILED", classifyBridgeError(tls).first)

        val timeout = SocketTimeoutException("read timed out")
        assertEquals("SOURCE_TIMEOUT", classifyBridgeError(timeout).first)

        val genericIo = IOException("connection reset by peer")
        assertEquals("SOURCE_IO_FAILED", classifyBridgeError(genericIo).first)
    }

    @Test
    fun `WebViewRpcBridge shutdownTransport disables transport and destroyNonBlocking never blocks`() {
        WebViewRpcBridge.shutdownTransport()
        assertFalse(WebViewRpcBridge.isAvailable())
        assertFailsWith<UnsupportedDesktopApiException> {
            WebView(Context())
        }
        val t0 = System.nanoTime()
        WebViewRpcBridge.destroyFireAndForget("wv-test", "default")
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(elapsedMs < 2000L, "destroyFireAndForget must return immediately without 35s wait, took ${elapsedMs}ms")
    }

    @Test
    fun `searchManga and animeSearch pass source getFilterList when filters param is omitted`() {
        val mangaId = 900_000_000_000_000_027L
        val animeId = -900_000_000_000_000_027L
        val fakeManga = object : CatalogueSource {
            override val id: Long = mangaId
            override val name: String = "FakeFilterManga"
            override val lang: String = "pt-BR"
            override val supportsLatest: Boolean = false
            override fun getFilterList(): FilterList = FilterList(
                object : Filter.Select<String>("Ordem", arrayOf("Relevância", "Popular")) {}
            )
            override fun fetchPopularManga(page: Int): Observable<MangasPage> = Observable.just(MangasPage(emptyList(), false))
            override fun fetchLatestUpdates(page: Int): Observable<MangasPage> = Observable.just(MangasPage(emptyList(), false))
            override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> {
                // Reproduces MangaPlus crash when bridge passed empty FilterList() instead of getFilterList().
                val required = filters.first { it.name == "Ordem" }
                val m = SManga.create().apply { url = "/ok"; title = "Found:$query:${required.name}" }
                return Observable.just(MangasPage(listOf(m), false))
            }
            override fun fetchMangaDetails(manga: SManga): Observable<SManga> = Observable.just(manga)
            override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = Observable.just(emptyList())
            override fun fetchPageList(chapter: SChapter): Observable<List<Page>> = Observable.just(emptyList())
        }
        val fakeAnime = object : AnimeCatalogueSource {
            override val id: Long = animeId
            override val name: String = "FakeFilterAnime"
            override val lang: String = "pt-BR"
            override val supportsLatest: Boolean = false
            override fun getFilterList(): AnimeFilterList = AnimeFilterList(
                object : AnimeFilter.Select<String>("Ordem", arrayOf("Relevância", "Popular")) {}
            )
            override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = Observable.just(AnimesPage(emptyList(), false))
            override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = Observable.just(AnimesPage(emptyList(), false))
            override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> {
                val required = filters.first { it.name == "Ordem" }
                val a = eu.kanade.tachiyomi.animesource.model.SAnime.create().apply { url = "/a"; title = "Found:$query:${required.name}" }
                return Observable.just(AnimesPage(listOf(a), false))
            }
        }
        loadedSources[mangaId] = fakeManga
        loadedAnimeSources[animeId] = fakeAnime
        try {
            val mRes = searchManga(buildJsonObject {
                put("sourceId", mangaId.toString())
                put("query", "One")
                put("page", 1)
            })
            assertEquals(1, mRes["mangas"]!!.jsonArray.size)
            val aRes = animeSearch(buildJsonObject {
                put("sourceId", animeId.toString())
                put("query", "One")
                put("page", 1)
            })
            assertEquals(1, aRes["animes"]!!.jsonArray.size)
        } finally {
            loadedSources.remove(mangaId)
            loadedAnimeSources.remove(animeId)
        }
    }

    @Test
    fun `fetchImage refreshes expired prefilled imageUrl returning 404 and supports pageUrl param`() {
        val srcId = 900_000_000_000_000_028L
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
        var getImageUrlCalls = 0
        var getImageCalls = 0
        val fakeHttp = object : HttpSource() {
            override val id: Long = srcId
            override val name: String = "FakeExpiredImage"
            override val lang: String = "pt-BR"
            override val baseUrl: String = "https://example.invalid"
            override val supportsLatest: Boolean = false
            override suspend fun getImageUrl(page: Page): String {
                getImageUrlCalls++
                assertEquals("https://example.invalid/page-1", page.url)
                return "https://example.invalid/fresh.png"
            }
            override suspend fun getImage(page: Page): Response {
                getImageCalls++
                val u = page.imageUrl.orEmpty()
                val req = Request.Builder().url(u).build()
                return if (u.contains("expired")) {
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body("not found".toResponseBody("text/plain".toMediaType())).build()
                } else {
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .header("Content-Type", "image/png")
                        .body(pngBytes.toResponseBody("image/png".toMediaType())).build()
                }
            }
        }
        loadedSources[srcId] = fakeHttp
        try {
            val res = fetchImage(buildJsonObject {
                put("sourceId", srcId.toString())
                put("pageUrl", "https://example.invalid/page-1")
                put("imageUrl", "https://example.invalid/expired.png")
            })
            assertEquals(1, getImageUrlCalls, "expired 404 prefilled imageUrl must trigger getImageUrl once")
            assertEquals(2, getImageCalls, "getImage should run once for expired URL and once for refreshed URL")
            assertEquals("https://example.invalid/fresh.png", res["imageUrl"]?.jsonPrimitive?.content)
            assertEquals("image/png", res["mime"]?.jsonPrimitive?.content)
        } finally {
            loadedSources.remove(srcId)
        }
    }

    @Test
    fun `StaticLayout Builder exposes API 23-29 methods needed by Dragon Ball Multiverse`() {
        val layout = android.text.StaticLayout.Builder
            .obtain("Dragon Ball Multiverse PT-BR", 0, 29, android.text.TextPaint(), 400)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(1)
            .setHyphenationFrequency(1)
            .setJustificationMode(0)
            .setMaxLines(4)
            .setEllipsizedWidth(380)
            .setIndents(intArrayOf(0), intArrayOf(0))
            .setUseLineSpacingFromFallbacks(true)
            .setFallbackLineSpacing(true)
            .build()
        assertTrue(layout.lineCount >= 1)
        assertTrue(layout.height >= 32)
    }

    @Test
    fun `fetchImage preserves original HttpException 404 when getImageUrl is unimplemented`() {
        val srcId = 900_000_000_000_000_029L
        val fakeHttp = object : HttpSource() {
            override val id: Long = srcId
            override val name: String = "FakeNoImageUrlParse"
            override val lang: String = "pt-BR"
            override val baseUrl: String = "https://example.invalid"
            override val supportsLatest: Boolean = false
            override suspend fun getImageUrl(page: Page): String =
                throw UnsupportedOperationException("Not implemented")
            override suspend fun getImage(page: Page): Response {
                val req = Request.Builder().url(page.imageUrl!!).build()
                return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                    .body("gone".toResponseBody("text/plain".toMediaType())).build()
            }
        }
        loadedSources[srcId] = fakeHttp
        try {
            val ex = assertFailsWith<HttpException> {
                fetchImage(buildJsonObject {
                    put("sourceId", srcId.toString())
                    put("pageUrl", "https://example.invalid/ch/1")
                    put("imageUrl", "https://example.invalid/expired.jpg")
                })
            }
            assertEquals(404, ex.code)
        } finally {
            loadedSources.remove(srcId)
        }
    }

    @Test
    fun `zstdKmpNativeAvailabilityDetectsWin32X86Fallback`() {
        assertFalse(com.squareup.zstd.okio.OkioZstd.isZstdKmpNativeAvailable("Windows 10", "x86"))
        assertFalse(com.squareup.zstd.okio.OkioZstd.isZstdKmpNativeAvailable("Linux", "i386"))
        assertTrue(com.squareup.zstd.okio.OkioZstd.isZstdKmpNativeAvailable("Windows 10", "amd64"))
        assertTrue(com.squareup.zstd.okio.OkioZstd.isZstdKmpNativeAvailable("Linux", "amd64"))
    }

    @Test
    fun `okioZstdJniFallbackRoundTripAndCrossInterop`() {
        val sample = ("Project Nox R27 — Ação, Mangás & Animes PT-BR! " + "0123456789abcdef ".repeat(800)).toByteArray(Charsets.UTF_8)
        try {
            // 1. JNI -> JNI round-trip (multi-chunk)
            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = true
            val jniBuf = Buffer()
            com.squareup.zstd.okio.OkioZstd.zstdCompress(jniBuf).buffer().use { it.write(sample) }
            val jniCompressed = jniBuf.readByteArray()
            assertTrue(jniCompressed.isNotEmpty())
            val jniOut = com.squareup.zstd.okio.OkioZstd.zstdDecompress(Buffer().write(jniCompressed)).buffer().use { it.readByteArray() }
            assertEquals(sample.decodeToString(), jniOut.decodeToString())

            // 2. Empty stream produces valid empty zstd frame
            val emptyBuf = Buffer()
            com.squareup.zstd.okio.OkioZstd.zstdCompress(emptyBuf).buffer().use { /* empty */ }
            val emptyCompressed = emptyBuf.readByteArray()
            assertTrue(emptyCompressed.isNotEmpty())
            val emptyOut = com.squareup.zstd.okio.OkioZstd.zstdDecompress(Buffer().write(emptyCompressed)).buffer().use { it.readByteArray() }
            assertEquals(0, emptyOut.size)

            // 3. Cross-interop: compress with zstd-kmp (64-bit host) -> decompress with zstd-jni
            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = false
            val kmpBuf = Buffer()
            com.squareup.zstd.okio.OkioZstd.zstdCompress(kmpBuf).buffer().use { it.write(sample) }
            val kmpCompressed = kmpBuf.readByteArray()

            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = true
            val crossOut1 = com.squareup.zstd.okio.OkioZstd.zstdDecompress(Buffer().write(kmpCompressed)).buffer().use { it.readByteArray() }
            assertEquals(sample.decodeToString(), crossOut1.decodeToString())

            // 4. Cross-interop: compress with zstd-jni -> decompress with zstd-kmp
            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = false
            val crossOut2 = com.squareup.zstd.okio.OkioZstd.zstdDecompress(Buffer().write(jniCompressed)).buffer().use { it.readByteArray() }
            assertEquals(sample.decodeToString(), crossOut2.decodeToString())

            // 5. OkHttp CompressionInterceptor(Zstd) HTTP Content-Encoding: zstd in JNI fallback mode
            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = true
            val req = Request.Builder().url("https://example.invalid/zstd-test").build()
            val resp = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Encoding", "zstd")
                .body(jniCompressed.toResponseBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            val interceptor = okhttp3.CompressionInterceptor(okhttp3.zstd.Zstd)
            val decompressMethod = interceptor.javaClass.getMethod("decompress\$okhttp", Response::class.java)
            val decoded = decompressMethod.invoke(interceptor, resp) as Response
            assertEquals(sample.decodeToString(), decoded.body.string())
        } finally {
            com.squareup.zstd.okio.OkioZstd.forceJniFallbackForTest = false
        }
    }
}
