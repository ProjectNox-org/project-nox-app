package eu.kanade.tachiyomi.ui.updates

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.util.fastFilter
import androidx.lifecycle.viewModelScope
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.updates.UpdatesUiModel
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.util.lang.toLocalDate
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Clock

class UpdatesViewModel(
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val setReadStatus: SetReadStatus = Injekt.get(),
    private val getUpdates: GetUpdates = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val updatesPreferences: UpdatesPreferences = Injekt.get(),
    private val animeDownloadManager: eu.kanade.tachiyomi.data.animedownload.AnimeDownloadManager = Injekt.get(),
    private val animeDownloadCache: eu.kanade.tachiyomi.data.animedownload.AnimeDownloadCache = Injekt.get(),
    private val mergeGroupRepository: tachiyomi.domain.merge.MergeGroupRepository = Injekt.get(),
    private val reconcileMergedChapters: eu.kanade.domain.merge.ReconcileMergedChapters = Injekt.get(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
) : StateViewModel<UpdatesViewModel.State>(State()) {

    private val _events: Channel<Event> = Channel(Int.MAX_VALUE)
    val events: Flow<Event> = _events.receiveAsFlow()

    val lastUpdated by libraryPreferences.lastUpdatedTimestamp.asState(viewModelScope)

    // First and last selected index in list
    private val selectedPositions: Array<Int> = arrayOf(-1, -1)
    private val selectedChapterIds: HashSet<Long> = HashSet()

    init {
        viewModelScope.launchIO {
            // Set date limit for recent chapters
            val limit = Clock.System.now().minus(3, DateTimeUnit.MONTH, TimeZone.currentSystemDefault())

            val downloadRefreshSignals = combine(
                downloadCache.changes,
                downloadManager.queueState
                    .map { queue -> queue.map { it.chapter.id to it.status } }
                    .distinctUntilChanged(),
                animeDownloadCache.changes,
                animeDownloadManager.queueState
                    .map { queue -> queue.map { it.episode.id to it.status } }
                    .distinctUntilChanged(),
                combine(
                    eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.downloadedChapters,
                    eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.downloadingChapters,
                ) { downloaded, downloading -> downloaded to downloading }
                    .distinctUntilChanged(),
            ) { _, _, _, _, _ -> Unit }

            val allMembershipsFlow = combine(
                mergeGroupRepository.getLibraryMembershipsAsFlow(tachiyomi.domain.merge.model.ContentType.MANGA),
                mergeGroupRepository.getLibraryMembershipsAsFlow(tachiyomi.domain.merge.model.ContentType.ANIME),
                mergeGroupRepository.getLibraryMembershipsAsFlow(tachiyomi.domain.merge.model.ContentType.NOVEL),
            ) { mangaMap, animeMap, novelMap ->
                HashMap<Long, Long>(mangaMap.size + animeMap.size + novelMap.size).apply {
                    putAll(mangaMap)
                    putAll(animeMap)
                    putAll(novelMap)
                }
            }

            val mergeStateFlow = combine(
                libraryPreferences.seriesMergingEnabled.changes(),
                allMembershipsFlow,
            ) { enabled, memberships -> enabled to memberships }

            combine(
                // needed for SQL filters (unread, started, bookmarked, etc)
                getUpdatesItemPreferenceFlow()
                    .distinctUntilChanged()
                    .flatMapLatest {
                        getUpdates.subscribe(
                            limit,
                            unread = it.filterUnread.toBooleanOrNull(),
                            started = it.filterStarted.toBooleanOrNull(),
                            bookmarked = it.filterBookmarked.toBooleanOrNull(),
                            hideExcludedScanlators = it.filterExcludedScanlators,
                            includedCategories = it.filterIncludedCategories,
                            excludedCategories = it.filterExcludedCategories,
                        ).distinctUntilChanged()
                    },
                downloadRefreshSignals,
                // needed for Kotlin filters (downloaded)
                getUpdatesItemPreferenceFlow().distinctUntilChanged { old, new ->
                    old.filterDownloaded == new.filterDownloaded
                },
                mergeStateFlow,
            ) { updates, _, itemPreferences, (mergingEnabled, memberships) ->
                val deduplicatedUpdates = if (mergingEnabled && memberships.isNotEmpty()) {
                    deduplicateMergedUpdates(updates, memberships)
                } else {
                    updates
                }
                deduplicatedUpdates
                    .toUpdateItems()
                    .applyFilters(itemPreferences)
            }
                .collectLatest { updateItems ->
                    mutableState.update {
                        it.copy(
                            isLoading = false,
                            items = updateItems,
                        )
                    }
                }
        }

        viewModelScope.launchIO {
            merge(downloadManager.statusFlow(), downloadManager.progressFlow())
                .catch { logcat(LogPriority.ERROR, it) }
                .collect(this@UpdatesViewModel::updateDownloadState)
        }

        viewModelScope.launchIO {
            merge(animeDownloadManager.statusFlow(), animeDownloadManager.progressFlow())
                .catch { logcat(LogPriority.ERROR, it) }
                .collect(this@UpdatesViewModel::updateAnimeDownloadState)
        }

        getUpdatesItemPreferenceFlow()
            .map { prefs ->
                listOf(
                    prefs.filterUnread,
                    prefs.filterDownloaded,
                    prefs.filterStarted,
                    prefs.filterBookmarked,
                )
                    .any { it != TriState.DISABLED } ||
                    prefs.filterExcludedScanlators ||
                    prefs.filterIncludedCategories.isNotEmpty() ||
                    prefs.filterExcludedCategories.isNotEmpty()
            }
            .distinctUntilChanged()
            .onEach {
                mutableState.update { state ->
                    state.copy(hasActiveFilters = it)
                }
            }
            .launchIn(viewModelScope)
    }

    private suspend fun deduplicateMergedUpdates(
        updates: List<UpdatesWithRelations>,
        memberships: Map<Long, Long>,
    ): List<UpdatesWithRelations> {
        val updatesByGroup = updates.mapNotNull { u -> memberships[u.mangaId]?.let { it to u } }
        if (updatesByGroup.isEmpty()) return updates

        val unitLookup = HashMap<Long, Pair<Long, tachiyomi.domain.merge.ChapterUnit>>()
        updatesByGroup.groupBy({ it.first }, { it.second }).forEach { (groupId, groupUpdates) ->
            // The group's persisted content type is authoritative; a removed source would
            // otherwise mis-type anime/novel groups as manga.
            val contentType = mergeGroupRepository.getGroup(groupId)?.contentType
                ?: contentTypeOf(groupUpdates.first().sourceId)
            val stitch = runCatching { reconcileMergedChapters.currentStitch(contentType, groupId) }.getOrDefault(emptyList())
            for (cu in stitch) {
                unitLookup[cu.chapterId] = groupId to cu
            }
        }
        if (unitLookup.isEmpty()) return updates

        val bestForUnit = HashMap<Pair<Long, Int>, UpdatesWithRelations>()
        for (update in updates) {
            val (groupId, cu) = unitLookup[update.chapterId] ?: continue
            val key = groupId to cu.unit
            val currentBest = bestForUnit[key]
            if (currentBest == null) {
                bestForUnit[key] = update
            } else {
                val currentBestCu = unitLookup[currentBest.chapterId]?.second
                if (currentBestCu != null && cu.copyOrder < currentBestCu.copyOrder) {
                    bestForUnit[key] = update
                }
            }
        }

        val emittedUnits = HashSet<Pair<Long, Int>>()
        return buildList(updates.size) {
            for (update in updates) {
                val mapped = unitLookup[update.chapterId]
                if (mapped == null) {
                    add(update)
                } else {
                    val key = mapped.first to mapped.second.unit
                    if (emittedUnits.add(key)) {
                        add(bestForUnit[key] ?: update)
                    }
                }
            }
        }
    }

    private fun contentTypeOf(sourceId: Long): tachiyomi.domain.merge.model.ContentType {
        val source = sourceManager.get(sourceId)
        return when {
            source is eu.kanade.tachiyomi.animesource.AnimeSource -> tachiyomi.domain.merge.model.ContentType.ANIME
            source is eu.kanade.tachiyomi.novelsource.NovelSource ||
                source is eu.kanade.tachiyomi.source.INovelSource -> tachiyomi.domain.merge.model.ContentType.NOVEL
            else -> tachiyomi.domain.merge.model.ContentType.MANGA
        }
    }

    private fun List<UpdatesItem>.applyFilters(
        preferences: ItemPreferences,
    ): List<UpdatesItem> {
        val filterDownloaded = preferences.filterDownloaded

        val filterFnDownloaded: (UpdatesItem) -> Boolean = {
            applyFilter(filterDownloaded) {
                it.downloadStateProvider() == Download.State.DOWNLOADED
            }
        }

        return fastFilter {
            filterFnDownloaded(it)
        }
    }

    private fun List<UpdatesWithRelations>.toUpdateItems(): List<UpdatesItem> {
        val queuedDownloads = downloadManager.getQueuedDownloadsByChapterId()
        val animeDownloadManager = Injekt.get<eu.kanade.tachiyomi.data.animedownload.AnimeDownloadManager>()
        val novelDownloaded = eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.downloadedChapters.value
        val novelDownloading = eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.downloadingChapters.value
        return this
            .map { update ->
                val source = sourceManager.get(update.sourceId)
                val (downloadState, downloadProgress) = when (source) {
                    is eu.kanade.tachiyomi.source.INovelSource -> {
                        val state = when {
                            update.chapterId in novelDownloading -> Download.State.DOWNLOADING
                            update.chapterId in novelDownloaded ||
                                eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.isChapterDownloaded(
                                    update.mangaId,
                                    update.chapterId,
                                ) -> Download.State.DOWNLOADED
                            else -> Download.State.NOT_DOWNLOADED
                        }
                        state to 0
                    }
                    is eu.kanade.tachiyomi.animesource.AnimeSource -> {
                        val activeAnime = animeDownloadManager.getQueuedDownloadOrNull(update.chapterId)
                        val downloadedAnime = animeDownloadManager.isChapterDownloaded(
                            update.chapterName,
                            update.scanlator,
                            update.mangaTitle,
                            update.sourceId,
                        )
                        val state = when {
                            activeAnime != null -> when (activeAnime.status) {
                                eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.NOT_DOWNLOADED -> Download.State.NOT_DOWNLOADED
                                eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.QUEUE -> Download.State.QUEUE
                                eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.DOWNLOADING -> Download.State.DOWNLOADING
                                eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.DOWNLOADED -> Download.State.DOWNLOADED
                                eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.ERROR -> Download.State.ERROR
                            }
                            downloadedAnime -> Download.State.DOWNLOADED
                            else -> Download.State.NOT_DOWNLOADED
                        }
                        state to (activeAnime?.progress ?: 0)
                    }
                    else -> {
                        val activeDownload = queuedDownloads[update.chapterId]
                        val downloaded = downloadManager.isChapterDownloaded(
                            update.chapterName,
                            update.scanlator,
                            update.chapterUrl,
                            update.mangaTitle,
                            update.sourceId,
                        )
                        val state = when {
                            activeDownload != null -> activeDownload.status
                            downloaded -> Download.State.DOWNLOADED
                            else -> Download.State.NOT_DOWNLOADED
                        }
                        state to (activeDownload?.progress ?: 0)
                    }
                }
                val resolvedSourceName = resolveSourceName(update.sourceId, source)
                UpdatesItem(
                    update = update,
                    sourceName = resolvedSourceName,
                    downloadStateProvider = { downloadState },
                    downloadProgressProvider = { downloadProgress },
                    selected = update.chapterId in selectedChapterIds,
                )
            }
    }

    private fun resolveSourceName(
        sourceId: Long,
        source: eu.kanade.tachiyomi.source.Source?,
    ): String {
        if (sourceId == eu.kanade.tachiyomi.source.TelegramSource.ID) return "Telegram"
        val loadedName = source?.name?.trim().orEmpty()
        if (loadedName.isNotBlank()) return loadedName
        return runCatching { sourceManager.getOrStub(sourceId).name.trim() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "#$sourceId"
    }

    fun updateLibrary(): Boolean {
        val started = LibraryUpdateJob.startNow(Injekt.get<Application>())
        viewModelScope.launch {
            _events.send(Event.LibraryUpdateTriggered(started))
        }
        return started
    }

    /**
     * Update status of chapters.
     *
     * @param download download object containing progress.
     */
    private fun updateDownloadState(download: Download) {
        mutableState.update { state ->
            val newItems = state.items.toMutableList().also { list ->
                val modifiedIndex = list.indexOfFirst { it.update.chapterId == download.chapter.id }
                if (modifiedIndex < 0) return@also

                val item = list[modifiedIndex]
                list[modifiedIndex] = item.copy(
                    downloadStateProvider = { download.status },
                    downloadProgressProvider = { download.progress },
                )
            }
            state.copy(items = newItems)
        }
    }

    private fun updateAnimeDownloadState(download: eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload) {
        val mappedState = when (download.status) {
            eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.NOT_DOWNLOADED -> Download.State.NOT_DOWNLOADED
            eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.QUEUE -> Download.State.QUEUE
            eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.DOWNLOADING -> Download.State.DOWNLOADING
            eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.DOWNLOADED -> Download.State.DOWNLOADED
            eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.ERROR -> Download.State.ERROR
        }
        mutableState.update { state ->
            val newItems = state.items.toMutableList().also { list ->
                val modifiedIndex = list.indexOfFirst { it.update.chapterId == download.chapter.id }
                if (modifiedIndex < 0) return@also

                val item = list[modifiedIndex]
                list[modifiedIndex] = item.copy(
                    downloadStateProvider = { mappedState },
                    downloadProgressProvider = { download.progress },
                )
            }
            state.copy(items = newItems)
        }
    }

    fun downloadChapters(items: List<UpdatesItem>, action: ChapterDownloadAction) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            when (action) {
                ChapterDownloadAction.START -> {
                    downloadChapters(items)
                    if (items.any { it.downloadStateProvider() == Download.State.ERROR }) {
                        if (items.any { sourceManager.get(it.update.sourceId) is eu.kanade.tachiyomi.animesource.AnimeSource }) {
                            animeDownloadManager.startDownloads()
                        }
                        if (items.any {
                                val src = sourceManager.get(it.update.sourceId)
                                src !is eu.kanade.tachiyomi.animesource.AnimeSource && src !is eu.kanade.tachiyomi.source.INovelSource
                            }
                        ) {
                            downloadManager.startDownloads()
                        }
                    }
                }
                ChapterDownloadAction.START_NOW -> {
                    val chapterId = items.singleOrNull()?.update?.chapterId ?: return@launch
                    startDownloadingNow(chapterId)
                }
                ChapterDownloadAction.CANCEL -> {
                    val chapterId = items.singleOrNull()?.update?.chapterId ?: return@launch
                    cancelDownload(chapterId)
                }
                ChapterDownloadAction.DELETE -> {
                    deleteChapters(items)
                }
            }
            toggleAllSelection(false)
        }
    }

    private fun startDownloadingNow(chapterId: Long) {
        val item = state.value.items.firstOrNull { it.update.chapterId == chapterId }
        val source = item?.let { sourceManager.get(it.update.sourceId) }
        when (source) {
            is eu.kanade.tachiyomi.source.INovelSource -> {
                if (item != null) downloadChapters(listOf(item))
            }
            is eu.kanade.tachiyomi.animesource.AnimeSource -> {
                animeDownloadManager.startDownloadNow(chapterId)
            }
            else -> {
                downloadManager.startDownloadNow(chapterId)
            }
        }
    }

    private fun cancelDownload(chapterId: Long) {
        val item = state.value.items.firstOrNull { it.update.chapterId == chapterId }
        val source = item?.let { sourceManager.get(it.update.sourceId) }
        when (source) {
            is eu.kanade.tachiyomi.source.INovelSource -> {
                eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.cancelDownload(chapterId)
            }
            is eu.kanade.tachiyomi.animesource.AnimeSource -> {
                val activeDownload = animeDownloadManager.getQueuedDownloadOrNull(chapterId) ?: return
                animeDownloadManager.cancelQueuedDownloads(listOf(activeDownload))
            }
            else -> {
                val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return
                downloadManager.cancelQueuedDownloads(listOf(activeDownload))
                updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
            }
        }
    }

    private suspend fun expandChapterIdsForMergeGroup(updates: List<UpdatesItem>): Set<Long> {
        val baseIds = updates.mapTo(HashSet()) { it.update.chapterId }
        if (!libraryPreferences.seriesMergingEnabled.get() || baseIds.isEmpty()) return baseIds

        val expanded = HashSet(baseIds)
        updates.groupBy { it.update.mangaId }.forEach { (mangaId, groupUpdates) ->
            val source = sourceManager.get(groupUpdates.first().update.sourceId)
            val contentType = when {
                source is eu.kanade.tachiyomi.animesource.AnimeSource -> tachiyomi.domain.merge.model.ContentType.ANIME
                source is eu.kanade.tachiyomi.novelsource.NovelSource || source is eu.kanade.tachiyomi.source.INovelSource -> tachiyomi.domain.merge.model.ContentType.NOVEL
                else -> tachiyomi.domain.merge.model.ContentType.MANGA
            }
            val groupId = mergeGroupRepository.getGroupId(contentType, mangaId) ?: return@forEach
            val stitch = reconcileMergedChapters.currentStitch(contentType, groupId)
            val ids = groupUpdates.mapTo(HashSet()) { it.update.chapterId }
            expanded.addAll(eu.kanade.domain.merge.expandToUnits(ids, stitch))
        }
        return expanded
    }

    /**
     * Mark the selected updates list as read/unread.
     * @param updates the list of selected updates.
     * @param read whether to mark chapters as read or unread.
     */
    fun markUpdatesRead(updates: List<UpdatesItem>, read: Boolean) {
        viewModelScope.launchIO {
            val targetIds = expandChapterIdsForMergeGroup(updates)
            setReadStatus.await(
                read = read,
                chapters = targetIds
                    .mapNotNull { getChapter.await(it) }
                    .toTypedArray(),
            )
        }
        toggleAllSelection(false)
    }

    /**
     * Bookmarks the given list of chapters.
     * @param updates the list of chapters to bookmark.
     */
    fun bookmarkUpdates(updates: List<UpdatesItem>, bookmark: Boolean) {
        viewModelScope.launchIO {
            val targetIds = expandChapterIdsForMergeGroup(updates)
            targetIds
                .mapNotNull { getChapter.await(it) }
                .filterNot { it.bookmark == bookmark }
                .map { ChapterUpdate(id = it.id, bookmark = bookmark) }
                .let { updateChapter.awaitAll(it) }
        }
        toggleAllSelection(false)
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param updatesItem the list of chapters to download.
     */
    private fun downloadChapters(updatesItem: List<UpdatesItem>) {
        viewModelScope.launchNonCancellable {
            val animeDownloadManager = Injekt.get<eu.kanade.tachiyomi.data.animedownload.AnimeDownloadManager>()
            val groupedUpdates = updatesItem.groupBy { it.update.mangaId }.values
            for (updates in groupedUpdates) {
                val mangaId = updates.first().update.mangaId
                val manga = getManga.await(mangaId) ?: continue
                // Don't download if source isn't available
                val source = sourceManager.get(manga.source) ?: continue
                val chapters = updates.mapNotNull { getChapter.await(it.update.chapterId) }
                when (source) {
                    is eu.kanade.tachiyomi.source.INovelSource ->
                        eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.downloadChapters(manga, chapters)
                    is eu.kanade.tachiyomi.animesource.AnimeSource ->
                        animeDownloadManager.downloadChapters(manga, chapters)
                    else ->
                        downloadManager.downloadChapters(manga, chapters)
                }
            }
        }
    }

    /**
     * Delete selected chapters
     *
     * @param updatesItem list of chapters
     */
    fun deleteChapters(updatesItem: List<UpdatesItem>) {
        viewModelScope.launchNonCancellable {
            val animeDownloadManager = Injekt.get<eu.kanade.tachiyomi.data.animedownload.AnimeDownloadManager>()
            updatesItem
                .groupBy { it.update.mangaId }
                .entries
                .forEach { (mangaId, updates) ->
                    val manga = getManga.await(mangaId) ?: return@forEach
                    val source = sourceManager.get(manga.source) ?: return@forEach
                    val chapters = updates.mapNotNull { getChapter.await(it.update.chapterId) }
                    when (source) {
                        is eu.kanade.tachiyomi.source.INovelSource ->
                            chapters.forEach { eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.deleteChapter(manga.id, it.id) }
                        is eu.kanade.tachiyomi.animesource.AnimeSource ->
                            animeDownloadManager.deleteChapters(chapters, manga, source)
                        else ->
                            downloadManager.deleteChapters(chapters, manga, source)
                    }
                }
        }
        toggleAllSelection(false)
    }

    fun showConfirmDeleteChapters(updatesItem: List<UpdatesItem>) {
        setDialog(Dialog.DeleteConfirmation(updatesItem))
    }

    fun toggleSelection(
        item: UpdatesItem,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        mutableState.update { state ->
            val newItems = state.items.toMutableList().apply {
                val selectedIndex = indexOfFirst { it.update.chapterId == item.update.chapterId }
                if (selectedIndex < 0) return@apply

                val selectedItem = get(selectedIndex)
                if (selectedItem.selected == selected) return@apply

                val firstSelection = none { it.selected }
                set(selectedIndex, selectedItem.copy(selected = selected))
                selectedChapterIds.addOrRemove(item.update.chapterId, selected)

                if (selected && fromLongPress) {
                    if (firstSelection) {
                        selectedPositions[0] = selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else {
                        // Try to select the items in-between when possible
                        val range: IntRange
                        if (selectedIndex < selectedPositions[0]) {
                            range = selectedIndex + 1..<selectedPositions[0]
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            range = (selectedPositions[1] + 1)..<selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Just select itself
                            range = IntRange.EMPTY
                        }

                        range.forEach {
                            val inbetweenItem = get(it)
                            if (!inbetweenItem.selected) {
                                selectedChapterIds.add(inbetweenItem.update.chapterId)
                                set(it, inbetweenItem.copy(selected = true))
                            }
                        }
                    }
                } else if (!fromLongPress) {
                    if (!selected) {
                        if (selectedIndex == selectedPositions[0]) {
                            selectedPositions[0] = indexOfFirst { it.selected }
                        } else if (selectedIndex == selectedPositions[1]) {
                            selectedPositions[1] = indexOfLast { it.selected }
                        }
                    } else {
                        if (selectedIndex < selectedPositions[0]) {
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            selectedPositions[1] = selectedIndex
                        }
                    }
                }
            }
            state.copy(items = newItems)
        }
    }

    fun toggleAllSelection(selected: Boolean, targetChapterIds: Set<Long>? = null) {
        mutableState.update { state ->
            val newItems = state.items.map {
                val shouldChange = if (selected && targetChapterIds != null) {
                    it.update.chapterId in targetChapterIds
                } else {
                    true
                }
                val nextSelected = if (shouldChange) selected else it.selected
                selectedChapterIds.addOrRemove(it.update.chapterId, nextSelected)
                it.copy(selected = nextSelected)
            }
            state.copy(items = newItems)
        }

        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }

    fun invertSelection(targetChapterIds: Set<Long>? = null) {
        mutableState.update { state ->
            val newItems = state.items.map {
                val shouldToggle = targetChapterIds == null || it.update.chapterId in targetChapterIds
                val nextSelected = if (shouldToggle) !it.selected else it.selected
                selectedChapterIds.addOrRemove(it.update.chapterId, nextSelected)
                it.copy(selected = nextSelected)
            }
            state.copy(items = newItems)
        }
        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }

    fun setDialog(dialog: Dialog?) {
        mutableState.update { it.copy(dialog = dialog) }
    }

    fun resetNewUpdatesCount() {
        libraryPreferences.newUpdatesCount.set(0)
    }

    private fun getUpdatesItemPreferenceFlow(): Flow<ItemPreferences> {
        return combine(
            updatesPreferences.filterDownloaded.changes(),
            updatesPreferences.filterUnread.changes(),
            updatesPreferences.filterStarted.changes(),
            updatesPreferences.filterBookmarked.changes(),
            updatesPreferences.filterExcludedScanlators.changes(),
            updatesPreferences.filterIncludedCategories.changes(),
            updatesPreferences.filterExcludedCategories.changes(),
        ) {
            @Suppress("UNCHECKED_CAST")
            ItemPreferences(
                filterDownloaded = it[0] as TriState,
                filterUnread = it[1] as TriState,
                filterStarted = it[2] as TriState,
                filterBookmarked = it[3] as TriState,
                filterExcludedScanlators = it[4] as Boolean,
                filterIncludedCategories = it[5] as List<Long>,
                filterExcludedCategories = it[6] as List<Long>,
            )
        }
    }

    fun showFilterDialog() {
        mutableState.update { it.copy(dialog = Dialog.FilterSheet) }
    }

    @Immutable
    private data class ItemPreferences(
        val filterDownloaded: TriState,
        val filterUnread: TriState,
        val filterStarted: TriState,
        val filterBookmarked: TriState,
        val filterExcludedScanlators: Boolean,
        val filterIncludedCategories: List<Long>,
        val filterExcludedCategories: List<Long>,
    )

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val hasActiveFilters: Boolean = false,
        val items: List<UpdatesItem> = listOf(),
        val dialog: Dialog? = null,
    ) {
        val selected = items.filter { it.selected }
        val selectionMode = selected.isNotEmpty()

        fun getUiModel(): List<UpdatesUiModel> {
            return items
                .map { UpdatesUiModel.Item(it) }
                .insertSeparators { before, after ->
                    val beforeDate = before?.item?.update?.dateFetch?.toLocalDate()
                    val afterDate = after?.item?.update?.dateFetch?.toLocalDate()
                    when {
                        beforeDate != afterDate && afterDate != null -> UpdatesUiModel.Header(afterDate)
                        // Return null to avoid adding a separator between two items.
                        else -> null
                    }
                }
        }
    }

    sealed interface Dialog {
        data class DeleteConfirmation(val toDelete: List<UpdatesItem>) : Dialog
        data object FilterSheet : Dialog
    }

    sealed interface Event {
        data object InternalError : Event
        data class LibraryUpdateTriggered(val started: Boolean) : Event
    }
}

private fun TriState.toBooleanOrNull(): Boolean? {
    return when (this) {
        TriState.DISABLED -> null
        TriState.ENABLED_IS -> true
        TriState.ENABLED_NOT -> false
    }
}

@Immutable
data class UpdatesItem(
    val update: UpdatesWithRelations,
    val sourceName: String = "",
    val downloadStateProvider: () -> Download.State,
    val downloadProgressProvider: () -> Int,
    val selected: Boolean = false,
)
