package eu.kanade.tachiyomi.extension.novel

import android.app.Application
import eu.kanade.tachiyomi.extension.novel.model.NovelExtension
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.data.extension.model.NetworkNovelCatalog
import mihon.data.extension.service.NovelCatalogParser
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.displayRepoName
import mihon.domain.extension.repository.ExtensionStoreRepository
import okio.buffer
import okio.sink
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.CancellationException

class NovelExtensionManager(
    private val app: Application = Injekt.get(),
    private val network: NetworkHelper = Injekt.get(),
    private val extensionStoreRepository: ExtensionStoreRepository = Injekt.get(),
    private val json: Json = Injekt.get(),
    private val protoBuf: ProtoBuf = Injekt.get(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pluginsDir = File(app.filesDir, "novel_plugins").apply { mkdirs() }
    private val catalogParser by lazy { NovelCatalogParser(json, protoBuf) }

    private val _installedExtensions = MutableStateFlow<List<NovelExtension.Installed>>(emptyList())
    val installedExtensions: StateFlow<List<NovelExtension.Installed>> = _installedExtensions.asStateFlow()

    private val _availableExtensions = MutableStateFlow<List<NovelExtension.Available>>(emptyList())
    val availableExtensions: StateFlow<List<NovelExtension.Available>> = _availableExtensions.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private var availablePluginsMap: Map<String, NovelPlugin> = emptyMap()
    private var pluginsByStoreUrl: Map<String, List<NovelPlugin>> = emptyMap()
    private val iconUrlBySourceId = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val iconUrlByPluginName = java.util.concurrent.ConcurrentHashMap<String, String>()

    init {
        // Load the installed plugins only; the catalogue refresh is triggered when the Novels
        // screen opens, so startup does not wait on a network round-trip.
        scope.launch { loadInstalledExtensions() }
    }

    fun loadInstalledExtensions() {
        val installed = mutableListOf<NovelExtension.Installed>()
        pluginsDir.listFiles { file -> file.extension == "js" }?.forEach { file ->
            val id = file.nameWithoutExtension
            val metaFile = File(pluginsDir, "$id.json")
            val plugin = if (metaFile.exists()) {
                try {
                    json.decodeFromString<NovelPlugin>(metaFile.readText())
                } catch (e: Exception) {
                    NovelPlugin(id, name = id, url = "", lang = "")
                }
            } else {
                NovelPlugin(id, name = id, url = "", lang = "")
            }
            installed.add(
                NovelExtension.Installed(
                    plugin = plugin,
                    localPath = file.absolutePath,
                    sources = listOf(NovelSourceWrapper(plugin, file.absolutePath)),
                ),
            )
        }
        _installedExtensions.value = installed
        installed.forEach { ext ->
            val icon = ext.plugin.iconUrl?.takeIf { it.isNotBlank() } ?: return@forEach
            iconUrlByPluginName[ext.plugin.name.lowercase()] = icon
            ext.sources.forEach { src -> iconUrlBySourceId[src.id] = icon }
        }
    }

    fun getSourceIconUrl(sourceId: Long, sourceName: String? = null): String? {
        iconUrlBySourceId[sourceId]?.let { return it }
        if (sourceName != null) {
            iconUrlByPluginName[sourceName.lowercase()]?.let { return it }
        }
        val installed = _installedExtensions.value.firstOrNull { ext ->
            ext.sources.any { it.id == sourceId } ||
                (sourceName != null && ext.plugin.name.equals(sourceName, ignoreCase = true))
        }
        val icon = installed?.plugin?.iconUrl
        if (!icon.isNullOrBlank()) return icon
        val availByPluginId = _availableExtensions.value.firstOrNull {
            it.plugin.id == installed?.plugin?.id
        }?.plugin?.iconUrl
        if (!availByPluginId.isNullOrBlank()) return availByPluginId
        if (sourceName != null) {
            val availByName = _availableExtensions.value.firstOrNull {
                it.plugin.name.equals(sourceName, ignoreCase = true)
            }?.plugin?.iconUrl
            if (!availByName.isNullOrBlank()) return availByName
        }
        return null
    }

    private fun isNewerVersion(available: String, installed: String): Boolean {
        return NovelCatalogParser.isNewerSemver(available, installed)
    }

    private fun NetworkNovelCatalog.Plugin.toNovelPlugin(store: ExtensionStore): NovelPlugin {
        return NovelPlugin(
            id = id,
            name = name,
            site = site,
            lang = lang,
            version = version,
            url = scriptUrl,
            iconUrl = iconUrl.ifBlank { null },
            customJsUrl = customJsUrl,
            customCssUrl = customCssUrl,
            repoName = store.displayRepoName(),
            repoUrl = store.indexUrl,
        )
    }

    fun clearSyncError() {
        _lastSyncError.value = null
    }

    fun refreshAvailablePlugins() {
        scope.launch {
            _isRefreshing.value = true
            try {
                val stores = extensionStoreRepository.getAll().filter {
                    NovelCatalogParser.isNovelExtensionStore(it)
                }
                val activeUrls = stores.map { it.indexUrl }.toSet()
                val nextCache = pluginsByStoreUrl.filterKeys { it in activeUrls }.toMutableMap()
                val errors = mutableListOf<String>()

                for (store in stores) {
                    try {
                        val response = network.client.newCall(GET(store.indexUrl)).awaitSuccess()
                        val parsed = response.body.source().use { catalogParser.parse(it) }
                        nextCache[store.indexUrl] = parsed.plugins.map { it.toNovelPlugin(store) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to load novel plugins from ${store.indexUrl}" }
                        errors.add("${store.displayRepoName()}: ${e.message ?: "sync failed"}")
                    }
                }

                pluginsByStoreUrl = nextCache
                _lastSyncError.value = errors.firstOrNull()

                val allPlugins = nextCache.values.flatten()
                val availableMap = LinkedHashMap<String, NovelPlugin>(allPlugins.size)
                for (plugin in allPlugins) {
                    val key = availableNovelPluginKey(plugin.id, plugin.repoUrl)
                    val existing = availableMap[key]
                    if (existing == null || isNewerVersion(plugin.version, existing.version)) {
                        availableMap[key] = plugin
                    }
                }
                availablePluginsMap = availableMap
                reconcileInstalledWithAvailableCache()
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    private fun reconcileInstalledWithAvailableCache() {
        val (updatedInstalled, available) = reconcileNovelPluginCatalog(
            installed = _installedExtensions.value,
            availablePlugins = availablePluginsMap.values.toList(),
        )
        _installedExtensions.value = updatedInstalled
        _availableExtensions.value = available
    }

    private fun resolveSafePluginFile(pluginId: String, ext: String): File {
        val safeId = pluginId.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        require(safeId.isNotEmpty() && safeId != "." && safeId != "..") { "Invalid plugin id: $pluginId" }
        val file = File(pluginsDir, "$safeId.$ext")
        val baseCanonical = pluginsDir.canonicalPath + File.separator
        require(file.canonicalPath.startsWith(baseCanonical)) { "Path traversal blocked for plugin id: $pluginId" }
        return file
    }

    fun installPlugin(plugin: NovelPlugin, onComplete: (Boolean) -> Unit) {
        val pluginToInstall = availablePluginsMap[availableNovelPluginKey(plugin.id, plugin.repoUrl)]
            ?: plugin
        scope.launch {
            try {
                val targetFile = resolveSafePluginFile(pluginToInstall.id, "js")
                val metaFile = resolveSafePluginFile(pluginToInstall.id, "json")
                val response = network.client.newCall(GET(pluginToInstall.url)).awaitSuccess()
                val code = response.body.string()
                val metaJson = json.encodeToString(pluginToInstall)
                eu.kanade.tachiyomi.util.storage.installNovelFiles(targetFile, metaFile, code, metaJson)
                loadInstalledExtensions()
                reconcileInstalledWithAvailableCache()
                onComplete(true)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to install novel plugin ${plugin.name}" }
                onComplete(false)
            }
        }
    }

    fun updatePlugin(extension: NovelExtension.Installed, onComplete: (Boolean) -> Unit) {
        val targetRepoUrl = extension.updateRepoUrl ?: extension.plugin.repoUrl
        val pluginToUpdate = availablePluginsMap[availableNovelPluginKey(extension.plugin.id, targetRepoUrl)]
            ?: extension.plugin
        installPlugin(pluginToUpdate, onComplete)
    }

    fun uninstallPlugin(pluginId: String) {
        scope.launch {
            val targetFile = runCatching { resolveSafePluginFile(pluginId, "js") }.getOrNull() ?: return@launch
            if (targetFile.exists()) {
                targetFile.delete()
            }
            val metaFile = runCatching { resolveSafePluginFile(pluginId, "json") }.getOrNull() ?: return@launch
            if (metaFile.exists()) {
                metaFile.delete()
            }
            loadInstalledExtensions()
            reconcileInstalledWithAvailableCache()
        }
    }
}

internal fun availableNovelPluginKey(id: String, repoUrl: String?): String {
    return "$id::${repoUrl.orEmpty()}"
}

internal fun reconcileNovelPluginCatalog(
    installed: List<NovelExtension.Installed>,
    availablePlugins: List<NovelPlugin>,
): Pair<List<NovelExtension.Installed>, List<NovelExtension.Available>> {
    val candidatesById = availablePlugins.groupBy { it.id }

    val updatedInstalled = installed.map { inst ->
        val candidates = candidatesById[inst.plugin.id].orEmpty()
        val currentRepoUrl = inst.plugin.repoUrl?.takeIf { it.isNotBlank() }

        val resolvedPlugin = if (currentRepoUrl != null) {
            val refreshedName = candidates.firstOrNull { it.repoUrl == currentRepoUrl }?.repoName
                ?: inst.plugin.resolvedRepoName
            inst.plugin.copy(repoName = refreshedName)
        } else {
            // Legacy metadata without repoUrl: attribute only if unambiguously present in a single repo
            val distinctRepos = candidates.mapNotNull { it.repoUrl?.takeIf { url -> url.isNotBlank() } }.distinct()
            if (distinctRepos.size == 1) {
                val sole = candidates.first { it.repoUrl == distinctRepos.first() }
                inst.plugin.copy(repoName = sole.resolvedRepoName, repoUrl = sole.repoUrl)
            } else {
                inst.plugin
            }
        }

        val effectiveRepoUrl = resolvedPlugin.repoUrl?.takeIf { it.isNotBlank() }
        val sameRepoCandidate = effectiveRepoUrl?.let { url ->
            candidates.firstOrNull { it.repoUrl == url }
        }
        val bestOverall = candidates.maxWithOrNull { a, b ->
            when {
                a.version == b.version -> 0
                NovelCatalogParser.isNewerSemver(a.version, b.version) -> 1
                else -> -1
            }
        }
        val updateCandidate = when {
            sameRepoCandidate != null &&
                sameRepoCandidate.version.isNotBlank() &&
                resolvedPlugin.version.isNotBlank() &&
                NovelCatalogParser.isNewerSemver(sameRepoCandidate.version, resolvedPlugin.version) -> sameRepoCandidate
            effectiveRepoUrl == null && candidates.size == 1 -> candidates.first()
            bestOverall != null &&
                effectiveRepoUrl != null &&
                bestOverall.repoUrl != effectiveRepoUrl &&
                bestOverall.version.isNotBlank() &&
                resolvedPlugin.version.isNotBlank() &&
                NovelCatalogParser.isNewerSemver(bestOverall.version, resolvedPlugin.version) -> bestOverall
            else -> sameRepoCandidate
        }

        val hasUpdate = updateCandidate != null &&
            updateCandidate.version.isNotBlank() &&
            resolvedPlugin.version.isNotBlank() &&
            NovelCatalogParser.isNewerSemver(updateCandidate.version, resolvedPlugin.version)

        val isCrossRepo = hasUpdate &&
            effectiveRepoUrl != null &&
            updateCandidate?.repoUrl != effectiveRepoUrl

        inst.copy(
            plugin = resolvedPlugin,
            hasUpdate = hasUpdate,
            updateRepoName = if (isCrossRepo) updateCandidate?.resolvedRepoName else null,
            updateRepoUrl = if (isCrossRepo) updateCandidate?.repoUrl else null,
        )
    }

    val installedById = updatedInstalled.associateBy { it.plugin.id }
    val available = availablePlugins
        .filterNot { plugin ->
            val inst = installedById[plugin.id] ?: return@filterNot false
            val instRepoUrl = inst.plugin.repoUrl?.takeIf { it.isNotBlank() }
            val candidateCount = candidatesById[plugin.id]?.size ?: 0
            if (instRepoUrl != null) {
                instRepoUrl == plugin.repoUrl
            } else {
                candidateCount <= 1 && inst.plugin.version == plugin.version
            }
        }
        .map { NovelExtension.Available(it) }

    return updatedInstalled to available
}
