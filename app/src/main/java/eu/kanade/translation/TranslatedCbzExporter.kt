package eu.kanade.translation

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.translation.data.RenderedPageState
import eu.kanade.translation.data.TranslatedChapterStore
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.data.TranslationProvider
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.presentation.TranslatedPageRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Exports or atomically bakes maximum-quality translated `.cbz` archives by combining RAW chapter
 * pages with saved [TranslatedChapterStore] bitmaps, on-demand [TranslatedPageRenderer] output,
 * and untouched zero-text pages so exported archives always keep 100% of chapter pages in order.
 */
@OptIn(ExperimentalSerializationApi::class)
class TranslatedCbzExporter(
    private val context: Context,
    private val storageManager: StorageManager = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val translationProvider: TranslationProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val translationPreferences: TranslationPreferences = Injekt.get(),
) {

    data class ExportResult(
        val exportFile: UniFile,
        val displayPath: String,
        val pageCount: Int,
        val shareUri: Uri?,
    )

    private val renderedStore = TranslatedChapterStore(context)
    private val bakeMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Generates a translated `.cbz` under `<base>/exports/<manga>/<chapter> [Traduzido].cbz`
     * without modifying the original downloaded RAW or `.json` translation data.
     */
    suspend fun exportTranslatedCbz(manga: Manga, chapter: Chapter): ExportResult? = withContext(Dispatchers.IO) {
        val source = sourceManager.getOrStub(manga.source)
        val tmpZip = createTempZipFile("export-${chapter.id}")
        var shareCopy: File? = null
        try {
            val pageCount = buildTranslatedZip(manga, chapter, source, tmpZip)
            if (pageCount <= 0 || !validateZipArchive(tmpZip, pageCount)) {
                return@withContext null
            }
            val exportsRoot = storageManager.getExportsDirectory() ?: return@withContext null
            val mangaDir = exportsRoot.createDirectory(DiskUtil.buildValidFilename(manga.title))
                ?: return@withContext null
            val targetName = "${DiskUtil.buildValidFilename(chapter.name)} [Traduzido].cbz"
            val destFile = writeUniFileFromTemp(mangaDir, targetName, tmpZip) ?: return@withContext null

            val shareDir = File(context.cacheDir, "shared_cbz").apply { mkdirs() }
            shareCopy = File(shareDir, targetName)
            tmpZip.copyTo(shareCopy, overwrite = true)
            val shareUri = runCatching { shareCopy.getUriCompat(context) }.getOrNull()

            ExportResult(
                exportFile = destFile,
                displayPath = destFile.displayablePath,
                pageCount = pageCount,
                shareUri = shareUri,
            )
        } finally {
            tmpZip.delete()
        }
    }

    /**
     * Atomically writes the rendered translation directly into the downloaded chapter archive/folder.
     * Validates the staged output before swapping so partial failures restore the backup cleanly.
     */
    suspend fun bakeTranslationIntoDownloadedCbzAtomic(
        manga: Manga,
        chapter: Chapter,
    ): Boolean = withContext(Dispatchers.IO) {
        bakeMutex.withLock {
            val source = sourceManager.getOrStub(manga.source)
            val chapterPath = downloadProvider.findChapterDir(
                chapter.name,
                chapter.scanlator,
                chapter.url,
                manga.title,
                source,
            ) ?: return@withLock false

            val tmpZip = createTempZipFile("bake-${chapter.id}")
            try {
                val pageCount = buildTranslatedZip(manga, chapter, source, tmpZip)
                if (pageCount <= 0 || !validateZipArchive(tmpZip, pageCount)) {
                    return@withLock false
                }
                if (chapterPath.isFile) {
                    val localPath = chapterPath.filePath?.let(::File)
                    if (localPath != null && localPath.isFile) {
                        return@withLock swapLocalFileAtomic(tmpZip, localPath, pageCount)
                    }
                    val parent = chapterPath.parentFile ?: return@withLock false
                    val name = chapterPath.name ?: return@withLock false
                    return@withLock writeUniFileFromTemp(parent, name, tmpZip) != null
                } else {
                    return@withLock replaceDirectoryFromZipAtomic(chapterPath, tmpZip, pageCount)
                }
            } finally {
                tmpZip.delete()
            }
        }
    }

    private fun buildTranslatedZip(
        manga: Manga,
        chapter: Chapter,
        source: Source,
        destZip: File,
    ): Int {
        val rawPath = resolveReadableChapterPath(manga, chapter, source) ?: return 0
        val pagesMap = loadTranslationPagesMap(manga, chapter, source)
        val mangaTransDir = translationProvider.findMangaDir(manga.title, source)
        val renderedChapterDir = renderedStore.findChapterDir(mangaTransDir, chapter.name, chapter.scanlator)
        val manifest = renderedChapterDir?.let { renderedStore.readManifest(it) }
        val options = currentRenderOptions()
        val archiveReadLock = Any()

        return openOrderedSourcePages(rawPath).use { sourcePages ->
            if (sourcePages.entries.isEmpty()) return@use 0
            ZipOutputStream(destZip.outputStream().buffered()).use { zipOut ->
                sourcePages.entries.forEachIndexed { idx, (pageKey, openRaw) ->
                    val prefix = (idx + 1).toString().padStart(4, '0')
                    val preRenderedEntry = manifest?.pages?.get(pageKey)?.takeIf {
                        (it.state == RenderedPageState.COMPLETED || it.state == RenderedPageState.PARTIAL) &&
                            !it.renderedFileName.isNullOrBlank()
                    }
                    val preRenderedFile = preRenderedEntry?.renderedFileName?.let { renderedChapterDir?.findFile(it) }
                        ?.takeIf { it.isFile && it.length() > 0L }

                    if (preRenderedFile != null) {
                        val ext = preRenderedFile.name.orEmpty().substringAfterLast('.', "webp").ifBlank { "webp" }
                        zipOut.putNextEntry(ZipEntry("$prefix.$ext"))
                        preRenderedFile.openInputStream().use { it.copyTo(zipOut) }
                        zipOut.closeEntry()
                        return@forEachIndexed
                    }

                    val pageTranslation = pagesMap[pageKey]
                    val hasRenderable = pageTranslation != null && pageTranslation.blocks.any {
                        normalizeTranslationText(it.translation).isNotEmpty() ||
                            (it.eraseOnly && !it.aotPatchBase64.isNullOrBlank())
                    }
                    if (hasRenderable && pageTranslation != null) {
                        val tmpSrc = File.createTempFile("cbz-src-$idx-", ".img", context.cacheDir)
                        try {
                            synchronized(archiveReadLock) {
                                openRaw().use { inp -> tmpSrc.outputStream().use { out -> inp.copyTo(out) } }
                            }
                            val rendered = TranslatedPageRenderer.renderPage(
                                context = context,
                                openSourceStream = { tmpSrc.inputStream() },
                                page = pageTranslation,
                                options = options,
                            )
                            if (rendered != null) {
                                try {
                                    zipOut.putNextEntry(ZipEntry("$prefix.webp"))
                                    rendered.bitmap.compress(webpFormat(), 92, zipOut)
                                    zipOut.closeEntry()
                                    return@forEachIndexed
                                } finally {
                                    rendered.bitmap.recycle()
                                }
                            }
                        } finally {
                            tmpSrc.delete()
                        }
                    }

                    val rawExt = pageKey.substringAfterLast('.', "jpg").lowercase().ifBlank { "jpg" }
                    zipOut.putNextEntry(ZipEntry("$prefix.$rawExt"))
                    synchronized(archiveReadLock) {
                        openRaw().use { it.copyTo(zipOut) }
                    }
                    zipOut.closeEntry()
                }
            }
            sourcePages.entries.size
        }
    }

    private fun currentRenderOptions(): TranslatedPageRenderer.RenderOptions {
        val font = TranslationFont.fromPreferenceValue(
            runCatching { translationPreferences.translationFont().get() }.getOrDefault(3),
        )
        return TranslatedPageRenderer.RenderOptions(
            font = font,
            fontPerBalloonType = runCatching { translationPreferences.fontPerBalloonType().get() }.getOrDefault(true),
            contourFitting = runCatching { translationPreferences.balloonContourFitting().get() }.getOrDefault(true),
            blendLettering = runCatching { translationPreferences.blendLetteringIntoArt().get() }.getOrDefault(false),
        )
    }

    private fun loadTranslationPagesMap(
        manga: Manga,
        chapter: Chapter,
        source: Source,
    ): Map<String, PageTranslation> {
        val file = translationProvider.findTranslationFile(
            chapter.name,
            chapter.scanlator,
            manga.title,
            source,
        ) ?: return emptyMap()
        return runCatching {
            file.openInputStream().buffered().use { input ->
                json.decodeFromStream<Map<String, PageTranslation>>(input)
            }
        }.getOrElse { emptyMap() }
    }

    private fun resolveReadableChapterPath(
        manga: Manga,
        chapter: Chapter,
        source: Source,
    ): UniFile? {
        downloadProvider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            manga.title,
            source,
        )?.let { return it }

        val localSource = source as? LocalSource ?: return null
        val sChapter = SChapter.create().apply {
            url = chapter.url
            name = chapter.name
        }
        return runCatching {
            when (val format = localSource.getFormat(sChapter)) {
                is Format.Directory -> format.file
                is Format.Archive -> format.file
                is Format.Epub, is Format.Pdf -> null
            }
        }.getOrNull()
    }

    private class OrderedPages(
        val entries: List<Pair<String, () -> InputStream>>,
        private val closeable: Closeable? = null,
    ) : Closeable {
        override fun close() {
            closeable?.close()
        }
    }

    private fun openOrderedSourcePages(chapterPath: UniFile): OrderedPages {
        if (chapterPath.isFile) {
            val reader = chapterPath.archiveReader(context)
            try {
                val pages = reader.useEntries { entries ->
                    entries.filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                        .map { entry -> Pair(entry.name) { reader.getInputStream(entry.name)!! } }
                        .toList()
                }
                return OrderedPages(pages, reader)
            } catch (t: Throwable) {
                reader.close()
                throw t
            }
        }
        val files = chapterPath.listFiles().orEmpty()
            .filter { ImageUtil.isImage(it.name) }
            .sortedWith { f1, f2 -> (f1.name.orEmpty()).compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty()) }
            .map { entry -> Pair(entry.name.orEmpty()) { entry.openInputStream() } }
        return OrderedPages(files)
    }

    private fun createTempZipFile(prefix: String): File {
        val dir = File(context.cacheDir, "cbz_stage").apply { mkdirs() }
        return File(dir, "$prefix-${System.nanoTime()}.cbz.tmp")
    }

    @Suppress("DEPRECATION")
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }

    internal fun validateZipArchive(zipFile: File, expectedCount: Int): Boolean {
        if (!zipFile.isFile || zipFile.length() <= 0L || expectedCount <= 0) return false
        return runCatching {
            var count = 0
            val buf = ByteArray(8192)
            ZipInputStream(zipFile.inputStream().buffered()).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    if (entry.isDirectory) continue
                    var bytesRead = 0L
                    while (true) {
                        val n = zin.read(buf)
                        if (n <= 0) break
                        bytesRead += n
                    }
                    if (bytesRead <= 0L) return@runCatching false
                    count++
                }
            }
            count == expectedCount
        }.getOrDefault(false)
    }

    internal fun swapLocalFileAtomic(
        stagedZip: File,
        targetFile: File,
        expectedCount: Int,
        simulateSwapFailure: Boolean = false,
    ): Boolean {
        if (!validateZipArchive(stagedZip, expectedCount)) return false
        val parent = targetFile.parentFile ?: return false
        val bakFile = File(parent, "${targetFile.name}.bak")
        if (bakFile.exists()) bakFile.delete()
        if (targetFile.exists() && !targetFile.renameTo(bakFile)) {
            return false
        }
        return try {
            if (simulateSwapFailure) error("Simulated swap failure")
            stagedZip.copyTo(targetFile, overwrite = true)
            if (!validateZipArchive(targetFile, expectedCount)) {
                error("Post-copy validation failed")
            }
            bakFile.delete()
            true
        } catch (t: Throwable) {
            logcat(LogPriority.WARN, t) { "Atomic CBZ swap failed for ${targetFile.name}; restoring backup" }
            if (targetFile.exists()) targetFile.delete()
            if (bakFile.exists()) bakFile.renameTo(targetFile)
            false
        }
    }

    private fun writeUniFileFromTemp(dir: UniFile, targetName: String, stagedZip: File): UniFile? {
        val dirPath = dir.filePath?.let(::File)
        if (dirPath != null && (dirPath.exists() || dirPath.mkdirs())) {
            val dest = File(dirPath, targetName)
            val bak = File(dirPath, "$targetName.bak")
            if (bak.exists()) bak.delete()
            if (dest.exists()) dest.renameTo(bak)
            return try {
                stagedZip.copyTo(dest, overwrite = true)
                bak.delete()
                UniFile.fromFile(dest)
            } catch (t: Throwable) {
                logcat(LogPriority.WARN, t) { "Failed writing $targetName cleanly" }
                if (dest.exists()) dest.delete()
                if (bak.exists()) bak.renameTo(dest)
                null
            }
        }
        val tmpUni = dir.findFile("$targetName.tmp")?.apply { delete() }
        val existing = dir.findFile(targetName)
        val created = dir.createFile(targetName) ?: return null
        return runCatching {
            val out = context.contentResolver.openOutputStream(created.uri, "wt")
                ?: created.openOutputStream()
            out.buffered().use { output ->
                stagedZip.inputStream().buffered().use { input -> input.copyTo(output) }
                output.flush()
            }
            tmpUni?.delete()
            if (existing != null && existing != created && created.length() > 0L) {
                // Created same file name in-place via "wt"
            }
            created
        }.getOrNull()
    }

    internal fun replaceDirectoryFromZipAtomic(
        chapterDir: UniFile,
        stagedZip: File,
        expectedCount: Int,
        simulateSwapFailure: Boolean = false,
    ): Boolean {
        if (!validateZipArchive(stagedZip, expectedCount)) return false
        val localDir = chapterDir.filePath?.let(::File)
        if (localDir != null && localDir.isDirectory) {
            val parent = localDir.parentFile ?: return false
            val tmpDir = File(parent, "${localDir.name}.bake_tmp_${System.nanoTime()}").apply { mkdirs() }
            val bakDir = File(parent, "${localDir.name}.bake_bak_${System.nanoTime()}")
            val writtenNames = ArrayList<String>(expectedCount)
            var swappedToBak = false
            return try {
                ZipInputStream(stagedZip.inputStream().buffered()).use { zin ->
                    while (true) {
                        val entry = zin.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val outFile = File(tmpDir, entry.name)
                        outFile.outputStream().buffered().use { zin.copyTo(it) }
                        if (outFile.length() <= 0L) error("Empty baked page ${entry.name}")
                        writtenNames += entry.name
                    }
                }
                if (writtenNames.size != expectedCount) error("Page count mismatch")
                if (!localDir.renameTo(bakDir)) error("Could not back up chapter dir")
                swappedToBak = true
                if (simulateSwapFailure) error("Simulated folder swap failure")
                if (!tmpDir.renameTo(localDir)) error("Could not move staged chapter dir into place")
                bakDir.deleteRecursively()
                true
            } catch (t: Throwable) {
                logcat(LogPriority.WARN, t) { "Failed baking directory ${localDir.name}; rolling back" }
                if (swappedToBak) {
                    if (localDir.exists()) localDir.deleteRecursively()
                    if (bakDir.exists()) bakDir.renameTo(localDir)
                }
                false
            } finally {
                if (tmpDir.exists()) tmpDir.deleteRecursively()
            }
        }
        return false
    }
}
