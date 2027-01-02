package eu.kanade.tachiyomi.ui.browse.external

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import eu.kanade.domain.source.interactor.SourceLanguageMatcher
import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.GlobalSearchStateCard
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.extension.external.CloudStreamRuntimeShim
import eu.kanade.tachiyomi.extension.external.Cs3CatalogItem
import eu.kanade.tachiyomi.extension.external.Cs3EpisodeItem
import eu.kanade.tachiyomi.extension.external.Cs3LoadDetails
import eu.kanade.tachiyomi.extension.external.Cs3StreamLink
import eu.kanade.tachiyomi.extension.external.NuvioJsRuntime
import eu.kanade.tachiyomi.extension.external.StremioAddonClient
import eu.kanade.tachiyomi.extension.external.StremioManifest
import eu.kanade.tachiyomi.extension.external.StremioMetaDetail
import eu.kanade.tachiyomi.extension.external.StremioStreamItem
import eu.kanade.tachiyomi.extension.external.StremioVideoItem
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Capability taxonomy required by AD8-04 so non-searchable providers (stream resolvers,
 * subtitle-only providers, metadata-only providers) are NEVER misclassified as broken.
 */
enum class StreamingProviderCapability {
    CATALOG_SEARCHABLE,
    METADATA_ONLY,
    STREAM_RESOLVER_ONLY,
    SUBTITLES_ONLY,
    TORRENT_P2P,
}

data class StreamingProviderSummary(
    val id: String,
    val name: String,
    val format: String, // "Stremio" | "CloudStream" | "Nuvio JS"
    val language: String,
    val capabilities: Set<StreamingProviderCapability>,
    val stremioEntry: ExternalAddonEntry? = null,
    val stremioManifest: StremioManifest? = null,
    val plugin: InstalledExternalPlugin? = null,
) {
    val isSearchable: Boolean get() = StreamingProviderCapability.CATALOG_SEARCHABLE in capabilities
}

data class StreamingSearchHit(
    val providerId: String,
    val providerName: String,
    val format: String,
    val id: String,
    val name: String,
    val posterUrl: String,
    val mediaType: String,
    val description: String = "",
    val stremioManifest: StremioManifest? = null,
    val plugin: InstalledExternalPlugin? = null,
)

sealed interface StreamingProviderSearchResult {
    data object Loading : StreamingProviderSearchResult
    data class Success(val items: List<StreamingSearchHit>) : StreamingProviderSearchResult
    data class Error(val message: String) : StreamingProviderSearchResult
}

internal fun classifyStremioCapabilities(manifest: StremioManifest): Set<StreamingProviderCapability> {
    val caps = LinkedHashSet<StreamingProviderCapability>()
    val hasSearchCatalog = manifest.catalogs.any { it.supportsSearch } ||
        (manifest.catalogs.isNotEmpty() && manifest.supportsResource("catalog"))
    if (hasSearchCatalog) caps.add(StreamingProviderCapability.CATALOG_SEARCHABLE)
    if (manifest.supportsResource("meta")) caps.add(StreamingProviderCapability.METADATA_ONLY)
    if (manifest.supportsResource("stream")) caps.add(StreamingProviderCapability.STREAM_RESOLVER_ONLY)
    if (manifest.supportsResource("subtitles")) caps.add(StreamingProviderCapability.SUBTITLES_ONLY)
    if (manifest.name.contains("torrent", ignoreCase = true) ||
        manifest.id.contains("torrent", ignoreCase = true) ||
        manifest.description.contains("torrent", ignoreCase = true)
    ) {
        caps.add(StreamingProviderCapability.TORRENT_P2P)
    }
    return caps
}

internal fun classifyPluginCapabilities(plugin: InstalledExternalPlugin): Set<StreamingProviderCapability> {
    val caps = linkedSetOf(StreamingProviderCapability.STREAM_RESOLVER_ONLY)
    if (plugin.format == "CloudStream") {
        caps.add(StreamingProviderCapability.CATALOG_SEARCHABLE)
        caps.add(StreamingProviderCapability.METADATA_ONLY)
    } else if (plugin.format == "Nuvio JS") {
        val script = runCatching {
            val f = File(plugin.localPath)
            if (f.isFile) f.readText(Charsets.UTF_8) else ""
        }.getOrDefault("")
        if (script.contains("function search") || script.contains("search =") || script.contains("search:")) {
            caps.add(StreamingProviderCapability.CATALOG_SEARCHABLE)
        }
    }
    if (plugin.name.contains("torrent", ignoreCase = true)) {
        caps.add(StreamingProviderCapability.TORRENT_P2P)
    }
    return caps
}

