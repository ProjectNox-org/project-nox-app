package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationCircuitBreaker
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.FileOutputStream

/**
 * Rodada 05.7 Phase 2.3: Massive Real 280-300 Single-Page Battery running in 5 resumable batches
 * (`-e batch 1..5`), with ALL downloaded x86_64 ONNX packs active, cleared TranslationCache,
 * full stage-by-stage timing, rendered PNGs, and EN->AR RTL (#59) verification on batch 5.
 */
@RunWith(AndroidJUnit4::class)
class Rodada057MassiveRealBatteryAndroidTest {

    @Test
    fun runRealBatteryBatch(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val batchNum = args.getString("batch")?.toIntOrNull()?.coerceIn(1, 5) ?: 1
        val totalBatches = 5

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tm = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()

        val extDir = context.getExternalFilesDir(null)!!
        val corpusDir = File(extDir, "rodada05_7_corpus")
        val outDir = File(extDir, "rodada05_7_battery_out").apply { mkdirs() }
        val imgDir = File(outDir, "batch_$batchNum").apply {
            deleteRecursively()
            mkdirs()
        }

        val allRaw = corpusDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected >= 200 raw pages in $corpusDir, found ${allRaw.size}", allRaw.size >= 200)

        val chunkSize = (allRaw.size + totalBatches - 1) / totalBatches
        val fromIdx = (batchNum - 1) * chunkSize
        val toIdx = minOf(allRaw.size, fromIdx + chunkSize)
        val batchFiles = if (fromIdx < allRaw.size) allRaw.subList(fromIdx, toIdx) else emptyList()

        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.onlineTranslationConsentGranted().set(true)
        prefs.translateSoundEffects().set(true)
        prefs.translationStrictOfflineMode().set(false)
        TranslationCircuitBreaker.resetAll()
        context.getSharedPreferences("translation_cache", android.content.Context.MODE_PRIVATE).edit().clear().commit()

        val opts = TranslatedPageRenderer.RenderOptions(
            font = TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
            fontPerBalloonType = prefs.fontPerBalloonType().get(),
            contourFitting = prefs.balloonContourFitting().get(),
            blendLettering = prefs.blendLetteringIntoArt().get(),
        )

        val pagesArr = JSONArray()
        val times = ArrayList<Long>(batchFiles.size + 2)
        var crashes = 0
        var zeroBlockPages = 0
        var totalBlocks = 0
        var totalTranslated = 0
        var totalRendered = 0
        var totalOverlaps = 0

        for ((offset, srcFile) in batchFiles.withIndex()) {
            val globalIdx = fromIdx + offset
            val n = srcFile.name.lowercase()
            val srcLang = when {
                n.startsWith("ml_ja_") -> TextRecognizerLanguage.JAPANESE
                n.startsWith("ml_ko_") -> TextRecognizerLanguage.KOREAN
                n.startsWith("ml_zh") -> TextRecognizerLanguage.CHINESE
                n.startsWith("ml_ru_") -> TextRecognizerLanguage.RUSSIAN
                n.startsWith("ml_ar_") -> TextRecognizerLanguage.ARABIC
                n.startsWith("ml_es_") -> TextRecognizerLanguage.SPANISH
                n.startsWith("ml_fr_") -> TextRecognizerLanguage.FRENCH
                n.startsWith("ml_de_") -> TextRecognizerLanguage.GERMAN
                n.startsWith("ml_it_") -> TextRecognizerLanguage.ITALIAN
                n.startsWith("ml_pt") -> TextRecognizerLanguage.PORTUGUESE
                else -> TextRecognizerLanguage.ENGLISH
            }
            val dstLang = if (srcLang == TextRecognizerLanguage.PORTUGUESE) {
                TextTranslatorLanguage.ENGLISH
            } else {
                TextTranslatorLanguage.PORTUGUESE
            }
            prefs.translateFromLanguage().set(srcLang.code)
            prefs.translateToLanguage().set(dstLang.code)

            val t0 = SystemClock.elapsedRealtime()
            val rec = JSONObject()
                .put("index", globalIdx)
                .put("batch", batchNum)
                .put("file", srcFile.name)
                .put("srcLang", srcLang.code)
                .put("dstLang", dstLang.code)

            try {
                val res = tm.translateLivePage(
                    imageFile = srcFile,
                    fromLang = srcLang,
                    toLang = dstLang,
                    mangaTitle = "Bat057_b${batchNum}_$globalIdx",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    fastLive = false,
                )
                val translateWallMs = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val r0 = SystemClock.elapsedRealtime()
                val rendered = if (page != null && page.blocks.isNotEmpty()) {
                    TranslatedPageRenderer.renderPage(context, { srcFile.inputStream() }, page, opts)
                } else null
                val renderMs = SystemClock.elapsedRealtime() - r0
                val totalMs = translateWallMs + renderMs
                times += totalMs

                var overlapCount = 0
                val rm = rendered?.blockMetrics?.filter { it.rendered }.orEmpty()
                for (i in 0 until rm.size) {
                    for (j in i + 1 until rm.size) {
                        val a = rm[i].textBounds
                        val b = rm[j].textBounds
                        val iw = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
                        val ih = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
                        val minA = minOf(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1f)
                        if ((iw * ih) / minA > 0.08f) overlapCount++
                    }
                }
                totalOverlaps += overlapCount

                val bCount = page?.blocks?.size ?: 0
                val trCount = page?.blocks?.count { it.translation.isNotBlank() } ?: 0
                val renCount = rendered?.blocksRendered ?: 0
                if (bCount == 0) zeroBlockPages++
                totalBlocks += bCount
                totalTranslated += trCount
                totalRendered += renCount

                val outPng = File(imgDir, "${globalIdx.toString().padStart(3, '0')}_${srcFile.nameWithoutExtension.take(36)}.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 85, it) }
                    rendered.bitmap.recycle()
                } else {
                    BitmapFactory.decodeFile(srcFile.absolutePath)?.let { bmp ->
                        FileOutputStream(outPng).use { bmp.compress(Bitmap.CompressFormat.PNG, 80, it) }
                        bmp.recycle()
                    }
                }

                val tb = res.timing
                rec.put("ok", true)
                    .put("outPng", outPng.name)
                    .put("totalMs", totalMs)
                    .put("modelInitMs", tb?.modelInitMs ?: 0L)
                    .put("detMs", tb?.detectMs ?: 0L)
                    .put("recMs", tb?.recognizeMs ?: 0L)
                    .put("analyzeMs", tb?.analyzeMs ?: 0L)
                    .put("translateMs", tb?.translateMs ?: 0L)
                    .put("inpaintMs", tb?.inpaintMs ?: 0L)
                    .put("renderMs", renderMs)
                    .put("ocrEngine", tb?.ocrEngineTag.orEmpty())
                    .put("blocks", bCount)
                    .put("translated", trCount)
                    .put("rendered", renCount)
                    .put("overlaps", overlapCount)
                    .put("heapMb", (Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)).toDouble())
            } catch (e: Throwable) {
                crashes++
                rec.put("ok", false).put("error", "${e::class.simpleName}: ${e.message}")
            }
            pagesArr.put(rec)
        }

