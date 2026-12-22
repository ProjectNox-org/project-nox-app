package eu.kanade.translation.live

import android.content.Context
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.translation.TranslationPreferences
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Private on-device persistent cache for real-time ("live") chapter translations (adapted from Cronos,
 * Copyright (C) 2026 Thierry, AGPL-3.0-only; CloudPacks removed for Project Nox privacy/scope).
 *
 * Also allows downloaded-chapter and Telegram translation pipelines to reuse already-translated live pages
 * (or cleanly await in-flight live translations via [LiveTranslationInFlightRegistry]) matching by
 * manga/chapter/page identity, SHA-256 image digest, source/target language, and pipeline version/signature.
 */
internal object LiveTranslationCache {
    const val DIR = "nox_live_translations"
    const val CURRENT_PIPELINE_VERSION = 8
    const val MAX_CACHE_BYTES = 256L * 1024L * 1024L
    private const val CHAPTER_DIR_PREFIX = "ch_"

    fun computePipelineSignature(
        context: Context,
        preferences: TranslationPreferences,
    ): String {
        val ocr = OcrEngineType.fromPref(preferences.ocrEngine()).name
        val translator = TextTranslators.fromPref(preferences.translationEngine()).name
        val bubblePop = runCatching { OcrModelManager.isBubblePopInstalled(context) }.getOrDefault(false)
        val yolo = runCatching { OcrModelManager.isYoloBubbleInstalled(context) }.getOrDefault(false)
        val aot = runCatching { preferences.inpainterAot().get() }.getOrDefault(true)
        return "v$CURRENT_PIPELINE_VERSION:$ocr:$translator:bp=$bubblePop:yolo=$yolo:aot=$aot"
    }

    fun computeSha256Hex(openStream: () -> InputStream): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        openStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private val jsonFormat = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun rootDir(context: Context): File = File(context.cacheDir, DIR)

    fun file(
        context: Context,
        chapterId: Long,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
    ): File = File(rootDir(context), "${CHAPTER_DIR_PREFIX}${chapterId}-${from.name}-${to.name}.json")

    fun pageCountFile(json: File): File = File(json.path.removeSuffix(".json") + ".total")

    fun wholeChapterFile(json: File): File = File(json.path.removeSuffix(".json") + ".whole")

    fun read(json: File): Map<String, PageTranslation>? = runCatching {
        if (!json.exists() || json.length() == 0L) return null
        runCatching { json.setLastModified(System.currentTimeMillis()) }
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
            enforceMaxCacheBytes(json.parentFile, MAX_CACHE_BYTES)
        }
    }

    /**
     * Loads cached live translations for [chapterId] when migrating from live reading into a
     * downloaded chapter or Telegram upload, keyed by 0-based page index (`Int`). Entries must
     * match [minPipelineVersion], optional [expectedSignature], and carry a valid SHA-256 hash.
     */
    fun loadReusablePages(
        context: Context,
        chapterId: Long,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
        minPipelineVersion: Int = CURRENT_PIPELINE_VERSION,
        expectedSignature: String? = null,
    ): Map<Int, PageTranslation> {
        val cacheFile = file(context, chapterId, from, to)
        val raw = read(cacheFile) ?: return emptyMap()
        return buildMap {
            for ((key, page) in raw) {
                val idx = key.toIntOrNull() ?: continue
                val sigOk = expectedSignature.isNullOrBlank() ||
                    page.pipelineSignature.isNullOrBlank() ||
                    page.pipelineSignature == expectedSignature
                if (page.imgWidth > 0f &&
                    page.imgHeight > 0f &&
                    page.blocks.isNotEmpty() &&
                    page.pipelineVersion >= minPipelineVersion &&
                    sigOk &&
                    !page.imageSha256.isNullOrBlank()
                ) {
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
        val dir = rootDir(context)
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

    fun totalCacheSizeBytes(context: Context): Long {
        val dir = rootDir(context)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearAll(context: Context): Boolean = runCatching {
        val dir = rootDir(context)
        if (!dir.exists()) return@runCatching true
        dir.deleteRecursively()
    }.getOrDefault(false)

    internal fun enforceMaxCacheBytes(dir: File?, maxBytes: Long = MAX_CACHE_BYTES) {
        if (dir == null || !dir.exists() || maxBytes <= 0L) return
        val files = dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (candidate in files.sortedBy { it.lastModified() }) {
            if (total <= (maxBytes * 8L) / 10L) break
            val len = candidate.length()
            if (candidate.delete()) {
                total -= len
            }
        }
    }
}

/**
 * Coordinates in-flight page translations between [LiveReaderTranslator] and background download /
 * Telegram translation pipelines so neither duplicates OCR/API calls nor races on the same page.
 */
internal object LiveTranslationInFlightRegistry {

    data class Key(
        val chapterId: Long,
        val pageIndex: Int,
        val fromLang: String,
        val toLang: String,
    )

    private val active = ConcurrentHashMap<Key, CompletableDeferred<PageTranslation?>>()

    fun register(
        chapterId: Long,
        pageIndex: Int,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
    ): CompletableDeferred<PageTranslation?> {
        val deferred = CompletableDeferred<PageTranslation?>()
        active[Key(chapterId, pageIndex, from.name, to.name)] = deferred
        return deferred
    }

    fun complete(
        chapterId: Long,
        pageIndex: Int,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
        deferred: CompletableDeferred<PageTranslation?>,
        result: PageTranslation?,
    ) {
        deferred.complete(result)
        active.remove(Key(chapterId, pageIndex, from.name, to.name), deferred)
    }

    fun activeDeferred(
        chapterId: Long,
        pageIndex: Int,
        from: TextRecognizerLanguage,
        to: TextTranslatorLanguage,
    ): Deferred<PageTranslation?>? = active[Key(chapterId, pageIndex, from.name, to.name)]
}
