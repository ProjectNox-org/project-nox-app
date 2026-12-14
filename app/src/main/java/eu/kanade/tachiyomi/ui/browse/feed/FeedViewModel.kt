package eu.kanade.tachiyomi.ui.browse.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.domain.feed.SavedSearch
import eu.kanade.domain.feed.SavedSearchPreferences
import eu.kanade.domain.feed.SourceFilterSerializer
import eu.kanade.domain.source.interactor.GetEnabledAnimeSources
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

/**
 * Paginated, source-scalable Komikku-style discovery feed with optional pinned custom sections.
 * Uses bounded batching (`BATCH_SIZE = 16`) & concurrency (`MAX_CONCURRENCY = 4`) by default,
 * and allows the user to pin custom Popular / Latest / Search rows via [FeedPreferences].
 */
class FeedViewModel(
    private val getEnabledSources: GetEnabledSources = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val getEnabledAnimeSources: GetEnabledAnimeSources = Injekt.get(),
    private val getEnabledNovelSources: GetEnabledNovelSources = Injekt.get(),
    private val novelExtensionManager: NovelExtensionManager = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val feedPreferences: FeedPreferences = Injekt.get(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sourceTimeoutMs: Long = SOURCE_TIMEOUT_MS,
    private val batchTimeoutMs: Long = BATCH_TIMEOUT_MS,
    private val savedSearchPreferences: SavedSearchPreferences? = null,
) : ViewModel() {

    private fun resolveSavedSearchPreferences(): SavedSearchPreferences? =
        savedSearchPreferences ?: runCatching { Injekt.get<SavedSearchPreferences>() }.getOrNull()

    data class Row(
        val source: Source,
        val entries: List<Manga>,
        val section: FeedSection? = null,
    ) {
        constructor(
            sourceId: Long,
            sourceName: String,
            sourceLang: String,
            entries: List<Manga>,
        ) : this(
            source = Source(
                id = sourceId,
                lang = sourceLang,
                name = sourceName,
                supportsLatest = true,
                isStub = false,
            ),
            entries = entries,
            section = null,
        )

        constructor(
            section: FeedSection,
            entries: List<Manga>,
        ) : this(
            source = Source(
                id = section.sourceId,
                lang = "",
                name = section.sourceName,
                supportsLatest = section.kind != FeedSectionKind.POPULAR,
                isStub = false,
                isNovel = section.media == "Novel",
            ),
            entries = entries,
            section = section,
        )

        val sourceId: Long get() = section?.sourceId ?: source.id
        val sourceName: String get() = section?.sourceName ?: source.name
        val sourceLang: String get() = source.lang
        val rowKey: String get() = section?.id ?: "${source.id}_${source.lang}"
    }

    data class AvailableSource(
        val id: Long,
        val name: String,
        val media: String,
        val supportsLatest: Boolean,
        /** Source metadata when available, so the manager can show its icon and language flag. */
        val source: tachiyomi.domain.source.model.Source? = null,
    )

    sealed interface State {
        data object Loading : State
        data class Success(
            val rows: List<Row>,
            val isConfigured: Boolean = false,
            val isRefreshing: Boolean = false,
            val isLoadingMore: Boolean = false,
            val hasMore: Boolean = false,
            val loadedSourcesCount: Int = 0,
            val totalSourcesCount: Int = 0,
            val failedSources: Int = 0,
            val searchQuery: String? = null,
            /** `source|url` of every entry already in the library, so the cards can be marked. */
            val libraryKeys: Set<String> = emptySet(),
        ) : State
    }

    private data class CachedFeed(
        val allSources: List<SourceCandidate>,
        val rows: List<Row>,
        val nextOffset: Int,
        val failedSources: Int,
        val isConfigured: Boolean = false,
    )

    private sealed interface SourceCandidate {
        data class Standard(val source: Source) : SourceCandidate
        data class Novel(val catalogue: CatalogueSource) : SourceCandidate
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _searchQuery = MutableStateFlow<String?>(null)
    val searchQuery: StateFlow<String?> = _searchQuery.asStateFlow()

    private val _availableSources = MutableStateFlow<List<AvailableSource>>(emptyList())
    val availableSources: StateFlow<List<AvailableSource>> = _availableSources.asStateFlow()

    private var libraryKeys: Set<String> = emptySet()
    private var job: Job? = null
    private var lastKey: Pair<String, Boolean>? = null
    private val cache = mutableMapOf<Pair<String, Boolean>, CachedFeed>()
    private val loadedSectionsSignature = mutableMapOf<Pair<String, Boolean>, List<FeedSection>>()

    private val _configVisible = MutableStateFlow(false)
    val configVisible: StateFlow<Boolean> = _configVisible.asStateFlow()

    private val _addVisible = MutableStateFlow(false)
    val addVisible: StateFlow<Boolean> = _addVisible.asStateFlow()

    /** Media whose feed must be reloaded once the configuration sheet closes. */
    private var pendingReloadMedia: String? = null

    fun setConfigVisible(visible: Boolean) {
        _configVisible.value = visible
        if (!visible) {
            _addVisible.value = false
            // Editing the sheet changes many sections in a row; reloading once on close keeps the
            // switches responsive instead of refetching every source on each tap.
            pendingReloadMedia?.let { media ->
                pendingReloadMedia = null
                load(media, forceRefresh = true)
            }
        }
    }

    private fun markConfigChanged(media: String) {
        invalidateMediaCache(media)
        pendingReloadMedia = media
    }

    fun setAddVisible(visible: Boolean) {
        _addVisible.value = visible
        if (visible) _configVisible.value = true
    }

    fun search(query: String?) {
        _searchQuery.value = query
        val key = lastKey ?: return
        val cached = cache[key] ?: return
        emitSuccess(cached, isRefreshing = false, isLoadingMore = false)
    }

    fun load(media: String, popular: Boolean = false, forceRefresh: Boolean = false) {
        val key = media to popular
        val configured = feedPreferences.sections().filter { it.media == media }
        val signatureMatches = loadedSectionsSignature[key] == configured
        if (!forceRefresh && signatureMatches && lastKey == key && _state.value is State.Success) {
            val cached = cache[key]
            if (cached != null && cached.isConfigured == configured.isNotEmpty()) return
        }
        if (!forceRefresh && signatureMatches) {
            cache[key]?.let { cached ->
                if (cached.isConfigured == configured.isNotEmpty()) {
                    lastKey = key
                    emitSuccess(cached, isRefreshing = false, isLoadingMore = false)
                    viewModelScope.launch(ioDispatcher) { refreshAvailableSources(media) }
                    return
                }
            }
        }

        lastKey = key
        loadedSectionsSignature[key] = configured
        job?.cancel()
        job = viewModelScope.launch(ioDispatcher) {
            libraryKeys = withTimeoutOrNull(METADATA_TIMEOUT_MS) {
                runCatching {
                    getLibraryManga.await().mapTo(HashSet()) { "${it.manga.source}|${it.manga.url}" }
                }.getOrDefault(emptySet())
            } ?: emptySet()
            val previous = cache[key]
            if (forceRefresh && previous != null && previous.rows.isNotEmpty()) {
                emitSuccess(previous, isRefreshing = true, isLoadingMore = false)
            } else {
                _state.value = State.Loading
            }

            if (configured.isNotEmpty()) {
                val rowsByIndex = arrayOfNulls<Row>(configured.size)
                var failed = 0
                var completed = 0

                fun publish(isRefreshing: Boolean) {
                    val orderedRows = rowsByIndex.filterNotNull().distinctBy { it.rowKey }
                    // Avoid flashing FeedEmptyState while other configured sections are still loading.
                    if (isRefreshing && orderedRows.isEmpty()) {
                        return
                    }
                    val snapshot = CachedFeed(
                        allSources = emptyList(),
                        rows = orderedRows,
                        nextOffset = orderedRows.size,
                        failedSources = failed,
                        isConfigured = true,
                    )
                    cache[key] = snapshot
                    emitSuccess(snapshot, isRefreshing = isRefreshing, isLoadingMore = false)
                }

                val batchScope = CoroutineScope(SupervisorJob(kotlin.coroutines.coroutineContext[Job]) + ioDispatcher)
                val semaphore = Semaphore(MAX_CONCURRENCY)
                val results = Channel<Pair<Int, Row?>>(configured.size)
                try {
                    configured.forEachIndexed { index, section ->
                        batchScope.launch {
                            var row: Row? = null
                            try {
                                semaphore.withPermit {
                                    row = withTimeoutOrNull(sourceTimeoutMs) {
                                        runCatching { loadSection(section) }.getOrNull()
                                    }
                                }
                            } finally {
                                results.trySend(index to row)
                            }
                        }
                    }

                    withTimeoutOrNull(batchTimeoutMs) {
                        repeat(configured.size) {
                            val (idx, row) = results.receive()
                            completed++
                            if (row == null) {
                                failed++
                            } else {
                                rowsByIndex[idx] = row
                            }
                            publish(isRefreshing = completed < configured.size)
                        }
                    }
                    if (completed < configured.size) {
                        failed += (configured.size - completed)
                    }
                } finally {
                    results.close()
                    batchScope.cancel()
                }
                publish(isRefreshing = false)
                refreshAvailableSources(media)
                return@launch
            }

            val allCandidates: List<SourceCandidate> = if (media == "Novel") {
                novelExtensionManager.installedExtensions.value
                    .flatMap { it.sources }
                    .distinctBy { it.id }
                    .map { SourceCandidate.Novel(it) }
            } else {
                val sources = withTimeoutOrNull(METADATA_TIMEOUT_MS) {
                    runCatching {
                        when (media) {
                            "Anime" -> getEnabledAnimeSources.subscribe().first()
                            else -> getEnabledSources.subscribe().first()
                        }
                    }.getOrDefault(emptyList())
                }.orEmpty()
                    .distinctBy { it.id }
                    .sortedWith(
                        compareByDescending<Source> { it.isUsedLast }
                            .thenByDescending { Pin.Actual in it.pin }
                            .thenBy { it.name.lowercase() },
                    )
                sources.map { SourceCandidate.Standard(it) }
            }

            val firstSlice = allCandidates.take(BATCH_SIZE)
            if (firstSlice.isEmpty()) {
                val emptyFeed = CachedFeed(
                    allSources = emptyList(),
                    rows = emptyList(),
                    nextOffset = 0,
                    failedSources = 0,
                    isConfigured = false,
                )
                cache[key] = emptyFeed
                emitSuccess(emptyFeed, isRefreshing = false, isLoadingMore = false)
                refreshAvailableSources(media)
                return@launch
            }

            val progressiveRows = mutableListOf<Row>()
            var partialFailed = 0
            fun publishPartial() {
                if (progressiveRows.isEmpty()) return
                val snapshot = CachedFeed(
                    allSources = allCandidates,
                    rows = progressiveRows.distinctBy { it.rowKey },
                    nextOffset = firstSlice.size,
                    failedSources = partialFailed,
                    isConfigured = false,
                )
                cache[key] = snapshot
                emitSuccess(snapshot, isRefreshing = true, isLoadingMore = false)
            }

            val (firstRows, failed) = fetchBatch(firstSlice, popular) { row ->
                if (row == null) {
                    partialFailed++
                } else {
                    progressiveRows.add(row)
                    publishPartial()
                }
            }
            val initialFeed = CachedFeed(
                allSources = allCandidates,
                rows = firstRows.distinctBy { it.rowKey },
                nextOffset = firstSlice.size,
                failedSources = failed,
                isConfigured = false,
            )
            cache[key] = initialFeed
            emitSuccess(initialFeed, isRefreshing = false, isLoadingMore = false)
            refreshAvailableSources(media)
        }
    }

    fun loadMore() {
        val key = lastKey ?: return
        val cached = cache[key] ?: return
        if (cached.nextOffset >= cached.allSources.size) return

        job?.cancel()
        job = viewModelScope.launchIO {
            emitSuccess(cached, isRefreshing = false, isLoadingMore = true)
            val nextSlice = cached.allSources.drop(cached.nextOffset).take(BATCH_SIZE)
            val (moreRows, moreFailed) = fetchBatch(nextSlice, key.second)
            val merged = (cached.rows + moreRows).distinctBy { it.rowKey }
            val updated = cached.copy(
                rows = merged,
                nextOffset = cached.nextOffset + nextSlice.size,
                failedSources = cached.failedSources + moreFailed,
            )
            cache[key] = updated
            emitSuccess(updated, isRefreshing = false, isLoadingMore = false)
        }
    }

    private suspend fun fetchBatch(
        candidates: List<SourceCandidate>,
        popular: Boolean,
        onItem: suspend (Row?) -> Unit = {},
    ): Pair<List<Row>, Int> {
        if (candidates.isEmpty()) return emptyList<Row>() to 0
        val semaphore = Semaphore(MAX_CONCURRENCY)
        val rowsByIndex = arrayOfNulls<Row>(candidates.size)
        var failed = 0
        var completed = 0
        val batchScope = CoroutineScope(SupervisorJob(kotlin.coroutines.coroutineContext[Job]) + ioDispatcher)
        val results = Channel<Pair<Int, Row?>>(candidates.size)
        try {
            candidates.forEachIndexed { index, candidate ->
                batchScope.launch {
                    var row: Row? = null
                    try {
                        semaphore.withPermit {
                            row = withTimeoutOrNull(sourceTimeoutMs) {
                                runCatching {
                                    when (candidate) {
                                        is SourceCandidate.Standard -> loadRow(candidate.source, popular)
                                        is SourceCandidate.Novel -> loadNovelRow(candidate.catalogue, popular)
                                    }
                                }.getOrNull()
                            }
                        }
                    } finally {
                        results.trySend(index to row)
                    }
                }
            }
            withTimeoutOrNull(batchTimeoutMs) {
                repeat(candidates.size) {
                    val (idx, row) = results.receive()
                    completed++
                    if (row == null) {
                        failed++
                    } else {
                        rowsByIndex[idx] = row
                    }
                    onItem(row)
                }
            }
            if (completed < candidates.size) {
                failed += (candidates.size - completed)
            }
        } finally {
            results.close()
            batchScope.cancel()
        }
        return rowsByIndex.filterNotNull() to failed
    }

    private fun emitSuccess(
        cached: CachedFeed,
        isRefreshing: Boolean,
        isLoadingMore: Boolean,
    ) {
        val query = _searchQuery.value
        val filteredRows = if (query.isNullOrBlank()) {
            cached.rows
        } else {
            cached.rows.filter { row ->
                SourceSearchMatcher.matches(query, row.sourceName, row.sourceLang) ||
                    row.entries.any { SourceSearchMatcher.matches(query, it.title) }
            }
        }
        _state.value = State.Success(
            rows = filteredRows,
            isConfigured = cached.isConfigured,
            isRefreshing = isRefreshing,
            isLoadingMore = isLoadingMore,
            hasMore = !cached.isConfigured && cached.nextOffset < cached.allSources.size,
            loadedSourcesCount = cached.nextOffset,
            totalSourcesCount = cached.allSources.size,
            failedSources = cached.failedSources,
            searchQuery = query,
            libraryKeys = libraryKeys,
        )
    }

    private suspend fun refreshAvailableSources(media: String) {
        if (media == "Novel") {
            val novelSources = novelExtensionManager.installedExtensions.value
                .flatMap { it.sources }
                .distinctBy { it.id }
                .map { source ->
                    AvailableSource(
                        id = source.id,
                        name = source.name,
                        media = media,
                        supportsLatest = source.supportsLatest,
                        source = null,
                    )
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            _availableSources.value = novelSources
            return
        }
        val sources = runCatching {
            when (media) {
                "Anime" -> getEnabledAnimeSources.subscribe().first()
                else -> getEnabledSources.subscribe().first()
            }
        }.getOrDefault(emptyList())

        _availableSources.value = sources
            .distinctBy { it.id }
            .mapNotNull { source -> source.toAvailable(media) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    private suspend fun loadRow(source: Source, popular: Boolean): Row? {
        val extension = sourceManager.get(source.id) ?: return null
        val items = when (extension) {
            is AnimeCatalogueSource -> if (popular) {
                extension.getPopularAnime(1).animes
            } else {
                extension.getLatestUpdates(1).animes
            }
            is CatalogueSource -> if (popular) {
                extension.getPopularManga(1).mangas
            } else {
                extension.getLatestUpdates(1).mangas
            }
            else -> return null
        }.take(ENTRIES_PER_ROW)
        if (items.isEmpty()) return null

        val local = networkToLocalManga(
            items.map { it.toDomainManga(source.id) }.filter { it.url.isNotBlank() },
        ).distinctBy { it.id }
        return Row(
            source = source,
            entries = local,
        )
    }

    private suspend fun loadNovelRow(source: CatalogueSource, popular: Boolean): Row? {
        val items = if (popular) {
            source.getPopularManga(1).mangas
        } else {
            source.getLatestUpdates(1).mangas
        }.take(ENTRIES_PER_ROW)
        if (items.isEmpty()) return null

        val local = networkToLocalManga(
            items.map { it.toDomainManga(source.id) }.filter { it.url.isNotBlank() },
        ).distinctBy { it.id }
        val domainSource = Source(
            id = source.id,
            lang = source.lang,
            name = source.name,
            supportsLatest = source.supportsLatest,
            isStub = false,
            isNovel = true,
        )
        return Row(
            source = domainSource,
            entries = local,
        )
    }

    private fun Source.toAvailable(media: String): AvailableSource? {
        val extension = sourceManager.get(id) ?: return null
        val supportsLatest = when (extension) {
            is AnimeCatalogueSource -> extension.supportsLatest
            is CatalogueSource -> extension.supportsLatest
            else -> false
        }
        return AvailableSource(
            id = id,
            name = name,
            media = media,
            supportsLatest = supportsLatest,
            source = this,
        )
    }

    private suspend fun loadSection(section: FeedSection): Row? {
        val extension = if (section.media == "Novel") {
            novelExtensionManager.installedExtensions.value
                .flatMap { it.sources }
                .firstOrNull { it.id == section.sourceId }
                ?: sourceManager.get(section.sourceId)
        } else {
            sourceManager.get(section.sourceId)
        } ?: return null
        val entries = when (extension) {
            is AnimeCatalogueSource -> loadAnime(extension, section)
            is CatalogueSource -> loadManga(extension, section)
            else -> return null
        }.take(ENTRIES_PER_ROW)

        if (entries.isEmpty()) return null
        val local = networkToLocalManga(
            entries.map { it.toDomainManga(section.sourceId) }.filter { it.url.isNotBlank() },
        ).distinctBy { it.id }
        return Row(section, local)
    }

    private suspend fun loadAnime(source: AnimeCatalogueSource, section: FeedSection): List<SAnime> =
        when (section.kind) {
            FeedSectionKind.POPULAR -> source.getPopularAnime(1).animes
            FeedSectionKind.LATEST -> source.getLatestUpdates(1).animes
            FeedSectionKind.SEARCH, FeedSectionKind.SAVED_SEARCH -> {
                val (query, filters) = resolveSearchParams(section) { source.getFilterList() }
                source.getSearchAnime(1, query, filters).animes
            }
        }

    private suspend fun loadManga(source: CatalogueSource, section: FeedSection): List<SManga> =
        when (section.kind) {
            FeedSectionKind.POPULAR -> source.getPopularManga(1).mangas
            FeedSectionKind.LATEST -> source.getLatestUpdates(1).mangas
            FeedSectionKind.SEARCH, FeedSectionKind.SAVED_SEARCH -> {
                val (query, filters) = resolveSearchParams(section) { source.getFilterList() }
                source.getSearchManga(1, query, filters).mangas
            }
        }

    private suspend fun <T : eu.kanade.tachiyomi.source.model.FilterList> resolveSearchParams(
        section: FeedSection,
        createFilterList: () -> T,
    ): Pair<String, T> {
        val latestSaved = section.savedSearchId?.let { resolveSavedSearchPreferences()?.getById(it) }
        val effectiveQuery = (latestSaved?.query ?: section.query).trim()
        val effectiveFiltersJson = (latestSaved?.filtersJson ?: section.filtersJson).trim()
        var bestFilters = createFilterList()
        if (effectiveFiltersJson.isNotBlank() && effectiveFiltersJson != "[]") {
            var bestReport = SourceFilterSerializer.applyTo(bestFilters, effectiveFiltersJson)
            var attempt = 0
            // Lazy extensions (e.g. Animes Digital / Animes Drive) return a Header placeholder on first
            // getFilterList() while populating real filters asynchronously over the network.
            while (attempt < 10 && (bestReport.appliedCount == 0 || bestReport.missingFilters.isNotEmpty())) {
                attempt++
                kotlinx.coroutines.delay(350L)
                val candidateFilters = createFilterList()
                val candidateReport = SourceFilterSerializer.applyTo(candidateFilters, effectiveFiltersJson)
                if (candidateReport.appliedCount > bestReport.appliedCount ||
                    (candidateReport.appliedCount == bestReport.appliedCount &&
                        candidateReport.missingFilters.size < bestReport.missingFilters.size)
                ) {
                    bestFilters = candidateFilters
                    bestReport = candidateReport
                }
            }
        }
        return effectiveQuery to bestFilters
    }

    fun savedSearchesForSource(sourceId: Long): List<SavedSearch> =
        resolveSavedSearchPreferences()?.forSource(sourceId).orEmpty()

    fun getSourceFilters(sourceId: Long): eu.kanade.tachiyomi.source.model.FilterList {
        return when (val src = sourceManager.get(sourceId)) {
            is AnimeCatalogueSource -> runCatching { src.getFilterList() }.getOrDefault(eu.kanade.tachiyomi.source.model.FilterList(emptyList()))
            is CatalogueSource -> runCatching { src.getFilterList() }.getOrDefault(eu.kanade.tachiyomi.source.model.FilterList(emptyList()))
            else -> eu.kanade.tachiyomi.source.model.FilterList(emptyList())
        }
    }

    fun addCustomFilteredSection(
        source: AvailableSource,
        customName: String,
        query: String,
        filters: eu.kanade.tachiyomi.source.model.FilterList,
        saveAsReusable: Boolean,
    ) {
        val defaults = getSourceFilters(source.id)
        val filtersJson = SourceFilterSerializer.serialize(filters, defaults)
        val summary = SourceFilterSerializer.summarize(filtersJson)
        val effectiveName = customName.trim().ifBlank {
            summary.ifBlank { query.trim().ifBlank { source.name } }
        }
        val savedEntry = if (saveAsReusable) {
            resolveSavedSearchPreferences()?.add(
                sourceId = source.id,
                name = effectiveName,
                query = query.trim(),
                filtersJson = filtersJson,
            )
        } else null
        feedPreferences.add(
            FeedSection(
                id = UUID.randomUUID().toString(),
                sourceId = source.id,
                sourceName = source.name,
                media = source.media,
                kind = FeedSectionKind.SAVED_SEARCH,
                query = query.trim(),
                savedSearchId = savedEntry?.id,
                savedSearchName = effectiveName,
                filtersJson = filtersJson,
            ),
        )
        markConfigChanged(source.media)
    }

    fun addSection(source: AvailableSource, kind: FeedSectionKind, query: String = "") {
        feedPreferences.add(
            FeedSection(
                id = UUID.randomUUID().toString(),
                sourceId = source.id,
                sourceName = source.name,
                media = source.media,
                kind = kind,
                query = query,
            ),
        )
        markConfigChanged(source.media)
    }

    fun addSavedSearchSection(source: AvailableSource, savedSearch: SavedSearch) {
        feedPreferences.add(
            FeedSection(
                id = UUID.randomUUID().toString(),
                sourceId = source.id,
                sourceName = source.name,
                media = source.media,
                kind = FeedSectionKind.SAVED_SEARCH,
                query = savedSearch.query,
                savedSearchId = savedSearch.id,
                savedSearchName = savedSearch.name,
                filtersJson = savedSearch.filtersJson,
            ),
        )
        markConfigChanged(source.media)
    }

    fun removeSection(sectionId: String, media: String) {
        feedPreferences.remove(sectionId)
        markConfigChanged(media)
    }

    fun moveSection(sectionId: String, delta: Int, media: String) {
        feedPreferences.move(sectionId, delta)
        markConfigChanged(media)
    }

    /** Seeds one "Latest" row per enabled source, capped so the first setup stays fast. */
    fun useEnabledSources(media: String) {
        viewModelScope.launchIO {
            if (_availableSources.value.isEmpty()) {
                refreshAvailableSources(media)
            }
            val existing = feedPreferences.sections()
            val additions = _availableSources.value.map { source ->
                FeedSection(
                    id = UUID.randomUUID().toString(),
                    sourceId = source.id,
                    sourceName = source.name,
                    media = media,
                    kind = if (source.supportsLatest) FeedSectionKind.LATEST else FeedSectionKind.POPULAR,
                    query = "",
                )
            }
            if (additions.isNotEmpty()) {
                feedPreferences.save(existing + additions)
            }
            invalidateMediaCache(media)
            load(media, forceRefresh = true)
        }
    }

    private fun invalidateMediaCache(media: String) {
        cache.remove(media to false)
        cache.remove(media to true)
        loadedSectionsSignature.remove(media to false)
        loadedSectionsSignature.remove(media to true)
        if (lastKey?.first == media) lastKey = null
    }

    fun sectionsFor(media: String): List<FeedSection> = feedPreferences.sections().filter { it.media == media }

    /** Raw stored sections, observed by the manager sheet so edits show up immediately. */
    val rawSections get() = feedPreferences.rawSections

    /** Loads the source list shown by the feed manager, for the given media. */
    fun refreshSources(media: String) {
        viewModelScope.launchIO { refreshAvailableSources(media) }
    }

    /**
     * Adds or removes a source from the feed. Enabling keeps any existing section for that source
     * (its kind and query) and only creates a "Latest" one when there is none.
     */
    fun toggleSource(media: String, source: AvailableSource, enabled: Boolean) {
        val existing = feedPreferences.sections().filter { it.media == media && it.sourceId == source.id }
        if (enabled) {
            if (existing.isEmpty()) {
                feedPreferences.add(
                    FeedSection(
                        id = UUID.randomUUID().toString(),
                        sourceId = source.id,
                        sourceName = source.name,
                        media = media,
                        kind = FeedSectionKind.LATEST,
                    ),
                )
            }
        } else {
            existing.forEach { feedPreferences.remove(it.id) }
        }
        markConfigChanged(media)
    }

    private companion object {
        const val BATCH_SIZE = 8
        const val ENTRIES_PER_ROW = 12
        const val MAX_CONCURRENCY = 6
        const val SOURCE_TIMEOUT_MS = 8_000L
        const val BATCH_TIMEOUT_MS = 20_000L
        const val METADATA_TIMEOUT_MS = 5_000L
    }
}
