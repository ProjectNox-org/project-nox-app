package eu.kanade.tachiyomi.ui.browse.novel

import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.HiddenSourcesSummary
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Source
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class NovelSourcesViewModel(
    private val getEnabledNovelSources: GetEnabledNovelSources = Injekt.get(),
    private val toggleSource: ToggleSource = Injekt.get(),
    private val toggleSourcePin: ToggleSourcePin = Injekt.get(),
) : StateViewModel<SourcesViewModel.State>(
    run {
        val immediate = runCatching { getEnabledNovelSources.snapshot() }.getOrDefault(emptyList())
        SourcesViewModel.State(
            isLoading = false,
            items = SourcesViewModel.groupSourcesUiModels(immediate),
        )
    },
) {

    private val _events = Channel<SourcesViewModel.Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()
    private val searchQueryFlow = MutableStateFlow("")

    init {
        viewModelScope.launchIO {
            combine(
                getEnabledNovelSources.subscribe()
                    .catch {
                        logcat(LogPriority.ERROR, it)
                        _events.send(SourcesViewModel.Event.FailedFetchingSources)
                    },
                getEnabledNovelSources.observeHiddenSummary()
                    .catch { emit(HiddenSourcesSummary()) },
                searchQueryFlow.map { it.trim() }.distinctUntilChanged(),
            ) { sources, hiddenSummary, query ->
                val effectiveQuery = query.ifEmpty { null }
                val filtered = if (effectiveQuery.isNullOrBlank()) {
                    sources
                } else {
                    sources.filter { src ->
                        SourceSearchMatcher.matches(effectiveQuery, src.name, src.lang, src.id.toString())
                    }
                }
                Triple(effectiveQuery, SourcesViewModel.groupSourcesUiModels(filtered), hiddenSummary)
            }
                .flowOn(Dispatchers.Default)
                .collectLatest { (_, items, hiddenSummary) ->
                    mutableState.update { state ->
                        state.copy(
                            isLoading = false,
                            items = items,
                            hiddenSummary = hiddenSummary,
                        )
                    }
                }
        }
    }

    fun search(query: String?) {
        val normalized = query.orEmpty()
        if (searchQueryFlow.value == normalized && mutableState.value.searchQuery.orEmpty() == normalized) return
        searchQueryFlow.value = normalized
        mutableState.update { it.copy(searchQuery = normalized.ifEmpty { null }) }
    }

    fun toggleSource(source: Source) {
        toggleSource.await(source, category = SourceFilterCategory.NOVEL)
    }

    fun togglePin(source: Source) {
        toggleSourcePin.await(source)
    }

    fun showSourceDialog(source: Source) {
        mutableState.update { it.copy(dialog = SourcesViewModel.Dialog(source)) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }
}
