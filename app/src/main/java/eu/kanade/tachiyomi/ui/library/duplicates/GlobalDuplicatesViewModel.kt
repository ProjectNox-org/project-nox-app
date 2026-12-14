package eu.kanade.tachiyomi.ui.library.duplicates

import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.manga.MangaMergeManager
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.DuplicateLibraryGroup
import tachiyomi.domain.manga.interactor.FindAllLibraryDuplicates
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GlobalDuplicatesViewModel(
    private val findAllLibraryDuplicates: FindAllLibraryDuplicates = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val mangaMergeManager: MangaMergeManager = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
) : StateScreenModel<GlobalDuplicatesViewModel.State>(State()) {

    enum class MediaFilter {
        ALL,
        MANGA,
        ANIME,
        NOVEL,
    }

    sealed interface StatusEvent {
        data class Merged(val title: String) : StatusEvent
        data class MergeFailed(val reason: String) : StatusEvent
        data class Removed(val title: String) : StatusEvent
    }

    data class State(
        val isLoading: Boolean = true,
        val groups: List<DuplicateLibraryGroup> = emptyList(),
        val selectedFilter: MediaFilter = MediaFilter.ALL,
        val sourceNames: Map<Long, String> = emptyMap(),
        val mergingEnabled: Boolean = true,
        val statusEvent: StatusEvent? = null,
    ) {
        val visibleGroups: List<DuplicateLibraryGroup>
            get() = when (selectedFilter) {
                MediaFilter.ALL -> groups
                MediaFilter.MANGA -> groups.filter { it.mediaType == ContentType.MANGA }
                MediaFilter.ANIME -> groups.filter { it.mediaType == ContentType.ANIME }
                MediaFilter.NOVEL -> groups.filter { it.mediaType == ContentType.NOVEL }
            }

        val totalEntriesInVisible: Int
            get() = visibleGroups.sumOf { it.entries.size }
    }

    init {
        refresh()
    }

    fun refresh() {
        screenModelScope.launchIO {
            mutableState.update { it.copy(isLoading = true) }
            val groups = runCatching { findAllLibraryDuplicates.await() }.getOrDefault(emptyList())
            val sourceMap = groups
                .flatMap { it.entries }
                .map { it.manga.source }
                .distinct()
                .associateWith { id -> sourceManager.getOrStub(id).name }
            mutableState.update {
                it.copy(
                    isLoading = false,
                    groups = groups,
                    sourceNames = sourceMap,
                    mergingEnabled = libraryPreferences.seriesMergingEnabled.get(),
                )
            }
        }
    }

    fun setFilter(filter: MediaFilter) {
        mutableState.update { it.copy(selectedFilter = filter) }
    }

    fun mergeGroup(group: DuplicateLibraryGroup) {
        if (group.entries.size < 2) return
        screenModelScope.launchIO {
            runCatching {
                mangaMergeManager.merge(group.mediaType, group.entries.map { it.manga.id })
            }.onSuccess {
                mutableState.update { it.copy(statusEvent = StatusEvent.Merged(group.displayTitle)) }
                refresh()
            }.onFailure { err ->
                mutableState.update { it.copy(statusEvent = StatusEvent.MergeFailed(err.message.orEmpty())) }
            }
        }
    }

    fun removeFromLibrary(entry: LibraryManga) {
        screenModelScope.launchIO {
            runCatching {
                entry.manga.removeCovers(coverCache)
                updateManga.awaitUpdateFavorite(entry.manga.id, false)
            }.onSuccess {
                mutableState.update { it.copy(statusEvent = StatusEvent.Removed(entry.manga.title)) }
                refresh()
            }
        }
    }

    fun clearStatusMessage() {
        mutableState.update { it.copy(statusEvent = null) }
    }
}