class GlobalStreamingSearchViewModel(
    private val app: Context = Injekt.get<Application>(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
) : ViewModel() {

    private val stremioClient = StremioAddonClient()
    private val searchGen = AtomicLong(0L)
    private var searchJob: Job? = null
    private val detailGen = AtomicLong(0L)
    private var detailJob: Job? = null

    data class State(
        val query: String = "",
        val sourceFilter: SourceFilter = SourceFilter.All,
        val onlyShowHasResults: Boolean = false,
        val hasSearched: Boolean = false,
        val isOffline: Boolean = false,
        val totalInstalledProviders: Int = 0,
        val totalEnabledProviders: Int = 0,
        val pinnedProvidersCount: Int = 0,
        val nonSearchableProviders: List<StreamingProviderSummary> = emptyList(),
        val results: Map<StreamingProviderSummary, StreamingProviderSearchResult> = emptyMap(),
        val selectedHit: StreamingSearchHit? = null,
        val stremioMeta: StremioMetaDetail? = null,
        val cs3Details: Cs3LoadDetails? = null,
        val selectedEpisodeTitle: String? = null,
        val resolvedStreams: List<ResolvedPlayableStream> = emptyList(),
        val isLoadingDetails: Boolean = false,
        val detailMessage: String? = null,
    ) {
        val progress: Int get() = results.values.count { it !is StreamingProviderSearchResult.Loading }
        val total: Int get() = results.size
        val isSearching: Boolean get() = total > 0 && progress < total
        val failedCount: Int get() = results.values.count { it is StreamingProviderSearchResult.Error }
        val successWithResultsCount: Int get() = results.values.count { it is StreamingProviderSearchResult.Success && it.items.isNotEmpty() }
    }

    data class ResolvedPlayableStream(
        val providerLabel: String,
        val title: String,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val subtitles: List<String> = emptyList(),
        val unsupportedReason: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var cachedAllProviders: List<StreamingProviderSummary> = emptyList()

    init {
        refreshDiagnostics()
    }

    private fun isNetworkAvailable(): Boolean = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching true
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    fun refreshDiagnostics() {
        val addons = ExternalAddonsStore.list(app).filter { it.enabled && it.format == "Stremio" }
        val plugins = ExternalAddonsStore.listPlugins(app).filter { it.enabled }
        val totalInstalled = addons.size + plugins.size
        val disabled = sourcePreferences.disabledSourcesFor(SourceFilterCategory.STREAMING).get()
        val formats = sourcePreferences.streamingAllowedFormats.get()
        val langs = sourcePreferences.installedSourceLanguages(SourceFilterCategory.STREAMING).get()
        val pinned = sourcePreferences.pinnedSources.get()

        val enabledAddons = addons.filter {
            it.id !in disabled && "Stremio" in formats && SourceLanguageMatcher.matchesInstalledSource("all", langs)
        }
        val enabledPlugins = plugins.filter {
            it.id !in disabled && it.format in formats && SourceLanguageMatcher.matchesInstalledSource(it.language.ifBlank { "all" }, langs)
        }
        val pinnedCount = (enabledAddons.count { it.id in pinned } + enabledPlugins.count { it.id in pinned })
        _state.update {
            it.copy(
                totalInstalledProviders = totalInstalled,
                totalEnabledProviders = enabledAddons.size + enabledPlugins.size,
                pinnedProvidersCount = pinnedCount,
                isOffline = !isNetworkAvailable(),
            )
        }
    }

    fun updateQuery(q: String) {
        _state.update { it.copy(query = q) }
    }

    fun setSourceFilter(filter: SourceFilter) {
        _state.update { it.copy(sourceFilter = filter) }
        if (_state.value.query.isNotBlank()) search()
    }

    fun toggleOnlyHasResults() {
        _state.update { it.copy(onlyShowHasResults = !it.onlyShowHasResults) }
    }

    fun switchToAllAndSearch() {
        _state.update { it.copy(sourceFilter = SourceFilter.All) }
        if (_state.value.query.isNotBlank()) search()
    }

    fun search(overrideQuery: String? = null) {
        val q = (overrideQuery ?: _state.value.query).trim().replace(Regex("\\s+"), " ")
        if (overrideQuery != null) _state.update { it.copy(query = q) }
        if (q.isBlank()) return

        refreshDiagnostics()
        searchJob?.cancel()
        val gen = searchGen.incrementAndGet()
        val filterMode = _state.value.sourceFilter

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val disabled = sourcePreferences.disabledSourcesFor(SourceFilterCategory.STREAMING).get()
            val formats = sourcePreferences.streamingAllowedFormats.get()
            val langs = sourcePreferences.installedSourceLanguages(SourceFilterCategory.STREAMING).get()
            val pinned = sourcePreferences.pinnedSources.get()

            val addons = ExternalAddonsStore.list(app).filter {
                it.enabled && it.format == "Stremio" &&
                    it.id !in disabled && "Stremio" in formats &&
                    SourceLanguageMatcher.matchesInstalledSource("all", langs) &&
                    (filterMode != SourceFilter.PinnedOnly || it.id in pinned)
            }
            val plugins = ExternalAddonsStore.listPlugins(app).filter {
                it.enabled && it.id !in disabled && it.format in formats &&
                    SourceLanguageMatcher.matchesInstalledSource(it.language.ifBlank { "all" }, langs) &&
                    (filterMode != SourceFilter.PinnedOnly || it.id in pinned)
            }

            // Classify providers (fetch Stremio manifests in parallel with timeout)
            val semaphore = Semaphore(4)
            val summaries = supervisorScope {
                val stremioDeferred = addons.map { entry ->
                    async {
                        semaphore.withPermit {
                            val manifest = runCatching { withTimeout(12_000L) { stremioClient.fetchManifest(entry.url) } }.getOrNull()
                            val caps = if (manifest != null) {
                                classifyStremioCapabilities(manifest)
                            } else {
                                setOf(StreamingProviderCapability.CATALOG_SEARCHABLE)
                            }
                            StreamingProviderSummary(
                                id = entry.id,
                                name = manifest?.name?.ifBlank { entry.name } ?: entry.name,
                                format = "Stremio",
                                language = "all",
                                capabilities = caps,
                                stremioEntry = entry,
                                stremioManifest = manifest,
                            )
                        }
                    }
                }
                val pluginSummaries = plugins.map { pl ->
                    StreamingProviderSummary(
                        id = pl.id,
                        name = pl.name,
                        format = pl.format,
                        language = pl.language.ifBlank { "all" },
                        capabilities = classifyPluginCapabilities(pl),
                        plugin = pl,
                    )
                }
                stremioDeferred.awaitAll() + pluginSummaries
            }

            if (searchGen.get() != gen) return@launch
            cachedAllProviders = summaries

            val searchable = summaries.filter { it.isSearchable }
            val nonSearchable = summaries.filterNot { it.isSearchable }
            val initialMap = searchable.associateWith<StreamingProviderSummary, StreamingProviderSearchResult> {
                StreamingProviderSearchResult.Loading
            }
            _state.update {
                it.copy(
                    hasSearched = true,
                    nonSearchableProviders = nonSearchable,
                    results = initialMap,
                    selectedHit = null,
                    stremioMeta = null,
                    cs3Details = null,
                    resolvedStreams = emptyList(),
                    detailMessage = null,
                )
            }

            if (searchable.isEmpty()) return@launch
            supervisorScope {
                searchable.map { provider ->
                    async {
                        executeProviderSearch(gen, provider, q, semaphore)
                    }
                }.awaitAll()
            }
        }
    }

    fun retryProvider(provider: StreamingProviderSummary) {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        val gen = searchGen.get()
        _state.update { it.copy(results = it.results + (provider to StreamingProviderSearchResult.Loading)) }
        viewModelScope.launch(Dispatchers.IO) {
            executeProviderSearch(gen, provider, q, Semaphore(2))
        }
    }

    fun retryAllFailed() {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        val targets = _state.value.results.filterValues { it is StreamingProviderSearchResult.Error }.keys.toList()
        if (targets.isEmpty()) return
        val gen = searchGen.get()
        val sem = Semaphore(4)
        _state.update { cur ->
            cur.copy(results = cur.results.mapValues { (k, v) -> if (k in targets) StreamingProviderSearchResult.Loading else v })
        }
        viewModelScope.launch(Dispatchers.IO) {
            supervisorScope {
                targets.map { p -> async { executeProviderSearch(gen, p, q, sem) } }.awaitAll()
            }
        }
    }

    private suspend fun executeProviderSearch(
        gen: Long,
        provider: StreamingProviderSummary,
        q: String,
        semaphore: Semaphore,
    ) {
        val res = try {
            semaphore.withPermit {
                withTimeout(20_000L) {
                    when (provider.format) {
                        "Stremio" -> {
                            val entry = provider.stremioEntry ?: error("Addon Stremio indisponível")
                            val manifest = provider.stremioManifest ?: stremioClient.fetchManifest(entry.url)
                            val cat = manifest.catalogs.firstOrNull { it.supportsSearch } ?: manifest.catalogs.firstOrNull()
                                ?: return@withTimeout emptyList<StreamingSearchHit>()
                            stremioClient.fetchCatalog(manifest, cat.type, cat.id, search = q).map { m ->
                                StreamingSearchHit(
                                    providerId = provider.id,
                                    providerName = manifest.name.ifBlank { provider.name },
                                    format = "Stremio",
                                    id = m.id,
                                    name = m.name,
                                    posterUrl = m.poster,
                                    mediaType = m.type,
                                    description = m.description,
                                    stremioManifest = manifest,
                                )
                            }
                        }
                        "CloudStream" -> {
                            val pl = provider.plugin ?: error("Plugin CloudStream indisponível")
                            val prov = CloudStreamRuntimeShim.ensureCs3PluginLoaded(app, pl.localPath, pl.providerNames, pl.name)
                                ?: error("Não foi possível iniciar esta fonte.")
                            CloudStreamRuntimeShim.fetchMainPageOrSearch(prov, query = q, page = 1).map { item ->
                                StreamingSearchHit(
                                    providerId = provider.id,
                                    providerName = pl.name,
                                    format = "CloudStream",
                                    id = item.url,
                                    name = item.name,
                                    posterUrl = item.posterUrl,
                                    mediaType = item.type.ifBlank { "media" },
                                    plugin = pl,
                                )
                            }
                        }
                        else -> {
                            val pl = provider.plugin ?: error("Plugin Nuvio JS indisponível")
                            val script = File(pl.localPath).readText(Charsets.UTF_8)
                            NuvioJsRuntime(pl.id, context = app).use { rt ->
                                rt.loadPlugin(script)
                                val escaped = Json.encodeToString(q)
                                val raw = rt.evaluateAsync("(typeof search === 'function' ? search($escaped) : Promise.resolve([]))")
                                parseNuvioCatalog(raw).map { item ->
                                    StreamingSearchHit(
                                        providerId = provider.id,
                                        providerName = pl.name,
                                        format = "Nuvio JS",
                                        id = item.url,
                                        name = item.name,
                                        posterUrl = item.posterUrl,
                                        mediaType = item.type.ifBlank { "media" },
                                        plugin = pl,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) {
                if (searchGen.get() == gen) {
                    _state.update { it.copy(results = it.results + (provider to StreamingProviderSearchResult.Error("Tempo esgotado"))) }
                }
                return
            }
            throw e
        } catch (e: Throwable) {
            if (searchGen.get() == gen) {
                _state.update { it.copy(results = it.results + (provider to StreamingProviderSearchResult.Error(e.message ?: "Erro na pesquisa"))) }
            }
            return
        }
        if (searchGen.get() == gen) {
            _state.update { it.copy(results = it.results + (provider to StreamingProviderSearchResult.Success(res))) }
        }
    }

    fun openHit(hit: StreamingSearchHit) {
        detailJob?.cancel()
        val gen = detailGen.incrementAndGet()
        _state.update {
            it.copy(
                selectedHit = hit,
                stremioMeta = null,
                cs3Details = null,
                selectedEpisodeTitle = null,
                resolvedStreams = emptyList(),
                isLoadingDetails = true,
                detailMessage = null,
            )
        }
        detailJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                when (hit.format) {
                    "Stremio" -> {
                        val m = hit.stremioManifest ?: error("Manifesto ausente")
                        val meta = stremioClient.fetchMeta(m, hit.mediaType, hit.id)
                        if (detailGen.get() != gen) return@launch
                        _state.update { it.copy(stremioMeta = meta, isLoadingDetails = false) }
                        if (meta.videos.isEmpty()) {
                            resolveStreamsForStremio(m, meta.type, meta.id, meta.name)
                        }
                    }
                    "CloudStream" -> {
                        val pl = hit.plugin ?: error("Plugin ausente")
                        val prov = CloudStreamRuntimeShim.ensureCs3PluginLoaded(app, pl.localPath, pl.providerNames, pl.name)
                            ?: error("Não foi possível iniciar esta fonte.")
                        val det = CloudStreamRuntimeShim.loadDetails(prov, hit.id)
                        if (detailGen.get() != gen) return@launch
                        _state.update { it.copy(cs3Details = det, isLoadingDetails = false) }
                    }
                    else -> {
                        val pl = hit.plugin ?: error("Plugin ausente")
                        val det = Cs3LoadDetails(
                            name = hit.name,
                            url = hit.id,
                            posterUrl = hit.posterUrl,
                            episodes = listOf(Cs3EpisodeItem(hit.name, hit.id, null, 1)),
                        )
                        if (detailGen.get() != gen) return@launch
                        _state.update { it.copy(cs3Details = det, isLoadingDetails = false) }
                        resolveStreamsForPlugin(pl, hit.id, hit.name)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (detailGen.get() != gen) return@launch
                _state.update { it.copy(isLoadingDetails = false, detailMessage = e.message ?: "Erro ao carregar detalhes.") }
            }
        }
    }

    fun closeHit() {
        detailJob?.cancel()
        detailGen.incrementAndGet()
        _state.update {
            it.copy(
                selectedHit = null,
                stremioMeta = null,
                cs3Details = null,
                selectedEpisodeTitle = null,
                resolvedStreams = emptyList(),
                detailMessage = null,
            )
        }
    }

    fun resolveStreamsForStremio(manifest: StremioManifest, type: String, videoId: String, epTitle: String) {
        _state.update { it.copy(selectedEpisodeTitle = epTitle, isLoadingDetails = true, resolvedStreams = emptyList(), detailMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val resolvers = cachedAllProviders.filter {
                it.format == "Stremio" &&
                    StreamingProviderCapability.STREAM_RESOLVER_ONLY in it.capabilities &&
                    it.stremioManifest != null
            }.ifEmpty {
                listOf(
                    StreamingProviderSummary(
                        id = manifest.id,
                        name = manifest.name,
                        format = "Stremio",
                        language = "all",
                        capabilities = setOf(StreamingProviderCapability.STREAM_RESOLVER_ONLY),
                        stremioManifest = manifest,
                    ),
                )
            }
            val collected = supervisorScope {
                resolvers.map { prov ->
                    async {
                        val rm = prov.stremioManifest ?: return@async emptyList()
                        runCatching {
                            withTimeout(12_000L) {
                                stremioClient.fetchStreams(rm, type, videoId).map { s ->
                                    ResolvedPlayableStream(
                                        providerLabel = rm.name,
                                        title = s.title,
                                        url = s.url,
                                        headers = s.headers,
                                        unsupportedReason = s.unsupportedReason,
                                    )
                                }
                            }
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll().flatten()
            }
            _state.update {
                it.copy(
                    isLoadingDetails = false,
                    resolvedStreams = collected,
                    detailMessage = if (collected.isEmpty()) "Nenhum stream encontrado para $epTitle." else null,
                )
            }
        }
    }

    fun resolveStreamsForPlugin(plugin: InstalledExternalPlugin, data: String, epTitle: String) {
        _state.update { it.copy(selectedEpisodeTitle = epTitle, isLoadingDetails = true, resolvedStreams = emptyList(), detailMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val links: List<Cs3StreamLink> = if (plugin.format == "CloudStream") {
                    val prov = CloudStreamRuntimeShim.ensureCs3PluginLoaded(app, plugin.localPath, plugin.providerNames, plugin.name)
                        ?: error("Não foi possível iniciar esta fonte.")
                    CloudStreamRuntimeShim.loadLinks(prov, data)
                } else {
                    val script = File(plugin.localPath).readText(Charsets.UTF_8)
                    NuvioJsRuntime(plugin.id, context = app).use { rt ->
                        rt.loadPlugin(script)
                        val arg = Json.encodeToString(data)
                        val raw = rt.evaluateAsync("(typeof getStreams === 'function' ? getStreams($arg) : Promise.resolve([]))")
                        parseNuvioStreams(raw)
                    }
                }
                links.map { l ->
                    val hdrs = buildMap {
                        putAll(l.headers)
                        if (l.referer.isNotBlank() && keys.none { it.equals("referer", ignoreCase = true) }) {
                            put("Referer", l.referer)
                        }
                    }
                    ResolvedPlayableStream(
                        providerLabel = plugin.name,
                        title = "${l.name} (${l.source})",
                        url = l.url,
                        headers = hdrs,
                        subtitles = l.subtitles.map { it.second },
                    )
                }
            }
            res.onSuccess { list ->
                _state.update {
                    it.copy(
                        isLoadingDetails = false,
                        resolvedStreams = list,
                        detailMessage = if (list.isEmpty()) "Nenhum stream retornado para $epTitle." else null,
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(isLoadingDetails = false, detailMessage = err.message ?: "Erro ao resolver streams.") }
            }
        }
    }
}

class GlobalStreamingSearchScreen(
    val initialQuery: String = "",
    private val onOpenAddonsStore: (() -> Unit)? = null,
) : Screen() {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val vm = viewModel<GlobalStreamingSearchViewModel>()
        val state by vm.state.collectAsState()
        val listState = rememberLazyListState()
        var initRan by remember { mutableStateOf(false) }
        if (!initRan && initialQuery.isNotBlank()) {
            initRan = true
            vm.search(initialQuery)
        }

        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    if (state.selectedHit != null) vm.closeHit() else navigator.pop()
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Voltar")
                            }
                        },
                        title = {
                            if (state.selectedHit != null) {
                                Text(
                                    state.selectedHit!!.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                OutlinedTextField(
                                    value = state.query,
                                    onValueChange = vm::updateQuery,
                                    singleLine = true,
                                    placeholder = { Text("Buscar em Streaming...") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        },
                        actions = {
                            if (state.selectedHit == null) {
                                TextButton(onClick = { vm.search() }) { Text("Buscar") }
                            }
                        },
                    )
                    if (state.isSearching && state.selectedHit == null) {
                        LinearProgressIndicator(
                            progress = { state.progress.toFloat() / state.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (state.selectedHit == null) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = state.sourceFilter == SourceFilter.PinnedOnly,
                                onClick = { vm.setSourceFilter(SourceFilter.PinnedOnly) },
                                leadingIcon = { Icon(Icons.Outlined.PushPin, null, Modifier.size(16.dp)) },
                                label = { Text("Fixado") },
                            )
                            FilterChip(
                                selected = state.sourceFilter == SourceFilter.All,
                                onClick = { vm.setSourceFilter(SourceFilter.All) },
                                leadingIcon = { Icon(Icons.Outlined.DoneAll, null, Modifier.size(16.dp)) },
                                label = { Text("Todas") },
                            )
                            FilterChip(
                                selected = state.onlyShowHasResults,
                                onClick = vm::toggleOnlyHasResults,
                                leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(16.dp)) },
                                label = { Text("Há resultados") },
                            )
                        }
                    }
                    HorizontalDivider()
                }
            },
        ) { paddingValues ->
            val hit = state.selectedHit
            if (hit != null) {
                StreamingHitDetailPane(
                    state = state,
                    hit = hit,
                    contentPadding = paddingValues,
                    onSelectStremioEp = { manifest, type, vid, title ->
                        vm.resolveStreamsForStremio(manifest, type, vid, title)
                    },
                    onSelectPluginEp = { plugin, data, title ->
                        vm.resolveStreamsForPlugin(plugin, data, title)
                    },
                    onPlay = { stream ->
                        if (stream.url.isNotBlank()) {
                            context.startActivity(
                                ExternalStreamPlayerActivity.newIntent(
                                    context = context,
                                    url = stream.url,
                                    title = ExternalStreamPlayerPolicy.dedupePlayerTitle(hit.name, stream.title),
                                    headers = stream.headers,
                                    subtitles = stream.subtitles,
                                    coverUrl = hit.posterUrl,
                                ),
                            )
                        }
                    },
                )
                return@Scaffold
            }

            val showOffline = state.isOffline && state.results.isEmpty()
            val showNoneInstalled = !showOffline && state.totalInstalledProviders == 0
            val showNoneEnabled = !showOffline && !showNoneInstalled && state.totalEnabledProviders == 0
            val showNonePinned = !showOffline && !showNoneInstalled && !showNoneEnabled &&
                state.sourceFilter == SourceFilter.PinnedOnly && state.pinnedProvidersCount == 0 && state.results.isEmpty()
            val showAllFailed = state.hasSearched && !state.isSearching && state.total > 0 && state.failedCount == state.total
            val showNoResults = state.hasSearched && !state.isSearching && state.total > 0 &&
                state.failedCount == 0 && state.successWithResultsCount == 0

            when {
                showOffline -> GlobalSearchStateCard(
                    contentPadding = paddingValues,
                    icon = Icons.Outlined.CloudOff,
                    title = "Sem conexão com a internet.",
                    message = "Verifique sua conexão e tente novamente.",
                    primaryLabel = "Tentar novamente",
                    onPrimary = { vm.search() },
                )
                showNoneInstalled -> GlobalSearchStateCard(
                    contentPadding = paddingValues,
                    icon = Icons.Outlined.Extension,
                    title = "Nenhum addon ou plugin instalado.",
                    message = "Adicione addons Stremio ou plugins Nuvio JS / CloudStream para pesquisar em Streaming.",
                    primaryLabel = "Abrir Extensões",
                    onPrimary = {
                        navigator.pop()
                        onOpenAddonsStore?.invoke()
                    },
                )
                showNoneEnabled -> GlobalSearchStateCard(
                    contentPadding = paddingValues,
                    icon = Icons.Outlined.FilterList,
                    title = "Nenhuma fonte habilitada com os filtros atuais.",
                    message = "Ajuste os formatos, idiomas ou visibilidade nos filtros de Streaming.",
                )
                showNonePinned -> GlobalSearchStateCard(
                    contentPadding = paddingValues,
                    icon = Icons.Outlined.PushPin,
                    title = "Nenhuma fonte fixada em Streaming.",
                    message = "Altere para Todas para pesquisar em todos os addons e plugins pesquisáveis.",
                    primaryLabel = "Pesquisar em Todas",
                    onPrimary = vm::switchToAllAndSearch,
                )
                showNoResults -> GlobalSearchStateCard(
                    contentPadding = paddingValues,
                    icon = Icons.Outlined.SearchOff,
                    title = "Nenhum resultado encontrado.",
                    message = "Pesquisado em ${state.total} provedor(es) compatíveis com pesquisa.",
                    primaryLabel = "Tentar novamente",
                    onPrimary = { vm.search() },
                )
                else -> {
                    val visibleEntries = state.results.entries.filter { (_, r) ->
                        !state.onlyShowHasResults || (r is StreamingProviderSearchResult.Success && r.items.isNotEmpty())
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            top = paddingValues.calculateTopPadding() + 8.dp,
                            bottom = paddingValues.calculateBottomPadding() + 24.dp,
                            start = 12.dp,
                            end = 12.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (state.isSearching) {
                            item("st_searching") {
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Text("Pesquisando provedores (${state.progress}/${state.total})...", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        if (showAllFailed) {
                            item("st_all_failed") {
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                        Text("Todos os ${state.total} provedor(es) falharam.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                        TextButton(onClick = vm::retryAllFailed) { Text("Tentar novamente") }
                                    }
                                }
                            }
                        } else if (state.failedCount > 0 && state.successWithResultsCount > 0) {
                            item("st_partial") {
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Outlined.ErrorOutline, null)
                                        Text("${state.failedCount} de ${state.total} provedor(es) falharam.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                        TextButton(onClick = vm::retryAllFailed) { Text("Repetir falhas") }
                                    }
                                }
                            }
                        }
                        if (state.nonSearchableProviders.isNotEmpty()) {
                            item("st_non_searchable") {
                                Text(
                                    "Provedores auxiliares (usados na resolução de streams/legendas): " +
                                        state.nonSearchableProviders.joinToString(", ") { it.name },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                            }
                        }
                        items(visibleEntries, key = { it.key.id }) { (provider, result) ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "${provider.name} · ${provider.format}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                                when (result) {
                                    StreamingProviderSearchResult.Loading -> CircularProgressIndicator(Modifier.padding(8.dp).size(18.dp), strokeWidth = 2.dp)
                                    is StreamingProviderSearchResult.Error -> {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.fillMaxWidth().clickable { vm.retryProvider(provider) },
                                        ) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(result.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                                TextButton(onClick = { vm.retryProvider(provider) }) { Text("Repetir") }
                                            }
                                        }
                                    }
                                    is StreamingProviderSearchResult.Success -> {
                                        if (result.items.isEmpty()) {
                                            Text("Sem resultados neste provedor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        } else {
                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                items(result.items, key = { "${it.providerId}:${it.id}" }) { item ->
                                                    Surface(
                                                        shape = RoundedCornerShape(12.dp),
                                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                        modifier = Modifier.width(124.dp).clickable {
                                                            navigator.push(
                                                                StreamingDetailScreen(
                                                                    sourceFormat = item.format,
                                                                    providerId = item.providerId,
                                                                    providerName = item.providerName,
                                                                    providerUrl = item.stremioManifest?.manifestUrl.orEmpty(),
                                                                    metaType = item.mediaType,
                                                                    itemId = item.id,
                                                                    initialTitle = item.name,
                                                                    initialPoster = item.posterUrl,
                                                                ),
                                                            )
                                                        },
                                                    ) {
                                                        Column {
                                                            if (item.posterUrl.isNotBlank()) {
                                                                val ctx = LocalContext.current
                                                                val req = remember(item.posterUrl, item.id) {
                                                                    val ref = runCatching {
                                                                        val u = java.net.URI(item.id)
                                                                        if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else null
                                                                    }.getOrNull()
                                                                    ImageRequest.Builder(ctx)
                                                                        .data(item.posterUrl)
                                                                        .apply {
                                                                            if (!ref.isNullOrBlank()) {
                                                                                httpHeaders(NetworkHeaders.Builder().set("Referer", ref).build())
                                                                            }
                                                                        }
                                                                        .build()
                                                                }
                                                                AsyncImage(
                                                                    model = req,
                                                                    contentDescription = item.name,
                                                                    contentScale = ContentScale.Crop,
                                                                    modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                                                                )
                                                            } else {
                                                                Spacer(Modifier.height(90.dp))
                                                            }
                                                            Text(
                                                                item.name,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                fontWeight = FontWeight.Medium,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(8.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingHitDetailPane(
    state: GlobalStreamingSearchViewModel.State,
    hit: StreamingSearchHit,
    contentPadding: PaddingValues,
    onSelectStremioEp: (StremioManifest, String, String, String) -> Unit,
    onSelectPluginEp: (InstalledExternalPlugin, String, String) -> Unit,
    onPlay: (GlobalStreamingSearchViewModel.ResolvedPlayableStream) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
            start = 16.dp,
            end = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("hdr") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (hit.posterUrl.isNotBlank()) {
                    val ctx = LocalContext.current
                    val req = remember(hit.posterUrl, hit.id) {
                        val ref = runCatching {
                            val u = java.net.URI(hit.id)
                            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else null
                        }.getOrNull()
                        ImageRequest.Builder(ctx)
                            .data(hit.posterUrl)
                            .apply {
                                if (!ref.isNullOrBlank()) {
                                    httpHeaders(NetworkHeaders.Builder().set("Referer", ref).build())
                                }
                            }
                            .build()
                    }
                    AsyncImage(
                        model = req,
                        contentDescription = hit.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(width = 86.dp, height = 124.dp).clip(RoundedCornerShape(10.dp)),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(hit.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("${hit.providerName} · ${hit.format}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val desc = state.stremioMeta?.description?.ifBlank { hit.description } ?: state.cs3Details?.plot ?: hit.description
                    if (desc.isNotBlank()) {
                        Text(desc, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (state.isLoadingDetails) {
            item("loading") { CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp) }
        }
        state.detailMessage?.let { msg ->
            item("msg") { Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (state.resolvedStreams.isNotEmpty()) {
            item("streams_hdr") {
                Text("Fontes de reprodução (${state.resolvedStreams.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            items(state.resolvedStreams) { s ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = s.url.isNotBlank()) { onPlay(s) },
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${s.providerLabel} — ${s.title}", fontWeight = FontWeight.Medium)
                        Text(
                            if (s.url.isNotBlank()) "Tocar stream" else (s.unsupportedReason ?: "Indisponível sem Debrid/P2P"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        state.stremioMeta?.let { meta ->
            if (meta.videos.isNotEmpty()) {
                item("eps_hdr") { Text("Episódios (${meta.videos.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                itemsIndexed(meta.videos, key = { idx, v -> "gs_stremio_vid_${idx}_${v.id}" }) { _, v: StremioVideoItem ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().clickable {
                            hit.stremioManifest?.let { onSelectStremioEp(it, meta.type, v.id, v.title) }
                        },
                    ) {
                        Text(
                            buildString {
                                if (v.season != null && v.episode != null) append("T${v.season}E${v.episode} · ")
                                append(v.title)
                            },
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }
        state.cs3Details?.let { det ->
            if (det.episodes.isNotEmpty()) {
                item("cs3_eps_hdr") { Text("Episódios (${det.episodes.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                itemsIndexed(det.episodes, key = { idx, ep -> "gs_cs3_ep_${idx}_${ep.data}" }) { _, ep ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().clickable {
                            hit.plugin?.let { onSelectPluginEp(it, ep.data, ep.name) }
                        },
                    ) {
                        Text(ep.name, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}
