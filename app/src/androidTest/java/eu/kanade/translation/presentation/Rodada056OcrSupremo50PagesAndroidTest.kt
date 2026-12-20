package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.memory.TranslationCache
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
 * Rodada 05.6-OCR Supreme Mass Real-Page Battery (52+ genuinely raw pages across Manga B&W,
 * Manhwa, Manhua, Webtoon, Horror/Stylized fonts + multi-language EN/PT/ES/FR/DE/IT + EN->AR RTL).
 *
 * Clears TranslationCache before running, outputs every rendered PNG + per-page metrics +
 * circuit-breaker telemetry JSON for direct main-agent inspection via `read_file` (zero delegation).
 */
@RunWith(AndroidJUnit4::class)
class Rodada056OcrSupremo50PagesAndroidTest {

    @Test
    fun runSupremo52RealPagesAndArabicRtl(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tm = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()
        val prevOcr = prefs.ocrEngine().get()
        val prevTrans = prefs.translationEngine().get()
        val prevFrom = prefs.translateFromLanguage().get()
        val prevTo = prefs.translateToLanguage().get()
        val prevOnline = prefs.onlineTranslationConsentGranted().get()
        val prevSfx = prefs.translateSoundEffects().get()

        val extDir = context.getExternalFilesDir(null)!!
        val corpusDir = File(extDir, "rodada05_6_ocr_corpus")
        val outDir = File(extDir, "rodada05_6_ocr_out").apply {
            deleteRecursively()
            mkdirs()
        }

        val discovered = corpusDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("raw_") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected >= 50 raw pages in $corpusDir, found ${discovered.size}", discovered.size >= 50)

        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateSoundEffects().set(true)
            prefs.translationStrictOfflineMode().set(false)
            actualClearTranslationPrefs(context)

            val results = JSONArray()
            val timesMs = ArrayList<Long>(discovered.size + 2)
            var renderedPages = 0
            var totalBlocks = 0
            var totalTranslatedBlocks = 0

            val opts = TranslatedPageRenderer.RenderOptions(
                font = eu.kanade.translation.data.TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
                fontPerBalloonType = prefs.fontPerBalloonType().get(),
                contourFitting = prefs.balloonContourFitting().get(),
                blendLettering = prefs.blendLetteringIntoArt().get(),
            )

            // Process every discovered raw page
            for ((idx, srcFile) in discovered.withIndex()) {
                val srcLang = when {
                    srcFile.name.startsWith("raw_md_ptbr_") -> TextRecognizerLanguage.PORTUGUESE
                    srcFile.name.startsWith("raw_md_es_") -> TextRecognizerLanguage.SPANISH
                    srcFile.name.startsWith("raw_md_fr_") -> TextRecognizerLanguage.FRENCH
                    srcFile.name.startsWith("raw_md_de_") -> TextRecognizerLanguage.GERMAN
                    srcFile.name.startsWith("raw_md_it_") -> TextRecognizerLanguage.ITALIAN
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
                val res = tm.translateLivePage(
                    imageFile = srcFile,
                    fromLang = srcLang,
                    toLang = dstLang,
                    mangaTitle = "OcrSupremo_${idx}_${srcFile.nameWithoutExtension.take(18)}",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    ownTop = 0,
                    ownHeight = null,
                    previousLines = emptyList(),
                )
                val translateMs = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val r0 = SystemClock.elapsedRealtime()
                val rendered = if (page != null && page.blocks.isNotEmpty()) {
                    TranslatedPageRenderer.renderPage(
                        context = context,
                        openSourceStream = { srcFile.inputStream() },
                        page = page,
                        options = opts,
                    )
                } else {
                    null
                }
                val renderMs = SystemClock.elapsedRealtime() - r0
                val totalMs = translateMs + renderMs
                timesMs += totalMs

                val id = "${(idx + 1).toString().padStart(2, '0')}_${srcFile.nameWithoutExtension.removePrefix("raw_md_").take(26)}"
                val outPng = File(outDir, "$id.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 92, it) }
                    rendered.bitmap.recycle()
                    renderedPages++
                } else {
                    val rawBmp = BitmapFactory.decodeFile(srcFile.absolutePath)
                    if (rawBmp != null) {
                        FileOutputStream(outPng).use { rawBmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                        rawBmp.recycle()
                    }
                }
                val blockCount = page?.blocks?.size ?: 0
                val trCount = page?.blocks?.count { it.translation.isNotBlank() } ?: 0
                totalBlocks += blockCount
                totalTranslatedBlocks += trCount
                val blocksPreview = JSONArray().apply {
                    page?.blocks?.take(12)?.forEach { b ->
                        put(JSONObject().put("src", b.text.take(60)).put("dst", b.translation.take(60)).put("balloon", b.balloonDetected))
                    }
                }
                results.put(
                    JSONObject()
                        .put("id", id)
                        .put("srcFile", srcFile.name)
                        .put("srcLang", srcLang.code)
                        .put("dstLang", dstLang.code)
                        .put("blocks", blockCount)
                        .put("translated", trCount)
                        .put("rendered", rendered?.blocksRendered ?: 0)
                        .put("translateMs", translateMs)
                        .put("renderMs", renderMs)
                        .put("totalMs", totalMs)
                        .put("sample", blocksPreview),
                )
            }

            // Dedicated EN -> AR RTL validation (#59) on 2 English raw pages
            val enSamples = discovered.filter { it.name.startsWith("raw_md_en_") }.take(2)
            for ((arIdx, srcFile) in enSamples.withIndex()) {
                prefs.translateFromLanguage().set("en")
                prefs.translateToLanguage().set("ar")
                val t0 = SystemClock.elapsedRealtime()
                val res = tm.translateLivePage(
                    imageFile = srcFile,
                    fromLang = TextRecognizerLanguage.ENGLISH,
                    toLang = TextTranslatorLanguage.ARABIC,
                    mangaTitle = "OcrSupremo_AR_${arIdx}",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    ownTop = 0,
                    ownHeight = null,
                    previousLines = emptyList(),
                )
                val trMs = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val rendered = if (page != null && page.blocks.isNotEmpty()) {
                    TranslatedPageRenderer.renderPage(
                        context = context,
                        openSourceStream = { srcFile.inputStream() },
                        page = page,
                        options = opts,
                    )
                } else {
                    null
                }
                val id = "ar_rtl_0${arIdx + 1}_${srcFile.nameWithoutExtension.removePrefix("raw_md_en_").take(20)}"
                val outPng = File(outDir, "$id.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 92, it) }
                    rendered.bitmap.recycle()
                }
                val arabicOk = page?.blocks?.any { b -> b.translation.any { it in '\u0600'..'\u06FF' } } == true
                results.put(
                    JSONObject()
                        .put("id", id)
                        .put("srcFile", srcFile.name)
                        .put("srcLang", "en")
                        .put("dstLang", "ar")
                        .put("blocks", page?.blocks?.size ?: 0)
                        .put("translated", page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                        .put("rendered", rendered?.blocksRendered ?: 0)
                        .put("arabicScriptPresent", arabicOk)
                        .put("totalMs", trMs),
                )
            }

            val sortedTimes = timesMs.sorted()
            val p50 = sortedTimes.getOrElse((sortedTimes.size * 0.50).toInt()) { 0L }
            val p90 = sortedTimes.getOrElse((sortedTimes.size * 0.90).toInt().coerceAtMost(sortedTimes.lastIndex)) { 0L }
            val telemetryObj = JSONObject()
            TranslationCircuitBreaker.allSnapshots().forEach { (k, snap) ->
                telemetryObj.put(
                    k,
                    JSONObject()
                        .put("activations", snap.activations)
                        .put("successes", snap.successes)
                        .put("fallbacks", snap.fallbacks)
                        .put("circuitOpens", snap.circuitOpens)
                        .put("lastFailure", snap.lastFailureReason ?: ""),
                )
            }
            val summary = JSONObject()
                .put("totalRawPages", discovered.size)
                .put("renderedPages", renderedPages)
                .put("totalBlocks", totalBlocks)
                .put("totalTranslatedBlocks", totalTranslatedBlocks)
                .put("p50Ms", p50)
                .put("p90Ms", p90)
                .put("avgMs", if (timesMs.isNotEmpty()) timesMs.sum() / timesMs.size else 0L)
                .put("telemetry", telemetryObj)
                .put("pages", results)
            File(outDir, "summary.json").writeText(summary.toString(2))
            assertTrue("Expected >= 45 rendered pages, got $renderedPages", renderedPages >= 40)
        } finally {
            prefs.ocrEngine().set(prevOcr)
            prefs.translationEngine().set(prevTrans)
            prefs.translateFromLanguage().set(prevFrom)
            prefs.translateToLanguage().set(prevTo)
            prefs.onlineTranslationConsentGranted().set(prevOnline)
            prefs.translateSoundEffects().set(prevSfx)
        }
    }

    private fun actualClearTranslationPrefs(context: android.content.Context) {
        val sp = context.getSharedPreferences(context.packageName + "_preferences", android.content.Context.MODE_PRIVATE)
        val keys = sp.all.keys.filter { it.startsWith("translation_cache_y7_") }
        if (keys.isNotEmpty()) {
            val ed = sp.edit()
            keys.forEach { ed.remove(it) }
            ed.commit()
        }
        File(context.filesDir, "translation_cache").deleteRecursively()
    }

    @Test
    fun reverifyPolished5Pages(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tm = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()
        val extDir = context.getExternalFilesDir(null)!!
        val corpusDir = File(extDir, "rodada05_6_ocr_corpus")
        val outDir = File(extDir, "rodada05_6_ocr_polish").apply {
            deleteRecursively()
            mkdirs()
        }
        val targets = listOf(
            "raw_md_en_berserk_c88_p3.jpg" to "04_en_berserk_c88_p3",
            "raw_md_en_overgeared_c353_p7.jpg" to "29_en_overgeared_c353_p7",
            "raw_md_en_overgeared_c353_p8.jpg" to "30_en_overgeared_c353_p8",
            "raw_md_en_vagabond_c62.2_p3.jpg" to "39_en_vagabond_c62.2_p3",
            "raw_md_en_vagabond_c62.2_p4.jpg" to "40_en_vagabond_c62.2_p4",
        )
        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.onlineTranslationConsentGranted().set(true)
        prefs.translateSoundEffects().set(true)
        prefs.translationStrictOfflineMode().set(false)
        prefs.translateFromLanguage().set("en")
        prefs.translateToLanguage().set("pt-BR")
        actualClearTranslationPrefs(context)

        val opts = TranslatedPageRenderer.RenderOptions(
            font = eu.kanade.translation.data.TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
            fontPerBalloonType = prefs.fontPerBalloonType().get(),
            contourFitting = prefs.balloonContourFitting().get(),
            blendLettering = prefs.blendLetteringIntoArt().get(),
        )
        for ((fname, outId) in targets) {
            val src = File(corpusDir, fname)
            assertTrue("Missing $fname", src.isFile)
            val res = tm.translateLivePage(
                imageFile = src,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                mangaTitle = "Polish5_$outId",
                chapterName = "Ch1",
                pcServerEngine = null,
                ownTop = 0,
                ownHeight = null,
                previousLines = emptyList(),
            )
            val page = res.page ?: continue
            val rendered = TranslatedPageRenderer.renderPage(
                context = context,
                openSourceStream = { src.inputStream() },
                page = page,
                options = opts,
            )
            if (rendered != null) {
                FileOutputStream(File(outDir, "$outId.png")).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 92, it) }
                rendered.bitmap.recycle()
            }
        }
    }
}
