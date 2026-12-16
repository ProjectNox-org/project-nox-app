package eu.kanade.tachiyomi.extension.novel.epub

import android.content.Context
import android.content.Intent
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object NovelEpubExporter {

    /** Exports left in the cache for longer than this are pruned on the next export. */
    private const val EXPORT_CACHE_TTL_MS = 6 * 60 * 60 * 1000L

    /** Grace period before deleting a shared export so the receiver can read the URI. */
    private const val SHARED_FILE_DELETE_DELAY_MS = 120_000L

    private val translationPreferences: TranslationPreferences by lazy { Injekt.get() }
    private val downloadProvider: DownloadProvider by lazy { Injekt.get() }
    private val sourceManager: SourceManager by lazy { Injekt.get() }

    /** A chapter whose text is loaded lazily so only one chapter is held in memory at a time. */
    private class PendingChapter(
        val chapter: Chapter,
        val loadParagraphs: suspend () -> List<String>,
    )

    private class WrittenChapter(val number: Int, val title: String)

    private suspend fun collectPendingChapters(
        manga: Manga,
        chapters: List<Chapter>,
        preferTranslated: Boolean,
        fallbackChaptersContent: Map<Long, String>,
    ): List<PendingChapter> {
        val sortedChapters = chapters.sortedBy {
            if (it.chapterNumber >= 0) it.chapterNumber else it.sourceOrder.toDouble()
        }

        return sortedChapters.mapNotNull { chapter ->
            val cachedTranslation = if (preferTranslated) {
                NovelTranslator.getCached(chapterId = chapter.id, seriesTitle = manga.title)
            } else {
                null
            }
            val fallbackContent = fallbackChaptersContent[chapter.id]
            val hasContent = !cachedTranslation.isNullOrBlank() ||
                !fallbackContent.isNullOrBlank() ||
                NovelDownloadManager.isChapterDownloaded(chapter.mangaId, chapter.id)
            if (!hasContent) return@mapNotNull null

            PendingChapter(chapter) load@{
                if (!cachedTranslation.isNullOrBlank()) {
                    return@load cleanTextToParagraphs(cachedTranslation)
                }

                val rawDownloaded = NovelDownloadManager.getDownloadedChapterText(chapter.mangaId, chapter.id)
                    ?: fallbackContent
                if (rawDownloaded.isNullOrBlank()) return@load emptyList()

                val cleanPlain = NovelDownloadManager.cleanHtmlToPlainText(rawDownloaded)
                if (cleanPlain.isBlank()) return@load emptyList()

                val finalText = if (preferTranslated) {
                    NovelTranslator.translate(
                        chapterId = chapter.id,
                        text = cleanPlain,
                        seriesTitle = manga.title,
                    )
                } else {
                    cleanPlain
                }

                cleanTextToParagraphs(finalText)
            }
        }
    }

    /** Removes stale exports so the cache directory cannot grow without bound. */
    private fun pruneExportCache(exportDir: File) {
        val cutoff = System.currentTimeMillis() - EXPORT_CACHE_TTL_MS
        exportDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                if (!file.delete()) {
                    logcat(LogPriority.WARN) { "Não foi possível remover export antigo: ${file.name}" }
                }
            }
        }
    }

    /**
     * Generates a standard EPUB file from all downloaded (and/or reader-loaded) chapters of a Light Novel,
     * and also saves `.epub`, `.html` (direct phone browser/viewer format), and `.txt` (with UTF-8 BOM)
     * into the Nox downloads folder (`downloads/<Source>/<Novel>/`).
     */
    suspend fun exportNovelToEpub(
        context: Context,
        manga: Manga,
        chapters: List<Chapter>,
        preferTranslated: Boolean = translationPreferences.autoTranslateNovels().get(),
        fallbackChaptersContent: Map<Long, String> = emptyMap(),
    ): Result<File> = withContext(Dispatchers.IO) {
        var producedFile: File? = null
        runCatching {
            val pendingChapters = collectPendingChapters(
                manga = manga,
                chapters = chapters,
                preferTranslated = preferTranslated,
                fallbackChaptersContent = fallbackChaptersContent,
            )

            if (pendingChapters.isEmpty()) {
                throw IllegalStateException("Nenhum capítulo baixado ou carregado para exportar em EPUB.")
            }

            val safeTitle = manga.title
                .replace(Regex("[^a-zA-Z0-9À-ÿ _.-]"), "")
                .trim()
                .ifBlank { "novel_${manga.id}" }

            val exportDir = File(context.cacheDir, "epub_exports").apply { mkdirs() }
            pruneExportCache(exportDir)
            val epubFile = File(exportDir, "$safeTitle.epub")
            if (epubFile.exists()) epubFile.delete()
            producedFile = epubFile

            val bookUuid = UUID.nameUUIDFromBytes("projectnox-novel-${manga.id}".toByteArray()).toString()
            val bookTitle = escapeXml(manga.title.ifBlank { "Novel" })
            val bookAuthor = escapeXml(manga.author ?: "Desconhecido")
            val bookDesc = escapeXml(manga.description ?: "")

            val writtenChapters = mutableListOf<WrittenChapter>()

            ZipOutputStream(java.io.BufferedOutputStream(FileOutputStream(epubFile))).use { zos ->
                // 1. mimetype (must be first, uncompressed, and without extra fields per EPUB spec)
                val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                val mimeEntry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimeBytes.size.toLong()
                    compressedSize = mimeBytes.size.toLong()
                    crc = CRC32().apply { update(mimeBytes) }.value
                    extra = null
                }
                zos.putNextEntry(mimeEntry)
                zos.write(mimeBytes)
                zos.closeEntry()

                // 2. META-INF/container.xml
                writeTextEntry(
                    zos,
                    "META-INF/container.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""",
                )

                // 3. OEBPS/style.css
                writeTextEntry(
                    zos,
                    "OEBPS/style.css",
                    """body {
  font-family: serif;
  line-height: 1.65;
  margin: 5%;
  text-align: justify;
}
h1, h2 {
  text-align: center;
  margin-bottom: 1.5em;
  line-height: 1.3;
}
p {
  text-indent: 1.5em;
  margin-top: 0.4em;
  margin-bottom: 0.4em;
}""",
                )

                // 4. Write each chapter XHTML, streaming one chapter at a time
                pendingChapters.forEach { pending ->
                    val paragraphs = pending.loadParagraphs()
                    if (paragraphs.isEmpty()) return@forEach
                    val num = writtenChapters.size + 1
                    val chapterTitle = pending.chapter.name.ifBlank { "Capítulo $num" }
                    writeChapterEntry(zos, "OEBPS/chapter_$num.xhtml", chapterTitle, paragraphs)
                    writtenChapters.add(WrittenChapter(num, chapterTitle))
                }

                if (writtenChapters.isEmpty()) {
                    throw IllegalStateException("Nenhum capítulo com texto para exportar em EPUB.")
                }

                // 5. OEBPS/toc.ncx
                val navPoints = writtenChapters.joinToString("\n") { written ->
                    val num = written.number
                    """    <navPoint id="navPoint-$num" playOrder="$num">
      <navLabel><text>${escapeXml(written.title)}</text></navLabel>
      <content src="chapter_$num.xhtml"/>
    </navPoint>"""
                }

                val tocNcx = """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head>
    <meta name="dtb:uid" content="urn:uuid:$bookUuid"/>
    <meta name="dtb:depth" content="1"/>
    <meta name="dtb:totalPageCount" content="0"/>
    <meta name="dtb:maxPageNumber" content="0"/>
  </head>
  <docTitle><text>$bookTitle</text></docTitle>
  <navMap>
$navPoints
  </navMap>
</ncx>"""
                writeTextEntry(zos, "OEBPS/toc.ncx", tocNcx)

                // 6. OEBPS/content.opf
                val manifestItems = writtenChapters.joinToString("\n") { written ->
                    val num = written.number
                    """    <item id="chap$num" href="chapter_$num.xhtml" media-type="application/xhtml+xml"/>"""
                }
                val spineItems = writtenChapters.joinToString("\n") { written ->
                    val num = written.number
                    """    <itemref idref="chap$num"/>"""
                }

                val contentOpf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="BookId" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:title>$bookTitle</dc:title>
    <dc:creator opf:role="aut">$bookAuthor</dc:creator>
    <dc:language>pt</dc:language>
    <dc:description>$bookDesc</dc:description>
    <dc:identifier id="BookId" opf:scheme="UUID">urn:uuid:$bookUuid</dc:identifier>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="style" href="style.css" media-type="text/css"/>
$manifestItems
  </manifest>
  <spine toc="ncx">
$spineItems
  </spine>
</package>"""
                writeTextEntry(zos, "OEBPS/content.opf", contentOpf)
            }

            // Save ONLY the compact translated .epub into the Nox novels folder
            runCatching {
                val source = sourceManager.get(manga.source)
                if (source != null) {
                    val mangaDir = NovelDownloadManager.getNovelDir(source, manga.title)
                    if (mangaDir != null) {
                        mangaDir.findFile("$safeTitle.html")?.delete()
                        mangaDir.findFile("$safeTitle.txt")?.delete()

                        val epubName = "$safeTitle.epub"
                        mangaDir.findFile(epubName)?.delete()
                        mangaDir.createFile(epubName)?.openOutputStream()?.use { output ->
                            epubFile.inputStream().use { input -> input.copyTo(output) }
                        }
                    }
                }
            }.onFailure { error ->
                logcat(LogPriority.WARN, error) { "Falha ao copiar EPUB exportado para a pasta de downloads" }
            }

            epubFile
        }.onFailure { error ->
            logcat(LogPriority.ERROR, error) { "Falha ao exportar novela para EPUB" }
            producedFile?.delete()
        }
    }

    /**
     * Generates a single self-contained `.html` E-Book that opens cleanly in any phone's built-in
     * HTML Viewer or Browser without requiring ReadEra or an external EPUB reader.
     */
    suspend fun exportNovelToHtml(
        context: Context,
        manga: Manga,
        chapters: List<Chapter>,
        preferTranslated: Boolean = translationPreferences.autoTranslateNovels().get(),
        fallbackChaptersContent: Map<Long, String> = emptyMap(),
    ): Result<File> = withContext(Dispatchers.IO) {
        var producedFile: File? = null
        runCatching {
            val pendingChapters = collectPendingChapters(
                manga = manga,
                chapters = chapters,
                preferTranslated = preferTranslated,
                fallbackChaptersContent = fallbackChaptersContent,
            )

            if (pendingChapters.isEmpty()) {
                throw IllegalStateException("Nenhum capítulo baixado ou carregado para exportar.")
            }

            val safeTitle = manga.title
                .replace(Regex("[^a-zA-Z0-9À-ÿ _.-]"), "")
                .trim()
                .ifBlank { "novel_${manga.id}" }

            val exportDir = File(context.cacheDir, "epub_exports").apply { mkdirs() }
            pruneExportCache(exportDir)
            val htmlFile = File(exportDir, "$safeTitle.html")
            producedFile = htmlFile
            val bookTitle = escapeXml(manga.title.ifBlank { "Novel" })
            val bookAuthor = escapeXml(manga.author ?: "Desconhecido")

            var chaptersWithText = 0
            htmlFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(buildStandaloneHtmlHeader(bookTitle, bookAuthor))

                // Table of contents
                pendingChapters.forEachIndexed { idx, pending ->
                    val num = idx + 1
                    val title = escapeXml(pending.chapter.name.ifBlank { "Capítulo $num" })
                    writer.write("<li><a href=\"#chap-$num\">$title</a></li>\n")
                }
                writer.write("</ul>\n<hr/>\n")

                // Chapter sections, streamed one chapter at a time
                pendingChapters.forEachIndexed { idx, pending ->
                    val num = idx + 1
                    val paragraphs = pending.loadParagraphs()
                    val title = escapeXml(pending.chapter.name.ifBlank { "Capítulo $num" })
                    writer.write("<section id=\"chap-$num\">\n<h2>$title</h2>\n")
                    paragraphs.forEach { line ->
                        writer.write("<p>${escapeXml(line)}</p>\n")
                    }
                    writer.write("</section><hr/>\n")
                    if (paragraphs.isNotEmpty()) chaptersWithText++
                }

                writer.write("</body>\n</html>")
            }

            if (chaptersWithText == 0) {
                throw IllegalStateException("Nenhum capítulo com texto para exportar.")
            }

            htmlFile
        }.onFailure { error ->
            logcat(LogPriority.ERROR, error) { "Falha ao exportar novela para HTML" }
            producedFile?.delete()
        }
    }

    private fun buildStandaloneHtmlHeader(
        bookTitle: String,
        bookAuthor: String,
    ): String {
        return """<!DOCTYPE html>
<html lang="pt-BR">
<head>
<meta charset="UTF-8">
<meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>$bookTitle</title>
<style>
  body { font-family: Georgia, serif; line-height: 1.75; margin: 0; padding: 20px; background: #141414; color: #e6e6e6; max-width: 760px; margin-left: auto; margin-right: auto; }
  h1, h2 { text-align: center; color: #ffffff; }
  p { text-indent: 1.4em; margin: 0.6em 0; text-align: justify; }
  a { color: #90caf9; text-decoration: none; }
  hr { border: 0; border-top: 1px solid #333; margin: 2em 0; }
  ul { line-height: 1.9; }
</style>
</head>
<body>
<h1>$bookTitle</h1>
<p style="text-align:center;text-indent:0;opacity:0.75;">$bookAuthor</p>
<hr/>
<h2>Sumário</h2>
<ul>
"""
    }

    private fun buildStandaloneTxtBook(
        title: String,
        availableChapters: List<Pair<Chapter, List<String>>>,
    ): String {
        return buildString {
            append("\uFEFF") // UTF-8 BOM so built-in Android/Xiaomi text viewers never misdetect encoding
            appendLine(title)
            appendLine("=".repeat(title.length.coerceAtLeast(10)))
            appendLine()
            availableChapters.forEachIndexed { idx, (chap, paragraphs) ->
                appendLine("## ${chap.name.ifBlank { "Capítulo ${idx + 1}" }}")
                appendLine()
                paragraphs.forEach { p ->
                    appendLine(p)
                    appendLine()
                }
                appendLine("----------------------------------------")
                appendLine()
            }
        }
    }

    fun shareEpub(context: Context, epubFile: File) {
        shareFile(context, epubFile, "application/epub+zip")
    }

    fun shareHtml(context: Context, htmlFile: File) {
        shareFile(context, htmlFile, "text/html")
    }

    private fun shareFile(context: Context, file: File, mimeType: String) {
        try {
            val uri = file.getUriCompat(context)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, file.name))
            // The receiver reads the content URI asynchronously; drop the cached copy
            // afterwards so `epub_exports` does not keep every exported book around.
            if (file.parentFile?.name == "epub_exports") {
                CoroutineScope(Dispatchers.IO).launch {
                    delay(SHARED_FILE_DELETE_DELAY_MS)
                    if (!file.delete()) {
                        logcat(LogPriority.WARN) { "Não foi possível remover export compartilhado: ${file.name}" }
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Falha ao compartilhar export ${file.name}" }
            context.toast(e.message ?: "Erro ao compartilhar arquivo")
        }
    }

    private fun writeTextEntry(zos: ZipOutputStream, path: String, content: String) {
        val entry = ZipEntry(path)
        zos.putNextEntry(entry)
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    /** Streams a chapter XHTML entry so the whole book is never held as one string. */
    private fun writeChapterEntry(
        zos: ZipOutputStream,
        path: String,
        chapterTitle: String,
        paragraphs: List<String>,
    ) {
        val escapedTitle = escapeXml(chapterTitle)
        zos.putNextEntry(ZipEntry(path))
        zos.write(
            """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="pt">
<head>
  <meta http-equiv="Content-Type" content="application/xhtml+xml; charset=utf-8" />
  <title>$escapedTitle</title>
  <link rel="stylesheet" type="text/css" href="style.css" />
</head>
<body>
  <h2>$escapedTitle</h2>
""".toByteArray(Charsets.UTF_8),
        )
        paragraphs.forEach { line ->
            zos.write("  <p>${escapeXml(line)}</p>\n".toByteArray(Charsets.UTF_8))
        }
        zos.write("</body>\n</html>".toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun cleanTextToParagraphs(rawContent: String): List<String> {
        val cleaned = NovelDownloadManager.cleanHtmlToPlainText(rawContent)
        return cleaned.lines()
            .map { line ->
                line.trim()
                    .replace(Regex("\\[\\[IMG:[^]]*]]"), "")
                    .replace(Regex("\\[\\[(?:YOMOTSU|NOX)_TERM_\\d+]]"), "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
    }

    private fun escapeXml(input: String): String {
        return buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> if (ch.code >= 0x20) {
                        append(ch)
                    }
                }
            }
        }
    }
}
