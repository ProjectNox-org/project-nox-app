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

/**
 * Small offline BubblePop ONNX runner. It keeps only the bubble/confidence score map
 * needed to check OCR footprints and never exposes the model output to the UI.
 */
internal class BubblePopDetector(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val environment by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var inputName: String? = null

    @Synchronized
    fun detect(bitmap: Bitmap): BubblePopMask? = runCatching {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@runCatching null
        val modelFile = OcrModelManager.bubblePopModelFile(appContext)
        if (!modelFile.isFile || modelFile.length() != MODEL_BYTES) return@runCatching null
        val ortSession = getSession(modelFile) ?: return@runCatching null

        val scale = min(MODEL_WIDTH.toFloat() / bitmap.width, MODEL_HEIGHT.toFloat() / bitmap.height)
        val contentWidth = max(1, (bitmap.width * scale).roundToInt()).coerceAtMost(MODEL_WIDTH)
        val contentHeight = max(1, (bitmap.height * scale).roundToInt()).coerceAtMost(MODEL_HEIGHT)
        val offsetX = (MODEL_WIDTH - contentWidth) / 2
        val offsetY = (MODEL_HEIGHT - contentHeight) / 2
        val modelBitmap = Bitmap.createBitmap(MODEL_WIDTH, MODEL_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            Canvas(modelBitmap).apply {
                drawColor(Color.WHITE)
                drawBitmap(
                    bitmap,
                    null,
                    Rect(offsetX, offsetY, offsetX + contentWidth, offsetY + contentHeight),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
            val pixels = IntArray(MODEL_WIDTH * MODEL_HEIGHT)
            modelBitmap.getPixels(pixels, 0, MODEL_WIDTH, 0, 0, MODEL_WIDTH, MODEL_HEIGHT)
            val inputValues = FloatArray(pixels.size)
            for (index in pixels.indices) {
                val pixel = pixels[index]
                val gray = (Color.red(pixel) * 0.299f + Color.green(pixel) * 0.587f + Color.blue(pixel) * 0.114f) / 255f
                inputValues[index] = (gray - NORMALIZE_MEAN) / NORMALIZE_STD
            }

            val inputTensor = OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(inputValues),
                longArrayOf(1, MODEL_HEIGHT.toLong(), MODEL_WIDTH.toLong(), 1),
            )
            try {
                val result = ortSession.run(mapOf(requireNotNull(inputName) to inputTensor))
                try {
                    val outputName = ortSession.outputNames.iterator().next()
                    val outputTensor = result.get(outputName)
                        .orElseThrow { IllegalStateException("BubblePop output tensor is missing") } as? OnnxTensor
                        ?: return@runCatching null
                    val expectedShape = longArrayOf(1, MODEL_HEIGHT.toLong(), MODEL_WIDTH.toLong(), OUTPUT_CHANNELS.toLong())
                    if (!outputTensor.info.shape.contentEquals(expectedShape)) return@runCatching null

                    val logits = outputTensor.floatBuffer.duplicate().apply { rewind() }
                    if (logits.remaining() < MODEL_WIDTH * MODEL_HEIGHT * OUTPUT_CHANNELS) return@runCatching null
                    val scores = FloatArray(MODEL_WIDTH * MODEL_HEIGHT)
                    val maskProbabilities = ByteArray(MODEL_WIDTH * MODEL_HEIGHT)
                    val boundaryProbabilities = ByteArray(MODEL_WIDTH * MODEL_HEIGHT)
                    for (pixelIndex in scores.indices) {
                        val offset = pixelIndex * OUTPUT_CHANNELS
                        val maskProbability = sigmoid(logits.get(offset))
                        val boundaryProbability = sigmoid(logits.get(offset + 1))
                        val confidenceProbability = sigmoid(logits.get(offset + 2))
                        maskProbabilities[pixelIndex] = (maskProbability * 255f).roundToInt().toByte()
                        boundaryProbabilities[pixelIndex] = (boundaryProbability * 255f).roundToInt().toByte()
                        if (maskProbability >= MIN_MASK_PROBABILITY) {
                            scores[pixelIndex] = (maskProbability + confidenceProbability) * 0.5f
                        }
                    }
                    BubblePopMask(
                        scores = scores,
                        maskProbabilities = maskProbabilities,
                        boundaryProbabilities = boundaryProbabilities,
                        contentX = offsetX,
                        contentY = offsetY,
                        contentWidth = contentWidth,
                        contentHeight = contentHeight,
                    )
                } finally {
                    result.close()
                }
            } finally {
                inputTensor.close()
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

    @Synchronized
    override fun close() {
        runCatching { session?.close() }
        session = null
        inputName = null
    }

    private fun sigmoid(value: Float): Float = (1.0 / (1.0 + kotlin.math.exp(-value.toDouble()))).toFloat()

    private companion object {
        const val MODEL_WIDTH = 768
        const val MODEL_HEIGHT = 1024
        const val OUTPUT_CHANNELS = 3
        const val MODEL_BYTES = 3_752_020L
        const val NORMALIZE_MEAN = 0.449f
        const val NORMALIZE_STD = 0.226f
        const val MIN_MASK_PROBABILITY = 0.5f
    }
}

class BubblePopMask(
    private val scores: FloatArray,
    private val maskProbabilities: ByteArray,
    private val boundaryProbabilities: ByteArray,
    private val contentX: Int,
    private val contentY: Int,
    private val contentWidth: Int,
    private val contentHeight: Int,
) {
    private val boundaryComponents by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        buildComponents(ignoreBoundaries = true)
    }
    private val completeComponents by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        buildComponents(ignoreBoundaries = false)
    }

    fun contains(region: TranslationRegion, pageWidth: Int, pageHeight: Int): Boolean {
        return sample(region, pageWidth, pageHeight)?.let { it.positiveRatio >= MIN_POSITIVE_RATIO && it.meanScore >= MIN_COMPONENT_CONFIDENCE } == true
    }

    /**
     * Returns the connected-component label selected for an OCR region.
     * The caller scopes this key to the page or analysis slice because labels
     * are local to this model invocation.
     */
    fun instanceId(region: TranslationRegion, pageWidth: Int, pageHeight: Int): Long? {
        val sample = acceptedSample(region, pageWidth, pageHeight) ?: return null
        return sample.componentMatch()?.id
    }

    /**
     * Returns the connected balloon instance covering an OCR region. Strong model
     * boundary pixels are removed before labeling so joined lobes can remain
     * separate when BubblePop predicts an internal contour between them.
     */
    fun instanceRegion(region: TranslationRegion, pageWidth: Int, pageHeight: Int): TranslationRegion? {
        val component = acceptedSample(region, pageWidth, pageHeight)?.componentMatch()?.bounds ?: return null
        val componentLeft = ((max(contentX, component.left) - contentX) / contentWidth.toFloat() * pageWidth)
            .coerceIn(0f, pageWidth.toFloat())
        val componentTop = ((max(contentY, component.top) - contentY) / contentHeight.toFloat() * pageHeight)
            .coerceIn(0f, pageHeight.toFloat())
        val componentRight = ((min(contentX + contentWidth, component.right) - contentX) / contentWidth.toFloat() * pageWidth)
            .coerceIn(componentLeft, pageWidth.toFloat())
        val componentBottom = ((min(contentY + contentHeight, component.bottom) - contentY) / contentHeight.toFloat() * pageHeight)
            .coerceIn(componentTop, pageHeight.toFloat())
        return TranslationRegion(
            x = componentLeft,
            y = componentTop,
            width = (componentRight - componentLeft).coerceAtLeast(1f),
            height = (componentBottom - componentTop).coerceAtLeast(1f),
        )
    }

    private fun acceptedSample(region: TranslationRegion, pageWidth: Int, pageHeight: Int): Sample? =
        sample(region, pageWidth, pageHeight)?.takeIf {
            it.positiveRatio >= MIN_POSITIVE_RATIO && it.meanScore >= MIN_COMPONENT_CONFIDENCE
        }

    private fun sample(region: TranslationRegion, pageWidth: Int, pageHeight: Int): Sample? {
        if (pageWidth <= 0 || pageHeight <= 0 || region.width <= 0f || region.height <= 0f) return null
        val left = contentX + (region.x / pageWidth * contentWidth).coerceIn(0f, contentWidth.toFloat())
        val top = contentY + (region.y / pageHeight * contentHeight).coerceIn(0f, contentHeight.toFloat())
        val right = contentX + ((region.x + region.width) / pageWidth * contentWidth).coerceIn(0f, contentWidth.toFloat())
        val bottom = contentY + ((region.y + region.height) / pageHeight * contentHeight).coerceIn(0f, contentHeight.toFloat())
        if (right <= left || bottom <= top || (right - left) * (bottom - top) < MIN_SAMPLE_AREA) return null

        val labels = HashMap<Int, Int>()
        var total = 0
        var positives = 0
        var confidence = 0f
        for (row in 0 until SAMPLE_GRID_SIZE) {
            val y = floor(top + (row + 0.5f) / SAMPLE_GRID_SIZE * (bottom - top)).toInt()
                .coerceIn(contentY, contentY + contentHeight - 1)
            for (column in 0 until SAMPLE_GRID_SIZE) {
                val x = floor(left + (column + 0.5f) / SAMPLE_GRID_SIZE * (right - left)).toInt()
                    .coerceIn(contentX, contentX + contentWidth - 1)
                total++
                val index = y * MODEL_WIDTH + x
                val score = scores[index]
                if (score > 0f) {
                    positives++
                    confidence += score
                    labels[index] = labels.getOrDefault(index, 0) + 1
                }
            }
        }
        if (positives < MIN_POSITIVE_SAMPLES || total == 0) return null
        return Sample(
            positiveRatio = positives / total.toFloat(),
            meanScore = confidence / positives.toFloat(),
            sampledIndices = labels,
        )
    }

    private fun buildComponents(ignoreBoundaries: Boolean): ComponentMap {
        val labels = IntArray(scores.size)
        val queue = IntArray(scores.size)
        val regions = HashMap<Int, ComponentBounds>()
        var nextLabel = 0

        fun isForeground(index: Int): Boolean {
            if ((maskProbabilities[index].toInt() and 0xff) < MASK_THRESHOLD_BYTE) return false
            return !ignoreBoundaries || (boundaryProbabilities[index].toInt() and 0xff) < BOUNDARY_CUT_BYTE
        }

        for (seed in scores.indices) {
            if (labels[seed] != 0 || !isForeground(seed)) continue
            val candidateLabel = nextLabel + 1
            var head = 0
            var tail = 1
            queue[0] = seed
            labels[seed] = candidateLabel
            var scoreTotal = 0f
            var left = MODEL_WIDTH
            var top = MODEL_HEIGHT
            var right = 0
            var bottom = 0

            while (head < tail) {
                val index = queue[head++]
                val x = index % MODEL_WIDTH
                val y = index / MODEL_WIDTH
                scoreTotal += scores[index]
                left = min(left, x)
                top = min(top, y)
                right = max(right, x + 1)
                bottom = max(bottom, y + 1)

                val x0 = max(0, x - 1)
                val x1 = min(MODEL_WIDTH - 1, x + 1)
                val y0 = max(0, y - 1)
                val y1 = min(MODEL_HEIGHT - 1, y + 1)
                for (nextY in y0..y1) {
                    for (nextX in x0..x1) {
                        if (ignoreBoundaries && nextX != x && nextY != y) continue
                        val next = nextY * MODEL_WIDTH + nextX
                        if (labels[next] == 0 && isForeground(next)) {
                            labels[next] = candidateLabel
                            queue[tail++] = next
                        }
                    }
                }
            }

            val meanScore = scoreTotal / tail.coerceAtLeast(1)
            if (tail >= MIN_COMPONENT_AREA && meanScore >= MIN_COMPONENT_SCORE) {
                nextLabel = candidateLabel
                regions[candidateLabel] = ComponentBounds(left, top, right, bottom)
            } else {
                for (index in 0 until tail) labels[queue[index]] = -1
            }
        }
        return ComponentMap(labels, regions)
    }

    private fun Sample.dominantLabel(componentLabels: IntArray): Int {
        val counts = HashMap<Int, Int>()
        for ((index, count) in sampledIndices) {
            val label = componentLabels[index]
            if (label > 0) counts[label] = counts.getOrDefault(label, 0) + count
        }
        val winner = counts.maxByOrNull { it.value } ?: return 0
        return winner.key.takeIf { winner.value >= MIN_INSTANCE_LABEL_SAMPLES && winner.value / sampledIndices.values.sum().toFloat() >= MIN_INSTANCE_LABEL_RATIO } ?: 0
    }

    private data class Sample(
        val positiveRatio: Float,
        val meanScore: Float,
        val sampledIndices: Map<Int, Int>,
    )

    private data class ComponentMap(
        val labels: IntArray,
        val regions: Map<Int, ComponentBounds>,
    )

    private data class ComponentMatch(val id: Long, val bounds: ComponentBounds)

    private fun Sample.componentMatch(): ComponentMatch? {
        val boundaryLabel = dominantLabel(boundaryComponents.labels)
        boundaryComponents.regions[boundaryLabel]?.let { bounds ->
            return ComponentMatch(boundaryLabel.toLong(), bounds)
        }
        val completeLabel = dominantLabel(completeComponents.labels)
        completeComponents.regions[completeLabel]?.let { bounds ->
            return ComponentMatch(-completeLabel.toLong(), bounds)
        }
        return null
    }

    private data class ComponentBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private companion object {
        const val MODEL_WIDTH = 768
        const val MODEL_HEIGHT = 1024
        const val MASK_THRESHOLD_BYTE = 128
        const val BOUNDARY_CUT_BYTE = 204
        const val MIN_SAMPLE_AREA = 20f
        const val MIN_POSITIVE_SAMPLES = 5
        const val MIN_POSITIVE_RATIO = 0.35f
        const val MIN_COMPONENT_CONFIDENCE = 0.60f
        const val MIN_COMPONENT_AREA = 60
        const val MIN_COMPONENT_SCORE = 0.65f
        const val SAMPLE_GRID_SIZE = 7
        const val MIN_INSTANCE_LABEL_SAMPLES = 3
        const val MIN_INSTANCE_LABEL_RATIO = 0.55f
    }
}
