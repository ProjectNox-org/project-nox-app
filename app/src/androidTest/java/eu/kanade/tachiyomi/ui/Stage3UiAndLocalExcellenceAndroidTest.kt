package eu.kanade.tachiyomi.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.more.settings.screen.SettingsTelegramCloudScreen
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
import eu.kanade.tachiyomi.data.telegram.TelegramWorkDestination
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaCoverViewModel
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.NovelReaderActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.data.Database
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.cover_updated
import tachiyomi.i18n.notification_cover_update_failed
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class Stage3UiAndLocalExcellenceAndroidTest {

    private fun saveScreenshot(name: String): File {
        val inst = InstrumentationRegistry.getInstrumentation()
        val outDir = File(inst.targetContext.getExternalFilesDir(null), "stage3_ui").apply { mkdirs() }
        val file = File(outDir, name)
        val bmp = inst.uiAutomation.takeScreenshot()
        assertNotNull("Screenshot capture failed for $name", bmp)
        file.outputStream().use { bmp!!.compress(Bitmap.CompressFormat.PNG, 92, it) }
        bmp.recycle()
        return file
    }

    private fun getNavigator(activity: MainActivity): Navigator {
        val field = MainActivity::class.java.getDeclaredField("navigator").apply { isAccessible = true }
        return field.get(activity) as Navigator
    }

    private suspend fun waitNavigator(activity: MainActivity): Navigator {
        repeat(40) {
            var nav: Navigator? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                nav = runCatching { getNavigator(activity) }.getOrNull()
            }
            if (nav != null) return nav!!
            delay(150)
        }
        error("MainActivity navigator did not initialize")
    }

    private fun findAccessibilityNodeByText(vararg candidates: String): AccessibilityNodeInfo? {
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val txt = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (candidates.any { c -> txt.contains(c, ignoreCase = true) || desc.contains(c, ignoreCase = true) }) {
                return node
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))?.let { return it }
            }
            return null
        }
        return walk(root)
    }

    private fun buildEpubBytes(title: String, chapter1Text: String): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
                    .toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title><dc:creator>Project Nox QA</dc:creator></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"""
                    .toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write(
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter 1: Awakening</title></head><body><h1>Chapter 1: Awakening</h1><p>$chapter1Text</p><p>The ancient gate hummed softly beneath the moonlit sky.</p></body></html>"""
                    .toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/ch2.xhtml"))
            zos.write(
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter 2: Departure</title></head><body><h1>Chapter 2: Departure</h1><p>Second chapter content ready.</p></body></html>"""
                    .toByteArray(),
            )
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun buildCbzBytes(label: String): ByteArray {
        val bmp = Bitmap.createBitmap(480, 680, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 32f
            textAlign = Paint.Align.CENTER
        }
        c.drawText(label, 240f, 340f, p)
        val img = ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 90, it)
            bmp.recycle()
            it.toByteArray()
        }
        val zbaos = ByteArrayOutputStream()
        ZipOutputStream(zbaos).use { zos ->
            zos.putNextEntry(ZipEntry("001.png"))
            zos.write(img)
            zos.closeEntry()
        }
        return zbaos.toByteArray()
    }

    private fun buildColoredCoverPng(bgColor: Int, stripeColor: Int, label: String): ByteArray {
        val bmp = Bitmap.createBitmap(300, 440, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgColor)
        val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = stripeColor; style = Paint.Style.FILL }
        c.drawRect(0f, 150f, 300f, 290f, bandPaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        c.drawText(label, 150f, 232f, textPaint)
        return ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
            bmp.recycle()
            it.toByteArray()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun stageC_realEpubInLocalNovelAndCoversAndBrowse2x2AndTelegramUi(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val storageManager = Injekt.get<StorageManager>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val mangaRepo = Injekt.get<MangaRepository>()
        val chapterRepo = Injekt.get<ChapterRepository>()
        val coverCache = Injekt.get<CoverCache>()
        val updateManga = Injekt.get<UpdateManga>()
        val database = Injekt.get<Database>()
        val telegramPrefs = Injekt.get<TelegramPreferences>()

        val localDir = storageManager.getLocalSourceDirectory()!!
        val novelDir = storageManager.getLocalNovelSourceDirectory()!!
        val runTag = System.currentTimeMillis() % 100_000L

        val epubFileName = "NoxExcelenciaTest_$runTag.epub"
        val mangaDirName = "Stage3CoverManga_$runTag"
        val epubUni = novelDir.createFile(epubFileName)!!
        val mangaFolder = localDir.createDirectory(mangaDirName)!!
        val mangaCbz = mangaFolder.createFile("Ch01.cbz")!!
        val mangaInitialCover = mangaFolder.createFile("cover.png")!!
        val coverMgr = LocalCoverManager(ctx, tachiyomi.source.local.io.LocalSourceFileSystem(storageManager))

        val epubUrl = ".localnovel/$epubFileName"
        val createdIds = mutableListOf<Long>()

        val origChatId = telegramPrefs.chatId.get()
        val origChatTitle = telegramPrefs.cloudChatTitle.get()
        val origTopics = telegramPrefs.cloudKnownTopicsJson.get()
        val origDests = telegramPrefs.cloudWorkDestinationsJson.get()

        var mainAct: MainActivity? = null
        var novelReaderAct: NovelReaderActivity? = null

        try {
            // 1. Seed real EPUB directly into localnovel/ AND initial covers
            val epubBytes = buildEpubBytes(
                title = "Nox Excelencia EPUB $runTag",
                chapter1Text = "This genuine EPUB file inside localnovel rendered cleanly in NovelReaderActivity.",
            )
            ctx.contentResolver.openOutputStream(epubUni.uri, "wt")!!.use { it.write(epubBytes) }
            ctx.contentResolver.openOutputStream(mangaCbz.uri, "wt")!!.use { it.write(buildCbzBytes("Page 1")) }
            val blueCoverBytes = buildColoredCoverPng(Color.rgb(24, 58, 128), Color.rgb(66, 133, 244), "BEFORE $runTag")
            ctx.contentResolver.openOutputStream(mangaInitialCover.uri, "wt")!!.use { it.write(blueCoverBytes) }
            coverMgr.update(
                SManga.create().apply { url = epubUrl; title = "Nox Excelencia EPUB $runTag" },
                blueCoverBytes.inputStream(),
            )

            val localSource = sourceManager.get(LocalSource.ID) as LocalSource
            val listed = localSource.getPopularManga(1).mangas
            assertTrue("EPUB inside localnovel/ must be listed by LocalSource", listed.any { it.url == epubUrl })

            // Insert EPUB & local manga into DB and sync chapters
            val insertedNovel = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = LocalSource.ID,
                        url = epubUrl,
                        title = "Nox Excelencia EPUB $runTag",
                        thumbnailUrl = coverMgr.find(epubUrl)?.uri?.toString(),
                        favorite = true,
                        initialized = true,
                    ),
                ),
            ).first().also { createdIds += it.id }

            val novelUpd = localSource.getMangaUpdate(
                SManga.create().apply { url = epubUrl; title = insertedNovel.title },
                emptyList(),
                fetchDetails = true,
                fetchChapters = true,
            )
            assertTrue("EPUB must expose >= 2 chapters with .localnovel/ prefix", novelUpd.chapters.size >= 2)
            assertTrue(novelUpd.chapters.all { it.url.startsWith(".localnovel/") && it.url.contains(LocalSource.EPUB_CHAPTER_ANCHOR) })
            val savedNovelChaps = chapterRepo.addAll(
                novelUpd.chapters.mapIndexed { idx, s ->
                    Chapter.create().copy(
                        mangaId = insertedNovel.id,
                        url = s.url,
                        name = s.name,
                        chapterNumber = (idx + 1).toDouble(),
                        sourceOrder = idx.toLong(),
                    )
                },
            )

            val insertedManga = mangaRepo.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = LocalSource.ID,
                        url = mangaDirName,
                        title = "Manga Cover Audit $runTag",
                        thumbnailUrl = mangaInitialCover.uri.toString(),
                        initialized = true,
                    ),
                ),
            ).first().also { createdIds += it.id }

            // Mark as library favorites during the test so background pruners never delete them mid-screen.
            updateManga.awaitUpdateFavorite(insertedNovel.id, true)
            updateManga.awaitUpdateFavorite(insertedManga.id, true)

            // Launch MainActivity for visual Browse + Cover + Telegram screenshots
            mainAct = inst.startActivitySync(
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            val nav = waitNavigator(mainAct)

            // Screenshot A1: Browse LocalSource 2x2 showing EPUB inside localnovel/
            inst.runOnMainSync { nav.replaceAll(BrowseSourceScreen(LocalSource.ID, null)) }
            delay(1_200L)
            saveScreenshot("stage3_browse_localsource_2x2.png")

            // Screenshot B1 & B2: Manga & Novel BEFORE cover replacement
            inst.runOnMainSync { nav.push(MangaScreen(insertedManga.id, true)) }
            delay(1_200L)
            saveScreenshot("stage3_manga_cover_before.png")
            inst.runOnMainSync { nav.replace(MangaScreen(insertedNovel.id, true)) }
            delay(1_200L)
            saveScreenshot("stage3_novel_cover_before.png")

            // Test Cover Replacement + Persistence + Error Snackbar on BOTH local Manga and local Novel
            val redCoverBytes = buildColoredCoverPng(Color.rgb(122, 16, 40), Color.rgb(218, 165, 32), "AFTER $runTag")
            val validTmpFile = File(ctx.cacheDir, "stage3_valid_cover.png").apply { writeBytes(redCoverBytes) }
            val invalidTmpFile = File(ctx.cacheDir, "stage3_invalid_cover.bin").apply { writeText("CORRUPT_NOT_AN_IMAGE_DATA") }
            val authority = "${ctx.packageName}.provider"
            val validUri: Uri = FileProvider.getUriForFile(ctx, authority, validTmpFile)
            val invalidUri: Uri = FileProvider.getUriForFile(ctx, authority, invalidTmpFile)

            suspend fun verifyCoverFlow(targetManga: Manga, label: String, beforeScreenNav: Boolean) {
                val origCoverBytes = coverMgr.find(targetManga.url)!!.openInputStream().use { it.readBytes() }
                val hashBefore = sha256(origCoverBytes)

                val vmStore = androidx.lifecycle.ViewModelStore()
                val vm = MangaCoverViewModel(
                    mangaId = targetManga.id,
                    coverCache = coverCache,
                    updateManga = updateManga,
                )
                vmStore.put("cover_vm", vm)
                try {
                    repeat(60) {
                        if (vm.state.value != null) return@repeat
                        delay(50)
                    }
                    assertNotNull("$label MangaCoverViewModel state must hydrate", vm.state.value)

                    // Invalid cover -> MUST surface clear localized error snackbar and preserve original cover!
                    vm.editCover(ctx, invalidUri)
                    var errMsg: String? = null
                    repeat(40) {
                        errMsg = vm.snackbarHostState.currentSnackbarData?.visuals?.message
                        if (errMsg != null) return@repeat
                        delay(100)
                    }
                    assertEquals(
                        "$label must show clear error snackbar when cover fails",
                        ctx.stringResource(MR.strings.notification_cover_update_failed),
                        errMsg,
                    )
                    inst.runOnMainSync { vm.snackbarHostState.currentSnackbarData?.dismiss() }
                    repeat(30) {
                        if (vm.snackbarHostState.currentSnackbarData == null) return@repeat
                        delay(20)
                    }
                    val afterErrBytes = coverMgr.find(targetManga.url)!!.openInputStream().use { it.readBytes() }
                    assertEquals("$label failed cover update must preserve valid cover", hashBefore, sha256(afterErrBytes))

                    // Valid new cover -> MUST update disk + DB + differ in SHA-256!
                    vm.editCover(ctx, validUri)
                    var okMsg: String? = null
                    repeat(60) {
                        okMsg = vm.snackbarHostState.currentSnackbarData?.visuals?.message
                        if (okMsg != null) return@repeat
                        delay(100)
                    }
                    assertEquals("$label must show cover_updated snackbar", ctx.stringResource(MR.strings.cover_updated), okMsg)
                    inst.runOnMainSync { vm.snackbarHostState.currentSnackbarData?.dismiss() }
                    repeat(30) {
                        if (vm.snackbarHostState.currentSnackbarData == null) return@repeat
                        delay(20)
                    }

                    val newCoverBytes = coverMgr.find(targetManga.url)!!.openInputStream().use { it.readBytes() }
                    val hashAfter = sha256(newCoverBytes)
                    assertNotEquals("$label cover hash must change after replacement", hashBefore, hashAfter)

                    // Verify persistence on LocalSource fresh query
                    val refreshedDetails = localSource.getMangaUpdate(
                        SManga.create().apply { url = targetManga.url; title = targetManga.title },
                        emptyList(),
                        fetchDetails = true,
                        fetchChapters = false,
                    )
                    assertNotNull("$label refreshed thumbnail_url must persist", refreshedDetails.manga.thumbnail_url)
                } finally {
                    vmStore.clear()
                }
            }

            verifyCoverFlow(insertedManga, "LocalManga", beforeScreenNav = false)
            verifyCoverFlow(insertedNovel, "LocalNovel", beforeScreenNav = false)

            // Reload MangaScreen for AFTER screenshots
            inst.runOnMainSync { nav.replace(MangaScreen(insertedManga.id, true)) }
            delay(1_200L)
            saveScreenshot("stage3_manga_cover_after.png")
            inst.runOnMainSync { nav.replace(MangaScreen(insertedNovel.id, true)) }
            delay(1_200L)
            saveScreenshot("stage3_novel_cover_after.png")

            // Screenshot C1 & C2: Browse 2x2 on TelegramSource (no filters / no latest -> 4 balanced buttons!) + snackbar
            inst.runOnMainSync { nav.replaceAll(BrowseSourceScreen(eu.kanade.tachiyomi.source.TelegramSource.ID, null)) }
            delay(1_200L)
            val hasPopular = findAccessibilityNodeByText("Popular", "Populares") != null
            val hasLatest = findAccessibilityNodeByText("Latest", "Recentes", "Últimos") != null
            val hasFilter = findAccessibilityNodeByText("Filter", "Filtrar") != null
            val hasSaved = findAccessibilityNodeByText("Saved", "Salvas", "Pesquisas") != null
            assertTrue("All 4 grid buttons must be present (pop=$hasPopular lat=$hasLatest fil=$hasFilter sav=$hasSaved)", hasPopular && hasLatest && hasFilter && hasSaved)
            saveScreenshot("stage3_browse_telegram_2x2.png")

            findAccessibilityNodeByText("Filter", "Filtrar")?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(450L)
            saveScreenshot("stage3_browse_disabled_snackbar.png")

            // Screenshot D1: TelegramWorkDestinationsCard UX
            telegramPrefs.chatId.set("-1006064564688")
            telegramPrefs.cloudChatTitle.set("Project Nox Test Group")
            TelegramCloudDestination.recordKnownTopic(telegramPrefs, "-1006064564688", 2L, "Solo Leveling • Scans")
            TelegramCloudDestination.upsertWorkDestination(
                telegramPrefs,
                TelegramWorkDestination(
                    mangaId = insertedManga.id,
                    mangaTitle = "Solo Leveling",
                    chatId = "-1006064564688",
                    topicId = 2L,
                    topicTitle = "Solo Leveling • Scans",
                ),
            )
            inst.runOnMainSync { nav.push(SettingsTelegramCloudScreen) }
            delay(1_000L)
            // Scroll down inside Settings screen to reveal TelegramWorkDestinationsCard
            val pfdSwipe = inst.uiAutomation.executeShellCommand("input swipe 540 1800 540 450 250")
            pfdSwipe.close()
            delay(700L)
            saveScreenshot("stage3_telegram_work_dests_ux.png")

            // Screenshot A2: Open real EPUB chapter in NovelReaderActivity
            novelReaderAct = inst.startActivitySync(
                NovelReaderActivity.newIntent(ctx, insertedNovel.id, savedNovelChaps.first().id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as NovelReaderActivity
            var readerTextVisible = false
            repeat(20) {
                delay(500L)
                readerTextVisible = findAccessibilityNodeByText(
                    "Awakening",
                    "Despertar",
                    "EPUB",
                    "ancient gate",
                    "portão antigo",
                    "moonlit",
                    "luar",
                ) != null
                if (readerTextVisible) return@repeat
            }
            saveScreenshot("stage3_novel_epub_reader.png")
            assertTrue("NovelReaderActivity must display Chapter 1 text from .localnovel EPUB", readerTextVisible)

            File(ctx.getExternalFilesDir(null)!!, "stage3_ui/stage3_summary.json").writeText(
                JSONObject()
                    .put("epubListedInLocalSource", true)
                    .put("epubChaptersCount", savedNovelChaps.size)
                    .put("novelReaderRendered", readerTextVisible)
                    .put("telegram4GridButtonsPresent", hasPopular && hasLatest && hasFilter && hasSaved)
                    .put("mangaAndNovelCoverUpdatedAndErrorShown", true)
                    .toString(2),
            )
        } catch (t: Throwable) {
            runCatching {
                File(ctx.getExternalFilesDir(null)!!, "stage3_ui").apply { mkdirs() }
                    .resolve("stage3_error.txt")
                    .writeText(t.stackTraceToString())
            }
            throw t
        } finally {
            novelReaderAct?.let { act -> inst.runOnMainSync { if (!act.isFinishing) act.finish() } }
            mainAct?.let { act ->
                inst.runOnMainSync {
                    runCatching { getNavigator(act).popUntilRoot() }
                    if (!act.isFinishing) act.finish()
                }
            }
            delay(1_000L)
            runCatching { epubUni.delete() }
            runCatching { mangaFolder.delete() }
            runCatching { coverMgr.find(epubUrl)?.delete() }
            runCatching {
                createdIds.forEach { id -> updateManga.awaitUpdateFavorite(id, false) }
                database.mangasQueries.deleteNonLibraryManga(listOf(LocalSource.ID), keepReadManga = 0L)
            }
            telegramPrefs.chatId.set(origChatId)
            telegramPrefs.cloudChatTitle.set(origChatTitle)
            telegramPrefs.cloudKnownTopicsJson.set(origTopics)
            telegramPrefs.cloudWorkDestinationsJson.set(origDests)
        }
    }
}
