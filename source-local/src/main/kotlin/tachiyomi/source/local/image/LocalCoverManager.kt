package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.File
import java.io.IOException
import java.io.InputStream

class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    fun buildCoversIndex(baseFiles: List<UniFile>): Map<String, UniFile> {
        val coversDir = baseFiles.firstOrNull { it.isDirectory && it.name == ".covers" } ?: return emptyMap()
        val result = HashMap<String, UniFile>()
        for (file in coversDir.listFiles().orEmpty()) {
            if (!file.isFile) continue
            val key = file.nameWithoutExtension?.lowercase() ?: continue
            if (key !in result && ImageUtil.isImage(file.name) { file.openInputStream() }) {
                result[key] = file
            }
        }
        return result
    }

    fun buildNovelCoversIndex(): Map<String, UniFile> =
        buildCoversIndex(fileSystem.getLocalNovelDirectory()?.listFiles().orEmpty().toList())

    fun findInEntry(
        entry: UniFile,
        coversIndex: Map<String, UniFile>? = null,
        entryUrl: String = entry.name.orEmpty(),
        novelCoversIndex: Map<String, UniFile>? = null,
    ): UniFile? {
        val entryName = entry.name.orEmpty()
        if (entry.isDirectory) {
            entry.findLocalCover()?.let { return it }
        }
        val isLocalNovel = entryUrl.startsWith(LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX)
        val urlKey = safeCoverKey(entryUrl).lowercase()
        val nameKey = safeCoverKey(entryName).lowercase()
        val legacyUrlKey = legacySafeCoverKey(entryUrl).lowercase()
        val legacyNameKey = legacySafeCoverKey(entryName).lowercase()
        if (isLocalNovel) {
            if (novelCoversIndex != null) {
                return novelCoversIndex[urlKey]
                    ?: novelCoversIndex[nameKey]
                    ?: novelCoversIndex[legacyUrlKey]
                    ?: novelCoversIndex[legacyNameKey]
            }
            val novelCoversDir = fileSystem.getLocalNovelDirectory()?.findFile(".covers")
            if (novelCoversDir != null) {
                novelCoversDir.listFiles().orEmpty()
                    .filter {
                        val n = it.nameWithoutExtension?.lowercase().orEmpty()
                        it.isFile && (n == urlKey || n == nameKey || n == legacyUrlKey || n == legacyNameKey)
                    }
                    .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
                    ?.let { return it }
            }
        }
        if (coversIndex != null) {
            return coversIndex[urlKey]
                ?: coversIndex[nameKey]
                ?: coversIndex[legacyUrlKey]
                ?: coversIndex[legacyNameKey]
        }
        val coversDir = fileSystem.getBaseDirectory()?.findFile(".covers") ?: return null
        return coversDir.listFiles().orEmpty()
            .filter {
                val n = it.nameWithoutExtension?.lowercase().orEmpty()
                it.isFile && (n == urlKey || n == nameKey || n == legacyUrlKey || n == legacyNameKey)
            }
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
    }

    fun find(mangaUrl: String): UniFile? {
        fileSystem.getMangaDirectory(mangaUrl)?.findLocalCover()?.let { return it }

        val safeKey = safeCoverKey(mangaUrl)
        val rawNovelKey = safeCoverKey(mangaUrl.removePrefix(LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX))
        val legacyKey = legacySafeCoverKey(mangaUrl)
        val legacyRawNovelKey = legacySafeCoverKey(mangaUrl.removePrefix(LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX))
        val candidateDirs = buildList {
            if (mangaUrl.startsWith(LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX)) {
                fileSystem.getLocalNovelDirectory()?.findFile(".covers")?.let(::add)
            }
            fileSystem.getBaseDirectory()?.findFile(".covers")?.let(::add)
        }
        for (coversDir in candidateDirs) {
            val match = coversDir.listFiles().orEmpty()
                .filter {
                    val n = it.nameWithoutExtension.orEmpty()
                    it.isFile && (
                        n.equals(safeKey, ignoreCase = true) ||
                            n.equals(rawNovelKey, ignoreCase = true) ||
                            n.equals(legacyKey, ignoreCase = true) ||
                            n.equals(legacyRawNovelKey, ignoreCase = true)
                        )
                }
                .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
            if (match != null) return match
        }
        return null
    }

    fun update(
        manga: SManga,
        inputStream: InputStream,
    ): UniFile? {
        val mangaDirectory = fileSystem.getMangaDirectory(manga.url)
        if (mangaDirectory != null) {
            val targetFile = mangaDirectory.writeLocalCover(context, inputStream)
            manga.thumbnail_url = targetFile.uri.toString()
            return targetFile
        }
        val baseForCovers = if (manga.url.startsWith(LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX)) {
            fileSystem.getLocalNovelDirectory() ?: fileSystem.getBaseDirectory()
        } else {
            fileSystem.getBaseDirectory()
        }
        val targetDirectory = baseForCovers?.let { base ->
            base.findFile(".covers") ?: base.createDirectory(".covers")
        }
        if (targetDirectory == null) {
            inputStream.close()
            throw IOException("Cannot access or create local .covers directory")
        }

        val staged = File.createTempFile("local-cover-", ".tmp", context.cacheDir)
        try {
            inputStream.use { source -> staged.outputStream().use { source.copyTo(it) } }
            val type = staged.inputStream().buffered().use { ImageUtil.findImageType(it) }
                ?: throw IOException("Unsupported cover image")
            val safeKey = safeCoverKey(manga.url)
            val filename = "$safeKey.${type.extension}"
            val existing = targetDirectory.findFile(filename)
            val targetFile = existing ?: targetDirectory.createFile(filename)
                ?: throw IOException("Cannot create cover")
            staged.inputStream().use { source -> targetFile.openOutputStream().use { source.copyTo(it) } }
            targetDirectory.listFiles().orEmpty()
                .filter { it.isFile && it.nameWithoutExtension.equals(safeKey, ignoreCase = true) && it.uri != targetFile.uri }
                .forEach { it.delete() }
            DiskUtil.createNoMediaFile(targetDirectory, context)
            manga.thumbnail_url = targetFile.uri.toString()
            return targetFile
        } finally {
            staged.delete()
        }
    }

    private fun legacySafeCoverKey(mangaUrl: String): String {
        return mangaUrl.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun safeCoverKey(mangaUrl: String): String {
        val sanitized = legacySafeCoverKey(mangaUrl)
        val needsHash = sanitized != mangaUrl || sanitized.length > 48
        if (!needsHash) return sanitized
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(mangaUrl.toByteArray(Charsets.UTF_8))
        val suffix = buildString(12) {
            for (i in 0 until 6) {
                append(String.format("%02x", digest[i].toInt() and 0xFF))
            }
        }
        return "${sanitized.take(48)}_$suffix"
    }
}

