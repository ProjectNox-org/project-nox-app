package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.nl.translate.TranslateLanguage
import eu.kanade.translation.ChapterTranslator
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.MLKitTranslator
import eu.kanade.translation.translator.MlKitOfflineModelDownloader
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

class Rodada058Phase12VerifyAndroidTest {

    @Test
    fun downloadAll10OnnxAnd11MlKitModelsSequentially(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelMgr = OcrModelManager.getInstance(context)
        val onnxIds = listOf(
            OcrModelManager.PACK_COMIC_TEXT_DETECTOR,
            OcrModelManager.PACK_BUBBLE_POP,
            OcrModelManager.PACK_YOLO_BUBBLE,
            OcrModelManager.PACK_PPOCR_EN_V5,
            OcrModelManager.PACK_PPOCR_LATIN_V5,
            OcrModelManager.PACK_PPOCR_CYRILLIC_V5,
            OcrModelManager.PACK_PPOCR_ARABIC_V5,
            OcrModelManager.PACK_PPOCR_KO_V5,
            OcrModelManager.PACK_MANGA_OCR_JP,
            OcrModelManager.PACK_PPOCR_MEDIUM_V6,
        )
        var onnxOk = 0
        for (id in onnxIds) {
            val infoBefore = modelMgr.packs.value.firstOrNull { it.id == id }
            if (infoBefore?.state?.name == "INSTALLED") {
                onnxOk++
                Log.i("Rodada058Models", "ONNX pack=$id ALREADY_INSTALLED bytes=${infoBefore.installedBytes}/${infoBefore.totalBytes}")
                continue
            }
            val t0 = System.currentTimeMillis()
            modelMgr.downloadPack(id)
            val deadline = t0 + 480_000L
            var state = modelMgr.packs.value.firstOrNull { it.id == id }
            while (System.currentTimeMillis() < deadline &&
                state?.state?.name !in setOf("INSTALLED", "ERROR")
            ) {
                kotlinx.coroutines.delay(500L)
                state = modelMgr.packs.value.firstOrNull { it.id == id }
            }
            val ok = state?.state?.name == "INSTALLED"
            if (ok) onnxOk++
            Log.i("Rodada058Models", "ONNX pack=$id ok=$ok state=${state?.state} bytes=${state?.installedBytes}/${state?.totalBytes} ms=${System.currentTimeMillis() - t0} err=${state?.errorMessage.orEmpty()}")
        }

        val coreMlKit = listOf(
            TranslateLanguage.ENGLISH,
            TranslateLanguage.PORTUGUESE,
            TranslateLanguage.JAPANESE,
            TranslateLanguage.KOREAN,
            TranslateLanguage.CHINESE,
            TranslateLanguage.SPANISH,
            TranslateLanguage.FRENCH,
            TranslateLanguage.GERMAN,
            TranslateLanguage.ITALIAN,
            TranslateLanguage.RUSSIAN,
            TranslateLanguage.ARABIC,
        )
        var mlOk = 0
        for (code in coreMlKit) {
            val t0 = System.currentTimeMillis()
            val ok = MlKitOfflineModelDownloader.downloadNow(
                code = code,
                attemptTimeoutMs = 480_000L,
                maxAttempts = 2,
                baseBackoffMs = 3_000L,
            )
            if (ok) mlOk++
            Log.i("Rodada058Models", "MLKIT lang=$code ok=$ok ms=${System.currentTimeMillis() - t0}")
        }
        Log.i("Rodada058Models", "MODELS_SUMMARY onnx=$onnxOk/10 mlkit=$mlOk/11")
        assertTrue("Expected 10/10 ONNX packs, got $onnxOk/10", onnxOk == 10)
        assertTrue("Expected 11/11 ML Kit offline models, got $mlOk/11", mlOk == 11)
    }

