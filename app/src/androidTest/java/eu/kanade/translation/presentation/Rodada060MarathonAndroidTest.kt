package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.live.LiveReaderTranslator
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.sourceRegion
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Rodada 06.0 (FINAL, SUPREMA & DEFINITIVA) — Full-telemetry Marathon & Multi-Language harness.
 *
 * Modes:
 *   - live              (fastLive=true, Ultra Hybrid online/local)
 *   - offline_prerender (fastLive=false, Ultra Hybrid + real disk WebP pre-render q=92)
 *   - strict_offline    (fastLive=false, strictOffline=true, ML Kit local ONLY, 0 network)
 *
 * Supports safe bounded concurrency (arg `concurrency`, default 2) with full JSONL audit telemetry
 * including `echoSamples` (up to 5 "src -> tr" pairs per page whenever echoes > 0).
 */
@RunWith(AndroidJUnit4::class)
class Rodada060MarathonAndroidTest {

    @Test
    fun runBatch(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val batchName = args.getString("batch") ?: "batch_01"
        val mode = args.getString("mode") ?: "live"
        val strictOffline = mode == "strict_offline" || args.getString("strictOffline")?.equals("true", true) == true
        val offlinePrerender = mode == "offline_prerender"
        val fastLive = mode == "live"
        val targetCode = args.getString("targetLang")?.trim().orEmpty()
        val maxSaveAnomalies = args.getString("maxAnomalies")?.toIntOrNull() ?: 12
        val maxSaveSamples = args.getString("maxSamples")?.toIntOrNull() ?: 6
        val concurrency = (args.getString("concurrency")?.toIntOrNull() ?: 2).coerceIn(1, 4)
        val verifyDiskPrerender = offlinePrerender || strictOffline

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Injekt.get<TranslationPreferences>()
        val translatorManager = Injekt.get<TranslationManager>()

        prefs.ocrEngine().set(OcrEngineType.MEGA_OCR.preferenceValue)
        prefs.translationEngine().set(TextTranslators.MEGA.ordinal)
        prefs.translationStrictOfflineMode().set(strictOffline)
        prefs.onlineTranslationConsentGranted().set(!strictOffline)
        prefs.preRenderDownloadedTranslations().set(true)
        if (offlinePrerender || strictOffline) {
            LiveReaderTranslator.liveTranslateCallsForDownloadedChapters.set(0)
        }

        val batchDir = File("/sdcard/Download/nox_m060_batch/$batchName")
        assertTrue("Missing batch dir: ${batchDir.absolutePath}", batchDir.isDirectory)

        val metaByName = HashMap<String, JSONObject>()
        val metaFile = File(batchDir, "_meta.json")
        if (metaFile.isFile) {
            runCatching {
                val arr = JSONArray(metaFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    metaByName[o.getString("file")] = o
                }
            }
        }

        val images = batchDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("No images found in $batchName", images.isNotEmpty())

        val outDir = File(context.cacheDir, "rodada060_results/$batchName").apply {
            deleteRecursively()
            mkdirs()
        }
        val anomaliesDir = File(outDir, "anomalies").apply { mkdirs() }
        val samplesDir = File(outDir, "samples").apply { mkdirs() }
        val metricsFile = File(outDir, "${batchName}_metrics.jsonl")
        val lines = arrayOfNulls<String>(images.size)

        val mutex = Mutex()
        val semaphore = Semaphore(concurrency)
        var ok = 0; var err = 0; var oom = 0
        var totalBlk = 0; var totalTr = 0; var totalRen = 0; var totalBal = 0
        var totalCtr0 = 0; var totalOv = 0; var totalEcho = 0; var totalTofu = 0
        var totalSys = 0; var totalShout = 0; var totalTilted = 0
        var preRenderedCount = 0
        var savedAnom = 0; var savedSamp = 0
        val latencies = ArrayList<Long>(images.size)
        var peakHeapMb = 0.0
        val worksSeen = HashSet<String>()
        val stride = (images.size / maxSaveSamples.coerceAtLeast(1)).coerceAtLeast(1)

        coroutineScope {
            images.mapIndexed { idx, imgFile ->
                async(Dispatchers.Default) {
                    semaphore.withPermit {
                        val meta = metaByName[imgFile.name]
                        val prefix = imgFile.name.substringBefore('_').lowercase(Locale.ROOT)
                        val langCode = meta?.optString("lang")?.takeIf { it.isNotBlank() }
                            ?: prefix.takeIf { ISO_LANG_REGEX.matches(it) }
                            ?: "en"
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
                                mutex.withLock {
                                    err++
                                    worksSeen += title.lowercase(Locale.ROOT).trim()
                                }
                                row.put("status", "DECODE_NULL")
                            } else {
                                try {
                                    val imgW = page?.imgWidth?.coerceAtLeast(1f) ?: rawBmp.width.toFloat()
                                    val imgH = page?.imgHeight?.coerceAtLeast(1f) ?: rawBmp.height.toFloat()
                                    val sx = rawBmp.width / imgW
                                    val sy = rawBmp.height / imgH
                                    if (page != null && page.blocks.isNotEmpty()) {
                                        TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, imgW, imgH)
                                    }
                                    val rendered = if (page != null && page.blocks.isNotEmpty()) {
                                        TranslatedPageRenderer.renderOntoBitmap(context, rawBmp, page, sx, sy)
                                    } else {
                                        null
                                    }
                                    var diskPreRenderOk = false
                                    if (verifyDiskPrerender) {
                                        val webpTmp = File(outDir, "_tmp_${idx}.webp")
                                        try {
                                            webpTmp.outputStream().use { out ->
                                                @Suppress("DEPRECATION")
                                                val fmt = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                                    Bitmap.CompressFormat.WEBP_LOSSY
                                                } else {
                                                    Bitmap.CompressFormat.WEBP
                                                }
                                                diskPreRenderOk = rawBmp.compress(fmt, 92, out) && webpTmp.length() > 0L
                                            }
                                        } finally {
                                            webpTmp.delete()
                                        }
                                    }

                                    val blocks = page?.blocks.orEmpty()
                                    val bCount = blocks.size
                                    val trCount = blocks.count { it.translation.isNotBlank() }
                                    val renCount = rendered?.blocksRendered ?: 0
                                    val balloons = blocks.count { it.balloonDetected }
                                    val ctr0 = blocks.count { it.balloonDetected && it.contourLeftFractions.isEmpty() }
                                    val ov = countRenderedOverlaps(rendered, blocks)
                                    val echoBlocks = blocks.filter { b -> isRealUntranslatedEcho(b, fromLang, toLang) }
                                    val echoes = echoBlocks.size
                                    val tofu = blocks.count { b ->
                                        if (b.translation.isBlank()) return@count false
                                        val tf = TranslationTypeFonts.typefaceFor(context, b.regionType, TranslationFont.BUBBLE_SANS, b.fontStyle, b.translation, true)
                                        !TranslationScriptHelper.hasAllGlyphs(tf, b.translation)
                                    }
                                    val sysCount = blocks.count { it.regionType == TranslationBlock.REGION_TYPE_SYSTEM }
                                    val shoutCount = blocks.count { it.regionType == TranslationBlock.REGION_TYPE_SHOUT }
                                    val tiltedCount = blocks.count { b ->
                                        val isHudOrSign = b.regionType == TranslationBlock.REGION_TYPE_SYSTEM ||
                                            b.fontStyle == "sistema" ||
                                            (b.regionType == TranslationBlock.REGION_TYPE_CAPTION && !b.balloonDetected) ||
                                            !b.balloonDetected
                                        isHudOrSign && abs(b.angle) in 7f..55f
                                    }
                                    val heapMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)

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
                                        .put("diskPreRenderOk", diskPreRenderOk)
                                        .put("heapMb", String.format(Locale.US, "%.1f", heapMb).toDouble())

                                    if (echoes > 0) {
                                        val es = JSONArray()
                                        echoBlocks.take(5).forEach { eb ->
                                            es.put("${eb.text.trim().replace("\n", " ").take(45)} -> ${eb.translation.trim().replace("\n", " ").take(45)}")
                                        }
                                        row.put("echoSamples", es)
                                    }

                                    val isAnomaly = ctr0 > 0 || ov > 0 || tofu > 0 || echoes > 0
                                    val saveKind = mutex.withLock {
                                        worksSeen += title.lowercase(Locale.ROOT).trim()
                                        if (heapMb > peakHeapMb) peakHeapMb = heapMb
                                        if (diskPreRenderOk) preRenderedCount++
                                        latencies += elapsed
                                        ok++
                                        totalBlk += bCount; totalTr += trCount; totalRen += renCount; totalBal += balloons
                                        totalCtr0 += ctr0; totalOv += ov; totalEcho += echoes; totalTofu += tofu
                                        totalSys += sysCount; totalShout += shoutCount; totalTilted += tiltedCount
                                        when {
                                            isAnomaly && savedAnom < maxSaveAnomalies -> {
                                                savedAnom++
                                                "anomalies"
                                            }
                                            idx % stride == 0 && savedSamp < maxSaveSamples -> {
                                                savedSamp++
                                                "samples"
                                            }
                                            else -> null
                                        }
                                    }
                                    if (saveKind == "anomalies") {
                                        savePng(rawBmp, File(anomaliesDir, "${imgFile.nameWithoutExtension}.png"))
                                        row.put("savedPng", "anomalies/${imgFile.nameWithoutExtension}.png")
                                    } else if (saveKind == "samples") {
                                        savePng(rawBmp, File(samplesDir, "${imgFile.nameWithoutExtension}.png"))
                                        row.put("savedPng", "samples/${imgFile.nameWithoutExtension}.png")
                                    }
                                } finally {
                                    rawBmp.recycle()
                                }
                            }
                        } catch (oomErr: OutOfMemoryError) {
                            mutex.withLock { oom++; err++ }
                            row.put("status", "OOM").put("error", oomErr.message.orEmpty())
                        } catch (t: Throwable) {
                            mutex.withLock { err++ }
                            row.put("status", "ERR").put("error", "${t::class.simpleName}: ${t.message?.take(120)}")
                        }
                        lines[idx] = row.toString()
                    }
                }
            }.awaitAll()
        }

        val sb = StringBuilder(images.size * 260)
        lines.forEach { if (it != null) sb.append(it).append('\n') }
        metricsFile.writeText(sb.toString(), Charsets.UTF_8)

        latencies.sort()
        fun pct(p: Double): Long = if (latencies.isEmpty()) 0L else {
            latencies[((latencies.size - 1) * p).toInt().coerceIn(0, latencies.lastIndex)]
        }
        val denom = totalRen.coerceAtLeast(1).toDouble()
        val blkDenom = totalBlk.coerceAtLeast(1).toDouble()
        val ovPct = totalOv * 100.0 / denom
        val echoPct = totalEcho * 100.0 / blkDenom
        val ctr0Pct = totalCtr0 * 100.0 / totalBal.coerceAtLeast(1).toDouble()
        val tiltPct = totalTilted * 100.0 / blkDenom
        val liveCalls = if (verifyDiskPrerender) LiveReaderTranslator.liveTranslateCallsForDownloadedChapters.get() else 0
        val preHit = if (verifyDiskPrerender) preRenderedCount * 100.0 / ok.coerceAtLeast(1) else 0.0

        val summaryObj = JSONObject()
            .put("batch_id", batchName)
            .put("mode", mode)
            .put("concurrency", concurrency)
            .put("works_count", worksSeen.size)
            .put("chapters_ok", ok)
            .put("err", err)
            .put("oom", oom)
            .put("blocks_detected", totalBlk)
            .put("blocks_translated", totalTr)
            .put("blocks_rendered", totalRen)
            .put("balloons", totalBal)
            .put("ctr0_count", totalCtr0)
            .put("ctr0_pct", String.format(Locale.US, "%.2f", ctr0Pct).toDouble())
            .put("overlap_count", totalOv)
            .put("overlap_pct", String.format(Locale.US, "%.2f", ovPct).toDouble())
            .put("echo_count", totalEcho)
            .put("echo_pct", String.format(Locale.US, "%.2f", echoPct).toDouble())
            .put("tofu_count", totalTofu)
            .put("system_count", totalSys)
            .put("shout_count", totalShout)
            .put("tilted_count", totalTilted)
            .put("tilted_pct", String.format(Locale.US, "%.2f", tiltPct).toDouble())
            .put("p50_ms", pct(0.50))
            .put("p90_ms", pct(0.90))
            .put("p95_ms", pct(0.95))
            .put("max_ms", latencies.lastOrNull() ?: 0L)
            .put("peak_heap_mb", String.format(Locale.US, "%.1f", peakHeapMb).toDouble())
            .put("live_calls_on_downloaded", liveCalls)
            .put("pre_render_hit_rate", String.format(Locale.US, "%.1f", preHit).toDouble())
        File(outDir, "${batchName}_summary.json").writeText(summaryObj.toString(2), Charsets.UTF_8)

        Log.i(
            "Rodada060Marathon",
            String.format(
                Locale.US,
                "BATCH_DONE batch=%s mode=%s c=%d ok=%d err=%d oom=%d blk=%d tr=%d ren=%d bal=%d ctr0=%d(%.2f%%) ov=%d(%.2f%%) echo=%d(%.2f%%) tofu=%d sys=%d shout=%d tilt=%d(%.2f%%) p50=%d p90=%d p95=%d max=%d heap=%.1f liveDl=%d pre=%.1f%%",
                batchName, mode, concurrency, ok, err, oom, totalBlk, totalTr, totalRen, totalBal,
                totalCtr0, ctr0Pct, totalOv, ovPct, totalEcho, echoPct, totalTofu,
                totalSys, totalShout, totalTilted, tiltPct,
                pct(0.50), pct(0.90), pct(0.95), latencies.lastOrNull() ?: 0L, peakHeapMb,
                liveCalls, preHit,
            ),
        )
        assertTrue("Expected zero OOM in $batchName", oom == 0)
    }

    private fun isRealUntranslatedEcho(
        block: TranslationBlock,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Boolean {
        val tr = block.translation.trim()
        val src = block.text.trim()
        if (tr.isBlank() || src.length < 4) return false
        if (fromLang.code.equals(toLang.code, ignoreCase = true)) return false
        if (TranslationRecoveryPolicy.isWatermarkOrCredit(src)) return false
        if (!tr.equals(src, ignoreCase = true)) return false

        val letters = src.filter(Char::isLetter)
        if (letters.length < 4) return false
        if (src.count(Char::isDigit) * 2 >= src.length) return false

        val cleanLower = src.lowercase(Locale.ROOT).trimEnd('!', '?', '.', '~', '…', ',', ':', ';').trim()
        if (cleanLower in UNIVERSAL_INVARIANTS) return false

        // STRICT rule for ALL non-Latin target scripts (el, hi, th, ta, te, he, bn, mr, ar, ru, uk, ja, ko, zh, zh-TW):
        // ANY identical untranslated source echo >= 4 letters is ALWAYS counted!
        val targetCode = toLang.code.lowercase(Locale.ROOT)
        if (targetCode in NON_LATIN_TARGETS) {
            return true
        }

        // For Latin <-> Latin pairs (e.g. en -> pt), avoid false positives on pure cognates,
        // manga loanwords, URLs/brands, and proper character/place names (1-3 words, no English grammar words).
        val tokens = cleanLower.split(Regex("""[\s\-/]+""")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return false
        if (tokens.all { it in UNIVERSAL_INVARIANTS || it in EN_PT_COGNATES_AND_LOANWORDS }) return false

        val hasEnglishDialogueSignal = src.contains('?') || src.contains('\'') || src.contains('’') ||
            tokens.any { it in COMMON_ENGLISH_DIALOGUE_WORDS }
        if (hasEnglishDialogueSignal) return true

        // Multi-word (4+ words) untranslated Latin text is very likely real dialogue/narration
        if (tokens.size >= 4) return true

        // Pure 1-3 word capitalized/all-caps name without common English words or sentence punct (e.g. TANJIRO KAMADO)
        val rawTokens = src.trimEnd('!', '.', '…', ',', ':').split(Regex("""\s+""")).filter { it.isNotBlank() }
        val looksLikeProperName = rawTokens.size in 1..3 &&
            rawTokens.all { t -> t.all { it.isLetter() || it == '-' || it == '.' } && t.first().isUpperCase() }
        if (looksLikeProperName && !src.endsWith('.')) return false

        return src.length >= 10
    }

    private fun countRenderedOverlaps(
        rendered: TranslatedPageRenderer.RenderResult?,
        @Suppress("UNUSED_PARAMETER") blocks: List<TranslationBlock>,
    ): Int {
        val rects = rendered?.blockMetrics
            ?.filter { it.rendered && it.textBounds.width() > 2f && it.textBounds.height() > 2f }
            ?.map { it.textBounds }
            ?: return 0
        if (rects.size < 2) return 0
        var count = 0
        for (i in rects.indices) {
            val a = rects[i]
            for (j in i + 1 until rects.size) {
                val b = rects[j]
                val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
                val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                if (w > 2f && h > 2f) {
                    val inter = w * h
                    val minArea = minOf(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1f)
                    if (inter / minArea >= 0.25f) count++
                }
            }
        }
        return count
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

    private companion object {
        val ISO_LANG_REGEX = Regex("^[a-z]{2}(?:-[a-z]{2})?$")
        val NON_LATIN_TARGETS = setOf(
            "el", "hi", "th", "ta", "te", "he", "bn", "mr", "ne",
            "ar", "fa", "ur", "ru", "uk", "bg", "sr",
            "ja", "ko", "zh", "zh-cn", "zh-tw",
        )
        val UNIVERSAL_INVARIANTS = setOf(
            "ok", "okay", "sfx", "hmm", "hmmm", "hmpf", "hmph", "aha", "haha", "hehe", "hihi",
            "boom", "bang", "pow", "zap", "zzzt", "bzz", "thud", "slam", "crash", "clang",
            "shing", "whoosh", "swoosh", "slash", "stab", "snap", "crack", "drip", "tick", "tock",
            "hp", "mp", "sp", "xp", "lv", "lvl", "str", "agi", "vit", "int", "dex", "luk",
            "tl", "pr", "cl", "rd", "ts", "qc", "ed", "raw",
        )
        val EN_PT_COGNATES_AND_LOANWORDS = setOf(
            "normal", "total", "final", "local", "hotel", "metal", "digital", "animal",
            "general", "capital", "principal", "popular", "regular", "brutal", "fatal",
            "legal", "moral", "real", "ideal", "social", "central", "global", "mental",
            "vital", "drama", "trauma", "aura", "mana", "crime", "chakra", "sensei", "senpai",
            "shinigami", "katana", "ninja", "samurai", "ramen", "manga", "anime", "boss",
            "rank", "status", "skill", "combo", "panzer", "original", "natural", "cultural",
            "festival", "hospital", "material", "mineral", "personal", "potential", "rival",
            "signal", "special", "survival", "terrible", "virtual", "visual", "simple",
            "double", "triple", "extra", "ultra", "super", "hyper", "mega", "giga",
            "alpha", "beta", "omega", "zero", "solo", "duo", "trio", "quartet", "club",
            "team", "clan", "corps", "squad", "unit", "mode", "phase", "stage", "level",
            "grade", "class", "type", "form", "style", "soul", "system", "item", "quest",
            "guild", "party", "pvp", "pve", "npc", "rpg", "mmo", "vip", "ceo", "dna", "gps",
            "usb", "pdf", "png", "jpg", "gif", "http", "https", "www", "com", "net", "org",
            "discord", "patreon", "twitter", "reddit", "youtube", "instagram", "tiktok",
            "paypal", "ko-fi",
        )
        val COMMON_ENGLISH_DIALOGUE_WORDS = setOf(
            "the", "you", "your", "are", "was", "were", "have", "has", "had", "will", "would",
            "could", "should", "can", "cant", "dont", "didnt", "isnt", "arent", "wasnt", "werent",
            "wait", "stop", "help", "what", "sorry", "thanks", "hello", "never", "always", "please",
            "because", "enough", "before", "after", "again", "maybe", "really", "listen", "forget",
            "believe", "promise", "perfect", "stupid", "idiot", "bastard", "monster", "kill", "die",
            "run", "hide", "fight", "attack", "escape", "hurry", "look", "quiet", "shut", "hold",
            "come", "leave", "stay", "dead", "alive", "scared", "afraid", "happy", "angry", "wrong",
            "right", "truth", "secret", "power", "magic", "sword", "king", "queen", "prince",
            "princess", "demon", "dragon", "human", "world", "school", "friend", "family", "mother",
            "father", "brother", "sister", "teacher", "master", "captain", "doctor", "soldier",
            "knight", "hunter", "chapter", "episode", "prologue", "epilogue", "continues", "credits",
        )
    }
}
