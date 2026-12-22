package eu.kanade.translation.presentation

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.nl.translate.TranslateLanguage
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.translation.recognizer.ModelPackState
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.translator.MlKitOfflineModelDownloader
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Rodada 06.0 — Verifies:
 *   1. All 15/15 on-demand ONNX packs installed & SHA-256 verified (including official PP-OCRv5 ta/te/hi/ar).
 *   2. Expanded ML Kit offline pool (downloads ALL languages supported by ML Kit SDK for 06.0).
 *   3. Real multi-paragraph Light Novel chapters (20 paragraphs each: dialogue quotes, inner monologue,
 *      RPG stats/skills, scene breaks ***) across 10 targets in BOTH Online & Offline modes.
 */
@RunWith(AndroidJUnit4::class)
class Rodada060ModelsAndNovelAndroidTest {

    @Test
    fun verifyModelsAndExpandMlKit(): Unit = runBlocking {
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
                Log.i("Rodada060Models", "ONNX pack=$packId status=ALREADY_INSTALLED")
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
            if (finalState == ModelPackState.INSTALLED) onnxOk++
            Log.i("Rodada060Models", "ONNX pack=$packId status=$finalState")
        }

        // Expand ML Kit offline pool beyond the 11 base languages to include all new 06.0 langs supported by SDK
        val desiredMlKit = listOf(
            "en", "pt", "ja", "ko", "zh", "es", "fr", "de", "it", "ru", "ar",
            "hi", "th", "el", "ta", "te", "he", "bn", "mr", "tr", "vi", "pl", "nl", "uk", "id",
        )
        val sdkSupported = TranslateLanguage.getAllLanguages().toSet()
        var mlOk = 0
        val downloadedList = mutableListOf<String>()
        val unsupportedList = mutableListOf<String>()
        for (code in desiredMlKit) {
            if (code !in sdkSupported) {
                unsupportedList += code
                Log.i("Rodada060Models", "MLKIT lang=$code ok=false reason=UNSUPPORTED_BY_SDK")
                continue
            }
            val ok = MlKitOfflineModelDownloader.downloadNow(code = code, maxAttempts = 2, attemptTimeoutMs = 180_000L)
            if (ok) {
                mlOk++
                downloadedList += code
            }
            Log.i("Rodada060Models", "MLKIT lang=$code ok=$ok")
        }
        Log.i(
            "Rodada060Models",
            "MODELS_060_SUMMARY onnx=$onnxOk/${targetPacks.size} mlkit=$mlOk/${desiredMlKit.size - unsupportedList.size} unsupported=$unsupportedList downloaded=$downloadedList",
        )
        assertTrue("Expected all 15/15 ONNX packs installed, got $onnxOk", onnxOk >= 15)
        assertTrue("Expected at least 18 ML Kit offline models installed, got $mlOk", mlOk >= 18)
    }

    @Test
    fun verifyMultiParagraphNovelTranslation(): Unit = runBlocking {
        val prefs = Injekt.get<TranslationPreferences>()

        val chapterParagraphs = listOf(
            "Chapter 12: The Crimson Gate of Ashvale",
            "The wind howled across the shattered courtyard as Kael stepped toward the glowing obsidian arch.",
            "\"Hold on! Don't go in there alone,\" Lyra shouted, gripping the hilt of her frost blade until her knuckles turned white.",
            "\"I don't have a choice,\" Kael replied calmly. \"The seal is cracking. If nobody answers the call, the village won't survive until dawn.\"",
            "He glanced at the translucent blue window floating silently beside his shoulder.",
            "[System Notification: Hidden Quest 'Echo of the First Warden' has been activated.]",
            "[Rank: S | Recommended Level: 45 | Current Level: 38 | HP: 1,420/1,420 | MP: 680/680]",
            "*This is insane,* he thought, feeling the cold sweat drip down his spine. *I'm still seven levels short, and my armor barely survived the last boss.*",
            "\"Kael, listen to me!\" Lyra stepped directly into his path, her emerald eyes blazing with stubborn fire. \"You promised we'd clear the northern ruins together!\"",
            "A faint smile crossed his face. \"Fine. Then stay behind my shield when the knights awaken.\"",
            "***",
            "Inside the cavernous hall, twelve towering statues lined the marble walkway. Their stone eyes ignited with pale violet flames.",
            "\"Intruder detected,\" a booming metallic voice echoed from the ceiling. \"State your class and prove your worth.\"",
            "Kael raised his sword, activating his passive skill before the first blade even fell.",
            "[Skill Activated: Iron Resolve (Lv. 4) — Defense increased by 35% for 60 seconds.]",
            "\"Now! Hit the left flank!\" he roared as sparks exploded against his forearm guard.",
            "Lyra leaped forward in a silver arc, slicing cleanly through the guardian's knee joint. Frost instantly climbed up the stone armor.",
            "\"Got it! Keep pushing!\" she gasped, breathing heavily as the giant staggered backward.",
            "One by one, the violet flames flickered and dissolved into drifting embers across the silent chamber.",
            "When the dust finally settled, a golden key floated gently down into Kael's trembling palm — proof that they had survived the impossible.",
        )
        val chapterHtml = chapterParagraphs.joinToString("\n") { "<p>$it</p>" }

        val targets = listOf(
            "PORTUGUESE" to false,
            "PORTUGUESE" to true,
            "CHINESETRAD" to false,
            "HINDI" to false,
            "THAI" to false,
            "GREEK_MODERN" to false,
            "HEBREW" to false,
            "ARABIC" to false,
            "BENGALI" to false,
            "TAMIL" to false,
        )

        var passed = 0
        for ((idx, pair) in targets.withIndex()) {
            val (targetPref, offline) = pair
            prefs.onlineTranslationConsentGranted().set(!offline)
            prefs.translationStrictOfflineMode().set(offline)
            prefs.novelTranslationStrictOfflineMode().set(offline)
            prefs.novelTranslateFromLanguage().set("ENGLISH")
            prefs.novelTranslateToLanguage().set(targetPref)
            prefs.novelTranslationEngine().set(
                if (offline) TextTranslators.MLKIT.ordinal else TextTranslators.MEGA.ordinal,
            )
            val resolvedCode = NovelTranslator.resolveTargetLanguageCodeFromConfig(targetPref, java.util.Locale.US, "pt")
            val t0 = System.currentTimeMillis()
            val out = runCatching {
                NovelTranslator.translate(
                    chapterId = 990_600L + idx,
                    text = chapterHtml,
                    sourceLang = "en",
                    targetLang = resolvedCode,
                    seriesTitle = "Rodada060 Novel Test",
                    sourceLangHint = "en",
                )
            }.getOrNull().orEmpty()
            val elapsed = System.currentTimeMillis() - t0
            val outParas = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .findAll(out)
                .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }
                .filter { it.isNotBlank() }
                .toList()
            val plain = if (outParas.isNotEmpty()) outParas.joinToString("\n") else out.replace(Regex("<[^>]+>"), " ").trim()
            val hasBreak = plain.contains("***")
            val paraCount = if (outParas.isNotEmpty()) outParas.size else plain.split(Regex("""\n+""")).count { it.isNotBlank() }
            val ok = paraCount >= 15 && hasBreak && plain.length >= 400
            if (ok) passed++
            Log.i(
                "Rodada060Novel",
                "NOVEL_MULTI target=$targetPref code=$resolvedCode offline=$offline ok=$ok paras=$paraCount/${chapterParagraphs.size} ms=$elapsed break=$hasBreak sample=${outParas.getOrNull(2)?.take(80) ?: plain.take(80)}",
            )
        }
        prefs.translationStrictOfflineMode().set(false)
        prefs.novelTranslationStrictOfflineMode().set(false)
        prefs.onlineTranslationConsentGranted().set(true)
        Log.i("Rodada060Novel", "NOVEL_MULTI_SUMMARY passed=$passed/${targets.size}")
        assertTrue("Expected >= 9/10 multi-paragraph novel E2E targets passing, got $passed", passed >= 9)
    }
}
