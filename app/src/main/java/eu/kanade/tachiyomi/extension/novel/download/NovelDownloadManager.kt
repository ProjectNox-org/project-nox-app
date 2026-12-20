package eu.kanade.tachiyomi.extension.novel.download

import android.app.Application
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.DownloadPauseState
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.extension.novel.NovelSourceWrapper
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import logcat.LogPriority
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal fun selectWritableNovelCacheDir(
    novelsRootPath: String?,
    internalFallback: File,
    cacheDirName: String = ".nox_cache",
    onExternalFallback: ((String) -> Unit)? = null,
): File {
    if (!novelsRootPath.isNullOrBlank()) {
        val external = File(novelsRootPath, cacheDirName)
        val probeOk = runCatching {
            if (!external.isDirectory) {
                external.mkdirs()
            }
            if (!external.isDirectory || !external.canWrite()) return@runCatching false
            // Android 11+ Scoped Storage FUSE can report canWrite() == true on directories while
            // rejecting O_CREAT for non-media `.txt` files with EPERM. Probe a nested `.txt` write.
            val probeFile = File(external, ".write_probe_${java.util.UUID.randomUUID()}.txt")
            probeFile.writeText("1")
            val exists = probeFile.isFile
            probeFile.delete()
            exists
        }.getOrDefault(false)
        if (probeOk) {
            return external
        }
        onExternalFallback?.invoke(
            "External novel cache directory unavailable (${external.absolutePath}); falling back to ${internalFallback.absolutePath}",
        )
    }
    if (!internalFallback.isDirectory) {
        internalFallback.mkdirs()
    }
    return internalFallback
}

object NovelDownloadManager {

    private const val MAX_CONCURRENT_DOWNLOADS = 3

    /** Directory (inside the novels root) that holds the app's chapter text cache. */
    private const val NOVEL_CACHE_DIR = ".nox_cache"
    private const val LEGACY_CACHE_DIR = "novel_downloads"
    private const val TEMP_SUFFIX = ".tmp"

