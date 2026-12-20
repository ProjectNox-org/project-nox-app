package eu.kanade.translation.recognizer

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Adaptive offline OCR router:
 * - Routes EN/PT/ES/JA/ZH to bundled PP-OCRv6 Small.
 * - Routes Korean to optional PaddleOCR Korean PP-OCRv5 Mobile Rec (~13.4 MB Apache-2.0)
 *   when installed, or transparently to ML Kit Hangul otherwise.
 * - Performs surgical low-confidence crop rescue via Manga-OCR Mobile (JA when installed)
 *   without paying multi-engine latency on clean blocks or calling online APIs.
 * - Falls back to ML Kit when primary engine fails or yields 0 blocks on an image.
 */
class SmartOcrEngine(
    context: Context,
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences = Injekt.get(),
) : OcrEngine {
    override val type = OcrEngineType.AUTO_SMART
    private val appContext = context.applicationContext
    private var delegate: OcrEngine? = null
    private var mangaOcrRescue: MangaOcrMobileEngine? = null
    private var mlKitRescue: MlKitOcrEngine? = null
    private var pagesSinceMangaRescue = 0
    private var pagesSinceMlRescue = 0
    private var paddleUnavailable = false
    private var mangaRescueUnavailable = false

    private fun isLowMemoryProfile(): Boolean {
        val profile = preferences.ocrPerformanceProfile().get()
        if (profile == 1) return true
        if (profile == 2) return false
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val totalMb = info.totalMem / (1024L * 1024L)
        return am.isLowRamDevice || totalMb in 1..1536
    }

    private fun isMemoryTightNow(): Boolean {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        val totalMb = info.totalMem / (1024L * 1024L)
        return info.lowMemory || availMb < 450L || (totalMb in 1..2048L && availMb < 750L)
    }

    private fun rescueIdleLimit(): Int {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return RESCUE_IDLE_PAGES
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        return if (!info.lowMemory && availMb >= 800L) RESCUE_IDLE_PAGES else 1
    }

    private fun resolveDelegateType(): OcrEngineType {
        if (isLowMemoryProfile() || paddleUnavailable) {
            return OcrEngineType.ML_KIT
        }
        return when (language) {
            TextRecognizerLanguage.JAPANESE,
            TextRecognizerLanguage.CHINESE,
            TextRecognizerLanguage.ENGLISH,
            -> OcrEngineType.PADDLE_OCR
            TextRecognizerLanguage.KOREAN -> if (OcrModelManager.isKoreanPaddlePackInstalled(appContext)) {
                OcrEngineType.PADDLE_OCR
            } else {
                OcrEngineType.ML_KIT
            }
            // All non-English Latin languages route directly to ML Kit Latin to preserve accents & diacritics.
            else -> OcrEngineType.ML_KIT
        }
    }

    override suspend fun recognize(image: OcrImage): OcrPage {
        val targetType = resolveDelegateType()
        val desiredDetLimit = 960
        val active = delegate?.takeIf { it.type == targetType && it.language == language }
            ?: run {
                delegate?.release()
                when (targetType) {
                    OcrEngineType.PADDLE_OCR -> PaddleOcrEngine(appContext, language, detLimitSideLen = desiredDetLimit)
                    else -> MlKitOcrEngine(appContext, language)
                }.also { delegate = it }
            }

        val primaryPage = try {
            active.recognize(image)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            if (active.type == OcrEngineType.ML_KIT) throw error
            logcat(LogPriority.WARN, error) {
                "[NoxOCR][AutoSmart] ${active.type} failed (${error::class.simpleName}); falling back to ML_KIT"
            }
            active.release()
            delegate = null
            paddleUnavailable = true
            val fallback = (mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it })
            return fallback.recognize(image)
        }

        // Empty detection fallback: check ML Kit only if primary PaddleOCR returned 0 blocks.
        if (active.type == OcrEngineType.PADDLE_OCR && primaryPage.blocks.isEmpty()) {
            val fallback = runCatching {
                (mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }).recognize(image)
            }.getOrNull()
            if (fallback != null && fallback.blocks.isNotEmpty()) {
                return fallback.copy(
                    metrics = primaryPage.metrics?.let { m ->
                        m.copy(
                            ocrTimeMs = m.ocrTimeMs + (fallback.metrics?.ocrTimeMs ?: 0L),
                            totalTimeMs = m.totalTimeMs + (fallback.metrics?.totalTimeMs ?: 0L),
                        )
                    } ?: fallback.metrics,
                )
            }
        }

        // Adaptive Latin rescue: ML Kit Latin excels on vintage hand-lettered / dense English comic pages
        // when PaddleOCR emits low-confidence or fragmented uppercase tokens (zero silent online fallback).
        if (active.type == OcrEngineType.PADDLE_OCR &&
            language == TextRecognizerLanguage.ENGLISH &&
            !isLowMemoryProfile() &&
            !isMemoryTightNow() &&
            needsEnglishMlKitRescue(primaryPage)
        ) {
            pagesSinceMlRescue = 0
            val rescuedPage = rescueEnglishWithMlKit(image, primaryPage)
            if (isMemoryTightNow()) {
                mlKitRescue?.release()
                mlKitRescue = null
                pagesSinceMlRescue = 0
            }
            if (rescuedPage !== primaryPage) return rescuedPage
        } else if (mlKitRescue != null) {
            pagesSinceMlRescue++
            if (pagesSinceMlRescue >= rescueIdleLimit() || isMemoryTightNow()) {
                mlKitRescue?.release()
                mlKitRescue = null
                pagesSinceMlRescue = 0
            }
        }

        // Surgical crop-level rescue for low-confidence Japanese blocks when Manga-OCR Mobile is installed.
        if (language == TextRecognizerLanguage.JAPANESE &&
            !isLowMemoryProfile() &&
            !mangaRescueUnavailable &&
            OcrModelManager.isMangaOcrPackInstalled(appContext) &&
            primaryPage.blocks.any { (it.confidence ?: 1f) < RESCUE_CONFIDENCE_THRESHOLD }
        ) {
            pagesSinceMangaRescue = 0
            val updated = try {
                rescueJapaneseLowConfidenceBlocks(image, primaryPage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mangaRescueUnavailable = true
                mangaOcrRescue?.release()
                mangaOcrRescue = null
                primaryPage
            }
            if (isMemoryTightNow()) {
                mangaOcrRescue?.release()
                mangaOcrRescue = null
            }
            if (updated !== primaryPage) return updated
        } else if (mangaOcrRescue != null) {
            pagesSinceMangaRescue++
            if (pagesSinceMangaRescue >= rescueIdleLimit() || isMemoryTightNow()) {
                mangaOcrRescue?.release()
                mangaOcrRescue = null
                pagesSinceMangaRescue = 0
            }
        }

        return primaryPage
    }

    private fun needsEnglishMlKitRescue(page: OcrPage): Boolean {
        if (page.blocks.isEmpty()) return false
        val lowConfCount = page.blocks.count { (it.confidence ?: 1f) < ENGLISH_BLOCK_RESCUE_CONF }
        if (lowConfCount < 3) return false
        val lowConfPct = (lowConfCount * 100) / page.blocks.size.coerceAtLeast(1)
        val meanConf = page.blocks.mapNotNull { it.confidence?.toDouble() }.takeIf { it.isNotEmpty() }?.average() ?: 1.0
        return lowConfPct >= 35 || meanConf < ENGLISH_PAGE_RESCUE_MEAN_CONF
    }

    private suspend fun rescueEnglishWithMlKit(image: OcrImage, paddlePage: OcrPage): OcrPage {
        val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, TextRecognizerLanguage.ENGLISH).also { mlKitRescue = it }
        val mlPage = runCatching { mlKit.recognize(image) }.getOrNull() ?: return paddlePage
        if (mlPage.blocks.isEmpty()) return paddlePage

        // Preserve every high-confidence Paddle block intact; only replace low-confidence Paddle lines
        // with comparably sized overlapping ML Kit lines (avoiding multi-balloon merges), plus any missed ML Kit lines.
        val out = ArrayList<OcrTextBlock>(paddlePage.blocks.size + mlPage.blocks.size)
        val consumedMl = BooleanArray(mlPage.blocks.size)
        val strongPaddleIndices = HashSet<Int>()

        for ((idx, pb) in paddlePage.blocks.withIndex()) {
            if ((pb.confidence ?: 0f) >= PADDLE_HIGH_CONF_KEEP) {
                strongPaddleIndices += idx
                out += pb
                for (mIdx in mlPage.blocks.indices) {
                    val mb = mlPage.blocks[mIdx]
                    if (intersects(mb.x, mb.y, mb.width, mb.height, pb.x, pb.y, pb.width, pb.height)) {
                        consumedMl[mIdx] = true
                    }
                }
            }
        }

        for ((idx, pb) in paddlePage.blocks.withIndex()) {
            if (idx in strongPaddleIndices) continue
            val pbArea = (pb.width * pb.height).coerceAtLeast(1f)
            val bestMlIdx = mlPage.blocks.indices.firstOrNull { mIdx ->
                if (consumedMl[mIdx]) return@firstOrNull false
                val mb = mlPage.blocks[mIdx]
                if (!mb.text.any(Char::isLetterOrDigit)) return@firstOrNull false
                if (!intersects(mb.x, mb.y, mb.width, mb.height, pb.x, pb.y, pb.width, pb.height)) return@firstOrNull false
                val mbArea = (mb.width * mb.height).coerceAtLeast(1f)
                val areaRatio = mbArea / pbArea
                areaRatio in 0.25f..3.5f
            }
            if (bestMlIdx != null) {
                consumedMl[bestMlIdx] = true
                out += mlPage.blocks[bestMlIdx]
            } else {
                out += pb
            }
        }

        for (mIdx in mlPage.blocks.indices) {
            if (consumedMl[mIdx]) continue
            val mb = mlPage.blocks[mIdx]
            if (!mb.text.any(Char::isLetterOrDigit)) continue
            val overlapsAnyPaddle = paddlePage.blocks.any { pb ->
                intersects(mb.x, mb.y, mb.width, mb.height, pb.x, pb.y, pb.width, pb.height)
            }
            if (!overlapsAnyPaddle) {
                out += mb
            }
        }

        return paddlePage.copy(
            blocks = out,
            metrics = paddlePage.metrics?.let { m ->
                m.copy(
                    ocrTimeMs = m.ocrTimeMs + (mlPage.metrics?.ocrTimeMs ?: 0L),
                    totalTimeMs = m.totalTimeMs + (mlPage.metrics?.totalTimeMs ?: 0L),
                )
            } ?: mlPage.metrics,
        )
    }

    private fun intersects(x1: Float, y1: Float, w1: Float, h1: Float, x2: Float, y2: Float, w2: Float, h2: Float): Boolean {
        return x1 < x2 + w2 && x1 + w1 > x2 && y1 < y2 + h2 && y1 + h1 > y2
    }

    suspend fun releaseRescueEngines() {
        mangaOcrRescue?.release()
        mangaOcrRescue = null
        mlKitRescue?.release()
        mlKitRescue = null
        pagesSinceMangaRescue = 0
    }

    override suspend fun releaseRescueCaches() {
        releaseRescueEngines()
    }

    private suspend fun rescueJapaneseLowConfidenceBlocks(image: OcrImage, page: OcrPage): OcrPage {
        val candidateIndices = page.blocks.withIndex()
            .filter { (_, b) -> (b.confidence ?: 1f) < RESCUE_CONFIDENCE_THRESHOLD }
            .sortedBy { it.value.confidence ?: 1f }
            .take(MAX_RESCUE_BLOCKS_PER_PAGE)
            .map { it.index }
            .toSet()
        if (candidateIndices.isEmpty()) return page

        val regionDecoder = runCatching {
            image.openInputStream().use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(input)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(input, false)
                }
            }
        }.getOrNull()
        val fullBitmap = if (regionDecoder == null) {
            runCatching {
                image.openInputStream().use { BitmapFactory.decodeStream(it) }
            }.getOrNull() ?: return page
        } else {
            null
        }
        val imgWidth = regionDecoder?.width ?: fullBitmap!!.width
        val imgHeight = regionDecoder?.height ?: fullBitmap!!.height

        return try {
            val specialist = mangaOcrRescue ?: MangaOcrMobileEngine(appContext).also { mangaOcrRescue = it }
            val nextBlocks = page.blocks.toMutableList()
            var changed = false
            for (idx in candidateIndices) {
                val b = nextBlocks[idx]
                val pad = maxOf(6, (maxOf(b.symbolWidth, b.symbolHeight) * 0.45f).toInt())
                val left = (b.x.toInt() - pad).coerceIn(0, (imgWidth - 2).coerceAtLeast(0))
                val top = (b.y.toInt() - pad).coerceIn(0, (imgHeight - 2).coerceAtLeast(0))
                val right = ((b.x + b.width).toInt() + pad).coerceIn(left + 1, imgWidth)
                val bottom = ((b.y + b.height).toInt() + pad).coerceIn(top + 1, imgHeight)
                if (right - left < 8 || bottom - top < 8) continue
                val crop = if (regionDecoder != null) {
                    runCatching { regionDecoder.decodeRegion(Rect(left, top, right, bottom), null) }.getOrNull()
                        ?: continue
                } else {
                    Bitmap.createBitmap(fullBitmap!!, left, top, right - left, bottom - top)
                }
                try {
                    val rescued = specialist.recognizeCrop(crop)
                    if (!rescued.isNullOrBlank() && containsJapaneseScript(rescued)) {
                        nextBlocks[idx] = b.copy(text = rescued, confidence = 0.90f)
                        changed = true
                    }
                } finally {
                    if (crop !== fullBitmap) crop.recycle()
                }
            }
            if (changed) page.copy(blocks = nextBlocks) else page
        } finally {
            regionDecoder?.recycle()
            fullBitmap?.recycle()
        }
    }

    private fun containsJapaneseScript(text: String): Boolean = text.any { ch ->
        ch in '\u3040'..'\u309F' || // Hiragana
            ch in '\u30A0'..'\u30FF' || // Katakana
            ch in '\u4E00'..'\u9FFF' // CJK
    }

    override suspend fun release() {
        delegate?.release()
        delegate = null
        mangaOcrRescue?.release()
        mangaOcrRescue = null
        mlKitRescue?.release()
        mlKitRescue = null
    }

    companion object {
        private const val RESCUE_CONFIDENCE_THRESHOLD = 0.72f
        private const val ENGLISH_BLOCK_RESCUE_CONF = 0.65f
        private const val ENGLISH_PAGE_RESCUE_MEAN_CONF = 0.72
        private const val PADDLE_HIGH_CONF_KEEP = 0.75f
        private const val MAX_RESCUE_BLOCKS_PER_PAGE = 4
        private const val RESCUE_IDLE_PAGES = 6

        fun isArm64Device(): Boolean = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS
    }
}