        // Batch 5 also runs 2 EN->AR RTL (#59) verification renders on real EN pages
        if (batchNum == totalBatches) {
            val rtlSamples = allRaw.filter {
                it.name.contains("overgeared_c353_p8") || it.name.contains("blue_lock")
            }.take(2)
            for ((rIdx, srcFile) in rtlSamples.withIndex()) {
                prefs.translateFromLanguage().set(TextRecognizerLanguage.ENGLISH.code)
                prefs.translateToLanguage().set(TextTranslatorLanguage.ARABIC.code)
                val res = tm.translateLivePage(srcFile, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.ARABIC, "RTL59_$rIdx", "Ch1", null, fastLive = false)
                val rendered = res.page?.takeIf { it.blocks.isNotEmpty() }?.let {
                    TranslatedPageRenderer.renderPage(context, { srcFile.inputStream() }, it, opts)
                }
                if (rendered != null) {
                    val outPng = File(imgDir, "rtl59_${rIdx}_${srcFile.nameWithoutExtension.take(28)}.png")
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
                    val rtlBlocks = rendered.blockMetrics.count { it.isRtl && it.rendered }
                    rendered.bitmap.recycle()
                    pagesArr.put(
                        JSONObject()
                            .put("index", 900 + rIdx)
                            .put("file", srcFile.name)
                            .put("srcLang", "en")
                            .put("dstLang", "ar")
                            .put("outPng", outPng.name)
                            .put("rtlRendered", rtlBlocks)
                            .put("ok", true),
                    )
                }
            }
        }

        val sorted = times.sorted()
        fun pct(p: Int): Long = if (sorted.isEmpty()) 0L else sorted[((sorted.size - 1) * p) / 100]
        val batchReport = JSONObject()
            .put("batch", batchNum)
            .put("count", batchFiles.size)
            .put("crashes", crashes)
            .put("zeroBlockPages", zeroBlockPages)
            .put("totalBlocks", totalBlocks)
            .put("totalTranslated", totalTranslated)
            .put("totalRendered", totalRendered)
            .put("totalOverlaps", totalOverlaps)
            .put("p50Ms", pct(50))
            .put("p90Ms", pct(90))
            .put("p95Ms", pct(95))
            .put("maxMs", sorted.lastOrNull() ?: 0L)
            .put("avgMs", if (times.isEmpty()) 0.0 else times.average())
            .put("pages", pagesArr)
        File(outDir, "batch_${batchNum}_metrics.json").writeText(batchReport.toString(2))
    }
}
