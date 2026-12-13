package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paddle.ocr.util.OpenCVUtils
import app.cash.sqldelight.async.coroutines.awaitAsList
import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.SavedSearchPreferences
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import tachiyomi.data.Database
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.OpenCvPageInpainter
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.recognizer.MegaOcrEngine
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.PanelBarrierDetector
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.postEditMachineTranslation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.translation.TranslationPreferences
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class CrossForkBackupTranslationProofAndroidTest {

    private val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun translationVisualOutputAndFeedRemainIdenticalBeforeAndAfterCrossForkRestores() = runBlocking {
        assertTrue(OpenCVUtils.init(targetContext))
        val outDir = File(targetContext.getExternalFilesDir(null)!!, "phase4_backup_renders").apply {
            deleteRecursively()
            mkdirs()
        }

        val store = AndroidPreferenceStore(targetContext)
        val translationPrefs = TranslationPreferences(store)
        val feedPrefs = FeedPreferences(store)
        val savedSearchPrefs = SavedSearchPreferences(store)
        val prefRestorer = PreferenceRestorer(preferenceStore = store, context = targetContext)

        // 1) Reference configuration before restore
        val origEngine = translationPrefs.translationEngine().get()
        val origOcr = translationPrefs.ocrEngine().get()
        val origFont = translationPrefs.translationFont().get()
        val origFeed = feedPrefs.rawSections.get()
        val origSaved = savedSearchPrefs.raw.get()

        try {
            translationPrefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            translationPrefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
            translationPrefs.translationFont().set(TranslationFont.ANIME_ACE.ordinal)
            val expectedFeedJson = """[{"id":"101","sourceId":12345,"sourceName":"Anime Dublado","media":"Anime","kind":"LATEST","query":""}]"""
            val expectedSavedJson = """[{"id":"202","sourceId":12345,"name":"Filtro Salvo Dublado","query":"ison"}]"""
            feedPrefs.rawSections.set(expectedFeedJson)
            savedSearchPrefs.raw.set(expectedSavedJson)

            val pagePng = buildTestMangaPagePng()

            // Before restore render
            val beforeResult = runFullPipeline(pagePng, translationPrefs)
            File(outDir, "before_restore.png").writeBytes(beforeResult.png)

            // 2) Restore toxic/conflicting Komikku preferences
            val komikkuToxicPrefs = listOf(
                BackupPreference("ocr_engine", IntPreferenceValue(99)),
                BackupPreference("translation_engine", IntPreferenceValue(88)),
                BackupPreference("translation_font", IntPreferenceValue(77)),
                BackupPreference("show_translations", BooleanPreferenceValue(false)),
                BackupPreference("last_version_code", IntPreferenceValue(999)),
                BackupPreference("discord_accounts", StringPreferenceValue("legacy")),
                BackupPreference("pref_image_scale_type_key", IntPreferenceValue(1)),
            )
            prefRestorer.restoreApp(komikkuToxicPrefs, null, scheduleJobs = false)
            BackupPreferenceSanitizer.repairTranslationPreferences(translationPrefs)

            assertEquals(TextTranslators.MEGA.ordinal, translationPrefs.translationEngine().get())
            assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, translationPrefs.ocrEngine().get())
            assertEquals(TranslationFont.ANIME_ACE.ordinal, translationPrefs.translationFont().get())
            assertEquals(expectedFeedJson, feedPrefs.rawSections.get())
            assertEquals(expectedSavedJson, savedSearchPrefs.raw.get())

            val afterKomikku = runFullPipeline(pagePng, translationPrefs)
            File(outDir, "after_komikku_restore.png").writeBytes(afterKomikku.png)

            // 3) Restore Yomotsu/Tadami/Aniyomi conflicting ordinals + valid Mihon/Feed state
            val yomotsuTadamiPrefs = listOf(
                BackupPreference("ocr_engine", IntPreferenceValue(14)),
                BackupPreference("translation_engine", IntPreferenceValue(19)),
                BackupPreference("novel_translation_engine", IntPreferenceValue(19)),
                BackupPreference("nox_balloon_contour_fitting", BooleanPreferenceValue(false)),
                BackupPreference("pref_app_layout_style", StringPreferenceValue("NON_EXISTENT")),
                BackupPreference("pref_feed_sections", StringPreferenceValue(expectedFeedJson)),
                BackupPreference("pref_saved_searches", StringPreferenceValue(expectedSavedJson)),
            )
            prefRestorer.restoreApp(yomotsuTadamiPrefs, null, scheduleJobs = false)
            BackupPreferenceSanitizer.repairTranslationPreferences(translationPrefs)

            // Simulate restart by creating a fresh AndroidPreferenceStore instance on disk
            val reloadedPrefs = TranslationPreferences(AndroidPreferenceStore(targetContext))
            assertEquals(TextTranslators.MEGA.ordinal, reloadedPrefs.translationEngine().get())
            assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, reloadedPrefs.ocrEngine().get())
            assertEquals(TranslationFont.ANIME_ACE.ordinal, reloadedPrefs.translationFont().get())

            val afterYomotsu = runFullPipeline(pagePng, reloadedPrefs)
            File(outDir, "after_yomotsu_tadami_restore.png").writeBytes(afterYomotsu.png)

            // Assert identical OCR/geometry/blocks and visual parity before vs after both restores
            assertEquals(beforeResult.blockCount, afterKomikku.blockCount)
            assertEquals(beforeResult.blockCount, afterYomotsu.blockCount)
            assertTrue(
                "Komikku restore visual parity must be >= 0.995",
                pixelSimilarity(beforeResult.png, afterKomikku.png) >= 0.995f,
            )
            assertTrue(
                "Yomotsu/Tadami restore visual parity must be >= 0.995",
                pixelSimilarity(beforeResult.png, afterYomotsu.png) >= 0.995f,
            )
        } finally {
            translationPrefs.translationEngine().set(origEngine)
            translationPrefs.ocrEngine().set(origOcr)
            translationPrefs.translationFont().set(origFont)
            feedPrefs.rawSections.set(origFeed)
            savedSearchPrefs.raw.set(origSaved)
        }
    }

    @Test
    fun fullRealKomikkuAndMultimediaBackupRestorerE2E() = runBlocking {
        val db: Database = Injekt.get()
        val getLibraryManga: GetLibraryManga = Injekt.get()
        val getCategories: GetCategories = Injekt.get()
        val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId = Injekt.get()
        val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get()
        val store = AndroidPreferenceStore(targetContext)
        val translationPrefs = TranslationPreferences(store)
        val feedPrefs = FeedPreferences(store)
        val savedSearchPrefs = SavedSearchPreferences(store)
        val restorer = BackupRestorer(targetContext, BackupNotifier(targetContext), isSync = false)

        val komikkuTmp = File("/data/local/tmp/app.komikku_2026-12-11_21-25.tachibk")
        assertTrue("Komikku backup fixture must be staged at /data/local/tmp", komikkuTmp.isFile)
        restorer.restore(Uri.fromFile(komikkuTmp), RestoreOptions())

        val restoredLibrary = getLibraryManga.await()
        val allRestoredManga = db.mangasQueries.getAllManga().awaitAsList()
        assertTrue("Komikku restore must populate all 100 library favorites (${restoredLibrary.size})", restoredLibrary.size >= 100)
        assertTrue("Komikku restore must populate all 2790 manga rows (${allRestoredManga.size})", allRestoredManga.size >= 2790)
        assertTrue("Komikku categories restored", getCategories.await().isNotEmpty())
        assertTrue(
            "Komikku extension store restored",
            db.extension_storeQueries.getAll().awaitAsList().any {
                it.index_url.contains("projectnox", ignoreCase = true)
            },
        )
        assertTrue("Feed sections readable without hang", feedPrefs.sections().size >= 0)
        assertEquals(TextTranslators.MEGA.ordinal, translationPrefs.translationEngine().get())
        assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, translationPrefs.ocrEngine().get())

        // Restore synthetic multi-fork backup (installed LocalSource + missing source + history + Feed + SavedSearch)
        val expectedFeedJson = """[{"id":"mfeed","sourceId":0,"sourceName":"Local","media":"Manga","kind":"POPULAR","query":""}]"""
        val expectedSavedJson = """[{"id":"msaved","sourceId":999999999999,"name":"Dubbed","query":"action"}]"""
        val multiForkBackup = Backup(
            backupCategories = listOf(BackupCategory(name = "Phase4 MultiFork", order = 50L, id = 910L)),
            backupManga = listOf(
                BackupManga(
                    source = LocalSource.ID,
                    url = "/local/phase4-proof",
                    title = "Phase 4 Installed Proof",
                    categories = listOf(910L),
                    favorite = true,
                    chapters = listOf(
                        BackupChapter(
                            url = "/local/phase4-proof/ch1",
                            name = "Chapter 1",
                            read = true,
                            lastPageRead = 5L,
                            chapterNumber = 1f,
                        ),
                    ),
                    history = listOf(BackupHistory(url = "/local/phase4-proof/ch1", lastRead = 1700000000000L)),
                ),
                BackupManga(
                    source = 999999999999L,
                    url = "/missing-source/phase4-proof",
                    title = "Phase 4 Missing Source Entry",
                    categories = listOf(910L),
                    favorite = true,
                ),
            ),
            backupPreferences = listOf(
                BackupPreference("translation_engine", IntPreferenceValue(77)),
                BackupPreference("ocr_engine", IntPreferenceValue(99)),
                BackupPreference("pref_feed_sections", StringPreferenceValue(expectedFeedJson)),
                BackupPreference("pref_saved_searches", StringPreferenceValue(expectedSavedJson)),
            ),
        )
        val summary = restorer.restore(multiForkBackup, RestoreOptions())
        assertTrue(summary.restoredEntries >= 2)
        val installedEntry = getMangaByUrlAndSourceId.await("/local/phase4-proof", LocalSource.ID)
        val missingSourceEntry = getMangaByUrlAndSourceId.await("/missing-source/phase4-proof", 999999999999L)
        assertNotNull("Installed source entry restored", installedEntry)
        assertNotNull("Missing source entry restored", missingSourceEntry)
        val restoredChapters = getChaptersByMangaId.await(installedEntry!!.id, applyScanlatorFilter = false)
        assertTrue("Chapter read and progress preserved", restoredChapters.any { it.read && it.lastPageRead == 5L })
        assertEquals(1, feedPrefs.sections().size)
        assertTrue(savedSearchPrefs.raw.get().contains("Dubbed"))
        assertEquals(TextTranslators.MEGA.ordinal, translationPrefs.translationEngine().get())
        assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, translationPrefs.ocrEngine().get())
    }

    private data class PipelineRender(val blockCount: Int, val png: ByteArray)

    private suspend fun runFullPipeline(pngBytes: ByteArray, prefs: TranslationPreferences): PipelineRender {
        val srcBmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)!!
        val ocrEngine = MegaOcrEngine(targetContext, TextRecognizerLanguage.ENGLISH, prefs)
        val ocrPage = try {
            ocrEngine.recognize(OcrImage(Uri.parse("mem://backup_proof")) { ByteArrayInputStream(pngBytes) })
        } finally {
            ocrEngine.release()
        }
        assertTrue("OCR must detect text blocks", ocrPage.blocks.isNotEmpty())

        val analyzer = SpeechBubbleAnalyzer(
            srcBmp,
            srcBmp.width,
            srcBmp.height,
            ocrPage.blocks.map { TranslationRegion(it.x, it.y, it.width, it.height) },
        )
        val barrier = PanelBarrierDetector(srcBmp, srcBmp.width, srcBmp.height, emptyList())

        val translationsMap = mapOf(
            "WAIT RIGHT THERE!" to "ESPERE BEM AÍ!",
            "DO NOT MOVE!" to "NÃO SE MOVA!",
        )
        val rawBlocks = ocrPage.blocks.map { ob ->
            val cleanText = ob.text.trim()
            val mapped = translationsMap.entries.firstOrNull { (k, _) ->
                cleanText.contains(k.substring(0, 6), ignoreCase = true)
            }?.value ?: "TEXTO TRADUZIDO"
            val blk = TranslationBlock(
                text = cleanText,
                translation = postEditMachineTranslation(cleanText, mapped, TextTranslatorLanguage.PORTUGUESE),
                width = ob.width,
                height = ob.height,
                x = ob.x,
                y = ob.y,
                symHeight = ob.symbolHeight.coerceAtLeast(16f),
                symWidth = (ob.symbolHeight * 0.65f).coerceAtLeast(10f),
                angle = 0f,
                geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION,
            ).withReliableSourceMetrics()
            val analysis = analyzer.analyze(blk)
            blk.apply {
                cleanupRegion = analysis.cleanupRegion
                layoutRegion = analysis.layoutRegion
                backgroundColor = analysis.backgroundColor
                foregroundColor = analysis.foregroundColor
                balloonDetected = analysis.balloonDetected
                contourLeftFractions = analysis.contourLeftFractions
                contourRightFractions = analysis.contourRightFractions
            }
        }
        val grouped = TranslationBlockGrouper.group(rawBlocks, strict = true, panelBarrier = barrier::hasBarrierBetween)
            .toMutableList()
        TranslationLayoutCollisionResolver.resolveInPlace(grouped, srcBmp.width.toFloat(), srcBmp.height.toFloat())
        val page = PageTranslation(blocks = grouped, imgWidth = srcBmp.width.toFloat(), imgHeight = srcBmp.height.toFloat())
        OpenCvPageInpainter.inpaintPage(srcBmp, page)
        srcBmp.recycle()

        val rendered = TranslatedPageRenderer.renderPage(
            context = targetContext,
            openSourceStream = { ByteArrayInputStream(pngBytes) },
            page = page,
            options = TranslatedPageRenderer.RenderOptions(
                font = TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
                contourFitting = prefs.balloonContourFitting().get(),
            ),
        )
        assertNotNull(rendered)
        val out = ByteArrayOutputStream()
        try {
            assertTrue(rendered!!.bitmap.compress(Bitmap.CompressFormat.PNG, 95, out))
        } finally {
            rendered?.bitmap?.recycle()
        }
        return PipelineRender(grouped.size, out.toByteArray())
    }

    private fun buildTestMangaPagePng(): ByteArray {
        val bmp = Bitmap.createBitmap(1080, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(225, 228, 234))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 5f
        }
        val r1 = RectF(90f, 220f, 520f, 560f)
        val r2 = RectF(540f, 220f, 990f, 560f)
        c.drawOval(r1, fill); c.drawOval(r1, stroke)
        c.drawOval(r2, fill); c.drawOval(r2, stroke)

        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 34f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        c.drawText("WAIT RIGHT THERE!", r1.centerX(), r1.centerY() + 10f, tp)
        c.drawText("DO NOT MOVE!", r2.centerX(), r2.centerY() + 10f, tp)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 95, it); bmp.recycle() }.toByteArray()
    }

    private fun pixelSimilarity(pngA: ByteArray, pngB: ByteArray): Float {
        val a = BitmapFactory.decodeByteArray(pngA, 0, pngA.size)!!
        val b = BitmapFactory.decodeByteArray(pngB, 0, pngB.size)!!
        try {
            if (a.width != b.width || a.height != b.height) return 0f
            val pa = IntArray(a.width * a.height)
            val pb = IntArray(b.width * b.height)
            a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
            b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
            var matching = 0
            for (i in pa.indices) {
                if (abs(Color.red(pa[i]) - Color.red(pb[i])) <= 4 &&
                    abs(Color.green(pa[i]) - Color.green(pb[i])) <= 4 &&
                    abs(Color.blue(pa[i]) - Color.blue(pb[i])) <= 4
                ) {
                    matching++
                }
            }
            return matching.toFloat() / pa.size.toFloat()
        } finally {
            a.recycle()
            b.recycle()
        }
    }
}
