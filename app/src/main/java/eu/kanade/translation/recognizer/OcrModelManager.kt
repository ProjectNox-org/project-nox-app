package eu.kanade.translation.recognizer

import android.content.Context
import eu.kanade.translation.detection.AotInpaintService
import eu.kanade.translation.detection.DbnetModelAsset
import eu.kanade.translation.detection.DbnetModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

enum class ModelPackState {
    BUNDLED,
    NOT_INSTALLED,
    DOWNLOADING,
    PAUSED,
    INSTALLED,
    ERROR,
}

data class OcrModelPackInfo(
    val id: String,
    val title: String,
    val subtitle: String,
    val directoryLabel: String,
    val totalBytes: Long,
    val installedBytes: Long,
    val state: ModelPackState,
    val sha256Label: String,
    val compatibleWithDevice: Boolean,
    val errorMessage: String? = null,
)

/**
 * Manages built-in bundled OCR assets as well as optional downloadable local detection,
 * specialist recognition, and inpainting packs with SHA-256 verification and atomic writes.
 */
class OcrModelManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeConnections = ConcurrentHashMap<String, HttpURLConnection>()

    private data class PackSpec(
        val id: String,
        val title: String,
        val subtitle: String,
        val relativeDir: String,
        val assets: List<DbnetModelAsset>,
        val bundled: Boolean,
        val requiresArm64: Boolean,
    )

    private val specs = listOf(
        PackSpec(
            id = PACK_PPOCR_BUNDLED,
            title = "PaddleOCR PP-OCRv6 (Embutido)",
            subtitle = "Detector + Reconhecimento ONNX (EN/PT/ES/JA/ZH) incluído no APK • Apache-2.0",
            relativeDir = "assets/models",
            assets = emptyList(),
            bundled = true,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_PPOCR_MEDIUM_V6,
            title = "PaddleOCR PP-OCRv6 Medium",
            subtitle = "Maior precisão para EN/JA/ZH; pacote opcional (~139 MB). Selecione nas preferências de OCR.",
            relativeDir = PADDLE_MEDIUM_RELATIVE_DIR,
            assets = PADDLE_MEDIUM_ASSETS,
            bundled = false,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_PPOCR_KO_V5,
            title = "PaddleOCR Coreano PP-OCRv5 Mobile",
            subtitle = "Reconhecedor Hangul/EN dedicado para Manhwas e Webtoons (~13,4 MB, Apache-2.0, ARM64 + x86_64)",
            relativeDir = "models/paddle/korean",
            assets = KOREAN_PPOCRV5_ASSETS,
            bundled = false,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_MANGA_OCR_JP,
            title = "Manga-OCR Mobile (Especialista Japonês)",
            subtitle = "Resgate offline para japonês vertical, furigana e fontes estilizadas (~64,7 MB, Apache-2.0)",
            relativeDir = MANGA_OCR_RELATIVE_DIR,
            assets = MANGA_OCR_MOBILE_ASSETS,
            bundled = false,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_BUBBLE_POP,
            title = "BubblePop (detecção de balões)",
            subtitle = "Segmentação offline de balões para refinar a máscara de remoção e separar balões (~3,8 MB, Apache-2.0)",
            relativeDir = BUBBLE_POP_RELATIVE_DIR,
            assets = BUBBLE_POP_ASSETS,
            bundled = false,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_YOLO_BUBBLE,
            title = "YOLO11n (separação de balões)",
            subtitle = "Segmentação offline por instância para manter falas de balões conectados separadas (~11,8 MB).",
            relativeDir = YOLO_BUBBLE_RELATIVE_DIR,
            assets = YOLO_BUBBLE_ASSETS,
            bundled = false,
            requiresArm64 = false,
        ),
        PackSpec(
            id = PACK_DBNET_V3,
            title = "DBNet Native v3 (ARM64)",
            subtitle = "Detector NCNN nativo para layouts angulados (~153 MB, SHA-256 verificado)",
            relativeDir = "models/dbnet-v3",
            assets = DbnetModelStore.ASSETS,
            bundled = false,
            requiresArm64 = true,
        ),
        PackSpec(
            id = PACK_AOT_INPAINT,
            title = "AOT-GAN Neural Inpainter (ARM64)",
            subtitle = "Reconstrução neural de fundo atrás de SFX/gradientes (~11,4 MB, SHA-256 verificado)",
            relativeDir = AotInpaintService.MODEL_RELATIVE_DIR,
            assets = DbnetModelStore.INPAINTER_ASSETS,
            bundled = false,
            requiresArm64 = true,
        ),
    )

    private val _packs = MutableStateFlow<List<OcrModelPackInfo>>(emptyList())
    val packs: StateFlow<List<OcrModelPackInfo>> = _packs.asStateFlow()

    private val bundledBytes by lazy {
        runCatching {
            listOf(
                "models/det/inference.onnx",
                "models/rec/inference.onnx",
                "models/rec/inference.yml",
            ).sumOf { path ->
                appContext.assets.openFd(path).use { it.length }
            }
        }.getOrDefault(31_190_469L)
    }

    init {
        refreshStatus()
    }

    fun refreshStatus() {
        val arm64 = SmartOcrEngine.isArm64Device()
        _packs.value = specs.map { spec ->
            if (spec.bundled) {
                val assetBytes = bundledBytes
                OcrModelPackInfo(
                    id = spec.id,
                    title = spec.title,
                    subtitle = spec.subtitle,
                    directoryLabel = spec.relativeDir,
                    totalBytes = assetBytes,
                    installedBytes = assetBytes,
                    state = ModelPackState.BUNDLED,
                    sha256Label = "Embutido e assinado no APK",
                    compatibleWithDevice = true,
                )
            } else {
                val dir = File(appContext.filesDir, spec.relativeDir)
                val expectedTotal = spec.assets.sumOf { it.size }
                val installedBytes = spec.assets.sumOf { asset ->
                    val f = File(dir, asset.name)
                    if (f.isFile && f.length() == asset.size) f.length() else 0L
                }
                val partBytes = spec.assets.sumOf { asset ->
                    val partFile = File(dir, "${asset.name}.part")
                    if (partFile.isFile) partFile.length().coerceAtMost(asset.size) else 0L
                }
                val isDownloading = activeJobs[spec.id]?.isActive == true
                val allPresent = installedBytes == expectedTotal && expectedTotal > 0L
                val localBytes = (installedBytes + partBytes).coerceAtMost(expectedTotal)
                val state = when {
                    isDownloading -> ModelPackState.DOWNLOADING
                    allPresent -> ModelPackState.INSTALLED
                    partBytes > 0L -> ModelPackState.PAUSED
                    else -> ModelPackState.NOT_INSTALLED
                }
                OcrModelPackInfo(
                    id = spec.id,
                    title = spec.title,
                    subtitle = spec.subtitle,
                    directoryLabel = dir.absolutePath,
                    totalBytes = expectedTotal,
                    installedBytes = if (allPresent) installedBytes else localBytes,
                    state = state,
                    sha256Label = spec.assets.firstOrNull()?.sha256?.take(12)?.plus("...") ?: "SHA-256",
                    compatibleWithDevice = !spec.requiresArm64 || arm64,
                )
            }
        }
    }

    fun downloadPack(packId: String) {
        val spec = specs.firstOrNull { it.id == packId && !it.bundled } ?: return
        if (activeJobs.containsKey(packId)) return
        val dir = File(appContext.filesDir, spec.relativeDir).apply { mkdirs() }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var terminalError: String? = null
            updatePackState(packId, ModelPackState.DOWNLOADING, error = null)
            refreshStatus()
            try {
                for (asset in spec.assets) {
                    coroutineContext.ensureActive()
                    val target = File(dir, asset.name)
                    if (target.isFile && target.length() == asset.size && sha256Of(target) { coroutineContext.ensureActive() } == asset.sha256) {
                        continue
                    }
                    val partFile = File(dir, "${asset.name}.part")
                    val downloadAsset = {
                        downloadAndVerifyAsset(
                            packId = packId,
                            asset = asset,
                            partFile = partFile,
                            target = target,
                            checkCancelled = { coroutineContext.ensureActive() },
                            onProgress = { refreshStatus() },
                        )
                    }
                    if (spec.id == PACK_DBNET_V3) {
                        DbnetModelStore.withAssetLock(dir, asset.name, downloadAsset)
                    } else {
                        downloadAsset()
                    }
                }
                _modelPackChanges.update { it + 1 }
            } catch (err: Throwable) {
                if (err !is CancellationException && coroutineContext.isActive) {
                    terminalError = err.message ?: "Erro ao baixar modelo"
                }
            } finally {
                activeConnections.remove(packId)?.disconnect()
                coroutineContext[Job]?.let { activeJobs.remove(packId, it) }
                refreshStatus()
                terminalError?.let { error ->
                    val hasPartial = spec.assets.any { asset ->
                        File(dir, "${asset.name}.part").let { it.isFile && it.length() > 0L }
                    }
                    updatePackState(
                        packId,
                        if (hasPartial) ModelPackState.PAUSED else ModelPackState.ERROR,
                        error = error,
                    )
                }
            }
        }
        if (activeJobs.putIfAbsent(packId, job) == null) {
            // A lazy job cancelled before entering its body never executes finally.
            job.invokeOnCompletion {
                if (activeJobs.remove(packId, job)) refreshStatus()
            }
            job.start()
        } else {
            job.cancel()
        }
    }

    fun pauseOrCancel(packId: String) {
        activeJobs[packId]?.cancel()
        activeConnections[packId]?.disconnect()
        refreshStatus()
    }

    fun removePack(packId: String) {
        if (activeJobs.containsKey(packId)) {
            pauseOrCancel(packId)
            return
        }
        val spec = specs.firstOrNull { it.id == packId && !it.bundled } ?: return
        val dir = File(appContext.filesDir, spec.relativeDir)
        if (dir.exists()) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile) file.delete()
            }
        }
        refreshStatus()
        _modelPackChanges.update { it + 1 }
    }

    fun totalOptionalStorageBytes(): Long = _packs.value
        .filter { it.id != PACK_PPOCR_BUNDLED }
        .sumOf { it.installedBytes }

    private fun downloadAndVerifyAsset(
        packId: String,
        asset: DbnetModelAsset,
        partFile: File,
        target: File,
        checkCancelled: () -> Unit,
        onProgress: () -> Unit,
    ) {
        var written = partFile.length().takeIf { partFile.isFile } ?: 0L
        if (written > asset.size) {
            partFile.delete()
            written = 0L
        }
        if (written == asset.size) {
            if (sha256Of(partFile, checkCancelled) == asset.sha256) {
                Files.move(
                    partFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                onProgress()
                return
            }
            partFile.delete()
            written = 0L
        }
        checkCancelled()

        val conn = (URL(asset.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("Accept-Encoding", "identity")
        }
        activeConnections[packId] = conn
        try {
            checkCancelled()
            val digest = MessageDigest.getInstance("SHA-256")
            if (written > 0L) conn.setRequestProperty("Range", "bytes=$written-")
            val responseCode = conn.responseCode
            val resumed = written > 0L && responseCode == HttpURLConnection.HTTP_PARTIAL &&
                conn.getHeaderField("Content-Range")?.startsWith("bytes $written-") == true
            if (written > 0L && !resumed) {
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    partFile.delete()
                    written = 0L
                } else if (responseCode == HttpURLConnection.HTTP_PARTIAL || responseCode == 416) {
                    activeConnections.remove(packId, conn)
                    conn.disconnect()
                    check(partFile.delete() || !partFile.exists()) { "Unable to restart partial download" }
                    downloadAndVerifyAsset(packId, asset, partFile, target, checkCancelled, onProgress)
                    return
                }
            }
            if (responseCode !in 200..299) error("Download failed (HTTP $responseCode)")
            if (resumed) {
                partFile.inputStream().use { existing ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = existing.read(buf)
                        if (read < 0) break
                        if (read > 0) digest.update(buf, 0, read)
                    }
                }
            }
            var lastReportedBytes = written
            conn.inputStream.use { input ->
                val rawOutput = java.io.FileOutputStream(partFile, resumed)
                val output = java.io.BufferedOutputStream(rawOutput)
                try {
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        checkCancelled()
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        written += read
                        if (written > asset.size) {
                            partFile.delete()
                            error("Arquivo maior que o tamanho esperado")
                        }
                        digest.update(buf, 0, read)
                        output.write(buf, 0, read)
                        if (written - lastReportedBytes >= DOWNLOAD_PROGRESS_STEP_BYTES) {
                            onProgress()
                            lastReportedBytes = written
                        }
                    }
                    output.flush()
                    rawOutput.fd.sync()
                } finally {
                    output.close()
                }
            }
            if (written != asset.size) {
                error("Download incompleto de ${asset.name}; tente retomar.")
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != asset.sha256) {
                partFile.delete()
                error("Falha SHA-256 em ${asset.name}")
            }
            Files.move(
                partFile.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            onProgress()
        } finally {
            activeConnections.remove(packId, conn)
            conn.disconnect()
        }
    }

    private fun sha256Of(file: File, checkCancelled: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun updatePackState(packId: String, state: ModelPackState, error: String?) {
        _packs.value = _packs.value.map {
            if (it.id == packId) it.copy(state = state, errorMessage = error) else it
        }
    }

    companion object {
        private val _modelPackChanges = MutableStateFlow(0L)
        val modelPackChanges: StateFlow<Long> = _modelPackChanges.asStateFlow()
        private const val DOWNLOAD_PROGRESS_STEP_BYTES = 1_048_576L
        const val PACK_PPOCR_BUNDLED = "ppocr_v6_bundled"
        const val PACK_PPOCR_KO_V5 = "ppocr_korean_v5"
        const val PACK_PPOCR_MEDIUM_V6 = "ppocr_medium_v6"
        const val PACK_MANGA_OCR_JP = "manga_ocr_mobile_jp"
        const val PACK_DBNET_V3 = "dbnet_v3_native"
        const val PACK_AOT_INPAINT = "aot_gan_inpainter"
        const val PACK_BUBBLE_POP = "bubble_pop_detector"
        const val PACK_YOLO_BUBBLE = "yolo_bubble_segmentation"

        const val MANGA_OCR_RELATIVE_DIR = "models/manga-ocr-mobile"
        const val PADDLE_MEDIUM_RELATIVE_DIR = "models/paddle-medium-v6"
        const val BUBBLE_POP_RELATIVE_DIR = "models/bubble-pop"
        private const val BUBBLE_POP_REV = "4d061822eb75994f8d9cc9c610d518654a8e4df0"
        const val YOLO_BUBBLE_RELATIVE_DIR = "models/yolo-bubble"
        private const val YOLO_BUBBLE_REV = "6839b4ea9d95be14f5bbd21ac675d92a7da95ed0"
        private const val PADDLE_DET_REV = "61323801669c338b7891481ec7bac61ce31b576a"
        private const val PADDLE_REC_REV = "50c7eacafc52fa7bcf4194e8cd08e46f8558504b"

        val BUBBLE_POP_ASSETS = listOf(
            DbnetModelAsset(
                name = "model.onnx",
                url = "https://raw.githubusercontent.com/letmutex/bubble-pop/$BUBBLE_POP_REV/web-demo/assets/model.onnx",
                size = 3_752_020L,
                sha256 = "6a3973677f55b4cac1618714e0565af5f41c9a2158068353abd98e115de4e319",
            ),
        )

        val YOLO_BUBBLE_ASSETS = listOf(
            DbnetModelAsset(
                name = "manga109_segmentation_bubble_1024.onnx",
                url = "https://huggingface.co/mednasserallah/manga109-segmentation-bubble-onnx/resolve/$YOLO_BUBBLE_REV/manga109_segmentation_bubble_1024.onnx",
                size = 11_845_329L,
                sha256 = "593cae61f4c9ffc773fee34d55c28069390d19415c24dc04600f983311618ea3",
            ),
        )

        val PADDLE_MEDIUM_ASSETS = listOf(
            DbnetModelAsset(
                name = "det.onnx",
                url = "https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_det_onnx/resolve/$PADDLE_DET_REV/inference.onnx",
                size = 62_032_837L,
                sha256 = "eb13b44b25bb36f89528b68720af8a61d9cf381176107f465db1757b65d086e1",
            ),
            DbnetModelAsset(
                name = "rec.onnx",
                url = "https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_rec_onnx/resolve/$PADDLE_REC_REV/inference.onnx",
                size = 76_554_979L,
                sha256 = "9c09abf0957f7968c7586464b7397b84ad2387a0497a351af40e9acc71b673ba",
            ),
            DbnetModelAsset(
                name = "rec.yml",
                url = "https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_rec_onnx/resolve/$PADDLE_REC_REV/inference.yml",
                size = 150_580L,
                sha256 = "991b700facf5b50a7de193468207d5f4255b538dde0d312ae3b7c7a9b6873129",
            ),
        )

        fun isPaddleMediumInstalled(context: Context): Boolean =
            assetsInstalled(context, PADDLE_MEDIUM_RELATIVE_DIR, PADDLE_MEDIUM_ASSETS)

        fun isBubblePopInstalled(context: Context): Boolean =
            assetsInstalled(context, BUBBLE_POP_RELATIVE_DIR, BUBBLE_POP_ASSETS)

        fun isYoloBubbleInstalled(context: Context): Boolean =
            assetsInstalled(context, YOLO_BUBBLE_RELATIVE_DIR, YOLO_BUBBLE_ASSETS)

        fun bubblePopModelFile(context: Context): File =
            File(context.applicationContext.filesDir, "$BUBBLE_POP_RELATIVE_DIR/model.onnx")

        fun yoloBubbleModelFile(context: Context): File =
            File(context.applicationContext.filesDir, "$YOLO_BUBBLE_RELATIVE_DIR/${YOLO_BUBBLE_ASSETS.single().name}")

        private fun assetsInstalled(context: Context, dirName: String, assets: List<DbnetModelAsset>): Boolean {
            val dir = File(context.applicationContext.filesDir, dirName)
            return assets.all { asset -> File(dir, asset.name).let { it.isFile && it.length() == asset.size } }
        }

        val KOREAN_PPOCRV5_ASSETS = listOf(
            DbnetModelAsset(
                name = "inference.onnx",
                url = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/korean/rec.onnx",
                size = 13_401_252L,
                sha256 = "322f140154c820fcb83c3d24cfe42c9ec70dd1a1834163306a7338136e4f1eaa",
            ),
            DbnetModelAsset(
                name = "dict.txt",
                url = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/korean/dict.txt",
                size = 47_451L,
                sha256 = "a88071c68c01707489baa79ebe0405b7beb5cca229f4fc94cc3ef992328802d7",
            ),
        )

        val MANGA_OCR_MOBILE_ASSETS = listOf(
            DbnetModelAsset(
                name = "encoder.onnx",
                url = "https://huggingface.co/ogkalu/manga-ocr-mobile/resolve/main/encoder.onnx",
                size = 17_070_003L,
                sha256 = "d1fb455a07c1508cc56a4f4e15e2ed74aca9a4d78fd220ecc0ff39625d67e1b3",
            ),
            DbnetModelAsset(
                name = "decoder_init.onnx",
                url = "https://huggingface.co/ogkalu/manga-ocr-mobile/resolve/main/decoder_init.onnx",
                size = 24_875_052L,
                sha256 = "612f97e22848620fb36fcac611467689cb4213d91f2d84f6a19042ad57d475f1",
            ),
            DbnetModelAsset(
                name = "decoder_step.onnx",
                url = "https://huggingface.co/ogkalu/manga-ocr-mobile/resolve/main/decoder_step.onnx",
                size = 22_776_797L,
                sha256 = "a244b814a3a669190f9eae737960997633597cfa055fa186347e872bee834bc9",
            ),
            DbnetModelAsset(
                name = "vocab.txt",
                url = "https://huggingface.co/ogkalu/manga-ocr-mobile/resolve/main/vocab.txt",
                size = 37_193L,
                sha256 = "879d9a69df070dbdf143f64bb3daf73d367741980f18a2f6d08a12e68a598a11",
            ),
        )

        fun isKoreanPaddlePackInstalled(context: Context): Boolean {
            val dir = File(context.applicationContext.filesDir, "models/paddle/korean")
            return KOREAN_PPOCRV5_ASSETS.all { asset ->
                val f = File(dir, asset.name)
                f.isFile && f.length() == asset.size
            }
        }

        fun isMangaOcrPackInstalled(context: Context): Boolean {
            val dir = File(context.applicationContext.filesDir, MANGA_OCR_RELATIVE_DIR)
            return MANGA_OCR_MOBILE_ASSETS.all { asset ->
                val f = File(dir, asset.name)
                f.isFile && f.length() == asset.size
            }
        }
    }
}
