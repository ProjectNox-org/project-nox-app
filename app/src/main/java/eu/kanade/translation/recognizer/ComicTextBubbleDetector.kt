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
import android.graphics.RectF
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * On-demand RT-DETR-v2 comic text & speech-bubble detector (`ogkalu/comic-text-and-bubble-detector`
 * INT8 ONNX, 640x640 RGB rescaled 1/255). Gracefully returns an empty list when the optional pack
 * has not been downloaded or fails to initialize.
 */
internal class ComicTextBubbleDetector(context: Context) : Closeable {

    data class Detection(
        val box: RectF,
        val score: Float,
        val label: Int,
    )

    private val appContext = context.applicationContext
    private val environment by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var imageInputName: String? = null
    private var origSizesInputName: String? = null

    @Synchronized
    fun detect(bitmap: Bitmap, pageWidth: Int, pageHeight: Int): List<Detection> = runCatching {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return@runCatching emptyList()
        }
        val modelFile = OcrModelManager.comicTextDetectorModelFile(appContext)
        if (!modelFile.isFile || modelFile.length() != OcrModelManager.COMIC_TEXT_DETECTOR_SIZE) {
            return@runCatching emptyList()
        }
        val ortSession = getSession(modelFile) ?: return@runCatching emptyList()
        val inputName = imageInputName ?: return@runCatching emptyList()

