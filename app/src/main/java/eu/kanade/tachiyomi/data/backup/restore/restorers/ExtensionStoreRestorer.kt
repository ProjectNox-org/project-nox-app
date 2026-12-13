package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import tachiyomi.data.Database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ExtensionStoreRestorer(
    private val database: Database = Injekt.get(),
) {

    suspend operator fun invoke(
        backupStore: BackupExtensionStore,
    ) {
        val cleanUrl = backupStore.indexUrl.trim()
        if (cleanUrl.isBlank()) return
        val cleanName = backupStore.name.ifBlank { cleanUrl }
        database.extension_storeQueries.upsert(
            indexUrl = cleanUrl,
            name = cleanName,
            badgeLabel = backupStore.badgeLabel?.takeIf { it.isNotBlank() } ?: cleanName,
            signingKey = backupStore.signingKey,
            contactWebsite = backupStore.contactWebsite,
            contactDiscord = backupStore.contactDiscord,
            isLegacy = backupStore.isLegacy ?: true,
            extensionListUrl = backupStore.extensionListUrl,
        )
    }
}
