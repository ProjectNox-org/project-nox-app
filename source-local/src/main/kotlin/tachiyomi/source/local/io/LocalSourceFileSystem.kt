package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension
import tachiyomi.domain.storage.service.StorageManager

class LocalSourceFileSystem(
    private val storageManager: StorageManager,
) {

    fun getBaseDirectory(): UniFile? {
        return storageManager.getLocalSourceDirectory()
    }

    fun getLocalNovelDirectory(): UniFile? {
        return storageManager.getLocalNovelSourceDirectory()
    }

    fun getFilesInBaseDirectory(): List<UniFile> {
        return getBaseDirectory()?.listFiles().orEmpty().toList()
    }

    fun getLocalNovelEntries(): List<Pair<String, UniFile>> {
        val novelDir = getLocalNovelDirectory() ?: return emptyList()
        return novelDir.listFiles().orEmpty()
            .filter { entry ->
                val name = entry.name.orEmpty()
                name.isNotBlank() && !name.startsWith('.') && (
                    entry.isDirectory ||
                        entry.extension.equals("epub", true) ||
                        entry.extension.orEmpty().lowercase(java.util.Locale.ROOT) in TEXT_NOVEL_EXTENSIONS
                    )
            }
            .map { "$LOCAL_NOVEL_URL_PREFIX${it.name.orEmpty()}" to it }
    }

    fun getEntry(name: String): UniFile? {
        if (name.startsWith(LOCAL_NOVEL_URL_PREFIX)) {
            val sub = name.removePrefix(LOCAL_NOVEL_URL_PREFIX).substringBefore('/')
            if (sub.isBlank() || sub == "." || sub == "..") return null
            return getLocalNovelDirectory()?.findFile(sub)
        }
        return getBaseDirectory()?.findFile(name)
    }

    fun getMangaDirectory(name: String): UniFile? {
        if (name.startsWith(LOCAL_NOVEL_URL_PREFIX)) {
            val sub = name.removePrefix(LOCAL_NOVEL_URL_PREFIX).substringBefore('/')
            if (sub.isBlank() || sub == "." || sub == "..") return null
            return getLocalNovelDirectory()?.findFile(sub)?.takeIf { it.isDirectory }
        }
        return getBaseDirectory()
            ?.findFile(name)
            ?.takeIf { it.isDirectory }
    }

    fun getFilesInMangaDirectory(name: String): List<UniFile> {
        return getMangaDirectory(name)?.listFiles().orEmpty().toList()
    }

    /**
     * Returns chapter entries inside [name], descending into nested subdirectories (e.g. `Volume 01/Ch 01.cbz`)
     * when a subdirectory contains archives/PDFs/EPUBs or text novel files, or further folders rather than loose page images.
     * Each entry is paired with its relative path inside the manga directory.
     */
    fun getChapterEntriesInMangaDirectory(name: String, maxDepth: Int = 3): List<Pair<String, UniFile>> {
        val root = getMangaDirectory(name) ?: return emptyList()
        val results = mutableListOf<Pair<String, UniFile>>()

        fun isTextChapterDir(dir: UniFile, subFiles: List<UniFile>): Boolean {
            val canonical = sequenceOf("chapter.txt", "chapter.html", "chapter.htm")
                .mapNotNull(dir::findFile)
                .firstOrNull { it.isFile }
            if (canonical != null) return true
            val dirName = dir.name.orEmpty()
            if (!CHAPTER_DIRECTORY_NAME.matches(dirName)) return false
            return subFiles.any { file ->
                file.isFile &&
                    file.extension.orEmpty().lowercase(java.util.Locale.ROOT) in TEXT_NOVEL_EXTENSIONS &&
                    !file.name.orEmpty().contains("traduzido", ignoreCase = true) &&
                    !file.name.orEmpty().substringBeforeLast('.').equals("details", ignoreCase = true)
            }
        }

        fun walk(dir: UniFile, prefix: String, depth: Int) {
            val children = dir.listFiles().orEmpty()
                .filterNot { it.name.orEmpty().startsWith('.') }
            for (child in children) {
                val childName = child.name.orEmpty()
                if (childName.isBlank()) continue
                val relPath = if (prefix.isEmpty()) childName else "$prefix/$childName"
                if (child.isDirectory) {
                    val subFiles = child.listFiles().orEmpty()
                        .filterNot { it.name.orEmpty().startsWith('.') }
                    if (isTextChapterDir(child, subFiles)) {
                        results.add(relPath to child)
                    } else {
                        val hasNestedContainers = depth < maxDepth && subFiles.any { sub ->
                            sub.isDirectory ||
                                Archive.isSupported(sub) ||
                                sub.extension.equals("pdf", true) ||
                                sub.extension.equals("epub", true) ||
                                sub.extension.orEmpty().lowercase(java.util.Locale.ROOT) in TEXT_NOVEL_EXTENSIONS
                        }
                        if (hasNestedContainers) {
                            walk(child, relPath, depth + 1)
                        } else {
                            results.add(relPath to child)
                        }
                    }
                } else {
                    results.add(relPath to child)
                }
            }
        }

        walk(root, "", 1)
        return results
    }

    fun resolveRelativeFile(relativePath: String): UniFile? {
        val isLocalNovel = relativePath.startsWith(LOCAL_NOVEL_URL_PREFIX)
        var current = (if (isLocalNovel) getLocalNovelDirectory() else getBaseDirectory()) ?: return null
        val cleaned = relativePath.removePrefix(LOCAL_NOVEL_URL_PREFIX)
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        for (segment in segments) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    companion object {
        const val LOCAL_NOVEL_URL_PREFIX = ".localnovel/"
        val TEXT_NOVEL_EXTENSIONS = setOf("txt", "html", "htm")
        private val CHAPTER_DIRECTORY_NAME = Regex(
            "(?i)^(?:(?:chapter|cap[ií]tulo|cap|ch)\\s*[-_. #]*\\d+(?:\\.\\d+)?(?:.*)?|\\d+(?:\\.\\d+)?)$",
        )
    }
}
