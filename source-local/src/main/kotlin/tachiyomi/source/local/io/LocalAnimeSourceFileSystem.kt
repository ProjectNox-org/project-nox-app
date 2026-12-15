package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.domain.storage.service.StorageManager

class LocalAnimeSourceFileSystem(
    private val storageManager: StorageManager,
) {

    fun getBaseDirectory(): UniFile? {
        return storageManager.getLocalSourceDirectory() ?: storageManager.getLocalAnimeSourceDirectory()
    }

    private fun allBaseDirectories(): List<UniFile> {
        return listOfNotNull(
            storageManager.getLocalSourceDirectory(),
            storageManager.getLocalAnimeSourceDirectory(),
        ).distinctBy { it.uri }
    }

    fun getFilesInBaseDirectory(): List<UniFile> {
        return allBaseDirectories()
            .flatMap { it.listFiles().orEmpty().toList() }
            .distinctBy { it.name?.lowercase() ?: it.uri.toString() }
    }

    fun getAnimeDirectory(name: String): UniFile? {
        return allBaseDirectories()
            .firstNotNullOfOrNull { base ->
                base.findFile(name)?.takeIf { it.isDirectory }
            }
    }

    fun getFilesInAnimeDirectory(name: String): List<UniFile> {
        return allBaseDirectories()
            .mapNotNull { base -> base.findFile(name)?.takeIf { it.isDirectory } }
            .flatMap { it.listFiles().orEmpty().toList() }
    }
}
