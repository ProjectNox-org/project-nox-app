package eu.kanade.tachiyomi.ui.browse.extension

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.viewmodel.StateViewModel
import mihon.domain.extension.model.RepoFilterOption
import tachiyomi.core.common.util.lang.launchIO
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.seconds

class ExtensionsViewModel(
    preferences: SourcePreferences = Injekt.get(),
    basePreferences: BasePreferences = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
    private val getExtensions: GetExtensionsByType = Injekt.get(),
) : StateViewModel<ExtensionsViewModel.State>(State()) {

    private val currentDownloads = MutableStateFlow<Map<String, InstallStep>>(hashMapOf())
    private val catalogLoadStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val _searchQuery = MutableStateFlow<String?>(null)
    val searchQuery: StateFlow<String?> = _searchQuery.asStateFlow()

    init {
        val context = Injekt.get<Application>()

        viewModelScope.launchIO {
            combine(
                _searchQuery.map { SourceSearchMatcher.splitTerms(it) },
                currentDownloads,
                getExtensions.subscribe().map { (_updates, _installed, _available, _untrusted) ->
                    ExtensionSearchHelper.indexTuple(_updates, _installed, _available, _untrusted)
                },
                state.map { it.selectedRepoUrl to it.groupByRepo }.distinctUntilChanged(),
            ) { terms, downloads, indexed, (selectedRepoUrl, groupByRepo) ->
                ExtensionSearchHelper.buildGroupedItemsWithRepos(
                    context = context,
                    indexed = indexed,
                    terms = terms,
                    downloads = downloads,
                    selectedRepoUrl = selectedRepoUrl,
                    groupByRepo = groupByRepo,
                )
            }
                .flowOn(Dispatchers.Default)
                .collectLatest { grouped ->
                    mutableState.update { state ->
                        state.copy(
                            isLoading = false,
                            items = grouped.items,
                            updates = grouped.updatesCount,
                            availableRepos = grouped.availableRepos,
                            selectedRepoUrl = grouped.effectiveSelectedRepoUrl,
                        )
                    }
                }
        }

        basePreferences.extensionInstaller.changes()
            .onEach { mutableState.update { state -> state.copy(installer = it) } }
            .launchIn(viewModelScope)
    }

    fun ensureCatalogLoaded() {
        if (catalogLoadStarted.compareAndSet(false, true)) {
            findAvailableExtensions()
        }
    }

    fun searchQueryPredicate(query: String): (Extension) -> Boolean {
        val terms = SourceSearchMatcher.splitTerms(query)
        if (terms.isEmpty()) return { true }
        return { extension ->
            ExtensionSearchHelper.matches(extension, ExtensionSearchHelper.buildKey(extension), terms)
        }
    }

    fun search(query: String?) {
        _searchQuery.value = query
        mutableState.update {
            it.copy(searchQuery = query)
        }
    }

    fun selectRepo(indexUrl: String?) {
        mutableState.update { current ->
            val next = if (indexUrl != null && current.selectedRepoUrl == indexUrl) null else indexUrl
            current.copy(selectedRepoUrl = next)
        }
    }

    fun toggleGroupByRepo() {
        mutableState.update { it.copy(groupByRepo = !it.groupByRepo) }
    }

    fun updateAllExtensions() {
        viewModelScope.launchIO {
            state.value.items.values.flatten()
                .map { it.extension }
                .filterIsInstance<Extension.Installed>()
                .filter { it.hasUpdate }
                .forEach(::updateExtension)
        }
    }

    fun installExtension(extension: Extension.Available) {
        viewModelScope.launchIO {
            extensionManager.installExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun updateExtension(extension: Extension.Installed) {
        viewModelScope.launchIO {
            extensionManager.updateExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun cancelInstallUpdateExtension(extension: Extension) {
        extensionManager.cancelInstallUpdateExtension(extension)
        removeDownloadState(extension)
    }

    private fun addDownloadState(extension: Extension, installStep: InstallStep) {
        val key = ExtensionSearchHelper.downloadStateKey(extension)
        currentDownloads.update { it + Pair(key, installStep) }
    }

    private fun removeDownloadState(extension: Extension) {
        val key = ExtensionSearchHelper.downloadStateKey(extension)
        currentDownloads.update { it - key }
    }

    private suspend fun Flow<InstallStep>.collectToInstallUpdate(extension: Extension) =
        this
            .onEach { installStep -> addDownloadState(extension, installStep) }
            .takeWhile { installStep -> installStep != InstallStep.Installed }
            .onCompletion { removeDownloadState(extension) }
            .collect()

    fun uninstallExtension(extension: Extension) {
        extensionManager.uninstallExtension(extension)
    }

    fun findAvailableExtensions() {
        catalogLoadStarted.set(true)
        viewModelScope.launchIO {
            mutableState.update { it.copy(isRefreshing = true) }

            extensionManager.findAvailableExtensions()

            // Fake slower refresh so it doesn't seem like it's not doing anything
            delay(1.seconds)

            mutableState.update { it.copy(isRefreshing = false) }
        }
    }

    fun trustExtension(extension: Extension.Untrusted) {
        viewModelScope.launch {
            extensionManager.trust(extension)
        }
    }

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val items: ItemGroups = mutableMapOf(),
        val updates: Int = 0,
        val installer: BasePreferences.ExtensionInstaller? = null,
        val searchQuery: String? = null,
        val availableRepos: List<RepoFilterOption> = emptyList(),
        val selectedRepoUrl: String? = null,
        val groupByRepo: Boolean = false,
    ) {
        val isEmpty = items.isEmpty()
    }
}

typealias ItemGroups = Map<ExtensionUiModel.Header, List<ExtensionUiModel.Item>>

object ExtensionUiModel {
    sealed interface Header {
        data class Resource(val textRes: StringResource) : Header
        data class Text(val text: String) : Header
    }

    data class Item(
        val extension: Extension,
        val installStep: InstallStep,
    )
}