internal fun UniFile.findLocalCover(): UniFile? {
    val files = listFiles().orEmpty().filter { it.isFile && it.isCoverImage() }
    val priority = listOf("cover.png", "cover.jpg", "cover.jpeg", "cover.webp")
    for (p in priority) {
        files.firstOrNull { it.name.equals(p, ignoreCase = true) }?.let { return it }
    }
    return files.firstOrNull()
}

internal fun UniFile.isCoverImage(): Boolean =
    isFile && nameWithoutExtension.equals("cover", ignoreCase = true) &&
        ImageUtil.isImage(name) { openInputStream() }

internal fun UniFile.writeLocalCover(context: Context, input: InputStream): UniFile {
    // Stage the selection first, since the user can pick the existing cover itself.
    val staged = File.createTempFile("local-cover-", ".tmp", context.cacheDir)
    try {
        input.use { source -> staged.outputStream().use { source.copyTo(it) } }
        val type = staged.inputStream().buffered().use { ImageUtil.findImageType(it) }
            ?: throw IOException("Unsupported cover image")
        val filename = "cover.${type.extension}"
        val previous = listFiles().orEmpty().filter { it.isCoverImage() }
        val existing = previous.firstOrNull { it.name.equals(filename, ignoreCase = true) }
        val target = existing ?: createFile(filename) ?: throw IOException("Cannot create cover")
        try {
            staged.inputStream().use { source -> target.openOutputStream().use { source.copyTo(it) } }
        } catch (e: IOException) {
            if (existing == null) target.delete()
            throw e
        }
        previous.filter { it.uri != target.uri }.forEach { it.delete() }
        DiskUtil.createNoMediaFile(this, context)
        return target
    } finally {
        staged.delete()
    }
}
