package eu.kanade.translation.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.StatFs
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Explicit lifecycle state of an individual pre-rendered translated page (Point 03.5).
 * `COMPLETED` means the rasterized image + manifest entry were atomically committed and verified.
 */
@Serializable
enum class RenderedPageState {
    PENDING,
    OCR,
    TRANSLATING,
    CLEANING,
    RENDERING,
    WRITING,
    COMPLETED,
    PARTIAL,
    FAILED,
    CANCELLED,
}

@Serializable
data class RenderedPageEntry(
    val pageKey: String,
    val pageIndex: Int,
    val state: RenderedPageState = RenderedPageState.PENDING,
    val renderedFileName: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val blocksTotal: Int = 0,
    val blocksRendered: Int = 0,
    val errorReason: String? = null,
)

@Serializable
data class TranslatedChapterManifest(
    val pipelineVersion: Int = CURRENT_PIPELINE_VERSION,
    val sourceLanguage: String = "",
    val targetLanguage: String = "",
    val translatorEngine: String = "",
    val ocrEngine: String = "",
    val fontId: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val pages: Map<String, RenderedPageEntry> = emptyMap(),
) {
    companion object {
        const val CURRENT_PIPELINE_VERSION = 2
    }
}

/**
 * Manages materialized translated chapter images separately from downloaded originals (`translated_v2/`).
 * - Never modifies or deletes original downloaded chapter pages.
 * - Uses temporary writes + decode verification before atomic commit (`COMPLETED`).
 * - Exposes lookup methods consumed by both the Reader (zero UI-thread typesetting) and
 *   Telegram Cloud upload (uploading pre-rendered artifacts).
 */
