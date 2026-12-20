package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.TranslationManager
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
 * Rodada 05.5 real-page E2E harness covering Overgeared 353 (p.7 runes & p.8 portrait SFX),
 * Blue Lock 371.5 (dense B&W action, shadows, medium ovals, ellipses, double bubbles),
 * plus real-time per-page latency (cold vs warm) and offline batch timing.
 *
 * Outputs PNGs and sanitized JSON metrics to `/sdcard/Android/data/org.projectnox.nox.dev/files/rodada05_5_out/`
 * for direct main-agent visual inspection via `read_file`.
 */
@RunWith(AndroidJUnit4::class)
class Rodada055RealCasesAndSpeedAndroidTest {

    @Test
    fun renderRealCasesAndMeasureLatency(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val translationManager = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()
        val prevOcr = prefs.ocrEngine().get()
        val prevTrans = prefs.translationEngine().get()
        val prevFrom = prefs.translateFromLanguage().get()
        val prevTo = prefs.translateToLanguage().get()
        val prevOnline = prefs.onlineTranslationConsentGranted().get()
        val prevSfx = prefs.translateSoundEffects().get()
        val tag = InstrumentationRegistry.getArguments().getString("runTag") ?: "run"

        try {
            prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
            prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
            prefs.translateToLanguage().set("pt-BR")
            prefs.onlineTranslationConsentGranted().set(true)
            prefs.translateSoundEffects().set(true)

            val extDir = context.getExternalFilesDir(null)!!
            val corpusDir = File(extDir, "rodada05_5_corpus")
            val outDir = File(extDir, "rodada05_5_out_$tag").apply {
                deleteRecursively()
                mkdirs()
            }

            val cases = listOf(
                CaseSpec("og_p07_runes", "corpus_05_5_og_353_p07_runes.jpg", TextRecognizerLanguage.ENGLISH),
                CaseSpec("og_p08_glance", "corpus_05_5_og_353_p08_glance.jpg", TextRecognizerLanguage.KOREAN),
                CaseSpec("bl_371_5_03", "bluelock_371_5_03.jpg", TextRecognizerLanguage.ENGLISH),
                CaseSpec("bl_371_5_04", "bluelock_371_5_04.jpg", TextRecognizerLanguage.ENGLISH),
                CaseSpec("bl_371_5_05", "bluelock_371_5_05.jpg", TextRecognizerLanguage.ENGLISH),
                CaseSpec("bl_371_01", "bluelock_371_full_01.jpg", TextRecognizerLanguage.ENGLISH),
                CaseSpec("bl_371_03", "bluelock_371_full_03.jpg", TextRecognizerLanguage.ENGLISH),
            )

            val arr = JSONArray()
            var totalMsAll = 0L
            for ((idx, spec) in cases.withIndex()) {
                val srcFile = File(corpusDir, spec.fileName)
                assertTrue("Missing corpus file: ${srcFile.absolutePath}", srcFile.isFile)
                prefs.translateFromLanguage().set(spec.lang.code)

                val t0 = SystemClock.elapsedRealtime()
                val liveRes = translationManager.translateLivePage(
                    imageFile = srcFile,
                    fromLang = spec.lang,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    mangaTitle = "Rodada055_${spec.id}",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    ownTop = 0,
                    ownHeight = null,
                    previousLines = emptyList(),
                )
                val translateMs = SystemClock.elapsedRealtime() - t0
                val page = liveRes.page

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
                val pageTotalMs = translateMs + renderMs
                totalMsAll += pageTotalMs

                val outPng = File(outDir, "${spec.id}.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { out ->
                        rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    rendered.bitmap.recycle()
                } else {
                    val bmp = BitmapFactory.decodeFile(srcFile.absolutePath)
                    if (bmp != null) {
                        FileOutputStream(outPng).use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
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
                            put("x", b.x)
                            put("y", b.y)
                            put("w", b.width)
                            put("h", b.height)
                            put("hasAot", !b.aotPatchBase64.isNullOrBlank())
                            put("hasCleanup", b.cleanupRegion != null)
                            put("fg", b.foregroundColor ?: JSONObject.NULL)
                            put("bg", b.backgroundColor ?: JSONObject.NULL)
                        },
                    )
                }

                val obj = JSONObject().apply {
                    put("id", spec.id)
                    put("order", idx)
                    put("lang", spec.lang.code)
                    put("translateMs", translateMs)
                    put("renderMs", renderMs)
                    put("totalMs", pageTotalMs)
                    put("blocksCount", page?.blocks?.size ?: 0)
                    put("blocks", blocksJson)
                }
                arr.put(obj)
                Log.i(
                    TAG,
                    "tag=$tag id=${spec.id} translateMs=$translateMs renderMs=$renderMs totalMs=$pageTotalMs blocks=${page?.blocks?.size ?: 0}",
                )
            }

            val summary = JSONObject().apply {
                put("tag", tag)
                put("totalPages", cases.size)
                put("batchTotalMs", totalMsAll)
                put("avgPageMs", if (cases.isNotEmpty()) totalMsAll / cases.size else 0L)
                put("coldPage0Ms", arr.optJSONObject(0)?.optLong("totalMs") ?: 0L)
                put("warmAvgMs", if (cases.size > 1) {
                    (1 until cases.size).sumOf { arr.optJSONObject(it)?.optLong("totalMs") ?: 0L } / (cases.size - 1)
                } else 0L)
                put("pages", arr)
            }
            val jsonFile = File(outDir, "metrics.json")
            jsonFile.writeText(summary.toString(2))
            Log.i(TAG, "Saved $tag report to ${jsonFile.absolutePath}")
        } finally {
            prefs.ocrEngine().set(prevOcr)
            prefs.translationEngine().set(prevTrans)
            prefs.translateFromLanguage().set(prevFrom)
            prefs.translateToLanguage().set(prevTo)
            prefs.onlineTranslationConsentGranted().set(prevOnline)
            prefs.translateSoundEffects().set(prevSfx)
        }
    }

    private data class CaseSpec(
        val id: String,
        val fileName: String,
        val lang: TextRecognizerLanguage,
    )

    companion object {
        private const val TAG = "Rodada055Audit"
    }
}
