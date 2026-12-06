package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.net.Uri
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.sync.service.S3SyncService
import eu.kanade.tachiyomi.data.sync.service.SyncService
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.WebDavSettingsException
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.gzip
import okio.sink
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetLibraryManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID

/**
 * Runs one library sync: build the local backup, hand it to the configured backend (which merges it
 * with the remote copy and returns the result), then restore the merged backup locally.
 *
 * Only the library data is exchanged. App/source settings stay local so two devices with different
 * screen sizes or themes do not fight each other; extension stores travel because they are shared
 * configuration.
 */
class SyncManager(
    private val context: Context,
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private val protoBuf: ProtoBuf = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
) {

    suspend fun syncData(): Result<Unit> = withIOContext {
        // App-start, read-triggered and manual syncs all go through here: serialize them so they
        // cannot share temp files or race with the same WebDAV If-Match validator.
        syncMutex.withLock {
            runCatching {
                val service = createService() ?: throw WebDavSettingsException("Sync is disabled")
                val local = createLocalBackup()
                val merged = service.doSync(local)
                    ?: throw WebDavSettingsException("Sync backend is not configured")

                logcat(LogPriority.DEBUG) {
                    "Sync result: local=${local.backupManga.size} merged=${merged.backupManga.size}"
                }
                // Value comparison on purpose: a merge always returns a new Backup instance, so an
                // identity check restored the whole library after every sync even when nothing had
                // changed, which blocked the UI for seconds on each read-triggered sync.
                if (merged != local && merged.backupManga.isNotEmpty()) {
                    val file = writeToCache(merged)
                    try {
                        BackupRestorer(context, BackupNotifier(context), true)
                            .restore(Uri.fromFile(file), RESTORE_OPTIONS)
                    } finally {
                        file.delete()
                    }
                }

                // Only advance the marker after the merged state is both pulled and pushed.
                syncPreferences.lastSyncTimestamp().set(System.currentTimeMillis())
            }.onFailure {
                logcat(LogPriority.ERROR, it) { "Library sync failed" }
            }
        }
    }

    private fun createService(): SyncService? = when (syncPreferences.syncService().get()) {
        SyncPreferences.SYNC_WEBDAV -> WebDavSyncService(syncPreferences)
        SyncPreferences.SYNC_SYNCYOMI -> SyncYomiSyncService(syncPreferences)
        SyncPreferences.SYNC_S3 -> S3SyncService(syncPreferences)
        else -> null
    }

    private suspend fun createLocalBackup(): Backup {
        // A fresh install has nothing to back up, and BackupCreator refuses to write an empty
        // archive. That used to abort every sync before the remote library could be pulled down.
        if (getLibraryManga.await().isEmpty()) return Backup(backupManga = emptyList())

        // Per-run file name: a concurrent run must never clobber the backup being decoded.
        val file = File(context.cacheDir, "nox_sync_local_${UUID.randomUUID()}.proto.gz")
        try {
            val written = BackupCreator(context, false).backup(Uri.fromFile(file), BACKUP_OPTIONS)
            return BackupDecoder(context).decode(Uri.parse(written))
        } finally {
            file.delete()
        }
    }

    private fun writeToCache(backup: Backup): File {
        val file = File(context.cacheDir, "nox_sync_merged_${UUID.randomUUID()}.proto.gz")
        val bytes = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        file.outputStream().sink().gzip().buffer().use { it.write(bytes) }
        return file
    }

    private companion object {
        val syncMutex = Mutex()

        val BACKUP_OPTIONS = BackupOptions(
            libraryEntries = true,
            categories = true,
            chapters = true,
            tracking = true,
            history = true,
            readEntries = true,
            appSettings = false,
            extensionStores = true,
            sourceSettings = false,
            privateSettings = false,
        )

        val RESTORE_OPTIONS = RestoreOptions(
            libraryEntries = true,
            categories = true,
            appSettings = false,
            extensionStores = true,
            sourceSettings = false,
        )
    }
}
