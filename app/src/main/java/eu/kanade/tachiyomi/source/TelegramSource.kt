package eu.kanade.tachiyomi.source

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.tachiyomi.data.telegram.TelegramDocumentClassifier
import eu.kanade.tachiyomi.data.telegram.TelegramDownloadStage
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import eu.kanade.tachiyomi.data.telegram.TelegramWorkEntry
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.PdfDocumentSession
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.core.archive.EpubBookParser
import mihon.core.archive.epubReader
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class TelegramSource(
    private val context: Context,
) : HttpSource(), UnmeteredSource {

    private val telegramCloudManager: TelegramCloudManager by injectLazy()
    private val telegramExtensionManager: TelegramExtensionManager by injectLazy()
    private val preferences: TelegramPreferences by injectLazy()

    override val id: Long = ID
    override val name: String = "Telegram"
    override val lang: String = "other" // Coloca na aba "Outras" igual a Fonte Local
    override val supportsLatest: Boolean = false
    override val baseUrl: String = "http://telegram-cache"

    private val pdfLock = Any()
    private var activePdfKey: String? = null
    private var activePdfSession: PdfDocumentSession? = null
    private val digestToChapterUrl = ConcurrentHashMap<String, String>()

    override val client: OkHttpClient by lazy {
        Injekt.get<NetworkHelper>().client.newBuilder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.startsWith("http://telegram-cache/") -> {
                        val path = url.substringAfter("http://telegram-cache/")
                        var file = resolvePageFile(path)
                        if (file == null || !file.exists() || file.length() == 0L) {
                            val dirSegment = path.substringBefore('/', "")
                            val chapterUrl = digestToChapterUrl[dirSegment]
                            if (!chapterUrl.isNullOrBlank()) {
                                runCatching {
                                    runBlocking {
                                        getPageList(SChapter.create().apply { this.url = chapterUrl })
                                    }
                                }
                                file = resolvePageFile(path)
                            }
                        }
                        if (file == null || !file.exists() || file.length() == 0L) {
                            return@addInterceptor buildNotFoundResponse(chain.request())
                        }
                        val body = file.readBytes()
                        val mimeType = when (file.extension.lowercase()) {
                            "png" -> "image/png"
                            "webp" -> "image/webp"
                            "gif" -> "image/gif"
                            "avif" -> "image/avif"
                            else -> "image/jpeg"
                        }
                        buildBinaryResponse(chain.request(), body, mimeType)
                    }
                    url.startsWith("http://telegram-ext-cover/") -> {
                        val workId = url.substringAfter("http://telegram-ext-cover/")
                        val coverPath = telegramExtensionManager.works.value
                            .firstOrNull { it.id == workId }
                            ?.customCoverPath
                            .orEmpty()
                        val file = coverPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
                            ?: return@addInterceptor buildNotFoundResponse(chain.request())
                        buildBinaryResponse(chain.request(), file.readBytes(), "image/png")
                    }
                    url.startsWith("http://telegram-ext-pdf/") -> {
                        val parts = url.removePrefix("http://telegram-ext-pdf/").split('/')
                        if (parts.size == 3) {
                            val channelId = Uri.decode(parts[0])
                            val msgId = parts[1].toLongOrNull() ?: 0L
                            val pageIdx = parts[2].toIntOrNull() ?: 0
                            val bytes = renderPdfPageBytes(channelId, msgId, pageIdx)
                            if (bytes.isEmpty()) {
                                buildNotFoundResponse(chain.request())
                            } else {
                                buildBinaryResponse(chain.request(), bytes, "image/png")
                            }
                        } else {
                            buildNotFoundResponse(chain.request())
                        }
                    }
                    else -> chain.proceed(chain.request())
                }
            }.build()
    }

    private fun buildBinaryResponse(request: Request, body: ByteArray, mimeType: String): Response {
        return Response.Builder()
            .code(200)
            .message("OK")
            .protocol(Protocol.HTTP_1_1)
            .request(request)
            .body(body.toResponseBody(mimeType.toMediaTypeOrNull()))
            .build()
    }

    private fun buildNotFoundResponse(request: Request): Response {
        return Response.Builder()
            .code(404)
            .message("Not Found")
            .protocol(Protocol.HTTP_1_1)
            .request(request)
            .body(ByteArray(0).toResponseBody(null))
            .build()
    }

    internal fun hasValidCachedPageUrls(pages: List<Page>): Boolean {
        if (pages.isEmpty()) return false
        return pages.all { page ->
            val imgUrl = page.imageUrl
            if (imgUrl != null && imgUrl.startsWith("http://telegram-cache/")) {
                val file = resolvePageFile(imgUrl.substringAfter("http://telegram-cache/"))
                file != null && file.isFile && file.length() > 0L
            } else {
                true
            }
        }
    }

    private fun renderPdfPageBytes(channelId: String, messageId: Long, pageIdx: Int): ByteArray {
        val key = "$channelId::$messageId"
        return synchronized(pdfLock) {
            if (activePdfKey != key || activePdfSession == null) {
                activePdfSession?.close()
                activePdfSession = null
                activePdfKey = null
                val file = runBlocking { telegramExtensionManager.downloadDocumentByKey(channelId, messageId) }
                if (file != null && file.exists()) {
                    activePdfSession = runCatching { PdfDocumentSession.open(context, Uri.fromFile(file)) }.getOrNull()
                    activePdfKey = key
                }
            }
            activePdfSession?.let { sess ->
                runCatching { sess.renderPngBytesBlocking(pageIdx) }.getOrNull()
            } ?: ByteArray(0)
        }
    }

    private fun TelegramWorkEntry.toSManga(): SManga = SManga.create().apply {
        title = this@toSManga.title
        url = "$EXT_WORK_PREFIX${this@toSManga.id}"
        description = this@toSManga.description
        author = this@toSManga.author.ifBlank { null }
        artist = this@toSManga.artist.ifBlank { null }
        genre = (this@toSManga.genres + this@toSManga.tags + this@toSManga.categories)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(", ")
            .ifBlank { null }
        status = this@toSManga.status
        thumbnail_url = this@toSManga.customCoverPath
            .takeIf { it.isNotBlank() && File(it).exists() }
            ?.let { "http://telegram-ext-cover/${this@toSManga.id}" }
        initialized = true
    }

    /**
     * Maps a `telegram-cache` URL path to a cached page file, rejecting path traversal.
     */
    private fun resolvePageFile(rawPath: String): File? {
        val separator = rawPath.indexOf('/')
        if (separator <= 0) return null
        val dirSegment = rawPath.substring(0, separator)
        val encodedFileSegment = rawPath.substring(separator + 1)
        if (!PAGE_DIR_SEGMENT_REGEX.matches(dirSegment)) return null
        // OkHttp percent-encodes the URL, so decode back to the on-disk file name.
        val fileSegment = runCatching {
            java.net.URLDecoder.decode(encodedFileSegment.replace("+", "%2B"), "UTF-8")
        }.getOrNull() ?: return null
        if (fileSegment.isEmpty() || fileSegment.contains('/') || fileSegment.contains('\\') || fileSegment.contains("..")) {
            return null
        }
        val rootDir = File(context.cacheDir, "telegram_pages")
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull() ?: return null
        val canonicalDir = runCatching { File(rootDir, dirSegment).canonicalFile }.getOrNull() ?: return null
        if (canonicalDir.parentFile != canonicalRoot) return null
        val candidate = runCatching { File(canonicalDir, fileSegment).canonicalFile }.getOrNull() ?: return null
        return candidate.takeIf { it.parentFile == canonicalDir }
    }

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        telegramExtensionManager.ensureCatalogLoaded()
        val tExtMs = (System.nanoTime() - t0) / 1_000_000L

        val extEntries = telegramExtensionManager.works.value
        val cloudEntries = telegramCloudManager.getCloudIndex().filterNot { it.isNovel }
        val totalSize = extEntries.size + cloudEntries.size

        val pageSize = 30
        val fromIndex = (page - 1).coerceAtLeast(0) * pageSize
        if (fromIndex >= totalSize) {
            return@withContext MangasPage(emptyList(), false)
        }
        val toIndex = minOf(fromIndex + pageSize, totalSize)
        val slice = ArrayList<SManga>(toIndex - fromIndex)
        for (idx in fromIndex until toIndex) {
            if (idx < extEntries.size) {
                slice.add(extEntries[idx].toSManga())
            } else {
                val cloudManga = cloudEntries[idx - extEntries.size]
                slice.add(
                    SManga.create().apply {
                        title = cloudManga.title
                        url = cloudManga.title
                        description = cloudManga.description
                        thumbnail_url = cloudManga.coverUrl
                        status = SManga.UNKNOWN
                    },
                )
            }
        }
        val totalMs = (System.nanoTime() - t0) / 1_000_000L
        logcat(logcat.LogPriority.INFO) {
            "[NoxPerf][TelegramSource] popular page=$page slice=${slice.size}/$totalSize extLoad=${tExtMs}ms total=${totalMs}ms"
        }
        MangasPage(slice, toIndex < totalSize)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = getPopularManga(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(
        Dispatchers.IO,
    ) {
        val t0 = System.nanoTime()
        telegramExtensionManager.ensureCatalogLoaded()
        val qNorm = TelegramDocumentClassifier.normalizeSearchKey(query)
        val extMatches = telegramExtensionManager.works.value
            .filter {
                qNorm.isBlank() ||
                    TelegramDocumentClassifier.normalizeSearchKey(it.title).contains(qNorm) ||
                    TelegramDocumentClassifier.normalizeSearchKey(it.author).contains(qNorm) ||
                    it.tags.any { t -> TelegramDocumentClassifier.normalizeSearchKey(t).contains(qNorm) }
            }
        val cloudMatches = telegramCloudManager.getCloudIndex()
            .filterNot { it.isNovel }
            .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }

        val totalSize = extMatches.size + cloudMatches.size
        val pageSize = 30
        val fromIndex = (page - 1).coerceAtLeast(0) * pageSize
        if (fromIndex >= totalSize) {
            return@withContext MangasPage(emptyList(), false)
        }
        val toIndex = minOf(fromIndex + pageSize, totalSize)
        val slice = ArrayList<SManga>(toIndex - fromIndex)
        for (idx in fromIndex until toIndex) {
            if (idx < extMatches.size) {
                slice.add(extMatches[idx].toSManga())
            } else {
                val cloudManga = cloudMatches[idx - extMatches.size]
                slice.add(
                    SManga.create().apply {
                        title = cloudManga.title
                        url = cloudManga.title
                        description = cloudManga.description
                        thumbnail_url = cloudManga.coverUrl
                        status = SManga.UNKNOWN
                    },
                )
            }
        }
        val totalMs = (System.nanoTime() - t0) / 1_000_000L
        logcat(logcat.LogPriority.INFO) {
            "[NoxPerf][TelegramSource] search page=$page slice=${slice.size}/$totalSize total=${totalMs}ms"
        }
        MangasPage(slice, toIndex < totalSize)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = supervisorScope {
        telegramExtensionManager.ensureCatalogLoaded()
        val immediateChapters = if (fetchChapters) internalGetChapterList(manga) else null

        // Query ONLY this work's single topic directly (never rescan the entire 100+ topic channel)
        // on every manual pull-to-refresh and automatic library update so newly posted chapters
        // appear immediately with minimal RPC latency (~0.3-1.2s).
        val resolvedChapters = if (fetchChapters && manga.url.startsWith(EXT_WORK_PREFIX)) {
            val workId = manga.url.removePrefix(EXT_WORK_PREFIX)
            if (telegramExtensionManager.ensureReadyIfSessionExists(timeoutMs = 8_000L)) {
                withTimeoutOrNull(15_000L) {
                    telegramExtensionManager.syncWorkChannelIncremental(workId, forceRefresh = true)
                }
                internalGetChapterList(manga)
            } else {
                immediateChapters
            }
        } else {
            immediateChapters
        }

        val asyncManga = if (fetchDetails) async { internalGetMangaDetails(manga) } else null
        SMangaUpdate(asyncManga?.await() ?: manga, resolvedChapters ?: chapters)
    }

    private suspend fun internalGetMangaDetails(manga: SManga): SManga = withContext(Dispatchers.IO) {
        telegramExtensionManager.ensureCatalogLoaded()
        if (manga.url.startsWith(EXT_WORK_PREFIX)) {
            val workId = manga.url.removePrefix(EXT_WORK_PREFIX)
            val work = telegramExtensionManager.works.value.firstOrNull { it.id == workId }
            return@withContext work?.toSManga() ?: manga
        }
        val index = telegramCloudManager.getCloudIndex()
        val cloudManga = index.find { it.title == manga.url }
        if (cloudManga != null) {
            manga.apply {
                title = cloudManga.title
                description = cloudManga.description
                thumbnail_url = cloudManga.coverUrl
            }
        }
        manga
    }

    private suspend fun internalGetChapterList(manga: SManga): List<SChapter> = withContext(Dispatchers.IO) {
        telegramExtensionManager.ensureCatalogLoaded()
        if (manga.url.startsWith(EXT_WORK_PREFIX)) {
            val workId = manga.url.removePrefix(EXT_WORK_PREFIX)
            val resolved = telegramExtensionManager.resolveDocsForWork(workId)
            val chapters = mutableListOf<SChapter>()
            for (item in resolved) {
                val baseKey = "$EXT_CHAPTER_PREFIX${item.channel.id}::${item.doc.messageId}"
                val isEpub = item.formatExt == "epub" || item.doc.fileName.endsWith(".epub", ignoreCase = true)
                val cachedLocal = item.doc.localPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0L }

                val effectiveSubChapters = when {
                    item.doc.internalSubChapters.size >= 2 -> item.doc.internalSubChapters
                    (item.formatExt == "zip" || item.formatExt == "cbz") &&
                        item.doc.sizeBytes >= 32L * 1024L * 1024L &&
                        telegramExtensionManager.ensureReadyIfSessionExists(timeoutMs = 8_000L) -> {
                        withTimeoutOrNull(4_000L) {
                            telegramExtensionManager.prefetchRemoteZipSubChapters(item.channel.id, item.doc)
                        }.orEmpty()
                    }
                    else -> emptyList()
                }

                if (isEpub) {
                    if (cachedLocal != null) {
                        val parsedBook = runCatching {
                            EpubBookParser.parse(UniFile.fromFile(cachedLocal)!!.epubReader(context), item.displayTitle)
                        }.getOrNull()
                        if (parsedBook != null && parsedBook.chapters.isNotEmpty()) {
                            parsedBook.chapters.forEachIndexed { idx, epubCh ->
                                chapters.add(
                                    SChapter.create().apply {
                                        url = "$baseKey${LocalSource.EPUB_CHAPTER_ANCHOR}${epubCh.spineIndex}"
                                        name = epubCh.title.ifBlank { "${item.displayTitle} (${idx + 1})" }
                                        date_upload = item.doc.dateEpochMillis
                                        chapter_number = (idx + 1).toFloat()
                                    },
                                )
                            }
                            continue
                        }
                    }
                    chapters.add(
                        SChapter.create().apply {
                            url = "$baseKey${LocalSource.EPUB_CHAPTER_ANCHOR}0"
                            name = item.displayTitle
                            date_upload = item.doc.dateEpochMillis
                            chapter_number = item.chapterNumber
                        },
                    )
                } else if (effectiveSubChapters.size >= 2) {
                    for (sub in effectiveSubChapters) {
                        chapters.add(
                            SChapter.create().apply {
                                url = "$baseKey$EXT_SUB_PREFIX${Uri.encode(sub.internalPath)}"
                                name = sub.title
                                date_upload = item.doc.dateEpochMillis
                                chapter_number = sub.chapterNumber
                            },
                        )
                    }
                } else {
                    chapters.add(
                        SChapter.create().apply {
                            url = baseKey
                            name = item.displayTitle
                            date_upload = item.doc.dateEpochMillis
                            chapter_number = item.chapterNumber
                        },
                    )
                }
            }
            return@withContext chapters.reversed()
        }

        val index = telegramCloudManager.getCloudIndex()
        val cloudManga = index.find { it.title == manga.url } ?: return@withContext emptyList()

        cloudManga.chapters.map { cloudChapter ->
            SChapter.create().apply {
                url = "${manga.url}||${cloudChapter.name}"
                name = cloudChapter.name
                date_upload = cloudChapter.date
                chapter_number = cloudChapter.name.replace(Regex("""[^0-9.]"""), "").toFloatOrNull() ?: -1f
            }
        }.reversed()
    }

    /**
     * Resolves and returns a cached local UniFile for a Telegram EPUB chapter so [NovelReaderActivity]
     * can render reflowable EPUB novels directly without re-downloading.
     */
    suspend fun openEpubUniFile(chapterUrl: String): UniFile? = withContext(Dispatchers.IO) {
        if (!chapterUrl.startsWith(EXT_CHAPTER_PREFIX)) return@withContext null
        val clean = chapterUrl.removePrefix(EXT_CHAPTER_PREFIX).substringBefore(LocalSource.EPUB_CHAPTER_ANCHOR)
        val parts = clean.split("::", limit = 2)
        if (parts.size != 2) return@withContext null
        val channelId = parts[0]
        val msgId = parts[1].toLongOrNull() ?: return@withContext null
        val docFile = telegramExtensionManager.downloadDocumentByKey(channelId, msgId) ?: return@withContext null
        UniFile.fromFile(docFile)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        if (chapter.url.startsWith(EXT_CHAPTER_PREFIX)) {
            val cleanBeforeAnchor = chapter.url.removePrefix(EXT_CHAPTER_PREFIX)
                .substringBefore(LocalSource.EPUB_CHAPTER_ANCHOR)
            val subPathEncoded = cleanBeforeAnchor.substringAfter(EXT_SUB_PREFIX, "").takeIf { EXT_SUB_PREFIX in cleanBeforeAnchor }
            val keyPart = cleanBeforeAnchor.substringBefore(EXT_SUB_PREFIX)
            val parts = keyPart.split("::", limit = 2)
            if (parts.size != 2) return@withContext emptyList()
            val channelId = parts[0]
            val msgId = parts[1].toLongOrNull() ?: return@withContext emptyList()
            val docFile = telegramExtensionManager.downloadDocumentByKey(channelId, msgId)
                ?: return@withContext emptyList()
            telegramExtensionManager.updateDownloadStage(channelId, msgId, TelegramDownloadStage.EXTRACTING)
            if (docFile.extension.equals("pdf", ignoreCase = true)) {
                val pageCount = runCatching {
                    PdfDocumentSession.open(context, Uri.fromFile(docFile)).use { it.pageCount }
                }.getOrDefault(0)
                telegramExtensionManager.updateDownloadStage(channelId, msgId, TelegramDownloadStage.OPENING_READER)
                return@withContext List(pageCount) { idx ->
                    Page(idx, "", "http://telegram-ext-pdf/${Uri.encode(channelId)}/$msgId/$idx")
                }
            }
            val subPath = subPathEncoded?.let { Uri.decode(it) }
            val resultPages = extractZipPages(chapter.url, docFile, subPathFilter = subPath)
            telegramExtensionManager.updateDownloadStage(
                channelId,
                msgId,
                if (resultPages.isNotEmpty()) TelegramDownloadStage.OPENING_READER else TelegramDownloadStage.FAILED,
            )
            return@withContext resultPages
        }

        val parts = chapter.url.split("||")
        if (parts.size != 2) return@withContext emptyList()

        val mangaTitle = parts[0]
        val chapterName = parts[1]

        val index = telegramCloudManager.getCloudIndex()
        val cloudManga = index.find { it.title == mangaTitle } ?: return@withContext emptyList()
        val cloudChapter = cloudManga.chapters.find { it.name == chapterName } ?: return@withContext emptyList()

        val chatId = cloudChapter.chatId.takeIf { it != 0L }
            ?: preferences.chatId.get().toLongOrNull()
            ?: return@withContext emptyList()

        telegramCloudManager.showNotification("Telegram", "Baixando capítulo da nuvem...", ongoing = true)
        val downloadedPath = telegramCloudManager.downloadChapterFile(mangaTitle, cloudChapter, chatId)
        if (downloadedPath.isNullOrBlank()) {
            telegramCloudManager.showNotification("Telegram", "Falha ao baixar da nuvem.", autoDismiss = true)
            return@withContext emptyList()
        }

        val cbzFile = File(downloadedPath)
        val pages = try {
            extractZipPages(chapter.url, cbzFile)
        } finally {
            telegramCloudManager.releaseDownloadedFile(downloadedPath, cloudChapter.fileId)
            telegramCloudManager.showNotification("Telegram", "Capítulo carregado!", autoDismiss = true)
        }
        pages
    }

    private fun extractZipPages(
        chapterUrlKey: String,
        archiveFile: File,
        subPathFilter: String? = null,
    ): List<Page> {
        val inspection = TelegramDocumentClassifier.inspectZipArchiveSafely(archiveFile)
        if (!inspection.isValid) {
            return emptyList()
        }

        // SHA-256 deterministic directory key prevents cross-work hashCode collisions in cache.
        val chapterKeyDigest = sha256Hex(chapterUrlKey)
        digestToChapterUrl[chapterKeyDigest] = chapterUrlKey
        val rootDir = File(context.cacheDir, "telegram_pages")
        val extractDir = File(rootDir, chapterKeyDigest)
        val existingCached = extractDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L }
            ?.sortedBy { it.name }
            .orEmpty()
        if (existingCached.isNotEmpty()) {
            extractDir.setLastModified(System.currentTimeMillis())
            return existingCached.mapIndexed { idx, file ->
                Page(idx, "", "http://telegram-cache/$chapterKeyDigest/${file.name}")
            }
        }
        if (extractDir.exists()) {
            extractDir.deleteRecursively()
        }
        extractDir.mkdirs()
        pruneStalePageDirs(rootDir, keepHash = chapterKeyDigest)

        val pages = mutableListOf<Page>()
        runCatching {
            ZipFile(archiveFile).use { zip ->
                val isNestedArchive = subPathFilter != null &&
                    (subPathFilter.endsWith(".cbz", true) || subPathFilter.endsWith(".zip", true))
                if (isNestedArchive) {
                    if (!TelegramDocumentClassifier.isSafeArchiveEntryPath(subPathFilter)) return@use
                    val nestedEntry = zip.getEntry(subPathFilter) ?: return@use
                    zip.getInputStream(nestedEntry).use { innerStream ->
                        extractPagesFromZipStream(innerStream, extractDir, chapterKeyDigest, pages)
                    }
                    return@use
                }

                val entries = zip.entries().toList()
                    .filter { !it.isDirectory && !it.name.contains("__MACOSX") && TelegramDocumentClassifier.isSafeArchiveEntryPath(it.name) }
                    .filter { entry ->
                        if (subPathFilter != null && !entry.name.startsWith("$subPathFilter/")) return@filter false
                        val ext = entry.name.substringAfterLast('.', "").lowercase()
                        ext in IMAGE_EXTENSIONS
                    }
                    .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }

                if (entries.isEmpty() && subPathFilter == null) {
                    val firstNested = zip.entries().asSequence()
                        .filter { !it.isDirectory && !it.name.contains("__MACOSX") && TelegramDocumentClassifier.isSafeArchiveEntryPath(it.name) }
                        .filter { entry ->
                            val ext = entry.name.substringAfterLast('.', "").lowercase()
                            ext == "cbz" || ext == "zip"
                        }
                        .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
                        .firstOrNull()
                    if (firstNested != null) {
                        zip.getInputStream(firstNested).use { innerStream ->
                            extractPagesFromZipStream(innerStream, extractDir, chapterKeyDigest, pages)
                        }
                        return@use
                    }
                }

                entries.forEachIndexed { i, entry ->
                    val rawLeaf = entry.name.replace('\\', '/').substringAfterLast('/')
                    val extractedFile = runCatching {
                        TelegramDocumentClassifier.resolveSafeExtractFile(extractDir, "%04d_%s".format(i, rawLeaf))
                    }.getOrNull() ?: return@forEachIndexed
                    val isValidImage = zip.getInputStream(entry).use { input ->
                        copyCheckedImageStream(input, extractedFile)
                    }
                    if (isValidImage) {
                        pages.add(Page(pages.size, "", "http://telegram-cache/$chapterKeyDigest/${extractedFile.name}"))
                    } else {
                        extractedFile.delete()
                    }
                }
            }
        }.onFailure { it.printStackTrace() }
        return pages
    }

    private fun extractPagesFromZipStream(
        nestedStream: InputStream,
        extractDir: File,
        chapterKeyDigest: String,
        pages: MutableList<Page>,
    ) {
        val tempInnerFiles = mutableListOf<File>()
        ZipInputStream(nestedStream).use { zis ->
            var entryCount = 0
            var totalBytes = 0L
            var entry = zis.nextEntry
            while (entry != null && entryCount < TelegramDocumentClassifier.MAX_ARCHIVE_ENTRIES) {
                entryCount++
                val name = entry.name.orEmpty()
                if (!entry.isDirectory &&
                    !name.contains("__MACOSX") &&
                    TelegramDocumentClassifier.isSafeArchiveEntryPath(name) &&
                    name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
                ) {
                    val rawLeaf = name.replace('\\', '/').substringAfterLast('/')
                    val tempFile = runCatching {
                        TelegramDocumentClassifier.resolveSafeExtractFile(extractDir, rawLeaf)
                    }.getOrNull()
                    if (tempFile != null) {
                        val valid = copyCheckedImageStream(zis, tempFile)
                        if (valid) {
                            totalBytes += tempFile.length()
                            if (totalBytes <= TelegramDocumentClassifier.MAX_UNCOMPRESSED_BYTES) {
                                tempInnerFiles.add(tempFile)
                            } else {
                                tempFile.delete()
                                break
                            }
                        } else {
                            tempFile.delete()
                        }
                    }
                }
                entry = zis.nextEntry
            }
        }
        tempInnerFiles
            .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
            .forEachIndexed { idx, file ->
                val ordered = runCatching {
                    TelegramDocumentClassifier.resolveSafeExtractFile(extractDir, "%04d_%s".format(idx, file.name))
                }.getOrNull() ?: return@forEachIndexed
                if (ordered != file) file.renameTo(ordered)
                pages.add(Page(idx, "", "http://telegram-cache/$chapterKeyDigest/${ordered.name}"))
            }
    }

    private fun copyCheckedImageStream(input: InputStream, destFile: File): Boolean {
        val header = ByteArray(16)
        val firstRead = input.read(header)
        if (firstRead < 4 || !TelegramDocumentClassifier.isValidImageHeader(header, firstRead)) {
            return false
        }
        var total = firstRead.toLong()
        destFile.outputStream().use { out ->
            out.write(header, 0, firstRead)
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > TelegramDocumentClassifier.MAX_SINGLE_ENTRY_BYTES) {
                    return false
                }
                out.write(buffer, 0, read)
            }
        }
        return true
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /**
     * Removes page folders that have not been touched for a while, but never the
     * folder of the chapter currently being opened.
     */
    private fun pruneStalePageDirs(rootDir: File, keepHash: String) {
        val cutoff = System.currentTimeMillis() - PAGE_CACHE_TTL_MS
        rootDir.listFiles()
            ?.filter { it.isDirectory && it.name != keepHash && it.lastModified() < cutoff }
            ?.forEach { it.deleteRecursively() }
    }

    override fun imageRequest(page: Page): Request {
        return Request.Builder().url(page.imageUrl!!).build()
    }

    override fun getFilterList(): FilterList = FilterList()

    companion object {
        const val ID = 9876543210L
        const val EXT_WORK_PREFIX = "ext://"
        const val EXT_CHAPTER_PREFIX = "extch://"
        private const val EXT_SUB_PREFIX = "::sub="
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
        private val PAGE_DIR_SEGMENT_REGEX = Regex("^[0-9a-f]{1,32}$")
        private const val PAGE_CACHE_TTL_MS = 24 * 60 * 60 * 1000L
    }
}
