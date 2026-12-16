package eu.kanade.translation.presentation

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import androidx.recyclerview.widget.WebtoonLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

@RunWith(AndroidJUnit4::class)
class RealPagesExcellenceAndroidTest {

    companion object {
        private const val SOURCE_ID = 918273645299L
    }

    private data class RealSampleSpec(
        val key: String,
        val relPath: String,
        val mangaTitle: String,
        val chapterName: String,
    )

    private class LocalHttpTestSource(
        override val id: Long,
        override val lang: String,
        override val name: String,
        override val baseUrl: String,
        private val chapterPagesMap: Map<String, List<String>>,
    ) : HttpSource() {
        override val supportsLatest: Boolean = false
        override val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(emptyList(), false)
        override suspend fun getPageList(chapter: SChapter): List<Page> =
            chapterPagesMap[chapter.url].orEmpty().mapIndexed { i, url -> Page(i, url, url) }

        override fun imageRequest(page: Page): Request = Request.Builder().url(page.imageUrl!!).build()
    }

    private class LoopbackImageServer(private val routes: Map<String, ByteArray>) {
        private val running = AtomicBoolean(true)
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort

        private val acceptThread = Thread({
            while (running.get()) {
                val sock: Socket = try { serverSocket.accept() } catch (_: Throwable) { break }
                Thread({
                    sock.use { client ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine() ?: return@use
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val path = reqLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                            val payload = routes[path]
                            val out = client.getOutputStream()
                            if (payload != null) {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(payload)
                            } else {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            }
                            out.flush()
                        }
                    }
                }, "real-http-worker").apply { isDaemon = true }.start()
            }
        }, "real-http-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private fun savePng(bmp: Bitmap, dest: File) {
        dest.parentFile?.mkdirs()
        dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 94, it) }
    }

    private fun saveReadableStrips(
        bmp: Bitmap,
        outDir: File,
        prefix: String,
        stripHeight: Int = 1450,
    ) {
        val w = bmp.width
        val h = bmp.height
        if (h <= stripHeight + 200) {
            savePng(bmp, File(outDir, "${prefix}_s0.png"))
            return
        }
        var y = 0
        var idx = 0
        while (y < h) {
            val sliceH = min(stripHeight, h - y)
            if (sliceH >= 120) {
                val crop = Bitmap.createBitmap(bmp, 0, y, w, sliceH)
                savePng(crop, File(outDir, "${prefix}_s${idx}.png"))
                crop.recycle()
            }
            if (y + sliceH >= h) break
            y += stripHeight - 160
            idx++
        }
    }

    private fun compositeOverlayOverSource(
        imageFile: File,
        overlay: PreparedTranslationOverlay,
        renderResultWidth: Int,
        renderResultHeight: Int,
    ): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, boundsOpts)
        var sample = 1
        while ((boundsOpts.outWidth / sample).toLong() * (boundsOpts.outHeight / sample).toLong() > 18_000_000L) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            imageFile.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null
        val c = Canvas(decoded)
        val sx = decoded.width.toFloat() / overlay.imgWidth.coerceAtLeast(1f)
        val sy = decoded.height.toFloat() / overlay.imgHeight.coerceAtLeast(1f)
        c.save()
        c.scale(sx, sy)
        c.drawPicture(overlay.picture)
        c.restore()
        return decoded
    }

    @Test
    fun stageA_realThreeWorksOcrYomotsuAndLiveParity(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val realBase = File(ctx.getExternalFilesDir(null), "real_excelencia")
        Assume.assumeTrue("real_excelencia fixtures required at $realBase", realBase.isDirectory)

        val outDir = File(ctx.getExternalFilesDir(null), "real_out").apply {
            deleteRecursively()
            mkdirs()
        }
        val stripsDir = File(outDir, "strips").apply { mkdirs() }

        val prefs = Injekt.get<TranslationPreferences>()
        val origOcr = prefs.ocrEngine().get()
        val origTr = prefs.translationEngine().get()
        val origConsent = prefs.onlineTranslationConsentGranted().get()
        val origFrom = prefs.translateFromLanguage().get()
        val origTo = prefs.translateToLanguage().get()
        val origSfx = prefs.translateSoundEffects().get()

        val samples = listOf(
            RealSampleSpec("lutg_168_02", "lutg_168/02.jpg", "Level Up with the Gods", "Ch 168"),
            RealSampleSpec("lutg_168_13", "lutg_168/13.jpg", "Level Up with the Gods", "Ch 168"),
            RealSampleSpec("lutg_169_04", "lutg_169/04.jpg", "Level Up with the Gods", "Ch 169"),
            RealSampleSpec("lh_1_05", "lh_1/05.jpg", "The Legendary Hero is an Academy Honors Student", "Ch 1"),
            RealSampleSpec("lh_1_06", "lh_1/06.jpg", "The Legendary Hero is an Academy Honors Student", "Ch 1"),
            RealSampleSpec("lh_1_18", "lh_1/18.jpg", "The Legendary Hero is an Academy Honors Student", "Ch 1"),
            RealSampleSpec("sl_ss1_01", "sl_ss1/01.jpg", "Solo Leveling", "Ch 202 SS1"),
            RealSampleSpec("sl_ss1_03", "sl_ss1/03.jpg", "Solo Leveling", "Ch 202 SS1"),
            RealSampleSpec("sl_ss1_04", "sl_ss1/04.jpg", "Solo Leveling", "Ch 202 SS1"),
            RealSampleSpec("sl_ss1_05", "sl_ss1/05.jpg", "Solo Leveling", "Ch 202 SS1"),
            RealSampleSpec("sl_ss1_06", "sl_ss1/06.jpg", "Solo Leveling", "Ch 202 SS1"),
        )

        val reportArr = JSONArray()
        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateFromLanguage().set("ENGLISH")
            prefs.translateToLanguage().set("PORTUGUESE")
            prefs.translateSoundEffects().set(true)

            val tm = Injekt.get<TranslationManager>()
            val noxOptions = TranslatedPageRenderer.RenderOptions(
                font = TranslationFont.DEFAULT,
                fontPerBalloonType = true,
                contourFitting = true,
                blendLettering = false,
            )

            for (spec in samples) {
                val file = File(realBase, spec.relPath)
                assertTrue("Missing real page: ${file.absolutePath}", file.isFile)

                val t0 = System.currentTimeMillis()
                val res = tm.translateLivePage(
                    imageFile = file,
                    fromLang = TextRecognizerLanguage.ENGLISH,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    mangaTitle = spec.mangaTitle,
                    chapterName = spec.chapterName,
                    pcServerEngine = null,
                )
                val ocrElapsedMs = System.currentTimeMillis() - t0
                val page = res.page ?: PageTranslation()

                // 1. Flow B Download baked bitmap render
                val dlRender = TranslatedPageRenderer.renderPage(
                    context = ctx,
                    openSourceStream = { file.inputStream() },
                    page = page,
                    options = noxOptions,
                )
                assertNotNull("Flow B render failed on ${spec.key}", dlRender)

                // 2. Unified Live Picture overlay render
                val liveOverlay = TranslatedPageRenderer.prepareLiveOverlay(
                    context = ctx,
                    page = page,
                    openSourceStream = { file.inputStream() },
                    options = noxOptions,
                )
                if (page.blocks.any { it.translation.isNotBlank() }) {
                    assertNotNull("Live overlay must be prepared when blocks exist (${spec.key})", liveOverlay)
                    assertEquals(
                        "Live overlay & Flow B must render identical block counts on ${spec.key}",
                        dlRender!!.blocksRendered,
                        liveOverlay!!.blocksRendered,
                    )
                }

                // Save Before + Download After + Live Composite strips for flash_lite visual inspection
                BitmapFactory.decodeFile(file.absolutePath)?.let { origBmp ->
                    saveReadableStrips(origBmp, stripsDir, "${spec.key}_before")
                    origBmp.recycle()
                }
                dlRender?.let { r ->
                    saveReadableStrips(r.bitmap, stripsDir, "${spec.key}_dl")
                    if (spec.key == "lutg_168_02") {
                        // Also render Yōmotsu-style baseline (without contour fitting or per-balloon fonts)
                        // on lutg_168/02.jpg for honest side-by-side comparison.
                        val yomotsuOpts = TranslatedPageRenderer.RenderOptions(
                            font = TranslationFont.DEFAULT,
                            fontPerBalloonType = false,
                            contourFitting = false,
                            blendLettering = false,
                        )
                        TranslatedPageRenderer.renderPage(
                            context = ctx,
                            openSourceStream = { file.inputStream() },
                            page = page,
                            options = yomotsuOpts,
                        )?.let { yr ->
                            saveReadableStrips(yr.bitmap, stripsDir, "${spec.key}_yomotsu_style")
                            yr.bitmap.recycle()
                        }
                    }
                    r.bitmap.recycle()
                }
                if (liveOverlay != null && dlRender != null) {
                    compositeOverlayOverSource(file, liveOverlay, dlRender.bitmap.width, dlRender.bitmap.height)?.let { liveBmp ->
                        saveReadableStrips(liveBmp, stripsDir, "${spec.key}_live")
                        liveBmp.recycle()
                    }
                }

                val blocksArr = JSONArray()
                page.blocks.forEachIndexed { idx, b ->
                    blocksArr.put(
                        JSONObject()
                            .put("idx", idx)
                            .put("text", b.text)
                            .put("translation", b.translation)
                            .put("regionType", b.regionType ?: "")
                            .put("balloonDetected", b.balloonDetected)
                            .put("x", b.x)
                            .put("y", b.y)
                            .put("w", b.width)
                            .put("h", b.height)
                            .put("contourPts", b.contourLeftFractions.size)
                            .put("srcCount", b.sourceRegions.size),
                    )
                }

                val joinedTrUpper = page.blocks.joinToString(" | ") { it.translation }.uppercase()
                assertFalse("Proper noun SUNG JINWOO corrupted to CANTADO on ${spec.key}: $joinedTrUpper", joinedTrUpper.contains("CANTADO"))

                reportArr.put(
                    JSONObject()
                        .put("key", spec.key)
                        .put("relPath", spec.relPath)
                        .put("imgW", page.imgWidth)
                        .put("imgH", page.imgHeight)
                        .put("ocrMs", ocrElapsedMs)
                        .put("blockCount", page.blocks.size)
                        .put("blocksRenderedDl", dlRender?.blocksRendered ?: 0)
                        .put("blocksRenderedLive", liveOverlay?.blocksRendered ?: 0)
                        .put("blocks", blocksArr),
                )
            }

            File(outDir, "real_pages_report.json").writeText(reportArr.toString(2))
        } finally {
            prefs.ocrEngine().set(origOcr)
            prefs.translationEngine().set(origTr)
            prefs.onlineTranslationConsentGranted().set(origConsent)
            prefs.translateFromLanguage().set(origFrom)
            prefs.translateToLanguage().set(origTo)
            prefs.translateSoundEffects().set(origSfx)
        }
    }

    @Test
    fun stageB_resizeWidthAndHeightPreservesScrollAnchor(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val realBase = File(ctx.getExternalFilesDir(null), "real_excelencia")
        Assume.assumeTrue("real_excelencia fixtures required", realBase.isDirectory)

        val p0 = File(realBase, "sl_ss1/01.jpg").readBytes()
        val p1 = File(realBase, "lh_1/06.jpg").readBytes()
        val p2 = File(realBase, "lutg_168/02.jpg").readBytes()

        val routes = mapOf("/p/0.jpg" to p0, "/p/1.jpg" to p1, "/p/2.jpg" to p2)
        val server = LoopbackImageServer(routes).apply { start() }
        val chUrl = "/real/ch_resize_${System.currentTimeMillis()}"
        val source = LocalHttpTestSource(
            id = SOURCE_ID,
            lang = "en",
            name = "RealResizeTest",
            baseUrl = "http://127.0.0.1:${server.port}",
            chapterPagesMap = mapOf(
                chUrl to listOf(
                    "http://127.0.0.1:${server.port}/p/0.jpg",
                    "http://127.0.0.1:${server.port}/p/1.jpg",
                    "http://127.0.0.1:${server.port}/p/2.jpg",
                ),
            ),
        )

        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val readerPrefs = Injekt.get<ReaderPreferences>()
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val database = Injekt.get<Database>()

        val origMode = readerPrefs.defaultReadingMode.get()
        val origPad = readerPrefs.webtoonSidePadding.get()
        val origCrop = readerPrefs.cropBordersWebtoon.get()
        val origShow = readerPrefs.showTranslations.get()
        val origLive = translationPrefs.liveTranslateOnline().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()

        var activity: ReaderActivity? = null
        var ch: Chapter? = null
        try {
            sourceManager.registerTemporaryDebugSource(source)
            val manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = SOURCE_ID,
                        url = "/real/resize_${System.currentTimeMillis() % 10_000}",
                        title = "Real Resize Anchor Test",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()
            ch = chapterRepo.addAll(
                listOf(Chapter.create().copy(mangaId = manga.id, url = chUrl, name = "Ch 1", chapterNumber = 1.0, sourceOrder = 0)),
            ).first()

            readerPrefs.defaultReadingMode.set(ReadingMode.WEBTOON.flagValue)
            readerPrefs.webtoonSidePadding.set(0)
            readerPrefs.cropBordersWebtoon.set(false)
            readerPrefs.showTranslations.set(true)
            translationPrefs.liveTranslateOnline().set(true)
            translationPrefs.onlineTranslationConsentGranted().set(true)

            val intent = ReaderActivity.newIntent(ctx, manga.id, ch.id, liveTranslate = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = instrumentation.startActivitySync(intent) as ReaderActivity

            withTimeout(20_000L) {
                while (true) {
                    val vp = activity.viewModel.state.value.viewerChapters?.currChapter?.pages
                    if (!vp.isNullOrEmpty() && vp[0].status == Page.State.Ready) break
                    delay(100)
                }
            }
            val viewer = activity.viewModel.state.value.viewer as? WebtoonViewer
            assertNotNull("Expected WebtoonViewer", viewer)
            val layoutMgr = viewer!!.recycler.layoutManager as WebtoonLayoutManager
            val adapterBefore = viewer.recycler.adapter

            // Scroll explicitly onto page index 1 mid-strip
            instrumentation.runOnMainSync {
                layoutMgr.scrollToPositionWithOffset(1, -600)
            }
            delay(350)
            var posBeforeResize = -1
            instrumentation.runOnMainSync {
                posBeforeResize = layoutMgr.findFirstVisibleItemPosition()
            }
            assertTrue("Should be scrolled onto page >= 1 before resize, got $posBeforeResize", posBeforeResize >= 1)

            // Rapidly adjust width (sidePadding) AND toggle height/aspect (cropBordersWebtoon)
            readerPrefs.webtoonSidePadding.set(10)
            delay(20)
            readerPrefs.webtoonSidePadding.set(20)
            delay(20)
            readerPrefs.cropBordersWebtoon.set(true)
            delay(350)

            var posAfterResize = -1
            instrumentation.runOnMainSync {
                posAfterResize = layoutMgr.findFirstVisibleItemPosition()
            }
            assertEquals("Width/height resize must reuse same Webtoon adapter", adapterBefore, viewer.recycler.adapter)
            assertTrue(
                "Resize must preserve scrolled page >= 1 without resetting to 0 (before=$posBeforeResize after=$posAfterResize)",
                posAfterResize >= 1,
            )
        } finally {
            activity?.let { act ->
                instrumentation.runOnMainSync { if (!act.isFinishing) act.finish() }
            }
            server.stop()
            runCatching {
                ch?.let {
                    LiveTranslationCache.clearChapter(ctx, it.id)
                    chapterRepo.removeChaptersWithIds(listOf(it.id))
                }
                database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID), keepReadManga = 0L)
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID)
            readerPrefs.defaultReadingMode.set(origMode)
            readerPrefs.webtoonSidePadding.set(origPad)
            readerPrefs.cropBordersWebtoon.set(origCrop)
            readerPrefs.showTranslations.set(origShow)
            translationPrefs.liveTranslateOnline().set(origLive)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
        }
    }
}
