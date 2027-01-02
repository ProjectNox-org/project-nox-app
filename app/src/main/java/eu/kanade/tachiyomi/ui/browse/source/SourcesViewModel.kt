package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.HiddenSourcesSummary
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.presentation.browse.SourceUiModel
import eu.kanade.tachiyomi.util.system.LocaleHelper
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
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.TreeMap
import kotlin.time.Duration.Companion.seconds

class SourcesViewModel(
    private val getEnabledSources: GetEnabledSources = Injekt.get(),
    private val toggleSource: ToggleSource = Injekt.get(),
    private val toggleSourcePin: ToggleSourcePin = Injekt.get(),
) : StateViewModel<SourcesViewModel.State>(
    run {
        val immediate = runCatching { getEnabledSources.snapshot() }.getOrDefault(emptyList())
        State(
            isLoading = false,
            items = groupSourcesUiModels(immediate),
        )
    },
) {

    private val _events = Channel<Event>(Channel.UNLIMITED)
    val events = _events.receiveAsFlow()
    private val searchQueryFlow = MutableStateFlow("")

    init {
        viewModelScope.launchIO {
            combine(
                getEnabledSources.subscribe()
                    .catch {
                        logcat(LogPriority.ERROR, it)
                        _events.send(Event.FailedFetchingSources)
                    },
                getEnabledSources.observeHiddenSummary()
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
                Triple(effectiveQuery, groupSourcesUiModels(filtered), hiddenSummary)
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

    private fun collectLatestSources(sources: List<Source>, query: String?) {
        val filtered = if (query.isNullOrBlank()) {
            sources
        } else {
            sources.filter { src ->
                SourceSearchMatcher.matches(query, src.name, src.lang, src.id.toString())
            }
        }

        mutableState.update { state ->
            val items = groupSourcesUiModels(filtered)
            state.copy(
                isLoading = false,
                searchQuery = query,
                items = items,
            )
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
        mutableState.update { it.copy(dialog = Dialog(source)) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    sealed interface Event {
        data object FailedFetchingSources : Event
    }

    data class Dialog(val source: Source)

    @Immutable
    data class State(
        val dialog: Dialog? = null,
        val isLoading: Boolean = true,
        val searchQuery: String? = null,
        val items: List<SourceUiModel> = listOf(),
        val hiddenSummary: HiddenSourcesSummary = HiddenSourcesSummary(),
    ) {
        val isEmpty = items.isEmpty()
    }

    companion object {
        const val PINNED_KEY = "pinned"
        const val LAST_USED_KEY = "last_used"

        internal fun groupSourcesUiModels(sources: List<Source>): List<SourceUiModel> {
            val map = TreeMap<String, MutableList<Source>> { d1, d2 ->
                when {
                    d1 == LAST_USED_KEY && d2 != LAST_USED_KEY -> -1
                    d2 == LAST_USED_KEY && d1 != LAST_USED_KEY -> 1
                    d1 == PINNED_KEY && d2 != PINNED_KEY -> -1
                    d2 == PINNED_KEY && d1 != PINNED_KEY -> 1
                    d1 == "other" && d2 != "other" && d2 != "" -> 1
                    d2 == "other" && d1 != "other" && d1 != "" -> -1
                    d1 == "" && d2 != "" -> 1
                    d2 == "" && d1 != "" -> -1
                    else -> d1.compareTo(d2)
                }
            }
            val byLang = sources.groupByTo(map) {
                when {
                    it.isUsedLast -> LAST_USED_KEY
                    Pin.Actual in it.pin -> PINNED_KEY
                    else -> LocaleHelper.canonicalizeLanguageCode(it.lang)
                }
            }
            return byLang.flatMap { (key, list) ->
                buildList(list.size + 1) {
                    add(SourceUiModel.Header(key))
                    list.forEach { source -> add(SourceUiModel.Item(source)) }
                }
            }
        }
    }
}
