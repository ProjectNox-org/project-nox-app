package eu.kanade.translation.presentation

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.AndroidSourceManager
import tachiyomi.domain.source.service.SourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.TranslationRequestOrigin
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.Translation
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.SeriesProperNounProtector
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
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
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
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class Stage1VisualAndJankAndroidTest {

    companion object {
        private const val SOURCE_ID = 918273645199L
    }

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
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(payload)
                            } else {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            }
                            out.flush()
                        }
                    }
                }, "stage1-http-worker").apply { isDaemon = true }.start()
            }
        }, "stage1-http-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private fun saveBmp(bmp: Bitmap, out: File) {
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
    }

    private fun renderSpikyDiagonalConnectedBubblePng(): Bitmap {
        val bmp = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(36, 42, 54))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        fun spikyPath(cx: Float, cy: Float, rx: Float, ry: Float, spikes: Int): Path {
            val p = Path()
            for (i in 0 until spikes * 2) {
                val angle = (i * Math.PI / spikes).toFloat()
                val mod = if (i % 2 == 0) 1.0f else 0.80f
                val x = cx + cos(angle) * rx * mod
                val y = cy + sin(angle) * ry * mod
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            return p
        }
        val lobe1 = spikyPath(290f, 340f, 220f, 175f, 18)
        val lobe2 = spikyPath(605f, 690f, 225f, 185f, 18)
        // Narrow pinched connector bridge joining the two diagonal spiky lobes
        val bridge = Path().apply {
            moveTo(390f, 435f)
            lineTo(445f, 415f)
            lineTo(510f, 555f)
            lineTo(450f, 575f)
            close()
        }
        c.drawPath(lobe1, stroke)
        c.drawPath(lobe2, stroke)
        c.drawPath(bridge, stroke)
        c.drawPath(lobe1, fill)
        c.drawPath(lobe2, fill)
        c.drawPath(bridge, fill)

        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 36f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        c.drawText("WHO TOLD YOU", 290f, 318f, tp)
        c.drawText("TO COME HERE?!", 290f, 366f, tp)
        c.drawText("GET LOST", 605f, 668f, tp)
        c.drawText("RIGHT NOW!", 605f, 716f, tp)
        return bmp
    }

    private fun renderDarkRadialLooseTextPng(): Bitmap {
        val bmp = Bitmap.createBitmap(900, 1100, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(22, 26, 36))
        val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(66, 74, 96)
            strokeWidth = 10f
        }
        for (i in 0 until 36) {
            val a = i * 10.0 * Math.PI / 180.0
            c.drawLine(
                450f,
                550f,
                (450f + cos(a) * 800).toFloat(),
                (550f + sin(a) * 800).toFloat(),
                rayPaint,
            )
        }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 8f
            textSize = 54f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            textSize = 54f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        c.drawText("WHAT A", 450f, 470f, outline)
        c.drawText("WHAT A", 450f, 470f, fill)
        c.drawText("MONSTER!", 450f, 540f, outline)
        c.drawText("MONSTER!", 450f, 540f, fill)
        return bmp
    }

    private fun renderSoloStyleCompositePng(): Bitmap {
        val bmp = Bitmap.createBitmap(920, 1500, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(226, 228, 234))
        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val blackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val blackText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 32f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        // 1. Stepped white rectangular boxes (must remain separate)
        val box1 = RectF(60f, 60f, 460f, 165f)
        val box2 = RectF(320f, 185f, 840f, 295f)
        c.drawRect(box1, whiteFill); c.drawRect(box1, blackStroke)
        c.drawRect(box2, whiteFill); c.drawRect(box2, blackStroke)
        c.drawText("IT WAS AN", box1.centerX(), box1.centerY() + 12f, blackText)
        c.drawText("ORDINARY DAY UNTIL THEN.", box2.centerX(), box2.centerY() + 12f, blackText)

        // 2. Diagonal open-ended white ovals (must stay separate)
        val ov1 = RectF(70f, 360f, 440f, 520f)
        val ov2 = RectF(465f, 545f, 850f, 710f)
        c.drawOval(ov1, whiteFill); c.drawOval(ov1, blackStroke)
        c.drawOval(ov2, whiteFill); c.drawOval(ov2, blackStroke)
        c.drawText("LISTEN CLOSELY,", ov1.centerX(), ov1.centerY() + 10f, blackText)
        c.drawText("DON'T LOOK BACK.", ov2.centerX(), ov2.centerY() + 10f, blackText)

        // 3. Dark anger box with bold-italic top line + regular body below
        val angerBox = RectF(100f, 790f, 820f, 1060f)
        val darkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 22, 28) }
        c.drawRect(angerBox, darkFill)
        val boldItalicTop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
        }
        val normalWhiteBody = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        c.drawText("WHAT'S THERE TO", angerBox.centerX(), 880f, boldItalicTop)
        c.drawText("GET SCARED OF?!", angerBox.centerX(), 965f, normalWhiteBody)

        // 4. Context / proper-noun / short table rows
        val infoBox = RectF(120f, 1130f, 800f, 1420f)
        c.drawRect(infoBox, whiteFill); c.drawRect(infoBox, blackStroke)
        c.drawText("NAME: SUNG JINWOO", 460f, 1195f, blackText)
        c.drawText("HE'S AN E-RANK HUNTER.", 460f, 1255f, blackText)
        c.drawText("INJURY A", 300f, 1340f, blackText)
        c.drawText("MEET.", 620f, 1340f, blackText)
        return bmp
    }

    @Test
    fun stage1_adversarialOcrAndRenderValidation(): Unit = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(targetContext.getExternalFilesDir(null), "stage1_out").apply { mkdirs() }
        val prefs = Injekt.get<TranslationPreferences>()
        val origOcr = prefs.ocrEngine().get()
        val origTr = prefs.translationEngine().get()
        val origConsent = prefs.onlineTranslationConsentGranted().get()
        val origFrom = prefs.translateFromLanguage().get()
        val origTo = prefs.translateToLanguage().get()
        val origSfx = prefs.translateSoundEffects().get()

        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateFromLanguage().set("ENGLISH")
            prefs.translateToLanguage().set("PORTUGUESE")
            prefs.translateSoundEffects().set(true)

            val tm = Injekt.get<TranslationManager>()

            // Case A: Spiky diagonal connected lobes
            val bmpA = renderSpikyDiagonalConnectedBubblePng()
            val fileA = File(targetContext.cacheDir, "s1_case_a.png").also { saveBmp(bmpA, it) }
            bmpA.recycle()
            saveBmp(android.graphics.BitmapFactory.decodeFile(fileA.absolutePath), File(outDir, "case_a_spiky_before.png"))
            val resA = tm.translateLivePage(
                imageFile = fileA,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                mangaTitle = "Stage1 Spiky Audit",
                chapterName = "Ch 168",
                pcServerEngine = null,
            )
            val pageA = resA.page ?: PageTranslation()
            TranslatedPageRenderer.renderPage(targetContext, { fileA.inputStream() }, pageA)?.let { r ->
                saveBmp(r.bitmap, File(outDir, "case_a_spiky_after.png"))
                r.bitmap.recycle()
            }
            assertTrue("Spiky connected lobes should separate into >= 2 blocks, got ${pageA.blocks.size}", pageA.blocks.size >= 2)

            // Case B: Loose white text over dark radial rays
            val bmpB = renderDarkRadialLooseTextPng()
            val fileB = File(targetContext.cacheDir, "s1_case_b.png").also { saveBmp(bmpB, it) }
            bmpB.recycle()
            saveBmp(android.graphics.BitmapFactory.decodeFile(fileB.absolutePath), File(outDir, "case_b_radial_before.png"))
            val resB = tm.translateLivePage(
                imageFile = fileB,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                mangaTitle = "Stage1 Radial Audit",
                chapterName = "Ch 1",
                pcServerEngine = null,
            )
            val pageB = resB.page ?: PageTranslation()
            assertTrue("Loose radial text must be detected and translated", pageB.blocks.any { it.translation.isNotBlank() })
            TranslatedPageRenderer.renderPage(targetContext, { fileB.inputStream() }, pageB)?.let { r ->
                saveBmp(r.bitmap, File(outDir, "case_b_radial_after.png"))
                r.bitmap.recycle()
            }

            // Case C: Solo-Leveling stepped boxes + diagonal ovals + anger top line + proper nouns
            val bmpC = renderSoloStyleCompositePng()
            val fileC = File(targetContext.cacheDir, "s1_case_c.png").also { saveBmp(bmpC, it) }
            bmpC.recycle()
            saveBmp(android.graphics.BitmapFactory.decodeFile(fileC.absolutePath), File(outDir, "case_c_composite_before.png"))
            val resC = tm.translateLivePage(
                imageFile = fileC,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                mangaTitle = "Stage1 Composite Audit",
                chapterName = "Ch 202",
                pcServerEngine = null,
            )
            val pageC = resC.page ?: PageTranslation()
            TranslatedPageRenderer.renderPage(targetContext, { fileC.inputStream() }, pageC)?.let { r ->
                saveBmp(r.bitmap, File(outDir, "case_c_composite_after.png"))
                r.bitmap.recycle()
            }
            val joinedSrc = pageC.blocks.joinToString(" | ") { it.text }.uppercase()
            val joinedTr = pageC.blocks.joinToString(" | ") { it.translation }.uppercase()
            assertFalse("Sung Jinwoo must NOT turn into CANTADO JINWOO: $joinedTr", joinedTr.contains("CANTADO"))
            assertTrue("Top line WHAT'S THERE TO must be recognized, got: $joinedSrc", joinedSrc.contains("WHAT") || joinedSrc.contains("THERE"))
            assertTrue("Stepped + diagonal blocks must NOT collapse into 1 block, got ${pageC.blocks.size}", pageC.blocks.size >= 4)

            val protected = SeriesProperNounProtector.extractRecurringNames(
                listOf("NAME: SUNG JINWOO", "HE'S AN E-RANK HUNTER.", "INJURY A", "MEET."),
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.PORTUGUESE,
            )
            assertTrue(protected.any { it.src.equals("sung jinwoo", ignoreCase = true) })
            assertEquals("Rank E", protected.firstOrNull { it.src.equals("e-rank", ignoreCase = true) }?.dst)

            File(outDir, "adversarial_summary.json").writeText(
                JSONObject()
                    .put("caseA_blocks", pageA.blocks.size)
                    .put("caseB_blocks", pageB.blocks.size)
                    .put("caseC_blocks", pageC.blocks.size)
                    .put("caseC_joinedSrc", joinedSrc)
                    .put("caseC_joinedTr", joinedTr)
                    .toString(2),
            )
            fileA.delete(); fileB.delete(); fileC.delete()
        } finally {
            prefs.ocrEngine().set(origOcr)
            prefs.translationEngine().set(origTr)
            prefs.onlineTranslationConsentGranted().set(origConsent)
            prefs.translateFromLanguage().set(origFrom)
            prefs.translateToLanguage().set(origTo)
            prefs.translateSoundEffects().set(origSfx)
        }
    }

    private fun runShell(cmd: String): String {
        val pfd: ParcelFileDescriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
    }

    @Test
    fun stage1_liveToDownloadCacheAndWebtoonScrollResizeJank(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext: Context = instrumentation.targetContext
        val extRoot = targetContext.getExternalFilesDir(null)!!
        val corpusDir = File(extRoot, "audit_corpus")
        val outDir = File(extRoot, "stage1_out").apply { mkdirs() }

        val prefs = Injekt.get<TranslationPreferences>()
        val readerPrefs = Injekt.get<ReaderPreferences>()
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val translationManager = Injekt.get<TranslationManager>()
        val downloadManager = Injekt.get<DownloadManager>()
        val downloadProvider = Injekt.get<DownloadProvider>()
        val database = Injekt.get<Database>()

        val origLive = prefs.liveTranslateOnline().get()
        val origAutoDl = prefs.autoTranslateAfterDownload().get()
        val origOcr = prefs.ocrEngine().get()
        val origTr = prefs.translationEngine().get()
        val origConsent = prefs.onlineTranslationConsentGranted().get()
        val origMode = readerPrefs.defaultReadingMode.get()
        val origPad = readerPrefs.webtoonSidePadding.get()
        val origShow = readerPrefs.showTranslations.get()

        val corpusFiles = listOf(
            "21_manhwa_solo_leveling_ch1_p8.png",
            "17_manhwa_omniscient_reader_ch1_p1.png",
            "06_manga_kagurabachi_ch1_p11.png",
        ).mapNotNull { File(corpusDir, it).takeIf { f -> f.isFile } }
        assertEquals("Need 3 audit corpus files", 3, corpusFiles.size)

        val routes = mapOf(
            "/s1/p0.png" to corpusFiles[0].readBytes(),
            "/s1/p1.png" to corpusFiles[1].readBytes(),
            "/s1/p2.png" to corpusFiles[2].readBytes(),
        )
        val server = LoopbackHttpServer(routes).apply { start() }
        val baseUrl = "http://127.0.0.1:${server.port}"
        val chUrl = "/s1/ch_${System.currentTimeMillis() % 100_000}"
        val source = LocalHttpTestSource(
            id = SOURCE_ID,
            lang = "en",
            name = "Stage1 Webtoon Source",
            baseUrl = baseUrl,
            chapterPagesMap = mapOf(chUrl to listOf("$baseUrl/s1/p0.png", "$baseUrl/s1/p1.png", "$baseUrl/s1/p2.png")),
        )

        var activity: ReaderActivity? = null
        var manga: Manga? = null
        var ch: Chapter? = null
        try {
            sourceManager.registerTemporaryDebugSource(source)
            manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = SOURCE_ID,
                        url = "/s1/manga_${System.currentTimeMillis() % 10_000}",
                        title = "Stage1 Webtoon Jank Audit",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()
            ch = chapterRepo.addAll(
                listOf(Chapter.create().copy(mangaId = manga.id, url = chUrl, name = "Ch 1", chapterNumber = 1.0, sourceOrder = 0)),
            ).first()

            prefs.liveTranslateOnline().set(true)
            prefs.autoTranslateAfterDownload().set(false)
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateFromLanguage().set("ENGLISH")
            prefs.translateToLanguage().set("PORTUGUESE")
            readerPrefs.defaultReadingMode.set(ReadingMode.WEBTOON.flagValue)
            readerPrefs.webtoonSidePadding.set(0)
            readerPrefs.showTranslations.set(true)

            val intent = ReaderActivity.newIntent(targetContext, manga.id, ch.id, liveTranslate = true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = instrumentation.startActivitySync(intent) as ReaderActivity

            var pages: List<ReaderPage> = emptyList()
            withTimeout(20_000L) {
                while (true) {
                    val vp = activity.viewModel.state.value.viewerChapters?.currChapter?.pages
                    if (!vp.isNullOrEmpty() && vp[0].status == Page.State.Ready) {
                        pages = vp
                        break
                    }
                    delay(100)
                }
            }
            withTimeout(40_000L) {
                while (true) {
                    if (pages[0].translation != null && pages[0].translation!!.blocks.isNotEmpty()) break
                    delay(150)
                }
            }

            // Reset gfxinfo, scroll webtoon smoothly AND exercise webtoonSidePadding slider ticks without rebind stutter
            runShell("dumpsys gfxinfo org.projectnox.nox.dev reset")
            val viewer = activity.viewModel.state.value.viewer as? WebtoonViewer
            assertNotNull("Reader viewer must be WebtoonViewer", viewer)
            val adapterBefore = viewer!!.recycler.adapter
            for (step in 1..10) {
                instrumentation.runOnMainSync {
                    viewer.recycler.smoothScrollBy(0, 320)
                }
                if (step == 3) readerPrefs.webtoonSidePadding.set(15)
                if (step == 6) readerPrefs.webtoonSidePadding.set(25)
                if (step == 9) readerPrefs.webtoonSidePadding.set(10)
                delay(220)
            }
            val adapterAfter = viewer.recycler.adapter
            assertEquals("Padding updates must NOT recreate/swap Webtoon adapter", adapterBefore, adapterAfter)

            val gfxDump = runShell("dumpsys gfxinfo org.projectnox.nox.dev")
            val totalFramesLine = gfxDump.lineSequence().firstOrNull { it.contains("Total frames rendered:") } ?: "n/a"
            val jankyLine = gfxDump.lineSequence().firstOrNull { it.contains("Janky frames:") } ?: "n/a"
            val p50Line = gfxDump.lineSequence().firstOrNull { it.contains("50th percentile:") } ?: "n/a"
            val p90Line = gfxDump.lineSequence().firstOrNull { it.contains("90th percentile:") } ?: "n/a"
            val p95Line = gfxDump.lineSequence().firstOrNull { it.contains("95th percentile:") } ?: "n/a"
            val p99Line = gfxDump.lineSequence().firstOrNull { it.contains("99th percentile:") } ?: "n/a"

            // Wait briefly for cached pages & finish reader before testing Live -> Download cache reuse
            delay(800)
            instrumentation.runOnMainSync { if (!activity!!.isFinishing) activity!!.finish() }
            activity = null
            delay(400)

            val cacheFile = LiveTranslationCache.file(targetContext, ch.id, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE)
            assertTrue("LiveTranslationCache file must be persisted on disk", cacheFile.exists())
            val liveCachedMap = LiveTranslationCache.read(cacheFile).orEmpty()
            assertTrue("At least page 0 must be in LiveTranslationCache, keys=${liveCachedMap.keys}", liveCachedMap.isNotEmpty())

            // Download same chapter & trigger translationManager.translateChapter (Flow B should hit LiveTranslationCache)
            downloadManager.downloadChapters(manga, listOf(ch), autoStart = true)
            val dlDeadline = SystemClock.elapsedRealtime() + 30_000L
            while (SystemClock.elapsedRealtime() < dlDeadline) {
                val done = downloadManager.isChapterDownloaded(ch.name, ch.scanlator, ch.url, manga.title, SOURCE_ID, skipCache = true)
                val active = downloadManager.queueState.value.any { it.chapter.id == ch.id && it.status != Download.State.DOWNLOADED }
                if (done && !active) break
                delay(100)
            }

            val tFlowB = SystemClock.elapsedRealtime()
            translationManager.translateChapter(manga, ch, TranslationRequestOrigin.USER_ACTION)
            var st = Translation.State.NOT_TRANSLATED
            val trDeadline = SystemClock.elapsedRealtime() + 60_000L
            while (SystemClock.elapsedRealtime() < trDeadline) {
                st = translationManager.getChapterTranslationStatus(ch.id, ch.name, ch.scanlator, manga.title, SOURCE_ID)
                if (st == Translation.State.TRANSLATED && !translationManager.isRunning) break
                delay(120)
            }
            val flowBMs = SystemClock.elapsedRealtime() - tFlowB
            assertEquals("Flow B must complete cleanly with LiveTranslationCache hit", Translation.State.TRANSLATED, st)

            val perfTag = Injekt.get<eu.kanade.domain.ui.UiPreferences>().performanceProfile.get().name
            File(outDir, "jank_and_cache_metrics.json").writeText(
                JSONObject()
                    .put("performanceMode", perfTag)
                    .put("totalFramesLine", totalFramesLine.trim())
                    .put("jankyFramesLine", jankyLine.trim())
                    .put("p50Line", p50Line.trim())
                    .put("p90Line", p90Line.trim())
                    .put("p95Line", p95Line.trim())
                    .put("p99Line", p99Line.trim())
                    .put("liveCachedKeys", JSONArray(liveCachedMap.keys.toList()))
                    .put("flowBTotalMs", flowBMs)
                    .toString(2),
            )
        } finally {
            activity?.let { act ->
                instrumentation.runOnMainSync { if (!act.isFinishing) act.finish() }
            }
            server.stop()
            runCatching {
                if (manga != null && ch != null) {
                    downloadManager.deleteChapters(listOf(ch), manga, source)
                    translationManager.deleteTranslation(ch, manga, source)
                    downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source)?.delete()
                    LiveTranslationCache.clearChapter(targetContext, ch.id)
                    chapterRepo.removeChaptersWithIds(listOf(ch.id))
                    database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID), keepReadManga = 0L)
                }
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID)
            prefs.liveTranslateOnline().set(origLive)
            prefs.autoTranslateAfterDownload().set(origAutoDl)
            prefs.ocrEngine().set(origOcr)
            prefs.translationEngine().set(origTr)
            prefs.onlineTranslationConsentGranted().set(origConsent)
            readerPrefs.defaultReadingMode.set(origMode)
            readerPrefs.webtoonSidePadding.set(origPad)
            readerPrefs.showTranslations.set(origShow)
        }
    }
}
