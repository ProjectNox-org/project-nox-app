package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.model.resolveCleanup
import eu.kanade.translation.recognizer.ModelPackState
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationCircuitBreaker
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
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
 * Rodada 05.7 Phase 2.2:
 * 1) Real A/B comparison: A (bundled Paddle v6 only) vs B (all 10 x86_64 ONNX packs active).
 * 2) Real 100% download + SHA-256 verification of all 10 x86_64 ONNX packs + ML Kit offline models.
 * 3) Modo Mega Completo (Online) vs Modo 100% Offline (`strictOffline = true`) on 6 real pages.
 * 4) Real-time continuous prefetch benchmark (`fastLive = true`) across consecutive pages
 *    measuring cold, warm, prefetch-hit perceived latency, per-stage ms breakdown & heapMb.
 */
@RunWith(AndroidJUnit4::class)
class Rodada057LocalModelsAndSpeedAndroidTest {

    private val x86CompatiblePacks = listOf(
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

    private val mlKitLangTags = listOf(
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

    @Test
    fun runModelsAbOfflineAndSpeedBenchmark(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tm = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()
        val modelManager = OcrModelManager.getInstance(context)

        val extDir = context.getExternalFilesDir(null)!!
        val corpusDir = File(extDir, "rodada05_7_corpus")
        val outDir = File(extDir, "rodada05_7_phase22_out").apply { mkdirs() }
        val abDir = File(outDir, "ab").apply { mkdirs() }
        val offlineDir = File(outDir, "offline_vs_mega").apply { mkdirs() }

        val allRaw = corpusDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected raw corpus in $corpusDir, found ${allRaw.size}", allRaw.size >= 20)

        fun pickBySubstring(sub: String): File? = allRaw.firstOrNull { it.name.contains(sub, ignoreCase = true) }

        val abTargets = linkedMapOf(
            "03_berserk" to pickBySubstring("berserk_c88_p2"),
            "04_berserk" to pickBySubstring("berserk_c88_p3"),
            "12_eleceed" to pickBySubstring("eleceed_c390_p3"),
            "29_overgeared_p7" to pickBySubstring("overgeared_c353_p7"),
            "30_overgeared_p8" to pickBySubstring("overgeared_c353_p8"),
            "38_tower_of_god" to pickBySubstring("tower_of_god_c12_p3"),
            "40_vagabond" to pickBySubstring("vagabond_c62_2_p4"),
            "bluelock" to pickBySubstring("blue_lock"),
            "sample_ja" to allRaw.firstOrNull { it.name.startsWith("ml_ja_") },
            "sample_ko" to allRaw.firstOrNull { it.name.startsWith("ml_ko_") },
            "sample_ru" to allRaw.firstOrNull { it.name.startsWith("ml_ru_") },
            "sample_ar" to allRaw.firstOrNull { it.name.startsWith("ml_ar_") },
        ).filterValues { it != null }.mapValues { it.value!! }

        fun langOf(file: File): Pair<TextRecognizerLanguage, TextTranslatorLanguage> {
            val n = file.name.lowercase()
            return when {
                n.startsWith("ml_ja_") -> TextRecognizerLanguage.JAPANESE to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_ko_") -> TextRecognizerLanguage.KOREAN to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_zh") -> TextRecognizerLanguage.CHINESE to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_ru_") -> TextRecognizerLanguage.RUSSIAN to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_ar_") -> TextRecognizerLanguage.ARABIC to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_es_") -> TextRecognizerLanguage.SPANISH to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_fr_") -> TextRecognizerLanguage.FRENCH to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_de_") -> TextRecognizerLanguage.GERMAN to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_it_") -> TextRecognizerLanguage.ITALIAN to TextTranslatorLanguage.PORTUGUESE
                n.startsWith("ml_pt") -> TextRecognizerLanguage.PORTUGUESE to TextTranslatorLanguage.ENGLISH
                else -> TextRecognizerLanguage.ENGLISH to TextTranslatorLanguage.PORTUGUESE
            }
        }

        val opts = TranslatedPageRenderer.RenderOptions(
            font = TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
            fontPerBalloonType = prefs.fontPerBalloonType().get(),
            contourFitting = prefs.balloonContourFitting().get(),
            blendLettering = prefs.blendLetteringIntoArt().get(),
        )

        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.onlineTranslationConsentGranted().set(true)
        prefs.translateSoundEffects().set(true)
        prefs.translationStrictOfflineMode().set(false)

        val summary = JSONObject()

        // --- PART A: Baseline (bundled Paddle v6 only, optional packs removed/absent) ---
        val existingBaselineCount = abDir.listFiles { f -> f.name.endsWith("_A_bundled.png") }?.size ?: 0
        val baselineArr = JSONArray()
        if (existingBaselineCount < abTargets.size) {
            val modelsRoot = File(context.filesDir, "models")
            val modelsBackup = File(context.filesDir, "models_057_bak")
            if (modelsBackup.exists()) modelsBackup.deleteRecursively()
            val hadExistingModels = modelsRoot.exists()
            if (hadExistingModels) {
                modelsRoot.renameTo(modelsBackup)
            }
            modelManager.refreshStatus()
            TranslationCache.flush()
            actualClearPrefs(context)

            for ((key, file) in abTargets) {
                val (srcLang, dstLang) = langOf(file)
                prefs.translateFromLanguage().set(srcLang.code)
                prefs.translateToLanguage().set(dstLang.code)
                val t0 = SystemClock.elapsedRealtime()
                val res = tm.translateLivePage(
                    imageFile = file,
                    fromLang = srcLang,
                    toLang = dstLang,
                    mangaTitle = "AB_Baseline_$key",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    fastLive = false,
                )
                val ms = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val rendered = if (page != null && page.blocks.isNotEmpty()) {
                    TranslatedPageRenderer.renderPage(context, { file.inputStream() }, page, opts)
                } else null
                val outPng = File(abDir, "${key}_A_bundled.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
                    rendered.bitmap.recycle()
                }
                baselineArr.put(
                    JSONObject()
                        .put("key", key)
                        .put("file", file.name)
                        .put("lang", srcLang.code)
                        .put("blocks", page?.blocks?.size ?: 0)
                        .put("translated", page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                        .put("rendered", rendered?.blocksRendered ?: 0)
                        .put("ocrEngine", res.timing?.ocrEngineTag.orEmpty())
                        .put("totalMs", ms)
                        .put("detMs", res.timing?.detectMs ?: 0)
                        .put("recMs", res.timing?.recognizeMs ?: 0)
                        .put("translateMs", res.timing?.translateMs ?: 0),
                )
            }
            // Restore backup if any before downloading missing packs
            if (hadExistingModels && modelsBackup.exists()) {
                if (modelsRoot.exists()) modelsRoot.deleteRecursively()
                modelsBackup.renameTo(modelsRoot)
                modelManager.refreshStatus()
            }
        } else {
            android.util.Log.i("Rodada057", "Reusing $existingBaselineCount existing Part A baseline PNGs")
            baselineArr.put(JSONObject().put("reusedExistingPngs", existingBaselineCount))
        }
        summary.put("ab_baseline_A", baselineArr)

        // --- PART 1: Download 100% of all 10 x86_64-compatible ONNX packs + ML Kit offline packs ---
        val packsReport = JSONArray()
        for (packId in x86CompatiblePacks) {
            modelManager.refreshStatus()
            var info = modelManager.packs.value.firstOrNull { it.id == packId }
            val d0 = SystemClock.elapsedRealtime()
            if (info?.state != ModelPackState.INSTALLED) {
                android.util.Log.i("Rodada057", "Downloading ONNX pack=$packId from state=${info?.state}")
                modelManager.downloadPack(packId)
                val deadline = SystemClock.elapsedRealtime() + 600_000L
                while (SystemClock.elapsedRealtime() < deadline) {
                    delay(2_000L)
                    info = modelManager.packs.value.firstOrNull { it.id == packId }
                    if (info?.state == ModelPackState.INSTALLED ||
                        info?.state == ModelPackState.ERROR ||
                        info?.state == ModelPackState.PAUSED
                    ) {
                        break
                    }
                }
            }
            val dlMs = SystemClock.elapsedRealtime() - d0
            android.util.Log.i("Rodada057", "ONNX pack=$packId state=${info?.state} bytes=${info?.installedBytes}/${info?.totalBytes} ms=$dlMs err=${info?.errorMessage.orEmpty()}")
            packsReport.put(
                JSONObject()
                    .put("id", packId)
                    .put("state", info?.state?.name ?: "MISSING")
                    .put("installedBytes", info?.installedBytes ?: 0L)
                    .put("totalBytes", info?.totalBytes ?: 0L)
                    .put("downloadMs", dlMs)
                    .put("error", info?.errorMessage.orEmpty()),
            )
        }
        // Log arm64-only packs transparently
        for (armPack in listOf(OcrModelManager.PACK_DBNET_V3, OcrModelManager.PACK_AOT_INPAINT)) {
            val info = modelManager.packs.value.firstOrNull { it.id == armPack }
            packsReport.put(
                JSONObject()
                    .put("id", armPack)
                    .put("state", if (info?.compatibleWithDevice == false) "SKIPPED_ARM64_ONLY_ON_X86_64" else info?.state?.name ?: "MISSING")
                    .put("compatible", info?.compatibleWithDevice ?: false),
            )
        }
        summary.put("onnx_packs", packsReport)

        // Download ML Kit offline translation models (with timeout so DownloadManager retry never hangs)
        val mlKitManager = RemoteModelManager.getInstance()
        val mlKitConditions = DownloadConditions.Builder().build()
        val mlKitReport = JSONArray()
        val existingMlKit = runCatching {
            mlKitManager.getDownloadedModels(TranslateRemoteModel::class.java).await().mapTo(hashSetOf()) { it.language }
        }.getOrDefault(emptySet())
        for (tag in mlKitLangTags) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = if (tag in existingMlKit) {
                true
            } else {
                val model = TranslateRemoteModel.Builder(tag).build()
                withTimeoutOrNull(75_000L) {
                    runCatching {
                        mlKitManager.download(model, mlKitConditions).await()
                        true
                    }.getOrDefault(false)
                } ?: false
            }
            val ms = SystemClock.elapsedRealtime() - t0
            android.util.Log.i("Rodada057", "MLKit model=$tag downloaded=$ok ms=$ms")
            mlKitReport.put(JSONObject().put("lang", tag).put("downloaded", ok).put("ms", ms))
        }
        summary.put("mlkit_models", mlKitReport)

        // --- PART B: Active ALL ONNX packs ---
        val existingActiveCount = abDir.listFiles { f -> f.name.endsWith("_B_all_onnx.png") }?.size ?: 0
        val activeArr = JSONArray()
        if (existingActiveCount < abTargets.size) {
            actualClearPrefs(context)
            for ((key, file) in abTargets) {
                val (srcLang, dstLang) = langOf(file)
                prefs.translateFromLanguage().set(srcLang.code)
                prefs.translateToLanguage().set(dstLang.code)
                val t0 = SystemClock.elapsedRealtime()
                val res = tm.translateLivePage(
                    imageFile = file,
                    fromLang = srcLang,
                    toLang = dstLang,
                    mangaTitle = "AB_Active_$key",
                    chapterName = "Ch1",
                    pcServerEngine = null,
                    fastLive = false,
                )
                val ms = SystemClock.elapsedRealtime() - t0
                val page = res.page
                val rendered = if (page != null && page.blocks.isNotEmpty()) {
                    TranslatedPageRenderer.renderPage(context, { file.inputStream() }, page, opts)
                } else null
                val outPng = File(abDir, "${key}_B_all_onnx.png")
                if (rendered != null) {
                    FileOutputStream(outPng).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
                    rendered.bitmap.recycle()
                }
                activeArr.put(
                    JSONObject()
                        .put("key", key)
                        .put("file", file.name)
                        .put("lang", srcLang.code)
                        .put("blocks", page?.blocks?.size ?: 0)
                        .put("translated", page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                        .put("rendered", rendered?.blocksRendered ?: 0)
                        .put("ocrEngine", res.timing?.ocrEngineTag.orEmpty())
                        .put("totalMs", ms)
                        .put("detMs", res.timing?.detectMs ?: 0)
                        .put("recMs", res.timing?.recognizeMs ?: 0)
                        .put("translateMs", res.timing?.translateMs ?: 0),
                )
            }
        } else {
            android.util.Log.i("Rodada057", "Reusing $existingActiveCount existing Part B active ONNX PNGs")
            activeArr.put(JSONObject().put("reusedExistingPngs", existingActiveCount))
        }
        summary.put("ab_active_B", activeArr)

        // --- PART 3: Modo Mega Completo (Online) vs Modo 100% Offline (strictOffline = true) ---
        val offlineSamples = listOfNotNull(
            pickBySubstring("overgeared_c353_p8") ?: allRaw.firstOrNull { it.name.startsWith("div_en_") },
            allRaw.firstOrNull { it.name.startsWith("ml_ja_") },
            allRaw.firstOrNull { it.name.startsWith("ml_ko_") },
            allRaw.firstOrNull { it.name.startsWith("ml_ru_") },
            allRaw.firstOrNull { it.name.startsWith("ml_ar_") },
            allRaw.firstOrNull { it.name.startsWith("ml_es_") },
        )
        val offlineArr = JSONArray()
        for (file in offlineSamples) {
            val (srcLang, dstLang) = langOf(file)
            prefs.translateFromLanguage().set(srcLang.code)
            prefs.translateToLanguage().set(dstLang.code)

            // Online Mega Completo
            TranslationCircuitBreaker.resetAll()
            prefs.translationStrictOfflineMode().set(false)
            actualClearPrefs(context)
            val tOn0 = SystemClock.elapsedRealtime()
            val onRes = tm.translateLivePage(file, srcLang, dstLang, "CmpOn_${file.name}", "Ch1", null, fastLive = false)
            val onMs = SystemClock.elapsedRealtime() - tOn0
            val onRend = onRes.page?.takeIf { it.blocks.isNotEmpty() }?.let {
                TranslatedPageRenderer.renderPage(context, { file.inputStream() }, it, opts)
            }
            if (onRend != null) {
                FileOutputStream(File(offlineDir, "${srcLang.code}_online.png")).use { onRend.bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
                onRend.bitmap.recycle()
            }

            // 100% Offline
            TranslationCircuitBreaker.resetAll()
            prefs.translationStrictOfflineMode().set(true)
            actualClearPrefs(context)
            val tOff0 = SystemClock.elapsedRealtime()
            val offOutcome = runCatching {
                tm.translateLivePage(file, srcLang, dstLang, "CmpOff_${file.name}", "Ch1", null, fastLive = false)
            }
            val offMs = SystemClock.elapsedRealtime() - tOff0
            val offRes = offOutcome.getOrNull()
            val offError = offOutcome.exceptionOrNull()?.message.orEmpty()
            val offActivations = listOf("google_clients5", "google", "google_at", "mymemory")
                .sumOf { TranslationCircuitBreaker.snapshot(it).activations }
            val offRend = offRes?.page?.takeIf { it.blocks.isNotEmpty() }?.let {
                TranslatedPageRenderer.renderPage(context, { file.inputStream() }, it, opts)
            }
            if (offRend != null) {
                FileOutputStream(File(offlineDir, "${srcLang.code}_offline.png")).use { offRend.bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
                offRend.bitmap.recycle()
            }
            offlineArr.put(
                JSONObject()
                    .put("lang", srcLang.code)
                    .put("file", file.name)
                    .put("onlineMs", onMs)
                    .put("onlineBlocks", onRes.page?.blocks?.size ?: 0)
                    .put("onlineTranslated", onRes.page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                    .put("offlineMs", offMs)
                    .put("offlineBlocks", offRes?.page?.blocks?.size ?: 0)
                    .put("offlineTranslated", offRes?.page?.blocks?.count { it.translation.isNotBlank() } ?: 0)
                    .put("offlineError", offError)
                    .put("offlineCircuitActivations", offActivations),
            )
        }
        prefs.translationStrictOfflineMode().set(false)
        summary.put("offline_vs_online", offlineArr)

        // --- PART 4: Real-Time Continuous Read Benchmark (fastLive = true, N -> N+5 + Prefetch Perceived Wait + 10-page Offline Batch) ---
        val speedPages = allRaw.filter { it.name.startsWith("div_en_") || it.name.startsWith("ref_en_") }.take(10)
        actualClearPrefs(context)
        prefs.translateFromLanguage().set(TextRecognizerLanguage.ENGLISH.code)
        prefs.translateToLanguage().set(TextTranslatorLanguage.PORTUGUESE.code)
        val liveArr = JSONArray()
        val liveTimes = ArrayList<Long>(speedPages.size)
        for ((idx, f) in speedPages.take(8).withIndex()) {
            val t0 = SystemClock.elapsedRealtime()
            val res = tm.translateLivePage(f, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "SpeedBench_057", "Ch1", null, fastLive = true)
            val wallMs = SystemClock.elapsedRealtime() - t0
            liveTimes += wallMs
            val tb = res.timing
            liveArr.put(
                JSONObject()
                    .put("index", idx)
                    .put("file", f.name)
                    .put("wallMs", wallMs)
                    .put("modelInitMs", tb?.modelInitMs ?: 0L)
                    .put("detMs", tb?.detectMs ?: 0L)
                    .put("recMs", tb?.recognizeMs ?: 0L)
                    .put("analyzeMs", tb?.analyzeMs ?: 0L)
                    .put("translateMs", tb?.translateMs ?: 0L)
                    .put("inpaintMs", tb?.inpaintMs ?: 0L)
                    .put("ocrEngine", tb?.ocrEngineTag.orEmpty())
                    .put("blocks", res.page?.blocks?.size ?: 0)
                    .put("heapMb", (Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)).toDouble()),
            )
        }
        val sortedTimes = liveTimes.sorted()
        fun pct(p: Int): Long = if (sortedTimes.isEmpty()) 0L else sortedTimes[((sortedTimes.size - 1) * p) / 100]

        // Simulate continuous reading with 1-page lookahead prefetch & 2.5s reading dwell on N.
        actualClearPrefs(context)
        val prefetchPages = speedPages.take(4)
        val prefetchWaits = JSONArray()
        if (prefetchPages.size >= 2) {
            coroutineScope {
                val p0Start = SystemClock.elapsedRealtime()
                val firstJob = async { tm.translateLivePage(prefetchPages[0], TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "PrefetchBench_057", "Ch1", null, fastLive = true) }
                firstJob.await()
                val coldWait = SystemClock.elapsedRealtime() - p0Start
                prefetchWaits.put(JSONObject().put("page", 0).put("file", prefetchPages[0].name).put("perceivedWaitMs", coldWait))
                for (i in 1 until prefetchPages.size) {
                    // Kick off prefetch for page i immediately while user reads page i-1 for 2.5s
                    val nextJob = async { tm.translateLivePage(prefetchPages[i], TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "PrefetchBench_057", "Ch1", null, fastLive = true) }
                    delay(2_500L)
                    val turnStart = SystemClock.elapsedRealtime()
                    nextJob.await()
                    val perceivedWait = SystemClock.elapsedRealtime() - turnStart
                    prefetchWaits.put(JSONObject().put("page", i).put("file", prefetchPages[i].name).put("perceivedWaitMs", perceivedWait))
                }
            }
        }

        // Offline 10-page chapter batch total ms (fastLive = false, strictOffline = true)
        actualClearPrefs(context)
        prefs.translationStrictOfflineMode().set(true)
        val offlineBatchStart = SystemClock.elapsedRealtime()
        for (f in speedPages) {
            runCatching {
                tm.translateLivePage(f, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "OfflineBatch10_057", "Ch1", null, fastLive = false)
            }
        }
        val offlineBatchTotalMs = SystemClock.elapsedRealtime() - offlineBatchStart
        prefs.translationStrictOfflineMode().set(false)

        summary.put(
            "realtime_fastlive_bench",
            JSONObject()
                .put("pages", liveArr)
                .put("p50Ms", pct(50))
                .put("p90Ms", pct(90))
                .put("p95Ms", pct(95))
                .put("maxMs", sortedTimes.lastOrNull() ?: 0L)
                .put("warmAvgMs", if (liveTimes.size > 1) liveTimes.drop(1).average() else liveTimes.average())
                .put("prefetchPerceivedWaits", prefetchWaits)
                .put("offline10PageBatchTotalMs", offlineBatchTotalMs),
        )

        File(outDir, "phase22_summary.json").writeText(summary.toString(2))
    }

    @Test
    fun rerunCorrectionCyclePages(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tm = Injekt.get<TranslationManager>()
        val prefs = Injekt.get<TranslationPreferences>()
        val corpusDir = File(context.getExternalFilesDir(null)!!, "rodada05_7_corpus")
        val outDir = File(context.getExternalFilesDir(null)!!, "rodada05_7_correction_out").apply {
            deleteRecursively()
            mkdirs()
        }
        val allRaw = corpusDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val targets = listOf(
            "121_x_nd_ng" to allRaw.firstOrNull { it.name.contains("x_nd_ng_de_f_nb_i_c3_p2") },
            "268_overgeared_p8" to allRaw.firstOrNull { it.name.contains("overgeared_c353_p8") },
            "271_vagabond_p3" to allRaw.firstOrNull { it.name.contains("vagabond_c62_2_p3") },
            "272_vagabond_p4" to allRaw.firstOrNull { it.name.contains("vagabond_c62_2_p4") },
            "260_berserk_p2" to allRaw.firstOrNull { it.name.contains("berserk_c88_p2") },
            "069_mayuri_san" to allRaw.firstOrNull { it.name.contains("mayuri_san_no_iru_sentou_c7_p") },
            "112_the_lawyer" to allRaw.firstOrNull { it.name.contains("the_lawyer_can_t_choose") },
        )
        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.ordinal)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.onlineTranslationConsentGranted().set(true)
        prefs.translateSoundEffects().set(true)
        prefs.translationStrictOfflineMode().set(false)
        prefs.translateFromLanguage().set(TextRecognizerLanguage.ENGLISH.code)
        prefs.translateToLanguage().set(TextTranslatorLanguage.PORTUGUESE.code)
        actualClearPrefs(context)
        val opts = TranslatedPageRenderer.RenderOptions(
            font = TranslationFont.fromPreferenceValue(prefs.translationFont().get()),
            fontPerBalloonType = prefs.fontPerBalloonType().get(),
            contourFitting = prefs.balloonContourFitting().get(),
            blendLettering = prefs.blendLetteringIntoArt().get(),
        )
        for ((key, file) in targets) {
            if (file == null) continue
            val res = tm.translateLivePage(file, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "Corr057_$key", "Ch1", null, fastLive = false)
            val page = res.page
            if (page != null) {
                for ((bi, b) in page.blocks.withIndex()) {
                    val bg = b.backgroundColor
                    val luma = if (bg != null) {
                        ((android.graphics.Color.red(bg) * 299 + android.graphics.Color.green(bg) * 587 + android.graphics.Color.blue(bg) * 114) / 1000)
                    } else -1
                    val clz = b.resolveCleanup(page.imgWidth, page.imgHeight, true)::class.simpleName
                    android.util.Log.i(
                        "Rodada057Diag",
                        "$key[$bi] balloon=${b.balloonDetected} bg=${bg?.let { String.format("#%08X", it) } ?: "null"} luma=$luma " +
                            "type=${b.regionType} cap=${b.captionOnly} cleanup=$clz ctr=${b.contourLeftFractions.size} " +
                            "aot=${b.aotPatchRegion != null} src=(${b.x.toInt()},${b.y.toInt()},${b.width.toInt()}x${b.height.toInt()}) " +
                            "lay=${b.layoutRegion?.let { "(${it.x.toInt()},${it.y.toInt()},${it.width.toInt()}x${it.height.toInt()})" }} " +
                            "txt='${b.text.replace('\n', ' ').take(32)}' tr='${b.translation.replace('\n', ' ').take(32)}'",
                    )
                }
            }
            val rendered = page?.takeIf { it.blocks.isNotEmpty() }?.let {
                TranslatedPageRenderer.renderPage(context, { file.inputStream() }, it, opts)
            }
            if (rendered != null) {
                FileOutputStream(File(outDir, "$key.png")).use { rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 92, it) }
                rendered.bitmap.recycle()
                android.util.Log.i("Rodada057Corr", "$key rendered=${rendered.blocksRendered}/${rendered.blocksTotal}")
            }
        }
    }

    private fun actualClearPrefs(context: android.content.Context) {
        val prefs = context.getSharedPreferences("translation_cache", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        context.filesDir.listFiles { f -> f.name.contains("translation_cache") }?.forEach { it.deleteRecursively() }
    }
}
