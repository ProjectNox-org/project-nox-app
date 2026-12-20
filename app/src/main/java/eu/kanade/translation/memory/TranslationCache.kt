package eu.kanade.translation.memory

import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

private data class CachedTranslation(
    val target: String,
    val intelligenceRevision: Long,
)

private data class TranslationCacheScope(
    val mangaKey: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val engineTier: String = "std",
)

/**
 * Persistent cache for complete translated speech blocks.
 *
 * Cache records carry the revision of the manga's [TranslationMemory]. Saving,
 * changing or deleting a glossary item or learned correction increments that
 * revision, so stale machine output is ignored without risking another manga,
 * language pair or the approved translation flow.
 */
object TranslationCache {
    private const val PREF_PREFIX = "translation_cache_y7_"
    private const val SCOPE_INDEX_KEY = "translation_cache_scopes_y12"
    private const val RECORD_VERSION = "r56_ocr_v3"
    private const val DEFAULT_ENGINE_TIER = "std"
    private const val SEPARATOR = "\u001F"
    private const val MAX_ENTRIES_PER_SCOPE = 4000
    private const val FLUSH_DEBOUNCE_MS = 2_000L

    private val cache = ConcurrentHashMap<String, LinkedHashMap<String, CachedTranslation>>()
    private val dirtyScopes = ConcurrentHashMap.newKeySet<String>()
    private val scopeIndexLock = Any()
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastPreferenceStore: PreferenceStore? = null

    @Volatile
    private var flushJob: Job? = null

    fun get(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        source: String,
        preferenceStore: PreferenceStore = Injekt.get(),
        engineTier: String = DEFAULT_ENGINE_TIER,
    ): String? {
        val scope = scope(context, fromLang.code, toLang.code, engineTier) ?: return null
        val sourceKey = normalizeSource(source)
        if (sourceKey.isEmpty()) return null

        TranslationMemory.registerContext(context, preferenceStore)
        val memory = memoryFor(scope.first, preferenceStore)
        if (memory.isNotEmpty()) registerScope(scope.second, preferenceStore)
        val entry = synchronized(memory) { memory[sourceKey] } ?: return null
        val currentRevision = TranslationMemory.revision(context, preferenceStore)
        return normalizeTranslationText(entry.target).takeIf {
            it.isNotBlank() && entry.intelligenceRevision == currentRevision
        }
    }

    fun put(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        source: String,
        target: String,
        preferenceStore: PreferenceStore = Injekt.get(),
        engineTier: String = DEFAULT_ENGINE_TIER,
    ) {
        val scope = scope(context, fromLang.code, toLang.code, engineTier) ?: return
        val sourceKey = normalizeSource(source)
        val targetText = normalizeTranslationText(target)
        if (sourceKey.isEmpty() || targetText.isEmpty()) return
        if (sourceKey.equals(targetText, ignoreCase = true)) return

        TranslationMemory.registerContext(context, preferenceStore)
        registerScope(scope.second, preferenceStore)
        val memory = memoryFor(scope.first, preferenceStore)
        val cachedTranslation = CachedTranslation(
            target = targetText,
            intelligenceRevision = TranslationMemory.revision(context, preferenceStore),
        )
        synchronized(memory) {
            memory.remove(sourceKey)
            memory[sourceKey] = cachedTranslation
            while (memory.size > MAX_ENTRIES_PER_SCOPE) {
                val oldest = memory.keys.firstOrNull() ?: break
                memory.remove(oldest)
            }
        }
        markDirty(scope.first, preferenceStore)
    }

    fun remove(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        source: String,
        preferenceStore: PreferenceStore = Injekt.get(),
        engineTier: String? = null,
    ) {
        val sourceKey = normalizeSource(source)
        if (sourceKey.isEmpty()) return
        val mangaKey = TranslationMemory.normalizeMangaKey(context.mangaTitle)
        if (mangaKey.isEmpty()) return

        val fromCode = fromLang.code.lowercase()
        val toCode = toLang.code.lowercase()
        val targetTiers = if (engineTier != null) {
            listOf(engineTier)
        } else {
            val discovered = registeredScopes(preferenceStore)
                .filter { it.mangaKey == mangaKey && it.sourceLanguage == fromCode && it.targetLanguage == toCode }
                .map { it.engineTier }
            (listOf(DEFAULT_ENGINE_TIER, "mega") + discovered).distinct()
        }

        for (tier in targetTiers) {
            val scope = scope(context, fromLang.code, toLang.code, tier) ?: continue
            val memory = memoryFor(scope.first, preferenceStore)
            val removed = synchronized(memory) {
                memory.remove(sourceKey) != null
            }
            if (removed) {
                markDirty(scope.first, preferenceStore)
            }
        }
    }