    @Test
    fun verifyStrictOffline11LanguagesAnd8CriticalPages(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Injekt.get<TranslationPreferences>()
        val translatorManager = Injekt.get<TranslationManager>()

        // Ensure Mega OCR + Mega Translator + online consent for the 8 critical visual checks
        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
        prefs.translationEngine().set(eu.kanade.translation.translator.TextTranslators.MEGA.ordinal)
        prefs.onlineTranslationConsentGranted().set(true)
        prefs.translationStrictOfflineMode().set(false)
        prefs.hybridInpainting().set(true)
        prefs.balloonContourFitting().set(true)

        val outDir = File(context.cacheDir, "rodada058_critical").apply {
            deleteRecursively()
            mkdirs()
        }
        val critDir = File("/sdcard/Download/nox_058_critical")
        val criticalSpecs = listOf(
            "268_overgeared_p8.png" to TextRecognizerLanguage.ENGLISH,
            "271_vagabond_p3.png" to TextRecognizerLanguage.ENGLISH,
            "272_vagabond_p4.png" to TextRecognizerLanguage.ENGLISH,
            "121_x_nd_ng.png" to TextRecognizerLanguage.ENGLISH,
            "260_berserk_p2.png" to TextRecognizerLanguage.ENGLISH,
            "069_mayuri_san.png" to TextRecognizerLanguage.ENGLISH,
            "112_the_lawyer.png" to TextRecognizerLanguage.ENGLISH,
            "267_overgeared_p7.png" to TextRecognizerLanguage.ENGLISH,
        )
        for ((name, lang) in criticalSpecs) {
            val f = File(critDir, name)
            if (!f.exists()) {
                Log.w("Rodada058Crit", "MISSING_CRITICAL=$name")
                continue
            }
            val t0 = System.currentTimeMillis()
            val res = translatorManager.translateLivePage(
                imageFile = f,
                fromLang = lang,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                mangaTitle = name.substringBeforeLast('.'),
                chapterName = "05.8",
                pcServerEngine = null,
                fastLive = false,
            )
            val page = res.page
            val bmp = decodeBounded(f, 12_000_000L)
            if (bmp != null && page != null) {
                try {
                    val sx = bmp.width / page.imgWidth.coerceAtLeast(1f)
                    val sy = bmp.height / page.imgHeight.coerceAtLeast(1f)
                    val rendered = TranslatedPageRenderer.renderOntoBitmap(context, bmp, page, sx, sy)
                    File(outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 92, it) }
                    val ctrZero = page.blocks.count { it.balloonDetected && it.contourLeftFractions.isEmpty() }
                    Log.i(
                        "Rodada058Crit",
                        "CRIT=$name ms=${System.currentTimeMillis() - t0} blocks=${page.blocks.size} rendered=${rendered.blocksRendered}/${rendered.blocksTotal} balloons=${page.blocks.count { it.balloonDetected }} ctrZero=$ctrZero",
                    )
                    page.blocks.forEachIndexed { idx, b ->
                        Log.i(
                            "Rodada058CritBlk",
                            "$name[$idx] type=${b.regionType} balloon=${b.balloonDetected} ctr=${b.contourLeftFractions.size} hasPatch=${!b.aotPatchBase64.isNullOrBlank()} fg=${b.foregroundColor} bg=${b.backgroundColor} src='${b.text.replace('\n', ' ').take(40)}' -> '${b.translation.replace('\n', ' ').take(45)}'",
                        )
                    }
                } finally {
                    bmp.recycle()
                }
            }
        }

        // Strict offline check across all 11 ML Kit languages
        val testTexts = mapOf(
            TextRecognizerLanguage.ENGLISH to "Hello, how are you today?",
            TextRecognizerLanguage.PORTUGUESE to "Olá, como você está hoje?",
            TextRecognizerLanguage.JAPANESE to "今日はいい天気ですね",
            TextRecognizerLanguage.KOREAN to "안녕하세요, 잘 지내세요?",
            TextRecognizerLanguage.CHINESE to "你好，今天天气真好",
            TextRecognizerLanguage.SPANISH to "Hola, ¿cómo estás hoy?",
            TextRecognizerLanguage.FRENCH to "Bonjour, comment allez-vous?",
            TextRecognizerLanguage.GERMAN to "Hallo, wie geht es dir?",
            TextRecognizerLanguage.ITALIAN to "Ciao, come stai oggi?",
            TextRecognizerLanguage.RUSSIAN to "Привет, как твои дела?",
            TextRecognizerLanguage.ARABIC to "مرحبا، كيف حالك اليوم؟",
        )
        var offOk = 0
        for ((fromLang, sampleText) in testTexts) {
            val target = if (fromLang == TextRecognizerLanguage.PORTUGUESE) {
                TextTranslatorLanguage.ENGLISH
            } else {
                TextTranslatorLanguage.PORTUGUESE
            }
            val ml = MLKitTranslator(fromLang, target, strictOffline = true, useCache = false)
            val blk = eu.kanade.translation.model.TranslationBlock(
                text = sampleText,
                width = 200f,
                height = 50f,
                symWidth = 12f,
                symHeight = 20f,
                angle = 0f,
                x = 10f,
                y = 10f,
            )
            val pages = mutableMapOf("p0" to eu.kanade.translation.model.PageTranslation(mutableListOf(blk), 400f, 400f))
            val res = runCatching { ml.translate(pages, eu.kanade.translation.translator.ComicTranslationContext.EMPTY) }
            ml.close()
            val ok = res.isSuccess && blk.translation.isNotBlank() && !blk.translation.equals(sampleText, ignoreCase = true)
            if (ok) offOk++
            Log.i("Rodada058Offline11", "${fromLang.code}->${target.code} ok=$ok out='${blk.translation}' err=${res.exceptionOrNull()?.message.orEmpty()}")
        }
        Log.i("Rodada058Offline11", "OFFLINE_11_SUMMARY=$offOk/11")
        assertTrue("Expected 11/11 strictOffline languages, got $offOk/11", offOk == 11)
    }

    private fun decodeBounded(file: File, maxPixels: Long): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
            (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > maxPixels &&
            bounds.outWidth / (sample * 2) >= 600
        ) {
            sample *= 2
        }
        return file.inputStream().use {
            BitmapFactory.decodeStream(
                it,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = true
                },
            )
        }
    }
}
