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

    fun getVideoEntriesInAnimeDirectory(name: String, supportedExts: Set<String>, maxDepth: Int = 3): List<Pair<String, UniFile>> {
        val dir = getAnimeDirectory(name) ?: return emptyList()
        val out = mutableListOf<Pair<String, UniFile>>()
        fun walk(current: UniFile, prefix: String, depth: Int) {
            if (depth > maxDepth) return
            for (child in current.listFiles().orEmpty()) {
                val childName = child.name.orEmpty()
                if (childName.isEmpty() || childName.startsWith('.')) continue
                val rel = if (prefix.isEmpty()) childName else "$prefix/$childName"
                if (child.isDirectory) {
                    walk(child, rel, depth + 1)
                } else if (child.isFile && childName.substringAfterLast('.', "").lowercase() in supportedExts) {
                    out.add(rel to child)
                }
            }
        }
        walk(dir, "", 0)
        return out
    }

    fun resolveAnimeFile(animeDirName: String, relativePath: String): UniFile? {
        if (relativePath.contains("..")) return null
        var cur = getAnimeDirectory(animeDirName) ?: return null
        for (seg in relativePath.split('/').filter { it.isNotBlank() }) {
            cur = cur.findFile(seg) ?: return null
        }
        return cur.takeIf { it.isFile }
    }

    fun isInsideLocalAnimeDirectory(dir: UniFile): Boolean {
        val animeRoot = storageManager.getLocalAnimeSourceDirectory() ?: return false
        return dir.parentFile?.uri == animeRoot.uri
    }

    fun containsVideoRecursive(dir: UniFile, supportedExts: Set<String>, maxDepth: Int = 3): Boolean {
        if (!dir.isDirectory || maxDepth < 0) return false
        for (child in dir.listFiles().orEmpty()) {
            val childName = child.name.orEmpty()
            if (childName.isEmpty() || childName.startsWith('.')) continue
            if (child.isFile && childName.substringAfterLast('.', "").lowercase() in supportedExts) {
                return true
            }
            if (child.isDirectory && containsVideoRecursive(child, supportedExts, maxDepth - 1)) {
                return true
            }
        }
        return false
    }
}
