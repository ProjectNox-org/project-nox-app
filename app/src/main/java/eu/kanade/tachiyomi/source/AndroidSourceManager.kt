package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalAnimeSource
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap

class AndroidSourceManager(
    private val context: Context,
    private val extensionManager: ExtensionManager,
    private val sourceRepository: StubSourceRepository,
) : SourceManager {

    private val novelExtensionManager: eu.kanade.tachiyomi.extension.novel.NovelExtensionManager by injectLazy()

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val downloadManager: DownloadManager by injectLazy()
    private val sourcePreferences: SourcePreferences by injectLazy()

    private val scope = CoroutineScope(Job() + Dispatchers.IO)

    private val fastMetaPrefs by lazy {
        context.getSharedPreferences(FAST_META_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val fastMetaCache = ConcurrentHashMap<Long, FastSourceMeta>()

    // Native sources live as singletons and are seeded synchronously with zero blocking I/O.
    private val nativeLocalSource = LocalSource(
        context,
        Injekt.get(),
        Injekt.get(),
    )
    private val nativeLocalAnimeSource = LocalAnimeSource(
        context,
        Injekt.get(),
        Injekt.get(),
    )
    private val nativeTelegramSource: TelegramSource? = runCatching {
        TelegramSource(context)
    }.onFailure {
        logcat(LogPriority.ERROR, it) { "Failed to register the Telegram source" }
    }.getOrNull()

    private fun newNativeSourcesMap(): ConcurrentHashMap<Long, Source> = ConcurrentHashMap<Long, Source>(8).apply {
        put(LocalSource.ID, nativeLocalSource)
        put(LocalAnimeSource.ID, nativeLocalAnimeSource)
        nativeTelegramSource?.let { put(TelegramSource.ID, it) }
    }

    private val sourcesMapFlow = MutableStateFlow(newNativeSourcesMap())
    private val temporaryDebugSources = ConcurrentHashMap<Long, Source>()
    private val legacyAnimeAliasMap = ConcurrentHashMap<Long, Source>()

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow.map { it.values.toList() }

    private val _isSourcesMapped = MutableStateFlow(false)

    init {
        scope.launch {
            loadFastMetaCache()
        }

        scope.launch {
            kotlinx.coroutines.flow.combine(
                sourcesMapFlow,
                sourcePreferences.solverrDisabledSources.changes(),
            ) { sources, disabled ->
                sources.values
                    .filter { it.id.toString() in disabled }
                    .mapNotNull { (it as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host }
                    .toSet()
            }.collectLatest { hosts ->
                eu.kanade.tachiyomi.network.SolverrHostRegistry.disabledHosts = hosts
            }
        }

        scope.launch {
            sourceRepository.subscribeAll()
                .collectLatest { sources ->
                    val incoming = sources.associateBy { it.id }
                    stubSourcesMap.keys.retainAll(incoming.keys)
                    stubSourcesMap.putAll(incoming)
                }
        }

        scope.launch {
            combine(extensionManager.isInitialized, _isSourcesMapped) { extInit, mapped ->
                extInit && mapped
            }.collectLatest { ready ->
                if (ready) {
                    _isInitialized.value = true
                }
            }
        }

        scope.launch {
            eu.kanade.tachiyomi.extension.external.ExternalEcosystemsBridge.initAsync(context)
        }

        scope.launch {
            migrateLegacyCollidingAnimeRows()
        }

        scope.launch {
            combine(
                extensionManager.installedExtensionsFlow,
                novelExtensionManager.installedExtensions,
                eu.kanade.tachiyomi.extension.external.ExternalEcosystemsBridge.animeSources,
            ) { mangaExtensions, novelExtensions, externalAnimeSources ->
                val nativeMap = newNativeSourcesMap()
                val preparedExtSources = mangaExtensions.flatMap { extension ->
                    extension.sources.mapNotNull { rawSource ->
                        runCatching {
                            val isAnime = rawSource is eu.kanade.tachiyomi.animesource.AnimeSource || extension.isAnime
                            if (isAnime) {
                                eu.kanade.tachiyomi.animesource.online.wrapAnimeSourceIfNeeded(rawSource)
                            } else {
                                rawSource
                            }
                        }.onFailure { e ->
                            logcat(LogPriority.ERROR, e) { "Failed to prepare source ${rawSource.name}" }
                        }.getOrNull()
                    }
                }
                val allNovelSources = novelExtensions.flatMap { it.sources }
                val resolved = resolveRegisteredSources(
                    extensionsSources = preparedExtSources,
                    novelSources = allNovelSources,
                    externalAnimeSources = externalAnimeSources,
                    initialSources = nativeMap,
                )
                val mutableMap = ConcurrentHashMap<Long, Source>(resolved.sources.size).apply {
                    putAll(resolved.sources)
                }
                val updatedFastMeta = HashMap<Long, FastSourceMeta>(64)
                val stubsToRegister = ArrayList<StubSource>(64)

                resolved.aliasedAnimeIds.forEach { aliasedId ->
                    mutableMap[aliasedId]?.let { aliased ->
                        logcat(LogPriority.INFO) {
                            "Aliased colliding anime source ${aliased.name} to $aliasedId to coexist with non-anime source"
                        }
                    }
                }
                resolved.aliasedNovelIds.forEach { aliasedId ->
                    mutableMap[aliasedId]?.let { aliased ->
                        logcat(LogPriority.INFO) {
                            "Aliased colliding novel source ${aliased.name} to $aliasedId to coexist with existing source"
                        }
                    }
                }

                mutableMap.values.forEach {
                    if (it.id == LocalSource.ID || it.id == LocalAnimeSource.ID || it.id == TelegramSource.ID) {
                        return@forEach
                    }
                    try {
                        val isAnime = it is eu.kanade.tachiyomi.animesource.AnimeSource
                        val isNovel = it is INovelSource
                        val stub = StubSource.from(it)
                        if (stubSourcesMap[it.id] != stub) {
                            stubsToRegister.add(stub)
                        }
                        val bucket = when {
                            isAnime -> "Anime"
                            isNovel -> "Novel"
                            else -> "Manga"
                        }
                        updatedFastMeta[it.id] = FastSourceMeta(bucket, it.lang, it.name)
                    } catch (e: Throwable) {
                        logcat(LogPriority.ERROR, e) { "Failed to register source ${it.name}" }
                    }
                }
                if (stubsToRegister.isNotEmpty()) {
                    registerStubSourcesBatch(stubsToRegister)
                }
                mutableMap to Triple(updatedFastMeta, resolved.legacyAliases, Pair(mangaExtensions, novelExtensions))
            }.collectLatest { (mutableMap, metaTriple) ->
                val (updatedFastMeta, nextLegacyAliases, extSnapshot) = metaTriple
                mutableMap.putAll(temporaryDebugSources)
                legacyAnimeAliasMap.clear()
                legacyAnimeAliasMap.putAll(nextLegacyAliases)
                sourcesMapFlow.value = mutableMap
                _isSourcesMapped.value = true
                if (extensionManager.isInitialized.value) {
                    _isInitialized.value = true
                }
                eu.kanade.domain.source.interactor.auditInstalledVsRegistered(
                    installedExtensions = extSnapshot.first,
                    installedNovelExtensions = extSnapshot.second,
                    registeredSources = mutableMap.values.toList(),
                    preferences = sourcePreferences,
                )
                if (updatedFastMeta.isNotEmpty()) {
                    persistFastMetaChanges(updatedFastMeta)
                }
            }
        }
    }

    private suspend fun migrateLegacyCollidingAnimeRows() {
        runCatching {
            val prefs = context.getSharedPreferences(FAST_META_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(MIGRATION_ISSUE94_KEY, false)) return
            val mediaRepo = Injekt.get<tachiyomi.domain.manga.repository.EntryMediaTypeRepository>()
            val mangaRepo = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
            val allTypes = mediaRepo.all()
            var migrated = 0
            for ((mangaId, contentType) in allTypes) {
                if (contentType != tachiyomi.domain.merge.model.ContentType.ANIME) continue
                val row = runCatching { mangaRepo.getMangaById(mangaId) }.getOrNull() ?: continue
                if (row.source > 0L) {
                    val namespaced = eu.kanade.tachiyomi.animesource.online.AnimeHttpSource.toAnimeSourceId(row.source)
                    if (namespaced != row.source) {
                        mangaRepo.update(
                            tachiyomi.domain.manga.model.MangaUpdate(
                                id = mangaId,
                                source = namespaced,
                            ),
                        )
                        migrated++
                    }
                }
            }
            prefs.edit().putBoolean(MIGRATION_ISSUE94_KEY, true).apply()
            if (migrated > 0) {
                logcat(LogPriority.INFO) { "Issue #94 migration: namespaced $migrated legacy anime rows without altering manga rows" }
            }
        }.onFailure { e ->
            logcat(LogPriority.WARN, e) { "Issue #94 migration skipped/deferred" }
        }
    }

    private fun loadFastMetaCache() {
        runCatching {
            fastMetaPrefs.all.forEach { (key, value) ->
                val id = key.toLongOrNull() ?: return@forEach
                val raw = value as? String ?: return@forEach
                val parts = raw.split("|", limit = 3)
                if (parts.size == 3) {
                    fastMetaCache[id] = FastSourceMeta(parts[0], parts[1], parts[2])
                }
            }
        }
    }

    private fun persistFastMetaChanges(updated: Map<Long, FastSourceMeta>) {
        runCatching {
            val editor = fastMetaPrefs.edit()
            var dirty = false
            updated.forEach { (id, meta) ->
                if (fastMetaCache[id] != meta) {
                    fastMetaCache[id] = meta
                    editor.putString(id.toString(), "${meta.bucket}|${meta.lang}|${meta.name}")
                    dirty = true
                }
            }
            if (dirty) editor.apply()
        }
    }

    override fun getFastSourceBucket(sourceKey: Long): String? {
        return when (sourceKey) {
            LocalSource.ID, TelegramSource.ID -> "Manga"
            LocalAnimeSource.ID -> "Anime"
            else -> fastMetaCache[sourceKey]?.bucket
                ?: if (sourceKey < 0L) "Anime" else fastMetaCache[sourceKey or Long.MIN_VALUE]?.bucket
        }
    }

    override fun getFastSourceLang(sourceKey: Long): String? = fastMetaCache[sourceKey]?.lang

    override fun getFastSourceName(sourceKey: Long): String? = fastMetaCache[sourceKey]?.name

    override fun get(sourceKey: Long): Source? {
        return temporaryDebugSources[sourceKey]
            ?: sourcesMapFlow.value[sourceKey]
            ?: legacyAnimeAliasMap[sourceKey]
    }

    internal fun registerTemporaryDebugSource(source: Source) {
        temporaryDebugSources[source.id] = source
        sourcesMapFlow.value = (sourcesMapFlow.value + (source.id to source)).let { merged ->
            ConcurrentHashMap<Long, Source>(merged.size).apply { putAll(merged) }
        }
    }

    internal fun unregisterTemporaryDebugSource(sourceId: Long) {
        temporaryDebugSources.remove(sourceId)
        val remaining = sourcesMapFlow.value.filterKeys { it != sourceId }
        sourcesMapFlow.value = ConcurrentHashMap<Long, Source>(remaining.size).apply { putAll(remaining) }
    }

    override fun getOrStub(sourceKey: Long): Source {
        temporaryDebugSources[sourceKey]?.let { return it }
        sourcesMapFlow.value[sourceKey]?.let { return it }
        legacyAnimeAliasMap[sourceKey]?.let { return it }
        stubSourcesMap[sourceKey]?.let { return it }
        fastMetaCache[sourceKey]?.let { meta ->
            val quickStub = StubSource(id = sourceKey, lang = meta.lang, name = meta.name)
            stubSourcesMap.putIfAbsent(sourceKey, quickStub)
            return quickStub
        }
        return stubSourcesMap.getOrPut(sourceKey) {
            val fallback = extensionManager.getSourceData(sourceKey)
                ?: StubSource(id = sourceKey, lang = "", name = "")
            scope.launch {
                val resolved = createStubSource(sourceKey)
                if (resolved.name.isNotBlank() || resolved.lang.isNotBlank()) {
                    stubSourcesMap[sourceKey] = resolved
                }
            }
            fallback
        }
    }

    override fun getAll() = sourcesMapFlow.value.values.toList()

    override fun getOnlineSources() = sourcesMapFlow.value.values.filter {
        it.id != LocalSource.ID &&
            it.id != LocalAnimeSource.ID &&
            it.id != TelegramSource.ID
    }

    override fun getStubSources(): List<StubSource> {
        val onlineSourceIds = getOnlineSources().map { it.id }
        return stubSourcesMap.values.filterNot { it.id in onlineSourceIds }
    }

    private fun registerStubSourcesBatch(sources: List<StubSource>) {
        scope.launch {
            try {
                val changed = sources.filter { stubSourcesMap[it.id] != it }
                if (changed.isEmpty()) return@launch
                changed.forEach { stub ->
                    val old = stubSourcesMap.put(stub.id, stub)
                    if (old != null && old != stub) {
                        runCatching { downloadManager.renameSource(old, stub) }
                    }
                }
                sourceRepository.upsertStubSources(changed)
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to batch register ${sources.size} stub sources" }
            }
        }
    }

    private fun registerStubSource(source: StubSource) {
        scope.launch {
            try {
                val dbSource = sourceRepository.getStubSource(source.id)
                if (dbSource == source) return@launch
                sourceRepository.upsertStubSource(source.id, source.lang, source.name)
                if (dbSource != null) {
                    downloadManager.renameSource(dbSource, source)
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to register stub source ${source.id}" }
            }
        }
    }

    private suspend fun createStubSource(id: Long): StubSource {
        sourceRepository.getStubSource(id)?.let {
            return it
        }
        extensionManager.getSourceData(id)?.let {
            registerStubSource(it)
            return it
        }
        return StubSource(id = id, lang = "", name = "")
    }

    private data class FastSourceMeta(
        val bucket: String,
        val lang: String,
        val name: String,
    )

    companion object {
        private const val FAST_META_PREFS_NAME = "source_fast_meta_v1"
        private const val MIGRATION_ISSUE94_KEY = "migrated_issue94_anime_ids_v1"
    }
}