    /** Age after which a leftover `.tmp` file is considered stale. */
    private const val STALE_TEMP_AGE_MS = 60 * 60 * 1000L
    private val HTML_TAG_REGEX = Regex(
        "(?i)<\\s*/?\\s*(p|div|br|span|img|a|b|strong|i|em|u|s|hr|h[1-6]|ul|ol|li|blockquote|" +
            "table|thead|tbody|tr|td|th|section|article|main|figure|figcaption|script|style|" +
            "noscript|iframe|nav|header|footer|aside|ruby|rt|rp|sup|sub|font|center|pre|code|" +
            "small|big|dl|dt|dd)\\b[^>]*>",
    )
    private val app: Application by lazy { Injekt.get() }
    private val sourceManager: SourceManager by lazy { Injekt.get() }
    private val storageManager: StorageManager by lazy { Injekt.get() }
    private val translationPreferences: TranslationPreferences by lazy { Injekt.get() }
    private val downloadProvider: DownloadProvider by lazy { Injekt.get() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lowMemoryDevice by lazy {
        val manager = app.getSystemService(android.app.ActivityManager::class.java)
        manager?.isLowRamDevice == true || Runtime.getRuntime().maxMemory() <= 192L * 1024 * 1024
    }
    private val downloadSemaphore by lazy { Semaphore(if (lowMemoryDevice) 2 else MAX_CONCURRENT_DOWNLOADS) }

    // Resolved lazily under baseDirLock and invalidated when the storage root changes: prevents
    // concurrent startup coroutines from hitting mkdirs() races or caching an unwritable external path.
    private val baseDirLock = Any()
    @Volatile
    private var baseDirCache: File? = null
    private val baseDir: File
        get() = baseDirCache ?: synchronized(baseDirLock) {
            baseDirCache ?: resolveBaseDir().also { baseDirCache = it }
        }
    private val activeJobs = ConcurrentHashMap<Long, Job>()

    private val _downloadedChapters = MutableStateFlow<Set<Long>>(emptySet())
    val downloadedChapters: StateFlow<Set<Long>> = _downloadedChapters.asStateFlow()

    private val _downloadingChapters = MutableStateFlow<Set<Long>>(emptySet())
    val downloadingChapters: StateFlow<Set<Long>> = _downloadingChapters.asStateFlow()

    private val _failedDownloads = MutableStateFlow<Map<Long, String>>(emptyMap())
    val failedDownloads: StateFlow<Map<Long, String>> = _failedDownloads.asStateFlow()

    private val _chapterWarnings = MutableStateFlow<Map<Long, String>>(emptyMap())
    val chapterWarnings: StateFlow<Map<Long, String>> = _chapterWarnings.asStateFlow()

    private val _downloadsPaused = MutableStateFlow(runCatching { DownloadPauseState.isPaused(app) }.getOrDefault(false))
    val downloadsPaused: StateFlow<Boolean> = _downloadsPaused.asStateFlow()

    fun setPaused(paused: Boolean) {
        if (paused) pause() else resume()
    }

    fun recordChapterFailure(chapterId: Long, reason: String) {
        _failedDownloads.update { it + (chapterId to reason) }
    }

    fun recordChapterWarning(chapterId: Long, reason: String) {
        _chapterWarnings.update { it + (chapterId to reason) }
    }

    fun clearChapterStatus(chapterId: Long) {
        _failedDownloads.update { it - chapterId }
        _chapterWarnings.update { it - chapterId }
    }

    init {
        refreshDownloadedCache()
        sweepStaleTempFiles()
        scope.launch {
            storageManager.changes.collect {
                synchronized(baseDirLock) {
                    baseDirCache = null
                }
                refreshDownloadedCache()
            }
        }
    }

    /**
     * Resolves the novel cache root through StorageManager, falling back safely to app private
     * storage when the external SAF/FUSE volume cannot expose a writable filesystem directory.
     */
    private fun resolveBaseDir(): File {
        val novelsUniDir = runCatching { storageManager.getNovelDownloadsDirectory() }.getOrNull()
        runCatching { novelsUniDir?.createDirectory(NOVEL_CACHE_DIR) }
        val novelsRootPath = runCatching { novelsUniDir?.filePath }.getOrNull()
        val internalFallback = File(app.filesDir, LEGACY_CACHE_DIR)
        val root = selectWritableNovelCacheDir(
            novelsRootPath = novelsRootPath,
            internalFallback = internalFallback,
            cacheDirName = NOVEL_CACHE_DIR,
            onExternalFallback = { warnMsg -> logcat(LogPriority.WARN) { warnMsg } },
        )
        migrateLegacyCache(root)
        return root
    }

    /**
     * Moves chapters cached by older versions (app private storage) into the resolved root.
     */
    private fun migrateLegacyCache(root: File) {
        val legacy = File(app.filesDir, LEGACY_CACHE_DIR)
        if (legacy.absolutePath == root.absolutePath || !legacy.isDirectory) return

        legacy.listFiles()?.forEach { entry ->
            runCatching {
                val target = File(root, entry.name)
                if (!target.exists()) {
                    entry.copyRecursively(target, overwrite = false)
                }
                entry.deleteRecursively()
            }.onFailure { e ->
                logcat(LogPriority.WARN, e) { "Failed to migrate legacy novel cache entry ${entry.name}" }
            }
        }
    }

    /**
     * Deletes `.tmp` files left behind by an interrupted write, so they are never mistaken for
     * content being written right now.
     */
    private fun sweepStaleTempFiles() {
        val staleBefore = System.currentTimeMillis() - STALE_TEMP_AGE_MS
        scope.launch {
            runCatching {
                baseDir.listFiles()?.forEach { mangaDir ->
                    if (!mangaDir.isDirectory) return@forEach
                    mangaDir.listFiles()?.forEach files@{ file ->
                        if (!file.name.endsWith(TEMP_SUFFIX)) return@files
                        if (file.lastModified() >= staleBefore) return@files
                        logcat(LogPriority.WARN) { "Deleting stale novel temp file: ${file.name}" }
                        file.delete()
                    }
                }
            }.onFailure { e ->
                logcat(LogPriority.WARN, e) { "Failed to sweep stale novel temp files" }
            }
        }
    }

    fun isChapterDownloading(chapterId: Long): Boolean = _downloadingChapters.value.contains(chapterId)

    private fun getMangaDir(mangaId: Long): File = File(baseDir, mangaId.toString()).apply { mkdirs() }
    internal fun getChapterFile(mangaId: Long, chapterId: Long): File = File(getMangaDir(mangaId), "$chapterId.txt")

    fun readDownloadedChapterRaw(mangaId: Long, chapterId: Long): String? {
        val f = getChapterFile(mangaId, chapterId)
        return if (f.isFile && f.length() > 0L) runCatching { f.readText() }.getOrNull() else null
    }

    internal fun cleanHtmlToPlainTextPublic(html: String): String = cleanHtmlToPlainText(html)

    internal fun stageTestChapterRawText(mangaId: Long, chapterId: Long, rawHtmlOrText: String) {
        getChapterFile(mangaId, chapterId).writeText(rawHtmlOrText)
        _downloadedChapters.update { it + chapterId }
    }

    fun getDownloadCount(mangaId: Long): Int {
        val dir = File(baseDir, mangaId.toString())
        if (!dir.exists() || !dir.isDirectory) return 0
        return dir.listFiles()?.count { it.extension == "txt" && it.length() > 0 } ?: 0
    }

    fun refreshDownloadedCache() {
        scope.launch {
            val ids = mutableSetOf<Long>()
            baseDir.listFiles()?.forEach { mangaFolder ->
                if (mangaFolder.isDirectory) {
                    mangaFolder.listFiles()?.forEach { file ->
                        if (file.extension == "txt" && file.length() > 0) {
                            file.nameWithoutExtension.toLongOrNull()?.let { ids.add(it) }
                        }
                    }
                }
            }
            _downloadedChapters.value = ids
        }
    }

    fun isChapterDownloaded(mangaId: Long, chapterId: Long): Boolean {
        val file = getChapterFile(mangaId, chapterId)
        return file.exists() && file.length() > 0
    }

    fun getDownloadedChapterText(mangaId: Long, chapterId: Long): String? {
        val file = getChapterFile(mangaId, chapterId)
        return if (file.exists() && file.length() > 0) file.readText() else null
    }

    /**
     * Strips scripts, styles, ads, and HTML tags from raw novel plugin output,
     * returning clean paragraphs ready for reading, translation, or EPUB export.
     */
    fun cleanHtmlToPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        val withBreaks = if (HTML_TAG_REGEX.containsMatchIn(raw)) {
            val stripped = runCatching {
                val doc = Jsoup.parse(raw)
                doc.outputSettings().prettyPrint(false)
                doc.select(
                    "script, style, noscript, iframe, nav, header, footer, svg, canvas, " +
                        "form, button, input, select, textarea, aside, .ads, .ad, .advertisement, " +
                        "[style*='display:none'], [style*='display: none'], [hidden]",
                ).remove()
                doc.select("img").remove()
                doc.body().html()
            }.getOrDefault(raw)

            stripped
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</(p|div|h[1-6]|li|blockquote|tr|section|article|pre|figure|figcaption)>"), "\n\n")
                .replace(Regex("(?i)<hr\\s*/?>"), "\n\n* * *\n\n")
                .replace(Regex("(?i)<(p|div)[^>]*>"), "")
                .replace(Regex("<[^>]+>"), "")
        } else {
            raw
        }

        val unescaped = runCatching {
            Parser.unescapeEntities(withBreaks, false)
        }.getOrElse {
            withBreaks
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
        }

        return unescaped
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("[[IMG:") }
            .joinToString("\n\n")
            .trim()
    }

    fun getNovelDir(source: Source, mangaTitle: String): UniFile? {
        val novelsRoot = storageManager.getNovelDownloadsDirectory() ?: return null
        val sourceDirName = downloadProvider.getSourceDirName(source)
        val sourceDir = novelsRoot.createDirectory(sourceDirName) ?: return null
        val mangaDirName = downloadProvider.getMangaDirName(mangaTitle)
        return sourceDir.createDirectory(mangaDirName)
    }

    internal fun saveToNoxFolder(
        source: NovelSourceWrapper,
        manga: Manga,
        chapter: Chapter,
        cleanText: String,
        translatedText: String? = null,
    ) {
        runCatching {
            val mangaDir = getNovelDir(source, manga.title) ?: return
            val chapterDirName = downloadProvider.getChapterDirName(
                chapter.name,
                chapter.scanlator,
                chapter.url,
            )
            val chapterDir = mangaDir.findFile(chapterDirName)
                ?: mangaDir.createDirectory(chapterDirName)
                ?: return

            // Remove legacy duplicate files if present to keep folder compact
            chapterDir.findFile("chapter.html")?.delete()
            chapterDir.findFile("chapter_traduzido.txt")?.delete()

            val finalContent = "\uFEFF" + (translatedText?.takeIf { it.isNotBlank() } ?: cleanText)
            val txtFile = chapterDir.findFile("chapter.txt") ?: chapterDir.createFile("chapter.txt")
            txtFile?.openOutputStream()?.use { out ->
                out.write(finalContent.toByteArray(Charsets.UTF_8))
            }
        }.onFailure { e ->
            logcat(LogPriority.WARN, e) { "Failed to mirror novel chapter into the Nox novels folder" }
        }
    }

    suspend fun downloadChapterDirect(manga: Manga, chapter: Chapter): Boolean = downloadChapter(manga, chapter)

    suspend fun downloadChapter(manga: Manga, chapter: Chapter): Boolean = withContext(Dispatchers.IO) {
        currentCoroutineContext()[Job]?.let { activeJobs[chapter.id] = it }
        _downloadingChapters.update { it + chapter.id }
        val file = getChapterFile(manga.id, chapter.id)
        val tempFile = File(file.parentFile, "${file.name}$TEMP_SUFFIX")
        clearChapterStatus(chapter.id)
        try {
            val source = sourceManager.get(manga.source) as? NovelSourceWrapper
                ?: throw Exception("Fonte não é um plugin de novel")

            // Nuvem Telegram: Tenta puxar de volta primeiro (para o arquivo temporário)
            val telegramCloudManager = Injekt.get<eu.kanade.tachiyomi.data.telegram.TelegramCloudManager>()
            val restored = telegramCloudManager.restoreNovelChapter(manga.title, chapter.name, tempFile)

            currentCoroutineContext().ensureActive()

            val rawContent = if (!restored) {
                val raw = source.getChapterText(manga.url, chapter.url)
                currentCoroutineContext().ensureActive()
                if (raw.isBlank()) return@withContext false
                tempFile.parentFile?.mkdirs()
                tempFile.writeText(raw)
                raw
            } else {
                if (!tempFile.exists() || tempFile.length() == 0L) return@withContext false
                tempFile.readText()
            }

            val cleanText = cleanHtmlToPlainText(rawContent)

            val sourceLangHint = (source as? NovelSourceWrapper)?.lang
            val targetLang = NovelTranslator.resolveTargetLanguageCode("pt", app)
            val skipSameLang = NovelTranslator.shouldSkipTranslationForSameLanguage(
                chapterId = chapter.id,
                rawText = cleanText,
                sourceLangHint = sourceLangHint,
                targetContext = app,
            )
            var translatedText: String? = if (skipSameLang) {
                null
            } else {
                NovelTranslator.getCached(
                    chapterId = chapter.id,
                    targetLang = targetLang,
                    seriesTitle = manga.title,
                    originalText = cleanText,
                )
            }
            if (!skipSameLang &&
                translationPreferences.autoTranslateNovels().get() &&
                translatedText.isNullOrBlank() &&
                cleanText.isNotBlank()
            ) {
                val sourceLang = NovelTranslator.resolveSourceLanguageCode("auto")
                val engineIdx = runCatching { translationPreferences.novelTranslationEngine().get() }.getOrDefault(1)
                val engineName = eu.kanade.translation.translator.TextTranslators.entries
                    .getOrNull(engineIdx)?.name ?: "GOOGLE"
                val queueItem = eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueItem(
                    chapterId = chapter.id,
                    mangaId = manga.id,
                    chapterName = chapter.name,
                    seriesTitle = manga.title,
                    targetLang = targetLang,
                    engineName = engineName,
                )
                NovelTranslator.batchQueue.enqueue(queueItem)
                NovelTranslator.batchQueue.markStatus(
                    chapter.id,
                    eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.RUNNING,
                    progressPercent = 0,
                )
                val sourceForTranslation = if (translationPreferences.novelTranslationPreserveHtml().get() &&
                    eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFragmentPlanner.containsHtmlMarkup(
                        rawContent,
                    )
                ) {
                    rawContent
                } else {
                    cleanText
                }
                translatedText = runCatching {
                    val out = NovelTranslator.translate(
                        chapterId = chapter.id,
                        text = sourceForTranslation,
                        sourceLang = sourceLang,
                        targetLang = targetLang,
                        seriesTitle = manga.title,
                        sourceLangHint = sourceLangHint,
                        onProgress = { pct -> NovelTranslator.batchQueue.updateProgress(chapter.id, pct) },
                    )
                    NovelTranslator.batchQueue.markStatus(
                        chapter.id,
                        eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.COMPLETED,
                        progressPercent = 100,
                    )
                    out
                }.onFailure { err ->
                    recordChapterWarning(chapter.id, err.message ?: "Translation skipped")
                    NovelTranslator.batchQueue.markStatus(
                        chapter.id,
                        eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.FAILED,
                        errorMessage = err.message,
                    )
                }.getOrNull()
            }

            // Only publish the chapter, atomically, after cleaning/translation succeeded.
            if (!tempFile.renameTo(file)) {
                logcat(LogPriority.ERROR) { "Failed to finalize novel chapter ${chapter.name}" }
                return@withContext false
            }

            // Salva também na pasta oficial do Nox (downloads/<Fonte>/<Novel>/<Capítulo>/)
            saveToNoxFolder(
                source = source,
                manga = manga,
                chapter = chapter,
                cleanText = cleanText,
                translatedText = translatedText,
            )

            // Upload to Telegram Cloud only after local clean/translation processing is done
            // so deleteLocalAfterUpload cannot delete `file` mid-read.
            if (!restored) {
                val tgPrefs = runCatching { Injekt.get<tachiyomi.domain.telegram.TelegramPreferences>() }.getOrNull()
                val uploadMode = eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.fromPref(
                    tgPrefs?.cloudTranslationUploadMode?.get().orEmpty(),
                )
                val cleanTranslated = translatedText?.takeIf { it.isNotBlank() }
                if (cleanTranslated != null && uploadMode != eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.ORIGINAL) {
                    val translatedFile = File(file.parentFile, "${file.nameWithoutExtension}_traduzido.txt")
                    translatedFile.writeText("\uFEFF" + cleanTranslated, Charsets.UTF_8)
                    val extraOriginal = UniFile.fromFile(file)
                    when (uploadMode) {
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.BOTH -> {
                            telegramCloudManager.uploadNovelChapter(
                                manga = manga,
                                chapter = chapter,
                                txtFile = file,
                                allowDeleteLocal = false,
                                isTranslated = false,
                            )
                            telegramCloudManager.uploadNovelChapter(
                                manga = manga,
                                chapter = chapter,
                                txtFile = translatedFile,
                                allowDeleteLocal = true,
                                isTranslated = true,
                                onVerifiedDeleteExtraFile = extraOriginal,
                            )
                        }
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.TRANSLATED,
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO,
                        -> {
                            telegramCloudManager.uploadNovelChapter(
                                manga = manga,
                                chapter = chapter,
                                txtFile = translatedFile,
                                allowDeleteLocal = true,
                                isTranslated = true,
                                onVerifiedDeleteExtraFile = extraOriginal,
                            )
                        }
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.ORIGINAL -> Unit
                    }
                } else {
                    telegramCloudManager.uploadNovelChapter(manga, chapter, file)
                }
            }

            _downloadedChapters.update { it + chapter.id }

            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            recordChapterFailure(chapter.id, e.message ?: "Download failed")
            logcat(LogPriority.ERROR, e) { "Failed to download novel chapter ${chapter.name}" }
            false
        } finally {
            // Never leave an orphan `.tmp` behind, whether the download failed or was cancelled.
            if (tempFile.exists()) tempFile.delete()
            activeJobs.remove(chapter.id)
            _downloadingChapters.update { it - chapter.id }
        }
    }

    fun downloadChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean = true) {
        if (!autoStart || chapters.isEmpty()) return
        val pending = chapters
            .filterNot { activeJobs.containsKey(it.id) }
            .map { it.id }
        if (pending.isEmpty()) return
        // WorkManager dedupes by the per-chapter unique name, so a restart or a race can't duplicate.
        scope.launch { NovelDownloadJob.enqueue(app, manga.id, pending) }
    }

    fun cancelDownload(chapterId: Long) {
        activeJobs.remove(chapterId)?.cancel()
        NovelDownloadJob.cancel(app, chapterId)
        _downloadingChapters.update { it - chapterId }
        _failedDownloads.update { it - chapterId }
    }

    /**
     * Pauses every queue and cancels the novel work in WorkManager. The cancelled chapters stay in
     * the queue so [resume] can enqueue them again.
     */
    fun pause() {
        DownloadPauseState.setPaused(app, true)
        _downloadsPaused.value = true
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        NovelDownloadJob.cancelAll(app)
        _downloadingChapters.value = emptySet()
    }

    /**
     * Clears the shared pause state and re-enqueues the chapters that were cancelled by [pause].
     */
    fun resume() {
        DownloadPauseState.setPaused(app, false)
        _downloadsPaused.value = false
        scope.launch { NovelDownloadJob.resumePending(app) }
    }

    fun deleteChapter(mangaId: Long, chapterId: Long) {
        cancelDownload(chapterId)
        val file = getChapterFile(mangaId, chapterId)
        if (file.exists()) {
            file.delete()
        }
        NovelTranslator.clearCached(chapterId)
        _downloadedChapters.update { it - chapterId }
    }

    fun deleteManga(mangaId: Long) {
        val dir = File(baseDir, mangaId.toString())
        if (dir.exists()) {
            val deletedIds = dir.listFiles()
                ?.mapNotNull { it.nameWithoutExtension.toLongOrNull() }
                ?.toSet()
                .orEmpty()
            deletedIds.forEach {
                activeJobs.remove(it)?.cancel()
                NovelDownloadJob.cancel(app, it)
                NovelTranslator.clearCached(it)
            }
            dir.deleteRecursively()
            if (deletedIds.isNotEmpty()) {
                _downloadingChapters.update { it - deletedIds }
                _downloadedChapters.update { it - deletedIds }
            }
        }
    }
}
