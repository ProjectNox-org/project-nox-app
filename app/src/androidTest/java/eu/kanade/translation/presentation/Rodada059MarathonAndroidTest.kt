package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.sourceRegion
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.math.abs

/**
 * Rodada 05.9 (SUPREMA & DEFINITIVA) Real Balanced Marathon & Multi-Language Runner.
 * Modes:
 *   - mode=live           (fastLive=true, Ultra Hybrid online/local)
 *   - mode=offline        (fastLive=false, Ultra Hybrid)
 *   - mode=strict_offline (fastLive=false, strictOffline=true, ML Kit local ONLY, 0 network calls)
 */
class Rodada059MarathonAndroidTest {

    @Test
    fun runBatch(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val batchName = args.getString("batch") ?: "batch_01"
        val mode = args.getString("mode") ?: "live"
        val strictOffline = mode == "strict_offline" || args.getString("strictOffline")?.equals("true", true) == true
        val fastLive = mode == "live"
        val targetCode = args.getString("targetLang")?.trim().orEmpty()
        val maxSaveAnomalies = args.getString("maxAnomalies")?.toIntOrNull() ?: 12
        val maxSaveSamples = args.getString("maxSamples")?.toIntOrNull() ?: 4

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Injekt.get<TranslationPreferences>()
        val translatorManager = Injekt.get<TranslationManager>()

        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
        prefs.translationEngine().set(
            if (strictOffline) TextTranslators.MLKIT.ordinal else TextTranslators.MEGA.ordinal,
        )
        prefs.onlineTranslationConsentGranted().set(!strictOffline)
        prefs.translationStrictOfflineMode().set(strictOffline)
        prefs.hybridInpainting().set(true)
        prefs.balloonContourFitting().set(true)

        val batchDir = File("/sdcard/Download/nox_m059_batch/$batchName")
        assertTrue("Batch directory missing: ${batchDir.absolutePath}", batchDir.exists() && batchDir.isDirectory)
        val metaFile = File(batchDir, "_meta.json")
        val metaArr = if (metaFile.exists()) JSONArray(metaFile.readText(Charsets.UTF_8)) else JSONArray()
        val metaByName = HashMap<String, JSONObject>(metaArr.length())
        for (i in 0 until metaArr.length()) {
            val obj = metaArr.getJSONObject(i)
            metaByName[obj.optString("file")] = obj
        }

        val images = batchDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("No images found in ${batchDir.absolutePath}", images.isNotEmpty())

        val outRoot = File(context.cacheDir, "rodada059_results/$batchName").apply {
            deleteRecursively()
            mkdirs()
        }
        val anomaliesDir = File(outRoot, "anomalies").apply { mkdirs() }
        val samplesDir = File(outRoot, "samples").apply { mkdirs() }
        val metricsFile = File(outRoot, "${batchName}_metrics.jsonl")
        val sb = StringBuilder()

        var ok = 0; var err = 0; var oom = 0
        var totalBlk = 0; var totalTr = 0; var totalRen = 0; var totalBal = 0
        var totalCtr0 = 0; var totalOv = 0; var totalEcho = 0; var totalTofu = 0
        var totalSys = 0; var totalShout = 0; var totalTilted = 0
        var savedAnom = 0; var savedSamp = 0
        val stride = (images.size / maxSaveSamples.coerceAtLeast(1)).coerceAtLeast(1)

        images.forEachIndexed { idx, imgFile ->
            val meta = metaByName[imgFile.name]
            val langCode = meta?.optString("lang")?.takeIf { it.isNotBlank() }
                ?: imgFile.name.substringBefore('_')
            val fromLang = TextRecognizerLanguage.forSourceLangCode(langCode)
            val toLang = when {
                targetCode.isNotBlank() -> TextTranslatorLanguage.fromCode(targetCode) ?: TextTranslatorLanguage.PORTUGUESE
                fromLang == TextRecognizerLanguage.PORTUGUESE -> TextTranslatorLanguage.ENGLISH
                else -> TextTranslatorLanguage.PORTUGUESE
            }
            val title = meta?.optString("title") ?: imgFile.nameWithoutExtension
            val style = meta?.optString("style") ?: "manga"
            val chLabel = meta?.optString("chapter") ?: "0"

            val t0 = System.currentTimeMillis()
            val row = JSONObject()
            row.put("file", imgFile.name)
            row.put("mode", mode)
            row.put("lang", langCode)
            row.put("target", toLang.code)
            row.put("style", style)
            row.put("title", title.take(60))
            row.put("chapter", chLabel)
            try {
                val res = translatorManager.translateLivePage(
                    imageFile = imgFile,
                    fromLang = fromLang,
                    toLang = toLang,
                    mangaTitle = title,
                    chapterName = "Ch $chLabel",
                    pcServerEngine = null,
                    fastLive = fastLive,
                )
                val elapsed = System.currentTimeMillis() - t0
                val page = res.page
                val rawBmp = decodeBounded(imgFile, 12_000_000L)
                if (rawBmp == null) {
                    err++
                    row.put("status", "DECODE_NULL")
                } else {
                    try {
                        val sx = rawBmp.width / (page?.imgWidth?.coerceAtLeast(1f) ?: rawBmp.width.toFloat())
                        val sy = rawBmp.height / (page?.imgHeight?.coerceAtLeast(1f) ?: rawBmp.height.toFloat())
                        val rendered = if (page != null && page.blocks.isNotEmpty()) {
                            TranslatedPageRenderer.renderOntoBitmap(context, rawBmp, page, sx, sy)
                        } else {
                            null
                        }
                        val blocks = page?.blocks.orEmpty()
                        val bCount = blocks.size
                        val trCount = blocks.count { it.translation.isNotBlank() }
                        val renCount = rendered?.blocksRendered ?: 0
                        val balloons = blocks.count { it.balloonDetected }
                        val ctr0 = blocks.count { it.balloonDetected && it.contourLeftFractions.isEmpty() }
                        val ov = countOverlaps(blocks)
                        val echoes = blocks.count { b ->
                            b.translation.isNotBlank() && b.text.length >= 10 &&
                                b.translation.trim().equals(b.text.trim(), ignoreCase = true)
                        }
                        val tofu = blocks.count { b ->
                            if (b.translation.isBlank()) return@count false
                            val tf = TranslationTypeFonts.typefaceFor(context, b.regionType, TranslationFont.BUBBLE_SANS, b.fontStyle, b.translation, true)
                            !TranslationScriptHelper.hasAllGlyphs(tf, b.translation)
                        }
                        val sysCount = blocks.count { it.regionType == TranslationBlock.REGION_TYPE_SYSTEM }
                        val shoutCount = blocks.count { it.regionType == TranslationBlock.REGION_TYPE_SHOUT }
                        val tiltedCount = blocks.count { abs(it.angle) in 4f..55f }
                        val heapMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)

                        ok++
                        totalBlk += bCount; totalTr += trCount; totalRen += renCount; totalBal += balloons
                        totalCtr0 += ctr0; totalOv += ov; totalEcho += echoes; totalTofu += tofu
                        totalSys += sysCount; totalShout += shoutCount; totalTilted += tiltedCount

                        row.put("status", "OK")
                            .put("ms", elapsed)
                            .put("blocks", bCount)
                            .put("translated", trCount)
                            .put("rendered", renCount)
                            .put("balloons", balloons)
                            .put("ctrZero", ctr0)
                            .put("overlaps", ov)
                            .put("echoes", echoes)
                            .put("tofu", tofu)
                            .put("sysBlocks", sysCount)
                            .put("shoutBlocks", shoutCount)
                            .put("tiltedBlocks", tiltedCount)
                            .put("heapMb", String.format(java.util.Locale.US, "%.1f", heapMb).toDouble())

                        val isAnomaly = ctr0 > 0 || ov > 0 || tofu > 0 || echoes > 0
                        if (isAnomaly && savedAnom < maxSaveAnomalies) {
                            savePng(rawBmp, File(anomaliesDir, "${imgFile.nameWithoutExtension}.png"))
                            savedAnom++
                            row.put("savedPng", "anomalies/${imgFile.nameWithoutExtension}.png")
                        } else if (idx % stride == 0 && savedSamp < maxSaveSamples) {
                            savePng(rawBmp, File(samplesDir, "${imgFile.nameWithoutExtension}.png"))
                            savedSamp++
                            row.put("savedPng", "samples/${imgFile.nameWithoutExtension}.png")
                        }
                    } finally {
                        rawBmp.recycle()
                    }
                }
            } catch (oomErr: OutOfMemoryError) {
                oom++
                err++
                row.put("status", "OOM").put("error", oomErr.message.orEmpty())
            } catch (t: Throwable) {
                err++
                row.put("status", "ERR").put("error", "${t::class.simpleName}: ${t.message?.take(120)}")
            }
            sb.append(row.toString()).append('\n')
        }
        metricsFile.writeText(sb.toString(), Charsets.UTF_8)
        Log.i(
            "Rodada059Marathon",
            "BATCH_DONE batch=$batchName mode=$mode ok=$ok err=$err oom=$oom blk=$totalBlk tr=$totalTr ren=$totalRen bal=$totalBal ctr0=$totalCtr0 ov=$totalOv echo=$totalEcho tofu=$totalTofu sys=$totalSys shout=$totalShout tilted=$totalTilted",
        )
        assertTrue("Expected zero OOM in $batchName", oom == 0)
    }

    private fun decodeBounded(file: File, maxPixels: Long): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while ((opts.outWidth.toLong() / sample) * (opts.outHeight.toLong() / sample) > maxPixels) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            },
        )?.let { bmp ->
            if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        }
    }

    private fun savePng(bmp: Bitmap, target: File) {
        target.outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 92, out)
        }
    }

    private fun countOverlaps(blocks: List<TranslationBlock>): Int {
        var count = 0
        for (i in blocks.indices) {
            val a = blocks[i].layoutRegion ?: blocks[i].sourceRegion()
            for (j in i + 1 until blocks.size) {
                val b = blocks[j].layoutRegion ?: blocks[j].sourceRegion()
                val w = minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)
                val h = minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)
                if (w > 2f && h > 2f) {
                    val inter = w * h
                    val minArea = minOf(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
                    if (inter / minArea >= 0.35f) count++
                }
            }
        }
        return count
    }
}
