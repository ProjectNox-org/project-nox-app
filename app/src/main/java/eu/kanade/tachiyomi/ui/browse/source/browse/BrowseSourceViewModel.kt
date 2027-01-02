package eu.kanade.tachiyomi.ui.browse.source.browse

import android.content.res.Configuration
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import eu.kanade.core.preference.asState
import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.domain.feed.FilterApplyReport
import eu.kanade.domain.feed.SavedSearch
import eu.kanade.domain.feed.SavedSearchPreferences
import eu.kanade.domain.feed.SourceFilterSerializer
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.toMangaUpdate
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Clock
import eu.kanade.tachiyomi.source.model.Filter as SourceModelFilter
import tachiyomi.i18n.saved_filter_clamped_note
import tachiyomi.i18n.saved_filter_removed_ext_note

class BrowseSourceViewModel(
    private val sourceId: Long,
    listingQuery: String?,
    initialSavedSearchId: String? = null,
    sourceManager: SourceManager = Injekt.get(),
    sourcePreferences: SourcePreferences = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val getRemoteManga: GetRemoteManga = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val addTracks: AddTracks = Injekt.get(),
    private val networkToLocalManga: tachiyomi.domain.manga.interactor.NetworkToLocalManga = Injekt.get(),
    private val savedSearchPreferences: SavedSearchPreferences = Injekt.get(),
    private val feedPreferences: FeedPreferences = Injekt.get(),
    getIncognitoState: GetIncognitoState = Injekt.get(),
) : StateViewModel<BrowseSourceViewModel.State>(
    State(
        listing = Listing.valueOf(listingQuery),
        showHub = listingQuery == null && initialSavedSearchId == null,
    ),
) {

    companion object {
        val SOURCE_ID_KEY = CreationExtras.Key<Long>()
        val LISTING_QUERY_KEY = CreationExtras.Key<String?>()
        val SAVED_SEARCH_ID_KEY = CreationExtras.Key<String?>()
        private const val HUB_PREVIEW_SIZE = 12

        val Factory = viewModelFactory {
            initializer {
                BrowseSourceViewModel(
                    sourceId = get(SOURCE_ID_KEY)!!,
                    listingQuery = get(LISTING_QUERY_KEY),
                    initialSavedSearchId = get(SAVED_SEARCH_ID_KEY),
                )
            }
        }
    }

    var displayMode by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    val source = sourceManager.getOrStub(sourceId)

    /** True when the screen was opened straight from the source list and should start on the hub. */
    val openedOnHub: Boolean = listingQuery == null

    private val _savedSearches = MutableStateFlow(savedSearchPreferences.forSource(sourceId))
    val savedSearches: StateFlow<List<SavedSearch>> = _savedSearches.asStateFlow()

    private val _hub = MutableStateFlow<HubState>(HubState.Idle)
    val hub: StateFlow<HubState> = _hub.asStateFlow()
    private var hubJob: Job? = null

    private val savedGridStates = mutableMapOf<String, androidx.compose.foundation.lazy.grid.LazyGridState>()
    private val savedListStates = mutableMapOf<String, androidx.compose.foundation.lazy.LazyListState>()
    private val loadedListingKeys = mutableSetOf<String>()
    var quickActionsVisible: Boolean = true
    private var lastQuickActionsResetKey: String? = null

    fun listingStateKey(listing: Listing = state.value.listing, refreshNonce: Long = state.value.refreshNonce): String {
        val kind = when (listing) {
            is Listing.Popular -> "popular"
            is Listing.Latest -> "latest"
            is Listing.Search -> "search:${listing.query.orEmpty()}:${listing.filters.hashCode()}"
        }
        return "$sourceId|$kind|$refreshNonce"
    }

    fun getGridState(key: String): androidx.compose.foundation.lazy.grid.LazyGridState {
        return savedGridStates.getOrPut(key) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    }

    fun getListState(key: String): androidx.compose.foundation.lazy.LazyListState {
        return savedListStates.getOrPut(key) { androidx.compose.foundation.lazy.LazyListState() }
    }

    fun markListingLoaded(key: String) {
        loadedListingKeys.add(key)
    }

    fun wasListingLoaded(key: String): Boolean = key in loadedListingKeys

    fun syncQuickActionsResetKey(key: String): Boolean {
        if (lastQuickActionsResetKey == null) {
            lastQuickActionsResetKey = key
            return quickActionsVisible
        }
        if (lastQuickActionsResetKey != key) {
            lastQuickActionsResetKey = key
            quickActionsVisible = true
        }
        return quickActionsVisible
    }

    private fun safeGetFilterList(reportWarning: Boolean = false): FilterList {
        return try {
            source.getFilterList()
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: LinkageError) {
            logcat(LogPriority.ERROR, e) {
                "[Issue93][BrowseSource] Incompatible getFilterList() isolated for ${source.name} (${source.id})"
            }
            if (reportWarning) {
                val compat = eu.kanade.tachiyomi.network.ExtensionCompatibilityException(source.name, e)
                mutableState.update { it.copy(filterWarning = compat.friendlyMessage) }
            }
            FilterList()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "[BrowseSource] getFilterList() failed for ${source.name} (${source.id})"
            }
            FilterList()
        }
    }

    private var lastObservedNoxAuthToken: String? = null

    init {
        val initStartNs = System.nanoTime()
        val defaultFilters = safeGetFilterList(reportWarning = true)
        val initialSaved = initialSavedSearchId?.let(savedSearchPreferences::getById)
            ?.takeIf { it.sourceId == sourceId }
        val initialReport = initialSaved?.let { saved ->
            SourceFilterSerializer.applyTo(defaultFilters, saved.filtersJson)
        }
        mutableState.update {
            var query: String? = null
            var listing = it.listing
            var showHub = it.showHub

            if (initialSaved != null) {
                query = initialSaved.query.takeIf { q -> q.isNotBlank() }
                listing = Listing.Search(query = query, filters = defaultFilters)
                showHub = false
            } else if (listing is Listing.Search) {
                query = listing.query
                listing = Listing.Search(query, defaultFilters)
            }

            it.copy(
                listing = listing,
                filters = defaultFilters,
                toolbarQuery = query,
                showHub = showHub,
                activeSavedSearchId = initialSaved?.id,
                filterWarning = initialReport?.let(::formatFilterWarning),
            )
        }

        if (!getIncognitoState.await(source.id)) {
            sourcePreferences.lastUsedSource.set(source.id)
        }
        if (sourceId == eu.kanade.domain.nox.ProjectNoxConstants.OFFICIAL_SOURCE_ID) {
            val noxManager = Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>()
            lastObservedNoxAuthToken = noxManager.session.value?.accessToken
            viewModelScope.launchIO {
                var lastVer = noxManager.catalogConfigVersion.value
                noxManager.catalogConfigVersion.collect { nextVer ->
                    if (nextVer != lastVer) {
                        lastVer = nextVer
                        refreshNoxCatalog()
                    }
                }
            }
        }
        val initMs = (System.nanoTime() - initStartNs) / 1_000_000L
        logcat(LogPriority.INFO) {
            "[NoxPerf][BrowseSource] vmInit sourceId=$sourceId (${source.name}) took=${initMs}ms"
        }
    }

    /**
     * Loads the compact overview shown before the full listing (Komikku-style hub): a Popular and
     * a Latest preview. Each preview is capped and links to the paginated listing via [openListing].
     */
    fun loadHub(force: Boolean = false) {
        val cached = _hub.value as? HubState.Success
        val hasContent = cached != null && (cached.popular.isNotEmpty() || cached.latest.isNotEmpty())
        if (!force && (hubJob?.isActive == true || hasContent)) return
        hubJob?.cancel()
        hubJob = viewModelScope.launchIO {
            _hub.value = HubState.Loading
            val (popular, latest) = supervisorScope {
                val popularDeferred = async { runCatching { hubEntries(popular = true) }.getOrDefault(emptyList()) }
                val latestDeferred = if (source.supportsLatest) {
                    async { runCatching { hubEntries(popular = false) }.getOrDefault(emptyList()) }
                } else {
                    null
                }
                popularDeferred.await() to (latestDeferred?.await().orEmpty())
            }
            _hub.value = HubState.Success(popular, latest)
        }
    }

    private suspend fun hubEntries(popular: Boolean): List<Manga> {
        val remote = when (val s = source) {
            is eu.kanade.tachiyomi.animesource.AnimeCatalogueSource ->
                if (popular) s.getPopularAnime(1).animes else s.getLatestUpdates(1).animes
            is CatalogueSource ->
                if (popular) s.getPopularManga(1).mangas else s.getLatestUpdates(1).mangas
            else -> return emptyList()
        }.take(HUB_PREVIEW_SIZE)
        if (remote.isEmpty()) return emptyList()
        val domainEntries = remote
            .map { it.toDomainManga(sourceId) }
            .filter { it.url.isNotBlank() }
        if (domainEntries.isEmpty()) return emptyList()
        return networkToLocalManga(domainEntries)
    }

    fun openListing(listing: Listing) {
        mutableState.update {
            it.copy(listing = listing, filters = safeGetFilterList(reportWarning = true), showHub = false, toolbarQuery = null)
        }
    }

    fun backToHub() {
        mutableState.update { it.copy(showHub = true) }
    }

    fun hasActiveFilters(): Boolean {
        return SourceFilterSerializer.hasActiveDifferences(
            current = state.value.filters,
            defaults = safeGetFilterList(),
        )
    }

    fun currentFilterSummary(): String {
        val json = SourceFilterSerializer.serialize(state.value.filters, safeGetFilterList())
        return SourceFilterSerializer.summarize(json)
    }

    fun canSaveCurrentSearchOrFilter(): Boolean {
        val hasQuery = ((state.value.listing as? Listing.Search)?.query ?: state.value.toolbarQuery)
            ?.isNotBlank() == true
        return hasQuery || hasActiveFilters()
    }

    fun saveCurrentSearch(name: String): SavedSearch? {
        val query = (state.value.listing as? Listing.Search)?.query?.takeIf { it.isNotBlank() }
            ?: state.value.toolbarQuery?.takeIf { it.isNotBlank() }
            .orEmpty()
        val filtersJson = SourceFilterSerializer.serialize(
            filters = state.value.filters,
            defaults = safeGetFilterList(),
        )
        if (query.isBlank() && filtersJson.isBlank()) return null
        val saved = savedSearchPreferences.add(
            sourceId = sourceId,
            name = name,
            query = query,
            filtersJson = filtersJson,
        )
        _savedSearches.value = savedSearchPreferences.forSource(sourceId)
        mutableState.update { it.copy(activeSavedSearchId = saved.id) }
        return saved
    }

    fun renameSavedSearch(id: String, newName: String) {
        if (newName.isBlank()) return
        savedSearchPreferences.update(id = id, name = newName)
        _savedSearches.value = savedSearchPreferences.forSource(sourceId)
    }

    fun applySavedSearch(saved: SavedSearch): FilterApplyReport {
        val freshFilters = safeGetFilterList(reportWarning = true)
        val report = SourceFilterSerializer.applyTo(freshFilters, saved.filtersJson)
        val cleanQuery = saved.query.takeIf { it.isNotBlank() }
        val warning = formatFilterWarning(report)
        mutableState.update {
            it.copy(
                listing = Listing.Search(query = cleanQuery, filters = freshFilters),
                filters = freshFilters,
                toolbarQuery = cleanQuery,
                showHub = false,
                activeSavedSearchId = saved.id,
                filterWarning = warning,
                refreshNonce = it.refreshNonce + 1L,
            )
        }
        return report
    }

    fun pinSavedSearchToFeed(saved: SavedSearch): Boolean {
        val media = when (source) {
            is eu.kanade.tachiyomi.animesource.AnimeSource -> "Anime"
            is eu.kanade.tachiyomi.novelsource.NovelSource,
            is eu.kanade.tachiyomi.source.INovelSource,
            -> "Novel"
            else -> "Manga"
        }
        val alreadyPinned = feedPreferences.sections().any {
            it.media == media && it.sourceId == sourceId && it.savedSearchId == saved.id
        }
        if (alreadyPinned) return false
        feedPreferences.add(
            FeedSection(
                id = java.util.UUID.randomUUID().toString(),
                sourceId = sourceId,
                sourceName = source.name,
                media = media,
                kind = FeedSectionKind.SAVED_SEARCH,
                query = saved.query,
                savedSearchId = saved.id,
                savedSearchName = saved.name,
                filtersJson = saved.filtersJson,
            ),
        )
        return true
    }

    fun clearFilterWarning() {
        mutableState.update { it.copy(filterWarning = null) }
    }

    private fun formatFilterWarning(report: FilterApplyReport): String? {
        if (report.missingFilters.isEmpty() && report.clampedFilters.isEmpty()) return null
        val app = uy.kohesive.injekt.Injekt.get<android.app.Application>()
        val parts = mutableListOf<String>()
        if (report.missingFilters.isNotEmpty()) {
            parts += app.stringResource(
                tachiyomi.i18n.MR.strings.saved_filter_removed_ext_note,
                report.missingFilters.joinToString(", "),
            )
        }
        if (report.clampedFilters.isNotEmpty()) {
            parts += app.stringResource(
                tachiyomi.i18n.MR.strings.saved_filter_clamped_note,
                report.clampedFilters.joinToString(", "),
            )
        }
        return parts.joinToString(" · ")
    }

    fun removeSavedSearch(id: String) {
        savedSearchPreferences.remove(id)
        _savedSearches.value = savedSearchPreferences.forSource(sourceId)
        if (state.value.activeSavedSearchId == id) {
            mutableState.update { it.copy(activeSavedSearchId = null) }
        }
    }

    /**
     * Flow of Pager flow tied to [State.listing]
     */
    private val hideInLibraryItems = sourcePreferences.hideInLibraryItems.get()
    val mangaPagerFlowFlow = state.map { it.listing to it.refreshNonce }
        .distinctUntilChanged()
        .map { (listing, _) ->
            Pager(PagingConfig(pageSize = 25)) {
                getRemoteManga(sourceId, listing.query ?: "", listing.filters)
            }.flow.map { pagingData ->
                pagingData.map { manga ->
                    getManga.subscribe(manga.url, manga.source)
                        .map { it ?: manga }
                        .stateIn(viewModelScope)
                }
                    .filter { !hideInLibraryItems || !it.value.favorite }
            }
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyFlow())

    fun getColumnsPreference(orientation: Int): GridCells {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
        return if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns)
    }

    fun resetFilters() {
        mutableState.update { it.copy(filters = safeGetFilterList(reportWarning = true)) }
    }

    fun setListing(listing: Listing) {
        mutableState.update { it.copy(listing = listing, toolbarQuery = null, showHub = false) }
    }

    fun setFilters(filters: FilterList) {
        mutableState.update {
            it.copy(
                filters = filters,
            )
        }
    }

    fun search(query: String? = null, filters: FilterList? = null) {
        val input = state.value.listing as? Listing.Search
            ?: Listing.Search(query = null, filters = safeGetFilterList(reportWarning = true))

        mutableState.update {
            it.copy(
                listing = input.copy(
                    query = query ?: input.query,
                    filters = filters ?: input.filters,
                ),
                toolbarQuery = query ?: input.query,
                showHub = false,
            )
        }
    }

    fun searchGenre(genreName: String) {
        val defaultFilters = safeGetFilterList(reportWarning = true)
        var genreExists = false

        filter@ for (sourceFilter in defaultFilters) {
            if (sourceFilter is SourceModelFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is SourceModelFilter<*> && filter.name.equals(genreName, true)) {
                        when (filter) {
                            is SourceModelFilter.TriState -> filter.state = 1
                            is SourceModelFilter.CheckBox -> filter.state = true
                            is AnimeFilter.TriState -> filter.state = 1
                            is AnimeFilter.CheckBox -> filter.state = true
                            else -> {}
                        }
                        genreExists = true
                        break@filter
                    }
                }
            } else if (sourceFilter is AnimeFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is AnimeFilter<*> && filter.name.equals(genreName, true)) {
                        when (filter) {
                            is AnimeFilter.TriState -> filter.state = 1
                            is AnimeFilter.CheckBox -> filter.state = true
                            else -> {}
                        }
                        genreExists = true
                        break@filter
                    }
                }
            } else if (sourceFilter is SourceModelFilter.Select<*>) {
                val index = sourceFilter.values.filterIsInstance<String>()
                    .indexOfFirst { it.equals(genreName, true) }

                if (index != -1) {
                    sourceFilter.state = index
                    genreExists = true
                    break
                }
            } else if (sourceFilter is AnimeFilter.Select<*>) {
                val index = sourceFilter.values.filterIsInstance<String>()
                    .indexOfFirst { it.equals(genreName, true) }

                if (index != -1) {
                    sourceFilter.state = index
                    genreExists = true
                    break
                }
            }
        }

        mutableState.update {
            val listing = if (genreExists) {
                Listing.Search(query = null, filters = defaultFilters)
            } else {
                Listing.Search(query = genreName, filters = defaultFilters)
            }
            it.copy(
                filters = defaultFilters,
                listing = listing,
                toolbarQuery = listing.query,
                showHub = false,
            )
        }
    }

    /**
     * Adds or removes a manga from the library.
     *
     * @param manga the manga to update.
     */
    fun changeMangaFavorite(manga: Manga) {
        viewModelScope.launch {
            var new = manga.copy(
                favorite = !manga.favorite,
                dateAdded = when (manga.favorite) {
                    true -> 0
                    false -> Clock.System.now().toEpochMilliseconds()
                },
            )

            if (!new.favorite) {
                new = new.removeCovers(coverCache)
            } else {
                setMangaDefaultChapterFlags.await(manga)
                addTracks.bindEnhancedTrackers(manga, source)
            }

            if (updateManga.await(new.toMangaUpdate())) {
                runCatching {
                    Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onWorkFavoriteChanged(new, new.favorite)
                }
            }
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories()
            val defaultCategoryId = libraryPreferences.defaultCategory.get()
            val defaultCategory = categories.find { it.id == defaultCategoryId.toLong() }

            when {
                // Default category set
                defaultCategory != null -> {
                    moveMangaToCategories(manga, defaultCategory)

                    changeMangaFavorite(manga)
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0 || categories.isEmpty() -> {
                    moveMangaToCategories(manga)

                    changeMangaFavorite(manga)
                }

                // Choose a category
                else -> {
                    val preselectedIds = getCategories.await(manga.id).map { it.id }
                    setDialog(
                        Dialog.ChangeMangaCategory(
                            manga,
                            categories.mapAsCheckboxState { it.id in preselectedIds },
                        ),
                    )
                }
            }
        }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.subscribe()
            .firstOrNull()
            ?.filterNot { it.isSystemCategory }
            ?.filter { category ->
                val type = category.mediaType
                when {
                    source is eu.kanade.tachiyomi.animesource.AnimeSource ->
                        type ==
                            tachiyomi.domain.category.model.Category.MediaType.ANIME
                    source is eu.kanade.tachiyomi.novelsource.NovelSource ||
                        source is eu.kanade.tachiyomi.source.INovelSource ->
                        type ==
                            tachiyomi.domain.category.model.Category.MediaType.NOVEL
                    else -> type == tachiyomi.domain.category.model.Category.MediaType.MANGA
                }
            }
            .orEmpty()
    }

    suspend fun getDuplicateLibraryManga(manga: Manga): List<MangaWithChapterCount> {
        return getDuplicateLibraryManga.invoke(manga)
    }

    private fun moveMangaToCategories(manga: Manga, vararg categories: Category) {
        moveMangaToCategories(manga, categories.filter { it.id != 0L }.map { it.id })
    }

    fun moveMangaToCategories(manga: Manga, categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setMangaCategories.await(
                mangaId = manga.id,
                categoryIds = categoryIds.toList(),
            )
        }
    }

    fun openFilterSheet() {
        setDialog(Dialog.Filter)
    }

    fun setDialog(dialog: Dialog?) {
        mutableState.update { it.copy(dialog = dialog) }
    }

    fun setToolbarQuery(query: String?) {
        mutableState.update { it.copy(toolbarQuery = query) }
    }

    fun onOfficialNoxAuthObserved(state: eu.kanade.domain.nox.NoxDeviceAuthState) {
        if (state !is eu.kanade.domain.nox.NoxDeviceAuthState.Authorized) {
            return
        }
        val token = runCatching {
            Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().session.value?.accessToken
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        if (token == lastObservedNoxAuthToken) return
        lastObservedNoxAuthToken = token
        refreshNoxCatalog()
    }

    fun refreshNoxCatalog() {
        if (sourceId == eu.kanade.domain.nox.ProjectNoxConstants.OFFICIAL_SOURCE_ID) {
            lastObservedNoxAuthToken = runCatching {
                Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().session.value?.accessToken
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        mutableState.update {
            it.copy(
                refreshNonce = it.refreshNonce + 1L,
                filters = safeGetFilterList(reportWarning = true),
            )
        }
        loadHub(force = true)
    }

    fun openNoxHistoryWork(
        item: eu.kanade.domain.nox.NoxHistoryItemDto,
        onReady: (Long) -> Unit,
    ) {
        if (item.workSlug.isBlank()) {
            if (item.workTitle.isNotBlank()) search(item.workTitle)
            return
        }
        viewModelScope.launchIO {
            val stub = eu.kanade.tachiyomi.source.model.SManga.create().apply {
                url = "/obra/${item.workSlug}"
                title = item.workTitle.ifBlank { item.workSlug }
                thumbnail_url = item.coverUrl
            }
            val domain = runCatching {
                networkToLocalManga(listOf(stub.toDomainManga(sourceId))).firstOrNull()
            }.getOrNull()
            if (domain != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onReady(domain.id)
                }
            } else if (item.workTitle.isNotBlank()) {
                search(item.workTitle)
            }
        }
    }

    sealed class Listing(open val query: String?, open val filters: FilterList) {
        data object Popular : Listing(query = GetRemoteManga.QUERY_POPULAR, filters = FilterList())
        data object Latest : Listing(query = GetRemoteManga.QUERY_LATEST, filters = FilterList())
        data class Search(
            override val query: String?,
            override val filters: FilterList,
        ) : Listing(query = query, filters = filters)

        companion object {
            fun valueOf(query: String?): Listing {
                return when (query) {
                    // Opening a source without an explicit listing must land on Popular, never on
                    // an empty search that hides the Popular/Latest chips.
                    null, GetRemoteManga.QUERY_POPULAR -> Popular
                    GetRemoteManga.QUERY_LATEST -> Latest
                    else -> Search(query = query, filters = FilterList()) // filters are filled in later
                }
            }
        }
    }

    sealed interface Dialog {
        data object Filter : Dialog
        data class RemoveManga(val manga: Manga) : Dialog
        data class AddDuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeMangaCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState.State<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    sealed interface HubState {
        data object Idle : HubState
        data object Loading : HubState
        data class Success(
            val popular: List<Manga>,
            val latest: List<Manga>,
        ) : HubState
    }

    @Immutable
    data class State(
        val listing: Listing,
        val filters: FilterList = FilterList(),
        val toolbarQuery: String? = null,
        val dialog: Dialog? = null,
        val showHub: Boolean = true,
        val refreshNonce: Long = 0L,
        val activeSavedSearchId: String? = null,
        val filterWarning: String? = null,
    ) {
        val isUserQuery get() = listing is Listing.Search && !listing.query.isNullOrEmpty()
    }
}
