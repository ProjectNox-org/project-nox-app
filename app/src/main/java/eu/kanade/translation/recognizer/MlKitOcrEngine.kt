package eu.kanade.translation.recognizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import java.text.Normalizer
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

class MlKitOcrEngine(
    context: Context,
    override val language: TextRecognizerLanguage,
) : OcrEngine {
    override val type = OcrEngineType.ML_KIT

    private val appContext = context.applicationContext
    private val initializationStart = System.nanoTime()
    private val recognizer = TextRecognition.getClient(
        when (language) {
            TextRecognizerLanguage.ENGLISH, TextRecognizerLanguage.PORTUGUESE, TextRecognizerLanguage.SPANISH -> TextRecognizerOptions.DEFAULT_OPTIONS
            TextRecognizerLanguage.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
            TextRecognizerLanguage.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
            TextRecognizerLanguage.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
        },
    )
    private val initializationTimeMs = elapsedMs(initializationStart)
    private var initializationReported = false

    override suspend fun recognize(image: OcrImage): OcrPage = withContext(Dispatchers.IO) {
        val pageStart = System.nanoTime()
        try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching {
                image.openInputStream().use { BitmapFactory.decodeStream(it, null, boundsOptions) }
            }
            val probedW = boundsOptions.outWidth
            val probedH = boundsOptions.outHeight
            val blankRows = if (probedW > 0 && probedH > probedW * 2) {
                BlankRowSampler.measure({ image.openInputStream() }, probedW, probedH)
            } else {
                null
            }
            val tiles = if (probedW > 0 && probedH > 0) {
                PaddleWebtoonTiler.planTiles(
                    imageWidth = probedW,
                    imageHeight = probedH,
                    detLimitSideLen = MLKIT_TILE_MAX_SIDE,
                    targetMinDetWidth = MLKIT_MIN_TILE_WIDTH,
                    blankRows = blankRows,
                )
            } else {
                emptyList()
            }

            if (tiles.size > 1) {
                val tiledResult = recognizeTiledWebtoon(image, probedW, probedH, tiles, pageStart)
                if (tiledResult != null) {
                    return@withContext tiledResult
                }
            }

            val (inputImage, ownedBitmap, upscale) = loadSinglePageInput(image, probedW)
            val ocrStart = System.nanoTime()
            val result = try {
                recognizer.process(inputImage).await()
            } finally {
                ownedBitmap?.recycle()
            }
            val ocrTimeMs = elapsedMs(ocrStart)
            val rawExtracted = extractBlocks(result, offsetY = 0f)
            val blocks = if (upscale > 1.01f) {
                rawExtracted.map { scaleBlock(it, 1f / upscale, 1f / upscale) }
            } else {
                rawExtracted
            }
            val origW = if (probedW > 0) probedW else (inputImage.width / upscale).toInt().coerceAtLeast(1)
            val origH = if (probedH > 0) probedH else (inputImage.height / upscale).toInt().coerceAtLeast(1)
            val reportedInitializationMs = consumeInitializationTimeMs()
            val totalTimeMs = elapsedMs(pageStart)
            logcat(LogPriority.INFO) {
                "OCR page engine=ML_KIT tiles=1 initMs=$reportedInitializationMs ocrMs=$ocrTimeMs " +
                    "totalMs=$totalTimeMs blocks=${blocks.size}"
            }
            OcrPage(
                width = origW,
                height = origH,
                blocks = blocks,
                metrics = OcrPerformanceMetrics(
                    initializationTimeMs = reportedInitializationMs,
                    ocrTimeMs = ocrTimeMs,
                    totalTimeMs = totalTimeMs,
                ),
            )
        } catch (error: Throwable) {
            logcat(LogPriority.ERROR, error) {
                "OCR failure engine=ML_KIT totalMs=${elapsedMs(pageStart)} error=${error::class.simpleName}"
            }
            throw error
        }
    }

    private fun loadSinglePageInput(image: OcrImage, probedW: Int): Triple<InputImage, Bitmap?, Float> {
        val upscale = if (probedW in 120..759) (960f / probedW).coerceIn(1.25f, 2.0f) else 1f
        if (upscale <= 1.01f) {
            val scheme = image.uri.scheme?.lowercase()
            if (scheme == "file" || scheme == "content") {
                val fromPath = runCatching { InputImage.fromFilePath(appContext, image.uri) }.getOrNull()
                if (fromPath != null) return Triple(fromPath, null, 1f)
            }
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = image.openInputStream().use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IllegalStateException("Unable to decode OCR image stream for ${image.uri}")
        if (upscale > 1.01f) {
            val scaledW = (bmp.width * upscale).toInt().coerceAtLeast(bmp.width + 1)
            val scaledH = (bmp.height * upscale).toInt().coerceAtLeast(bmp.height + 1)
            val scaled = Bitmap.createScaledBitmap(bmp, scaledW, scaledH, true)
            if (scaled !== bmp) bmp.recycle()
            return Triple(InputImage.fromBitmap(scaled, 0), scaled, upscale)
        }
        return Triple(InputImage.fromBitmap(bmp, 0), bmp, 1f)
    }

    private suspend fun recognizeTiledWebtoon(
        image: OcrImage,
        pageWidth: Int,
        pageHeight: Int,
        tiles: List<PaddleWebtoonTiler.TileWindow>,
        pageStart: Long,
    ): OcrPage? {
        val rawBlocks = ArrayList<OcrTextBlock>()
        var ocrTimeMs = 0L
        val decodeOpts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        var decodedAny = image.openInputStream().use { stream ->
            val decoder = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(stream)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(stream, false)
                }
            }.getOrNull() ?: return@use false

            try {
                val decoderWidth = decoder.width
                val decoderHeight = decoder.height
                if (decoderWidth <= 0 || decoderHeight <= 0) return@use false
                for ((index, tile) in tiles.withIndex()) {
                    val safeTop = tile.top.coerceIn(0, decoderHeight - 1)
                    val safeBottom = tile.bottom.coerceIn(safeTop + 1, decoderHeight)
                    val safeRight = pageWidth.coerceIn(1, decoderWidth)
                    val tileBitmap = runCatching {
                        decoder.decodeRegion(Rect(0, safeTop, safeRight, safeBottom), decodeOpts)
                    }.getOrNull() ?: continue
                    val upscale = if (pageWidth in 120..759) (960f / pageWidth).coerceIn(1.25f, 2.0f) else 1f
                    val ocrBitmap = if (upscale > 1.01f) {
                        Bitmap.createScaledBitmap(
                            tileBitmap,
                            (tileBitmap.width * upscale).toInt().coerceAtLeast(tileBitmap.width + 1),
                            (tileBitmap.height * upscale).toInt().coerceAtLeast(tileBitmap.height + 1),
                            true,
                        ).also { if (it !== tileBitmap) tileBitmap.recycle() }
                    } else {
                        tileBitmap
                    }
                    val prevTile = tiles.getOrNull(index - 1)
                    val nextTile = tiles.getOrNull(index + 1)
                    val tileResult = try {
                        val sliceStart = System.nanoTime()
                        val inputImage = InputImage.fromBitmap(ocrBitmap, 0)
                        val result = recognizer.process(inputImage).await()
                        ocrTimeMs += elapsedMs(sliceStart)
                        result
                    } finally {
                        ocrBitmap.recycle()
                    }
                    extractBlocks(tileResult, offsetY = 0f).forEach { rawLocal ->
                        val localBlock = if (upscale > 1.01f) scaleBlock(rawLocal, 1f / upscale, 1f / upscale) else rawLocal
                        val corners = listOf(
                            OcrPoint(localBlock.x, localBlock.y),
                            OcrPoint(localBlock.x + localBlock.width, localBlock.y),
                            OcrPoint(localBlock.x + localBlock.width, localBlock.y + localBlock.height),
                            OcrPoint(localBlock.x, localBlock.y + localBlock.height),
                        )
                        if (!PaddleWebtoonTiler.isClippedAtTileSeam(corners, tile, prevTile, nextTile)) {
                            rawBlocks += shiftBlockY(localBlock, tile.top.toFloat())
                        }
                    }
                }
                true
            } finally {
                decoder.recycle()
            }
        }
        if (!decodedAny) {
            var sampleSize = 1
            while ((pageWidth / sampleSize).toLong() * (pageHeight / sampleSize).toLong() > 16_000_000L &&
                pageWidth / (sampleSize * 2) >= MLKIT_MIN_TILE_WIDTH
            ) {
                sampleSize *= 2
            }
            val fallbackOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = sampleSize
            }
            val fullBitmap = runCatching {
                image.openInputStream().use { BitmapFactory.decodeStream(it, null, fallbackOpts) }
            }.getOrNull()
            if (fullBitmap != null) {
                try {
                    val scaleX = pageWidth.toFloat() / fullBitmap.width.coerceAtLeast(1)
                    val scaleY = pageHeight.toFloat() / fullBitmap.height.coerceAtLeast(1)
                    for ((index, tile) in tiles.withIndex()) {
                        val sampledTop = (tile.top / scaleY).toInt().coerceIn(0, fullBitmap.height - 1)
                        val sampledBottom = (tile.bottom / scaleY).toInt().coerceIn(sampledTop + 1, fullBitmap.height)
                        val sliceHeight = sampledBottom - sampledTop
                        if (sliceHeight <= 0) continue
                        val tileBitmap = Bitmap.createBitmap(fullBitmap, 0, sampledTop, fullBitmap.width, sliceHeight)
                        val upscale = if (pageWidth in 120..759) (960f / pageWidth).coerceIn(1.25f, 2.0f) else 1f
                        val ocrBitmap = if (upscale > 1.01f) {
                            Bitmap.createScaledBitmap(
                                tileBitmap,
                                (tileBitmap.width * upscale).toInt().coerceAtLeast(tileBitmap.width + 1),
                                (tileBitmap.height * upscale).toInt().coerceAtLeast(tileBitmap.height + 1),
                                true,
                            ).also { if (it !== tileBitmap) tileBitmap.recycle() }
                        } else {
                            tileBitmap
                        }
                        val prevTile = tiles.getOrNull(index - 1)
                        val nextTile = tiles.getOrNull(index + 1)
                        val tileResult = try {
                            val sliceStart = System.nanoTime()
                            val inputImage = InputImage.fromBitmap(ocrBitmap, 0)
                            val result = recognizer.process(inputImage).await()
                            ocrTimeMs += elapsedMs(sliceStart)
                            result
                        } finally {
                            if (ocrBitmap !== fullBitmap) ocrBitmap.recycle()
                        }
                        extractBlocks(tileResult, offsetY = 0f).forEach { sampledBlock ->
                            val localBlock = scaleBlock(sampledBlock, scaleX / upscale, scaleY / upscale)
                            val actualTop = sampledTop * scaleY
                            val corners = listOf(
                                OcrPoint(localBlock.x, localBlock.y),
                                OcrPoint(localBlock.x + localBlock.width, localBlock.y),
                                OcrPoint(localBlock.x + localBlock.width, localBlock.y + localBlock.height),
                                OcrPoint(localBlock.x, localBlock.y + localBlock.height),
                            )
                            if (!PaddleWebtoonTiler.isClippedAtTileSeam(corners, tile, prevTile, nextTile)) {
                                rawBlocks += shiftBlockY(localBlock, actualTop)
                            }
                        }
                    }
                    decodedAny = true
                } finally {
                    fullBitmap.recycle()
                }
            }
        }
        if (!decodedAny) return null

        val deduplicated = PaddleWebtoonTiler.deduplicateBlocks(rawBlocks)
        val reportedInitializationMs = consumeInitializationTimeMs()
        val totalTimeMs = elapsedMs(pageStart)
        logcat(LogPriority.INFO) {
            "OCR page engine=ML_KIT tiles=${tiles.size} initMs=$reportedInitializationMs ocrMs=$ocrTimeMs " +
                "totalMs=$totalTimeMs blocks=${deduplicated.size}"
        }
        return OcrPage(
            width = pageWidth,
            height = pageHeight,
            blocks = deduplicated,
            metrics = OcrPerformanceMetrics(
                initializationTimeMs = reportedInitializationMs,
                ocrTimeMs = ocrTimeMs,
                totalTimeMs = totalTimeMs,
            ),
        )
    }

    private fun extractBlocks(result: Text, offsetY: Float): List<OcrTextBlock> {
        return result.textBlocks.flatMap { block ->
            val bounds = block.boundingBox ?: return@flatMap emptyList()
            val lineInputs = block.lines.mapNotNull { line ->
                val lineBounds = line.boundingBox ?: return@mapNotNull null
                val symbols = line.elements
                    .flatMap { it.symbols }
                    .mapNotNull { it.boundingBox }
                    .filter { it.width() > 0 && it.height() > 0 }
                val widthsSorted = symbols.map { it.width().toFloat() }.sorted()
                val medianSymW = if (widthsSorted.isNotEmpty()) widthsSorted[widthsSorted.size / 2] else 8f
                val rebuiltLineText = if (language.isLatinScript) {
                    rebuildEnglishLineFromSymbols(line, medianSymW)
                } else {
                    line.text
                }
                MlKitLineInput(
                    text = cleanEnglishNoise(rebuiltLineText),
                    x = lineBounds.left.toFloat(),
                    y = lineBounds.top.toFloat(),
                    width = lineBounds.width().toFloat(),
                    height = lineBounds.height().toFloat(),
                    symbolWidths = symbols.map { it.width().toFloat() },
                    symbolHeights = symbols.map { it.height().toFloat() },
                    angle = line.angle,
                )
            }
            val clustered = MlKitLineClusterer.clusterLines(lineInputs, offsetY)
            if (clustered.isNotEmpty()) return@flatMap clustered

            val symbolBounds = block.lines
                .flatMap { it.elements }
                .flatMap { it.symbols }
                .mapNotNull { it.boundingBox }
                .filter { it.width() > 0 && it.height() > 0 }
            val medianSymbolWidth = if (symbolBounds.isNotEmpty()) {
                val widths = symbolBounds.map { it.width() }.sorted()
                widths[widths.size / 2].toFloat()
            } else {
                1f
            }
            val medianSymbolHeight = if (symbolBounds.isNotEmpty()) {
                val heights = symbolBounds.map { it.height() }.sorted()
                heights[heights.size / 2].toFloat()
            } else {
                1f
            }

            listOf(
                OcrTextBlock(
                    text = cleanEnglishNoise(block.text),
                    x = bounds.left.toFloat(),
                    y = bounds.top.toFloat() + offsetY,
                    width = bounds.width().toFloat(),
                    height = bounds.height().toFloat(),
                    symbolWidth = medianSymbolWidth,
                    symbolHeight = medianSymbolHeight,
                    angle = block.lines.firstOrNull()?.angle ?: 0f,
                ),
            )
        }
    }

    private fun shiftBlockY(block: OcrTextBlock, dy: Float): OcrTextBlock = block.copy(
        y = block.y + dy,
        fragments = block.fragments.map { frag -> frag.copy(y = frag.y + dy) },
    )

    private fun scaleBlock(block: OcrTextBlock, scaleX: Float, scaleY: Float): OcrTextBlock = block.copy(
        x = block.x * scaleX,
        y = block.y * scaleY,
        width = block.width * scaleX,
        height = block.height * scaleY,
        symbolWidth = block.symbolWidth * scaleX,
        symbolHeight = block.symbolHeight * scaleY,
        fragments = block.fragments.map { frag ->
            frag.copy(
                x = frag.x * scaleX,
                y = frag.y * scaleY,
                width = frag.width * scaleX,
                height = frag.height * scaleY,
                symbolWidth = frag.symbolWidth * scaleX,
                symbolHeight = frag.symbolHeight * scaleY,
            )
        },
    )

    private fun consumeInitializationTimeMs(): Long {
        val reported = if (initializationReported) 0L else initializationTimeMs
        initializationReported = true
        return reported
    }

    internal suspend fun recognizeCropBitmap(crop: Bitmap): List<OcrTextBlock> = withContext(Dispatchers.IO) {
        val result = recognizer.process(InputImage.fromBitmap(crop, 0)).await()
        extractBlocks(result, offsetY = 0f)
    }

    override suspend fun release() {
        recognizer.close()
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND

    private fun rebuildEnglishLineFromSymbols(line: Text.Line, medianSymWidth: Float): String {
        val gapThreshold = maxOf(2f, medianSymWidth * 0.28f)
        val out = StringBuilder()
        var prevElementRight: Int? = null
        for (element in line.elements) {
            val eBox = element.boundingBox
            if (out.isNotEmpty() && !out.last().isWhitespace()) {
                out.append(' ')
            }
            val syms = element.symbols
            if (syms.size <= 1) {
                out.append(element.text)
                if (eBox != null) prevElementRight = eBox.right
                continue
            }
            var prevRight = prevElementRight
            for (idx in syms.indices) {
                val sym = syms[idx]
                val sText = sym.text
                val box = sym.boundingBox
                val ch = sText.firstOrNull()
                val prevChar = out.lastOrNull()
                if (idx > 0 && prevRight != null && box != null &&
                    ch != null && prevChar != null && !prevChar.isWhitespace() &&
                    ch !in NO_SPACE_BEFORE_CHARS && prevChar !in NO_SPACE_AFTER_CHARS
                ) {
                    val gap = box.left - prevRight
                    if (gap > gapThreshold) {
                        out.append(' ')
                    }
                }
                out.append(sText)
                if (box != null) prevRight = box.right
            }
            if (eBox != null) prevElementRight = eBox.right
        }
        val rebuilt = out.toString().trim()
        return rebuilt.ifEmpty { line.text }
    }

    private fun cleanEnglishNoise(raw: String): String {
        if (!language.isLatinScript || raw.isBlank()) return raw
        return normalizeRecognizedEnglishText(raw)
    }

    internal companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MLKIT_TILE_MAX_SIDE = 4096
        const val MLKIT_MIN_TILE_WIDTH = 1024
        private val NO_SPACE_BEFORE_CHARS = setOf('\'', '’', '-', '.', ',', '!', '?', ':', ';', '…', ')', ']', '"', '”')
        private val NO_SPACE_AFTER_CHARS = setOf('\'', '’', '-', '(', '[', '"', '“')
        private val EXTENDED_LATIN_BEFORE_CAPS_REGEX = Regex("""(?<=[\u1E00-\u1EFF])(?=[A-Z]{2,})""")
        private val COMBINING_MARKS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
        private val L_HYPHEN_PRONOUN_REGEX = Regex("""(?<=^|[\s"'(])[lL1|]-(?=\p{Lu}{2,}\b)""")
        private val HYPHEN_JOINED_SHORT_WORD_REGEX =
            Regex("""(?<=\b[A-Z]{2,8})-(?=(?:MY|TO|ME|UP|IN|ON|OF|AT|BY|SO|HE|WE|IS|IT|BE|AS|DO|OUT|OFF)\b)""")
        private val MLIST_OCR_REGEX = Regex("""\bMLIST\b""")
        private val MINLITES_OCR_REGEX = Regex("""\bMINLITES\b""")
        private val SPURIOUS_EQUALS_REGEX = Regex("""(?i)\b([a-z]{1,4})=([a-z]{1,4})\b""")
        private val STANDALONE_IM_REGEX = Regex("""(?<=^|[\s,])IM(?=\s+[A-Z])""")
        private val I_GLUED_VERB_REGEX = Regex(
            """(?<![A-Z])I(?=(?:CONTACTED|SINCERELY|SWEAR|THINK|GUESS|PROMISE|APOLOGIZE|BELIEVE|REMEMBER|WONDER|HEARD|LEFT|PLAN|SAID|HAVE|NEED|WANT|KNOW|DIDN'T|CAN'T|WON'T|HAVEN'T)\b)""",
        )
        private val WAS_SURNAME_REGEX = Regex("""(?<![A-Z])(WAS)(?=(?:KIM|SUNG|JIN|LEE|PARK|CHOI)[A-Z]{2,}(?:'S)?(?![A-Z]))""")
        private val EAST_ASIAN_GLUED_SURNAME_REGEX = Regex("""(?<![A-Z])(KIM|SUNG|LEE|PARK|CHOI)(?=[A-Z]{4,}(?:'S)?(?![A-Z]))""")
        private val KNOWN_GLUED_CAPS_MAP = mapOf(
            "HESAIDIT" to "HE SAID IT",
            "SOI" to "SO I",
            "SOHARD" to "SO HARD",
            "THEMIGHTY" to "THE MIGHTY",
            "WEHAVE" to "WE HAVE",
            "DOYOU" to "DO YOU",
            "AREYOU" to "ARE YOU",
            "IFYOU" to "IF YOU",
            "RELEASETHEM" to "RELEASE THEM",
            "SHOULDSIMPLY" to "SHOULD SIMPLY",
            "EVIDENCEBY" to "EVIDENCE BY",
            "FORENSICSERVICES" to "FORENSIC SERVICES",
            "ANDASKHIM" to "AND ASK HIM",
        )

        private val COMMON_SPLIT_WORDS = setOf(
            "PEOPLE", "OTHER", "GOING", "BEING", "DEAD", "THEYRE", "THEY", "THEIR", "THERE", "THIS",
            "THAT", "THESE", "THOSE", "ONCE", "WRONG", "MEAN", "HAVE", "JUST", "RIGHT", "SERVES",
            "WHAT", "WHEN", "WHERE", "WHICH", "WHILE", "WITH", "WITHOUT", "WITHIN", "WOULD", "COULD",
            "SHOULD", "MIGHT", "NEVER", "ALWAYS", "AGAIN", "STILL", "BEFORE", "AFTER", "FIRST", "HEART",
            "WORLD", "FIGHT", "POWER", "HUMAN", "DEATH", "BLOOD", "SORRY", "PLEASE", "ENOUGH", "REALLY",
            "LITTLE", "NOTHING", "SOMETHING", "EVERYTHING", "BECAUSE", "ALREADY", "THROUGH", "ANOTHER",
            "KNOW", "BEEN", "WERE", "WILL", "YOUR", "LIKE", "WANT", "STOP", "COME", "BACK", "LOOK",
            "WAIT", "NEED", "MAKE", "TAKE", "FEEL", "CALL", "TELL", "HELP", "TIME", "LIFE", "GOOD",
            "MUST", "ONLY", "MORE", "SOME", "VERY", "INTO", "OVER", "EVEN", "MOST", "ALSO", "THAN",
            "THEN", "HERE", "THINK", "DOWN", "FROM", "GET", "NOT", "FOR", "AND", "ARE", "BUT", "YOU",
            "OUT", "NOW", "HOW", "WHO", "WHY", "ALL", "ONE", "TWO", "YES", "HEE", "HAA", "NO", "SO",
            "GOING", "COME", "GIVE", "FIND", "KEEP", "LEFT", "NEXT", "DONE", "SAID", "EYES", "HAND",
            "HEAD", "MIND", "BODY", "KILL", "DIED", "SAVE", "LOST", "FEAR", "PAIN", "HOPE", "LOVE",
            "HATE", "TRUE", "REAL", "WELL", "MUCH", "MANY", "EACH", "SUCH", "BOTH", "AWAY", "STAY",
            "HEAR", "WORK", "TURN", "MOVE", "PLAY", "OPEN", "LIVE", "NEAR", "LONG", "LAST", "HARD",
            "FAST", "SELF", "ABLE", "USED", "SEEN", "HEARD", "HURT", "FINE", "SURE", "KIND", "UNDER",
            "ABOUT", "AGAINST", "BETWEEN", "CHANGE", "ENOUGH", "FRIEND", "LISTEN", "MATTER", "MOMENT",
            "MOTHER", "FATHER", "PERSON", "REASON", "RETURN", "SECOND", "STRONG", "SYSTEM", "THINGS",
            "TOWARD", "UNLESS", "BELIEVE", "CONTROL", "DESTROY", "EXPLAIN", "FORGET", "FORGIVE",
            "HAPPEN", "HIMSELF", "HOWEVER", "INSTEAD", "MEANING", "MISSION", "MONSTER", "NO", "OUTSIDE",
            "PROMISE", "PROTECT", "REMEMBER", "SOMEONE", "STRANGE", "SUPPORT", "TERRIBLE", "TOGETHER",
            "TRULY", "UNDERSTAND", "WEAK", "STRONG", "ESCAPE", "SILENCE", "SURVIVE", "WONDER",
        )
        private val DO_NOT_MERGE_PAIRS = setOf(
            "IAM", "INA", "TOBE", "GOON", "SOI", "HEIS", "ISIT", "ITIN", "OFME", "ONME",
            "ATME", "BEME", "DOIT", "NOI", "NOTO", "SOON", "ASIN", "OFMY", "INMY", "ONMY",
            "IFHE", "IFWE", "ISHE", "ISWE", "ORNO", "TOGO", "TOMY", "TOME", "TOUS", "BYME",
            "MYNO", "NOWE", "GOIN", "NOGO", "SONO", "HEGO",
        )
        private val REPEATED_OCR_WORD_REGEX = Regex("""(?i)\b([a-z]{4,12})\s+\1\b""")

        /**
         * Repairs PaddleOCR/condensed-manga-font over-splitting where single words are returned
         * as space-separated 1-3 character uppercase fragments (e.g., "PE OP L E" -> "PEOPLE",
         * "TH EY'RE" -> "THEY'RE", "DE AD" -> "DEAD", "SERVES SE RVE S" -> "SERVES").
         */
        internal fun mergeSplitOcrFragments(raw: String): String {
            if (raw.isBlank() || !raw.contains(' ')) return raw
            return raw.lines().joinToString("\n") { line ->
                val tokens = line.split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
                if (tokens.size < 2) return@joinToString line
                val out = ArrayList<String>(tokens.size)
                var i = 0
                while (i < tokens.size) {
                    var merged: String? = null
                    var consumed = 1
                    val maxSpan = minOf(5, tokens.size - i)
                    for (span in maxSpan downTo 2) {
                        val slice = tokens.subList(i, i + span)
                        // Only merge short fragments (allow up to 5 when holding an apostrophe like "EY'RE")
                        if (slice.any {
                                val stripped = it.replace(Regex("[^A-Za-z']"), "")
                                val limit = if (stripped.contains('\'')) 5 else 3
                                stripped.length > limit
                            }
                        ) {
                            continue
                        }
                        if (slice.any { t ->
                                val core = t.trimStart('"', '\'', '“', '(', '[').trimEnd('"', '”', '.', ',', '!', '?', ':', ';', '…', ')', ']')
                                core.isEmpty() || !core.all { ch -> ch in 'A'..'Z' || ch == '\'' || ch == '’' }
                            }
                        ) {
                            continue
                        }
                        val leadPunct = slice.first().takeWhile { it in "\"'“([" }
                        val trailPunct = slice.last().takeLastWhile { it in "\"”.,!?:;…)]" }
                        val cores = slice.mapIndexed { idx, t ->
                            var c = t
                            if (idx == 0) c = c.removePrefix(leadPunct)
                            if (idx == slice.lastIndex) c = c.removeSuffix(trailPunct)
                            c
                        }
                        // Require at least one fragment of length <= 2 so two normal 3-letter words ("NOT FOR") never merge
                        if (cores.none { it.length <= 2 }) continue
                        val joinedRaw = cores.joinToString("")
                        val joinedKey = joinedRaw.replace("'", "").replace("’", "").uppercase()
                        if (joinedKey in DO_NOT_MERGE_PAIRS) continue
                        if (joinedKey in COMMON_SPLIT_WORDS || (span == 2 && joinedRaw.contains("'") && joinedKey in COMMON_SPLIT_WORDS)) {
                            merged = leadPunct + joinedRaw + trailPunct
                            consumed = span
                            break
                        }
                    }
                    if (merged != null) {
                        out += merged
                        i += consumed
                    } else {
                        out += tokens[i]
                        i++
                    }
                }
                val joinedLine = out.joinToString(" ")
                REPEATED_OCR_WORD_REGEX.replace(joinedLine, "$1")
            }
        }

        internal fun normalizeRecognizedEnglishText(raw: String): String {
            if (raw.isBlank()) return raw
            val splitExt = EXTENDED_LATIN_BEFORE_CAPS_REGEX.replace(raw, " ")
            val deAccented = Normalizer.normalize(splitExt, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS_REGEX, "")
            val repairedPronoun = L_HYPHEN_PRONOUN_REGEX.replace(deAccented, "I ")
            val splitHyphens = HYPHEN_JOINED_SHORT_WORD_REGEX.replace(repairedPronoun, " ")
            val cleanEquals = SPURIOUS_EQUALS_REGEX.replace(splitHyphens, "$1 $2")
            val mlistFixed = MLIST_OCR_REGEX.replace(cleanEquals, "MUST")
            val minlitesFixed = MINLITES_OCR_REGEX.replace(mlistFixed, "MINUTES")
            val imFixed = STANDALONE_IM_REGEX.replace(minlitesFixed, "I'M")
            val knownCompounds = KNOWN_GLUED_CAPS_MAP.entries.fold(imFixed) { acc, (k, v) ->
                Regex("""(?<![A-Z])$k(?![A-Z])""").replace(acc, v)
            }
            val splitLeadingI = I_GLUED_VERB_REGEX.replace(knownCompounds, "I ")
            val splitWasSurname = WAS_SURNAME_REGEX.replace(splitLeadingI, "$1 ")
            val surnameFixed = EAST_ASIAN_GLUED_SURNAME_REGEX.replace(splitWasSurname, "$1 ")
            return mergeSplitOcrFragments(surnameFixed)
        }
    }
}
