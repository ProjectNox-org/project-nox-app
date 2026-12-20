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
 * Rodada 05.6 heavy real-page OCR quality & speed battery (35 real pages across 25+ works),
 * running with cleared disk cache (RECORD_VERSION=r56_v1) and outputting every rendered PNG +
 * metrics JSON for direct main-agent inspection via `read_file` (zero delegation).
 */
@RunWith(AndroidJUnit4::class)
class Rodada056HeavyOcrBatteryAndroidTest {

    data class PageSpec(val id: String, val fileName: String, val lang: TextRecognizerLanguage, val isCore7: Boolean = false)

    @Test
    fun runHeavyBattery35RealPages(): Unit = runBlocking {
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
        val corpusDir = File(extDir, "rodada05_6_corpus")
        val outDir = File(extDir, "rodada05_6_out").apply {
            deleteRecursively()
            mkdirs()
        }

        val corePages = listOf(
            // Core 7 (direct apples-to-apples vs 05.4 & 05.5 + EN GLANCE composite on real Overgeared p.8 portrait)
            PageSpec("01_og_p07_runes", "zz_og_353_p07_runes_exact.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("02_og_p08_en_glance", "zz_og_353_p08_en_glance_face.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("03_bl_371_5_03", "zz_bl_371_5_03.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("04_bl_371_5_04", "zz_bl_371_5_04.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("05_bl_371_5_05", "zz_bl_371_5_05.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("06_bl_371_01", "zz_bl_371_01.jpg", TextRecognizerLanguage.ENGLISH, true),
            PageSpec("07_bl_371_03", "zz_bl_371_03.jpg", TextRecognizerLanguage.ENGLISH, true),
        )
        // Dynamically load all genuinely raw MangaDex pages staged under rodada05_6_corpus/raw_*
        val rawDiscovered = corpusDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("raw_") }
            ?.sortedBy { it.name }
            ?.mapIndexed { idx, f ->
                val srcLang = when {
                    f.name.startsWith("raw_md_ptbr_") -> TextRecognizerLanguage.PORTUGUESE
                    f.name.startsWith("raw_md_es_") -> TextRecognizerLanguage.SPANISH
                    else -> TextRecognizerLanguage.ENGLISH
                }
                val num = (idx + 8).toString().padStart(2, '0')
                val shortId = f.nameWithoutExtension.removePrefix("raw_md_").take(26)
                PageSpec("${num}_$shortId", f.name, srcLang, false)
            }
            .orEmpty()
        val pages = corePages + rawDiscovered

        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.translateToLanguage().set("pt-BR")
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateSoundEffects().set(true)
            actualClearTranslationPrefs(context)

            val arr = JSONArray()
            val allMs = mutableListOf<Long>()
            val core7Ms = mutableListOf<Long>()

            val actualPages = pages.filter { File(corpusDir, it.fileName).isFile }
            assertTrue("Expected >= 25 real corpus files, found ${actualPages.size}", actualPages.size >= 25)

            for (spec in actualPages) {
                val srcFile = File(corpusDir, spec.fileName)
                val targetLang = if (spec.lang == TextRecognizerLanguage.PORTUGUESE) {
                    TextTranslatorLanguage.ENGLISH
                } else {
                    TextTranslatorLanguage.PORTUGUESE
                }
                prefs.translateFromLanguage().set(spec.lang.code)
                prefs.translateToLanguage().set(targetLang.code)

                val t0 = SystemClock.elapsedRealtime()
                val res = tm.translateLivePage(
                    imageFile = srcFile,
                    fromLang = spec.lang,
                    toLang = targetLang,
                    mangaTitle = "Rodada056_${spec.id}",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    ownTop = 0,
                    ownHeight = null,
                    previousLines = emptyList(),
                )
                val translateMs = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val opts = TranslatedPageRenderer.RenderOptions(
                    font = eu.kanade.translation.data.TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
                    fontPerBalloonType = prefs.fontPerBalloonType().get(),
                    contourFitting = prefs.balloonContourFitting().get(),
                    blendLettering = prefs.blendLetteringIntoArt().get(),
                )
                val r0 = SystemClock.elapsedRealtime()
                val rendered = if (page != null) {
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
                allMs += totalMs
                if (spec.isCore7) core7Ms += totalMs

                val outPng = File(outDir, "${spec.id}.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { out ->
                        rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                    }
                    rendered.bitmap.recycle()
                } else {
                    val bmp = BitmapFactory.decodeFile(srcFile.absolutePath)
                    if (bmp != null) {
                        FileOutputStream(outPng).use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
                        }
                        bmp.recycle()
                    }
                }

                val blocksJson = JSONArray()
                page?.blocks?.forEach { b ->
                    blocksJson.put(
                        JSONObject().apply {
                            put("text", b.text)
                            put("translation", b.translation)
                            put("balloonDetected", b.balloonDetected)
                            put("regionType", b.regionType)
                            put("hasAot", !b.aotPatchBase64.isNullOrBlank())
                        },
                    )
                }
                arr.put(
                    JSONObject().apply {
                        put("id", spec.id)
                        put("file", spec.fileName)
                        put("core7", spec.isCore7)
                        put("translateMs", translateMs)
                        put("renderMs", renderMs)
                        put("totalMs", totalMs)
                        put("blocksCount", page?.blocks?.size ?: 0)
                        put("translatedCount", page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                        put("blocks", blocksJson)
                    },
                )
            }

            val sortedAll = allMs.sorted()
            val p90All = sortedAll[(sortedAll.size * 90 / 100).coerceAtMost(sortedAll.lastIndex)]
            val core7Warm = if (core7Ms.size > 1) core7Ms.drop(1).average().toLong() else 0L
            val summary = JSONObject().apply {
                put("totalPages", actualPages.size)
                put("allBatchTotalMs", allMs.sum())
                put("allAvgMs", allMs.average().toLong())
                put("allP90Ms", p90All)
                put("core7TotalMs", core7Ms.sum())
                put("core7ColdPage0Ms", core7Ms.firstOrNull() ?: 0L)
                put("core7WarmAvgMs", core7Warm)
                put("pages", arr)
            }
            File(outDir, "metrics.json").writeText(summary.toString(2))
        } finally {
            prefs.ocrEngine().set(prevOcr)
            prefs.translationEngine().set(prevTrans)
            prefs.translateFromLanguage().set(prevFrom)
            prefs.translateToLanguage().set(prevTo)
            prefs.onlineTranslationConsentGranted().set(prevOnline)
            prefs.translateSoundEffects().set(prevSfx)
        }
    }

    @Test
    fun testMultiLanguagePairsOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Injekt.get<TranslationPreferences>()
        val tm = Injekt.get<TranslationManager>()
        val outDir = File(context.getExternalFilesDir(null), "rodada05_6_multilang").apply {
            deleteRecursively()
            mkdirs()
        }

        val prevOcr = prefs.ocrEngine().get()
        val prevTrans = prefs.translationEngine().get()
        val prevFrom = prefs.translateFromLanguage().get()
        val prevTo = prefs.translateToLanguage().get()
        val prevOnline = prefs.onlineTranslationConsentGranted().get()

        data class PairSpec(
            val id: String,
            val sampleText: String,
            val from: TextRecognizerLanguage,
            val to: TextTranslatorLanguage,
        )

        val pairs = listOf(
            PairSpec("ES_PT", "¡No te rindas ahora! ¡Todavía podemos ganar esta batalla!", TextRecognizerLanguage.SPANISH, TextTranslatorLanguage.PORTUGUESE),
            PairSpec("PT_EN", "Eu não vou deixar você fugir desta vez!", TextRecognizerLanguage.PORTUGUESE, TextTranslatorLanguage.ENGLISH),
            PairSpec("FR_PT", "C'est impossible ! Comment as-tu survécu à cette attaque ?", TextRecognizerLanguage.FRENCH, TextTranslatorLanguage.PORTUGUESE),
            PairSpec("DE_PT", "Wir müssen sofort die Stadt verlassen, bevor es dunkel wird!", TextRecognizerLanguage.GERMAN, TextTranslatorLanguage.PORTUGUESE),
            PairSpec("IT_PT", "Non preoccuparti, ci penso io a proteggere tutti.", TextRecognizerLanguage.ITALIAN, TextTranslatorLanguage.PORTUGUESE),
            PairSpec("EN_PT", "What are you waiting for? Move out right now!", TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE),
        )

        val results = JSONArray()
        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.onlineTranslationConsentGranted().set(true)
            actualClearTranslationPrefs(context)

            for (pair in pairs) {
                // Render a crisp white speech-balloon card with the source sentence so full OCR + translation runs on-device.
                val bmp = android.graphics.Bitmap.createBitmap(720, 320, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                canvas.drawColor(android.graphics.Color.WHITE)
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.BLACK
                    textSize = 36f
                    textAlign = android.graphics.Paint.Align.CENTER
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                val words = pair.sampleText.split(" ")
                val mid = (words.size + 1) / 2
                canvas.drawText(words.take(mid).joinToString(" "), 360f, 140f, paint)
                if (mid < words.size) {
                    canvas.drawText(words.drop(mid).joinToString(" "), 360f, 195f, paint)
                }
                val imgFile = File(outDir, "multilang_src_${pair.id}.png")
                imgFile.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()

                prefs.translateFromLanguage().set(pair.from.code)
                prefs.translateToLanguage().set(pair.to.code)
                val t0 = SystemClock.elapsedRealtime()
                val res = tm.translateLivePage(
                    imageFile = imgFile,
                    fromLang = pair.from,
                    toLang = pair.to,
                    mangaTitle = "MultiLang_${pair.id}",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    ownTop = 0,
                    ownHeight = null,
                    previousLines = emptyList(),
                )
                val elapsed = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val combinedOrig = page?.blocks?.joinToString(" ") { it.text }.orEmpty()
                val combinedTrans = page?.blocks?.joinToString(" ") { it.translation }.orEmpty()
                results.put(
                    JSONObject().apply {
                        put("pair", pair.id)
                        put("from", pair.from.code)
                        put("to", pair.to.code)
                        put("elapsedMs", elapsed)
                        put("blocks", page?.blocks?.size ?: 0)
                        put("ocrText", combinedOrig)
                        put("translatedText", combinedTrans)
                    },
                )
                assertTrue("MultiLang ${pair.id} detected 0 blocks", (page?.blocks?.size ?: 0) > 0)
                assertTrue("MultiLang ${pair.id} produced blank translation (ocr=$combinedOrig)", combinedTrans.isNotBlank())
                assertTrue(
                    "MultiLang ${pair.id} did not change text: $combinedTrans",
                    !combinedTrans.equals(combinedOrig, ignoreCase = true),
                )
            }
            File(outDir, "multilang_metrics.json").writeText(results.toString(2))
        } finally {
            prefs.ocrEngine().set(prevOcr)
            prefs.translationEngine().set(prevTrans)
            prefs.translateFromLanguage().set(prevFrom)
            prefs.translateToLanguage().set(prevTo)
            prefs.onlineTranslationConsentGranted().set(prevOnline)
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
}
