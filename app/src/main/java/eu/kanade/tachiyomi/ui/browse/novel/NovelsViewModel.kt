package eu.kanade.tachiyomi.ui.browse.novel

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.extension.novel.model.NovelExtension
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.domain.extension.model.RepoFilterOption
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class NovelsViewModel(
    private val manager: NovelExtensionManager = Injekt.get(),
    private val preferences: SourcePreferences = Injekt.get(),
    private val appContext: Context = Injekt.get<Application>(),
) : ViewModel() {

    private val _searchQuery = MutableStateFlow<String?>(null)
    val searchQuery = _searchQuery.asStateFlow()

    private val selectedRepoUrlState = MutableStateFlow<String?>(null)
    private val groupByRepoState = MutableStateFlow(false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val installedIndexedFlow = manager.installedExtensions.map { list ->
                list.map {
                    it to SourceSearchMatcher.buildNormalizedBlob(
                        it.plugin.name,
                        it.plugin.id,
                    )
                }
            }
            val availableIndexedFlow = manager.availableExtensions.map { list ->
                list.map {
                    it to SourceSearchMatcher.buildNormalizedBlob(
                        it.plugin.name,
                        it.plugin.id,
                    )
                }
            }
            val filterOptionsFlow = combine(selectedRepoUrlState, groupByRepoState) { repoUrl, groupByRepo ->
                repoUrl to groupByRepo
            }
            val baseFlow = combine(
                _searchQuery.map { SourceSearchMatcher.splitTerms(it) },
                installedIndexedFlow,
                availableIndexedFlow,
                preferences.enabledNovelLanguages.changes(),
                filterOptionsFlow,
            ) { terms, installedIndexed, availableIndexed, enabledLanguages, (selectedRepoUrl, groupByRepo) ->
                val repoOptions = collectNovelRepoOptions(
                    installed = installedIndexed.map { it.first },
                    available = availableIndexed.map { it.first },
                )
                val effectiveSelectedRepo = selectedRepoUrl?.takeIf { url ->
                    repoOptions.any { it.indexUrl == url }
                }

                val filteredInstalled = installedIndexed.mapNotNull { (ext, blob) ->
                    val repoMatches = effectiveSelectedRepo == null ||
                        ext.plugin.repoUrl == effectiveSelectedRepo ||
                        ext.updateRepoUrl == effectiveSelectedRepo
                    ext.takeIf { repoMatches && SourceSearchMatcher.matchesPreNormalized(blob, terms) }
                }
                val filteredAvailable = availableIndexed.mapNotNull { (ext, blob) ->
                    val repoMatches = effectiveSelectedRepo == null || ext.plugin.repoUrl == effectiveSelectedRepo
                    ext.takeIf {
                        repoMatches &&
                            SourceSearchMatcher.matchesPreNormalized(blob, terms) &&
                            matchesLanguage(ext.plugin.lang, enabledLanguages)
                    }
                }
                val updates = filteredInstalled.filter { it.hasUpdate }
                val nonUpdates = filteredInstalled.filter { !it.hasUpdate }
                val availableSections = buildNovelAvailableSections(
                    available = filteredAvailable,
                    groupByRepo = groupByRepo,
                    langDisplayName = { rawLang ->
                        val code = LocaleHelper.mapNovelLangToCode(rawLang)
                        if (code.isNotBlank()) {
                            LocaleHelper.getSourceDisplayName(code, appContext)
                        } else {
                            rawLang
                        }
                    },
                )
                State(
                    isLoading = false,
                    isEmpty = filteredInstalled.isEmpty() && filteredAvailable.isEmpty(),
                    updates = updates,
                    installed = nonUpdates,
                    available = filteredAvailable,
                    availableSections = availableSections,
                    availableRepos = repoOptions,
                    selectedRepoUrl = effectiveSelectedRepo,
                    groupByRepo = groupByRepo,
                )
            }
            combine(baseFlow, manager.isRefreshing, manager.lastSyncError) { base, isRefreshing, syncError ->
                base.copy(isRefreshing = isRefreshing, syncError = syncError)
            }
                .flowOn(Dispatchers.Default)
                .collectLatest { newState ->
                    _state.value = newState
                }
        }
    }

    private fun matchesLanguage(pluginLang: String, enabledLanguages: Set<String>): Boolean {
        if (enabledLanguages.isEmpty()) return false

        val pluginCode = LocaleHelper.mapNovelLangToCode(pluginLang)
        val normalizedRaw = pluginLang.trim().removePrefix("\u200e").removePrefix("\u200f")

        return enabledLanguages.any { enabled ->
            val enabledCode = LocaleHelper.mapNovelLangToCode(enabled)
            enabledCode == pluginCode ||
                (pluginCode.startsWith("pt") && enabledCode.startsWith("pt")) ||
                (pluginCode.startsWith("zh") && enabledCode.startsWith("zh")) ||
                enabled.equals(pluginCode, ignoreCase = true) ||
                enabled.equals(normalizedRaw, ignoreCase = true) ||
                (pluginCode == "all" && (enabled == "all" || enabled.equals("multi", ignoreCase = true)))
        }
    }

    fun search(query: String?) {
        _searchQuery.value = query
    }

    fun selectRepo(indexUrl: String?) {
        selectedRepoUrlState.update { current ->
            if (indexUrl != null && current == indexUrl) null else indexUrl
        }
    }

    fun toggleGroupByRepo() {
        groupByRepoState.update { !it }
    }

    fun refresh() {
        manager.refreshAvailablePlugins()
    }

    private val _batchProgress = MutableStateFlow<eu.kanade.presentation.browse.components.BatchInstallProgress?>(null)
    val batchProgress: StateFlow<eu.kanade.presentation.browse.components.BatchInstallProgress?> = _batchProgress.asStateFlow()

    private val _batchSummary = MutableStateFlow<eu.kanade.presentation.browse.components.BatchInstallSummary?>(null)
    val batchSummary: StateFlow<eu.kanade.presentation.browse.components.BatchInstallSummary?> = _batchSummary.asStateFlow()

    private var batchInstallJob: kotlinx.coroutines.Job? = null

    fun installAllVisibleExtensions(concurrencyLimit: Int) {
        if (batchInstallJob?.isActive == true) return
        val targets = state.value.available.distinctBy { it.plugin.id }
        if (targets.isEmpty()) return
        val total = targets.size
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val failed = java.util.concurrent.atomic.AtomicInteger(0)
        _batchSummary.value = null
        _batchProgress.value = eu.kanade.presentation.browse.components.BatchInstallProgress(total, 0, 0, "")
        batchInstallJob = viewModelScope.launch(Dispatchers.IO) {
            val semaphore = kotlinx.coroutines.sync.Semaphore(concurrencyLimit.coerceIn(1, 3))
            try {
                kotlinx.coroutines.coroutineScope {
                    targets.map { ext ->
                        async {
                            semaphore.acquire()
                            try {
                                _batchProgress.update { p -> p?.copy(currentName = ext.plugin.name) }
                                val ok = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                                    manager.installPlugin(ext.plugin) { success ->
                                        if (cont.isActive) cont.resume(success) {}
                                    }
                                }
                                if (ok) completed.incrementAndGet() else failed.incrementAndGet()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                failed.incrementAndGet()
                            } finally {
                                _batchProgress.value = eu.kanade.presentation.browse.components.BatchInstallProgress(
                                    total = total,
                                    completed = completed.get(),
                                    failed = failed.get(),
                                    currentName = ext.plugin.name,
                                )
                                semaphore.release()
                            }
                        }
                    }.forEach { it.await() }
                }
                _batchSummary.value = eu.kanade.presentation.browse.components.BatchInstallSummary(
                    installed = completed.get(),
                    failed = failed.get(),
                )
            } finally {
                _batchProgress.value = null
            }
        }
    }

    fun cancelBatchInstall() {
        batchInstallJob?.cancel()
        batchInstallJob = null
        _batchProgress.value = null
    }

    fun dismissBatchSummary() {
        _batchSummary.value = null
    }

    fun installExtension(plugin: NovelPlugin) {
        manager.installPlugin(plugin) {
            // Callback when install finishes
        }
    }

    fun updateExtension(extension: NovelExtension.Installed) {
        manager.updatePlugin(extension) {
            // Callback when update finishes
        }
    }

    fun uninstallExtension(pluginId: String) {
        manager.uninstallPlugin(pluginId)
    }

    fun dismissSyncError() {
        manager.clearSyncError()
    }

    data class State(
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val isEmpty: Boolean = true,
        val updates: List<NovelExtension.Installed> = emptyList(),
        val installed: List<NovelExtension.Installed> = emptyList(),
        val available: List<NovelExtension.Available> = emptyList(),
        val availableSections: List<Pair<String, List<NovelExtension.Available>>> = emptyList(),
        val availableRepos: List<RepoFilterOption> = emptyList(),
        val selectedRepoUrl: String? = null,
        val groupByRepo: Boolean = false,
        val syncError: String? = null,
    )
}

