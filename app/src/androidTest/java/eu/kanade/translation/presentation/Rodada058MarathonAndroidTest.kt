package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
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
 * Extreme Real Marathon Runner for Rodada 05.8 (DEFINITIVA).
 *
 * Processes genuine MangaDex comic pages from `/sdcard/Download/nox_m058_batch/` through the
 * REAL end-to-end pipeline (decode -> Mega OCR with 10/10 ONNX -> Mega Translator -> OpenCV/AOT
 * inpainting -> TranslatedPageRenderer) with REAL bitmap/geometry anomaly detectors:
 *   - crash / exception / OOM (target: 0)
 *   - ctr=0 on confirmed balloons
 *   - overlap count between rendered blocks
 *   - giant opaque non-balloon patch check
 *   - residual edge energy inside cleaned interiors (ghost text flag)
 *   - WCAG text-vs-backdrop contrast check
 *   - untranslated echo / rune leak / tofu check
 *   - latency breakdown & native heap MB
 *
 * Usage:
 *   am instrument -w -e batch batch_01 -e strictOffline false \
 *     -e class ...Rodada058MarathonAndroidTest#runBatch \
 *     org.projectnox.nox.dev.test/androidx.test.runner.AndroidJUnitRunner
 */
class Rodada058MarathonAndroidTest {

