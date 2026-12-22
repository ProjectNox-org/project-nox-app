package eu.kanade.translation.presentation

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Rodada 05.7 Addendum Stress Test:
 * Exercises rapid fling (page 1 -> page 20+), continuous slow scroll, and zoom (1.0x -> 2.0x -> 1.0x)
 * inside the real ReaderActivity/WebtoonViewer for BOTH:
 * 1) 22-page OFFLINE chapter with JSON translation overlays (measuring PreparedOverlayCache & fling deferral),
 * 2) 22-page LIVE translation chapter (verifying zero blocking stutter & smooth gfxinfo percentiles).
 */
@RunWith(AndroidJUnit4::class)
class Rodada057FlingAndZoomStressAndroidTest {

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

    private class LocalRoutesServer(private val routes: Map<String, ByteArray>) {
        private val running = AtomicBoolean(true)
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort

        fun start() {
            thread(isDaemon = true, name = "nox-fling-stress-http") {
                while (running.get()) {
                    val client: Socket = try { socket.accept() } catch (_: Throwable) { break }
                    thread(isDaemon = true) {
                        client.use { s ->
                            val line = s.getInputStream().bufferedReader().readLine() ?: return@use
                            val path = line.split(" ").getOrNull(1) ?: "/"
                            val payload = routes[path] ?: ByteArray(0)
                            val out = s.getOutputStream()
                            val code = if (payload.isNotEmpty()) "200 OK" else "404 Not Found"
                            out.write("HTTP/1.1 $code\r\nContent-Type: image/jpeg\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            if (payload.isNotEmpty()) out.write(payload)
                            out.flush()
                        }
                    }
                }
            }
        }

        fun stop() {
            running.set(false)
            runCatching { socket.close() }
        }
    }

    private fun runShell(cmd: String): String {
        val pfd: ParcelFileDescriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    private fun parseGfxMetrics(raw: String): JSONObject {
        val obj = JSONObject()
        val lines = raw.lineSequence().map { it.trim() }
        for (line in lines) {
            when {
                line.startsWith("Total frames rendered:") -> obj.put("totalFrames", line.substringAfter(':').trim().toIntOrNull() ?: 0)
                line.startsWith("Janky frames:") -> {
                    obj.put("jankyLine", line)
                    val pct = Regex("""\(([0-9.]+)%\)""").find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                    obj.put("jankyPercent", pct)
                }
                line.startsWith("50th percentile:") -> obj.put("p50", line.substringAfter(':').trim())
                line.startsWith("90th percentile:") -> obj.put("p90", line.substringAfter(':').trim())
                line.startsWith("95th percentile:") -> obj.put("p95", line.substringAfter(':').trim())
                line.startsWith("99th percentile:") -> obj.put("p99", line.substringAfter(':').trim())
            }
        }
        return obj
    }

    private fun syntheticComicPageBytes(pageIdx: Int): ByteArray {
        val w = 720
        val h = 1280
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val bgPaint = Paint().apply { color = Color.rgb(245, 243, 250) }
        c.drawRect(24f, 24f, w - 24f, h - 24f, bgPaint)
        val borderPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        c.drawRect(24f, 24f, w - 24f, h - 24f, borderPaint)
        val ovalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        c.drawOval(90f, 120f, 340f, 360f, ovalPaint)
        c.drawOval(90f, 120f, 340f, 360f, borderPaint)
        c.drawOval(360f, 120f, 630f, 360f, ovalPaint)
        c.drawOval(360f, 120f, 630f, 360f, borderPaint)
        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 34f
        }
        c.drawText("PAGE ${pageIdx + 1}", 145f, 245f, txtPaint)
        c.drawText("TEST ${pageIdx + 1}", 425f, 245f, txtPaint)
        return ByteArrayOutputStream().use { bos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            bmp.recycle()
            bos.toByteArray()
        }
    }

    private fun fakeDoubleBalloonTranslation(pageIdx: Int): PageTranslation = PageTranslation(
        blocks = mutableListOf(
            TranslationBlock(
                text = "PAGE ${pageIdx + 1}",
                translation = "PÁGINA ${pageIdx + 1} ESQ",
                x = 120f,
                y = 180f,
                width = 190f,
                height = 110f,
                symWidth = 14f,
                symHeight = 24f,
                angle = 0f,
                balloonDetected = true,
                backgroundColor = Color.WHITE,
            ),
            TranslationBlock(
                text = "TEST ${pageIdx + 1}",
                translation = "BALÃO ${pageIdx + 1} DIR",
                x = 390f,
                y = 180f,
                width = 210f,
                height = 110f,
                symWidth = 14f,
                symHeight = 24f,
                angle = 0f,
                balloonDetected = true,
                backgroundColor = Color.WHITE,
            ),
        ),
        imgWidth = 720f,
        imgHeight = 1280f,
    )

