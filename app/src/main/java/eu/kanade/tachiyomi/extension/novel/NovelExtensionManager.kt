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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.data.extension.model.NetworkNovelCatalog
import mihon.data.extension.service.NovelCatalogParser
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.displayRepoName
import mihon.domain.extension.repository.ExtensionStoreRepository
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.buffer
import okio.sink
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale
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
    private val stateMutex = Mutex()
    private val pluginMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val queuePrefs by lazy {
        app.getSharedPreferences("nox_novel_batch_queue", android.content.Context.MODE_PRIVATE)
    }
    private val iconUrlBySourceId = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val iconUrlByPluginName = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal fun savePendingBatchQueue(mode: String, pluginIds: List<String>) {
        runCatching {
            queuePrefs.edit()
                .putString("pending_mode", mode)
                .putStringSet("pending_ids", pluginIds.toSet())
                .apply()
        }
    }

    internal fun loadPendingBatchQueue(): Pair<String, Set<String>>? = runCatching {
        val ids = queuePrefs.getStringSet("pending_ids", emptySet()).orEmpty()
        if (ids.isEmpty()) null else (queuePrefs.getString("pending_mode", "install").orEmpty() to ids)
    }.getOrNull()

    internal fun clearPendingBatchQueue() {
        runCatching { queuePrefs.edit().clear().apply() }
    }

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
            val rawPlugin = if (metaFile.exists()) {
                try {
                    json.decodeFromString<NovelPlugin>(metaFile.readText())
                } catch (e: Exception) {
                    NovelPlugin(id, name = id, url = "", lang = "", isLocalDev = true)
                }
            } else {
                NovelPlugin(id, name = id, url = "", lang = "", isLocalDev = true)
            }
            val sha = runCatching { sha256File(file) }.getOrDefault("")
            val repoLower = rawPlugin.repoUrl.orEmpty().trim().lowercase()
            val inferredLocalDev = rawPlugin.isLocalDev ||
                repoLower.startsWith("local:") ||
                repoLower.startsWith("manual:") ||
                repoLower.startsWith("debug:")
            val plugin = rawPlugin.copy(
                isLocalDev = inferredLocalDev,
                contentSha256 = rawPlugin.contentSha256.ifBlank { sha },
            )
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
        if (!_isRefreshing.compareAndSet(false, true)) return
        scope.launch {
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

    fun checkLocalDevConflict(plugin: NovelPlugin): NovelExtension.Installed? {
        return _installedExtensions.value.firstOrNull { inst ->
            inst.plugin.id == plugin.id && inst.plugin.isLocalDev
        }
    }

    suspend fun reloadAndReconcile() {
        stateMutex.withLock {
            loadInstalledExtensions()
            reconcileInstalledWithAvailableCache()
        }
    }

    private fun sha256File(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isAllowedScriptUrl(raw: String): Boolean = isAllowedNovelScriptUrl(raw)

    private fun readUtf8Capped(response: okhttp3.Response, maxBytes: Long): String {
        val declared = response.body.contentLength()
        if (declared > maxBytes) {
            throw IllegalArgumentException("Script de novel excede limite de segurança (${maxBytes / (1024 * 1024)} MiB)")
        }
        val out = java.io.ByteArrayOutputStream()
        response.body.byteStream().use { input ->
            val buf = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException("Script de novel excede limite de segurança (${maxBytes / (1024 * 1024)} MiB)")
                }
                out.write(buf, 0, n)
            }
        }
        val raw = out.toByteArray()
        val offset = if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) 3 else 0
        return String(raw, offset, raw.size - offset, Charsets.UTF_8)
    }

    suspend fun installPluginSuspend(
        plugin: NovelPlugin,
        deferReload: Boolean = false,
    ): Result<NovelPlugin> = withContext(Dispatchers.IO) {
        val pMutex = pluginMutexes.getOrPut(plugin.id.trim().lowercase()) { Mutex() }
        pMutex.withLock {
            runCatching {
                if (!plugin.isLocalDev && checkLocalDevConflict(plugin) != null) {
                    throw IllegalStateException("Conflito com versão local/dev instalada para ${plugin.name}")
                }
                val (pluginToInstall, existingInstalled) = stateMutex.withLock {
                    val resolved = availablePluginsMap[availableNovelPluginKey(plugin.id, plugin.repoUrl)] ?: plugin
                    val existing = _installedExtensions.value.firstOrNull { it.plugin.id == resolved.id }
                    resolved to existing
                }
                val mergedPlugin = existingInstalled?.plugin?.takeIf { !it.isLocalDev }?.let { prev ->
                    pluginToInstall.copy(
                        // Preserve lang so NovelSourceWrapper.id (MD5 of "novel:$id:$lang") stays stable on updates.
                        lang = prev.lang.ifBlank { pluginToInstall.lang },
                        site = pluginToInstall.site.ifBlank { prev.site },
                        iconUrl = pluginToInstall.iconUrl?.takeIf { it.isNotBlank() } ?: prev.iconUrl,
                        customJsUrl = pluginToInstall.customJsUrl?.takeIf { it.isNotBlank() } ?: prev.customJsUrl,
                        customCssUrl = pluginToInstall.customCssUrl?.takeIf { it.isNotBlank() } ?: prev.customCssUrl,
                    )
                } ?: pluginToInstall
                val targetFile = resolveSafePluginFile(mergedPlugin.id, "js")
                val metaFile = resolveSafePluginFile(mergedPlugin.id, "json")
                require(isAllowedScriptUrl(mergedPlugin.url)) {
                    "URL inválida para ${mergedPlugin.name} (somente HTTPS)"
                }
                val normalizedUrl = mergedPlugin.url.trim().toHttpUrlOrNull()?.toString() ?: mergedPlugin.url.trim()
                val code = network.client.newCall(GET(normalizedUrl)).awaitSuccess().use { response ->
                    readUtf8Capped(response, 8L * 1024L * 1024L)
                }
                validateNovelPluginScript(code)
                val sha = eu.kanade.tachiyomi.util.lang.Hash.sha256(code.toByteArray(Charsets.UTF_8))
                val stamped = mergedPlugin.copy(isLocalDev = false, contentSha256 = sha)
                val metaJson = json.encodeToString(stamped)
                eu.kanade.tachiyomi.util.storage.installNovelFiles(targetFile, metaFile, code, metaJson)
                if (!deferReload) {
                    stateMutex.withLock {
                        loadInstalledExtensions()
                        reconcileInstalledWithAvailableCache()
                    }
                }
                stamped
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Failed to install novel plugin ${plugin.name}" }
            }
        }
    }

    suspend fun updatePluginSuspend(
        extension: NovelExtension.Installed,
        deferReload: Boolean = false,
    ): Result<NovelPlugin> {
        val targetRepoUrl = extension.updateRepoUrl ?: extension.plugin.repoUrl
        val candidate = stateMutex.withLock {
            availablePluginsMap[availableNovelPluginKey(extension.plugin.id, targetRepoUrl)]
                ?: availablePluginsMap.values.firstOrNull {
                    it.id == extension.plugin.id &&
                        NovelCatalogParser.isNewerSemver(it.version, extension.plugin.version)
                }
        }
        val pluginToUpdate = candidate ?: return Result.failure(
            IllegalStateException("Nenhuma atualização encontrada no catálogo para ${extension.plugin.name}"),
        )
        return installPluginSuspend(pluginToUpdate, deferReload = deferReload)
    }

    fun installPlugin(plugin: NovelPlugin, onComplete: (Boolean) -> Unit) {
        if (!plugin.isLocalDev && checkLocalDevConflict(plugin) != null) {
            onComplete(false)
            return
        }
        scope.launch {
            val ok = installPluginSuspend(plugin).isSuccess
            onComplete(ok)
        }
    }

    fun updatePlugin(extension: NovelExtension.Installed, onComplete: (Boolean) -> Unit) {
        scope.launch {
            val ok = updatePluginSuspend(extension).isSuccess
            onComplete(ok)
        }
    }

    fun uninstallPlugin(pluginId: String) {
        scope.launch {
            uninstallPluginSuspend(pluginId, deferReload = false)
        }
    }

    suspend fun uninstallPluginSuspend(pluginId: String, deferReload: Boolean = false): Result<Unit> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val pMutex = pluginMutexes.getOrPut(pluginId.trim().lowercase()) { Mutex() }
            pMutex.withLock {
                runCatching {
                    val clean = pluginId.trim()
                    require(
                        clean.isNotBlank() &&
                            !clean.equals("local", ignoreCase = true) &&
                            !clean.equals("localnovel", ignoreCase = true),
                    ) {
                        "Plugin local protegido"
                    }
                    val targetFile = resolveSafePluginFile(clean, "js")
                    if (targetFile.exists() && !targetFile.delete()) {
                        throw java.io.IOException("Não foi possível remover ${targetFile.name}")
                    }
                    val metaFile = resolveSafePluginFile(clean, "json")
                    if (metaFile.exists() && !metaFile.delete()) {
                        throw java.io.IOException("Não foi possível remover ${metaFile.name}")
                    }
                    if (!deferReload) {
                        stateMutex.withLock {
                            loadInstalledExtensions()
                            reconcileInstalledWithAvailableCache()
                        }
                    }
                    Unit
                }
            }
        }
}