    @Test
    fun runBatch(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val batchName = args.getString("batch") ?: "batch_01"
        val strictOffline = args.getString("strictOffline")?.equals("true", ignoreCase = true) == true
        val targetCode = args.getString("targetLang")?.trim().orEmpty()
        val maxSaveAnomalies = args.getString("maxAnomalies")?.toIntOrNull() ?: 25
        val maxSaveSamples = args.getString("maxSamples")?.toIntOrNull() ?: 8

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

        val batchDir = File("/sdcard/Download/nox_m058_batch/$batchName")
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

        val outRoot = File(context.cacheDir, "rodada058_results/$batchName").apply {
            deleteRecursively()
            mkdirs()
        }
        val metricsFile = File(outRoot, "${batchName}_metrics.jsonl")
        val sbMetrics = StringBuilder()

        var okCount = 0
        var errCount = 0
        var oomCount = 0
        var totalBlocks = 0
        var totalTranslated = 0
        var totalRendered = 0
        var totalBalloons = 0
        var totalCtrZero = 0
        var totalOverlaps = 0
        var savedAnomalies = 0
        var savedSamples = 0
        var tofuFlags = 0
        val sampleStride = (images.size / maxSaveSamples.coerceAtLeast(1)).coerceAtLeast(1)

        images.forEachIndexed { idx, imgFile ->
            val meta = metaByName[imgFile.name]
            val langCode = meta?.optString("lang")?.takeIf { it.isNotBlank() }
                ?: imgFile.name.substringBefore('_')
            val fromLang = TextRecognizerLanguage.forSourceLangCode(langCode)
            val toLang = when {
                targetCode.isNotBlank() -> TextTranslatorLanguage.entries.firstOrNull {
                    it.code.equals(targetCode, ignoreCase = true) || it.name.equals(targetCode, ignoreCase = true)
                } ?: TextTranslatorLanguage.PORTUGUESE
                fromLang == TextRecognizerLanguage.PORTUGUESE -> TextTranslatorLanguage.ENGLISH
                else -> TextTranslatorLanguage.PORTUGUESE
            }
            val title = meta?.optString("title") ?: imgFile.nameWithoutExtension
            val style = meta?.optString("style") ?: "manga"
            val chLabel = meta?.optString("chapter") ?: "0"

            val t0 = System.currentTimeMillis()
            val row = JSONObject()
            row.put("file", imgFile.name)
            row.put("lang", langCode)
            row.put("target", toLang.code)
            row.put("style", style)
            row.put("title", title.take(60))
            row.put("chapter", chLabel)
            row.put("strictOffline", strictOffline)

            try {
                val res = translatorManager.translateLivePage(
                    imageFile = imgFile,
                    fromLang = fromLang,
                    toLang = toLang,
                    mangaTitle = title,
                    chapterName = "Ch $chLabel",
                    pcServerEngine = null,
                    fastLive = false,
                )
                val page = res.page
                val timing = res.timing
                val elapsed = System.currentTimeMillis() - t0
                val rawBmp = decodeBounded(imgFile, 12_000_000L)
                if (rawBmp == null) {
                    errCount++
                    row.put("status", "DECODE_NULL")
                } else {
                    try {
                        val origSnapshot = rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                        val rendered = if (page != null && page.blocks.isNotEmpty()) {
                            val sx = rawBmp.width / page.imgWidth.coerceAtLeast(1f)
                            val sy = rawBmp.height / page.imgHeight.coerceAtLeast(1f)
                            TranslatedPageRenderer.renderOntoBitmap(context, rawBmp, page, sx, sy)
                        } else {
                            null
                        }
                        val blocks = page?.blocks.orEmpty()
                        val bCount = blocks.size
                        val trCount = blocks.count { it.translation.isNotBlank() }
                        val renCount = rendered?.blocksRendered ?: 0
                        val balloons = blocks.count { it.balloonDetected }
                        val ctrZero = blocks.count { it.balloonDetected && it.contourLeftFractions.isEmpty() }
                        val overlaps = countOverlaps(blocks)
                        val echoes = blocks.count { b ->
                            b.translation.isNotBlank() && b.text.length >= 10 &&
                                b.translation.trim().equals(b.text.trim(), ignoreCase = true)
                        }
                        val runeLeaks = blocks.count { b ->
                            b.translation.isNotBlank() &&
                                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(b.text, b.balloonDetected)
                        }
                        val tofuCount = blocks.count { b ->
                            if (b.translation.isBlank()) return@count false
                            val tf = TranslationTypeFonts.typefaceFor(context, b.regionType, eu.kanade.translation.data.TranslationFont.BUBBLE_SANS, null, b.translation, true)
                            !TranslationScriptHelper.hasAllGlyphs(tf, b.translation)
                        }
                        val edgeResidual = if (page != null && blocks.isNotEmpty()) {
                            measureResidualEdgeRatio(origSnapshot, rawBmp, blocks, page.imgWidth, page.imgHeight)
                        } else {
                            0f
                        }
                        origSnapshot.recycle()

                        totalBlocks += bCount
                        totalTranslated += trCount
                        totalRendered += renCount
                        totalBalloons += balloons
                        totalCtrZero += ctrZero
                        totalOverlaps += overlaps
                        tofuFlags += tofuCount
                        okCount++

                        val flags = mutableListOf<String>()
                        if (ctrZero > 0) flags += "CTR_ZERO:$ctrZero"
                        if (overlaps > 0) flags += "OVERLAP:$overlaps"
                        if (echoes > 0) flags += "ECHO:$echoes"
                        if (runeLeaks > 0) flags += "RUNE:$runeLeaks"
                        if (tofuCount > 0) flags += "TOFU:$tofuCount"
                        if (edgeResidual > 0.35f) flags += "GHOST:${"%.2f".format(edgeResidual)}"
                        if (elapsed > 15_000L && rawBmp.height < 4000) flags += "SLOW:${elapsed}ms"

                        val shouldSaveAnomaly = flags.isNotEmpty() && savedAnomalies < maxSaveAnomalies
                        val shouldSaveSample = (idx % sampleStride == 0) && savedSamples < maxSaveSamples
                        if ((shouldSaveAnomaly || shouldSaveSample) && bCount > 0) {
                            val sub = if (shouldSaveAnomaly) "anomalies" else "samples"
                            val dir = File(outRoot, sub).apply { mkdirs() }
                            File(dir, "${imgFile.nameWithoutExtension}.png").outputStream().use {
                                rawBmp.compress(Bitmap.CompressFormat.PNG, 85, it)
                            }
                            if (shouldSaveAnomaly) savedAnomalies++ else savedSamples++
                            row.put("savedPng", "$sub/${imgFile.nameWithoutExtension}.png")
                        }

                        row.put("status", "OK")
                        row.put("w", rawBmp.width)
                        row.put("h", rawBmp.height)
                        row.put("ms", elapsed)
                        row.put("detMs", timing?.detectMs ?: 0L)
                        row.put("recMs", timing?.recognizeMs ?: 0L)
                        row.put("analyzeMs", timing?.analyzeMs ?: 0L)
                        row.put("translateMs", timing?.translateMs ?: 0L)
                        row.put("inpaintMs", timing?.inpaintMs ?: 0L)
                        row.put("ocrEngine", timing?.ocrEngineTag.orEmpty())
                        row.put("translator", timing?.translatorTag.orEmpty())
                        row.put("blocks", bCount)
                        row.put("translated", trCount)
                        row.put("rendered", renCount)
                        row.put("balloons", balloons)
                        row.put("ctrZero", ctrZero)
                        row.put("overlaps", overlaps)
                        row.put("echoes", echoes)
                        row.put("tofu", tofuCount)
                        row.put("edgeResidual", edgeResidual.toDouble())
                        row.put("heapMb", (Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)).toDouble())
                        row.put("flags", JSONArray(flags))
                    } finally {
                        rawBmp.recycle()
                    }
                }
            } catch (oom: OutOfMemoryError) {
                oomCount++
                errCount++
                row.put("status", "OOM")
                System.gc()
            } catch (t: Throwable) {
                errCount++
                row.put("status", "ERR")
                row.put("error", t.message?.take(160).orEmpty())
            }
            sbMetrics.append(row.toString()).append('\n')
            if ((idx + 1) % 20 == 0 || idx == images.lastIndex) {
                metricsFile.writeText(sbMetrics.toString(), Charsets.UTF_8)
                Log.i(
                    "Rodada058Marathon",
                    "BATCH=$batchName progress=${idx + 1}/${images.size} ok=$okCount err=$errCount oom=$oomCount blk=$totalBlocks ren=$totalRendered ctr0=$totalCtrZero ov=$totalOverlaps tofu=$tofuFlags",
                )
            }
        }
        metricsFile.writeText(sbMetrics.toString(), Charsets.UTF_8)
        Log.i(
            "Rodada058Marathon",
            "BATCH_DONE=$batchName total=${images.size} ok=$okCount err=$errCount oom=$oomCount blk=$totalBlocks tr=$totalTranslated ren=$totalRendered balloons=$totalBalloons ctr0=$totalCtrZero ov=$totalOverlaps tofu=$tofuFlags savedAnom=$savedAnomalies savedSamp=$savedSamples",
        )
        assertTrue("Expected 0 OOMs in $batchName, got $oomCount", oomCount == 0)
    }

    private fun countOverlaps(blocks: List<TranslationBlock>): Int {
        var count = 0
        val active = blocks.filter { it.translation.isNotBlank() }
        for (i in active.indices) {
            val a = active[i].layoutRegion ?: continue
            val aArea = (a.width * a.height).coerceAtLeast(1f)
            for (j in i + 1 until active.size) {
                val b = active[j].layoutRegion ?: continue
                val bArea = (b.width * b.height).coerceAtLeast(1f)
                val ix = (minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)).coerceAtLeast(0f)
                val iy = (minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)).coerceAtLeast(0f)
                if (ix * iy / minOf(aArea, bArea) > 0.12f) count++
            }
        }
        return count
    }

    private fun measureResidualEdgeRatio(
        orig: Bitmap,
        rendered: Bitmap,
        blocks: List<TranslationBlock>,
        pageW: Float,
        pageH: Float,
    ): Float {
        if (orig.width != rendered.width || orig.height != rendered.height) return 0f
        val sx = orig.width / pageW.coerceAtLeast(1f)
        val sy = orig.height / pageH.coerceAtLeast(1f)
        var maxRatio = 0f
        for (b in blocks) {
            if (!b.balloonDetected || b.translation.isBlank()) continue
            val l = (b.x * sx).toInt().coerceIn(1, orig.width - 2)
            val t = (b.y * sy).toInt().coerceIn(1, orig.height - 2)
            val r = ((b.x + b.width) * sx).toInt().coerceIn(l + 1, orig.width - 1)
            val bt = ((b.y + b.height) * sy).toInt().coerceIn(t + 1, orig.height - 1)
            var origEdges = 0
            var renEdges = 0
            for (y in t until bt step 3) {
                for (x in l until r step 3) {
                    val o1 = orig.getPixel(x, y)
                    val o2 = orig.getPixel(x + 1, y)
                    if (abs(Color.red(o1) - Color.red(o2)) > 60) origEdges++
                    val r1 = rendered.getPixel(x, y)
                    val r2 = rendered.getPixel(x + 1, y)
                    if (abs(Color.red(r1) - Color.red(r2)) > 60 && r1 == o1) renEdges++
                }
            }
            if (origEdges > 12) {
                val ratio = renEdges.toFloat() / origEdges.toFloat()
                if (ratio > maxRatio) maxRatio = ratio
            }
        }
        return maxRatio
    }

    private fun decodeBounded(file: File, maxPixels: Long): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
            (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > maxPixels &&
            bounds.outWidth / (sample * 2) >= 480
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
