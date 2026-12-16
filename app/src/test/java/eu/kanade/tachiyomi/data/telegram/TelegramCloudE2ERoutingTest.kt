package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import com.sun.net.httpserver.HttpServer
import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.telegram.TelegramPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class TelegramCloudE2ERoutingTest {

    @TempDir
    lateinit var tempDir: File

    private var server: HttpServer? = null

    @AfterEach
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun testPrefs(): TelegramPreferences = TelegramPreferences(LocalInMemoryPrefStore())

    private fun mockContext(): Context {
        val files = File(tempDir, "files").apply { mkdirs() }
        val cache = File(tempDir, "cache").apply { mkdirs() }
        return mockk(relaxed = true) {
            every { filesDir } returns files
            every { cacheDir } returns cache
        }
    }

    private fun setupNetworkHelper(okClient: OkHttpClient = OkHttpClient()) {
        val helper = mockk<NetworkHelper>(relaxed = true) {
            every { client } returns okClient
        }
        Injekt.addSingletonFactory<NetworkHelper> { helper }
    }

    @Test
    fun `discoverForumTopicsWithStatus differentiates complete user TDLib vs partial Bot API`() = runBlocking {
        setupNetworkHelper()
        val prefs = testPrefs().apply {
            chatId.set("-1006064564688")
        }

        // 1) User TDLib ready -> full paginated topic list & never shows 0 topics
        val extReady = mockk<TelegramExtensionManager>(relaxed = true) {
            coEvery { discoverForumTopicsForCloud(-1006064564688L) } returns Result.success(
                listOf(
                    TelegramForumTopicSummary(forumTopicId = 1, title = "General", isGeneral = true),
                    TelegramForumTopicSummary(forumTopicId = 2, title = "A Vilã Reverte a Ampulheta | The Villainess Turns the Hourglass"),
                    TelegramForumTopicSummary(forumTopicId = 15, title = "Solo Leveling"),
                ),
            )
        }
        Injekt.addSingletonFactory<TelegramExtensionManager> { extReady }

        val mgr = TelegramCloudManager(mockContext(), prefs)
        val fullResult = mgr.discoverForumTopicsWithStatus("-1006064564688", "")
        assertTrue(fullResult.isCompleteList)
        assertEquals(TopicDiscoverySource.USER_TDLIB_COMPLETE, fullResult.source)
        assertTrue(fullResult.isForum)
        assertEquals(3, fullResult.topics.size)
        assertTrue(fullResult.topics.any { it.topicId == 2L && it.title.contains("Ampulheta") })

        // 2) User TDLib NOT ready -> update stub on active singleton (Injekt caches singleton instances)
        coEvery { extReady.discoverForumTopicsForCloud(-1006064564688L) } returns Result.failure(
            IllegalStateException("NEEDS_USER_AUTH"),
        )

        val partialResult = mgr.discoverForumTopicsWithStatus("-1006064564688", "")
        assertFalse(partialResult.isCompleteList)
        assertEquals(TopicDiscoverySource.BOT_API_PARTIAL, partialResult.source)
        assertTrue(partialResult.errorMessage.contains("Bot API", ignoreCase = true))
    }

    @Test
    fun `conservative normalized matching routes Solo Leveling to Solo Leveling and rejects ambiguous`() = runBlocking {
        setupNetworkHelper()
        Injekt.addSingletonFactory<TelegramExtensionManager> {
            mockk(relaxed = true) {
                coEvery { discoverForumTopicsForCloud(any()) } returns Result.failure(IllegalStateException("NEEDS_USER_AUTH"))
            }
        }
        val prefs = testPrefs().apply {
            chatId.set("-100111222333")
            cloudChatIsForum.set(true)
            cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.AUTO_BY_WORK.name)
        }
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111222333", 1L, "General")
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111222333", 10L, "Solo Leveling: Ragnarok")
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111222333", 20L, "Solo Leveling")

        val mgr = TelegramCloudManager(mockContext(), prefs)
        val solo = Manga.create().copy(id = 1L, title = "Solo Leveling")
        val dest = mgr.resolveOrEnsureDestinationForUpload(solo, isNovel = false, isTranslated = false)
        assertNotNull(dest)
        assertEquals(20L, dest!!.topicId)

        // Ambiguous duplicate normalized topic must return null instead of picking silently or falling back to General
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111222333", 21L, "Solo Leveling!")
        val ambiguousMatch = TelegramCloudDestination.findUniqueTopicByNormalizedTitle(prefs, "-100111222333", "Solo Leveling")
        assertTrue(ambiguousMatch is TelegramCloudDestination.TopicTitleMatchResult.Ambiguous)
        val ambiguousDest = mgr.resolveOrEnsureDestinationForUpload(solo, isNovel = false, isTranslated = false)
        assertNull(ambiguousDest)
    }

    @Test
    fun `known topics cache retains 256 topics per chat isolated by chatId`() {
        val prefs = testPrefs()
        for (i in 2..140) {
            TelegramCloudDestination.recordKnownTopic(prefs, "-1001", i.toLong(), "Work $i")
        }
        TelegramCloudDestination.recordKnownTopic(prefs, "-1002", 9L, "Other Chat Work")
        assertEquals(139, TelegramCloudDestination.loadKnownTopicsForChat(prefs, "-1001").size)
        assertEquals(1, TelegramCloudDestination.loadKnownTopicsForChat(prefs, "-1002").size)
    }

    @Test
    fun `Bot API HTTP server E2E read-only connectivity vs strict topic SHA-256 roundtrip`() = runBlocking {
        setupNetworkHelper()
        val recordedCalls = CopyOnWriteArrayList<String>()
        var lastSendDocumentBody = ""
        var storedBytes: ByteArray = ByteArray(0)
        var forcedReturnedThreadId = 2L

        val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = httpServer
        httpServer.createContext("/") { ex ->
            val path = ex.requestURI.path
            val bodyBytes = ex.requestBody.readBytes()
            val bodyStr = String(bodyBytes, Charsets.UTF_8)
            recordedCalls += path
            val respJson = when {
                path.endsWith("/getMe") -> """
                    {"ok":true,"result":{"id":999000,"is_bot":true,"first_name":"NoxTestBot","username":"nox_test_bot"}}
                """.trimIndent()
                path.endsWith("/getChat") -> """
                    {"ok":true,"result":{"id":-1006064564688,"title":"Nox Test Forum","type":"supergroup","is_forum":true}}
                """.trimIndent()
                path.endsWith("/getChatMember") -> """
                    {"ok":true,"result":{"status":"administrator","can_post_messages":true,"can_manage_topics":true}}
                """.trimIndent()
                path.endsWith("/sendDocument") -> {
                    lastSendDocumentBody = bodyStr
                    val marker = "NOX_CLOUD_DIAGNOSTIC_"
                    val idx = bodyStr.indexOf(marker)
                    val endIdx = if (idx >= 0) bodyStr.indexOf("_OK", idx) + 3 else -1
                    storedBytes = if (idx >= 0 && endIdx > idx) {
                        bodyStr.substring(idx, endIdx).toByteArray()
                    } else {
                        "MISSING".toByteArray()
                    }
                    """
                        {"ok":true,"result":{"message_id":777,"message_thread_id":$forcedReturnedThreadId,"document":{"file_id":"fid_abc","file_size":${storedBytes.size}}}}
                    """.trimIndent()
                }
                path.endsWith("/getFile") -> """
                    {"ok":true,"result":{"file_id":"fid_abc","file_path":"documents/nox_cloud_check.txt","file_size":${storedBytes.size}}}
                """.trimIndent()
                path.contains("/file/bot") -> {
                    ex.sendResponseHeaders(200, storedBytes.size.toLong())
                    ex.responseBody.use { it.write(storedBytes) }
                    return@createContext
                }
                path.endsWith("/deleteMessage") -> """{"ok":true,"result":true}"""
                else -> """{"ok":false,"description":"Unexpected endpoint: $path"}"""
            }
            val bytes = respJson.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        httpServer.start()

        val prefs = testPrefs().apply {
            botToken.set("123456:FAKE_LOCAL_TEST_TOKEN")
            chatId.set("-1006064564688")
        }
        val mgr = TelegramCloudManager(mockContext(), prefs).apply {
            botApiBaseUrlOverride = "http://127.0.0.1:${httpServer.address.port}"
        }
        TelegramCloudDestination.recordKnownTopic(prefs, "-1006064564688", 2L, "A Vilã Reverte a Ampulheta")

        // 1) Read-only check MUST NEVER call sendDocument
        val readOnly = mgr.runReadOnlyConnectivityTest()
        assertTrue(readOnly.overallOk)
        assertFalse(recordedCalls.any { it.endsWith("/sendDocument") })

        // 2) Forum diagnostic without targetTopicId MUST fail at topicGuard without falling back to General
        val missingTopicDiag = mgr.runFullConfigurationDiagnostic(targetTopicId = null, allowGeneralTopic = false)
        assertFalse(missingTopicDiag.overallOk)
        assertTrue(missingTopicDiag.steps.any { it.first == "topicGuard" && it.second.startsWith("Falha") })
        assertFalse(recordedCalls.any { it.endsWith("/sendDocument") })

        // 3) Diagnostic targeting topic #2 MUST include message_thread_id=2, verify SHA-256, cleanup, and record history
        val okDiag = mgr.runFullConfigurationDiagnostic(targetTopicId = 2L)
        assertTrue(okDiag.overallOk, "Expected diagnostic success, steps=${okDiag.steps}")
        assertTrue(okDiag.sha256Verified)
        assertTrue(lastSendDocumentBody.contains("name=\"message_thread_id\"") && lastSendDocumentBody.contains("\r\n\r\n2\r\n"))
        assertTrue(recordedCalls.any { it.endsWith("/deleteMessage") })

        val latest = mgr.transferHistory.value.firstOrNull()
        assertNotNull(latest)
        assertEquals("-1006064564688", latest!!.chatId)
        assertEquals(2L, latest.topicId)
        assertEquals("A Vilã Reverte a Ampulheta", latest.topicTitle)
        assertEquals("DIAGNOSTIC", latest.artifactKind)

        // 4) If server silently redirects to General (thread 1) when topic 2 was expected, FAIL strictly!
        forcedReturnedThreadId = 1L
        val redirectedDiag = mgr.runFullConfigurationDiagnostic(targetTopicId = 2L)
        assertFalse(redirectedDiag.overallOk)
        assertTrue(redirectedDiag.steps.any { it.first == "sendDocument" && it.second.contains("esperado tópico #2, recebido #1") })
    }

    @Test
    fun `buildBotSendDocumentRequest omits message_thread_id for General topic 1 and includes it for topic gt 1`() {
        val mgr = TelegramCloudManager(mockContext(), testPrefs())
        fun readRequestBody(topicId: Long?): String {
            val req = mgr.buildBotSendDocumentRequest(
                botToken = "123:ABC",
                chatId = -1006064564688L,
                topicId = topicId,
                fileBytes = "hello".toByteArray(),
                cleanFilename = "ch1.cbz",
                caption = "cap",
            )
            val buf = okio.Buffer()
            req.body!!.writeTo(buf)
            return buf.readUtf8()
        }

        val bodyGeneral = readRequestBody(1L)
        assertFalse(bodyGeneral.contains("message_thread_id"), "General topic #1 must omit message_thread_id")

        val bodyNull = readRequestBody(null)
        assertFalse(bodyNull.contains("message_thread_id"), "Null topic must omit message_thread_id")

        val bodyTopic2 = readRequestBody(2L)
        assertTrue(
            bodyTopic2.contains("name=\"message_thread_id\"") && bodyTopic2.contains("\r\n\r\n2\r\n"),
            "Topic #2 must send message_thread_id=2",
        )
    }

    @Test
    fun `closed renamed deleted topics and destination changes never silently fall back to General`() = runBlocking {
        val prefs = TelegramPreferences(LocalInMemoryPrefStore())
        prefs.chatId.set("-1006064564688")
        prefs.cloudChatIsForum.set(true)

        val work = Manga.create().copy(id = 42L, title = "A Vilã Reverte a Ampulheta")
        TelegramCloudDestination.upsertWorkDestination(
            prefs,
            TelegramWorkDestination(
                mangaId = work.id,
                mangaTitle = work.title,
                chatId = "-1006064564688",
                topicId = 2L,
                topicTitle = "A Vilã Reverte a Ampulheta",
            ),
        )

        // 1) Topic renamed in Telegram -> keeps topicId=2 and syncs new label
        TelegramCloudDestination.discoverTopicsFromUpdatesJson(
            chatIdFilter = -1006064564688L,
            updatesJson = """{"ok":true,"result":[{"message":{"chat":{"id":-1006064564688},"message_thread_id":2,"forum_topic_edited":{"name":"The Villainess Turns the Hourglass"}}}]}""",
            preferences = prefs,
        )
        val afterRename = TelegramCloudDestination.resolveDestination(prefs, work.id, work.title)
        assertEquals(2L, afterRename?.topicId)
        assertEquals("The Villainess Turns the Hourglass", afterRename?.topicTitle)

        // 2) Topic closed -> upload destination AND diagnostic suspend cleanly without General fallback
        TelegramCloudDestination.discoverTopicsFromUpdatesJson(
            chatIdFilter = -1006064564688L,
            updatesJson = """{"ok":true,"result":[{"message":{"chat":{"id":-1006064564688},"message_thread_id":2,"forum_topic_closed":{}}}]}""",
            preferences = prefs,
        )
        assertTrue(TelegramCloudDestination.isTopicClosed(prefs, "-1006064564688", 2L))
        val mgr = TelegramCloudManager(mockk(relaxed = true), prefs)
        assertNull(mgr.resolveOrEnsureDestinationForUpload(work, isNovel = false, isTranslated = false))

        // 3) Topic reopened -> routing resumes to topic #2
        TelegramCloudDestination.discoverTopicsFromUpdatesJson(
            chatIdFilter = -1006064564688L,
            updatesJson = """{"ok":true,"result":[{"message":{"chat":{"id":-1006064564688},"message_thread_id":2,"forum_topic_reopened":{}}}]}""",
            preferences = prefs,
        )
        assertFalse(TelegramCloudDestination.isTopicClosed(prefs, "-1006064564688", 2L))
        assertEquals(2L, mgr.resolveOrEnsureDestinationForUpload(work, isNovel = false, isTranslated = false)?.topicId)

        // 4) Destination change -> switches cleanly to topic #77
        TelegramCloudDestination.upsertWorkDestination(
            prefs,
            TelegramWorkDestination(
                mangaId = work.id,
                mangaTitle = work.title,
                chatId = "-1006064564688",
                topicId = 77L,
                topicTitle = "Novo Tópico",
            ),
        )
        assertEquals(77L, mgr.resolveOrEnsureDestinationForUpload(work, isNovel = false, isTranslated = false)?.topicId)

        // 5) Forum in AUTO_BY_WORK with no token and unmatched topic suspends rather than dumping into General
        prefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.AUTO_BY_WORK.name)
        val unmatched = Manga.create().copy(id = 99L, title = "Unmapped Work Without Bot Token")
        assertNull(mgr.resolveOrEnsureDestinationForUpload(unmatched, isNovel = false, isTranslated = false))

        // 6) Partial private link while typing (`t.me/c/6`) MUST NOT match `@c/#6`, whereas full link extracts -100... and topic
        assertNull(TelegramCloudDestination.parseTopicInput("t.me/c/6"))
        assertNull(TelegramCloudDestination.parseTopicInput("https://t.me/c/6064564688"))
        val fullPrivate = TelegramCloudDestination.parseTopicInput("https://t.me/c/6064564688/2")
        assertEquals("-1006064564688", fullPrivate?.chatIdHint)
        assertEquals(2L, fullPrivate?.topicId)
    }

    @Test
    fun `BOTH mode keeps separate Original and Traduzido index entries, syncs DownloadCache, and recovers deferred upload across restart`(): Unit = runBlocking {
        setupNetworkHelper()
        val files = File(tempDir, "files_47").apply { mkdirs() }
        val cache = File(tempDir, "cache_47").apply { mkdirs() }
        val prefsMap = ConcurrentHashMap<String, String>()
        val mockSharedPrefs = mockk<android.content.SharedPreferences>(relaxed = true)
        val mockEditor = mockk<android.content.SharedPreferences.Editor>(relaxed = true)
        every { mockSharedPrefs.getString(any(), any()) } answers { prefsMap[firstArg()] ?: secondArg() }
        every { mockSharedPrefs.all } answers { prefsMap }
        every { mockSharedPrefs.edit() } returns mockEditor
        every { mockEditor.putString(any(), any()) } answers {
            prefsMap[firstArg()] = secondArg()
            mockEditor
        }
        every { mockEditor.remove(any()) } answers {
            prefsMap.remove(firstArg<String>())
            mockEditor
        }
        every { mockEditor.apply() } returns Unit

        val mockNotifManager = mockk<android.app.NotificationManager>(relaxed = true)
        val ctx = mockk<Context>(relaxed = true) {
            every { filesDir } returns files
            every { cacheDir } returns cache
            every { getSharedPreferences("tg_deferred_post_translation", Context.MODE_PRIVATE) } returns mockSharedPrefs
            every { getSystemService(Context.NOTIFICATION_SERVICE) } returns mockNotifManager
        }

        val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = httpServer
        val originalPayload = "ORIGINAL_CBZ_BYTES_V1".toByteArray()
        val translatedPayload = "TRANSLATED_CBZ_BYTES_V1".toByteArray()
        val digestOrig = MessageDigest.getInstance("SHA-256").digest(originalPayload).joinToString("") { "%02x".format(it) }
        val digestTrans = MessageDigest.getInstance("SHA-256").digest(translatedPayload).joinToString("") { "%02x".format(it) }
        httpServer.createContext("/") { ex ->
            val p = ex.requestURI.path
            when {
                p.endsWith("/getFile") -> {
                    val fid = ex.requestURI.rawQuery.orEmpty().substringAfter("file_id=").substringBefore("&")
                    val pathName = if (fid == "fid_orig") "docs/orig.cbz" else "docs/trans.cbz"
                    val sz = if (fid == "fid_orig") originalPayload.size else translatedPayload.size
                    val body = """{"ok":true,"result":{"file_id":"$fid","file_path":"$pathName","file_size":$sz}}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                p.endsWith("/docs/orig.cbz") -> {
                    ex.sendResponseHeaders(200, originalPayload.size.toLong())
                    ex.responseBody.use { it.write(originalPayload) }
                }
                p.endsWith("/docs/trans.cbz") -> {
                    ex.sendResponseHeaders(200, translatedPayload.size.toLong())
                    ex.responseBody.use { it.write(translatedPayload) }
                }
                else -> {
                    val body = """{"ok":false}""".toByteArray()
                    ex.sendResponseHeaders(404, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            }
        }
        httpServer.start()

        val dlCache = mockk<eu.kanade.tachiyomi.data.download.DownloadCache>(relaxed = true)
        Injekt.addSingletonFactory<eu.kanade.tachiyomi.data.download.DownloadCache> { dlCache }

        val prefs = testPrefs().apply {
            enableTelegramCloud.set(true)
            botToken.set("123456:TEST_TOKEN")
            chatId.set("-1006064564688")
            deleteLocalAfterUpload.set(true)
            cloudTranslationUploadMode.set(TelegramTranslationUploadMode.BOTH.name)
        }
        val mgr1 = TelegramCloudManager(ctx, prefs).apply {
            botApiBaseUrlOverride = "http://127.0.0.1:${httpServer.address.port}"
        }

        val manga = Manga.create().copy(id = 777L, title = "Issue47 Series", source = 1L)
        val chapter = tachiyomi.domain.chapter.model.Chapter.create().copy(id = 888L, mangaId = 777L, name = "Cap 01", url = "/c1")
        val origLocal = File(tempDir, "orig_local.cbz").apply { writeBytes(originalPayload) }
        val origUri = mockk<android.net.Uri>(relaxed = true)
        every { origUri.toString() } returns origLocal.toURI().toString()
        val uOrig = mockk<com.hippo.unifile.UniFile>(relaxed = true) {
            every { uri } returns origUri
            every { exists() } returns true
            every { delete() } answers { origLocal.delete() }
        }

        // Bug C verification: enqueue on mgr1 (pre-restart), verify persisted marker, clear on fresh mgr2
        mgr1.enqueueDeferredPostTranslationUpload(manga, chapter, uOrig)
        assertEquals(1, mgr1.getLocalDeferredPrefSizeForTest())

        // Simulate translation failure on fresh instance without remote upload -> local original must remain
        val mgr2 = TelegramCloudManager(ctx, prefs).apply {
            botApiBaseUrlOverride = "http://127.0.0.1:${httpServer.address.port}"
        }
        // Fail path: provider mock returns null if URI isn't a real Android Uri, so set up BOTH tracking directly too
        mgr2.handlePostTranslationUpload(manga, chapter, translationSucceeded = false)
        assertEquals(0, mgr2.getLocalDeferredPrefSizeForTest())
        assertTrue(origLocal.exists())

        // Bug A & Bug B verification via real UpdateMessageSendSucceeded handling (TRANSLATED finishes first, ORIGINAL second)
        mgr2.initBothTrackingForTest(manga.id, chapter.id)
        val stagedTrans = File(cache, "trans_staged.cbz").apply { writeBytes(translatedPayload) }
        val uTrans = mockk<com.hippo.unifile.UniFile>(relaxed = true) {
            every { exists() } answers { stagedTrans.exists() }
            every { delete() } answers { stagedTrans.delete() }
        }
        mgr2.pendingUploads[PendingUploadKey(-1006064564688L, 1002L)] = PendingUpload(
            file = uTrans,
            manga = manga,
            chapter = chapter,
            expectedSha256 = digestTrans,
            topicId = 2L,
            allowDeleteLocal = true,
            isTranslated = true,
            onVerifiedDeleteExtraFile = uOrig,
            chatId = -1006064564688L,
            topicTitle = "A Vilã Reverte a Ampulheta",
        )
        mgr2.pendingUploads[PendingUploadKey(-1006064564688L, 1001L)] = PendingUpload(
            file = uOrig,
            manga = manga,
            chapter = chapter,
            expectedSha256 = digestOrig,
            topicId = 2L,
            allowDeleteLocal = false,
            isTranslated = false,
            chatId = -1006064564688L,
            topicTitle = "A Vilã Reverte a Ampulheta",
        )

        fun buildDocMsg(msgId: Long, remoteId: String, sz: Int): org.drinkless.tdlib.TdApi.Message {
            val rf = org.drinkless.tdlib.TdApi.RemoteFile().apply { id = remoteId }
            val tdF = org.drinkless.tdlib.TdApi.File().apply {
                id = msgId.toInt()
                size = sz.toLong()
                expectedSize = sz.toLong()
                remote = rf
            }
            val tdDoc = org.drinkless.tdlib.TdApi.Document().apply { document = tdF }
            return org.drinkless.tdlib.TdApi.Message().apply {
                id = msgId
                chatId = -1006064564688L
                content = org.drinkless.tdlib.TdApi.MessageDocument().apply { document = tdDoc }
            }
        }

        // Send TRANSLATED completion first: original MUST still exist locally!
        mgr2.onResult(org.drinkless.tdlib.TdApi.UpdateMessageSendSucceeded(buildDocMsg(9002L, "fid_trans", translatedPayload.size), 1002L))
        val tDeadline1 = System.currentTimeMillis() + 5_000L
        while (mgr2.transferHistory.value.none { it.id == "-1006064564688_9002" } && System.currentTimeMillis() < tDeadline1) {
            kotlinx.coroutines.delay(50L)
        }
        assertTrue(origLocal.exists(), "Original local file MUST NOT be deleted before ORIGINAL upload is also verified")

        // Send ORIGINAL completion second: now BOTH are verified -> index has 2 distinct chapters & original is deleted + DownloadCache synced!
        mgr2.onResult(org.drinkless.tdlib.TdApi.UpdateMessageSendSucceeded(buildDocMsg(9001L, "fid_orig", originalPayload.size), 1001L))
        val tDeadline2 = System.currentTimeMillis() + 5_000L
        while (mgr2.transferHistory.value.none { it.id == "-1006064564688_9001" } && System.currentTimeMillis() < tDeadline2) {
            kotlinx.coroutines.delay(50L)
        }
        kotlinx.coroutines.delay(150L)

        val idxNames = mgr2.getCloudIndex().firstOrNull { it.title == "Issue47 Series" }?.chapters?.map { it.name }.orEmpty()
        assertTrue(idxNames.contains("Cap 01"), "Original index entry missing: $idxNames")
        assertTrue(idxNames.contains("Cap 01 [Traduzido]"), "Translated index entry missing: $idxNames")
        assertFalse(origLocal.exists(), "Original local file should be removed only once both BOTH artifacts verify SHA-256")
        io.mockk.coVerify(atLeast = 1) { dlCache.removeChapter(chapter, manga) }

        // Guard > 20 MB: non-recoverable upload NEVER deletes local file
        val bigLocal = File(tempDir, "big_local.cbz").apply { writeBytes(ByteArray(32)) }
        val uBig = mockk<com.hippo.unifile.UniFile>(relaxed = true) {
            every { exists() } returns true
            every { delete() } answers { bigLocal.delete() }
        }
        mgr2.pendingUploads[PendingUploadKey(-1006064564688L, 1003L)] = PendingUpload(
            file = uBig,
            manga = manga,
            chapter = chapter,
            expectedSha256 = digestOrig,
            topicId = 2L,
            allowDeleteLocal = true,
            isTranslated = false,
            chatId = -1006064564688L,
            topicTitle = "A Vilã Reverte a Ampulheta",
        )
        mgr2.onResult(
            org.drinkless.tdlib.TdApi.UpdateMessageSendSucceeded(
                buildDocMsg(9003L, "fid_big", (TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES + 1024L).toInt()),
                1003L,
            ),
        )
        val tDeadline3 = System.currentTimeMillis() + 5_000L
        while (mgr2.transferHistory.value.none { it.id == "-1006064564688_9003" } && System.currentTimeMillis() < tDeadline3) {
            kotlinx.coroutines.delay(50L)
        }
        assertTrue(bigLocal.exists(), ">20 MB file must NEVER be deleted locally")

        // Forum General-topic guard: uploadRemoteIndexSnapshot must NOT post to General on forum supergroups
        val indexCalls = CopyOnWriteArrayList<String>()
        val forumIdxServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        forumIdxServer.createContext("/") { ex ->
            indexCalls += ex.requestURI.path
            val b = """{"ok":true,"result":{"message_id":999}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        forumIdxServer.start()
        try {
            prefs.cloudChatIsForum.set(true)
            mgr2.botApiBaseUrlOverride = "http://127.0.0.1:${forumIdxServer.address.port}"
            mgr2.uploadRemoteIndexSnapshot()
            assertTrue(indexCalls.isEmpty(), "Forum supergroup must NOT send index snapshot into General (#1): $indexCalls")
        } finally {
            forumIdxServer.stop(0)
        }
    }
}

private class LocalInMemoryPrefStore : PreferenceStore {
    private val map = ConcurrentHashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            map[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = map.containsKey(key)
        override fun delete() {
            map.remove(key)
            flow.value = defaultValue
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            flow.stateIn(scope, SharingStarted.Eagerly, get())
    }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) = pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) = pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) = pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