        // Tile tall webtoon strips vertically so bubbles aren't squashed horizontally into 640x640 blurs.
        if (bitmap.height > (bitmap.width * 2.2f).toInt()) {
            val scaleX = pageWidth.toFloat() / bitmap.width.coerceAtLeast(1)
            val scaleY = pageHeight.toFloat() / bitmap.height.coerceAtLeast(1)
            val tileH = (bitmap.width * 1.5f).toInt().coerceIn(320, bitmap.height)
            val overlap = (tileH * 0.16f).toInt().coerceAtLeast(48)
            val step = (tileH - overlap).coerceAtLeast(1)
            val all = ArrayList<Detection>()
            var top = 0
            while (top < bitmap.height) {
                val bottom = (top + tileH).coerceAtMost(bitmap.height)
                val sliceH = bottom - top
                if (sliceH <= 8) break
                val slice = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, sliceH)
                val sliceDets = try {
                    detectSingle(ortSession, inputName, slice, bitmap.width, sliceH)
                } finally {
                    if (slice !== bitmap) slice.recycle()
                }
                for (det in sliceDets) {
                    all += det.copy(
                        box = RectF(
                            det.box.left * scaleX,
                            (det.box.top + top) * scaleY,
                            det.box.right * scaleX,
                            (det.box.bottom + top) * scaleY,
                        ),
                    )
                }
                if (bottom >= bitmap.height) break
                top += step
            }
            return@runCatching nonMaxSuppression(all, IOU_NMS_THRESHOLD)
        }

        detectSingle(ortSession, inputName, bitmap, pageWidth, pageHeight)
    }.getOrDefault(emptyList())

    private fun detectSingle(
        ortSession: OrtSession,
        inputName: String,
        bitmap: Bitmap,
        pageWidth: Int,
        pageHeight: Int,
    ): List<Detection> {
        val scaled = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        val inputValues = FloatArray(pixels.size * 3)
        try {
            Canvas(scaled).apply {
                drawColor(Color.WHITE)
                drawBitmap(
                    bitmap,
                    null,
                    Rect(0, 0, INPUT_SIZE, INPUT_SIZE),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
            scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        } finally {
            scaled.recycle()
        }

        val chSize = pixels.size
        for (i in pixels.indices) {
            val px = pixels[i]
            inputValues[i] = Color.red(px) / 255f
            inputValues[chSize + i] = Color.green(px) / 255f
            inputValues[chSize * 2 + i] = Color.blue(px) / 255f
        }

        val imageTensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(inputValues),
            longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
        )
        var sizeTensor: OnnxTensor? = null
        try {
            val feeds = LinkedHashMap<String, OnnxTensor>(2)
            feeds[inputName] = imageTensor
            val origName = origSizesInputName
            if (origName != null) {
                sizeTensor = OnnxTensor.createTensor(
                    environment,
                    java.nio.LongBuffer.wrap(longArrayOf(pageWidth.toLong(), pageHeight.toLong())),
                    longArrayOf(1, 2),
                )
                feeds[origName] = sizeTensor
            }
            val outputs = ortSession.run(feeds)
            try {
                val raw = parseOutputs(outputs, pageWidth, pageHeight, usedOrigSizes = origName != null)
                return nonMaxSuppression(raw, IOU_NMS_THRESHOLD)
            } finally {
                outputs.close()
            }
        } finally {
            sizeTensor?.close()
            imageTensor.close()
        }
    }

    private fun parseOutputs(
        outputs: OrtSession.Result,
        pageWidth: Int,
        pageHeight: Int,
        usedOrigSizes: Boolean,
    ): List<Detection> {
        val tensors = mutableListOf<Pair<String, OnnxTensor>>()
        for (entry in outputs) {
            val tensor = entry.value as? OnnxTensor ?: continue
            tensors += entry.key to tensor
        }
        val labelsTensor = tensors.firstOrNull { (k, t) ->
            k.contains("label", ignoreCase = true) || (t.info.shape.size == 2 && t.info.type.name.contains("INT"))
        }?.second
        val boxesTensor = tensors.firstOrNull { (k, t) ->
            k.contains("box", ignoreCase = true) || (t.info.shape.size == 3 && t.info.shape.lastOrNull() == 4L)
        }?.second ?: return emptyList()
        val scoresTensor = tensors.firstOrNull { (k, t) ->
            k.contains("score", ignoreCase = true) || (t !== boxesTensor && t !== labelsTensor && t.info.shape.size == 2)
        }?.second ?: return emptyList()

        val count = boxesTensor.info.shape.getOrNull(1)?.toInt() ?: return emptyList()
        if (count <= 0) return emptyList()
        val boxesBuf = boxesTensor.floatBuffer.duplicate().apply { rewind() }
        val scoresBuf = scoresTensor.floatBuffer.duplicate().apply { rewind() }
        val labels = labelsTensor?.let { readInts(it, count) }

        val scaleX = if (usedOrigSizes) 1f else pageWidth / INPUT_SIZE.toFloat()
        val scaleY = if (usedOrigSizes) 1f else pageHeight / INPUT_SIZE.toFloat()
        val out = ArrayList<Detection>()
        for (i in 0 until count) {
            if (scoresBuf.remaining() < 1 || boxesBuf.remaining() < 4) break
            val score = scoresBuf.get()
            val x1 = boxesBuf.get() * scaleX
            val y1 = boxesBuf.get() * scaleY
            val x2 = boxesBuf.get() * scaleX
            val y2 = boxesBuf.get() * scaleY
            if (!score.isFinite() || score < SCORE_THRESHOLD) continue
            val left = min(x1, x2).coerceIn(0f, pageWidth.toFloat())
            val top = min(y1, y2).coerceIn(0f, pageHeight.toFloat())
            val right = max(x1, x2).coerceIn(0f, pageWidth.toFloat())
            val bottom = max(y1, y2).coerceIn(0f, pageHeight.toFloat())
            if (right - left < 8f || bottom - top < 8f) continue
            out += Detection(
                box = RectF(left, top, right, bottom),
                score = score,
                label = labels?.getOrNull(i) ?: 0,
            )
        }
        return out
    }

    private fun readInts(tensor: OnnxTensor, count: Int): IntArray {
        val out = IntArray(count)
        return runCatching {
            val longBuf = tensor.longBuffer
            if (longBuf != null) {
                val dup = longBuf.duplicate().apply { rewind() }
                for (i in 0 until min(count, dup.remaining())) out[i] = dup.get().toInt()
            } else {
                val intBuf = tensor.intBuffer.duplicate().apply { rewind() }
                for (i in 0 until min(count, intBuf.remaining())) out[i] = intBuf.get()
            }
            out
        }.getOrDefault(out)
    }

    private fun getSession(modelFile: File): OrtSession? {
        session?.let { return it }
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(min(2, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setInterOpNumThreads(1)
            runCatching { setCPUArenaAllocator(false) }
            runCatching { setMemoryPatternOptimization(false) }
        }
        return try {
            runCatching {
                val created = environment.createSession(modelFile.absolutePath, options)
                val names = created.inputNames
                imageInputName = names.firstOrNull { it.contains("image", ignoreCase = true) || it.contains("pixel", ignoreCase = true) }
                    ?: names.firstOrNull()
                origSizesInputName = names.firstOrNull { it.contains("size", ignoreCase = true) }
                session = created
                created
            }.getOrNull()
        } finally {
            runCatching { options.close() }
        }
    }

    override fun close() {
        synchronized(this) {
            runCatching { session?.close() }
            session = null
            imageInputName = null
            origSizesInputName = null
        }
    }

    companion object {
        internal const val INPUT_SIZE = 640
        internal const val SCORE_THRESHOLD = 0.42f
        internal const val IOU_NMS_THRESHOLD = 0.45f

        internal fun nonMaxSuppression(detections: List<Detection>, iouThreshold: Float): List<Detection> {
            val sorted = detections.sortedByDescending { it.score }
            val kept = ArrayList<Detection>(sorted.size)
            for (cand in sorted) {
                val suppressed = kept.any { k -> iou(k.box, cand.box) >= iouThreshold }
                if (!suppressed) kept += cand
            }
            return kept
        }

        internal fun iou(a: RectF, b: RectF): Float {
            val iw = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
            val ih = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
            val inter = iw * ih
            if (inter <= 0f) return 0f
            val areaA = (a.width() * a.height()).coerceAtLeast(1f)
            val areaB = (b.width() * b.height()).coerceAtLeast(1f)
            return inter / (areaA + areaB - inter).coerceAtLeast(1f)
        }
    }
}
