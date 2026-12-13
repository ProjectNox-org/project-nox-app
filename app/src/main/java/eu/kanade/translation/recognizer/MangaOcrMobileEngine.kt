package eu.kanade.translation.recognizer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Specialist offline Japanese crop recognizer backed by Apache-2.0 `ogkalu/manga-ocr-mobile`
 * ONNX encoder + KV-cached decoder (`encoder.onnx`, `decoder_init.onnx`, `decoder_step.onnx`).
 * Used on-demand for low-confidence vertical/stylized Japanese crops when the optional pack is installed.
 */
class MangaOcrMobileEngine(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    private var env: OrtEnvironment? = null
    private var encSession: OrtSession? = null
    private var decInitSession: OrtSession? = null
    private var decStepSession: OrtSession? = null
    private var vocab: List<String> = emptyList()
    private var clsId: Int = 2
    private var sepId: Int = 3
    private var encInputName: String = "serving_default_args_0:0"

    fun isAvailable(): Boolean = OcrModelManager.isMangaOcrPackInstalled(appContext)

    suspend fun recognizeCrop(crop: Bitmap): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isAvailable()) return@withContext null
            ensureLoaded()
            val ortEnv = env ?: return@withContext null
            val enc = encSession ?: return@withContext null
            val decInit = decInitSession ?: return@withContext null
            val decStep = decStepSession ?: return@withContext null

            val imageTensorData = preprocessSquareGrayRgb(crop)
            val hiddenArray: FloatArray
            val hiddenShape: LongArray

            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(imageTensorData), longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())).use { imgTensor ->
                enc.run(mapOf(encInputName to imgTensor)).use { encOut ->
                    val hiddenTensor = encOut[0] as? OnnxTensor ?: return@withContext null
                    hiddenShape = hiddenTensor.info.shape
                    val fb = hiddenTensor.floatBuffer
                    hiddenArray = FloatArray(fb.remaining())
                    fb.get(hiddenArray)
                }
            }

            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(hiddenArray), hiddenShape).use { hiddenTensor ->
                val skCache = FloatArray(CACHE_TOTAL_FLOATS)
                val svCache = FloatArray(CACHE_TOTAL_FLOATS)
                val ckArray: FloatArray
                val ckShape: LongArray
                val cvArray: FloatArray
                val cvShape: LongArray
                var nextId: Int

                OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(longArrayOf(clsId.toLong())), longArrayOf(1, 1)).use { clsTensor ->
                    decInit.run(
                        mapOf(
                            "encoder_hidden_states" to hiddenTensor,
                            "input_ids" to clsTensor,
                        ),
                    ).use { initOut ->
                        val logitsT = initOut[0] as OnnxTensor
                        val skT = initOut[1] as OnnxTensor
                        val svT = initOut[2] as OnnxTensor
                        val ckT = initOut[3] as OnnxTensor
                        val cvT = initOut[4] as OnnxTensor

                        nextId = argmax(logitsT.floatBuffer)
                        writeSliceIntoCache(skT.floatBuffer, skCache, slot = 0)
                        writeSliceIntoCache(svT.floatBuffer, svCache, slot = 0)

                        ckShape = ckT.info.shape
                        val ckb = ckT.floatBuffer
                        ckArray = FloatArray(ckb.remaining()).also { ckb.get(it) }

                        cvShape = cvT.info.shape
                        val cvb = cvT.floatBuffer
                        cvArray = FloatArray(cvb.remaining()).also { cvb.get(it) }
                    }
                }

                val ckTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(ckArray), ckShape)
                val cvTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cvArray), cvShape)
                try {
                    val outText = StringBuilder()
                    var pos = 2
                    while (nextId != sepId && pos < MAX_DECODE_TOKENS) {
                        val tok = vocab.getOrNull(nextId).orEmpty()
                        if (!tok.startsWith("[") && !tok.startsWith("<")) {
                            outText.append(tok)
                        }
                        val inIdT = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(longArrayOf(nextId.toLong())), longArrayOf(1, 1))
                        val posT = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(longArrayOf(pos.toLong())), longArrayOf(1, 1))
                        val skT = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(skCache), SELF_CACHE_SHAPE)
                        val svT = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(svCache), SELF_CACHE_SHAPE)
                        try {
                            decStep.run(
                                mapOf(
                                    "encoder_hidden_states" to hiddenTensor,
                                    "input_ids" to inIdT,
                                    "position_ids" to posT,
                                    "self_k_cache" to skT,
                                    "self_v_cache" to svT,
                                    "cross_k_cache" to ckTensor,
                                    "cross_v_cache" to cvTensor,
                                ),
                            ).use { stepOut ->
                                val stepLogits = stepOut[0] as OnnxTensor
                                val stepSk = stepOut[1] as OnnxTensor
                                val stepSv = stepOut[2] as OnnxTensor
                                nextId = argmax(stepLogits.floatBuffer)
                                val wSlot = pos - 1
                                writeSliceIntoCache(stepSk.floatBuffer, skCache, slot = wSlot)
                                writeSliceIntoCache(stepSv.floatBuffer, svCache, slot = wSlot)
                            }
                        } finally {
                            inIdT.close()
                            posT.close()
                            skT.close()
                            svT.close()
                        }
                        pos++
                    }
                    outText.toString().trim().takeIf { it.isNotEmpty() }
                } finally {
                    ckTensor.close()
                    cvTensor.close()
                }
            }
        }
    }

    private fun ensureLoaded() {
        if (encSession != null) return
        val dir = File(appContext.filesDir, OcrModelManager.MANGA_OCR_RELATIVE_DIR)
        val ortEnv = OrtEnvironment.getEnvironment().also { env = it }
        val threads = minOf(Runtime.getRuntime().availableProcessors().coerceAtLeast(2), 4)
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setMemoryPatternOptimization(true)
            runCatching { setCPUArenaAllocator(false) }
            runCatching { addConfigEntry("session.memory.enable_memory_arena_shrinkage", "cpu:0") }
            runCatching { addConfigEntry("session.use_env_allocators", "1") }
        }
        try {
            vocab = File(dir, "vocab.txt").readLines(Charsets.UTF_8)
            clsId = vocab.indexOf("[CLS]").takeIf { it >= 0 } ?: 2
            sepId = vocab.indexOf("[SEP]").takeIf { it >= 0 } ?: 3
            encSession = ortEnv.createSession(File(dir, "encoder.onnx").absolutePath, opts).also { s ->
                encInputName = s.inputNames.iterator().next()
            }
            decInitSession = ortEnv.createSession(File(dir, "decoder_init.onnx").absolutePath, opts)
            decStepSession = ortEnv.createSession(File(dir, "decoder_step.onnx").absolutePath, opts)
        } catch (err: Throwable) {
            releaseInternal()
            throw err
        } finally {
            opts.close()
        }
    }

    private fun preprocessSquareGrayRgb(crop: Bitmap): FloatArray {
        val side = (maxOf(crop.width, crop.height) + 16).coerceAtLeast(32)
        val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(square)
        canvas.drawColor(sampleEdgePadColor(crop))
        canvas.drawBitmap(crop, (side - crop.width) / 2f, (side - crop.height) / 2f, null)
        val scaled = Bitmap.createScaledBitmap(square, INPUT_SIZE, INPUT_SIZE, true)
        if (square !== scaled) square.recycle()
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        if (scaled !== crop) scaled.recycle()

        val plane = INPUT_SIZE * INPUT_SIZE
        val out = FloatArray(3 * plane)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 127.5f - 1.0f
            out[i] = lum
            out[plane + i] = lum
            out[2 * plane + i] = lum
        }
        return out
    }

    private fun sampleEdgePadColor(crop: Bitmap): Int {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return android.graphics.Color.WHITE
        val rs = IntArray(256)
        val gs = IntArray(256)
        val bs = IntArray(256)
        var count = 0
        val stepX = (w / 16).coerceAtLeast(1)
        val stepY = (h / 16).coerceAtLeast(1)
        fun pushPixel(px: Int) {
            if (count >= rs.size) return
            rs[count] = (px ushr 16) and 0xFF
            gs[count] = (px ushr 8) and 0xFF
            bs[count] = px and 0xFF
            count++
        }
        var x = 0
        while (x < w) {
            pushPixel(crop.getPixel(x, 0))
            if (h > 1) pushPixel(crop.getPixel(x, h - 1))
            x += stepX
        }
        var y = 0
        while (y < h) {
            pushPixel(crop.getPixel(0, y))
            if (w > 1) pushPixel(crop.getPixel(w - 1, y))
            y += stepY
        }
        if (count == 0) return android.graphics.Color.WHITE
        rs.sort(0, count)
        gs.sort(0, count)
        bs.sort(0, count)
        val mid = count / 2
        return android.graphics.Color.rgb(rs[mid], gs[mid], bs[mid])
    }

    private fun argmax(buf: FloatBuffer): Int {
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        var i = 0
        while (buf.hasRemaining()) {
            val v = buf.get()
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
            i++
        }
        return bestIdx
    }

    /**
     * Copies a `[4, 1, 4, 1, 64]` slice into `[4, 1, 4, 256, 64]` at cache index [slot].
     */
    private fun writeSliceIntoCache(sliceBuf: FloatBuffer, cache: FloatArray, slot: Int) {
        if (slot !in 0 until CACHE_SEQ_LEN) return
        val headsTotal = CACHE_LAYERS * CACHE_HEADS
        val headStride = CACHE_SEQ_LEN * CACHE_HEAD_DIM
        for (h in 0 until headsTotal) {
            val dstOffset = h * headStride + slot * CACHE_HEAD_DIM
            for (d in 0 until CACHE_HEAD_DIM) {
                if (!sliceBuf.hasRemaining()) return
                cache[dstOffset + d] = sliceBuf.get()
            }
        }
    }

    suspend fun release() = mutex.withLock {
        releaseInternal()
    }

    private fun releaseInternal() {
        runCatching { encSession?.close() }
        runCatching { decInitSession?.close() }
        runCatching { decStepSession?.close() }
        encSession = null
        decInitSession = null
        decStepSession = null
        env = null
    }

    companion object {
        private const val INPUT_SIZE = 224
        private const val MAX_DECODE_TOKENS = 64
        private const val CACHE_LAYERS = 4
        private const val CACHE_HEADS = 4
        private const val CACHE_SEQ_LEN = 256
        private const val CACHE_HEAD_DIM = 64
        private const val CACHE_TOTAL_FLOATS = CACHE_LAYERS * CACHE_HEADS * CACHE_SEQ_LEN * CACHE_HEAD_DIM
        private val SELF_CACHE_SHAPE = longArrayOf(
            CACHE_LAYERS.toLong(),
            1L,
            CACHE_HEADS.toLong(),
            CACHE_SEQ_LEN.toLong(),
            CACHE_HEAD_DIM.toLong(),
        )
    }
}
