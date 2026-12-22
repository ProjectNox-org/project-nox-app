package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import eu.kanade.domain.merge.ReconcileMergedChapters
import eu.kanade.tachiyomi.data.animedownload.AnimeDownloadCache
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupEntryMediaType
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeGroup
import eu.kanade.tachiyomi.data.backup.models.BackupNovelPlugin
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupPrivateExtension
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.universal.UniversalRestoreSummary
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.merge.MergeGroupRepository
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.i18n.MR
import tachiyomi.i18n.app_settings
import tachiyomi.i18n.categories
import tachiyomi.i18n.extensionStores
import tachiyomi.i18n.source_settings
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

@OptIn(ExperimentalAtomicApi::class)
class BackupRestorer(
    private val context: Context,
    private val notifier: BackupNotifier,
    private val isSync: Boolean,

    private val database: Database = Injekt.get(),
    private val categoriesRestorer: CategoriesRestorer = CategoriesRestorer(),
    private val preferenceRestorer: PreferenceRestorer = PreferenceRestorer(context),
    private val extensionStoreRestorer: ExtensionStoreRestorer = ExtensionStoreRestorer(),
    private val mangaRestorer: MangaRestorer = MangaRestorer(),
    private val mergeGroupRepository: MergeGroupRepository = Injekt.get(),
    private val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId = Injekt.get(),
    private val entryMediaTypeRepository: EntryMediaTypeRepository = Injekt.get(),
) {

    private var restoreAmount = 0
    private val restoreProgress = AtomicInt(0)
    private val errors = CopyOnWriteArrayList<Pair<Date, String>>()

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    private var onProgressCallback: ((Int, Int, String) -> Unit)? = null

    suspend fun restore(uri: Uri, options: RestoreOptions) {
        val startTime = System.currentTimeMillis()
        val backup = BackupDecoder(context).decode(uri)
        restoreFromBackup(backup, options)

        finalizeCaches()

        val time = System.currentTimeMillis() - startTime
        val logFile = writeErrorLog()

        notifier.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
    }

    suspend fun restore(
        backup: Backup,
        options: RestoreOptions,
        onProgress: ((Int, Int, String) -> Unit)? = null,
    ): UniversalRestoreSummary {
        val startTime = System.currentTimeMillis()
        onProgressCallback = onProgress
        restoreFromBackup(backup, options)
        finalizeCaches()
        val time = System.currentTimeMillis() - startTime
        val logFile = writeErrorLog()
        notifier.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
        return UniversalRestoreSummary(
            restoredEntries = if (options.libraryEntries) backup.backupManga.size else 0,
            categoriesCount = if (options.categories) backup.backupCategories.size else 0,
            errorsCount = errors.size,
            durationMs = time,
            logFilePath = logFile.takeIf { it.exists() && it.length() > 0 }?.absolutePath,
        )
    }

    private fun finalizeCaches() {
        // Invalidate download cache to ensure UI reflects any restored downloads
        try {
            Injekt.get<DownloadCache>().invalidateCache()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to invalidate download cache after restore" }
        }
        try {
            Injekt.get<AnimeDownloadCache>().invalidateCache()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to invalidate anime download cache after restore" }
        }
        try {
            val translationPrefs = Injekt.get<tachiyomi.domain.translation.TranslationPreferences>()
            BackupPreferenceSanitizer.repairTranslationPreferences(translationPrefs)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to repair translation preferences after restore" }
        }
        try {
            val feedPrefs = Injekt.get<eu.kanade.domain.feed.FeedPreferences>()
            val valid = feedPrefs.sections()
            if (feedPrefs.rawSections.get().isNotBlank() && valid.isEmpty()) {
                feedPrefs.rawSections.set("")
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to validate feed preferences after restore" }
        }
    }

    private suspend fun restoreFromBackup(backup: Backup, options: RestoreOptions) {
        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreAmount += backup.backupManga.size
        }
        if (options.categories) {
            restoreAmount += 1
        }
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size +
                backup.backupPrivateExtensions.size +
                backup.backupNovelPlugins.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }

        coroutineScope {
            // Categories and preferences must exist before manga restore resolves category names.
            if (options.categories) {
                restoreCategories(backup.backupCategories).join()
            }
            if (options.appSettings) {
                restoreAppPreferences(
                    backup.backupPreferences,
                    backup.backupCategories.takeIf {
                        options.categories
                    },
                ).join()
            }
            if (options.sourceSettings) {
                restoreSourcePreferences(backup.backupSourcePreferences).join()
            }
            if (options.extensionStores) {
                restorePrivateExtensions(backup.backupPrivateExtensions).join()
                restoreNovelPlugins(backup.backupNovelPlugins).join()
                restoreExtensionStores(backup.backupExtensionStores).join()
            }
            if (options.libraryEntries) {
                restoreManga(
                    backup.backupManga,
                    if (options.categories) backup.backupCategories else emptyList(),
                ).join()
            }
        }

        if (options.libraryEntries) {
            // Persist media types before clearing is_syncing so library observers see the
            // updated ContentType map immediately upon resetIsSyncing().
            restoreEntryMediaTypes(backup.backupEntryMediaTypes)
            database.mangasQueries.resetIsSyncing()
            database.chaptersQueries.resetIsSyncing()
        }

        if (options.libraryEntries && backup.backupMergeGroups.isNotEmpty()) {
            coroutineScope {
                restoreMergeGroups(backup.backupMergeGroups)
            }
            try {
                Injekt.get<ReconcileMergedChapters>().await()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Failed to reconcile merged chapters after restore" }
            }
        }
    }

    private suspend fun CoroutineScope.restoreMergeGroups(backupMergeGroups: List<BackupMergeGroup>) {
        backupMergeGroups.forEach { group ->
            ensureActive()
            try {
                val orderedIds = group.members
                    .sortedBy { it.priority }
                    .mapNotNull { member ->
                        getMangaByUrlAndSourceId.await(member.url, member.source)?.id
                    }
                    .distinct()
                // Keep the resolved members even when some are missing: a partial group is still
                // better than throwing the whole group away.
                if (orderedIds.isNotEmpty()) {
                    mergeGroupRepository.materializeGroup(
                        contentType = ContentType.fromId(group.contentType),
                        orderedMemberIds = orderedIds,
                        overrideSourceRanking = group.overrideSourceRanking,
                    )
                }
                if (orderedIds.size < group.members.size) {
                    errors.add(
                        Date() to
                            "Merge group (${ContentType.fromId(
                                group.contentType,
                            )}) restored with ${orderedIds.size}/${group.members.size} members",
                    )
                }
            } catch (e: Exception) {
                ensureActive()
                logcat(LogPriority.ERROR, e) { "Failed to restore merge group" }
                errors.add(Date() to "Failed to restore merge group: ${e.message}")
            }
        }
    }

    /**
     * Media type per entry, keyed by source + url in the backup. Ids are resolved against the
     * restored library; entries whose source never resolved are skipped.
     */
    private suspend fun restoreEntryMediaTypes(entryMediaTypes: List<BackupEntryMediaType>) {
        if (entryMediaTypes.isEmpty()) return
        val resolved = entryMediaTypes
            .mapNotNull { entry ->
                getMangaByUrlAndSourceId.await(entry.url, entry.source)?.let { manga ->
                    manga.id to ContentType.fromId(entry.contentType)
                }
            }
            .toMap()
        if (resolved.isEmpty()) return
        try {
            entryMediaTypeRepository.setAll(resolved)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to restore entry media types" }
            errors.add(Date() to "Failed to restore entry media types: ${e.message}")
        }
    }

    private fun CoroutineScope.restoreCategories(backupCategories: List<BackupCategory>) = launch {
        ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.categories),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreManga(
        backupMangas: List<BackupManga>,
        backupCategories: List<BackupCategory>,
    ) = launch {
        mangaRestorer.sortByNew(backupMangas)
            .chunked(100)
            .forEach { chunk ->
                val restoredAsBatch = try {
                    database.transaction {
                        chunk.forEach {
                            ensureActive()
                            mangaRestorer.restore(it, backupCategories)
                        }
                    }
                    true
                } catch (e: Exception) {
                    ensureActive()
                    logcat(LogPriority.WARN, e) { "Batch restore failed, retrying entry by entry" }
                    false
                }

                if (restoredAsBatch) {
                    restoreProgress.addAndFetch(chunk.size)
                } else {
                    chunk.forEach {
                        ensureActive()

                        try {
                            mangaRestorer.restore(it, backupCategories)
                        } catch (e: Exception) {
                            ensureActive()
                            val sourceName = sourceMapping[it.source] ?: it.source.toString()
                            errors.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }

                val loaded = restoreProgress.load()
                onProgressCallback?.invoke(loaded, restoreAmount.coerceAtLeast(1), chunk.last().title)
                notifier.showRestoreProgress(chunk.last().title, loaded, restoreAmount, isSync)
            }
    }

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreApp(
            preferences,
            categories,
        )

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.app_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreSourcePreferences(preferences: List<BackupSourcePreferences>) = launch {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launch {
        backupExtensionStores
            .chunked(100)
            .forEach { chunk ->
                database.transaction {
                    chunk.forEach {
                        ensureActive()

                        try {
                            extensionStoreRestorer(it)
                        } catch (e: Exception) {
                            errors.add(Date() to "Error Adding Repo: ${it.name} : ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }
                notifier.showRestoreProgress(
                    context.stringResource(MR.strings.extensionStores),
                    restoreProgress.load(),
                    restoreAmount,
                    isSync,
                )
            }
        runCatching { Injekt.get<ExtensionManager>().reloadUntrustedExtensions() }
    }

    private fun resolveSafeRestoreFile(baseDir: File, rawFileName: String): File {
        val baseName = File(rawFileName).name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        require(baseName.isNotEmpty() && baseName != "." && baseName != "..") {
            "Invalid restore filename: $rawFileName"
        }
        val target = File(baseDir, baseName)
        val baseCanonical = baseDir.canonicalPath + File.separator
        require(target.canonicalPath.startsWith(baseCanonical)) {
            "Blocked path traversal in backup restore: $rawFileName"
        }
        return target
    }

    private fun CoroutineScope.restorePrivateExtensions(
        backupPrivateExtensions: List<BackupPrivateExtension>,
    ) = launch {
        if (backupPrivateExtensions.isEmpty()) return@launch
        val extsDir = File(context.filesDir, "exts").apply { mkdirs() }
        backupPrivateExtensions.forEach { ext ->
            ensureActive()
            try {
                val safeName = if (ext.name.endsWith(".ext", ignoreCase = true)) ext.name else "${ext.name}.ext"
                val staging = resolveSafeRestoreFile(extsDir, ".restore_${System.nanoTime()}_$safeName")
                staging.writeBytes(ext.data)
                // Install through the loader so signature and version are validated: writing the
                // bytes straight into files/exts made a crafted backup executable and trusted.
                val installed = eu.kanade.tachiyomi.extension.util.ExtensionLoader
                    .installPrivateExtensionPackage(context, staging, notifyBroadcast = true)
                staging.delete()
                if (installed == null) {
                    throw IllegalStateException("Assinatura inválida ou versão incompatível")
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to restore private extension ${ext.name}" }
                errors.add(Date() to "Error restoring extension ${ext.name}: ${e.message}")
            }
            restoreProgress.incrementAndFetch()
        }
    }

    private fun CoroutineScope.restoreNovelPlugins(
        backupNovelPlugins: List<BackupNovelPlugin>,
    ) = launch {
        if (backupNovelPlugins.isEmpty()) return@launch
        val pluginsDir = File(context.filesDir, "novel_plugins").apply { mkdirs() }
        backupNovelPlugins.forEach { plugin ->
            ensureActive()
            try {
                val jsFile = resolveSafeRestoreFile(pluginsDir, "${plugin.id}.js")
                val jsonFile = resolveSafeRestoreFile(pluginsDir, "${plugin.id}.json")
                jsFile.writeText(plugin.jsContent)
                jsonFile.writeText(plugin.jsonMeta)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to restore novel plugin ${plugin.id}" }
                errors.add(Date() to "Error restoring novel plugin ${plugin.id}: ${e.message}")
            }
            restoreProgress.incrementAndFetch()
        }
        try {
            Injekt.get<NovelExtensionManager>().loadInstalledExtensions()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to reload novel extensions" }
        }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("nox_restore_error.txt")
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        out.write("[${sdf.format(date)}] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}
