package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import tachiyomi.i18n.local_source
import tachiyomi.i18n.local_invalid_format
import tachiyomi.i18n.chapter_not_found
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.EpubBookParser
import mihon.core.archive.MobiDrmProtectedException
import mihon.core.archive.MobiEpubConverter
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import tachiyomi.source.local.io.PdfCoverHelper
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.tachiyomi.MangaDetails
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.source.local.filter.OrderBy
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.metadata.fillMetadata
import uy.kohesive.injekt.injectLazy
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.days
import tachiyomi.domain.source.model.Source as DomainSource

class LocalSource(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val coverManager: LocalCoverManager,
) : Source, UnmeteredSource {

    private val json: Json by injectLazy()
    private val xml: XML by injectLazy()

    @Suppress("PrivatePropertyName")
    private val PopularFilters = FilterList(OrderBy.Popular(context))

    @Suppress("PrivatePropertyName")
    private val LatestFilters = FilterList(OrderBy.Latest(context))

    override val name: String = context.stringResource(MR.strings.local_source)

    override val id: Long = ID

    override val lang: String = "other"

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int) = getSearchManga(page, "", PopularFilters)

    override suspend fun getLatestUpdates(page: Int) = getSearchManga(page, "", LatestFilters)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withIOContext {
        val t0 = System.nanoTime()
        val lastModifiedLimit = if (filters === LatestFilters) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }

        val baseFiles = fileSystem.getFilesInBaseDirectory()
        val localEntries = baseFiles
            .filter {
                !it.name.orEmpty().startsWith('.') &&
                    (
                        it.isDirectory ||
                            Archive.isSupported(it) ||
                            it.extension.equals("pdf", true) ||
                            it.extension.equals("epub", true) ||
                            Format.isMobiExtension(it.extension) ||
                            it.extension.orEmpty().lowercase() in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS
                        )
            }
            .map { it.name.orEmpty() to it }
        val localNovelEntries = fileSystem.getLocalNovelEntries()
        val allEntries = (localEntries + localNovelEntries).distinctBy { it.first }
        val tListMs = (System.nanoTime() - t0) / 1_000_000L

        var mangaDirs = allEntries
            .filter { (_, entry) ->
                if (lastModifiedLimit == 0L && query.isBlank()) {
                    true
                } else if (lastModifiedLimit == 0L) {
                    entry.name.orEmpty().contains(query, ignoreCase = true)
                } else {
                    entry.lastModified() >= lastModifiedLimit
                }
            }

        filters.forEach { filter ->
            when (filter) {
                is OrderBy.Popular -> {
                    mangaDirs = if (filter.state!!.ascending) {
                        mangaDirs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second.name.orEmpty() })
                    } else {
                        mangaDirs.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.second.name.orEmpty() })
                    }
                }
                is OrderBy.Latest -> {
                    mangaDirs = if (filter.state!!.ascending) {
                        mangaDirs.sortedBy { it.second.lastModified() }
                    } else {
                        mangaDirs.sortedByDescending { it.second.lastModified() }
                    }
                }
                else -> {
                    /* Do nothing */
                }
            }
        }

        val pageSize = 30
        val fromIndex = (page - 1).coerceAtLeast(0) * pageSize
        if (fromIndex >= mangaDirs.size) {
            return@withIOContext MangasPage(emptyList(), false)
        }
        val toIndex = minOf(fromIndex + pageSize, mangaDirs.size)
        val pageEntries = mangaDirs.subList(fromIndex, toIndex)
        val coversIndex = coverManager.buildCoversIndex(baseFiles)
        val novelCoversIndex = coverManager.buildNovelCoversIndex()

        val mangas = pageEntries
            .map { (entryUrl, mangaDir) ->
                async {
                    SManga.create().apply {
                        title = if (mangaDir.isDirectory) {
                            mangaDir.name.orEmpty()
                        } else {
                            mangaDir.nameWithoutExtension.orEmpty().ifBlank { mangaDir.name.orEmpty() }
                        }
                        url = entryUrl

                        // Try to find the cover without scanning baseDirectory per item
                        coverManager.findInEntry(mangaDir, coversIndex, entryUrl, novelCoversIndex)?.let {
                            thumbnail_url = it.uri.toString()
                        }
                    }
                }
            }
            .awaitAll()

        val totalMs = (System.nanoTime() - t0) / 1_000_000L
        logcat(LogPriority.INFO) {
            "[NoxPerf][LocalSource] page=$page slice=${mangas.size}/${mangaDirs.size} list=${tListMs}ms total=${totalMs}ms"
        }
        MangasPage(mangas, toIndex < mangaDirs.size)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = supervisorScope {
        val asyncManga = if (fetchDetails) async { getMangaDetails(manga) } else null
        val asyncChapters = if (fetchChapters) async { getChapterList(manga) } else null
        SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
    }

    // Manga details related
    private suspend fun getMangaDetails(manga: SManga): SManga = withIOContext {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.uri.toString()
        }

        // Augment manga details based on metadata files
        try {
            val baseEntry = fileSystem.getEntry(manga.url)
                ?: error("${manga.url} is not a valid local entry")

            if (!baseEntry.isDirectory) {
                when {
                    baseEntry.extension.equals("epub", true) -> {
                        baseEntry.epubReader(context).use { epub ->
                            val book = runCatching { EpubBookParser.parse(epub, manga.title) }.getOrNull()
                            if (book != null) {
                                book.metadata.title?.takeIf { it.isNotBlank() }?.let { manga.title = it }
                                book.metadata.author?.let { manga.author = it }
                                book.metadata.description?.let { manga.description = it }
                            }
                        }
                    }
                    Format.isMobiExtension(baseEntry.extension) -> {
                        val cachedEpub = try {
                            MobiEpubConverter.convertUniFileToCachedEpub(context, baseEntry)
                        } catch (e: MobiDrmProtectedException) {
                            manga.description = e.message
                            null
                        } catch (_: Throwable) {
                            null
                        }
                        if (cachedEpub != null) {
                            UniFile.fromFile(cachedEpub)?.epubReader(context)?.use { epub ->
                                val book = runCatching { EpubBookParser.parse(epub, manga.title) }.getOrNull()
                                if (book != null) {
                                    book.metadata.title?.takeIf { it.isNotBlank() }?.let { manga.title = it }
                                    book.metadata.author?.let { manga.author = it }
                                    book.metadata.description?.let { manga.description = it }
                                }
                            }
                        }
                    }
                    baseEntry.extension.equals("pdf", true) -> {
                        val pageCount = PdfCoverHelper.getPageCount(context, baseEntry.uri)
                        if (pageCount != null && manga.description.isNullOrBlank()) {
                            manga.description = "$pageCount pp. (PDF)"
                        }
                    }
                }
                return@withIOContext manga
            }

            val mangaDir = baseEntry
            val mangaDirFiles = mangaDir.listFiles().orEmpty()

            val comicInfoFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_FILE }
            val noXmlFile = mangaDirFiles
                .firstOrNull { it.name == ".noxml" }
            val legacyJsonDetailsFile = mangaDirFiles
                .firstOrNull { it.extension == "json" }

            when {
                // Top level ComicInfo.xml
                comicInfoFile != null -> {
                    noXmlFile?.delete()
                    setMangaDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                }

                // Old custom JSON format (never delete user's original details.json)
                legacyJsonDetailsFile != null -> {
                    json.decodeFromStream<MangaDetails>(legacyJsonDetailsFile.openInputStream()).run {
                        title?.let { manga.title = it }
                        author?.let { manga.author = it }
                        artist?.let { manga.artist = it }
                        description?.let { manga.description = it }
                        genre?.let { manga.genre = it.joinToString() }
                        status?.let { manga.status = it }
                    }
                }

                // Copy ComicInfo.xml from chapter archive to top level if found (never mutate read-only user folder)
                noXmlFile == null -> {
                    val chapterArchives = mangaDirFiles.filter(Archive::isSupported)

                    val copiedFile = copyComicInfoFileFromChapters(chapterArchives, mangaDir)
                    if (copiedFile != null) {
                        setMangaDetailsFromComicInfoFile(copiedFile.openInputStream(), manga)
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error setting manga details from local metadata for ${manga.title}" }
        }

        return@withIOContext manga
    }

    private fun <T> getComicInfoForChapter(chapter: UniFile, block: (InputStream) -> T): T? {
        return try {
            if (chapter.isDirectory) {
                chapter.findFile(COMIC_INFO_FILE)?.openInputStream()?.use(block)
            } else {
                chapter.archiveReader(context).use { reader ->
                    reader.getInputStream(COMIC_INFO_FILE)?.use(block)
                }
            }
        } catch (e: Throwable) {
            // Adapted from Mihon #3997 / Komikku 5e880dc5e6 (Apache-2.0): skip unreadable archives safely.
            logcat(LogPriority.WARN, e) { "Skipping unreadable ComicInfo for ${chapter.name}" }
            null
        }
    }

    private fun copyComicInfoFileFromChapters(chapterArchives: List<UniFile>, folder: UniFile): UniFile? {
        for (chapter in chapterArchives) {
            val file = try {
                getComicInfoForChapter(chapter) f@{ stream ->
                    return@f copyComicInfoFile(stream, folder)
                }
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Skipping unreadable archive ${chapter.name} while copying ComicInfo" }
                null
            }
            if (file != null) return file
        }
        return null
    }

    private fun copyComicInfoFile(comicInfoFileStream: InputStream, folder: UniFile): UniFile? {
        return folder.createFile(COMIC_INFO_FILE)?.apply {
            openOutputStream().use { outputStream ->
                comicInfoFileStream.use { it.copyTo(outputStream) }
            }
        }
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        return AndroidXmlReader(stream, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    private fun setMangaDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        manga.copyFromComicInfo(parseComicInfo(stream))
    }

    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter, mangaTitle: String) {
        val comicInfo = parseComicInfo(stream)

        // Avoid replacing filename-derived chapter name when ComicInfo.Title just repeats the manga title.
        comicInfo.title?.value
            ?.takeIf { it.isNotBlank() && !it.trim().equals(mangaTitle.trim(), ignoreCase = true) }
            ?.let { chapter.name = it }
        comicInfo.number?.value?.toFloatOrNull()?.let { chapter.chapter_number = it }
        comicInfo.translator?.let { chapter.scanlator = it.value }
    }

    // Chapters
    private suspend fun getChapterList(manga: SManga): List<SChapter> = withIOContext {
        val rootEntry = fileSystem.getEntry(manga.url)
        val rawEntries: List<Pair<String, UniFile>> = when {
            rootEntry == null -> emptyList()
            rootEntry.isDirectory -> fileSystem.getChapterEntriesInMangaDirectory(manga.url)
            else -> listOf((rootEntry.name.orEmpty()) to rootEntry)
        }

        val supportedFiles = rawEntries
            // Only keep supported formats
            .filterNot { (_, file) -> file.name.orEmpty().startsWith('.') }
            .filter { (_, file) ->
                if (file.isFile) {
                    val fileName = file.name.orEmpty()
                    val ext = file.extension.orEmpty().lowercase()
                    val isTextChapter = ext in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS &&
                        !fileName.contains("traduzido", ignoreCase = true) &&
                        !file.nameWithoutExtension.orEmpty().equals("details", ignoreCase = true)
                    Archive.isSupported(file) ||
                        file.extension.equals("epub", true) ||
                        Format.isMobiExtension(file.extension) ||
                        file.extension.equals("pdf", true) ||
                        isTextChapter
                } else {
                    file.isDirectory
                }
            }

        // Support loose images directly inside a manga work folder as a single directory chapter.
        if (supportedFiles.isEmpty() && rootEntry != null && rootEntry.isDirectory) {
            val hasLooseImages = rawEntries.any { (_, f) ->
                f.isFile &&
                    !f.name.orEmpty().startsWith('.') &&
                    !f.nameWithoutExtension.orEmpty().equals("cover", ignoreCase = true) &&
                    f.extension.orEmpty().lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
            }
            if (hasLooseImages) {
                return@withIOContext listOf(
                    SChapter.create().apply {
                        url = manga.url
                        name = manga.title.ifBlank { rootEntry.name.orEmpty() }
                        date_upload = rootEntry.lastModified()
                        chapter_number = 1f
                    },
                )
            }
        }

        var isReflowableEpubSeries = false
        val chapters = supportedFiles.flatMap { (relPath, chapterFile) ->
            // Adapted from Mihon #3997 (0849965161, Apache-2.0): one unreadable archive must not abort listing others.
            try {
            val rawChapterUrl = if (rootEntry?.isDirectory == true) {
                "${manga.url}/$relPath"
            } else {
                manga.url.ifBlank { chapterFile.name.orEmpty() }
            }
            val isTextDir = chapterFile.isDirectory && resolveTextFileInsideChapterDir(chapterFile) != null
            val baseChapterUrl = if (isTextDir) "$rawChapterUrl$LOCAL_TEXT_ANCHOR" else rawChapterUrl
            val baseName = if (chapterFile.isDirectory) {
                chapterFile.name
            } else {
                chapterFile.nameWithoutExtension
            }.orEmpty()

            val format = if (isTextDir || chapterFile.extension.orEmpty().lowercase() in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS) {
                null
            } else {
                Format.valueOf(chapterFile)
            }
            if (format is Format.Epub || format is Format.Mobi) {
                val epubUniFile = when (format) {
                    is Format.Epub -> format.file
                    is Format.Mobi -> MobiEpubConverter.convertUniFileToCachedEpub(context, format.file).let {
                        UniFile.fromFile(it) ?: format.file
                    }
                    else -> error("unreachable")
                }
                val epubBook = runCatching {
                    epubUniFile.epubReader(context).use { epub ->
                        EpubBookParser.parse(epub, baseName)
                    }
                }.getOrNull()

                if (epubBook != null && epubBook.hasReflowableText && epubBook.chapters.isNotEmpty()) {
                    isReflowableEpubSeries = true
                    epubBook.metadata.author?.let { if (manga.author.isNullOrBlank()) manga.author = it }
                    epubBook.metadata.description?.let { if (manga.description.isNullOrBlank()) manga.description = it }
                    epubBook.chapters.map { epubChapter ->
                        SChapter.create().apply {
                            url = "$baseChapterUrl$EPUB_CHAPTER_ANCHOR${epubChapter.spineIndex}"
                            name = if (supportedFiles.size > 1) {
                                "$baseName — ${epubChapter.title}"
                            } else {
                                epubChapter.title
                            }
                            date_upload = chapterFile.lastModified()
                            chapter_number = (epubChapter.spineIndex + 1).toFloat()
                            scanlator = epubBook.metadata.author
                        }
                    }
                } else {
                    listOf(
                        SChapter.create().apply {
                            url = baseChapterUrl
                            name = baseName
                            date_upload = chapterFile.lastModified()
                            chapter_number = ChapterRecognition
                                .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                                .toFloat()
                            runCatching {
                                epubUniFile.epubReader(context).use { epub ->
                                    epub.fillMetadata(manga, this)
                                }
                            }
                        },
                    )
                }
            } else {
                listOf(
                    SChapter.create().apply {
                        url = baseChapterUrl
                        name = when {
                            format is Format.Pdf && supportedFiles.size == 1 && baseName.startsWith(manga.title, ignoreCase = true) -> "Documento PDF"
                            baseName.equals(manga.title, ignoreCase = true) -> "Capítulo 1"
                            else -> baseName
                        }
                        date_upload = chapterFile.lastModified()
                        chapter_number = if (format is Format.Pdf && supportedFiles.size == 1) {
                            1f
                        } else {
                            ChapterRecognition
                                .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                                .toFloat()
                        }

                        // Avoid opening >50 ZIP/CBZ archives sequentially over Android SAF on large local series.
                        if (format !is Format.Pdf && supportedFiles.size <= 50) {
                            runCatching {
                                getComicInfoForChapter(chapterFile) { stream ->
                                    setChapterDetailsFromComicInfoFile(stream, this, manga.title)
                                }
                            }.onFailure { e ->
                                logcat(LogPriority.WARN, e) { "Skipping ComicInfo metadata for ${chapterFile.name}" }
                            }
                        }
                    },
                )
            }
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Skipping unreadable local chapter entry ${chapterFile.name}" }
                emptyList()
            }
        }
            .let { list ->
                if (isReflowableEpubSeries && list.all { it.url.contains(EPUB_CHAPTER_ANCHOR) }) {
                    // Emit newest/highest chapter first to match LocalSource & MangaViewModel chapter gap expectations
                    list.reversed()
                } else {
                    list.sortedWith { c1, c2 ->
                        c2.name.compareToCaseInsensitiveNaturalOrder(c1.name)
                    }
                }
            }

        // Copy the cover from the first chapter found if not available
        if (manga.thumbnail_url.isNullOrBlank()) {
            chapters.lastOrNull()?.let { chapter ->
                updateCover(chapter, manga)
            }
        }

        chapters
    }

    // Filters
    override fun getFilterList() = FilterList(OrderBy.Popular(context))

    // Unused stuff
    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException("Unused")

    fun getFormat(chapter: SChapter): Format {
        try {
            val cleanUrl = chapter.url
                .substringBefore(EPUB_CHAPTER_ANCHOR)
                .substringBefore(LOCAL_TEXT_ANCHOR)
            val targetFile = fileSystem.resolveRelativeFile(cleanUrl)
            return targetFile?.let(Format.Companion::valueOf)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
        } catch (e: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format))
        } catch (e: Exception) {
            throw e
        }
    }

    fun readLocalTextChapter(chapter: SChapter): String {
        val cleanUrl = chapter.url
            .substringBefore(EPUB_CHAPTER_ANCHOR)
            .substringBefore(LOCAL_TEXT_ANCHOR)
        val entry = fileSystem.resolveRelativeFile(cleanUrl)
            ?: throw java.io.IOException(context.stringResource(MR.strings.chapter_not_found))
        val targetFile = if (entry.isDirectory) {
            resolveTextFileInsideChapterDir(entry)
                ?: throw java.io.IOException(context.stringResource(MR.strings.chapter_not_found))
        } else {
            entry
        }
        return targetFile.openInputStream().bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun resolveTextFileInsideChapterDir(dir: UniFile): UniFile? {
        sequenceOf("chapter.txt", "chapter.html", "chapter.htm")
            .mapNotNull(dir::findFile)
            .firstOrNull { it.isFile }
            ?.let { return it }
        return dir.listFiles().orEmpty()
            .filter {
                it.isFile &&
                    !it.name.orEmpty().startsWith('.') &&
                    it.extension.orEmpty().lowercase() in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS &&
                    !it.name.orEmpty().contains("traduzido", ignoreCase = true) &&
                    !it.nameWithoutExtension.orEmpty().equals("details", ignoreCase = true)
            }
            .sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
            .firstOrNull()
    }

    /** True when the archive entry exists and its header identifies a supported image. */
    private fun isImageEntry(reader: mihon.core.archive.ArchiveReader, name: String): Boolean {
        val stream = reader.getInputStream(name) ?: return false
        return stream.use { ImageUtil.findImageType(it) != null }
    }

    private fun updateCover(chapter: SChapter, manga: SManga): UniFile? {
        return try {
            when (val format = getFormat(chapter)) {
                is Format.Directory -> {
                    val entry = format.file.listFiles()
                        ?.sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(
                                f2.name.orEmpty(),
                            )
                        }
                        ?.find {
                            !it.isDirectory && ImageUtil.isImage(it.name) { it.openInputStream() }
                        }

                    entry?.let { coverManager.update(manga, it.openInputStream()) }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                                .find { it.isFile && isImageEntry(reader, it.name) }
                        }

                        val stream = entry?.let { reader.getInputStream(it.name) }
                        stream?.let { coverManager.update(manga, it) }
                    }
                }
                is Format.Epub -> {
                    format.file.epubReader(context).use { epub ->
                        val metadataCover = runCatching {
                            EpubBookParser.parse(epub).metadata.coverEntryPath
                        }.getOrNull()
                        val entry = metadataCover ?: epub.getImagesFromPages().firstOrNull()

                        entry?.let { epub.getInputStream(it) }?.let { coverManager.update(manga, it) }
                    }
                }
                is Format.Mobi -> {
                    val cachedEpub = MobiEpubConverter.convertUniFileToCachedEpub(context, format.file)
                    UniFile.fromFile(cachedEpub)?.epubReader(context)?.use { epub ->
                        val metadataCover = runCatching {
                            EpubBookParser.parse(epub).metadata.coverEntryPath
                        }.getOrNull()
                        val entry = metadataCover ?: epub.getImagesFromPages().firstOrNull()

                        entry?.let { epub.getInputStream(it) }?.let { coverManager.update(manga, it) }
                    }
                }
                is Format.Pdf -> {
                    PdfCoverHelper.renderCoverStream(context, format.file.uri)?.use { stream ->
                        coverManager.update(manga, stream)
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error updating cover for ${manga.title}" }
            null
        }
    }

    /**
     * Deletes a local `.txt`, `.html`, or folder novel chapter from storage so it does not
     * reappear on refresh. Strictly refuses deleting individual chapters inside `.epub` archives.
     */
    fun deleteNovelChapter(mangaUrl: String, chapterUrl: String) {
        if (chapterUrl.contains(EPUB_CHAPTER_ANCHOR)) {
            throw java.io.IOException("An individual EPUB chapter cannot be deleted from the source file")
        }
        val cleanChapter = chapterUrl.substringBefore('#')
        val mangaPath = mangaUrl.trimEnd('/')
        if (!cleanChapter.startsWith("$mangaPath/")) {
            throw java.io.IOException("Chapter is outside the local work directory")
        }
        val rel = cleanChapter.removePrefix("$mangaPath/").trim('/')
        if (rel.isEmpty() || rel.contains("..")) {
            throw java.io.IOException("Invalid local novel chapter path")
        }
        val mangaDir = fileSystem.getMangaDirectory(mangaUrl)
            ?: throw java.io.IOException("Local directory not found")
        val segments = rel.split('/').filter { it.isNotBlank() }
        val target = when (segments.size) {
            1 -> mangaDir.findFile(segments[0])
            2 -> {
                val chapterDir = mangaDir.findFile(segments[0])
                val file = chapterDir?.findFile(segments[1])
                val ext = file?.extension.orEmpty().lowercase()
                if (file == null || !file.isFile || ext !in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS) {
                    throw java.io.IOException("Local novel chapter file is invalid")
                }
                chapterDir
            }
            else -> throw java.io.IOException("Invalid local novel chapter path")
        } ?: return

        if (segments.size == 1) {
            val ext = target.extension.orEmpty().lowercase()
            if (target.isFile && ext !in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS) {
                throw java.io.IOException("Local novel chapter file is invalid")
            }
        }
        if (!deleteUniFileRecursively(target)) {
            throw java.io.IOException("Unable to delete local novel chapter")
        }
    }

    private fun deleteUniFileRecursively(file: UniFile): Boolean {
        if (file.isDirectory && file.listFiles().orEmpty().any { !deleteUniFileRecursively(it) }) {
            return false
        }
        return file.delete()
    }

    companion object {
        const val ID = 0L
        const val HELP_URL = "https://mihon.app/docs/guides/local-source/"
        const val EPUB_CHAPTER_ANCHOR = "#epub_ch="
        const val LOCAL_TEXT_ANCHOR = "#local_text=1"

        fun isLocalTextChapter(url: String): Boolean {
            if (url.contains(LOCAL_TEXT_ANCHOR, ignoreCase = true)) return true
            val clean = url.substringBefore('#').lowercase()
            val ext = clean.substringAfterLast('.', "")
            return ext in LocalSourceFileSystem.TEXT_NOVEL_EXTENSIONS
        }

        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds
    }
}

fun Manga.isLocal(): Boolean = source == LocalSource.ID || source == LocalAnimeSource.ID

fun Source.isLocal(): Boolean = id == LocalSource.ID || id == LocalAnimeSource.ID

fun DomainSource.isLocal(): Boolean = id == LocalSource.ID || id == LocalAnimeSource.ID
