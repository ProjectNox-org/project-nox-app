package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupEntryMediaType
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeGroup
import eu.kanade.tachiyomi.data.backup.models.BackupMergeMember
import eu.kanade.tachiyomi.data.backup.models.BackupNovelPlugin
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupPrivateExtension
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.gzip
import okio.sink
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.merge.MergeGroupRepository
import tachiyomi.i18n.MR
import tachiyomi.i18n.create_backup_file_error
import tachiyomi.i18n.empty_backup_error
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Clock

class BackupCreator(
    private val context: Context,
    private val isAutoBackup: Boolean,

    private val parser: ProtoBuf = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    private val backupPreferences: BackupPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val mergeGroupRepository: MergeGroupRepository = Injekt.get(),
    private val entryMediaTypeRepository: EntryMediaTypeRepository = Injekt.get(),

    private val categoriesBackupCreator: CategoriesBackupCreator = CategoriesBackupCreator(),
    private val mangaBackupCreator: MangaBackupCreator = MangaBackupCreator(),
    private val preferenceBackupCreator: PreferenceBackupCreator = PreferenceBackupCreator(),
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator = ExtensionStoresBackupCreator(),
    private val sourcesBackupCreator: SourcesBackupCreator = SourcesBackupCreator(),
) {

    suspend fun backup(uri: Uri, options: BackupOptions): String {
        var file: UniFile? = null
        var backupDir: UniFile? = null
        var createdHere = false
        try {
            file = if (isAutoBackup) {
                // Create the new file first; older backups are pruned only after it validates.
                val dir = UniFile.fromUri(context, uri)
                backupDir = dir
                dir?.let { directory ->
                    val name = getFilename()
                    check(directory.findFile(name) == null) { "A backup with this name already exists" }
                    directory.createFile(name)?.also { createdHere = true }
                }
            } else {
                val target = UniFile.fromUri(context, uri)
                if (target != null && target.isDirectory) {
                    val name = getFilename()
                    check(target.findFile(name) == null) { "A backup with this name already exists" }
                    target.createFile(name)?.also { createdHere = true }
                } else {
                    target
                }
            }

            if (file == null || file.isDirectory) {
                throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
            }

            val nonFavoriteManga = if (options.readEntries) mangaRepository.getReadMangaNotInLibrary() else emptyList()
            val libraryManga = getFavorites.await() + nonFavoriteManga
            val backupManga = backupMangas(libraryManga, options)

            val backup = Backup(
                backupManga = backupManga,
                backupCategories = backupCategories(options),
                backupSources = backupSources(backupManga),
                backupPreferences = backupAppPreferences(options),
                backupExtensionStores = backupExtensionStores(options),
                backupSourcePreferences = backupSourcePreferences(options),
                backupPrivateExtensions = backupPrivateExtensions(options),
                backupNovelPlugins = backupNovelPlugins(options),
                backupMergeGroups = backupMergeGroups(options),
                backupEntryMediaTypes = backupEntryMediaTypes(libraryManga, options),
            )

            val byteArray = parser.encodeToByteArray(Backup.serializer(), backup)
            if (byteArray.isEmpty()) {
                throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
            }

            val outputStream = file.openOutputStream()
                ?: runCatching { context.contentResolver.openOutputStream(file.uri, "wt") }.getOrNull()
                ?: throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))

            outputStream.sink().gzip().buffer().use {
                it.write(byteArray)
                it.flush()
            }
            val fileUri = file.uri

            // Make sure it's a valid backup file (only if readable)
            // A backup that cannot be read back is not a valid backup: let the job fail instead of
            // silently advancing the auto-backup timestamp.
            BackupFileValidator(context).validate(fileUri)

            if (isAutoBackup) {
                backupDir?.listFiles { _, filename -> FILENAME_REGEX.matches(filename) }
                    .orEmpty()
                    .filterNot { it.name == file.name }
                    .sortedByDescending { it.name }
                    .drop(MAX_AUTO_BACKUPS - 1)
                    .forEach { it.delete() }

                backupPreferences.lastAutoBackupTimestamp.set(Clock.System.now().toEpochMilliseconds())
            } else {
                runCatching {
                    Injekt.get<eu.kanade.domain.gamification.NoxGamificationManager>().onBackupCreated()
                }
            }

            return fileUri.toString()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            if (createdHere) {
                file?.delete()
            }
            throw e
        }
    }

    private suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    private suspend fun backupMangas(mangas: List<Manga>, options: BackupOptions): List<BackupManga> {
        if (!options.libraryEntries) return emptyList()

        return mangaBackupCreator(mangas, options)
    }

    private fun backupSources(mangas: List<BackupManga>): List<BackupSource> {
        return sourcesBackupCreator(mangas)
    }

    private fun backupAppPreferences(options: BackupOptions): List<BackupPreference> {
        if (!options.appSettings) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.privateSettings)
    }

    private suspend fun backupExtensionStores(options: BackupOptions): List<BackupExtensionStore> {
        if (!options.extensionStores) return emptyList()

        return extensionStoresBackupCreator()
    }

    private fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> {
        if (!options.sourceSettings) return emptyList()

        return preferenceBackupCreator.createSource(includePrivatePreferences = options.privateSettings)
    }

    private fun backupPrivateExtensions(options: BackupOptions): List<BackupPrivateExtension> {
        if (!options.extensionStores) return emptyList()
        val extsDir = File(context.filesDir, "exts")
        if (!extsDir.exists()) return emptyList()
        val maxSingleExtBytes = 15L * 1024L * 1024L // 15 MB
        val maxTotalExtBytes = 48L * 1024L * 1024L // 48 MB total heap safety cap
        var accumulatedBytes = 0L
        return extsDir.listFiles { file -> file.isFile && file.extension == "ext" }
            ?.sortedBy { it.length() }
            ?.mapNotNull { file ->
                try {
                    val fileSize = file.length()
                    if (fileSize <= 0L || fileSize > maxSingleExtBytes ||
                        accumulatedBytes + fileSize > maxTotalExtBytes
                    ) {
                        logcat(LogPriority.WARN) {
                            "Skipping oversized private extension ${file.name} (${fileSize}B) in backup to avoid OOM"
                        }
                        null
                    } else {
                        accumulatedBytes += fileSize
                        BackupPrivateExtension(file.name, file.readBytes())
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to backup private extension ${file.name}" }
                    null
                }
            } ?: emptyList()
    }

    private fun backupNovelPlugins(options: BackupOptions): List<BackupNovelPlugin> {
        if (!options.extensionStores) return emptyList()
        val pluginsDir = File(context.filesDir, "novel_plugins")
        if (!pluginsDir.exists()) return emptyList()
        val jsFiles = pluginsDir.listFiles { file -> file.isFile && file.extension == "js" } ?: return emptyList()
        return jsFiles.mapNotNull { jsFile ->
            val id = jsFile.nameWithoutExtension
            val metaFile = File(pluginsDir, "$id.json")
            if (metaFile.exists()) {
                try {
                    BackupNovelPlugin(
                        id = id,
                        jsContent = jsFile.readText(),
                        jsonMeta = metaFile.readText(),
                    )
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to backup novel plugin $id" }
                    null
                }
            } else {
                null
            }
        }
    }

    private suspend fun backupMergeGroups(options: BackupOptions): List<BackupMergeGroup> {
        if (!options.libraryEntries) return emptyList()
        return mergeGroupRepository.getAllGroups().mapNotNull { group ->
            val memberIds = mergeGroupRepository.getMembers(group.contentType, group.id)
            val members = memberIds.mapIndexedNotNull { index, mangaId ->
                val manga =
                    runCatching { mangaRepository.getMangaById(mangaId) }.getOrNull() ?: return@mapIndexedNotNull null
                BackupMergeMember(source = manga.source, url = manga.url, priority = index.toLong())
            }
            if (members.size < 2) return@mapNotNull null
            BackupMergeGroup(
                contentType = group.contentType.id,
                overrideSourceRanking = group.overrideSourceRanking,
                members = members,
            )
        }
    }

    /**
     * Media types (manga/novel/anime) keyed by source + url, so restore can rebuild the download
     * routing even when the source is not installed at restore time.
     */
    private suspend fun backupEntryMediaTypes(
        mangas: List<Manga>,
        options: BackupOptions,
    ): List<BackupEntryMediaType> {
        if (!options.libraryEntries) return emptyList()
        val mediaTypes = entryMediaTypeRepository.all()
        return mangas.mapNotNull { manga ->
            mediaTypes[manga.id]?.let { contentType ->
                BackupEntryMediaType(source = manga.source, url = manga.url, contentType = contentType.id)
            }
        }
    }

    companion object {
        private const val MAX_AUTO_BACKUPS: Int = 4
        private val FILENAME_REGEX = """${BuildConfig.APPLICATION_ID}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}.tachibk""".toRegex()

        fun getFilename(): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(Date())
            return "${BuildConfig.APPLICATION_ID}_$date.tachibk"
        }
    }
}
