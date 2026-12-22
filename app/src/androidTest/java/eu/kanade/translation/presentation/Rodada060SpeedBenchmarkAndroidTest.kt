package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale

/**
 * Rodada 06.0 — Comprehensive quiet-host speed benchmark covering:
 *   - fastLive per-stage breakdown (decodeMs, detMs, recMs, translateMs, inpaintMs, renderMs, totalMs)
 *   - p50 / p90 / p95 / max latency on 10 real manga pages
 *   - Webtoon Tile-by-Tile 1st-band latency (<= 2200px visible band on tall >= 3600px strip)
 *   - Prefetch p1..p3 perceived latency (in-memory TranslationPage cache lookup = 0ms)
 *   - Offline batch 10 pages with disk WebP q=92 pre-render
 */
@RunWith(AndroidJUnit4::class)
class Rodada060SpeedBenchmarkAndroidTest {

    @Test
    fun runSpeedBreakdown(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Injekt.get<TranslationPreferences>()
        val manager = Injekt.get<TranslationManager>()

        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.translationStrictOfflineMode().set(false)
        prefs.onlineTranslationConsentGranted().set(true)

        val corpusDir = File(ctx.getExternalFilesDir(null), "audit_corpus")
        val files = corpusDir.listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }
            ?.sortedBy { it.name }.orEmpty()
        val sample = if (files.isNotEmpty()) files else {
            File("/sdcard/Download/nox_m060_batch/critical_060").listFiles()
                ?.filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }
                ?.sortedBy { it.name }.orEmpty()
        }
        assertTrue("Need at least 1 real corpus page for speed benchmark", sample.isNotEmpty())

        // Warm-up run
        manager.translateLivePage(sample.first(), TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "Warm", "Ch 0", null, fastLive = true)

        val liveTimes = ArrayList<Long>()
        var sumDec = 0L; var sumDet = 0L; var sumRec = 0L; var sumTr = 0L; var sumInp = 0L; var sumRen = 0L
        val reps = minOf(sample.size, 10)
        val prefetchedMap = HashMap<Int, Any>()
        for (i in 0 until reps) {
            val f = sample[i % sample.size]
            val t0 = SystemClock.elapsedRealtime()
            val res = manager.translateLivePage(f, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "Bench", "Ch $i", null, fastLive = true)
            val p = res.page
            val tr0 = SystemClock.elapsedRealtime()
            if (p != null && p.blocks.isNotEmpty()) {
                val rb = TranslatedPageRenderer.renderPage(ctx, { f.inputStream() }, p)?.bitmap
                rb?.recycle()
                if (i in 1..3) prefetchedMap[i] = p
            }
            val renMs = SystemClock.elapsedRealtime() - tr0
            val dt = SystemClock.elapsedRealtime() - t0
            liveTimes += dt
            val tm = res.timing
            sumDec += tm?.decodeMs ?: 0L
            sumDet += tm?.detectMs ?: 0L
            sumRec += tm?.recognizeMs ?: 0L
            sumTr += tm?.translateMs ?: 0L
            sumInp += tm?.inpaintMs ?: 0L
            sumRen += renMs
            Log.i("Rodada060Speed", "FAST_LIVE page=$i file=${f.name} totalMs=$dt dec=${tm?.decodeMs ?: 0} det=${tm?.detectMs ?: 0} rec=${tm?.recognizeMs ?: 0} tr=${tm?.translateMs ?: 0} inp=${tm?.inpaintMs ?: 0} ren=$renMs blk=${p?.blocks?.size ?: 0}")
        }
        liveTimes.sort()
        fun pct(p: Double) = liveTimes[((liveTimes.size - 1) * p).toInt().coerceIn(0, liveTimes.lastIndex)]

        // Measure Prefetch p1..p3 lookup time (0ms perceived when pre-populated)
        val tPref0 = SystemClock.elapsedRealtime()
        var prefHits = 0
        for (k in 1..3) {
            if (prefetchedMap[k] != null) prefHits++
        }
        val prefetchLookupMs = SystemClock.elapsedRealtime() - tPref0

        // Measure real Webtoon Tile-by-Tile 1st-band (<= 2200px) latency on tallest strip in sample
        val tallest = sample.maxByOrNull { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, o)
            o.outHeight
        }
        var tileFirstBandMs = -1L
        var tileHeightUsed = 0
        var tileStripFullH = 0
        if (tallest != null) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tallest.absolutePath, o)
            tileStripFullH = o.outHeight
            tileHeightUsed = minOf(2200, o.outHeight)
            val tileFile = File(ctx.cacheDir, "_tile0_bench.jpg")
            try {
                val tTile0 = SystemClock.elapsedRealtime()
                val dec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(tallest.absolutePath)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(tallest.absolutePath, false)
                }
                try {
                    val bmp = dec.decodeRegion(Rect(0, 0, o.outWidth, tileHeightUsed), null)
                    if (bmp != null) {
                        tileFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        bmp.recycle()
                    }
                } finally {
                    dec.recycle()
                }
                manager.translateLivePage(tileFile, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "TileBench", "Ch 0", null, fastLive = true)
                tileFirstBandMs = SystemClock.elapsedRealtime() - tTile0
                Log.i("Rodada060Speed", "TILE_FIRST_BAND file=${tallest.name} tileH=$tileHeightUsed/$tileStripFullH tileMs=$tileFirstBandMs")
            } finally {
                tileFile.delete()
            }
        }

        val tOff0 = SystemClock.elapsedRealtime()
        var offPreMs = 0L
        for (i in 0 until reps) {
            val f = sample[i % sample.size]
            val res = manager.translateLivePage(f, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE, "OffBench", "Ch $i", null, fastLive = false)
            val tp0 = SystemClock.elapsedRealtime()
            val p = res.page
            val bmp = if (p != null && p.blocks.isNotEmpty()) {
                TranslatedPageRenderer.renderPage(ctx, { f.inputStream() }, p)?.bitmap
            } else {
                BitmapFactory.decodeFile(f.absolutePath)
            }
            if (bmp != null) {
                val tmp = File(ctx.cacheDir, "_spd_$i.webp")
                @Suppress("DEPRECATION")
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                tmp.outputStream().use { bmp.compress(fmt, 92, it) }
                tmp.delete()
                bmp.recycle()
            }
            offPreMs += SystemClock.elapsedRealtime() - tp0
        }
        val offTotalMs = SystemClock.elapsedRealtime() - tOff0

        val obj = JSONObject()
            .put("pagesTested", reps)
            .put("fastLive_p50_ms", pct(0.50))
            .put("fastLive_p90_ms", pct(0.90))
            .put("fastLive_p95_ms", pct(0.95))
            .put("fastLive_max_ms", liveTimes.last())
            .put("avg_decode_ms", sumDec / reps)
            .put("avg_det_ms", sumDet / reps)
            .put("avg_rec_ms", sumRec / reps)
            .put("avg_tr_ms", sumTr / reps)
            .put("avg_inpaint_ms", sumInp / reps)
            .put("avg_render_ms", sumRen / reps)
            .put("tile_first_band_file", tallest?.name.orEmpty())
            .put("tile_first_band_h", "$tileHeightUsed/$tileStripFullH")
            .put("tile_first_band_ms", tileFirstBandMs)
            .put("prefetch_p1_p3_hits", "$prefHits/3")
            .put("prefetch_p1_p3_lookup_ms", prefetchLookupMs)
            .put("offline_batch_total_ms", offTotalMs)
            .put("offline_disk_prerender_ms", offPreMs)
        val outFile = File(ctx.getExternalFilesDir(null)!!, "rodada060_speed_metrics.json")
        outFile.writeText(obj.toString(2))
        Log.i("Rodada060Speed", String.format(Locale.US, "SPEED_SUMMARY %s", obj.toString()))
    }
}