internal fun isAllowedNovelScriptUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    // Use OkHttp's HttpUrl parser instead of java.net.URI.create so valid plugin filenames
    // containing brackets (e.g. [lightnovelwp]) or Unicode/Cyrillic paths are accepted.
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    val scheme = parsed.scheme.lowercase(Locale.ROOT)
    val host = parsed.host.lowercase(Locale.ROOT)
    if (host.isBlank()) return false
    val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
    return scheme == "https" || (scheme == "http" && loopback)
}

internal fun validateNovelPluginScript(code: String) {
    val trimmed = code.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    require(trimmed.length >= 20) { "Script de extensão vazio ou truncado" }
    require(!trimmed.startsWith("<")) { "Resposta HTML recebida em vez de JavaScript" }
    require(
        trimmed.contains("exports") ||
            trimmed.contains("module") ||
            trimmed.contains("popularNovels") ||
            trimmed.contains("searchNovels") ||
            trimmed.contains("class "),
    ) {
        "Conteúdo não parece um plugin de Light Novel válido"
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
        val isExplicitLocalOrManual = inst.plugin.isLocalDev ||
            (currentRepoUrl != null && (
                currentRepoUrl.startsWith("local:", ignoreCase = true) ||
                    currentRepoUrl.startsWith("manual:", ignoreCase = true) ||
                    currentRepoUrl.startsWith("debug:", ignoreCase = true)
                ))
        val isLocalOrManual = isExplicitLocalOrManual || (currentRepoUrl == null && candidates.isEmpty())

        if (isLocalOrManual) {
            return@map inst.copy(
                plugin = inst.plugin.copy(isLocalDev = true),
                hasUpdate = false,
                updateRepoName = null,
                updateRepoUrl = null,
            )
        }

        val adoptedCandidate = if (currentRepoUrl == null && candidates.isNotEmpty()) {
            candidates.maxWithOrNull { a, b ->
                when {
                    a.version == b.version -> 0
                    NovelCatalogParser.isNewerSemver(a.version, b.version) -> 1
                    else -> -1
                }
            }
        } else {
            null
        }
        val resolvedPlugin = run {
            val baseRepoUrl = currentRepoUrl ?: adoptedCandidate?.repoUrl
            val refreshedName = candidates.firstOrNull { it.repoUrl == baseRepoUrl }?.repoName
                ?: adoptedCandidate?.resolvedRepoName
                ?: inst.plugin.resolvedRepoName
            inst.plugin.copy(
                repoUrl = baseRepoUrl,
                repoName = refreshedName,
            )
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
            if (inst.plugin.isLocalDev) return@filterNot false
            val instRepoUrl = inst.plugin.repoUrl?.takeIf { it.isNotBlank() }
            instRepoUrl != null && instRepoUrl == plugin.repoUrl
        }
        .map { NovelExtension.Available(it) }

    return updatedInstalled to available
}