class TranslatedChapterStore(
    private val context: Context?,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    fun chapterDirName(chapterName: String, chapterScanlator: String?): String {
        val cleanName = chapterName.ifBlank { "Chapter" }
        val base = if (!chapterScanlator.isNullOrBlank()) "${chapterScanlator}_$cleanName" else cleanName
        return DiskUtil.buildValidFilename(base)
    }

    fun getOrCreateChapterDir(
        mangaTranslationDir: UniFile,
        chapterName: String,
        chapterScanlator: String?,
    ): UniFile? = runCatching {
        val root = mangaTranslationDir.findFile(RENDERED_ROOT_DIR)
            ?: mangaTranslationDir.createDirectory(RENDERED_ROOT_DIR)
            ?: return@runCatching null
        val key = chapterDirName(chapterName, chapterScanlator)
        root.findFile(key) ?: root.createDirectory(key)
    }.getOrNull()

    fun findChapterDir(
        mangaTranslationDir: UniFile?,
        chapterName: String,
        chapterScanlator: String?,
    ): UniFile? {
        if (mangaTranslationDir == null) return null
        val root = mangaTranslationDir.findFile(RENDERED_ROOT_DIR) ?: return null
        return root.findFile(chapterDirName(chapterName, chapterScanlator))
    }

    fun readManifest(chapterDir: UniFile): TranslatedChapterManifest? = runCatching {
        val manifestFile = chapterDir.findFile(MANIFEST_FILE_NAME) ?: return null
        val raw = manifestFile.openInputStream().bufferedReader().use { it.readText() }
        json.decodeFromString(TranslatedChapterManifest.serializer(), raw)
    }.getOrNull()

    fun writeManifest(chapterDir: UniFile, manifest: TranslatedChapterManifest): Boolean = runCatching {
        val payload = json.encodeToString(manifest).encodeToByteArray()
        writeBytesAtomic(chapterDir, MANIFEST_FILE_NAME, payload)
        true
    }.getOrDefault(false)

    fun commitRenderedBitmap(
        chapterDir: UniFile,
        pageKey: String,
        pageIndex: Int,
        bitmap: Bitmap,
        blocksTotal: Int,
        blocksRendered: Int,
    ): RenderedPageEntry {
        val outStream = ByteArrayOutputStream(256 * 1024)
        val format = webpFormat()
        val encoded = bitmap.compress(format, 92, outStream)
        check(encoded) { "Failed to encode rendered page $pageKey" }
        val bytes = outStream.toByteArray()
        check(bytes.isNotEmpty()) { "Encoded rendered page is empty for $pageKey" }
        check(hasSufficientDiskSpace(chapterDir, bytes.size.toLong())) {
            "Espaço insuficiente em armazenamento para salvar página traduzida ($pageKey)"
        }

        val fileName = renderedPageFileName(pageIndex)
        writeBytesAtomic(chapterDir, fileName, bytes)

        val committed = chapterDir.findFile(fileName)
            ?: throw IOException("Committed rendered file missing for $pageKey")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        committed.openInputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) {
            "Committed rendered image failed verification ($fileName)"
        }

        val state = if (blocksTotal > 0 && blocksRendered < blocksTotal && blocksRendered > 0) {
            RenderedPageState.PARTIAL
        } else {
            RenderedPageState.COMPLETED
        }
        return RenderedPageEntry(
            pageKey = pageKey,
            pageIndex = pageIndex,
            state = state,
            renderedFileName = fileName,
            width = bounds.outWidth,
            height = bounds.outHeight,
            blocksTotal = blocksTotal,
            blocksRendered = blocksRendered,
        )
    }

    fun findRenderedPageFile(
        mangaTranslationDir: UniFile?,
        chapterName: String,
        chapterScanlator: String?,
        pageKey: String,
        pageIndex: Int,
    ): UniFile? {
        val dir = findChapterDir(mangaTranslationDir, chapterName, chapterScanlator) ?: return null
        val manifest = readManifest(dir)
        val entry = manifest?.pages?.get(pageKey)
        if (entry != null) {
            if (entry.state != RenderedPageState.COMPLETED && entry.state != RenderedPageState.PARTIAL) {
                return null
            }
            val fileName = entry.renderedFileName ?: return null
            return dir.findFile(fileName)?.takeIf { it.isFile && it.length() > 0L }
        }
        // Fallback when manifest entry for exact pageKey wasn't found by name
        return dir.findFile(renderedPageFileName(pageIndex))?.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Builds an O(1) lookup for pre-rendered chapter pages so [DownloadPageLoader] opens
     * chapter directory, manifest JSON, and SAF/UniFile listing only ONCE per chapter open
     * instead of O(N) disk/SAF walks on long webtoons.
     */
    fun createRenderedPageLookup(
        mangaTranslationDir: UniFile?,
        chapterName: String,
        chapterScanlator: String?,
    ): (pageKey: String, pageIndex: Int) -> (() -> InputStream)? {
        val dir = findChapterDir(mangaTranslationDir, chapterName, chapterScanlator)
            ?: return { _, _ -> null }
        val manifest = readManifest(dir)
        val filesByName = dir.listFiles()
            .orEmpty()
            .asSequence()
            .filter { it.isFile && it.length() > 0L && !it.name.isNullOrBlank() }
            .associateBy { it.name!! }
        return { pageKey, pageIndex ->
            val entry = manifest?.pages?.get(pageKey)
            val resolvedFile = if (entry != null) {
                if (entry.state == RenderedPageState.COMPLETED || entry.state == RenderedPageState.PARTIAL) {
                    entry.renderedFileName?.let { filesByName[it] }
                } else {
                    null
                }
            } else {
                filesByName[renderedPageFileName(pageIndex)]
            }
            resolvedFile?.let(::openRenderedStream)
        }
    }

    fun getRenderedChapterFiles(
        mangaTranslationDir: UniFile?,
        chapterName: String,
        chapterScanlator: String?,
    ): List<UniFile> {
        val dir = findChapterDir(mangaTranslationDir, chapterName, chapterScanlator) ?: return emptyList()
        val manifest = readManifest(dir)
        if (manifest != null && manifest.pages.isNotEmpty()) {
            val ordered = manifest.pages.values
                .filter { it.state == RenderedPageState.COMPLETED || it.state == RenderedPageState.PARTIAL }
                .sortedBy { it.pageIndex }
                .mapNotNull { entry ->
                    entry.renderedFileName?.let { name -> dir.findFile(name) }?.takeIf { it.isFile && it.length() > 0L }
                }
            if (ordered.isNotEmpty()) return ordered
        }
        return dir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name?.startsWith("page_") == true && it.length() > 0L }
            .sortedBy { it.name.orEmpty() }
    }

    fun openRenderedStream(file: UniFile): () -> InputStream = { file.openInputStream() }

    fun deleteRenderedChapter(
        mangaTranslationDir: UniFile?,
        chapterName: String,
        chapterScanlator: String?,
    ): Boolean {
        val dir = findChapterDir(mangaTranslationDir, chapterName, chapterScanlator) ?: return false
        return dir.delete()
    }

    internal fun writeBytesAtomic(dir: UniFile, targetName: String, payload: ByteArray) {
        val filePath = dir.filePath
        if (!filePath.isNullOrBlank()) {
            val wroteDirect = runCatching {
                val nativeDir = File(filePath)
                if (!nativeDir.exists() && !nativeDir.mkdirs()) return@runCatching false
                val tmp = File(nativeDir, "$targetName.tmp")
                val target = File(nativeDir, targetName)
                try {
                    tmp.outputStream().use {
                        it.write(payload)
                        it.fd.sync()
                    }
                    if (!tmp.renameTo(target)) {
                        target.delete()
                        if (!tmp.renameTo(target)) {
                            target.writeBytes(payload)
                            tmp.delete()
                        }
                    }
                    target.isFile && target.length() == payload.size.toLong()
                } catch (_: Throwable) {
                    runCatching { tmp.delete() }
                    false
                }
            }.getOrDefault(false)
            if (wroteDirect) return
        }

        val tmpName = "$targetName.tmp"
        runCatching { dir.findFile(tmpName)?.delete() }
        val tmpUni = runCatching { dir.createFile(tmpName) }.getOrNull()
        if (tmpUni != null) {
            writeUniFileBytes(tmpUni, payload)
            runCatching { dir.findFile(targetName)?.delete() }
            if (runCatching { tmpUni.renameTo(targetName) }.getOrDefault(false) &&
                dir.findFile(targetName)?.length() == payload.size.toLong()
            ) {
                return
            }
            val directTarget = dir.findFile(targetName)
                ?: dir.createFile(targetName)
                ?: throw IOException("Unable to create file $targetName")
            writeUniFileBytes(directTarget, payload)
            runCatching { tmpUni.delete() }
            return
        }

        // Some DocumentProviders disallow arbitrary `.tmp` extensions; write directly to targetName.
        runCatching { dir.findFile(targetName)?.delete() }
        val directTarget = dir.createFile(targetName) ?: throw IOException("Unable to create file $targetName")
        writeUniFileBytes(directTarget, payload)
    }

    private fun writeUniFileBytes(file: UniFile, payload: ByteArray) {
        val stream = (context?.contentResolver?.openOutputStream(file.uri, "wt")) ?: file.openOutputStream()
        stream.use {
            it.write(payload)
            it.flush()
        }
    }

    private fun hasSufficientDiskSpace(dir: UniFile, neededBytes: Long): Boolean {
        val path = dir.filePath ?: return true
        val statDir = File(path).let { if (it.exists()) it else it.parentFile } ?: return true
        val usable = runCatching {
            val stat = StatFs(statDir.absolutePath)
            stat.availableBytes
        }.getOrElse { statDir.usableSpace }
        return usable <= 0L || usable >= neededBytes + MIN_FREE_SPACE_RESERVE_BYTES
    }

    companion object {
        const val RENDERED_ROOT_DIR = "translated_v2"
        const val MANIFEST_FILE_NAME = "manifest.json"
        private const val MIN_FREE_SPACE_RESERVE_BYTES = 16L * 1024L * 1024L

        fun renderedPageFileName(pageIndex: Int): String =
            "page_${pageIndex.coerceAtLeast(0).toString().padStart(4, '0')}.webp"

        @Suppress("DEPRECATION")
        private fun webpFormat(): Bitmap.CompressFormat =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
    }
}
