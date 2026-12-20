package eu.kanade.tachiyomi.ui.browse.anime

import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.interactor.GetEnabledAnimeSources
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Source
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class AnimeSourcesViewModel(
    private val getEnabledAnimeSources: GetEnabledAnimeSources = Injekt.get(),
    private val toggleSource: ToggleSource = Injekt.get(),
    private val toggleSourcePin: ToggleSourcePin = Injekt.get(),
) : StateViewModel<SourcesViewModel.State>(
    run {
        val immediate = runCatching { getEnabledAnimeSources.snapshot() }.getOrDefault(emptyList())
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
                getEnabledAnimeSources.subscribe()
                    .catch {
                        logcat(LogPriority.ERROR, it)
                        _events.send(SourcesViewModel.Event.FailedFetchingSources)
                    },
                searchQueryFlow,
            ) { sources, query -> sources to query }
                .collectLatest { (sources, query) ->
                    val trimmed = query.trim()
                    val filtered = if (trimmed.isEmpty()) {
                        sources
                    } else {
                        sources.filter { src ->
                            SourceSearchMatcher.matches(trimmed, src.name, src.lang, src.id.toString())
                        }
                    }
                    mutableState.update { state ->
                        state.copy(
                            isLoading = false,
                            searchQuery = query.ifEmpty { null },
                            items = SourcesViewModel.groupSourcesUiModels(filtered),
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
        toggleSource.await(source)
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
