package eu.kanade.translation.presentation

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.ModelPackState
import eu.kanade.translation.translator.MlKitOfflineModelDownloader
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.googleTranslateCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Rodada 05.9: Verifies all 15/15 verified on-demand ONNX packs (including the 5 new PP-OCRv5
 * Hindi/Thai/Greek/Tamil/Telugu packs), 11/11 ML Kit offline models, zh-TW resolution, and
 * Novel multi-language translation across newly added target scripts.
 */
class Rodada059ModelsAndNovelAndroidTest {

    @Test
    fun verify15OnnxAnd11MlKitAndNovelMultiLang(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = OcrModelManager.getInstance(ctx)
        manager.refreshStatus()

        val targetPacks = listOf(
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
            OcrModelManager.PACK_PPOCR_HINDI_V5,
            OcrModelManager.PACK_PPOCR_THAI_V5,
            OcrModelManager.PACK_PPOCR_GREEK_V5,
            OcrModelManager.PACK_PPOCR_TAMIL_V5,
            OcrModelManager.PACK_PPOCR_TELUGU_V5,
        )
        var onnxOk = 0
        for (packId in targetPacks) {
            val infoBefore = manager.packs.value.firstOrNull { it.id == packId }
            if (infoBefore?.state == ModelPackState.INSTALLED) {
                onnxOk++
                Log.i("Rodada059Models", "ONNX pack=$packId status=ALREADY_INSTALLED")
                continue
            }
            manager.downloadPack(packId)
            val finalState = withTimeoutOrNull(300_000L) {
                while (true) {
                    val cur = manager.packs.value.firstOrNull { it.id == packId }
                    if (cur != null && (cur.state == ModelPackState.INSTALLED || cur.state == ModelPackState.ERROR)) {
                        return@withTimeoutOrNull cur.state
                    }
                    delay(1000L)
                }
                ModelPackState.ERROR
            } ?: ModelPackState.ERROR
            if (finalState == ModelPackState.INSTALLED) {
                onnxOk++
            }
            Log.i("Rodada059Models", "ONNX pack=$packId status=$finalState")
        }

        val mlKitLangs = listOf("en", "pt", "ja", "ko", "zh", "es", "fr", "de", "it", "ru", "ar")
        var mlOk = 0
        for (lg in mlKitLangs) {
            val ok = MlKitOfflineModelDownloader.downloadNow(
                code = lg,
                maxAttempts = 2,
                attemptTimeoutMs = 480_000L,
            )
            if (ok) mlOk++
            Log.i("Rodada059Models", "MLKIT lang=$lg ok=$ok")
        }
        Log.i("Rodada059Models", "MODELS_059_SUMMARY onnx=$onnxOk/${targetPacks.size} mlkit=$mlOk/${mlKitLangs.size}")
        assertEquals("Expected all 15/15 ONNX packs installed", targetPacks.size, onnxOk)
        assertEquals("Expected all 11/11 ML Kit models installed", mlKitLangs.size, mlOk)

        // Verify zh-TW casing fix end-to-end
        val zhTw = TextTranslatorLanguage.fromCode("zh-tw")
        assertEquals(TextTranslatorLanguage.CHINESETRAD, zhTw)
        assertEquals("zh-TW", zhTw!!.googleTranslateCode())

        // Verify real end-to-end NovelTranslator multi-language translation (Online Ultra cascade + Offline ML Kit)
        val prefs = Injekt.get<TranslationPreferences>()
        val sampleHtml = "<p>The hunter stepped into the dungeon gate. \"Don't move!\" he shouted.</p>"
        val novelPairs = listOf(
            "PORTUGUESE" to false,
            "CHINESETRAD" to false,
            "HINDI" to false,
            "THAI" to false,
            "GREEK_MODERN" to false,
            "HEBREW" to false,
            "ARABIC" to false,
            "PORTUGUESE" to true,
        )
        var novelPass = 0
        for ((idx, pair) in novelPairs.withIndex()) {
            val (targetPref, offline) = pair
            prefs.onlineTranslationConsentGranted().set(!offline)
            prefs.translationStrictOfflineMode().set(offline)
            prefs.novelTranslationStrictOfflineMode().set(offline)
            prefs.novelTranslateFromLanguage().set("ENGLISH")
            prefs.novelTranslateToLanguage().set(targetPref)
            prefs.novelTranslationEngine().set(
                if (offline) eu.kanade.translation.translator.TextTranslators.MLKIT.ordinal
                else eu.kanade.translation.translator.TextTranslators.MEGA.ordinal,
            )
            val resolvedCode = NovelTranslator.resolveTargetLanguageCodeFromConfig(targetPref, java.util.Locale.US, "pt")
            if (targetPref == "CHINESETRAD") assertEquals("zh-TW", resolvedCode)
            val translated = runCatching {
                NovelTranslator.translate(
                    chapterId = 990_590L + idx,
                    text = sampleHtml,
                    sourceLang = "en",
                    targetLang = resolvedCode,
                    seriesTitle = "Rodada059 Novel Test",
                    sourceLangHint = "en",
                )
            }.getOrNull().orEmpty()
            val plain = translated.replace(Regex("<[^>]+>"), " ").trim()
            val ok = plain.isNotBlank() && !plain.equals("The hunter stepped into the dungeon gate. \"Don't move!\" he shouted.", ignoreCase = true)
            if (ok) novelPass++
            Log.i("Rodada059Models", "NOVEL_E2E target=$targetPref code=$resolvedCode offline=$offline ok=$ok sample=${plain.take(60)}")
        }
        prefs.translationStrictOfflineMode().set(false)
        prefs.novelTranslationStrictOfflineMode().set(false)
        prefs.onlineTranslationConsentGranted().set(true)
        assertTrue("Expected >= 6/${novelPairs.size} Novel E2E pairs translated (got $novelPass)", novelPass >= 6)
    }
}
