package eu.kanade.translation.live

import android.content.Context
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Private on-device cache for real-time ("live") chapter translations (adapted from Cronos,
 * Copyright (C) 2026 Thierry, AGPL-3.0-only; CloudPacks removed for Project Nox privacy/scope).
 *
 * Also allows downloaded-chapter translation pipelines to reuse already-translated live pages
 * matching by page index and image dimensions, avoiding duplicated OCR and translator work.
 */
internal object LiveTranslationCache {
    const val DIR = "nox_live_translations"
    private const val CHAPTER_DIR_PREFIX = "ch_"

    private val jsonFormat = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun file(
        context: Context,
        chapterId: Long,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
    ): File = File(context.cacheDir, "$DIR/${CHAPTER_DIR_PREFIX}${chapterId}-${from.name}-${to.name}.json")

    fun pageCountFile(json: File): File = File(json.path.removeSuffix(".json") + ".total")

    fun wholeChapterFile(json: File): File = File(json.path.removeSuffix(".json") + ".whole")

    fun read(json: File): Map<String, PageTranslation>? = runCatching {
        if (!json.exists() || json.length() == 0L) return null
        jsonFormat.decodeFromString<Map<String, PageTranslation>>(json.readText())
    }.getOrNull()

    fun writeAtomic(json: File, snapshot: Map<String, PageTranslation>, totalPages: Int) {
        runCatching {
            json.parentFile?.mkdirs()
            val tmp = File(json.path + ".tmp")
            tmp.writeText(jsonFormat.encodeToString(snapshot))
            if (!tmp.renameTo(json)) {
                json.delete()
                check(tmp.renameTo(json)) { "Failed to atomically commit live translation cache" }
            }
            if (totalPages > 0) {
                pageCountFile(json).writeText(totalPages.toString())
            }
        }
    }

    /**
     * Loads cached live translations for [chapterId] when migrating from live reading into a
     * downloaded chapter, keyed by 0-based page index (`Int`). Entries with empty/missing blocks
     * are filtered out so downloaded chapters can still run full verification on non-trivial pages.
     */
    fun loadReusablePages(
        context: Context,
        chapterId: Long,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
    ): Map<Int, PageTranslation> {
        val cacheFile = file(context, chapterId, from, to)
        val raw = read(cacheFile) ?: return emptyMap()
        return buildMap {
            for ((key, page) in raw) {
                val idx = key.toIntOrNull() ?: continue
                if (page.imgWidth > 0f && page.imgHeight > 0f && page.blocks.isNotEmpty()) {
                    put(idx, page)
                }
            }
        }
    }

    fun renderedPageFile(
        context: Context,
        chapterId: Long,
        pageIndex: Int,
    ): File = File(
        context.cacheDir,
        "$DIR/rendered/${CHAPTER_DIR_PREFIX}$chapterId/page_${pageIndex.coerceAtLeast(0).toString().padStart(4, '0')}.webp",
    )

    fun clearChapter(context: Context, chapterId: Long) {
        val dir = File(context.cacheDir, DIR)
        if (dir.exists()) {
            val prefix = "$CHAPTER_DIR_PREFIX$chapterId-"
            dir.listFiles()?.forEach { file ->
                if (file.name.startsWith(prefix)) {
                    file.delete()
                }
            }
        }
        val renderedDir = File(context.cacheDir, "$DIR/rendered/${CHAPTER_DIR_PREFIX}$chapterId")
        if (renderedDir.exists()) {
            renderedDir.deleteRecursively()
        }
    }
}
