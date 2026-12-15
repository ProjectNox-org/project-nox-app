package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.download.DownloadCache
import tachiyomi.data.Database
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.AutoTranslateDownloadPolicy
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.TranslationRequestOrigin
import eu.kanade.translation.live.LiveReaderTranslator
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.model.ManualTranslationPosition
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.Translation
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

@RunWith(AndroidJUnit4::class)
class Rodada051RealCorpusE2EAndroidTest {

    companion object {
        private const val TEST_SOURCE_ID = 9_951_000_001L
    }

    private class CorpusHttpSource(
        override val id: Long,
        override val lang: String,
        override val name: String,
        override val baseUrl: String,
        private val pagesByChapterUrl: Map<String, List<String>>,
    ) : HttpSource() {
        override val supportsLatest: Boolean = false
        override val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(emptyList(), false)
        override suspend fun getPageList(chapter: SChapter): List<Page> =
            pagesByChapterUrl[chapter.url].orEmpty().mapIndexed { i, url -> Page(i, url, url) }
        override fun imageRequest(page: Page): Request = Request.Builder().url(page.imageUrl!!).build()
    }

    private class LocalFileHttpServer(private val routes: Map<String, File>) {
        private val running = AtomicBoolean(true)
        private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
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
                            val file = routes[path]
                            val out = client.getOutputStream()
                            if (file != null && file.isFile) {
                                val bytes = file.readBytes()
                                val mime = when (file.extension.lowercase()) {
                                    "png" -> "image/png"
                                    "webp" -> "image/webp"
                                    else -> "image/jpeg"
                                }
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(bytes)
                            } else {
                                val nf = "Not Found".toByteArray()
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${nf.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(nf)
                            }
                            out.flush()
                        }
                    }
                }, "nox-051-http-worker").apply { isDaemon = true }.start()
            }
        }, "nox-051-http-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private class LocalDiskPageLoader(
        private val files: List<File>,
        private val readerChapter: ReaderChapter,
    ) : PageLoader() {
        override var isLocal: Boolean = false

        override suspend fun getPages(): List<ReaderPage> {
            return files.mapIndexed { idx, file ->
                ReaderPage(
                    index = idx,
                    url = file.name,
                    imageUrl = file.toURI().toString(),
                    stream = { file.inputStream() },
                    pageKey = file.name,
                ).apply {
                    chapter = readerChapter
                    status = Page.State.Ready
                }
            }
        }
    }

    private fun countUntranslatedEnglish(page: PageTranslation?): Int {
        if (page == null) return 0
        val stopWords = listOf("the", "and", "you", "what", "that", "this", "have", "with", "not", "for", "are", "from", "wait", "stop", "don't", "can't", "will")
        return page.blocks.count { b ->
            val src = b.text.trim()
            val tr = b.translation.trim()
            if (src.length < 6) return@count false
            if (tr.isBlank()) return@count true
            if (src.equals(tr, ignoreCase = true) && src.count { it.isLetter() } >= 4) {
                val lower = tr.lowercase()
                stopWords.any { w -> Regex("\\b$w\\b").containsMatchIn(lower) }
            } else {
                false
            }
        }
    }

    private fun saveSideBySideComposite(
        context: Context,
        destFile: File,
        label: String,
        originalFile: File,
        flowAPage: PageTranslation?,
        flowAStream: (() -> java.io.InputStream)?,
        flowBStream: (() -> java.io.InputStream)?,
    ) {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val orig = BitmapFactory.decodeFile(originalFile.absolutePath, opts) ?: return
        val live = flowAStream?.let { s -> runCatching { s().use { BitmapFactory.decodeStream(it, null, opts) } }.getOrNull() }
            ?: flowAPage?.takeIf { p -> p.blocks.any { it.translation.isNotBlank() } }?.let { p ->
                runCatching {
                    eu.kanade.translation.presentation.TranslatedPageRenderer.renderPage(
                        context = context,
                        openSourceStream = { originalFile.inputStream() },
                        page = p,
                    )?.bitmap
                }.getOrNull()
            }
        val down = flowBStream?.let { s -> runCatching { s().use { BitmapFactory.decodeStream(it, null, opts) } }.getOrNull() }

        val panelW = 540
        val headerH = 56
        val gap = 12
        val aspect = orig.height.toFloat() / orig.width.coerceAtLeast(1)
        val panelH = (panelW * aspect).toInt().coerceIn(360, 1480)
        val totalW = panelW * 3 + gap * 4
        val totalH = headerH + panelH + 20

        val out = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(20, 22, 28))

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val headers = listOf("ORIGINAL | $label", "TEMPO REAL (FLOW A)", "BAIXADO (FLOW B)")
        val bitmaps = listOf(orig, live ?: orig, down ?: orig)

        for (i in 0..2) {
            val left = gap + i * (panelW + gap)
            c.drawText(headers[i].take(40), left.toFloat(), 36f, titlePaint)
            val bmp = bitmaps[i]
            val dst = Rect(left, headerH, left + panelW, headerH + panelH)
            c.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            if (live == null && i == 1 || down == null && i == 2) {
                val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(180, 200, 40, 40)
                }
                c.drawRect(Rect(left + 12, headerH + 12, left + 260, headerH + 54), warnPaint)
                c.drawText("SEM PRE-RENDER", left + 22f, headerH + 41f, titlePaint)
            }
        }

        destFile.parentFile?.mkdirs()
        FileOutputStream(destFile).use { fos ->
            out.compress(Bitmap.CompressFormat.PNG, 90, fos)
        }
        out.recycle()
        orig.recycle()
        live?.recycle()
        down?.recycle()
    }

    @Test
    fun runReal14WorkCorpusFlowAFlowBAndManualEdits(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val extDir = context.getExternalFilesDir(null)!!
        val corpusRoot = File(extDir, "rodada051_corpus")
        val manifestFile = File(corpusRoot, "manifest.json")
        assertTrue("Corpus manifest missing at ${manifestFile.absolutePath}", manifestFile.isFile)

        val sideBySideDir = File(extDir, "rodada051_side_by_side").apply { mkdirs() }
        val manifest = JSONObject(manifestFile.readText())
        val worksArr = manifest.getJSONArray("works")

        val rangeArg = InstrumentationRegistry.getArguments().getString("work_range")
        val targetChArg = InstrumentationRegistry.getArguments().getString("target_ch")?.toIntOrNull()
        val targetPagesArg = InstrumentationRegistry.getArguments().getString("target_pages")
            ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
        val (startIdx, endIdx) = if (!rangeArg.isNullOrBlank() && rangeArg.contains("-")) {
            val parts = rangeArg.split("-")
            (parts[0].toIntOrNull() ?: 0) to (parts[1].toIntOrNull() ?: (worksArr.length() - 1))
        } else {
            0 to (worksArr.length() - 1)
        }

        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val downloadManager = Injekt.get<DownloadManager>()
        val downloadProvider = Injekt.get<DownloadProvider>()
        val downloadCache = Injekt.get<DownloadCache>()
        val translationManager = Injekt.get<TranslationManager>()
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val downloadPrefs = Injekt.get<DownloadPreferences>()
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val database = Injekt.get<Database>()

        val origOcr = translationPrefs.ocrEngine().get()
        val origTrans = translationPrefs.translationEngine().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()
        val origPreRender = translationPrefs.preRenderDownloadedTranslations().get()
        val origFrom = translationPrefs.translateFromLanguage().get()
        val origTo = translationPrefs.translateToLanguage().get()
        val origAutoDl = translationPrefs.autoTranslateAfterDownload().get()
        val origSaveCbz = downloadPrefs.saveChaptersAsCBZ.get()

        val worksReport = JSONArray()
        var totalChaptersTested = 0
        var totalPagesTested = 0
        var totalFlowABlocks = 0
        var totalFlowBBlocks = 0
        var totalFlowAUntranslated = 0
        var totalFlowBUntranslated = 0
        var totalFlowAStalls = 0
        var totalCompositesSaved = 0
        var manualChecksOk = false

        val progressLog = File(extDir, "rodada051_corpus_progress.log")
        if (startIdx == 0) progressLog.writeText("START range=$startIdx..$endIdx\n")

        try {
            translationPrefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.onlineTranslationConsentGranted().set(true)
            translationPrefs.preRenderDownloadedTranslations().set(true)
            translationPrefs.translateFromLanguage().set("ENGLISH")
            translationPrefs.translateToLanguage().set("PORTUGUESE")
            translationPrefs.autoTranslateAfterDownload().set(false)
            translationPrefs.autoTranslateSourceRule(TEST_SOURCE_ID).set(AutoTranslateDownloadPolicy.RULE_GLOBAL)
            downloadPrefs.saveChaptersAsCBZ.set(false)

            for (wIdx in startIdx..min(endIdx, worksArr.length() - 1)) {
                val wObj = worksArr.getJSONObject(wIdx)
                val slug = wObj.getString("slug")
                val title = wObj.getString("title")
                val category = wObj.getString("category")
                val chaptersArr = wObj.getJSONArray("chapters")

                val routes = HashMap<String, File>()
                val pagesMap = HashMap<String, List<String>>()
                val chSpecs = mutableListOf<Triple<String, String, List<File>>>()

                val server = LocalFileHttpServer(routes)
                val port = server.port
                val baseUrl = "http://127.0.0.1:$port"

                for (cIdx in 0 until chaptersArr.length()) {
                    if (targetChArg != null && cIdx != targetChArg) continue
                    val cObj = chaptersArr.getJSONObject(cIdx)
                    val chDirName = cObj.getString("chapterDir")
                    val chNum = cObj.optString("chapterNum", "${cIdx + 1}")
                    val pagesJson = cObj.getJSONArray("pages")
                    val filesAll = (0 until pagesJson.length()).map { pi ->
                        File(corpusRoot, "$slug/$chDirName/${pagesJson.getString(pi)}")
                    }.filter { it.isFile }
                    val files = if (targetPagesArg != null) {
                        targetPagesArg.sorted().mapNotNull { filesAll.getOrNull(it) }
                    } else {
                        filesAll
                    }
                    val chUrl = "/corpus/$slug/$chDirName"
                    val urls = files.map { f ->
                        val p = "/corpus/$slug/$chDirName/${f.name}"
                        routes[p] = f
                        "$baseUrl$p"
                    }
                    pagesMap[chUrl] = urls
                    chSpecs += Triple(chUrl, "Cap. $chNum ($chDirName)", files)
                }

                server.start()
                val source = CorpusHttpSource(
                    id = TEST_SOURCE_ID,
                    lang = "en",
                    name = "Rodada051CorpusSource",
                    baseUrl = baseUrl,
                    pagesByChapterUrl = pagesMap,
                )
                sourceManager.registerTemporaryDebugSource(source)

                val workUrl = "/corpus/work/$slug"
                mangaRepo.getMangaByUrlAndSourceId(workUrl, TEST_SOURCE_ID)?.let { oldM ->
                    translationManager.deleteManga(oldM, source, removeQueued = true)
                    downloadManager.deleteManga(oldM, source, removeQueued = true)
                    val oldChs = chapterRepo.getChapterByMangaId(oldM.id)
                    if (oldChs.isNotEmpty()) chapterRepo.removeChaptersWithIds(oldChs.map { it.id })
                    database.mangasQueries.deleteNonLibraryManga(listOf(TEST_SOURCE_ID), keepReadManga = 0L)
                }

                val manga = mangaRepo.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = TEST_SOURCE_ID,
                            url = workUrl,
                            title = "R051_$slug",
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                ).first()
                eu.kanade.translation.memory.TranslationCache.clearForContext(
                    eu.kanade.translation.translator.ComicTranslationContext(mangaTitle = manga.title, chapterName = ""),
                    Injekt.get<tachiyomi.core.common.preference.PreferenceStore>(),
                )

                val dbChapters = chapterRepo.addAll(
                    chSpecs.mapIndexed { idx, (cUrl, cName, _) ->
                        Chapter.create().copy(
                            mangaId = manga.id,
                            url = cUrl,
                            name = cName,
                            chapterNumber = (idx + 1).toDouble(),
                            sourceOrder = idx.toLong(),
                        )
                    },
                )

                val chaptersReport = JSONArray()
                var compositesForWork = 0

                try {
                    for ((cIdx, ch) in dbChapters.withIndex()) {
                        val pageFiles = chSpecs[cIdx].third
                        val chScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

                        // --- FLOW A: LIVE READER (ALL PAGES STEP-BY-STEP) ---
                        val fromLang = TextRecognizerLanguage.ENGLISH
                        val toLang = TextTranslatorLanguage.PORTUGUESE
                        val liveCacheFile = LiveTranslationCache.file(context, ch.id, fromLang, toLang)
                        LiveTranslationCache.clearChapter(context, ch.id)

                        val readerChapter = ReaderChapter(ch)
                        val loader = LocalDiskPageLoader(pageFiles, readerChapter)
                        readerChapter.pageLoader = loader
                        val readerPages = loader.getPages()
                        readerChapter.state = ReaderChapter.State.Loaded(readerPages)

                        val liveTranslator = LiveReaderTranslator(
                            context = context,
                            scope = chScope,
                            onPageTranslated = {},
                            background = false,
                        )
                        val flowAStart = System.currentTimeMillis()
                        liveTranslator.attach(readerChapter, manga, forced = true, whole = true)

                        // Step through every page simulating real scroll so dropouts after page 1 are caught
                        for (pIdx in readerPages.indices) {
                            liveTranslator.onPageSelected(readerPages[pIdx])
                            val pDeadline = System.currentTimeMillis() + 30_000L
                            while (readerPages[pIdx].translation == null && System.currentTimeMillis() < pDeadline) {
                                delay(60)
                            }
                        }
                        val sessDeadline = System.currentTimeMillis() + 180_000L
                        while ((liveTranslator.isActive.value || liveTranslator.progress.value?.finished != true) && System.currentTimeMillis() < sessDeadline) {
                            delay(100)
                        }
                        val flowAMs = System.currentTimeMillis() - flowAStart

                        var flowABlocks = 0
                        var flowAUntrans = 0
                        var flowARendered = 0
                        var flowAUnsettled = 0
                        val flowAPageSnapshots = HashMap<Int, PageTranslation>()
                        val flowAWebpCopies = HashMap<Int, File>()
                        val tmpFlowADir = File(extDir, "rodada051_tmp_a/${slug}_c$cIdx").apply {
                            deleteRecursively()
                            mkdirs()
                        }

                        for ((pIdx, rp) in readerPages.withIndex()) {
                            val pt = rp.translation
                            if (pt == null) {
                                flowAUnsettled++
                            } else {
                                flowAPageSnapshots[pIdx] = pt
                                flowABlocks += pt.blocks.size
                                flowAUntrans += countUntranslatedEnglish(pt)
                                if (pt.blocks.isEmpty() || rp.translatedStream != null || pt.blocks.any { it.translation.isNotBlank() }) {
                                    flowARendered++
                                }
                                if (rp.translatedStream != null) {
                                    val cp = File(tmpFlowADir, "$pIdx.webp")
                                    runCatching {
                                        rp.translatedStream!!.invoke().use { inp ->
                                            FileOutputStream(cp).use { outp -> inp.copyTo(outp) }
                                        }
                                        flowAWebpCopies[pIdx] = cp
                                    }
                                }
                            }
                        }

                        // Run Manual Correction + Split + Add + Delete + Persistence once on Work 0, Chapter 0
                        if (targetPagesArg == null && wIdx == 0 && cIdx == 0 && !manualChecksOk) {
                            val editPageIdx = readerPages.indexOfFirst { (it.translation?.blocks?.size ?: 0) >= 1 }
                            if (editPageIdx >= 0) {
                                val targetPage = readerPages[editPageIdx]
                                val editor = targetPage.translationEditor!!
                                val latch1 = CountDownLatch(1)
                                editor.retranslateWithOcr(0, "Wait for me at the gate!") { latch1.countDown() }
                                assertTrue(latch1.await(20, TimeUnit.SECONDS))

                                val latch2 = CountDownLatch(1)
                                var splitOk = false
                                editor.splitBlock(0, true) { res ->
                                    splitOk = res.isSuccess && (res.getOrNull()?.size == 2)
                                    latch2.countDown()
                                }
                                assertTrue(latch2.await(15, TimeUnit.SECONDS))
                                assertTrue("Flow A split failed", splitOk)

                                val latch3 = CountDownLatch(1)
                                editor.addManualTranslation(
                                    ManualTranslationPosition(120f, 120f, 800f, 1200f),
                                    "Manual Note",
                                    "Nota Manual",
                                ) { latch3.countDown() }
                                assertTrue(latch3.await(15, TimeUnit.SECONDS))

                                delay(300)
                                val reloadedA = LiveTranslationCache.read(liveCacheFile)?.get(editPageIdx.toString())
                                assertNotNull("Reloaded Flow A cache missing", reloadedA)
                                assertTrue("Manual blocks should persist after Flow A reload", (reloadedA!!.blocks.size) >= 3)
                                assertTrue("Audit flag must persist", reloadedA.blocks.first().manuallyEdited)
                            }
                        }

                        liveTranslator.stop()
                        chScope.cancel()
                        // Wipe Flow A live cache BEFORE Flow B so Flow B executes its full pipeline independently
                        LiveTranslationCache.clearChapter(context, ch.id)

                        // --- FLOW B: DOWNLOADED CHAPTER + PRE-RENDER ---
                        // Guarantee clean slate on shared storage so Flow B never reads a stale prior translation JSON/webp
                        // Delete asynchronously via manager AND synchronously remove chapter dirs so downloadChapters
                        // never races an already-downloaded directory on disk.
                        downloadManager.deleteChapters(listOf(ch), manga, source)
                        translationManager.deleteTranslation(ch, manga, source)
                        downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source)?.delete()
                        File("/storage/emulated/0/Project Nox/translations/${source.toString()}/R051_$slug").deleteRecursively()
                        File("/storage/emulated/0/Project Nox/downloads/${source.toString()}/R051_$slug").deleteRecursively()
                        File("/storage/emulated/0/NoxStorage/translations/${source.toString()}/R051_$slug").deleteRecursively()
                        File("/storage/emulated/0/NoxStorage/downloads/${source.toString()}/R051_$slug").deleteRecursively()
                        val wipeDeadline = System.currentTimeMillis() + 5_000L
                        while (System.currentTimeMillis() < wipeDeadline) {
                            val stillDl = downloadManager.isChapterDownloaded(
                                ch.name, ch.scanlator, ch.url, manga.title, TEST_SOURCE_ID, skipCache = true,
                            )
                            val dirExists = downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source) != null
                            if (!stillDl && !dirExists) break
                            downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source)?.delete()
                            delay(50)
                        }
                        val flowBStart = System.currentTimeMillis()
                        downloadManager.downloadChapters(manga, listOf(ch), autoStart = true)
                        val dlDeadline = System.currentTimeMillis() + 90_000L
                        while (System.currentTimeMillis() < dlDeadline) {
                            val downloaded = downloadManager.isChapterDownloaded(
                                ch.name, ch.scanlator, ch.url, manga.title, TEST_SOURCE_ID, skipCache = true,
                            )
                            val activeDl = downloadManager.queueState.value.any {
                                it.chapter.id == ch.id && it.status != Download.State.DOWNLOADED
                            }
                            val hasFiles = downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source)
                                ?.listFiles().orEmpty().any { df -> df.isFile && !(df.name?.startsWith(".") ?: true) && !(df.name?.endsWith(".tmp") ?: false) }
                            if (downloaded && !activeDl && hasFiles) break
                            delay(100)
                        }

                        translationManager.translateChapter(manga, ch, TranslationRequestOrigin.USER_ACTION)
                        val trDeadline = System.currentTimeMillis() + 240_000L
                        var sawNonIdle = false
                        while (System.currentTimeMillis() < trDeadline) {
                            val st = translationManager.getChapterTranslationStatus(
                                ch.id, ch.name, ch.scanlator, manga.title, TEST_SOURCE_ID,
                            )
                            if (st != Translation.State.NOT_TRANSLATED || translationManager.isRunning) {
                                sawNonIdle = true
                            }
                            if ((st == Translation.State.TRANSLATED || (sawNonIdle && st == Translation.State.ERROR)) && !translationManager.isRunning) {
                                break
                            }
                            delay(150)
                        }
                        val flowBMs = System.currentTimeMillis() - flowBStart

                        val flowBMap = translationManager.getChapterTranslation(ch.name, ch.scanlator, manga.title, source)
                        val lookup = translationManager.createRenderedPageLookup(ch.name, ch.scanlator, manga.title, source)

                        val downloadedFileNames = downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga.title, source)
                            ?.listFiles()
                            .orEmpty()
                            .mapNotNull { df -> df.name?.takeIf { df.isFile && !it.startsWith(".") && !it.endsWith(".tmp") } }
                            .sortedWith(
                                compareBy(
                                    { it.substringBefore("__").substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE },
                                    { it.substringAfter("__", "").substringBefore('.').toIntOrNull() ?: -1 },
                                    { it },
                                ),
                            )

                        val orderedPrefixes = (downloadedFileNames.ifEmpty { flowBMap.keys.sorted() })
                            .map { it.substringBefore("__").substringBefore('.') }
                            .distinct()

                        fun flowBKeysForPage(pIdx: Int, fallbackName: String): List<String> {
                            // Downloader names pages consecutively (001.png or 000__000.png..000__00k.png);
                            // map each source page pIdx strictly 1-to-1 to the pIdx-th distinct downloaded prefix.
                            val prefix = orderedPrefixes.getOrNull(pIdx)
                            if (prefix != null) {
                                val mapMatches = flowBMap.keys
                                    .filter { it.substringBefore("__").substringBefore('.') == prefix }
                                    .sorted()
                                if (mapMatches.isNotEmpty()) return mapMatches
                                val fileMatches = downloadedFileNames
                                    .filter { it.substringBefore("__").substringBefore('.') == prefix }
                                if (fileMatches.isNotEmpty()) return fileMatches
                            }
                            return listOf(downloadedFileNames.getOrNull(pIdx) ?: fallbackName)
                        }

                        fun resolveFlowBKey(pIdx: Int, fallbackName: String): String =
                            flowBKeysForPage(pIdx, fallbackName).first()

                        var flowBBlocks = 0
                        var flowBUntrans = 0
                        var flowBRendered = 0

                        // Pick top dialogue-rich pages for side-by-side PNG composites
                        val scoredIndices = pageFiles.indices.map { idx ->
                            val bKeys = flowBKeysForPage(idx, pageFiles[idx].name)
                            val cnt = bKeys.sumOf { k -> flowBMap[k]?.blocks?.size ?: 0 }
                                .takeIf { it > 0 } ?: (flowAPageSnapshots[idx]?.blocks?.size ?: 0)
                            idx to cnt
                        }.sortedByDescending { it.second }

                        val chosenForComposite = if (targetPagesArg != null) {
                            pageFiles.indices.toSet()
                        } else {
                            buildSet {
                                addAll(scoredIndices.take(2).map { it.first })
                                if (wIdx == 0 && cIdx == 0) {
                                    if (24 in pageFiles.indices) add(24)
                                    if (27 in pageFiles.indices) add(27)
                                }
                            }
                        }
                        val workCompositeCap = if (targetPagesArg != null) chosenForComposite.size.coerceAtLeast(1) else if (wIdx == 0) 4 else 3

                        for ((pIdx, pf) in pageFiles.withIndex()) {
                            val bKeys = flowBKeysForPage(pIdx, pf.name)
                            val primaryKey = bKeys.first()
                            var pageFlowBHasAny = false
                            var pageFlowBAllRendered = true
                            for (bKey in bKeys) {
                                val pt = flowBMap[bKey] ?: continue
                                pageFlowBHasAny = true
                                flowBBlocks += pt.blocks.size
                                flowBUntrans += countUntranslatedEnglish(pt)
                                val strm = lookup(bKey, pIdx)
                                if (pt.blocks.isNotEmpty() && strm == null) {
                                    pageFlowBAllRendered = false
                                }
                            }
                            if (pageFlowBHasAny && pageFlowBAllRendered) {
                                flowBRendered++
                            }
                            val bKey = primaryKey
                            val pt = flowBMap[bKey]
                            val streamB = lookup(bKey, pIdx)
                            if (pIdx in chosenForComposite && (compositesForWork < workCompositeCap || (wIdx == 0 && cIdx == 0 && (pIdx == 24 || pIdx == 27)) || targetPagesArg != null)) {
                                val realPageNum = if (targetPagesArg != null) {
                                    (targetPagesArg.sorted().getOrNull(pIdx) ?: pIdx) + 1
                                } else {
                                    pIdx + 1
                                }
                                val streamA: (() -> java.io.InputStream)? = flowAWebpCopies[pIdx]?.let { f -> { f.inputStream() } }
                                val outPng = File(sideBySideDir, "${slug}_ch${cIdx + 1}_p${realPageNum}.png")
                                saveSideBySideComposite(
                                    context = context,
                                    destFile = outPng,
                                    label = "$category c${cIdx + 1} p${realPageNum}",
                                    originalFile = pf,
                                    flowAPage = flowAPageSnapshots[pIdx],
                                    flowAStream = streamA,
                                    flowBStream = streamB,
                                )
                                File(sideBySideDir, "${slug}_ch${cIdx + 1}_p${realPageNum}.blocks.json").writeText(
                                    dumpPageBlocksDebugJson(flowAPageSnapshots[pIdx], pt).toString(2),
                                )
                                if (outPng.isFile) {
                                    compositesForWork++
                                    totalCompositesSaved++
                                }
                            }
                        }

                        // Test Flow B manual edit + split + persistence once on Work 0, Chapter 0
                        if (targetPagesArg == null && wIdx == 0 && cIdx == 0 && !manualChecksOk) {
                            val editKeyB = pageFiles.indices
                                .map { idx -> resolveFlowBKey(idx, pageFiles[idx].name) }
                                .firstOrNull { (flowBMap[it]?.blocks?.size ?: 0) >= 1 }
                            if (editKeyB != null) {
                                val editorB = translationManager.createPageEditor(ch.name, ch.scanlator, manga.title, source, editKeyB)
                                val lb1 = CountDownLatch(1)
                                editorB.retranslateWithOcr(0, "Hold on, wait right here!") { lb1.countDown() }
                                assertTrue(lb1.await(20, TimeUnit.SECONDS))

                                val lb2 = CountDownLatch(1)
                                var splitBOk = false
                                editorB.splitBlock(0, true) { res ->
                                    splitBOk = res.isSuccess && (res.getOrNull()?.size == 2)
                                    lb2.countDown()
                                }
                                assertTrue(lb2.await(15, TimeUnit.SECONDS))
                                assertTrue("Flow B split failed", splitBOk)

                                val reloadedB = translationManager.getChapterTranslation(ch.name, ch.scanlator, manga.title, source)[editKeyB]
                                assertNotNull("Reloaded Flow B page missing", reloadedB)
                                assertTrue("Flow B audit flag missing", reloadedB!!.blocks.first().manuallyEdited)
                                manualChecksOk = true
                            }
                        }

                        tmpFlowADir.deleteRecursively()
                        downloadManager.deleteChapters(listOf(ch), manga, source)
                        translationManager.deleteTranslation(ch, manga, source)

                        totalChaptersTested++
                        totalPagesTested += pageFiles.size
                        totalFlowABlocks += flowABlocks
                        totalFlowBBlocks += flowBBlocks
                        totalFlowAUntranslated += flowAUntrans
                        totalFlowBUntranslated += flowBUntrans
                        totalFlowAStalls += flowAUnsettled

                        chaptersReport.put(
                            JSONObject().apply {
                                put("chapter", ch.name)
                                put("pages", pageFiles.size)
                                put("flowAMs", flowAMs)
                                put("flowABlocks", flowABlocks)
                                put("flowAUntranslatedEn", flowAUntrans)
                                put("flowAUnsettledPages", flowAUnsettled)
                                put("flowARendered", flowARendered)
                                put("flowBMs", flowBMs)
                                put("flowBBlocks", flowBBlocks)
                                put("flowBUntranslatedEn", flowBUntrans)
                                put("flowBRendered", flowBRendered)
                            },
                        )
                        progressLog.appendText("WORK $wIdx ($slug) CH ${cIdx + 1}: pages=${pageFiles.size} A=$flowABlocks(${flowAMs}ms) B=$flowBBlocks(${flowBMs}ms)\n")
                    }
                } finally {
                    translationManager.deleteManga(manga, source, removeQueued = true)
                    downloadManager.deleteManga(manga, source, removeQueued = true)
                    val chIds = dbChapters.map { it.id }
                    if (chIds.isNotEmpty()) chapterRepo.removeChaptersWithIds(chIds)
                    database.mangasQueries.deleteNonLibraryManga(listOf(TEST_SOURCE_ID), keepReadManga = 0L)
                    server.stop()
                }

                worksReport.put(
                    JSONObject().apply {
                        put("index", wIdx)
                        put("slug", slug)
                        put("title", title)
                        put("category", category)
                        put("chapters", chaptersReport)
                    },
                )

                File(extDir, "rodada051_corpus_results_${startIdx}_${endIdx}.json").writeText(
                    JSONObject().apply {
                        put("range", "$startIdx-$endIdx")
                        put("worksCompleted", worksReport.length())
                        put("totalChapters", totalChaptersTested)
                        put("totalPages", totalPagesTested)
                        put("totalFlowABlocks", totalFlowABlocks)
                        put("totalFlowBBlocks", totalFlowBBlocks)
                        put("totalFlowAUntranslatedEn", totalFlowAUntranslated)
                        put("totalFlowBUntranslatedEn", totalFlowBUntranslated)
                        put("totalFlowAStalls", totalFlowAStalls)
                        put("totalCompositesSaved", totalCompositesSaved)
                        put("manualChecksOk", manualChecksOk)
                        put("works", worksReport)
                    }.toString(2),
                )
            }
        } finally {
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.translationEngine().set(origTrans)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
            translationPrefs.preRenderDownloadedTranslations().set(origPreRender)
            translationPrefs.translateFromLanguage().set(origFrom)
            translationPrefs.translateToLanguage().set(origTo)
            translationPrefs.autoTranslateAfterDownload().set(origAutoDl)
            downloadPrefs.saveChaptersAsCBZ.set(origSaveCbz)
        }

        if (targetPagesArg == null && startIdx == 0) assertTrue("Manual edits must pass", manualChecksOk)
        if (targetPagesArg == null) assertEquals("Zero unsettled Flow A pages expected", 0, totalFlowAStalls)
        assertTrue("Expected Flow B blocks detected", totalFlowBBlocks > 0)
        assertTrue("Expected side-by-side PNG composites generated", totalCompositesSaved > 0)
    }

    private fun dumpPageBlocksDebugJson(flowA: PageTranslation?, flowB: PageTranslation?): JSONObject {
        fun encodePage(p: PageTranslation?): JSONObject {
            val obj = JSONObject()
            if (p == null) return obj
            obj.put("imgWidth", p.imgWidth)
            obj.put("imgHeight", p.imgHeight)
            val arr = JSONArray()
            p.blocks.forEachIndexed { idx, b ->
                arr.put(
                    JSONObject().apply {
                        put("i", idx)
                        put("text", b.text)
                        put("tr", b.translation)
                        put("x", b.x); put("y", b.y); put("w", b.width); put("h", b.height)
                        put("symW", b.symWidth); put("symH", b.symHeight); put("ang", b.angle)
                        put("balloon", b.balloonDetected)
                        put("type", b.regionType)
                        put("bg", b.backgroundColor?.let { String.format("#%08X", it) })
                        put("fg", b.foregroundColor?.let { String.format("#%08X", it) })
                        put("aot", b.aotPatchBase64 != null)
                        put("compId", b.balloonCompartmentId)
                        put("srcCnt", b.sourceRegions.size)
                        b.layoutRegion?.let { lr ->
                            put("layout", "${lr.x.toInt()},${lr.y.toInt()},${lr.width.toInt()},${lr.height.toInt()}")
                        }
                        b.cleanupRegion?.let { cr ->
                            put("cleanup", "${cr.x.toInt()},${cr.y.toInt()},${cr.width.toInt()},${cr.height.toInt()}")
                        }
                    },
                )
            }
            obj.put("blocks", arr)
            return obj
        }
        return JSONObject().apply {
            put("flowA", encodePage(flowA))
            put("flowB", encodePage(flowB))
        }
    }
}
