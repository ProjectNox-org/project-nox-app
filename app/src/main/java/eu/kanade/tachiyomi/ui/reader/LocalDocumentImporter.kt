package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.archive.EpubBookParser
import mihon.core.archive.ZipBytesEpubEntrySource
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.PdfCoverHelper
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import tachiyomi.i18n.doc_default_epub_title
import tachiyomi.i18n.doc_default_name
import tachiyomi.i18n.doc_default_pdf_title
import tachiyomi.i18n.doc_error_copy_file
import tachiyomi.i18n.doc_error_create_file
import tachiyomi.i18n.doc_error_create_folder
import tachiyomi.i18n.doc_error_encrypted_pdf
import tachiyomi.i18n.doc_error_invalid_epub
import tachiyomi.i18n.doc_error_invalid_pdf
import tachiyomi.i18n.doc_error_invalid_type
import tachiyomi.i18n.doc_error_local_dir
import tachiyomi.i18n.doc_error_local_source
import tachiyomi.i18n.doc_error_open_epub
import tachiyomi.i18n.doc_error_open_pdf
import tachiyomi.i18n.doc_error_open_selected
import tachiyomi.i18n.doc_error_read_epub
import tachiyomi.i18n.doc_error_read_pdf_pages
import tachiyomi.i18n.doc_error_unsupported
import tachiyomi.i18n.doc_subtitle_epub_chapters
import tachiyomi.i18n.doc_subtitle_epub_illustrated
import tachiyomi.i18n.doc_subtitle_pdf_pages

enum class DocumentKind {
    PDF,
    EPUB,
}

data class InspectedDocument(
    val kind: DocumentKind?,
    val displayName: String,
    val title: String,
    val author: String? = null,
    val subtitle: String? = null,
    val isReflowableEpub: Boolean = true,
    val errorMessage: String? = null,
)

/**
 * Inspects external `content://` or `file://` PDF/EPUB URIs safely via magic-byte and
 * container validation, and handles non-destructive copy import into Nox's Local Library.
 */