    internal fun snapshotEntries(
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): List<TranslationCacheSnapshotEntry> {
        val mangaKey = TranslationMemory.normalizeMangaKey(context.mangaTitle)
        if (mangaKey.isEmpty()) return emptyList()
        val currentRevision = TranslationMemory.revision(context, preferenceStore)

        return registeredScopes(preferenceStore)
            .asSequence()
            .filter { it.mangaKey == mangaKey }
            .flatMap { scope ->
                val memory = memoryFor(scopeKey(scope), preferenceStore)
                synchronized(memory) {
                    memory.entries
                        .filter { it.value.intelligenceRevision == currentRevision }
                        .map { (source, cached) ->
                            TranslationCacheSnapshotEntry(
                                sourceLanguage = scope.sourceLanguage,
                                targetLanguage = scope.targetLanguage,
                                source = source,
                                target = cached.target,
                            )
                        }
                }.asSequence()
            }
            .sortedWith(
                compareBy<TranslationCacheSnapshotEntry> { it.sourceLanguage }
                    .thenBy { it.targetLanguage }
                    .thenBy { it.source },
            )
            .toList()
    }

    internal fun replaceEntries(
        context: ComicTranslationContext,
        entries: Collection<TranslationCacheSnapshotEntry>,
        merge: Boolean,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        val mangaKey = TranslationMemory.normalizeMangaKey(context.mangaTitle)
        if (mangaKey.isEmpty()) return

        TranslationMemory.registerContext(context, preferenceStore)
        if (!merge) clearManga(mangaKey, preferenceStore)
        val currentRevision = TranslationMemory.revision(context, preferenceStore)

        entries.asSequence()
            .map {
                it.copy(
                    sourceLanguage = it.sourceLanguage.trim().lowercase(),
                    targetLanguage = it.targetLanguage.trim().lowercase(),
                    source = normalizeSource(it.source),
                    target = normalizeTranslationText(it.target),
                )
            }
            .filter {
                it.sourceLanguage.isNotEmpty() && it.targetLanguage.isNotEmpty() &&
                    it.source.isNotEmpty() && it.target.isNotEmpty()
            }
            .groupBy { TranslationCacheScope(mangaKey, it.sourceLanguage, it.targetLanguage) }
            .forEach { (scope, restoredEntries) ->
                registerScope(scope, preferenceStore)
                val key = scopeKey(scope)
                val memory = memoryFor(key, preferenceStore)
                synchronized(memory) {
                    restoredEntries.forEach { entry ->
                        memory[entry.source] = CachedTranslation(entry.target, currentRevision)
                    }
                    trimToLimit(memory)
                }
                markDirty(key, preferenceStore)
            }
    }

    fun flush(preferenceStore: PreferenceStore? = null) {
        val targetStore = preferenceStore ?: lastPreferenceStore ?: runCatching { Injekt.get<PreferenceStore>() }.getOrNull() ?: return
        flushJob?.cancel()
        flushJob = null
        val snapshot = dirtyScopes.toList()
        if (snapshot.isEmpty()) return
        for (scopeKey in snapshot) {
            dirtyScopes.remove(scopeKey)
            val memory = cache[scopeKey] ?: continue
            synchronized(memory) {
                persist(scopeKey, memory, targetStore)
            }
        }
    }

    private fun markDirty(scopeKey: String, preferenceStore: PreferenceStore) {
        lastPreferenceStore = preferenceStore
        dirtyScopes.add(scopeKey)
        flushJob?.cancel()
        flushJob = flushScope.launch {
            delay(FLUSH_DEBOUNCE_MS)
            flush(preferenceStore)
        }
    }

    fun clearForContext(
        context: ComicTranslationContext,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        val mangaKey = TranslationMemory.normalizeMangaKey(context.mangaTitle)
        if (mangaKey.isEmpty()) return
        clearManga(mangaKey, preferenceStore)
    }

    private fun clearManga(mangaKey: String, preferenceStore: PreferenceStore) {
        val scopesToClear = synchronized(scopeIndexLock) {
            val scopePreference = preferenceStore.getStringSet(SCOPE_INDEX_KEY)
            val scopes = scopePreference.get().mapNotNull(::decodeScope)
            val remaining = scopes.filterNot { it.mangaKey == mangaKey }
            if (remaining.size != scopes.size) {
                scopePreference.set(remaining.mapTo(mutableSetOf(), ::encodeScope))
            }
            scopes.filter { it.mangaKey == mangaKey }
        }
        scopesToClear.forEach { scope ->
            val key = scopeKey(scope)
            dirtyScopes.remove(key)
            cache.remove(key)
            preferenceStore.getStringSet(preferenceKey(key)).set(emptySet())
        }
    }

    private fun memoryFor(
        scope: String,
        preferenceStore: PreferenceStore,
    ): LinkedHashMap<String, CachedTranslation> = cache.computeIfAbsent(scope) {
        val stored = preferenceStore.getStringSet(preferenceKey(scope)).get()
        LinkedHashMap(
            stored.mapNotNull(::decodeEntry).associate { it.first to it.second },
        )
    }

