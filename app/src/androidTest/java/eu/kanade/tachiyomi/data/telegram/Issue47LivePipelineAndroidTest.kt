package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.translation.AutoTranslateDownloadPolicy
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationProvider
import eu.kanade.translation.model.Translation
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.telegram.TelegramPreferences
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
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class Issue47LivePipelineAndroidTest {

    companion object {
        private const val TEST_CHAT_ID = "-1006064564688"
        private const val TEST_CHAT_ID_LONG = -1006064564688L
        private const val TEST_TOPIC_ID = 2L
        private const val TEST_TOPIC_TITLE = "A Vilã Reverte a Ampulheta | The Villainess Turns the Hourglass"
        private const val SOURCE_ID_EN = 918273645147L
        private const val MANGA_URL_EN = "/issue47/live/series"
    }

    private class LocalComicSource(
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
                                val nf = "Not Found".toByteArray()
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${nf.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(nf)
                            }
                            out.flush()
                        }
                    }
                }, "nox-issue47-http-worker").apply { isDaemon = true }.start()
            }
        }, "nox-issue47-http-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private fun renderDialoguePng(text: String): ByteArray {
        val bmp = Bitmap.createBitmap(960, 1280, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(240, 242, 246))
        val rect = RectF(90f, 160f, 870f, 440f)
        c.drawOval(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL })
        c.drawOval(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 5f })
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 36f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val words = text.split(' ')
        val mid = (words.size + 1) / 2
        c.drawText(words.take(mid).joinToString(" "), rect.centerX(), rect.centerY() - 12f, tp)
        c.drawText(words.drop(mid).joinToString(" "), rect.centerX(), rect.centerY() + 34f, tp)
        return ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
            bmp.recycle()
            it.toByteArray()
        }
    }

    @Test
    fun liveE2eDownloadTranslateMaterializeAndUploadToRealTelegramTopic2() = runBlocking {
        val botToken = InstrumentationRegistry.getArguments().getString("telegram_bot_token")?.trim().orEmpty()
        Assume.assumeTrue("telegram_bot_token instrumentation arg required for live Telegram E2E test", botToken.isNotEmpty())

        val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val downloadManager = Injekt.get<DownloadManager>()
        val downloadProvider = Injekt.get<DownloadProvider>()
        val downloadCache = Injekt.get<DownloadCache>()
        val translationManager = Injekt.get<TranslationManager>()
        val translationProvider = Injekt.get<TranslationProvider>()
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val downloadPrefs = Injekt.get<DownloadPreferences>()
        val telegramPrefs = Injekt.get<TelegramPreferences>()
        val cloudManager = Injekt.get<TelegramCloudManager>()
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val database = Injekt.get<Database>()

        // Snapshot all modified preferences to restore cleanly
        val origEnableCloud = telegramPrefs.enableTelegramCloud.get()
        val origBotToken = telegramPrefs.botToken.get()
        val origChatId = telegramPrefs.chatId.get()
        val origForum = telegramPrefs.cloudChatIsForum.get()
        val origOrganize = telegramPrefs.cloudTopicOrganizeMode.get()
        val origUploadMode = telegramPrefs.cloudTranslationUploadMode.get()
        val origDeleteLocal = telegramPrefs.deleteLocalAfterUpload.get()
        val origWorkDests = telegramPrefs.cloudWorkDestinationsJson.get()
        val origSaveCbz = downloadPrefs.saveChaptersAsCBZ.get()
        val origDlWifi = downloadPrefs.downloadOnlyOverWifi.get()

        val origAutoAfterDl = translationPrefs.autoTranslateAfterDownload().get()
        val origOnlyWifi = translationPrefs.autoTranslateOnlyWifi().get()
        val origOnlyCharging = translationPrefs.autoTranslateOnlyCharging().get()
        val origPreRender = translationPrefs.preRenderDownloadedTranslations().get()
        val origOcr = translationPrefs.ocrEngine().get()
        val origTrans = translationPrefs.translationEngine().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()
        val origFrom = translationPrefs.translateFromLanguage().get()
        val origTo = translationPrefs.translateToLanguage().get()
        val origSrcLangs = translationPrefs.autoTranslateSourceLanguages().get()
        val origSrcRule = translationPrefs.autoTranslateSourceRule(SOURCE_ID_EN).get()

        val runTag = System.currentTimeMillis() % 100_000L
        val routes = mapOf(
            "/issue47/p_orig.png" to renderDialoguePng("WAIT FOR ME AT THE NORTHERN GATE!"),
            "/issue47/p_trans.png" to renderDialoguePng("HOLD ON! DO NOT OPEN THAT DOOR YET!"),
            "/issue47/p_both.png" to renderDialoguePng("THE DUCHESS ORDERED US TO RETREAT NOW!"),
            "/issue47/p_auto.png" to renderDialoguePng("WE MUST PROTECT THIS CITY TONIGHT!"),
        )
        val server = LoopbackHttpServer(routes).apply { start() }
        val baseUrl = "http://127.0.0.1:${server.port}"

        val chOrigUrl = "/issue47/ch_orig_$runTag"
        val chTransUrl = "/issue47/ch_trans_$runTag"
        val chBothUrl = "/issue47/ch_both_$runTag"
        val chAutoUrl = "/issue47/ch_auto_$runTag"

        val source = LocalComicSource(
            id = SOURCE_ID_EN,
            lang = "en",
            name = "Issue47 Live Comic Source",
            baseUrl = baseUrl,
            chapterPagesMap = mapOf(
                chOrigUrl to listOf("$baseUrl/issue47/p_orig.png"),
                chTransUrl to listOf("$baseUrl/issue47/p_trans.png"),
                chBothUrl to listOf("$baseUrl/issue47/p_both.png"),
                chAutoUrl to listOf("$baseUrl/issue47/p_auto.png"),
            ),
        )

        var manga: Manga? = null
        val summary = JSONObject()
        val modeResults = JSONArray()

        try {
            sourceManager.registerTemporaryDebugSource(source)

            // Pre-clean stale test manga if left over
            mangaRepo.getMangaByUrlAndSourceId(MANGA_URL_EN, SOURCE_ID_EN)?.let { oldM ->
                translationManager.deleteManga(oldM, source, removeQueued = true)
                downloadManager.deleteManga(oldM, source, removeQueued = true)
                val oldChs = chapterRepo.getChapterByMangaId(oldM.id)
                if (oldChs.isNotEmpty()) chapterRepo.removeChaptersWithIds(oldChs.map { it.id })
                database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID_EN), keepReadManga = 0L)
            }

            manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = SOURCE_ID_EN,
                        url = MANGA_URL_EN,
                        title = "NoxIssue47_$runTag",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()

            val insertedChapters = chapterRepo.addAll(
                listOf(
                    Chapter.create().copy(mangaId = manga.id, url = chOrigUrl, name = "Live47 Original $runTag", chapterNumber = 1.0, sourceOrder = 0),
                    Chapter.create().copy(mangaId = manga.id, url = chTransUrl, name = "Live47 Translated $runTag", chapterNumber = 2.0, sourceOrder = 1),
                    Chapter.create().copy(mangaId = manga.id, url = chBothUrl, name = "Live47 Both $runTag", chapterNumber = 3.0, sourceOrder = 2),
                    Chapter.create().copy(mangaId = manga.id, url = chAutoUrl, name = "Live47 WhenAuto $runTag", chapterNumber = 4.0, sourceOrder = 3),
                ),
            )
            val chOrig = insertedChapters[0]
            val chTrans = insertedChapters[1]
            val chBoth = insertedChapters[2]
            val chAuto = insertedChapters[3]

            // Configure Translation + Telegram Cloud
            downloadPrefs.saveChaptersAsCBZ.set(true)
            downloadPrefs.downloadOnlyOverWifi.set(false)
            translationPrefs.autoTranslateAfterDownload().set(true)
            translationPrefs.autoTranslateOnlyWifi().set(false)
            translationPrefs.autoTranslateOnlyCharging().set(false)
            translationPrefs.preRenderDownloadedTranslations().set(true)
            translationPrefs.ocrEngine().set(OcrEngineType.AUTO_SMART.preferenceValue)
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.onlineTranslationConsentGranted().set(true)
            translationPrefs.translateFromLanguage().set("ENGLISH")
            translationPrefs.translateToLanguage().set("PORTUGUESE")
            translationPrefs.autoTranslateSourceLanguages().set(setOf("en", "ja", "ko", "zh"))
            translationPrefs.autoTranslateSourceRule(SOURCE_ID_EN).set(AutoTranslateDownloadPolicy.RULE_GLOBAL)

            telegramPrefs.botToken.set(botToken)
            telegramPrefs.chatId.set(TEST_CHAT_ID)
            telegramPrefs.cloudChatIsForum.set(true)
            telegramPrefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
            telegramPrefs.deleteLocalAfterUpload.set(true)
            telegramPrefs.enableTelegramCloud.set(true)

            TelegramCloudDestination.recordKnownTopic(telegramPrefs, TEST_CHAT_ID, 1L, "General")
            TelegramCloudDestination.recordKnownTopic(telegramPrefs, TEST_CHAT_ID, TEST_TOPIC_ID, TEST_TOPIC_TITLE)
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    chatId = TEST_CHAT_ID,
                    topicId = TEST_TOPIC_ID,
                    topicTitle = TEST_TOPIC_TITLE,
                ),
            )

            // Wait for TDLib authentication
            cloudManager.initializeTdlib()
            val authReady = withTimeoutOrNull(30_000L) {
                cloudManager.isAuthReady.first { it }
                true
            } ?: false
            assertTrue("TDLib must authenticate cleanly using botToken", authReady)

            // Pre-flight Bot API round-trip diagnostic targeting topic #2 strictly
            val preDiag = cloudManager.runFullConfigurationDiagnostic(targetTopicId = TEST_TOPIC_ID)
            assertTrue("Diagnostic on topic #2 failed: ${preDiag.steps}", preDiag.overallOk)
            assertTrue("SHA-256 verification on topic #2 diagnostic failed", preDiag.sha256Verified)

            suspend fun runSingleMode(
                mode: TelegramTranslationUploadMode,
                ch: Chapter,
                expectOriginalUpload: Boolean,
                expectTranslatedUpload: Boolean,
            ): JSONObject {
                telegramPrefs.cloudTranslationUploadMode.set(mode.name)
                val beforeIds = cloudManager.transferHistory.value.map { it.id }.toSet()

                downloadManager.downloadChapters(manga!!, listOf(ch), autoStart = true)
                downloadManager.startDownloads()

                // Wait for real translation completion AND real Telegram upload(s)
                val deadline = System.currentTimeMillis() + 90_000L
                var newRecords: List<CloudTransferRecord> = emptyList()
                var transOk = false
                while (System.currentTimeMillis() < deadline) {
                    val trState = translationManager.getChapterTranslationStatus(
                        ch.id, ch.name, ch.scanlator, manga!!.title, SOURCE_ID_EN,
                    )
                    if (trState == Translation.State.TRANSLATED && !translationManager.isRunning) {
                        transOk = true
                    }
                    newRecords = cloudManager.transferHistory.value.filter {
                        it.id !in beforeIds && it.title == manga!!.title && it.status == "COMPLETED"
                    }
                    val origHit = newRecords.any { it.artifactKind == "ORIGINAL" }
                    val transHit = newRecords.any { it.artifactKind == "TRANSLATED" }
                    val localDirGone = downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga!!.title, source) == null
                    if (transOk &&
                        (!expectOriginalUpload || origHit) &&
                        (!expectTranslatedUpload || transHit) &&
                        localDirGone
                    ) {
                        break
                    }
                    delay(500)
                }

                assertTrue("Translation did not finish for ${mode.name}", transOk)
                if (expectTranslatedUpload) {
                    val rendered = translationManager.getRenderedChapterArchiveSource(manga!!, ch)
                    assertNotNull("Pre-rendered WebP pages missing for ${mode.name}", rendered)
                    assertTrue(rendered!!.second.any { it.name.orEmpty().endsWith(".webp", ignoreCase = true) })
                }
                if (expectOriginalUpload) {
                    assertTrue("Missing ORIGINAL COMPLETED upload in ${mode.name}: $newRecords", newRecords.any { it.artifactKind == "ORIGINAL" })
                }
                if (expectTranslatedUpload) {
                    assertTrue("Missing TRANSLATED COMPLETED upload in ${mode.name}: $newRecords", newRecords.any { it.artifactKind == "TRANSLATED" })
                }
                newRecords.forEach { rec ->
                    assertEquals("Must route strictly to topic #$TEST_TOPIC_ID without General fallback", TEST_TOPIC_ID, rec.topicId)
                    assertTrue("Must confirm Bot API recoverability", rec.recoverable)
                }
                if (mode == TelegramTranslationUploadMode.BOTH) {
                    assertTrue("BOTH mode must delete local original once both artifacts are verified", newRecords.any { !it.localPreserved })
                } else {
                    newRecords.forEach { rec ->
                        assertFalse("Verified recoverable file should be deleted locally in ${mode.name}", rec.localPreserved)
                    }
                }

                // Wait slightly if DownloadCache removal posted just after recordTransferHistory
                delay(400)
                assertNull(
                    "Local chapter file should be deleted after verified upload in ${mode.name}",
                    downloadProvider.findChapterDir(ch.name, ch.scanlator, ch.url, manga!!.title, source),
                )
                assertFalse(
                    "DownloadCache should remove chapter after verified deletion in ${mode.name}",
                    downloadCache.isChapterDownloaded(ch.name, ch.scanlator, ch.url, manga!!.title, SOURCE_ID_EN, true),
                )

                return JSONObject()
                    .put("mode", mode.name)
                    .put("chapterName", ch.name)
                    .put(
                        "records",
                        JSONArray(
                            newRecords.map { r ->
                                JSONObject()
                                    .put("id", r.id)
                                    .put("chapterName", r.chapterName)
                                    .put("artifactKind", r.artifactKind)
                                    .put("topicId", r.topicId)
                                    .put("sizeBytes", r.sizeBytes)
                                    .put("recoverable", r.recoverable)
                                    .put("localPreserved", r.localPreserved)
                            },
                        ),
                    )
            }

            // Test all 4 modes sequentially on real Telegram group -1006064564688 topic #2
            modeResults.put(runSingleMode(TelegramTranslationUploadMode.ORIGINAL, chOrig, expectOriginalUpload = true, expectTranslatedUpload = false))
            modeResults.put(runSingleMode(TelegramTranslationUploadMode.TRANSLATED, chTrans, expectOriginalUpload = false, expectTranslatedUpload = true))
            modeResults.put(runSingleMode(TelegramTranslationUploadMode.BOTH, chBoth, expectOriginalUpload = true, expectTranslatedUpload = true))
            modeResults.put(runSingleMode(TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO, chAuto, expectOriginalUpload = false, expectTranslatedUpload = true))

            // Wait past the 4s scheduleRemoteIndexUpload() debounce while cloudChatIsForum=true to prove zero General-topic (#1) index leaks
            delay(5_200L)

            // Confirm BOTH mode kept distinct Cloud Index entries for Original and [Traduzido]
            val idxChapters = cloudManager.getCloudIndex()
                .firstOrNull { it.title == manga!!.title }
                ?.chapters
                ?.map { it.name }
                .orEmpty()
            assertTrue("Index missing Original BOTH entry: $idxChapters", idxChapters.any { it == chBoth.name })
            assertTrue("Index missing Translated BOTH entry: $idxChapters", idxChapters.any { it == "${chBoth.name} [Traduzido]" })

            // Validate failure & >20MB guards locally without corrupting group
            val guardLocal = File(targetContext.cacheDir, "guard_preserve_${runTag}.cbz").apply { writeText("KEEP_ME") }
            val uGuard = com.hippo.unifile.UniFile.fromFile(guardLocal)!!
            telegramPrefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.TRANSLATED.name)
            cloudManager.enqueueDeferredPostTranslationUpload(manga!!, chTrans, uGuard)
            cloudManager.handlePostTranslationUpload(manga!!, chTrans, translationSucceeded = false)
            assertTrue("Local file MUST remain when translation fails", guardLocal.exists())

            assertFalse(
                ">20 MB guard must block local deletion",
                TelegramCloudManager.canSafelyDeleteLocalOriginal(
                    userOptInDelete = true,
                    remoteConfirmed = true,
                    recoverableViaBotApi = false,
                    integrityMatched = true,
                    sizeBytes = 21L * 1024L * 1024L,
                ),
            )
            assertFalse(
                "21MB getFile check must return false",
                cloudManager.verifyRemoteRecoverabilityAndIntegrity(TEST_CHAT_ID_LONG, 1L, "dummy_file_id", 21L * 1024L * 1024L),
            )

            // Closed topic MUST suspend cleanly without falling back to General (topic #1)
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(mangaId = 99947L, mangaTitle = "ClosedTopicTest", chatId = TEST_CHAT_ID, topicId = 99947L, topicTitle = "Closed"),
            )
            TelegramCloudDestination.discoverTopicsFromUpdatesJson(
                chatIdFilter = TEST_CHAT_ID_LONG,
                updatesJson = """{"ok":true,"result":[{"message":{"chat":{"id":$TEST_CHAT_ID_LONG},"message_thread_id":99947,"forum_topic_closed":{}}}]}""",
                preferences = telegramPrefs,
            )
            assertNull(
                "Closed topic must return null destination (never fall back to General)",
                cloudManager.resolveOrEnsureDestinationForUpload(
                    Manga.create().copy(id = 99947L, title = "ClosedTopicTest"),
                    isNovel = false,
                    isTranslated = false,
                ),
            )
            guardLocal.delete()

            // Verify manual upload works when auto-upload (enableTelegramCloud) is OFF, routing strictly to topic #2
            telegramPrefs.enableTelegramCloud.set(false)
            val manualCbz = File(targetContext.cacheDir, "issue47_manual_${runTag}.cbz").apply {
                java.util.zip.ZipOutputStream(outputStream()).use { zos ->
                    zos.putNextEntry(java.util.zip.ZipEntry("0001.txt"))
                    zos.write("Rodada 05.1 manual upload verification with auto OFF ($runTag)".toByteArray())
                    zos.closeEntry()
                }
            }
            val beforeManualIds = cloudManager.transferHistory.value.map { it.id }.toSet()
            val chManual = Chapter.create().copy(
                mangaId = manga!!.id,
                url = "/issue47/ch_manual_$runTag",
                name = "Live47 ManualAutoOff $runTag",
                chapterNumber = 5.0,
                sourceOrder = 4,
            )
            cloudManager.uploadChapter(
                manga = manga!!,
                chapter = chManual,
                cbzFile = com.hippo.unifile.UniFile.fromFile(manualCbz)!!,
                allowDeleteLocal = false,
                isTranslated = false,
                manualOverride = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            val manualRecords = cloudManager.transferHistory.value.filter {
                it.id !in beforeManualIds && it.chapterName == chManual.name && it.status == "COMPLETED"
            }
            assertTrue("Manual upload must succeed with enableTelegramCloud == false", manualRecords.isNotEmpty())
            assertTrue("Manual upload must route strictly to topic #$TEST_TOPIC_ID", manualRecords.all { it.topicId == TEST_TOPIC_ID })
            manualCbz.delete()

            summary
                .put("runTag", runTag)
                .put("chatId", TEST_CHAT_ID)
                .put("topicId", TEST_TOPIC_ID)
                .put("diagnosticOk", preDiag.overallOk)
                .put("diagnosticSha256Verified", preDiag.sha256Verified)
                .put("manualAutoOffOk", manualRecords.isNotEmpty() && manualRecords.all { it.topicId == TEST_TOPIC_ID })
                .put("modes", modeResults)
                .put("bothIndexEntries", JSONArray(idxChapters))

            val outFile = File(targetContext.getExternalFilesDir(null)!!, "issue47_live_e2e_result.json")
            outFile.writeText(summary.toString(2))
        } finally {
            server.stop()
            runCatching {
                manga?.let { m ->
                    translationManager.deleteManga(m, source, removeQueued = true)
                    downloadManager.deleteManga(m, source, removeQueued = true)
                    val chs = chapterRepo.getChapterByMangaId(m.id)
                    if (chs.isNotEmpty()) chapterRepo.removeChaptersWithIds(chs.map { it.id })
                    database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID_EN), keepReadManga = 0L)
                }
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID_EN)

            telegramPrefs.enableTelegramCloud.set(origEnableCloud)
            telegramPrefs.botToken.set(origBotToken)
            telegramPrefs.chatId.set(origChatId)
            telegramPrefs.cloudChatIsForum.set(origForum)
            telegramPrefs.cloudTopicOrganizeMode.set(origOrganize)
            telegramPrefs.cloudTranslationUploadMode.set(origUploadMode)
            telegramPrefs.deleteLocalAfterUpload.set(origDeleteLocal)
            telegramPrefs.cloudWorkDestinationsJson.set(origWorkDests)
            downloadPrefs.saveChaptersAsCBZ.set(origSaveCbz)
            downloadPrefs.downloadOnlyOverWifi.set(origDlWifi)

            translationPrefs.autoTranslateAfterDownload().set(origAutoAfterDl)
            translationPrefs.autoTranslateOnlyWifi().set(origOnlyWifi)
            translationPrefs.autoTranslateOnlyCharging().set(origOnlyCharging)
            translationPrefs.preRenderDownloadedTranslations().set(origPreRender)
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.translationEngine().set(origTrans)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
            translationPrefs.translateFromLanguage().set(origFrom)
            translationPrefs.translateToLanguage().set(origTo)
            translationPrefs.autoTranslateSourceLanguages().set(origSrcLangs)
            translationPrefs.autoTranslateSourceRule(SOURCE_ID_EN).set(origSrcRule)
        }
    }

    @Test
    fun heavyOver20MbTranslatedCbzUploadSplitsAndVerifiesTopic2() = runBlocking {
        val botToken = InstrumentationRegistry.getArguments().getString("telegram_bot_token")?.trim().orEmpty()
        Assume.assumeTrue("telegram_bot_token instrumentation arg required", botToken.isNotEmpty())

        val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val telegramPrefs = Injekt.get<TelegramPreferences>()
        val cloudManager = Injekt.get<TelegramCloudManager>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val database = Injekt.get<Database>()

        val origBotToken = telegramPrefs.botToken.get()
        val origChatId = telegramPrefs.chatId.get()
        val origForum = telegramPrefs.cloudChatIsForum.get()
        val origOrganize = telegramPrefs.cloudTopicOrganizeMode.get()
        val origDeleteLocal = telegramPrefs.deleteLocalAfterUpload.get()
        val origWorkDests = telegramPrefs.cloudWorkDestinationsJson.get()

        val runTag = System.currentTimeMillis() % 100_000L
        val dummySource = LocalComicSource(
            id = SOURCE_ID_EN,
            lang = "en",
            name = "Issue47 Heavy Source",
            baseUrl = "http://127.0.0.1",
            chapterPagesMap = emptyMap(),
        )
        var manga: Manga? = null
        val heavyCbz = File(targetContext.cacheDir, "nox_heavy_translated_$runTag.cbz")
        val progressSamples = mutableListOf<String>()

        try {
            sourceManager.registerTemporaryDebugSource(dummySource)
            manga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = SOURCE_ID_EN,
                        url = "/issue47/heavy/$runTag",
                        title = "NoxHeavy22MB_$runTag",
                        favorite = false,
                        initialized = true,
                    ),
                ),
            ).first()
            val ch = chapterRepo.addAll(
                listOf(
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/issue47/heavy/$runTag/ch1",
                        name = "Cap Heavy PT $runTag",
                        chapterNumber = 1.0,
                        sourceOrder = 0,
                    ),
                ),
            ).single()

            // Build a real > 22 MB translated CBZ (~24-28 MB total) containing high-res textured PNG pages with PT-BR dialogue
            java.util.zip.ZipOutputStream(heavyCbz.outputStream().buffered()).use { zip ->
                for (pageNum in 1..6) {
                    val w = 1500
                    val h = 2100
                    val pixels = IntArray(w * h)
                    var seed = 1337 + pageNum * 97
                    for (i in pixels.indices) {
                        seed = seed * 1664525 + 1013904223
                        val n = (seed ushr 24) and 0xFF
                        pixels[i] = Color.rgb(n, (n + pageNum * 25) and 0xFF, 255 - (n shr 1))
                    }
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                        setPixels(pixels, 0, w, 0, 0, w, h)
                    }
                    val c = Canvas(bmp)
                    val rect = RectF(160f, 180f, 1340f, 520f)
                    c.drawOval(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL })
                    c.drawOval(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 7f })
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        textSize = 52f
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                    }
                    c.drawText("PÁGINA TRADUZIDA #$pageNum — PT-BR", rect.centerX(), rect.centerY() - 16f, tp)
                    c.drawText("TESTE >22 MB NO TÓPICO #2!", rect.centerX(), rect.centerY() + 50f, tp)
                    val pngBytes = ByteArrayOutputStream().use {
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
                        bmp.recycle()
                        it.toByteArray()
                    }
                    zip.putNextEntry(java.util.zip.ZipEntry(String.format(java.util.Locale.US, "%03d.png", pageNum)))
                    zip.write(pngBytes)
                    zip.closeEntry()
                }
            }
            assertTrue("Expected >22 MB CBZ, got ${heavyCbz.length()}", heavyCbz.length() > 22L * 1024L * 1024L)

            telegramPrefs.botToken.set(botToken)
            telegramPrefs.chatId.set(TEST_CHAT_ID)
            telegramPrefs.cloudChatIsForum.set(true)
            telegramPrefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
            telegramPrefs.deleteLocalAfterUpload.set(false)
            TelegramCloudDestination.recordKnownTopic(telegramPrefs, TEST_CHAT_ID, TEST_TOPIC_ID, TEST_TOPIC_TITLE)
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    chatId = TEST_CHAT_ID,
                    topicId = TEST_TOPIC_ID,
                    topicTitle = TEST_TOPIC_TITLE,
                ),
            )

            val expectedKeyPrefix = "chap_${manga.id}_${ch.id}"
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                cloudManager.localUploadQueue.collect { q ->
                    q.firstOrNull { it.id == expectedKeyPrefix }?.let { item ->
                        if (item.stageDetail.isNotBlank()) {
                            progressSamples += "${item.status}:${item.progressPercent}:${item.stageDetail}"
                        }
                    }
                }
            }

            cloudManager.uploadChapter(
                manga = manga,
                chapter = ch,
                cbzFile = com.hippo.unifile.UniFile.fromFile(heavyCbz)!!,
                allowDeleteLocal = false,
                isTranslated = true,
                manualOverride = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            delay(400)
            collectorJob.cancel()

            val uploadedParts = cloudManager.getCloudIndex()
                .firstOrNull { it.title == manga.title }
                ?.chapters
                .orEmpty()
                .filter { it.name.startsWith(ch.name) }
            assertTrue("Expected >= 2 split CBZ parts in index, got ${uploadedParts.size}", uploadedParts.size >= 2)
            assertTrue("Expected live % progress updates, got $progressSamples", progressSamples.any { it.contains("Part 1/") })

            val hashes = cloudManager.loadLocalSyncedHashes().filter { it.seriesTitle == manga.title }
            val partsJson = JSONArray()
            uploadedParts.forEach { entry ->
                val hRec = hashes.firstOrNull { it.messageId == entry.messageId }
                partsJson.put(
                    JSONObject()
                        .put("chapterName", entry.name)
                        .put("messageId", entry.messageId)
                        .put("remoteFileId", entry.remoteFileId)
                        .put("sizeBytes", hRec?.sizeBytes ?: 0L)
                        .put("sha256", hRec?.sha256.orEmpty())
                        .put("recoverable", hRec?.recoverable == true),
                )
            }
            val resultObj = JSONObject()
                .put("runTag", runTag)
                .put("sourceCbzBytes", heavyCbz.length())
                .put("partCount", uploadedParts.size)
                .put("progressSamplesCount", progressSamples.size)
                .put("sampleProgress", JSONArray(progressSamples.distinct().take(12)))
                .put("parts", partsJson)
            File(targetContext.getExternalFilesDir(null)!!, "bloco2_heavy_upload_result.json")
                .writeText(resultObj.toString(2))
        } finally {
            heavyCbz.delete()
            runCatching {
                manga?.let { m ->
                    val chs = chapterRepo.getChapterByMangaId(m.id)
                    if (chs.isNotEmpty()) chapterRepo.removeChaptersWithIds(chs.map { it.id })
                    database.mangasQueries.deleteNonLibraryManga(listOf(SOURCE_ID_EN), keepReadManga = 0L)
                }
            }
            sourceManager.unregisterTemporaryDebugSource(SOURCE_ID_EN)
            telegramPrefs.botToken.set(origBotToken)
            telegramPrefs.chatId.set(origChatId)
            telegramPrefs.cloudChatIsForum.set(origForum)
            telegramPrefs.cloudTopicOrganizeMode.set(origOrganize)
            telegramPrefs.deleteLocalAfterUpload.set(origDeleteLocal)
            telegramPrefs.cloudWorkDestinationsJson.set(origWorkDests)
        }
    }

    @Test
    fun stage2_rawDefaultAntiDedupAndCleanNotificationLifecycle(): Unit = runBlocking {
        val botToken = InstrumentationRegistry.getArguments().getString("telegram_bot_token")?.trim().orEmpty()
        Assume.assumeTrue("telegram_bot_token instrumentation arg required", botToken.isNotEmpty())

        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val telegramPrefs = Injekt.get<TelegramPreferences>()
        val cloudManager = Injekt.get<TelegramCloudManager>()
        val storageManager = Injekt.get<tachiyomi.domain.storage.service.StorageManager>()

        assertEquals("ORIGINAL", telegramPrefs.cloudTranslationUploadMode.defaultValue())

        val origBotToken = telegramPrefs.botToken.get()
        val origChatId = telegramPrefs.chatId.get()
        val origForum = telegramPrefs.cloudChatIsForum.get()
        val origOrganize = telegramPrefs.cloudTopicOrganizeMode.get()
        val origMode = telegramPrefs.cloudTranslationUploadMode.get()
        val origDeleteLocal = telegramPrefs.deleteLocalAfterUpload.get()
        val origWorkDests = telegramPrefs.cloudWorkDestinationsJson.get()

        val runTag = System.currentTimeMillis() % 100_000L
        val seriesDirName = "Stage2E2E_$runTag"
        val chapFileName = "Ch01_$runTag.cbz"
        val chapDisplayName = "Cap. 01 ($runTag)"
        val localBase = storageManager.getLocalSourceDirectory()
        assertNotNull("LocalSource directory must exist", localBase)
        val seriesDir = localBase!!.createDirectory(seriesDirName)!!
        val chapUni = seriesDir.createFile(chapFileName)!!

        val localManga = Manga.create().copy(
            id = 9_900_000L + runTag,
            source = 0L,
            title = "Stage2 Telegram Audit $runTag",
            url = seriesDirName,
        )
        val localChap = Chapter.create().copy(
            id = 8_800_000L + runTag,
            mangaId = localManga.id,
            name = chapDisplayName,
            url = "$seriesDirName/$chapFileName",
        )

        var uploadedSha256 = ""
        try {
            // Create genuine 2-page CBZ locally and compute SHA-256
            val baos = ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(baos).use { zip ->
                for (p in 1..2) {
                    val bmp = Bitmap.createBitmap(640, 900, Bitmap.Config.ARGB_8888)
                    val c = Canvas(bmp)
                    c.drawColor(Color.WHITE)
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        textSize = 42f
                        textAlign = Paint.Align.CENTER
                    }
                    c.drawText("STAGE 2 E2E PAGE $p ($runTag)", 320f, 450f, tp)
                    val imgBytes = ByteArrayOutputStream().use { ob ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 90, ob)
                        bmp.recycle()
                        ob.toByteArray()
                    }
                    zip.putNextEntry(java.util.zip.ZipEntry("00$p.png"))
                    zip.write(imgBytes)
                    zip.closeEntry()
                }
            }
            val cbzBytes = baos.toByteArray()
            uploadedSha256 = java.security.MessageDigest.getInstance("SHA-256")
                .digest(cbzBytes)
                .joinToString("") { "%02x".format(it) }
            targetContext.contentResolver.openOutputStream(chapUni.uri, "wt")!!.use { it.write(cbzBytes) }

            telegramPrefs.botToken.set(botToken)
            telegramPrefs.chatId.set(TEST_CHAT_ID)
            telegramPrefs.cloudChatIsForum.set(true)
            telegramPrefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
            telegramPrefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.ORIGINAL.name)
            telegramPrefs.deleteLocalAfterUpload.set(false)
            TelegramCloudDestination.recordKnownTopic(telegramPrefs, TEST_CHAT_ID, TEST_TOPIC_ID, TEST_TOPIC_TITLE)
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(
                    mangaId = localManga.id,
                    mangaTitle = localManga.title,
                    chatId = TEST_CHAT_ID,
                    topicId = TEST_TOPIC_ID,
                    topicTitle = TEST_TOPIC_TITLE,
                ),
            )

            val firstQueue = cloudManager.enqueueLocalChaptersUpload(
                manga = localManga,
                chapters = listOf(localChap),
                skipDuplicates = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            val firstId = firstQueue.single().id
            assertEquals("PENDING", firstQueue.single().status)

            val deadline = System.currentTimeMillis() + 60_000L
            var terminalStatus = ""
            while (System.currentTimeMillis() < deadline) {
                val cur = cloudManager.localUploadQueue.value.firstOrNull { it.id == firstId }
                if (cur != null && cur.status in setOf("COMPLETED", "FAILED", "CANCELLED", "SKIPPED_DUPLICATE")) {
                    terminalStatus = cur.status
                    break
                }
                delay(200)
            }
            assertEquals("Expected first upload to COMPLETE in Topic #2", "COMPLETED", terminalStatus)

            val cloudEntry = cloudManager.getCloudIndex()
                .firstOrNull { it.title == localManga.title }
                ?.chapters
                ?.firstOrNull { it.name == chapDisplayName }
            assertNotNull("CloudIndex must record uploaded chapter", cloudEntry)
            assertEquals(TEST_CHAT_ID_LONG, cloudEntry!!.chatId)
            assertTrue("Uploaded messageId must be > 0", cloudEntry.messageId > 0L)

            // Verify notification 889911 is finalized (never stuck ongoing=true at 100%)
            delay(350)
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys notification --noredact")
            val dumpsysText = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
            val noxNotifBlock = dumpsysText.lineSequence()
                .dropWhile { !it.contains("id=889911") }
                .take(18)
                .joinToString("\n")
            assertFalse("Notification 889911 must NOT remain FLAG_ONGOING_EVENT after completion", noxNotifBlock.contains("FLAG_ONGOING_EVENT"))

            // Repeat enqueue -> MUST be skipped cleanly by anti-duplication
            val secondQueue = cloudManager.enqueueLocalChaptersUpload(
                manga = localManga,
                chapters = listOf(localChap),
                skipDuplicates = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            assertEquals("SKIPPED_DUPLICATE", secondQueue.single().status)

            File(targetContext.getExternalFilesDir(null)!!, "stage2_tg_e2e.json").writeText(
                JSONObject()
                    .put("runTag", runTag)
                    .put("mangaTitle", localManga.title)
                    .put("chapterName", chapDisplayName)
                    .put("messageId", cloudEntry.messageId)
                    .put("chatId", cloudEntry.chatId)
                    .put("sha256", uploadedSha256)
                    .put("repeatStatus", secondQueue.single().status)
                    .put("notifBlock", noxNotifBlock.take(300))
                    .toString(2),
            )
        } finally {
            runCatching { seriesDir.delete() }
            telegramPrefs.botToken.set(origBotToken)
            telegramPrefs.chatId.set(origChatId)
            telegramPrefs.cloudChatIsForum.set(origForum)
            telegramPrefs.cloudTopicOrganizeMode.set(origOrganize)
            telegramPrefs.cloudTranslationUploadMode.set(origMode)
            telegramPrefs.deleteLocalAfterUpload.set(origDeleteLocal)
            telegramPrefs.cloudWorkDestinationsJson.set(origWorkDests)
        }
    }

    @Test
    fun stageD_bothModeTranslatingNotifAndSoloLevelingRealUpload(): Unit = runBlocking {
        val botToken = InstrumentationRegistry.getArguments().getString("telegram_bot_token")?.trim().orEmpty()
        Assume.assumeTrue("telegram_bot_token instrumentation arg required", botToken.isNotEmpty())

        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val realSlDir = File(targetContext.getExternalFilesDir(null), "real_excelencia/sl_ss1")
        Assume.assumeTrue("Real sl_ss1 pages required at $realSlDir", realSlDir.isDirectory)

        val telegramPrefs = Injekt.get<TelegramPreferences>()
        val translationPrefs = Injekt.get<TranslationPreferences>()
        val cloudManager = Injekt.get<TelegramCloudManager>()
        val storageManager = Injekt.get<tachiyomi.domain.storage.service.StorageManager>()

        val origBotToken = telegramPrefs.botToken.get()
        val origChatId = telegramPrefs.chatId.get()
        val origForum = telegramPrefs.cloudChatIsForum.get()
        val origOrganize = telegramPrefs.cloudTopicOrganizeMode.get()
        val origMode = telegramPrefs.cloudTranslationUploadMode.get()
        val origDeleteLocal = telegramPrefs.deleteLocalAfterUpload.get()
        val origWorkDests = telegramPrefs.cloudWorkDestinationsJson.get()
        val origOcr = translationPrefs.ocrEngine().get()
        val origTr = translationPrefs.translationEngine().get()
        val origConsent = translationPrefs.onlineTranslationConsentGranted().get()
        val origFrom = translationPrefs.translateFromLanguage().get()
        val origTo = translationPrefs.translateToLanguage().get()

        val runTag = System.currentTimeMillis() % 100_000L
        val seriesDirName = "SoloLevelingRealBoth_$runTag"
        val chapFileName = "Solo_Leveling_Cap202_SS1_Real_$runTag.cbz"
        val chapDisplayName = "Cap. 202 (SS1 Real $runTag)"
        val localBase = storageManager.getLocalSourceDirectory()
        assertNotNull("LocalSource directory must exist", localBase)
        val seriesDir = localBase!!.createDirectory(seriesDirName)!!
        val chapUni = seriesDir.createFile(chapFileName)!!

        val localManga = Manga.create().copy(
            id = 9_950_000L + runTag,
            source = 0L,
            title = "Solo Leveling Real Both $runTag",
            url = seriesDirName,
        )
        val localChap = Chapter.create().copy(
            id = 8_850_000L + runTag,
            mangaId = localManga.id,
            name = chapDisplayName,
            url = "$seriesDirName/$chapFileName",
        )

        var rawSha256 = ""
        try {
            val realImages = listOf("01.jpg", "03.jpg", "04.jpg", "05.jpg", "06.jpg")
                .map { File(realSlDir, it) }
                .filter { it.isFile }
            assertTrue("Expected real Solo Leveling pages in $realSlDir", realImages.size >= 3)

            val baos = ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(baos).use { zip ->
                realImages.forEach { img ->
                    zip.putNextEntry(java.util.zip.ZipEntry(img.name))
                    zip.write(img.readBytes())
                    zip.closeEntry()
                }
            }
            val cbzBytes = baos.toByteArray()
            rawSha256 = java.security.MessageDigest.getInstance("SHA-256")
                .digest(cbzBytes)
                .joinToString("") { "%02x".format(it) }
            targetContext.contentResolver.openOutputStream(chapUni.uri, "wt")!!.use { it.write(cbzBytes) }

            translationPrefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.onlineTranslationConsentGranted().set(true)
            translationPrefs.translateFromLanguage().set("ENGLISH")
            translationPrefs.translateToLanguage().set("PORTUGUESE")

            telegramPrefs.botToken.set(botToken)
            telegramPrefs.chatId.set(TEST_CHAT_ID)
            telegramPrefs.cloudChatIsForum.set(true)
            telegramPrefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
            telegramPrefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.BOTH.name)
            telegramPrefs.deleteLocalAfterUpload.set(false)
            TelegramCloudDestination.recordKnownTopic(telegramPrefs, TEST_CHAT_ID, TEST_TOPIC_ID, TEST_TOPIC_TITLE)
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(
                    mangaId = localManga.id,
                    mangaTitle = localManga.title,
                    chatId = TEST_CHAT_ID,
                    topicId = TEST_TOPIC_ID,
                    topicTitle = TEST_TOPIC_TITLE,
                ),
            )

            val observedStatuses = mutableListOf<String>()
            val observedStageDetails = mutableListOf<String>()
            var sawTranslatingNotification = false
            val collectorJob = launch {
                cloudManager.localUploadQueue.collect { list ->
                    list.filter { it.mangaId == localManga.id }.forEach { item ->
                        if (observedStatuses.lastOrNull() != item.status) {
                            observedStatuses += item.status
                        }
                        if (item.stageDetail.isNotBlank() && observedStageDetails.lastOrNull() != item.stageDetail) {
                            observedStageDetails += item.stageDetail
                        }
                    }
                }
            }

            val queued = cloudManager.enqueueLocalChaptersUpload(
                manga = localManga,
                chapters = listOf(localChap),
                skipDuplicates = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            assertEquals("PENDING", queued.single().status)

            val deadline = System.currentTimeMillis() + 180_000L
            var terminalItem: LocalUploadQueueItem? = null
            while (System.currentTimeMillis() < deadline) {
                val item = cloudManager.localUploadQueue.value.firstOrNull { it.mangaId == localManga.id }
                if (item != null && item.status == "TRANSLATING" && !sawTranslatingNotification) {
                    val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys notification --noredact")
                    val text = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
                    val blk = text.lineSequence().dropWhile { !it.contains("id=889911") }.take(55).joinToString("\n")
                    if (blk.contains("Traduz", ignoreCase = true) || blk.contains("Translat", ignoreCase = true)) {
                        sawTranslatingNotification = true
                    }
                }
                if (item != null && item.status in setOf("COMPLETED", "FAILED", "CANCELLED")) {
                    terminalItem = item
                    break
                }
                delay(200)
            }
            collectorJob.cancel()

            assertNotNull("Upload item missing", terminalItem)
            assertEquals("BOTH upload must complete cleanly without error: ${terminalItem?.errorReason}", "COMPLETED", terminalItem?.status)
            assertTrue("Queue must have observed TRANSLATING state before completion, saw: $observedStatuses", "TRANSLATING" in observedStatuses)
            assertTrue(
                "Must display live translation progress during BOTH upload (notif=$sawTranslatingNotification, details=$observedStageDetails)",
                sawTranslatingNotification || observedStageDetails.any { it.contains("Traduz", ignoreCase = true) || it.contains("Translat", ignoreCase = true) },
            )

            val matchingRecords = cloudManager.transferHistory.value.filter {
                it.title == localManga.title && it.status == "COMPLETED"
            }
            assertTrue("Missing ORIGINAL COMPLETED upload in transferHistory: $matchingRecords", matchingRecords.any { it.artifactKind == "ORIGINAL" })
            assertTrue("Missing TRANSLATED COMPLETED upload in transferHistory: $matchingRecords", matchingRecords.any { it.artifactKind == "TRANSLATED" })
            matchingRecords.forEach { rec ->
                assertEquals("Must upload strictly to Topic #2", TEST_TOPIC_ID, rec.topicId)
            }

            val repeatQueue = cloudManager.enqueueLocalChaptersUpload(
                manga = localManga,
                chapters = listOf(localChap),
                skipDuplicates = true,
                overrideTopicId = TEST_TOPIC_ID,
            )
            assertEquals("SKIPPED_DUPLICATE", repeatQueue.single().status)

            val cloudEntryChapters = cloudManager.getCloudIndex()
                .firstOrNull { it.title == localManga.title }
                ?.chapters
                .orEmpty()

            File(targetContext.getExternalFilesDir(null)!!, "stageD_both_e2e.json").writeText(
                JSONObject()
                    .put("runTag", runTag)
                    .put("mangaTitle", localManga.title)
                    .put("chapterName", chapDisplayName)
                    .put("rawSha256", rawSha256)
                    .put("observedStatuses", JSONArray(observedStatuses))
                    .put("observedStageDetails", JSONArray(observedStageDetails))
                    .put("sawTranslatingNotification", sawTranslatingNotification)
                    .put("repeatStatus", repeatQueue.single().status)
                    .put(
                        "records",
                        JSONArray(
                            matchingRecords.map { r ->
                                JSONObject()
                                    .put("id", r.id)
                                    .put("kind", r.artifactKind)
                                    .put("chapterName", r.chapterName)
                                    .put("topicId", r.topicId)
                                    .put("sizeBytes", r.sizeBytes)
                                    .put("recoverable", r.recoverable)
                            },
                        ),
                    )
                    .put(
                        "cloudIndexChapters",
                        JSONArray(
                            cloudEntryChapters.map { c ->
                                JSONObject()
                                    .put("name", c.name)
                                    .put("messageId", c.messageId)
                                    .put("chatId", c.chatId)
                            },
                        ),
                    )
                    .toString(2),
            )
        } finally {
            runCatching { seriesDir.delete() }
            telegramPrefs.botToken.set(origBotToken)
            telegramPrefs.chatId.set(origChatId)
            telegramPrefs.cloudChatIsForum.set(origForum)
            telegramPrefs.cloudTopicOrganizeMode.set(origOrganize)
            telegramPrefs.cloudTranslationUploadMode.set(origMode)
            telegramPrefs.deleteLocalAfterUpload.set(origDeleteLocal)
            telegramPrefs.cloudWorkDestinationsJson.set(origWorkDests)
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.translationEngine().set(origTr)
            translationPrefs.onlineTranslationConsentGranted().set(origConsent)
            translationPrefs.translateFromLanguage().set(origFrom)
            translationPrefs.translateToLanguage().set(origTo)
        }
    }
}