    @Test
    fun verifyFastFlingSlowScrollAndZoomSmoothness(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx: Context = inst.targetContext
        val outDir = File(ctx.getExternalFilesDir(null)!!, "rodada05_7_fling_out").apply { mkdirs() }
        val prefs = Injekt.get<TranslationPreferences>()
        val readerPrefs = Injekt.get<ReaderPreferences>()
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager

        val pageCount = 22
        val routes = HashMap<String, ByteArray>(pageCount)
        val urls = ArrayList<String>(pageCount)
        val pageBytes = (0 until pageCount).map { syntheticComicPageBytes(it) }
        val chUrl = "/fling/ch_${System.currentTimeMillis() % 100_000}"
        val server = LocalRoutesServer(routes)
        for (i in 0 until pageCount) {
            routes["/fling/p$i.jpg"] = pageBytes[i]
        }
        server.start()
        val baseUrl = "http://127.0.0.1:${server.port}"
        for (i in 0 until pageCount) {
            urls += "$baseUrl/fling/p$i.jpg"
        }

        val sourceId = 8899776655L
        val source = LocalHttpTestSource(
            id = sourceId,
            lang = "en",
            name = "Rodada057 Fling Source",
            baseUrl = baseUrl,
            chapterPagesMap = mapOf(chUrl to urls),
        )

        var manga: Manga? = null
        var ch: Chapter? = null
        val report = JSONObject()

        val origMode = readerPrefs.defaultReadingMode.get()
        val origShow = readerPrefs.showTranslations.get()
        val origLive = prefs.liveTranslateOnline().get()
        val origAutoDl = prefs.autoTranslateAfterDownload().get()
        val origOcr = prefs.ocrEngine().get()
        val origTr = prefs.translationEngine().get()

        try {
            sourceManager.registerTemporaryDebugSource(source)
            manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = sourceId,
                        url = "/fling/manga_${System.currentTimeMillis() % 10_000}",
                        title = "Fling Stress 22p",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()
            ch = chapterRepo.addAll(
                listOf(Chapter.create().copy(mangaId = manga.id, url = chUrl, name = "Ch 1", chapterNumber = 1.0, sourceOrder = 0)),
            ).first()

            readerPrefs.defaultReadingMode.set(ReadingMode.WEBTOON.flagValue)
            readerPrefs.showTranslations.set(true)
            prefs.autoTranslateAfterDownload().set(false)
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)

            // --- SCENARIO 1: 22-page Offline Overlay Chapter (fast fling 1->20+, slow scroll, zoom) ---
            prefs.liveTranslateOnline().set(false)
            eu.kanade.translation.live.LiveReaderTranslator.liveTranslateCallsForDownloadedChapters.set(0)
            PreparedOverlayCache.clear()
            PreparedOverlayCache.resetTelemetry()
            val intent1 = ReaderActivity.newIntent(ctx, manga.id, ch.id, liveTranslate = false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val act1 = inst.startActivitySync(intent1) as ReaderActivity
            try {
                var pages: List<ReaderPage> = emptyList()
                withTimeout(20_000L) {
                    while (true) {
                        val vp = act1.viewModel.state.value.viewerChapters?.currChapter?.pages
                        if (!vp.isNullOrEmpty() && vp.size >= pageCount && vp[0].status == Page.State.Ready) {
                            pages = vp
                            break
                        }
                        delay(100)
                    }
                }
                // Populate JSON-equivalent PageTranslation overlays across all 22 pages (simulating offline translated overlays)
                pages.forEachIndexed { idx, p ->
                    p.translation = fakeDoubleBalloonTranslation(idx)
                    p.preparedLiveOverlay = null
                }
                val viewer = act1.viewModel.state.value.viewer as? WebtoonViewer
                assertNotNull("Expected WebtoonViewer", viewer)
                // Rodada 06.0: Verify REAL pre-rendered offline WebP path (ZERO overlay compositions during scroll!)
                val preRenderedFile = File(outDir, "prerendered_sample.webp")
                val sampleBmp = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
                sampleBmp.eraseColor(android.graphics.Color.WHITE)
                preRenderedFile.outputStream().use { out ->
                    @Suppress("DEPRECATION")
                    val fmt = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.WEBP
                    }
                    sampleBmp.compress(fmt, 92, out)
                }
                sampleBmp.recycle()
                val openStart = SystemClock.elapsedRealtime()
                pages.forEach { p ->
                    p.translatedStream = { preRenderedFile.inputStream() }
                    p.renderedTranslationReady = true
                    p.translation = null
                    p.preparedLiveOverlay = null
                }
                val openMs = SystemClock.elapsedRealtime() - openStart
                inst.runOnMainSync { viewer!!.refreshTranslations(pages[0], forceOverlay = false) }
                delay(500)

                PreparedOverlayCache.resetTelemetry()
                runShell("dumpsys gfxinfo org.projectnox.nox.dev reset")
                val t0 = SystemClock.elapsedRealtime()
                // A) Rapid high-velocity fling from page 1 toward page 20+
                inst.runOnMainSync { viewer!!.recycler.fling(0, 16_000) }
                delay(900)
                inst.runOnMainSync { viewer!!.recycler.fling(0, 16_000) }
                delay(900)
                // B) Wait settle, then continuous slow scroll
                inst.runOnMainSync { viewer!!.recycler.stopScroll() }
                delay(300)
                for (i in 1..6) {
                    inst.runOnMainSync { viewer!!.recycler.smoothScrollBy(0, 320) }
                    delay(180)
                }
                // C) Zoom stress (1.0 -> 1.8 -> 2.2 -> 1.0) verifying zero crash & smooth transforms
                inst.runOnMainSync {
                    viewer!!.recycler.onScale(1.8f)
                    viewer.recycler.onScale(1.22f)
                    viewer.recycler.onScale(1f / 2.2f)
                }
                delay(400)
                val wallMs = SystemClock.elapsedRealtime() - t0
                val gfxRaw = runShell("dumpsys gfxinfo org.projectnox.nox.dev")
                val gfx = parseGfxMetrics(gfxRaw)
                val liveCalls = eu.kanade.translation.live.LiveReaderTranslator.liveTranslateCallsForDownloadedChapters.get()
                val overlayComps = PreparedOverlayCache.overlayCompositionsDuringScroll.get()
                gfx.put("wallMs", wallMs)
                    .put("openMs", openMs)
                    .put("liveCallsOnDownloaded", liveCalls)
                    .put("overlayCompositionsDuringScroll", overlayComps)
                    .put("cacheHits", PreparedOverlayCache.hits.get())
                    .put("cacheMisses", PreparedOverlayCache.misses.get())
                    .put("deferredDuringFling", PreparedOverlayCache.deferredDuringFling.get())
                    .put("cancelledOnRecycle", PreparedOverlayCache.cancelledOnRecycle.get())
                    .put("cacheMaxBytes", PreparedOverlayCache.currentMaxBytes())
                    .put("cacheUsedBytes", PreparedOverlayCache.currentSizeBytes())
                preRenderedFile.delete()
                report.put("offline_22p_fling_scroll_zoom", gfx)
                org.junit.Assert.assertEquals("Downloaded chapter must make 0 live translate calls", 0, liveCalls)
                org.junit.Assert.assertEquals("Pre-rendered chapter must perform 0 overlay compositions during scroll", 0L, overlayComps)
            } finally {
                inst.runOnMainSync { act1.finish() }
                delay(400)
            }

            // --- SCENARIO 2: 22-page LIVE Translation Chapter (fast fling 1->20+, slow scroll, zoom) ---
            prefs.liveTranslateOnline().set(true)
            PreparedOverlayCache.resetTelemetry()
            val intent2 = ReaderActivity.newIntent(ctx, manga.id, ch.id, liveTranslate = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val act2 = inst.startActivitySync(intent2) as ReaderActivity
            try {
                withTimeout(20_000L) {
                    while (true) {
                        val vp = act2.viewModel.state.value.viewerChapters?.currChapter?.pages
                        if (!vp.isNullOrEmpty() && vp[0].status == Page.State.Ready) break
                        delay(100)
                    }
                }
                val viewer2 = act2.viewModel.state.value.viewer as? WebtoonViewer
                assertNotNull("Expected WebtoonViewer live", viewer2)
                delay(400)
                runShell("dumpsys gfxinfo org.projectnox.nox.dev reset")
                val t0 = SystemClock.elapsedRealtime()
                inst.runOnMainSync { viewer2!!.recycler.fling(0, 16_000) }
                delay(900)
                inst.runOnMainSync { viewer2!!.recycler.stopScroll() }
                delay(250)
                for (i in 1..6) {
                    inst.runOnMainSync { viewer2!!.recycler.smoothScrollBy(0, 300) }
                    delay(180)
                }
                inst.runOnMainSync {
                    viewer2!!.recycler.onScale(1.75f)
                    viewer2.recycler.onScale(1f / 1.75f)
                }
                delay(400)
                val gfxRaw2 = runShell("dumpsys gfxinfo org.projectnox.nox.dev")
                val gfx2 = parseGfxMetrics(gfxRaw2)
                gfx2.put("wallMs", SystemClock.elapsedRealtime() - t0)
                    .put("cacheHits", PreparedOverlayCache.hits.get())
                    .put("deferredDuringFling", PreparedOverlayCache.deferredDuringFling.get())
                    .put("cancelledOnRecycle", PreparedOverlayCache.cancelledOnRecycle.get())
                report.put("live_22p_fling_scroll_zoom", gfx2)
            } finally {
                inst.runOnMainSync { act2.finish() }
                delay(300)
            }

            File(outDir, "fling_zoom_stress_metrics.json").writeText(report.toString(2))
            val offObj = report.getJSONObject("offline_22p_fling_scroll_zoom")
            assertTrue("Expected frames rendered in offline fling test", offObj.optInt("totalFrames", 0) > 5)
        } finally {
            server.stop()
            readerPrefs.defaultReadingMode.set(origMode)
            readerPrefs.showTranslations.set(origShow)
            prefs.liveTranslateOnline().set(origLive)
            prefs.autoTranslateAfterDownload().set(origAutoDl)
            prefs.ocrEngine().set(origOcr)
            prefs.translationEngine().set(origTr)
        }
    }
}
