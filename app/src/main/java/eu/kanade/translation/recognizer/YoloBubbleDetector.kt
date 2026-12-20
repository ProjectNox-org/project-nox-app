package eu.kanade.translation.recognizer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import eu.kanade.translation.model.TranslationRegion
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Optional local YOLO11 instance segmentation for speech balloons. */
internal class YoloBubbleDetector(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val environment by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var inputName: String? = null

    @Synchronized
    fun detect(bitmap: Bitmap, pageWidth: Int, pageHeight: Int): YoloBubbleMap? = runCatching {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return@runCatching null
        }
        val modelFile = OcrModelManager.yoloBubbleModelFile(appContext)
        if (!modelFile.isFile || modelFile.length() != MODEL_BYTES) return@runCatching null
        val ortSession = getSession(modelFile) ?: return@runCatching null
        val letterbox = Letterbox.create(bitmap.width, bitmap.height)
        val modelBitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        try {
            Canvas(modelBitmap).apply {
                drawColor(PAD_COLOR)
                drawBitmap(
                    bitmap,
                    null,
                    Rect(
                        letterbox.offsetX,
                        letterbox.offsetY,
                        letterbox.offsetX + letterbox.contentWidth,
                        letterbox.offsetY + letterbox.contentHeight,
                    ),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            modelBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            val inputValues = FloatArray(pixels.size * CHANNELS)
            val channelSize = pixels.size
            for (index in pixels.indices) {
                val pixel = pixels[index]
                inputValues[index] = Color.red(pixel) / 255f
                inputValues[channelSize + index] = Color.green(pixel) / 255f
                inputValues[channelSize * 2 + index] = Color.blue(pixel) / 255f
            }

            val tensor = OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(inputValues),
                longArrayOf(1, CHANNELS.toLong(), INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
            )
            try {
                val outputs = ortSession.run(mapOf(requireNotNull(inputName) { "YOLO input name is missing" } to tensor))
                try {
                    val proposals = outputs.get("output0").orElse(null) as? OnnxTensor
                        ?: return@runCatching null
                    val prototypes = outputs.get("output1").orElse(null) as? OnnxTensor
                        ?: return@runCatching null
                    if (!proposals.info.shape.contentEquals(PROPOSAL_SHAPE) ||
                        !prototypes.info.shape.contentEquals(PROTOTYPE_SHAPE)
                    ) return@runCatching null

                    val proposalValues = proposals.floatBuffer.duplicate().apply { rewind() }
                    val prototypeValues = prototypes.floatBuffer.duplicate().apply { rewind() }
                    if (proposalValues.remaining() < PROPOSAL_CHANNELS * ANCHOR_COUNT ||
                        prototypeValues.remaining() < MASK_CHANNELS * MASK_SIZE * MASK_SIZE
                    ) return@runCatching null

                    val candidates = decodeCandidates(proposalValues)
                    val selected = nonMaximumSuppression(candidates)
                    val instances = selected.mapIndexedNotNull { index, candidate ->
                        val mask = decodeMask(candidate, prototypeValues) ?: return@mapIndexedNotNull null
                        val region = letterbox.toPageRegion(candidate.box, bitmap.width, bitmap.height, pageWidth, pageHeight)
                            ?: return@mapIndexedNotNull null
                        YoloBubbleInstance(index + 1, candidate.score, region, mask)
                    }
                    YoloBubbleMap(
                        instances = instances,
                        pageWidth = pageWidth,
                        pageHeight = pageHeight,
                        scaleX = letterbox.scale * bitmap.width / pageWidth.toFloat(),
                        scaleY = letterbox.scale * bitmap.height / pageHeight.toFloat(),
                        offsetX = letterbox.offsetX,
                        offsetY = letterbox.offsetY,
                    )
                } finally {
                    outputs.close()
                }
            } finally {
                tensor.close()
            }
        } finally {
            modelBitmap.recycle()
        }
    }.getOrNull()

    private fun getSession(modelFile: File): OrtSession? {
        session?.let { return it }
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(min(2, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setInterOpNumThreads(1)
            runCatching { setCPUArenaAllocator(false) }
            runCatching { addConfigEntry("session.memory.enable_memory_arena_shrinkage", "cpu:0") }
        }
        return try {
            val created = environment.createSession(modelFile.absolutePath, options)
            inputName = created.inputNames.iterator().next()
            session = created
            created
        } finally {
            options.close()
        }
    }

    private fun decodeCandidates(values: FloatBuffer): List<Candidate> {
        val candidates = ArrayList<Candidate>()
        for (anchor in 0 until ANCHOR_COUNT) {
            val score = values.get(SCORE_CHANNEL * ANCHOR_COUNT + anchor)
            if (!score.isFinite() || score < CONFIDENCE_THRESHOLD) continue
            val centerX = values.get(anchor)
            val centerY = values.get(ANCHOR_COUNT + anchor)
            val width = values.get(ANCHOR_COUNT * 2 + anchor)
            val height = values.get(ANCHOR_COUNT * 3 + anchor)
            if (!centerX.isFinite() || !centerY.isFinite() || !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) continue
            val left = (centerX - width / 2f).coerceIn(0f, INPUT_SIZE.toFloat())
            val top = (centerY - height / 2f).coerceIn(0f, INPUT_SIZE.toFloat())
            val right = (centerX + width / 2f).coerceIn(0f, INPUT_SIZE.toFloat())
            val bottom = (centerY + height / 2f).coerceIn(0f, INPUT_SIZE.toFloat())
            if (right - left < MIN_BOX_SIDE || bottom - top < MIN_BOX_SIDE) continue
            val coefficients = FloatArray(MASK_CHANNELS) { channel ->
                values.get((COEFFICIENT_START + channel) * ANCHOR_COUNT + anchor)
            }
            if (coefficients.any { !it.isFinite() }) continue
            candidates += Candidate(Box(left, top, right, bottom), score, coefficients)
        }
        return candidates.sortedWith(
            compareByDescending<Candidate> { it.score }
                .thenBy { it.box.top }
                .thenBy { it.box.left },
        ).take(MAX_CANDIDATES)
    }

    private fun nonMaximumSuppression(candidates: List<Candidate>): List<Candidate> {
        val selected = ArrayList<Candidate>(MAX_INSTANCES)
        for (candidate in candidates) {
            if (selected.none { intersectionOverUnion(candidate.box, it.box) > NMS_IOU_THRESHOLD }) {
                selected += candidate
                if (selected.size >= MAX_INSTANCES) break
            }
        }
        return selected.sortedWith(compareBy<Candidate> { it.box.top }.thenBy { it.box.left })
    }

    private fun decodeMask(candidate: Candidate, prototypes: FloatBuffer): ByteArray? {
        val mask = ByteArray(MASK_SIZE * MASK_SIZE)
        val box = candidate.box
        for (y in 0 until MASK_SIZE) {
            val inputY = (y + 0.5f) * INPUT_SIZE / MASK_SIZE
            if (inputY < box.top || inputY >= box.bottom) continue
            for (x in 0 until MASK_SIZE) {
                val inputX = (x + 0.5f) * INPUT_SIZE / MASK_SIZE
                if (inputX < box.left || inputX >= box.right) continue
                val pixel = y * MASK_SIZE + x
                var logit = 0f
                for (channel in 0 until MASK_CHANNELS) {
                    logit += candidate.coefficients[channel] * prototypes.get(channel * MASK_SIZE * MASK_SIZE + pixel)
                }
                if (logit >= 0f) mask[pixel] = 1
            }
        }
        return mask.takeIf { it.any { value -> value != 0.toByte() } }
    }

    private fun intersectionOverUnion(first: Box, second: Box): Float {
        val width = (min(first.right, second.right) - max(first.left, second.left)).coerceAtLeast(0f)
        val height = (min(first.bottom, second.bottom) - max(first.top, second.top)).coerceAtLeast(0f)
        val intersection = width * height
        val union = first.area + second.area - intersection
        return if (union > 0f) intersection / union else 0f
    }

    @Synchronized
    override fun close() {
        runCatching { session?.close() }
        session = null
        inputName = null
    }

    private data class Candidate(val box: Box, val score: Float, val coefficients: FloatArray)
    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val area: Float get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
    }

    private data class Letterbox(
        val scale: Float,
        val offsetX: Int,
        val offsetY: Int,
        val contentWidth: Int,
        val contentHeight: Int,
    ) {
        fun toPageRegion(box: Box, bitmapWidth: Int, bitmapHeight: Int, pageWidth: Int, pageHeight: Int): TranslationRegion? {
            val left = ((box.left - offsetX) / scale * pageWidth / bitmapWidth).coerceIn(0f, pageWidth.toFloat())
            val top = ((box.top - offsetY) / scale * pageHeight / bitmapHeight).coerceIn(0f, pageHeight.toFloat())
            val right = ((box.right - offsetX) / scale * pageWidth / bitmapWidth).coerceIn(left, pageWidth.toFloat())
            val bottom = ((box.bottom - offsetY) / scale * pageHeight / bitmapHeight).coerceIn(top, pageHeight.toFloat())
            if (right - left < MIN_PAGE_REGION_SIDE || bottom - top < MIN_PAGE_REGION_SIDE) return null
            return TranslationRegion(left, top, right - left, bottom - top)
        }

        companion object {
            fun create(width: Int, height: Int): Letterbox {
                val scale = min(INPUT_SIZE.toFloat() / width, INPUT_SIZE.toFloat() / height)
                val contentWidth = max(1, (width * scale).roundToInt()).coerceAtMost(INPUT_SIZE)
                val contentHeight = max(1, (height * scale).roundToInt()).coerceAtMost(INPUT_SIZE)
                return Letterbox(
                    scale = scale,
                    offsetX = (INPUT_SIZE - contentWidth) / 2,
                    offsetY = (INPUT_SIZE - contentHeight) / 2,
                    contentWidth = contentWidth,
                    contentHeight = contentHeight,
                )
            }
        }
    }

    private companion object {
        const val INPUT_SIZE = 1024
        const val CHANNELS = 3
        const val ANCHOR_COUNT = 21_504
        const val PROPOSAL_CHANNELS = 37
        const val SCORE_CHANNEL = 4
        const val COEFFICIENT_START = 5
        const val MASK_CHANNELS = 32
        const val MASK_SIZE = 256
        const val MODEL_BYTES = 11_845_329L
        val PAD_COLOR = 0xFF727272.toInt()
        const val CONFIDENCE_THRESHOLD = 0.25f
        const val NMS_IOU_THRESHOLD = 0.68f
        const val MAX_CANDIDATES = 300
        const val MAX_INSTANCES = 48
        const val MIN_BOX_SIDE = 12f
        const val MIN_PAGE_REGION_SIDE = 6f
        val PROPOSAL_SHAPE = longArrayOf(1, PROPOSAL_CHANNELS.toLong(), ANCHOR_COUNT.toLong())
        val PROTOTYPE_SHAPE = longArrayOf(1, MASK_CHANNELS.toLong(), MASK_SIZE.toLong(), MASK_SIZE.toLong())
    }
}

internal data class YoloBubbleMatch(
    val instanceId: Int,
    val confidence: Float,
    val region: TranslationRegion,
)

internal class YoloBubbleMap(
    private val instances: List<YoloBubbleInstance>,
    private val pageWidth: Int,
    private val pageHeight: Int,
    private val scaleX: Float,
    private val scaleY: Float,
    private val offsetX: Int,
    private val offsetY: Int,
) {
    fun match(region: TranslationRegion): YoloBubbleMatch? {
        if (pageWidth <= 0 || pageHeight <= 0 || region.width <= 0f || region.height <= 0f) return null
        val left = offsetX + region.x * scaleX
        val top = offsetY + region.y * scaleY
        val right = offsetX + (region.x + region.width) * scaleX
        val bottom = offsetY + (region.y + region.height) * scaleY
        if (right <= left || bottom <= top) return null

        val best = instances.asSequence().mapNotNull { instance ->
            val coverage = instance.coverage(left, top, right, bottom)
            if (coverage < MIN_TEXT_MASK_COVERAGE) null else instance to coverage
        }.maxByOrNull { (instance, coverage) -> coverage * 0.75f + instance.confidence * 0.25f }
            ?: return null
        return YoloBubbleMatch(best.first.id, best.first.confidence, best.first.region)
    }

    private companion object {
        const val MIN_TEXT_MASK_COVERAGE = 0.18f
    }
}

internal class YoloBubbleInstance(
    val id: Int,
    val confidence: Float,
    val region: TranslationRegion,
    private val mask: ByteArray,
) {
    fun coverage(left: Float, top: Float, right: Float, bottom: Float): Float {
        var hits = 0
        var samples = 0
        for (row in 0 until SAMPLE_GRID) {
            val y = top + (row + 0.5f) / SAMPLE_GRID * (bottom - top)
            val maskY = floor(y * MASK_SIZE / INPUT_SIZE).toInt().coerceIn(0, MASK_SIZE - 1)
            for (column in 0 until SAMPLE_GRID) {
                val x = left + (column + 0.5f) / SAMPLE_GRID * (right - left)
                val maskX = floor(x * MASK_SIZE / INPUT_SIZE).toInt().coerceIn(0, MASK_SIZE - 1)
                samples++
                if (mask[maskY * MASK_SIZE + maskX] != 0.toByte()) hits++
            }
        }
        return hits / samples.coerceAtLeast(1).toFloat()
    }

    private companion object {
        const val INPUT_SIZE = 1024
        const val MASK_SIZE = 256
        const val SAMPLE_GRID = 7
    }
}