    private fun persist(
        scope: String,
        memory: Map<String, CachedTranslation>,
        preferenceStore: PreferenceStore,
    ) {
        val encoded = memory.entries.asSequence()
            .filter { it.key.isNotBlank() && it.value.target.isNotBlank() }
            .mapTo(mutableSetOf()) { (source, cached) -> encodeEntry(source, cached) }
        preferenceStore.getStringSet(preferenceKey(scope)).set(encoded)
    }

    private fun encodeEntry(source: String, cached: CachedTranslation): String = listOf(
        RECORD_VERSION,
        cached.intelligenceRevision.toString(),
        source,
        cached.target,
    ).joinToString(SEPARATOR)

    private fun decodeEntry(encoded: String): Pair<String, CachedTranslation>? {
        val parts = encoded.split(SEPARATOR)
        if (parts.firstOrNull() == RECORD_VERSION && parts.size >= 4) {
            val revision = parts[1].toLongOrNull() ?: return null
            val source = normalizeSource(parts[2])
            val target = normalizeTranslationText(parts.drop(3).joinToString(SEPARATOR))
            if (source.isEmpty() || target.isEmpty()) return null
            return source to CachedTranslation(target, revision)
        }

        val separatorIndex = encoded.indexOf(SEPARATOR)
        if (separatorIndex <= 0 || separatorIndex >= encoded.lastIndex) return null
        val source = normalizeSource(encoded.substring(0, separatorIndex))
        val target = normalizeTranslationText(encoded.substring(separatorIndex + SEPARATOR.length))
        if (source.isEmpty() || target.isEmpty()) return null
        return source to CachedTranslation(target, intelligenceRevision = 0L)
    }

    private fun scope(
        context: ComicTranslationContext,
        sourceLanguage: String,
        targetLanguage: String,
        engineTier: String = DEFAULT_ENGINE_TIER,
    ): Pair<String, TranslationCacheScope>? {
        val mangaKey = TranslationMemory.normalizeMangaKey(context.mangaTitle)
        if (mangaKey.isEmpty()) return null
        val value = TranslationCacheScope(
            mangaKey = mangaKey,
            sourceLanguage = sourceLanguage.lowercase(),
            targetLanguage = targetLanguage.lowercase(),
            engineTier = engineTier.lowercase().ifBlank { DEFAULT_ENGINE_TIER },
        )
        return scopeKey(value) to value
    }

    private fun scopeKey(scope: TranslationCacheScope): String = if (scope.engineTier == DEFAULT_ENGINE_TIER) {
        "${scope.mangaKey}|${scope.sourceLanguage}|${scope.targetLanguage}"
    } else {
        "${scope.mangaKey}|${scope.sourceLanguage}|${scope.targetLanguage}|${scope.engineTier}"
    }

    private fun registerScope(scope: TranslationCacheScope, preferenceStore: PreferenceStore) {
        synchronized(scopeIndexLock) {
            val preference = preferenceStore.getStringSet(SCOPE_INDEX_KEY)
            val scopes = preference.get().mapNotNull(::decodeScope).toMutableSet()
            if (!scopes.add(scope)) return
            preference.set(scopes.mapTo(mutableSetOf(), ::encodeScope))
        }
    }

    private fun registeredScopes(preferenceStore: PreferenceStore): Set<TranslationCacheScope> =
        preferenceStore.getStringSet(SCOPE_INDEX_KEY).get().mapNotNullTo(mutableSetOf(), ::decodeScope)

    private fun encodeScope(scope: TranslationCacheScope): String = if (scope.engineTier == DEFAULT_ENGINE_TIER) {
        listOf(
            scope.mangaKey,
            scope.sourceLanguage,
            scope.targetLanguage,
        ).joinToString(SEPARATOR)
    } else {
        listOf(
            scope.mangaKey,
            scope.sourceLanguage,
            scope.targetLanguage,
            scope.engineTier,
        ).joinToString(SEPARATOR)
    }

    private fun decodeScope(encoded: String): TranslationCacheScope? {
        val parts = encoded.split(SEPARATOR)
        if ((parts.size != 3 && parts.size != 4) || parts.any(String::isBlank)) return null
        return TranslationCacheScope(
            mangaKey = parts[0],
            sourceLanguage = parts[1],
            targetLanguage = parts[2],
            engineTier = parts.getOrNull(3) ?: DEFAULT_ENGINE_TIER,
        )
    }

    private fun trimToLimit(memory: LinkedHashMap<String, CachedTranslation>) {
        while (memory.size > MAX_ENTRIES_PER_SCOPE) {
            val oldest = memory.keys.firstOrNull() ?: break
            memory.remove(oldest)
        }
    }

    private fun normalizeSource(source: String): String =
        normalizeTranslationText(source).replace('\n', ' ').replace(Regex(" {2,}"), " ")

    private fun preferenceKey(scope: String): String = PREF_PREFIX + sha256(scope)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { byte -> "%02x".format(byte) }
}