internal fun collectNovelRepoOptions(
    installed: List<NovelExtension.Installed>,
    available: List<NovelExtension.Available>,
): List<RepoFilterOption> {
    val seen = LinkedHashMap<String, RepoFilterOption>()
    val allPlugins = installed.map { it.plugin } + available.map { it.plugin }
    for (plugin in allPlugins) {
        val url = plugin.repoUrl?.takeIf { it.isNotBlank() } ?: continue
        val label = plugin.resolvedRepoName?.takeIf { it.isNotBlank() } ?: url
        seen.putIfAbsent(url, RepoFilterOption(indexUrl = url, displayName = label))
    }
    return seen.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
}

internal fun buildNovelAvailableSections(
    available: List<NovelExtension.Available>,
    groupByRepo: Boolean,
    langDisplayName: (String) -> String,
): List<Pair<String, List<NovelExtension.Available>>> {
    if (available.isEmpty()) return emptyList()
    return if (groupByRepo) {
        available
            .groupBy {
                val repoLabel = it.plugin.resolvedRepoName.orEmpty()
                val langCode = LocaleHelper.mapNovelLangToCode(it.plugin.lang).ifBlank { it.plugin.lang }
                repoLabel to langCode
            }
            .entries
            .sortedWith(
                compareBy<Map.Entry<Pair<String, String>, List<NovelExtension.Available>>, String>(
                    String.CASE_INSENSITIVE_ORDER,
                ) {
                    it.key.first
                }.thenBy(LocaleHelper.comparator) { it.key.second },
            )
            .map { (key, list) ->
                val (repoLabel, langCode) = key
                val langLabel = langDisplayName(langCode).ifBlank { langCode }
                val header = when {
                    repoLabel.isNotBlank() && langLabel.isNotBlank() -> "$repoLabel · $langLabel"
                    repoLabel.isNotBlank() -> repoLabel
                    else -> langLabel
                }
                header to list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.plugin.name })
            }
    } else {
        available
            .groupBy { LocaleHelper.mapNovelLangToCode(it.plugin.lang).ifBlank { it.plugin.lang } }
            .toSortedMap(LocaleHelper.comparator)
            .map { (langCode, list) ->
                langDisplayName(langCode).ifBlank { langCode } to
                    list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.plugin.name })
            }
    }
}