object LocalDocumentImporter {
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04) // PK..

    suspend fun inspectDocument(
        context: Context,
        uri: Uri,
        mimeType: String? = null,
    ): InspectedDocument = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: context.stringResource(MR.strings.doc_default_name)
        val cleanName = sanitizeFilename(rawName)

        val header = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(8)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else ByteArray(0)
            }
        }.getOrNull() ?: return@withContext InspectedDocument(
            kind = null,
            displayName = cleanName,
            title = cleanName,
            errorMessage = context.stringResource(MR.strings.doc_error_open_selected),
        )

        val isPdfByMagic = PdfCoverHelper.isValidPdfHeader(header)
        val isZipByMagic = header.size >= 4 &&
            header[0] == ZIP_MAGIC[0] &&
            header[1] == ZIP_MAGIC[1] &&
            header[2] == ZIP_MAGIC[2] &&
            header[3] == ZIP_MAGIC[3]

        val kind = when {
            isPdfByMagic -> DocumentKind.PDF
            isZipByMagic && (
                mimeType.equals("application/epub+zip", ignoreCase = true) ||
                    cleanName.endsWith(".epub", ignoreCase = true)
                ) -> DocumentKind.EPUB
            mimeType.equals("application/pdf", ignoreCase = true) && !isZipByMagic -> DocumentKind.PDF
            mimeType.equals("application/epub+zip", ignoreCase = true) -> DocumentKind.EPUB
            else -> null
        }

        when (kind) {
            DocumentKind.PDF -> {
                if (!isPdfByMagic) {
                    return@withContext InspectedDocument(
                        kind = DocumentKind.PDF,
                        displayName = cleanName,
                        title = cleanName.substringBeforeLast('.'),
                        errorMessage = context.stringResource(MR.strings.doc_error_invalid_pdf),
                    )
                }
                return@withContext try {
                    val pages = PdfCoverHelper.getPageCount(context, uri)
                    if (pages == null || pages <= 0) {
                        InspectedDocument(
                            kind = DocumentKind.PDF,
                            displayName = cleanName,
                            title = cleanName.substringBeforeLast('.'),
                            errorMessage = context.stringResource(MR.strings.doc_error_read_pdf_pages),
                        )
                    } else {
                        InspectedDocument(
                            kind = DocumentKind.PDF,
                            displayName = cleanName,
                            title = cleanName.substringBeforeLast('.').ifBlank { context.stringResource(MR.strings.doc_default_pdf_title) },
                            subtitle = context.stringResource(MR.strings.doc_subtitle_pdf_pages, pages),
                        )
                    }
                } catch (_: SecurityException) {
                    InspectedDocument(
                        kind = DocumentKind.PDF,
                        displayName = cleanName,
                        title = cleanName.substringBeforeLast('.'),
                        errorMessage = context.stringResource(MR.strings.doc_error_encrypted_pdf),
                    )
                } catch (e: Throwable) {
                    InspectedDocument(
                        kind = DocumentKind.PDF,
                        displayName = cleanName,
                        title = cleanName.substringBeforeLast('.'),
                        errorMessage = e.message ?: context.stringResource(MR.strings.doc_error_open_pdf),
                    )
                }
            }

            DocumentKind.EPUB -> {
                if (!isZipByMagic) {
                    return@withContext InspectedDocument(
                        kind = DocumentKind.EPUB,
                        displayName = cleanName,
                        title = cleanName.substringBeforeLast('.'),
                        errorMessage = context.stringResource(MR.strings.doc_error_invalid_epub),
                    )
                }
                return@withContext try {
                    val book = context.contentResolver.openInputStream(uri)?.use { stream ->
                        ZipBytesEpubEntrySource.fromStream(stream).use { entrySource ->
                            EpubBookParser.parse(entrySource, cleanName.substringBeforeLast('.'))
                        }
                    } ?: throw IOException(context.stringResource(MR.strings.doc_error_read_epub))

                    val title = book.metadata.title?.takeIf { it.isNotBlank() }
                        ?: cleanName.substringBeforeLast('.').ifBlank { context.stringResource(MR.strings.doc_default_epub_title) }
                    val subtitle = if (book.hasReflowableText) {
                        context.stringResource(MR.strings.doc_subtitle_epub_chapters, book.chapters.size)
                    } else {
                        context.stringResource(MR.strings.doc_subtitle_epub_illustrated)
                    }
                    InspectedDocument(
                        kind = DocumentKind.EPUB,
                        displayName = cleanName,
                        title = title,
                        author = book.metadata.author,
                        subtitle = subtitle,
                        isReflowableEpub = book.hasReflowableText && book.chapters.isNotEmpty(),
                    )
                } catch (e: Throwable) {
                    InspectedDocument(
                        kind = DocumentKind.EPUB,
                        displayName = cleanName,
                        title = cleanName.substringBeforeLast('.'),
                        errorMessage = e.message ?: context.stringResource(MR.strings.doc_error_open_epub),
                    )
                }
            }

            null -> {
                return@withContext InspectedDocument(
                    kind = null,
                    displayName = cleanName,
                    title = cleanName,
                    errorMessage = context.stringResource(MR.strings.doc_error_unsupported),
                )
            }
        }
    }

    suspend fun importToLocalLibrary(
        context: Context,
        uri: Uri,
        inspected: InspectedDocument,
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val kind = inspected.kind ?: throw IllegalArgumentException(context.stringResource(MR.strings.doc_error_invalid_type))
            val ext = if (kind == DocumentKind.PDF) "pdf" else "epub"

            val storageManager: StorageManager = Injekt.get()
            val baseDir = storageManager.getLocalSourceDirectory()
                ?: throw IOException(context.stringResource(MR.strings.doc_error_local_dir))

            val baseTitle = sanitizeFilename(inspected.title.ifBlank { inspected.displayName.substringBeforeLast('.') })
                .ifBlank { "Documento_${System.currentTimeMillis()}" }

            var targetFolderName = baseTitle
            var suffix = 2
            while (baseDir.findFile(targetFolderName) != null) {
                targetFolderName = "$baseTitle ($suffix)"
                suffix++
            }

            val mangaDir = baseDir.createDirectory(targetFolderName)
                ?: throw IOException(context.stringResource(MR.strings.doc_error_create_folder))

            val targetFileName = "$targetFolderName.$ext"
            val targetFile = mangaDir.createFile(targetFileName)
                ?: run {
                    mangaDir.delete()
                    throw IOException(context.stringResource(MR.strings.doc_error_create_file))
                }

            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    targetFile.openOutputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: throw IOException(context.stringResource(MR.strings.doc_error_copy_file))
            } catch (t: Throwable) {
                targetFile.delete()
                mangaDir.delete()
                throw t
            }

            val sourceManager: SourceManager = Injekt.get()
            val localSource = sourceManager.get(LocalSource.ID) as? LocalSource
                ?: throw IllegalStateException(context.stringResource(MR.strings.doc_error_local_source))
            val networkToLocalManga: NetworkToLocalManga = Injekt.get()
            val getManga: GetManga = Injekt.get()
            val updateManga: UpdateManga = Injekt.get()
            val syncChaptersWithSource: SyncChaptersWithSource = Injekt.get()

            val sManga = SManga.create().apply {
                url = targetFolderName
                title = inspected.title.ifBlank { targetFolderName }
                author = inspected.author
            }
            val update = localSource.getMangaUpdate(
                manga = sManga,
                chapters = emptyList(),
                fetchDetails = true,
                fetchChapters = true,
            )
            val updatedSManga = update.manga
            val chapters = update.chapters

            val inserted = networkToLocalManga.invoke(updatedSManga.toDomainManga(LocalSource.ID))
            val resolvedManga = getManga.await(inserted.id) ?: inserted

            updateManga.await(
                MangaUpdate(
                    id = resolvedManga.id,
                    favorite = true,
                    dateAdded = System.currentTimeMillis(),
                    initialized = true,
                    title = updatedSManga.title.takeIf { it.isNotBlank() },
                    author = updatedSManga.author,
                    description = updatedSManga.description,
                    thumbnailUrl = updatedSManga.thumbnail_url,
                ),
            )
            val freshManga = getManga.await(resolvedManga.id) ?: resolvedManga
            if (chapters.isNotEmpty()) {
                syncChaptersWithSource.await(chapters, freshManga, localSource)
            }
            freshManga.id
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx != -1 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull()
    }

    private fun sanitizeFilename(name: String): String {
        return name
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .replace("..", "_")
            .trim()
            .take(120)
    }
}
