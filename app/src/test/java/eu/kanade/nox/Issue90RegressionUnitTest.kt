package eu.kanade.nox

import android.content.Context
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.TelegramSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.telegram.TelegramPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File

class Issue90RegressionUnitTest {

    @TempDir
    lateinit var tempDir: File

    private fun fakeContext(root: File): Context {
        val cache = File(root, "cache").apply { mkdirs() }
        val files = File(root, "files").apply { mkdirs() }
        return mockk(relaxed = true) {
            every { cacheDir } returns cache
            every { filesDir } returns files
            every { getExternalFilesDir(any()) } returns File(files, "ext").apply { mkdirs() }
        }
    }

    private fun fakeChapter(id: Long = 1L, url: String = "extch://ch1::100"): Chapter =
        Chapter.create().copy(id = id, mangaId = 42L, url = url, name = "Ch 1")

    private fun fakeImageResponse(url: String, bytes: ByteArray): Response {
        val req = Request.Builder().url(url).build()
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody("image/png".toMediaType()))
            .build()
    }

    @Test
    fun `chapter cache recovers after external cacheDir wipe`() {
        val ctx = fakeContext(tempDir)
        val cache = ChapterCache(ctx, Json { ignoreUnknownKeys = true })
        val ch = fakeChapter()
        val imgUrl = "http://telegram-cache/0123456789abcdef0123456789abcdef/0000_page.png"
        val sampleBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        cache.putPageListToCache(ch, listOf(Page(0, "", imgUrl)))
        cache.putImageToCache(imgUrl, fakeImageResponse(imgUrl, sampleBytes))
        assertTrue(cache.isImageInCache(imgUrl))

        // Simulate Android Settings -> Storage -> Clear Cache while app process stays alive
        File(ctx.cacheDir, "chapter_disk_cache").deleteRecursively()
        assertFalse(cache.isImageInCache(imgUrl))

        // Must self-heal and accept new writes immediately without force-stop
        cache.putPageListToCache(ch, listOf(Page(0, "", imgUrl)))
        cache.putImageToCache(imgUrl, fakeImageResponse(imgUrl, sampleBytes))
        assertTrue(cache.isImageInCache(imgUrl), "ChapterCache failed to recover after external cache wipe")
        assertEquals(1, cache.getPageListFromCache(ch).size)
        assertEquals(sampleBytes.size.toLong(), cache.getImageFile(imgUrl).length())
    }

    @Test
    fun `telegram cache interceptor returns 404 instead of 200 empty body when page deleted`() {
        val ctx = fakeContext(tempDir)
        val networkHelper = mockk<NetworkHelper>(relaxed = true) {
            every { client } returns OkHttpClient()
        }
        val extManager = mockk<TelegramExtensionManager>(relaxed = true) {
            every { works } returns kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        }
        Injekt.addSingletonFactory<NetworkHelper> { networkHelper }

        val source = TelegramSource(ctx)
        // Avoid polluting process-wide Injekt singleton cache with a relaxed TelegramExtensionManager mock.
        TelegramSource::class.java.getDeclaredField("telegramExtensionManager\$delegate").apply {
            isAccessible = true
            set(source, lazyOf(extManager))
        }
        val missingUrl = "http://telegram-cache/0123456789abcdef0123456789abcdef/0000_missing.png"
        val resp = source.client.newCall(Request.Builder().url(missingUrl).build()).execute()
        resp.use {
            assertEquals(404, it.code, "Missing telegram-cache file must return 404, not HTTP ${it.code} with 0 bytes")
        }

        val missingCover = "http://telegram-ext-cover/nonexistent"
        val coverResp = source.client.newCall(Request.Builder().url(missingCover).build()).execute()
        coverResp.use {
            assertEquals(404, it.code, "Missing telegram-ext-cover must return 404, not HTTP ${it.code}")
        }
    }

    @Test
    fun `cover cache recreates deleted parent dir before writing custom cover`() {
        val ctx = fakeContext(tempDir)
        val coverCache = CoverCache(ctx)
        val manga = Manga.create().copy(id = 77L)
        coverCache.getCustomCoverFile(manga.id).parentFile?.deleteRecursively()
        coverCache.setCustomCoverToCache(manga, byteArrayOf(1, 2, 3, 4).inputStream())
        assertTrue(coverCache.getCustomCoverFile(manga.id).exists())
        assertEquals(4L, coverCache.getCustomCoverFile(manga.id).length())
    }

    @Test
    fun `hasValidCachedPageUrls rejects empty, missing, and zero-byte telegram pages`() {
        val ctx = fakeContext(tempDir)
        val source = TelegramSource(ctx)
        val digest = "0123456789abcdef0123456789abcdef"
        val dir = File(ctx.cacheDir, "telegram_pages/$digest").apply { mkdirs() }
        val pageFile = File(dir, "0000_p.png")
        val url = "http://telegram-cache/$digest/0000_p.png"

        assertFalse(source.hasValidCachedPageUrls(emptyList()))
        assertFalse(source.hasValidCachedPageUrls(listOf(Page(0, "", url))), "Deleted file must be invalid")

        pageFile.writeBytes(ByteArray(0))
        assertFalse(source.hasValidCachedPageUrls(listOf(Page(0, "", url))), "Zero-byte file must be invalid")

        pageFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(source.hasValidCachedPageUrls(listOf(Page(0, "", url))))
    }

    @Test
    fun `http page loader ignores stale telegram cache URLs and refetches from source`() = runBlocking {
        val ctx = fakeContext(tempDir)
        val chapterCache = ChapterCache(ctx, Json { ignoreUnknownKeys = true })
        val staleDigest = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val freshDigest = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val freshDir = File(ctx.cacheDir, "telegram_pages/$freshDigest").apply { mkdirs() }
        File(freshDir, "0000_fresh.png").writeBytes(byteArrayOf(1, 2, 3))

        val ch = fakeChapter(id = 99L, url = "extch://c1::99")
        val dbChapter = eu.kanade.tachiyomi.data.database.models.ChapterImpl().apply {
            id = ch.id
            manga_id = ch.mangaId
            url = ch.url
            name = ch.name
        }
        chapterCache.putPageListToCache(ch, listOf(Page(0, "", "http://telegram-cache/$staleDigest/0000_gone.png")))

        val freshUrl = "http://telegram-cache/$freshDigest/0000_fresh.png"
        val source = spyk(TelegramSource(ctx))
        coEvery { source.getPageList(any<SChapter>()) } returns listOf(Page(0, "", freshUrl))

        val readerChapter = ReaderChapter(dbChapter)
        val loader = HttpPageLoader(readerChapter, source, chapterCache, canLoadAhead = { false })
        val pages = loader.getPages()
        assertEquals(1, pages.size)
        assertEquals(freshUrl, pages[0].imageUrl)
        coVerify(exactly = 1) { source.getPageList(any<SChapter>()) }
        loader.recycle()
    }

    @Test
    fun `telegram extension manager awaits async Ready transition and fast-fails without session`() = runBlocking {
        val ctx = fakeContext(tempDir)
        val prefs = mockk<TelegramPreferences>(relaxed = true) {
            every { extensionChannelsJson.get() } returns ""
            every { extensionWorksJson.get() } returns ""
            every { extensionSchemaVersion.get() } returns 99
        }
        val manager = TelegramExtensionManager(ctx, prefs)

        // No persisted session -> immediate false
        val t0 = System.currentTimeMillis()
        assertFalse(manager.ensureReadyIfSessionExists(timeoutMs = 1_500L))
        assertTrue(System.currentTimeMillis() - t0 < 500L, "No-session check should return immediately")

        // Async Idle -> Ready transition -> awaits and returns true
        val readyJob = launch(Dispatchers.Default) {
            delay(80L)
            manager.onResult(TdApi.UpdateAuthorizationState(TdApi.AuthorizationStateReady()))
        }
        assertTrue(manager.awaitAuthSettledReady(timeoutMs = 2_000L))
        readyJob.join()

        // Non-ready terminal auth state (WaitPhone) settles fast with false
        val manager2 = TelegramExtensionManager(ctx, prefs)
        val waitJob = launch(Dispatchers.Default) {
            delay(50L)
            manager2.onResult(TdApi.UpdateAuthorizationState(TdApi.AuthorizationStateWaitPhoneNumber()))
        }
        val t1 = System.currentTimeMillis()
        assertFalse(manager2.awaitAuthSettledReady(timeoutMs = 3_000L))
        assertTrue(System.currentTimeMillis() - t1 < 1_000L, "WaitPhone should settle immediately instead of timing out")
        waitJob.join()
    }
}
