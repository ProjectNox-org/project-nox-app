package eu.kanade.translation.presentation

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonStripImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationProvider
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.live.LiveTranslationEditorHelper
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class Rodada053LiveAndSplitE2EAndroidTest {

    companion object {
        private const val SOURCE_ID = 918273645153L
        private const val MANGA_URL = "/rodada053/live/series"
    }

    private class LocalLiveComicSource(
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

    private class LoopbackHttpServer(private val routes: Map<String, ByteArray>) {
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
                                val mime = if (payload.size > 4 && payload[0] == 0x89.toByte()) "image/png" else "image/jpeg"
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(payload)
                            } else {
                                val nf = "Not Found".toByteArray()
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${nf.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(nf)
                            }
                            out.flush()
                        }
                    }
                }, "nox-live-http-worker").apply { isDaemon = true }.start()
            }
        }, "nox-live-http-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private fun renderStarryDialoguePng(topLine: String, secondLine: String = ""): ByteArray {
        val bmp = Bitmap.createBitmap(900, 1400, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(34, 18, 56))
        val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(210, 195, 255) }
        for (i in 0..45) {
            c.drawCircle(((i * 197) % 880 + 10).toFloat(), ((i * 313) % 1360 + 20).toFloat(), ((i % 3) + 1.5f), starPaint)
        }
        val bubble = RectF(170f, 220f, 730f, 430f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 5f }
        c.drawOval(bubble, fill)
        c.drawOval(bubble, stroke)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 44f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        if (secondLine.isBlank()) {
            c.drawText(topLine, bubble.centerX(), bubble.centerY() + 14f, tp)
        } else {
            c.drawText(topLine, bubble.centerX(), bubble.centerY() - 16f, tp)
            c.drawText(secondLine, bubble.centerX(), bubble.centerY() + 42f, tp)
        }
        return ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
            bmp.recycle()
            it.toByteArray()
        }
    }

    private fun renderDualBubblePng(): ByteArray {
        val bmp = Bitmap.createBitmap(900, 1400, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(240, 240, 240))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 5f }
        val b1 = RectF(70f, 160f, 420f, 360f)
        val b2 = RectF(480f, 180f, 830f, 380f)
        c.drawOval(b1, fill); c.drawOval(b1, stroke)
        c.drawOval(b2, fill); c.drawOval(b2, stroke)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 36f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        c.drawText("WAIT A MINUTE!", b1.centerX(), b1.centerY() + 12f, tp)
        c.drawText("WHAT DID YOU SAY?", b2.centerX(), b2.centerY() + 12f, tp)
        return ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
            bmp.recycle()
            it.toByteArray()
        }
    }

    private fun corpusBytes(relPath: String, fallback: () -> ByteArray): ByteArray {
        val extDir = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
        val f = extDir?.let { File(it, "rodada051_corpus/$relPath") }
        return if (f != null && f.exists() && f.length() > 1024L) f.readBytes() else fallback()
    }

    @Test
    fun realOnlineReaderLiveTranslationAcrossChaptersAndScroll(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val extDir = targetContext.getExternalFilesDir(null)!!
        val stageFile = File(extDir, "rodada053_live_stage.txt")
        val resultFile = File(extDir, "rodada053_live_online_result.json")

        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val readerPrefs = Injekt.get<ReaderPreferences>()
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val database = Injekt.get<Database>()

        val origLive = translationPrefs.liveTranslateOnline().get()
        val origAutoDl = translationPrefs.autoTranslateAfterDownload().get()
        val origOcr = translationPrefs.ocrEngine().get()
        val origTr = translationPrefs.translationEngine().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()
        val origFrom = translationPrefs.translateFromLanguage().get()
        val origTo = translationPrefs.translateToLanguage().get()
        val origShow = readerPrefs.showTranslations.get()
        val origReadingMode = readerPrefs.defaultReadingMode.get()

        fun isPageDecodedOnViewer(root: android.view.View?): Boolean {
            if (root == null) return false
            val q = ArrayDeque<android.view.View>()
            q.add(root)
            while (q.isNotEmpty()) {
                val v = q.removeFirst()
                if (v is SubsamplingScaleImageView && v.isReady && v.scale > 0f && v.sWidth > 0) return true
                if (v is WebtoonStripImageView && v.imageWidth > 0 && v.height > 0) return true
                if (v is android.view.ViewGroup) {
                    for (i in 0 until v.childCount) q.add(v.getChildAt(i))
                }
            }
            return false
        }

        suspend fun waitPageDecoded(act: ReaderActivity, timeoutMs: Long = 8_000L) {
            withTimeout(timeoutMs) {
                while (true) {
                    var ready = false
                    instrumentation.runOnMainSync {
                        ready = isPageDecodedOnViewer(act.window?.decorView)
                    }
                    if (ready) break
                    delay(80)
                }
            }
            instrumentation.waitForIdleSync()
            delay(350)
        }

        suspend fun waitOverlaySettled(act: ReaderActivity, page: ReaderPage) {
            withTimeout(35_000L) {
                while (true) {
                    val tr = page.translation
                    if (tr != null && tr.blocks.any { it.translation.isNotBlank() }) break
                    delay(150)
                }
            }
            withTimeout(4_000L) {
                while (act.viewModel.liveTranslateWaitingPage.value != null) {
                    delay(80)
                }
            }
            instrumentation.waitForIdleSync()
            delay(850)
        }

        val routes = mapOf(
            "/r053/ch1_p1.png" to renderStarryDialoguePng("SO, I HELPED YOU."),
            "/r053/ch1_p2.png" to corpusBytes("sl_189/ch_1/005.png") { renderStarryDialoguePng("WHAT IS YOUR NAME?", "SUNG JINWOO.") },
            "/r053/ch1_p3.png" to corpusBytes("sl_189/ch_1/017.png") { renderStarryDialoguePng("LISTEN UP, EVERYONE!", "LET'S MOVE OUT.") },
            "/r053/ch2_p1.png" to corpusBytes("bw_kagurabachi/ch_1/011.png") { renderStarryDialoguePng("IT CANNOT BE!", "HOW DID YOU AVOID THAT?!") },
        )
        val server = LoopbackHttpServer(routes).apply { start() }
        val baseUrl = "http://127.0.0.1:${server.port}"
        val runTag = System.currentTimeMillis() % 100_000L
        val ch1Url = "/r053/ch1_$runTag"
        val ch2Url = "/r053/ch2_$runTag"
        val source = LocalLiveComicSource(
            id = SOURCE_ID,
            lang = "en",
            name = "Rodada053 Live Test Source",
            baseUrl = baseUrl,
            chapterPagesMap = mapOf(
                ch1Url to listOf("$baseUrl/r053/ch1_p1.png", "$baseUrl/r053/ch1_p2.png", "$baseUrl/r053/ch1_p3.png"),
                ch2Url to listOf("$baseUrl/r053/ch2_p1.png"),
            ),
        )

        var activity: ReaderActivity? = null
        var manga: Manga? = null
        try {
            sourceManager.registerTemporaryDebugSource(source)
            mangaRepo.getMangaByUrlAndSourceId(MANGA_URL, SOURCE_ID)?.let { oldM ->
                val chs = chapterRepo.getChapterByMangaId(oldM.id)
                if (chs.isNotEmpty()) chapterRepo.removeChaptersWithIds(chs.map { it.id })
                database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID), keepReadManga = 0L)
            }

            manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = SOURCE_ID,
                        url = MANGA_URL,
                        title = "Rodada053 Live Online $runTag",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()
            val chapters = chapterRepo.addAll(
                listOf(
                    Chapter.create().copy(mangaId = manga.id, url = ch1Url, name = "Online Cap. 1", chapterNumber = 1.0, sourceOrder = 0),
                    Chapter.create().copy(mangaId = manga.id, url = ch2Url, name = "Online Cap. 2", chapterNumber = 2.0, sourceOrder = 1),
                ),
            )
            val ch1 = chapters[0]

            LiveTranslationCache.file(
                targetContext,
                ch1.id,
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.PORTUGUESE,
            ).delete()

            translationPrefs.liveTranslateOnline().set(true)
            translationPrefs.autoTranslateAfterDownload().set(false)
            translationPrefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.onlineTranslationConsentGranted().set(true)
            translationPrefs.translateFromLanguage().set("ENGLISH")
            translationPrefs.translateToLanguage().set("PORTUGUESE")
            readerPrefs.showTranslations.set(true)

            val tStart = System.currentTimeMillis()
            val intent = ReaderActivity.newIntent(targetContext, manga.id, ch1.id, liveTranslate = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = instrumentation.startActivitySync(intent) as ReaderActivity

            var pages: List<ReaderPage> = emptyList()
            withTimeout(15_000L) {
                while (true) {
                    val viewerPages = activity.viewModel.state.value.viewerChapters?.currChapter?.pages
                    if (!viewerPages.isNullOrEmpty() && viewerPages[0].status == eu.kanade.tachiyomi.source.model.Page.State.Ready) {
                        pages = viewerPages
                        break
                    }
                    delay(120)
                }
            }
            val actRef = activity!!
            val openMs = System.currentTimeMillis() - tStart
            val hasBlockingLoadingDialog = actRef.viewModel.state.value.dialog is eu.kanade.tachiyomi.ui.reader.ReaderViewModel.Dialog.Loading
            assertFalse("Reader must NOT show blocking loading dialog after page loaded", hasBlockingLoadingDialog)
            waitPageDecoded(actRef)
            stageFile.writeText("1_open")
            delay(1500)

            // Wait for page 1 live translation ("SO, I HELPED YOU.")
            waitOverlaySettled(actRef, pages[0])
            val p1Ms = System.currentTimeMillis() - tStart
            val p1Translations = pages[0].translation!!.blocks.map { it.text to it.translation }
            assertTrue(
                "Page 1 must translate 'SO, I HELPED YOU.' out of English: $p1Translations",
                p1Translations.any { (_, pt) ->
                    pt.isNotBlank() && !pt.equals("SO, I HELPED YOU.", ignoreCase = true)
                },
            )
            stageFile.writeText("2_p1_translated")
            delay(1500)

            // Scroll / advance to page 2 and verify live overlay renders cleanly
            instrumentation.runOnMainSync {
                actRef.viewModel.state.value.viewer?.moveToPage(pages[1])
                actRef.onPageSelected(pages[1])
            }
            waitOverlaySettled(actRef, pages[1])
            val p2Ms = System.currentTimeMillis() - tStart
            stageFile.writeText("3_p2_translated")
            delay(1500)

            // Scroll / advance to page 3 and verify live translation continues seamlessly
            instrumentation.runOnMainSync {
                actRef.viewModel.state.value.viewer?.moveToPage(pages[2])
                actRef.onPageSelected(pages[2])
            }
            waitOverlaySettled(actRef, pages[2])
            val p3Ms = System.currentTimeMillis() - tStart
            stageFile.writeText("4_p3_translated")
            delay(1500)

            val p2Translations = pages[1].translation!!.blocks.filter { it.translation.isNotBlank() }.map { it.text to it.translation }
            val p3Translations = pages[2].translation!!.blocks.filter { it.translation.isNotBlank() }.map { it.text to it.translation }

            // Also verify Webtoon / Long Strip online live mode with clean visual overlay
            val ch2 = chapters[1]
            LiveTranslationCache.file(
                targetContext,
                ch2.id,
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.PORTUGUESE,
            ).delete()
            instrumentation.runOnMainSync {
                if (!actRef.isFinishing) actRef.finish()
            }
            delay(400)
            readerPrefs.defaultReadingMode.set(ReadingMode.WEBTOON.flagValue)
            val webtoonIntent = ReaderActivity.newIntent(targetContext, manga.id, ch2.id, liveTranslate = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val wtAct = instrumentation.startActivitySync(webtoonIntent) as ReaderActivity
            activity = wtAct
            var wtPages: List<ReaderPage> = emptyList()
            withTimeout(15_000L) {
                while (true) {
                    val viewerPages = wtAct.viewModel.state.value.viewerChapters?.currChapter?.pages
                    if (!viewerPages.isNullOrEmpty() && viewerPages[0].status == Page.State.Ready) {
                        wtPages = viewerPages
                        break
                    }
                    delay(120)
                }
            }
            waitPageDecoded(wtAct)
            waitOverlaySettled(wtAct, wtPages[0])
            stageFile.writeText("5_webtoon_translated")
            delay(1500)

            val wtTranslations = wtPages[0].translation!!.blocks.filter { it.translation.isNotBlank() }.map { it.text to it.translation }

            val json = JSONObject()
                .put("openMs", openMs)
                .put("p1TranslatedMs", p1Ms)
                .put("p2TranslatedMs", p2Ms)
                .put("p3TranslatedMs", p3Ms)
                .put("hasBlockingLoadingDialog", hasBlockingLoadingDialog)
                .put("liveActive", wtAct.viewModel.liveTranslateActive.value)
                .put(
                    "page1Blocks",
                    JSONArray(p1Translations.map { (s, t) -> JSONObject().put("src", s).put("tr", t) }),
                )
                .put(
                    "page2Blocks",
                    JSONArray(p2Translations.take(8).map { (s, t) -> JSONObject().put("src", s).put("tr", t) }),
                )
                .put(
                    "page3Blocks",
                    JSONArray(p3Translations.take(8).map { (s, t) -> JSONObject().put("src", s).put("tr", t) }),
                )
                .put(
                    "webtoonBlocks",
                    JSONArray(wtTranslations.map { (s, t) -> JSONObject().put("src", s).put("tr", t) }),
                )
                .put("page2BlocksCount", pages[1].translation!!.blocks.size)
                .put("page3BlocksCount", pages[2].translation!!.blocks.size)
            resultFile.writeText(json.toString(2))
        } finally {
            activity?.let { act ->
                instrumentation.runOnMainSync {
                    if (!act.isFinishing) act.finish()
                }
            }
            server.stop()
            runCatching {
                manga?.let { m ->
                    val chs = chapterRepo.getChapterByMangaId(m.id)
                    if (chs.isNotEmpty()) chapterRepo.removeChaptersWithIds(chs.map { it.id })
                    database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID), keepReadManga = 0L)
                }
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID)
            translationPrefs.liveTranslateOnline().set(origLive)
            translationPrefs.autoTranslateAfterDownload().set(origAutoDl)
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.translationEngine().set(origTr)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
            translationPrefs.translateFromLanguage().set(origFrom)
            translationPrefs.translateToLanguage().set(origTo)
            readerPrefs.showTranslations.set(origShow)
            readerPrefs.defaultReadingMode.set(origReadingMode)
        }
    }

    @Test
    fun realAndroidTranslateDeleteThenSplitBallonsFlowAB(): Unit = runBlocking {
        val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val translationManager = Injekt.get<TranslationManager>()
        val translationProvider = Injekt.get<TranslationProvider>()
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager

        val origEngine = translationPrefs.translationEngine().get()
        translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)

        val dummySource = LocalLiveComicSource(
            id = SOURCE_ID + 1L,
            lang = "en",
            name = "Rodada053 Split Test Source",
            baseUrl = "http://127.0.0.1:1",
            chapterPagesMap = emptyMap(),
        )
        sourceManager.registerTemporaryDebugSource(dummySource)
        val mangaTitle = "Rodada053 SplitFlow Manga"
        val chapterName = "Cap Split 1"
        val pageKey = "001.png"

        try {
            val leftSrc = TranslationRegion(70f, 160f, 350f, 200f)
            val rightSrc = TranslationRegion(480f, 180f, 350f, 200f)
            val mask = DbnetCleanupMask.fromRuns(
                900,
                1400,
                intArrayOf(
                    240, 120, 220,
                    240, 520, 240,
                ),
            )
            fun makeMergedBlock() = TranslationBlock(
                text = "WAIT A MINUTE! WHAT DID YOU SAY?",
                translation = "Espere um minuto! O que você disse?",
                x = 70f,
                y = 160f,
                width = 760f,
                height = 220f,
                symHeight = 32f,
                symWidth = 22f,
                angle = 0f,
                layoutRegion = TranslationRegion(60f, 150f, 780f, 240f),
                cleanupRegion = TranslationRegion(65f, 155f, 770f, 230f),
                balloonDetected = true,
                sourceRegions = listOf(leftSrc, rightSrc),
                sourceTexts = listOf("WAIT A MINUTE!", "WHAT DID YOU SAY?"),
                sourceCleanupRegions = listOf(leftSrc, rightSrc),
                dbnetCleanupMask = mask,
                bubblePopCleanupMask = mask,
                balloonCompartmentId = 1,
            )

            // --- FLOW A (LiveTranslationEditorHelper + WebtoonTranslationsView) ---
            val livePage = ReaderPage(0).apply {
                chapter = ReaderChapter(eu.kanade.tachiyomi.data.database.models.ChapterImpl().apply {
                    id = 999053L
                    name = chapterName
                })
                translation = PageTranslation(blocks = mutableListOf(makeMergedBlock()), imgWidth = 900f, imgHeight = 1400f)
            }
            var commitCount = 0
            val liveEditor = LiveTranslationEditorHelper.createEditor(
                scope = this,
                preferences = translationPrefs,
                mangaTitle = mangaTitle,
                chapterName = chapterName,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                page = livePage,
                commitUpdate = { updated ->
                    commitCount++
                    livePage.translation = updated
                },
            )
            val view = WebtoonTranslationsView(
                context = targetContext,
                translation = livePage.translation!!,
                editor = liveEditor,
            )
            // 1. Delete translation
            val delDone = CompletableDeferred<Result<Unit>>()
            liveEditor.deleteTranslation(0) { delDone.complete(it) }
            assertTrue(delDone.await().isSuccess)
            assertEquals("Flow A must keep cleared block instead of wiping masks/coords", 1, livePage.translation!!.blocks.size)
            val clearedA = livePage.translation!!.blocks[0]
            assertEquals("", clearedA.translation)
            assertNotNull(clearedA.dbnetCleanupMask)
            assertNotNull(clearedA.bubblePopCleanupMask)
            assertEquals(2, clearedA.sourceRegions.size)
            assertEquals(2, clearedA.sourceTexts.size)
            // Hit-testing on cleared block must still open editor even when !isVisible
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertTrue("Editor must remain hittable after deleting translation", view.openBlockEditorAt(200f, 260f))
            }

            // 2. Split balloons on cleared block (fragment split)
            val splitDone = CompletableDeferred<Result<List<TranslationBlock>>>()
            liveEditor.splitAndRetranslate(0, 0) { splitDone.complete(it) }
            val splitRes = splitDone.await()
            assertTrue("Split after delete failed: ${splitRes.exceptionOrNull()}", splitRes.isSuccess)
            val parts = splitRes.getOrThrow()
            assertEquals(2, parts.size)
            assertEquals("WAIT A MINUTE!", parts[0].text)
            assertEquals("WHAT DID YOU SAY?", parts[1].text)
            assertNotNull(parts[0].dbnetCleanupMask)
            assertNotNull(parts[1].dbnetCleanupMask)
            assertTrue(parts[0].layoutRegion!!.x + parts[0].layoutRegion!!.width <= parts[1].layoutRegion!!.x)

            // --- FLOW B (TranslationManager on-disk JSON + TranslatedPageRenderer) ---
            val mangaDir = translationProvider.getMangaDir(mangaTitle, dummySource)
            val trFile = mangaDir.createFile(translationProvider.getTranslationFileName(chapterName, null))!!
            val initialPages = mapOf(pageKey to PageTranslation(blocks = mutableListOf(makeMergedBlock()), imgWidth = 900f, imgHeight = 1400f))
            targetContext.contentResolver.openOutputStream(trFile.uri, "wt")!!.use { out ->
                out.write(Json.encodeToString(initialPages).encodeToByteArray())
            }
            val flowBEditor = translationManager.createPageEditor(chapterName, null, mangaTitle, dummySource, pageKey)
            val bDel = CompletableDeferred<Result<Unit>>()
            flowBEditor.deleteTranslation(0) { bDel.complete(it) }
            assertTrue(bDel.await().isSuccess)

            val afterDeleteJson = targetContext.contentResolver.openInputStream(trFile.uri)!!.bufferedReader().readText()
            val afterDeletePage = Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, PageTranslation>>(afterDeleteJson)[pageKey]!!
            assertEquals(1, afterDeletePage.blocks.size)
            assertEquals("", afterDeletePage.blocks[0].translation)
            assertNotNull(afterDeletePage.blocks[0].dbnetCleanupMask)
            assertNotNull(afterDeletePage.blocks[0].bubblePopCleanupMask)
            assertEquals(2, afterDeletePage.blocks[0].sourceRegions.size)

            val bSplit = CompletableDeferred<Result<List<TranslationBlock>>>()
            flowBEditor.splitBlock(0, true) { bSplit.complete(it) }
            assertTrue(bSplit.await().isSuccess)

            val afterSplitJson = targetContext.contentResolver.openInputStream(trFile.uri)!!.bufferedReader().readText()
            val afterSplitPage = Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, PageTranslation>>(afterSplitJson)[pageKey]!!
            assertEquals(2, afterSplitPage.blocks.size)
            assertEquals(listOf(leftSrc), afterSplitPage.blocks[0].sourceRegions)
            assertEquals(listOf(rightSrc), afterSplitPage.blocks[1].sourceRegions)
            assertNotNull(afterSplitPage.blocks[0].dbnetCleanupMask)
            assertNotNull(afterSplitPage.blocks[1].dbnetCleanupMask)

            val rendered = TranslatedPageRenderer.renderPage(
                context = targetContext,
                openSourceStream = { renderDualBubblePng().inputStream() },
                page = afterSplitPage,
            )
            assertNotNull("Rendered split page must produce bitmap", rendered)
            rendered?.bitmap?.recycle()
        } finally {
            runCatching {
                translationProvider.findTranslationFile(chapterName, null, mangaTitle, dummySource)?.delete()
                translationProvider.findMangaDir(mangaTitle, dummySource)?.delete()
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID + 1L)
            translationPrefs.translationEngine().set(origEngine)
        }
    }

    @Test
    fun bloco1_real10PageCorpusVisualAuditAndLivePrefetchBenchmark(): Unit = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val extRoot = targetContext.getExternalFilesDir(null)!!
        val corpusDir = File(extRoot, "audit_corpus")
        val outDir = File(extRoot, "audit_out").apply {
            deleteRecursively()
            mkdirs()
        }
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val origEngine = translationPrefs.translationEngine().get()
        val origOcr = translationPrefs.ocrEngine().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()
        val origSfx = translationPrefs.translateSoundEffects().get()
        val origLive = translationPrefs.liveTranslateOnline().get()

        try {
            translationPrefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.onlineTranslationConsentGranted().set(true)
            translationPrefs.translateSoundEffects().set(true)
            translationPrefs.liveTranslateOnline().set(true)

            val translationManager = Injekt.get<TranslationManager>()
            val imageFiles = corpusDir.listFiles()
                ?.filter { it.isFile && (it.extension.equals("png", true) || it.extension.equals("jpg", true) || it.extension.equals("webp", true)) }
                ?.sortedBy { it.name }
                .orEmpty()
            assertTrue("Expected >= 8 real audit pages in ${corpusDir.absolutePath}, got ${imageFiles.size}", imageFiles.size >= 8)

            val metricsArr = JSONArray()
            for ((idx, imgFile) in imageFiles.take(10).withIndex()) {
                val tmpCopy = File(targetContext.cacheDir, "audit_${idx}_${imgFile.name}")
                imgFile.copyTo(tmpCopy, overwrite = true)
                val t0 = android.os.SystemClock.elapsedRealtime()
                val res = translationManager.translateLivePage(
                    imageFile = tmpCopy,
                    fromLang = TextRecognizerLanguage.ENGLISH,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    mangaTitle = "Audit Corpus $idx",
                    chapterName = "Ch 1",
                    pcServerEngine = null,
                )
                val liveElapsedMs = android.os.SystemClock.elapsedRealtime() - t0
                tmpCopy.delete()

                val page = res.page ?: PageTranslation()
                val beforeOut = File(outDir, "${imgFile.nameWithoutExtension}_before.png")
                imgFile.copyTo(beforeOut, overwrite = true)

                val rendered = TranslatedPageRenderer.renderPage(
                    context = targetContext,
                    openSourceStream = { imgFile.inputStream() },
                    page = page,
                )
                if (rendered != null) {
                    val afterOut = File(outDir, "${imgFile.nameWithoutExtension}_after.png")
                    afterOut.outputStream().use { out ->
                        rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    rendered.bitmap.recycle()
                }
                metricsArr.put(
                    JSONObject().apply {
                        put("index", idx)
                        put("file", imgFile.name)
                        put("liveMs", liveElapsedMs)
                        put("blocks", page.blocks.size)
                        put("balloons", page.blocks.count { it.balloonDetected })
                        put("allFit", rendered?.blockMetrics?.all { it.fitsInsideBubble } ?: true)
                        put(
                            "sampleTranslations",
                            JSONArray(page.blocks.map { "${it.regionType}: ${it.translation.take(60)}" }),
                        )
                    },
                )
            }
            File(outDir, "timings.json").writeText(metricsArr.toString(2))
            assertTrue(File(outDir, "timings.json").exists())
        } finally {
            translationPrefs.translationEngine().set(origEngine)
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
            translationPrefs.translateSoundEffects().set(origSfx)
            translationPrefs.liveTranslateOnline().set(origLive)
        }
    }
}
