package eu.kanade.tachiyomi.ui.browse.external

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import eu.kanade.tachiyomi.extension.external.StremioCatalogSpec
import tachiyomi.domain.library.model.LibraryDisplayMode
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import eu.kanade.domain.source.interactor.SourceLanguageMatcher
import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import eu.kanade.presentation.browse.components.BatchInstallProgress
import eu.kanade.presentation.browse.components.BatchInstallProgressBanner
import eu.kanade.presentation.browse.components.BatchInstallSummary
import eu.kanade.presentation.browse.components.BatchInstallSummaryDialog
import eu.kanade.presentation.browse.components.BatchUninstallConfirmDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_global_search
import tachiyomi.i18n.action_search_for_source
import tachiyomi.i18n.ext_install_all_menu
import tachiyomi.i18n.ext_uninstall_all_menu
import tachiyomi.i18n.extensionStores
import tachiyomi.i18n.local_source
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.extension.external.CloudStreamPluginEntry
import eu.kanade.tachiyomi.extension.external.CloudStreamRepoParser
import eu.kanade.tachiyomi.extension.external.CloudStreamRuntimeShim
import eu.kanade.tachiyomi.extension.external.Cs3CatalogItem
import eu.kanade.tachiyomi.extension.external.Cs3EpisodeItem
import eu.kanade.tachiyomi.extension.external.Cs3LoadDetails
import eu.kanade.tachiyomi.extension.external.Cs3StreamLink
import eu.kanade.tachiyomi.extension.external.ExternalUrlGuard
import eu.kanade.tachiyomi.extension.external.NuvioJsRuntime
import eu.kanade.tachiyomi.extension.external.NuvioPluginEntry
import eu.kanade.tachiyomi.extension.external.NuvioPluginSafety
import eu.kanade.tachiyomi.extension.external.NuvioRepoParser
import eu.kanade.tachiyomi.extension.external.StremioAddonClient
import eu.kanade.tachiyomi.extension.external.StremioManifest
import eu.kanade.tachiyomi.extension.external.StremioMetaDetail
import eu.kanade.tachiyomi.extension.external.StremioMetaPreview
import eu.kanade.tachiyomi.extension.external.StremioStreamItem
import eu.kanade.tachiyomi.extension.external.StremioVideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_extensions
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class ExternalAddonEntry(
    val id: String,
    val name: String,
    val format: String,
    val url: String,
    val enabled: Boolean = true,
    val itemCount: Int = 0,
)

@Serializable
data class InstalledExternalPlugin(
    val id: String,
    val repoId: String,
    val name: String,
    val format: String, // "CloudStream" | "Nuvio JS"
    val pluginUrl: String,
    val version: String,
    val language: String,
    val enabled: Boolean = true,
    val localPath: String = "",
    val providerNames: List<String> = emptyList(),
)

/**
 * Isolated persistent store for external addons/plugins (Stremio, Nuvio JS, CloudStream).
 * Zero pre-installed external addons; strictly separated from traditional Mihon/Aniyomi/Novel stores.
 */
object ExternalAddonsStore {
    private const val PREFS_NAME = "nox_external_addons_store"
    private const val KEY_ENTRIES = "addons_json"
    private const val KEY_PLUGINS = "installed_plugins_json"
    private val json = Json { ignoreUnknownKeys = true }
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun list(context: Context): List<ExternalAddonEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ExternalAddonEntry>>(raw) }.getOrDefault(emptyList())
    }

    private fun save(context: Context, entries: List<ExternalAddonEntry>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ENTRIES, json.encodeToString(entries)).apply()
        _revision.value += 1
    }

    fun listPlugins(context: Context): List<InstalledExternalPlugin> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PLUGINS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<InstalledExternalPlugin>>(raw) }.getOrDefault(emptyList())
    }

    private fun savePlugins(context: Context, plugins: List<InstalledExternalPlugin>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PLUGINS, json.encodeToString(plugins)).apply()
        _revision.value += 1
    }

    fun installPlugin(context: Context, plugin: InstalledExternalPlugin): List<InstalledExternalPlugin> {
        val next = listPlugins(context).filterNot { it.id == plugin.id } + plugin
        savePlugins(context, next)
        return next
    }

    fun togglePlugin(context: Context, id: String, enabled: Boolean): List<InstalledExternalPlugin> {
        val next = listPlugins(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        savePlugins(context, next)
        return next
    }

    fun uninstallPlugin(context: Context, id: String): List<InstalledExternalPlugin> {
        val current = listPlugins(context)
        val removed = current.firstOrNull { it.id == id }
        val next = current.filterNot { it.id == id }
        removed?.localPath?.takeIf { it.isNotBlank() }?.let { path ->
            // Only delete the script/archive if no other installed plugin shares the same localPath.
            if (next.none { it.localPath == path }) {
                runCatching { File(path).delete() }
            }
        }
        savePlugins(context, next)
        return next
    }

    internal fun nuvioScriptFileName(pluginId: String, internalId: String): String {
        val safeInternal = internalId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "plugin" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(pluginId.toByteArray(Charsets.UTF_8))
        val hashPrefix = digest.take(4).joinToString("") { "%02x".format(it) }
        return "${safeInternal}_${hashPrefix}.js"
    }

    fun add(context: Context, rawUrl: String, formatHint: String = ""): Result<ExternalAddonEntry> = runCatching {
        val normalized = ExternalUrlGuard.normalizeAndValidate(rawUrl)
        val existing = list(context)
        val stremioClient = StremioAddonClient()
        val chosen = formatHint.lowercase()

        val entry = when {
            chosen == "stremio" || rawUrl.trim().startsWith("stremio://", ignoreCase = true) -> {
                val canon = stremioClient.canonicalizeManifestUrl(rawUrl)
                require(existing.none { it.format == "Stremio" && stremioClient.canonicalizeManifestUrl(it.url) == canon }) {
                    "Este addon Stremio já está instalado (URL duplicada)."
                }
                val manifest = stremioClient.fetchManifest(canon)
                ExternalAddonEntry(
                    id = "stremio:${manifest.id.lowercase()}",
                    name = manifest.name,
                    format = "Stremio",
                    url = canon,
                    enabled = true,
                    itemCount = manifest.catalogs.size,
                )
            }
            chosen == "cloudstream" -> {
                require(existing.none { it.url.equals(normalized, ignoreCase = true) }) {
                    "Este repositório CloudStream já está instalado."
                }
                val repo = CloudStreamRepoParser().fetchRepository(normalized)
                ExternalAddonEntry(
                    id = "cloudstream:${normalized.hashCode()}",
                    name = repo.name,
                    format = "CloudStream",
                    url = normalized,
                    enabled = true,
                    itemCount = repo.plugins.size,
                )
            }
            chosen == "nuvio_js" -> {
                require(existing.none { it.url.equals(normalized, ignoreCase = true) }) {
                    "Este repositório Nuvio JS já está instalado."
                }
                val repo = NuvioRepoParser().fetchRepository(normalized)
                ExternalAddonEntry(
                    id = "nuvio:${normalized.hashCode()}",
                    name = repo.name,
                    format = "Nuvio JS",
                    url = normalized,
                    enabled = true,
                    itemCount = repo.plugins.size,
                )
            }
            else -> {
                val canon = stremioClient.canonicalizeManifestUrl(rawUrl)
                require(
                    existing.none {
                        it.url.equals(normalized, ignoreCase = true) ||
                            (it.format == "Stremio" && stremioClient.canonicalizeManifestUrl(it.url) == canon)
                    },
                ) {
                    "Este addon ou repositório já está instalado (URL duplicada)."
                }
                runCatching {
                    val manifest = stremioClient.fetchManifest(canon)
                    ExternalAddonEntry(
                        id = "stremio:${manifest.id.lowercase()}",
                        name = manifest.name,
                        format = "Stremio",
                        url = canon,
                        enabled = true,
                        itemCount = manifest.catalogs.size,
                    )
                }.getOrElse {
                    runCatching {
                        val repo = CloudStreamRepoParser().fetchRepository(normalized)
                        ExternalAddonEntry(
                            id = "cloudstream:${normalized.hashCode()}",
                            name = repo.name,
                            format = "CloudStream",
                            url = normalized,
                            enabled = true,
                            itemCount = repo.plugins.size,
                        )
                    }.getOrElse {
                        val repo = NuvioRepoParser().fetchRepository(normalized)
                        ExternalAddonEntry(
                            id = "nuvio:${normalized.hashCode()}",
                            name = repo.name,
                            format = "Nuvio JS",
                            url = normalized,
                            enabled = true,
                            itemCount = repo.plugins.size,
                        )
                    }
                }
            }
        }
        save(context, existing + entry)
        entry
    }

    fun toggle(context: Context, id: String, enabled: Boolean): List<ExternalAddonEntry> {
        val next = list(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        save(context, next)
        return next
    }

    fun remove(context: Context, id: String): List<ExternalAddonEntry> {
        val next = list(context).filterNot { it.id == id }
        save(context, next)
        return next
    }
}

private fun formatItemCount(count: Int): String = if (count == 1) "1 item" else "$count itens"

@Composable
fun addonsStoreTab(): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by ExternalAddonsStore.revision.collectAsState()
    val addons = remember(revision) { ExternalAddonsStore.list(context) }
    val installedPlugins = remember(revision) { ExternalAddonsStore.listPlugins(context) }
    val prefs = remember(context) { context.applicationContext.getSharedPreferences("streaming_ext_prefs", Context.MODE_PRIVATE) }
    var repoQuery by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var formatFilter by remember { mutableStateOf(prefs.getString("filter_format", "Todos") ?: "Todos") }
    var langFilter by remember { mutableStateOf(prefs.getString("filter_lang", "Todos") ?: "Todos") }
    var repoFilterId by remember { mutableStateOf(prefs.getString("filter_repo_id", "") ?: "") }
    var groupByRepo by remember { mutableStateOf(prefs.getBoolean("group_by_repo", false)) }
    var sortMode by remember { mutableStateOf(prefs.getString("sort_mode", "name_asc") ?: "name_asc") }
    var collapsedRepos by remember { mutableStateOf(prefs.getStringSet("collapsed_repos", emptySet())?.toSet() ?: emptySet()) }
    var formatHint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // Drill-down state for CloudStream / Nuvio JS repositories (e.g. lietrepo 12 plugins)
    var openRepo by remember { mutableStateOf<ExternalAddonEntry?>(null) }
    var repoLoading by remember { mutableStateOf(false) }
    var cs3Plugins by remember { mutableStateOf<List<CloudStreamPluginEntry>>(emptyList()) }
    var nuvioPlugins by remember { mutableStateOf<List<NuvioPluginEntry>>(emptyList()) }
    var installingId by remember { mutableStateOf<String?>(null) }

    // Adendo 02: unified overflow menu, batch install/uninstall & multi-select
    var showStoreDialog by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showUninstallAllConfirm by remember { mutableStateOf(false) }
    var showUninstallSelectedConfirm by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchJob by remember { mutableStateOf<Job?>(null) }
    var batchProgress by remember { mutableStateOf<BatchInstallProgress?>(null) }
    var batchSummary by remember { mutableStateOf<BatchInstallSummary?>(null) }

    val stremioAll = remember(addons) { addons.filter { it.format == "Stremio" } }
    val installedStreamingCount = installedPlugins.size + stremioAll.size

    val repoById = remember(addons) { addons.associateBy { it.id } }
    val availableLangs = remember(installedPlugins) {
        installedPlugins.map { LocaleHelper.canonicalizeLanguageCode(it.language).ifBlank { "all" } }
            .distinct()
            .sorted()
    }
    val filteredAddons = remember(addons, formatFilter, repoFilterId) {
        addons.filter {
            (formatFilter == "Todos" || it.format == formatFilter) &&
                (repoFilterId.isBlank() || it.id == repoFilterId)
        }
    }
    val filteredPlugins = remember(installedPlugins, formatFilter, langFilter, repoFilterId, sortMode) {
        val base = installedPlugins.filter {
            (formatFilter == "Todos" || it.format == formatFilter) &&
                (langFilter == "Todos" || LocaleHelper.canonicalizeLanguageCode(it.language).ifBlank { "all" } == langFilter) &&
                (repoFilterId.isBlank() || it.repoId == repoFilterId)
        }
        when (sortMode) {
            "name_desc" -> base.sortedByDescending { it.name.lowercase() }
            "lang" -> base.sortedWith(compareBy({ it.language.lowercase() }, { it.name.lowercase() }))
            "format" -> base.sortedWith(compareBy({ it.format.lowercase() }, { it.name.lowercase() }))
            else -> base.sortedBy { it.name.lowercase() }
        }
    }
    val httpClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun startStreamingBatchUninstall(targetPluginIds: Set<String>?, targetStremioIds: Set<String>?) {
        if (batchJob?.isActive == true) return
        val curPlugins = ExternalAddonsStore.listPlugins(context)
            .filter { targetPluginIds == null || it.id in targetPluginIds }
        val curStremio = ExternalAddonsStore.list(context)
            .filter { it.format == "Stremio" && (targetStremioIds == null || it.id in targetStremioIds) }
        val total = curPlugins.size + curStremio.size
        if (total == 0) return
        batchProgress = BatchInstallProgress(total, 0, 0, "", modeLabel = "Desinstalação")
        batchSummary = null
        batchJob = scope.launch {
            var completed = 0
            var failed = 0
            val failedNames = mutableListOf<String>()
            try {
                for (p in curPlugins) {
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Desinstalação")
                    val res = withContext(Dispatchers.IO) { runCatching { ExternalAddonsStore.uninstallPlugin(context, p.id) } }
                    if (res.isSuccess) completed++ else {
                        failed++
                        failedNames.add("${p.name} (${res.exceptionOrNull()?.message ?: "erro"})")
                    }
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Desinstalação")
                }
                for (ad in curStremio) {
                    batchProgress = BatchInstallProgress(total, completed, failed, ad.name, modeLabel = "Desinstalação")
                    val res = withContext(Dispatchers.IO) { runCatching { ExternalAddonsStore.remove(context, ad.id) } }
                    if (res.isSuccess) completed++ else {
                        failed++
                        failedNames.add("${ad.name} (${res.exceptionOrNull()?.message ?: "erro"})")
                    }
                    batchProgress = BatchInstallProgress(total, completed, failed, ad.name, modeLabel = "Desinstalação")
                }
                batchSummary = BatchInstallSummary(
                    installed = completed,
                    failed = failed,
                    canRetry = false,
                    modeLabel = "Desinstalação",
                    failedNames = failedNames,
                )
            } finally {
                batchProgress = null
                batchJob = null
            }
        }
    }

    fun startStreamingBatchInstall() {
        if (batchJob?.isActive == true) return
        val reposToScan = if (openRepo != null && openRepo!!.format != "Stremio") {
            listOf(openRepo!!)
        } else {
            ExternalAddonsStore.list(context).filter { it.format == "CloudStream" || it.format == "Nuvio JS" }
        }
        if (reposToScan.isEmpty()) {
            message = "Adicione um repositório CloudStream ou Nuvio JS em Loja de extensões."
            showStoreDialog = true
            return
        }
        batchProgress = BatchInstallProgress(1, 0, 0, "Carregando catálogos...", modeLabel = "Instalação")
        batchSummary = null
        batchJob = scope.launch {
            var completed = 0
            var failed = 0
            val failedNames = mutableListOf<String>()
            try {
                val installedIds = ExternalAddonsStore.listPlugins(context).map { it.id }.toSet()
                val queueCs3 = mutableListOf<Pair<ExternalAddonEntry, CloudStreamPluginEntry>>()
                val queueNuv = mutableListOf<Pair<ExternalAddonEntry, NuvioPluginEntry>>()
                withContext(Dispatchers.IO) {
                    for (repo in reposToScan) {
                        if (repo.format == "CloudStream") {
                            runCatching { CloudStreamRepoParser().fetchRepository(repo.url).plugins }.getOrDefault(emptyList()).forEach { p ->
                                if ("cs3:${repo.id}:${p.internalName}" !in installedIds) queueCs3.add(repo to p)
                            }
                        } else {
                            runCatching { NuvioRepoParser().fetchRepository(repo.url).plugins }.getOrDefault(emptyList()).forEach { p ->
                                if ("nuvio:${repo.id}:${p.id}" !in installedIds) queueNuv.add(repo to p)
                            }
                        }
                    }
                }
                val total = queueCs3.size + queueNuv.size
                if (total == 0) {
                    message = "Todas as extensões dos repositórios já estão instaladas."
                    return@launch
                }
                for ((repo, p) in queueCs3) {
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Instalação")
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val file = CloudStreamRuntimeShim.downloadCs3Archive(context, p.url, httpClient = httpClient)
                            val loaded = CloudStreamRuntimeShim.inspectAndGate(file, allowNativeLibs = false, context = context)
                            require(loaded.status == eu.kanade.tachiyomi.extension.external.CloudStreamLoadResult.CompatibilityStatus.LOADED) {
                                file.delete()
                                "Não foi possível iniciar esta fonte."
                            }
                            ExternalAddonsStore.installPlugin(
                                context,
                                InstalledExternalPlugin(
                                    id = "cs3:${repo.id}:${p.internalName}",
                                    repoId = repo.id,
                                    name = p.name,
                                    format = "CloudStream",
                                    pluginUrl = p.url,
                                    version = "v${p.version}",
                                    language = p.language,
                                    enabled = true,
                                    localPath = file.absolutePath,
                                    providerNames = loaded.registeredProviders,
                                ),
                            )
                        }
                    }
                    if (res.isSuccess) completed++ else {
                        failed++
                        failedNames.add("${p.name} (${res.exceptionOrNull()?.message ?: "erro"})")
                    }
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Instalação")
                }
                for ((repo, p) in queueNuv) {
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Instalação")
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val safeUrl = ExternalUrlGuard.normalizeAndValidate(p.scriptUrl)
                            val src = httpClient.newCall(Request.Builder().url(safeUrl).get().build()).execute().use { resp ->
                                require(resp.isSuccessful) { "HTTP ${resp.code}" }
                                resp.body.string()
                            }
                            NuvioPluginSafety.validateScriptSource(src)
                            val pluginId = "nuvio:${repo.id}:${p.id}"
                            val dir = File(context.applicationContext.filesDir, "external_ecosystems/nuvio").apply { mkdirs() }
                            val file = File(dir, ExternalAddonsStore.nuvioScriptFileName(pluginId, p.id))
                            file.writeText(src, Charsets.UTF_8)
                            ExternalAddonsStore.installPlugin(
                                context,
                                InstalledExternalPlugin(
                                    id = pluginId,
                                    repoId = repo.id,
                                    name = p.name,
                                    format = "Nuvio JS",
                                    pluginUrl = safeUrl,
                                    version = p.version,
                                    language = p.lang,
                                    enabled = true,
                                    localPath = file.absolutePath,
                                ),
                            )
                        }
                    }
                    if (res.isSuccess) completed++ else {
                        failed++
                        failedNames.add("${p.name} (${res.exceptionOrNull()?.message ?: "erro"})")
                    }
                    batchProgress = BatchInstallProgress(total, completed, failed, p.name, modeLabel = "Instalação")
                }
                batchSummary = BatchInstallSummary(
                    installed = completed,
                    failed = failed,
                    canRetry = false,
                    modeLabel = "Instalação",
                    failedNames = failedNames,
                )
            } finally {
                batchProgress = null
                batchJob = null
            }
        }
    }

    return TabContent(
        titleRes = MR.strings.label_extensions,
        titleOverride = "Extensões",
        actions = listOf(
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { showStoreDialog = true },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.action_filter),
                onClick = { showFilterDialog = true },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.ext_install_all_menu),
                enabled = batchProgress == null,
                onClick = { startStreamingBatchInstall() },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.ext_uninstall_all_menu),
                enabled = installedStreamingCount > 0 && batchProgress == null,
                onClick = { showUninstallAllConfirm = true },
            ),
            AppBar.OverflowAction(
                title = if (selectionMode) "Sair da seleção múltipla" else "Selecionar várias",
                onClick = {
                    selectionMode = !selectionMode
                    if (!selectionMode) selectedIds = emptySet()
                },
            ),
        ),
        content = { contentPadding, _ ->
            if (showStoreDialog) {
                AlertDialog(
                    onDismissRequest = { showStoreDialog = false },
                    title = { Text("Loja de extensões") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Adicione um repositório CloudStream, Nuvio JS ou addon Stremio. O formato é detectado automaticamente.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = urlInput,
                                onValueChange = { urlInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("https://... ou stremio://...") },
                            )
                            message?.let { msg ->
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !busy && urlInput.isNotBlank(),
                            onClick = {
                                busy = true
                                message = null
                                val target = urlInput.trim()
                                val hint = formatHint
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { ExternalAddonsStore.add(context, target, hint) }
                                    res.onSuccess { added ->
                                        urlInput = ""
                                        showStoreDialog = false
                                        if (added.format == "CloudStream" || added.format == "Nuvio JS") {
                                            openRepo = added
                                            repoLoading = true
                                            cs3Plugins = emptyList()
                                            nuvioPlugins = emptyList()
                                            val listRes = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    if (added.format == "CloudStream") {
                                                        CloudStreamRepoParser().fetchRepository(added.url).plugins to emptyList<NuvioPluginEntry>()
                                                    } else {
                                                        emptyList<CloudStreamPluginEntry>() to NuvioRepoParser().fetchRepository(added.url).plugins
                                                    }
                                                }
                                            }
                                            repoLoading = false
                                            listRes.onSuccess { (cs3, nuv) ->
                                                cs3Plugins = cs3
                                                nuvioPlugins = nuv
                                                message = "${added.name}: ${formatItemCount(added.itemCount)}."
                                            }.onFailure { t ->
                                                message = t.message ?: "Não foi possível carregar as extensões do repositório."
                                            }
                                        } else {
                                            message = "Extensão adicionada: ${added.name}."
                                        }
                                        busy = false
                                    }.onFailure { t ->
                                        busy = false
                                        message = t.message ?: "Endereço inválido ou incompatível."
                                    }
                                }
                            },
                        ) { Text(if (busy) "Validando..." else "Adicionar repositório") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showStoreDialog = false }) { Text("Fechar") }
                    },
                )
            }
            if (showFilterDialog) {
                AlertDialog(
                    onDismissRequest = { showFilterDialog = false },
                    title = { Text("Filtrar extensões") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Formato", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(listOf("Todos", "Stremio", "Nuvio JS", "CloudStream")) { label ->
                                    FilterChip(
                                        selected = formatFilter == label,
                                        onClick = {
                                            formatFilter = label
                                            prefs.edit().putString("filter_format", label).apply()
                                        },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            if (availableLangs.isNotEmpty()) {
                                Text("Idioma", style = MaterialTheme.typography.labelLarge)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(listOf("Todos") + availableLangs) { lc ->
                                        FilterChip(
                                            selected = langFilter == lc,
                                            onClick = {
                                                langFilter = lc
                                                prefs.edit().putString("filter_lang", lc).apply()
                                            },
                                            label = { Text(if (lc == "Todos") "Todos" else lc.uppercase()) },
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showFilterDialog = false }) { Text("OK") }
                    },
                )
            }
            if (showUninstallAllConfirm) {
                BatchUninstallConfirmDialog(
                    categoryLabel = "Streaming",
                    count = installedStreamingCount,
                    onConfirm = { startStreamingBatchUninstall(null, null) },
                    onDismiss = { showUninstallAllConfirm = false },
                )
            }
            if (showUninstallSelectedConfirm) {
                val pIds = selectedIds.filter { it.startsWith("cs3:") || it.startsWith("nuvio:") }.toSet()
                val sIds = selectedIds.filter { it.startsWith("stremio:") }.toSet()
                BatchUninstallConfirmDialog(
                    categoryLabel = "Streaming",
                    count = pIds.size + sIds.size,
                    titleOverride = "Desinstalar extensões selecionadas?",
                    onConfirm = {
                        selectionMode = false
                        selectedIds = emptySet()
                        startStreamingBatchUninstall(pIds, sIds)
                    },
                    onDismiss = { showUninstallSelectedConfirm = false },
                )
            }
            batchSummary?.let { summary ->
                BatchInstallSummaryDialog(
                    summary = summary,
                    onDismiss = { batchSummary = null },
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                batchProgress?.let { activeProg ->
                    item {
                        BatchInstallProgressBanner(
                            progress = activeProg,
                            onCancel = {
                                batchJob?.cancel()
                                batchJob = null
                                batchProgress = null
                            },
                        )
                    }
                }
                if (selectionMode) {
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text("${selectedIds.size} sel.", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    selectedIds = filteredPlugins.map { it.id }.toSet() +
                                        filteredAddons.filter { it.format == "Stremio" }.map { it.id }.toSet()
                                }) { Text("Todas") }
                                if (selectedIds.isNotEmpty()) {
                                    TextButton(onClick = { showUninstallSelectedConfirm = true }) {
                                        Text("Desinstalar (${selectedIds.size})", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                TextButton(onClick = { selectedIds = emptySet(); selectionMode = false }) { Text("Limpar") }
                            }
                        }
                    }
                }
                if (openRepo != null) {
                    val repo = openRepo!!
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(repo.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(repo.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { openRepo = null; cs3Plugins = emptyList(); nuvioPlugins = emptyList() }) {
                                Text("Voltar")
                            }
                        }
                    }
                    message?.let { msg ->
                        item { Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    }
                    if (repoLoading) {
                        item { Text("Carregando plugins do repositório...", style = MaterialTheme.typography.bodySmall) }
                    } else if (repo.format == "CloudStream") {
                        items(cs3Plugins, key = { it.internalName }) { p ->
                            val pluginId = "cs3:${repo.id}:${p.internalName}"
                            val installed = installedPlugins.any { it.id == pluginId }
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${p.language.uppercase()} · v${p.version} · ${p.tvTypes.joinToString(", ").ifBlank { "Geral" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (installed) {
                                        OutlinedButton(onClick = {
                                            ExternalAddonsStore.uninstallPlugin(context, pluginId)
                                            message = "Removido: ${p.name}"
                                        }) { Text("Desinstalar") }
                                    } else {
                                        Button(
                                            enabled = installingId == null,
                                            onClick = {
                                                installingId = pluginId
                                                message = null
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) {
                                                        runCatching {
                                                            val file = CloudStreamRuntimeShim.downloadCs3Archive(context, p.url, httpClient = httpClient)
                                                            val loaded = CloudStreamRuntimeShim.inspectAndGate(file, allowNativeLibs = false, context = context)
                                                            require(loaded.status == eu.kanade.tachiyomi.extension.external.CloudStreamLoadResult.CompatibilityStatus.LOADED) {
                                                                file.delete()
                                                                "Não foi possível iniciar esta fonte."
                                                            }
                                                            ExternalAddonsStore.installPlugin(
                                                                context,
                                                                InstalledExternalPlugin(
                                                                    id = pluginId,
                                                                    repoId = repo.id,
                                                                    name = p.name,
                                                                    format = "CloudStream",
                                                                    pluginUrl = p.url,
                                                                    version = "v${p.version}",
                                                                    language = p.language,
                                                                    enabled = true,
                                                                    localPath = file.absolutePath,
                                                                    providerNames = loaded.registeredProviders,
                                                                ),
                                                            )
                                                            loaded
                                                        }
                                                    }
                                                    installingId = null
                                                    res.onSuccess { message = "Instalado: ${p.name} (${it.status.name})" }
                                                        .onFailure { message = it.message ?: "Erro instalando ${p.name}" }
                                                }
                                            },
                                        ) { Text(if (installingId == pluginId) "Instalando..." else "Instalar") }
                                    }
                                }
                            }
                        }
                    } else {
                        items(nuvioPlugins, key = { it.id }) { p ->
                            val pluginId = "nuvio:${repo.id}:${p.id}"
                            val installed = installedPlugins.any { it.id == pluginId }
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${p.lang.uppercase()} · v${p.version} · ${p.contentTypes.joinToString(", ").ifBlank { "Streaming" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (installed) {
                                        OutlinedButton(onClick = {
                                            ExternalAddonsStore.uninstallPlugin(context, pluginId)
                                            message = "Removido: ${p.name}"
                                        }) { Text("Desinstalar") }
                                    } else {
                                        Button(
                                            enabled = installingId == null,
                                            onClick = {
                                                installingId = pluginId
                                                message = null
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) {
                                                        runCatching {
                                                            val safeUrl = ExternalUrlGuard.normalizeAndValidate(p.scriptUrl)
                                                            val src = httpClient.newCall(Request.Builder().url(safeUrl).get().build()).execute().use { resp ->
                                                                require(resp.isSuccessful) { "HTTP ${resp.code} baixando plugin JS" }
                                                                resp.body.string()
                                                            }
                                                            NuvioPluginSafety.validateScriptSource(src)
                                                            val dir = File(context.applicationContext.filesDir, "external_ecosystems/nuvio").apply { mkdirs() }
                                                            val file = File(dir, ExternalAddonsStore.nuvioScriptFileName(pluginId, p.id))
                                                            file.writeText(src, Charsets.UTF_8)
                                                            ExternalAddonsStore.installPlugin(
                                                                context,
                                                                InstalledExternalPlugin(
                                                                    id = pluginId,
                                                                    repoId = repo.id,
                                                                    name = p.name,
                                                                    format = "Nuvio JS",
                                                                    pluginUrl = safeUrl,
                                                                    version = p.version,
                                                                    language = p.lang,
                                                                    enabled = true,
                                                                    localPath = file.absolutePath,
                                                                ),
                                                            )
                                                        }
                                                    }
                                                    installingId = null
                                                    res.onSuccess { message = "Instalado: ${p.name}" }
                                                        .onFailure { message = it.message ?: "Erro instalando ${p.name}" }
                                                }
                                            },
                                        ) { Text(if (installingId == pluginId) "Instalando..." else "Instalar") }
                                    }
                                }
                            }
                        }
                    }
                    return@LazyColumn
                }

                if (formatFilter != "Todos" || langFilter != "Todos") {
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (formatFilter != "Todos") {
                                item {
                                    FilterChip(
                                        selected = true,
                                        onClick = {
                                            formatFilter = "Todos"
                                            prefs.edit().putString("filter_format", "Todos").apply()
                                        },
                                        label = { Text("$formatFilter ×") },
                                    )
                                }
                            }
                            if (langFilter != "Todos") {
                                item {
                                    FilterChip(
                                        selected = true,
                                        onClick = {
                                            langFilter = "Todos"
                                            prefs.edit().putString("filter_lang", "Todos").apply()
                                        },
                                        label = { Text("${langFilter.uppercase()} ×") },
                                    )
                                }
                            }
                        }
                    }
                }
                message?.let { msg ->
                    item {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

                // AD04-03 + AD04-04: Standardized search bar + organization chips (parity with Manga/Anime/Novel)
                item {
                    OutlinedTextField(
                        value = repoQuery,
                        onValueChange = { repoQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        placeholder = { Text("Pesquisar extensões...") },
                    )
                }
                item {
                    val sortOrder = listOf("name_asc", "name_desc", "lang", "format")
                    val sortLabel = when (sortMode) {
                        "name_desc" -> "Z → A"
                        "lang" -> "Idioma"
                        "format" -> "Formato"
                        else -> "A → Z"
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            FilterChip(
                                selected = groupByRepo,
                                onClick = {
                                    val next = !groupByRepo
                                    groupByRepo = next
                                    prefs.edit().putBoolean("group_by_repo", next).apply()
                                },
                                leadingIcon = { Icon(Icons.Outlined.Layers, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Agrupar por repositório") },
                            )
                        }
                        item {
                            FilterChip(
                                selected = false,
                                onClick = {
                                    val nextIdx = (sortOrder.indexOf(sortMode) + 1) % sortOrder.size
                                    val next = sortOrder[nextIdx]
                                    sortMode = next
                                    prefs.edit().putString("sort_mode", next).apply()
                                },
                                leadingIcon = { Icon(Icons.Outlined.SortByAlpha, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(sortLabel) },
                            )
                        }
                        item {
                            FilterChip(
                                selected = formatFilter != "Todos" || langFilter != "Todos",
                                onClick = { showFilterDialog = true },
                                leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Filtros") },
                            )
                        }
                        item {
                            FilterChip(
                                selected = false,
                                onClick = { showStoreDialog = true },
                                leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Repositórios") },
                            )
                        }
                    }
                }
                if (addons.size > 1) {
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(
                                    selected = repoFilterId.isBlank(),
                                    onClick = {
                                        repoFilterId = ""
                                        prefs.edit().putString("filter_repo_id", "").apply()
                                    },
                                    label = { Text("Todos (${addons.size})") },
                                )
                            }
                            items(addons, key = { "rf_${it.id}" }) { r ->
                                FilterChip(
                                    selected = repoFilterId == r.id,
                                    onClick = {
                                        val next = if (repoFilterId == r.id) "" else r.id
                                        repoFilterId = next
                                        prefs.edit().putString("filter_repo_id", next).apply()
                                    },
                                    label = { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Instaladas (${addons.size + installedPlugins.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (addons.isNotEmpty() || installedPlugins.isNotEmpty()) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    busy = true
                                    message = "Atualizando addons e plugins..."
                                    scope.launch {
                                        val summary = withContext(Dispatchers.IO) {
                                            var updated = 0
                                            var unchanged = 0
                                            var failed = 0
                                            val curAddons = ExternalAddonsStore.list(context)
                                            val curPlugins = ExternalAddonsStore.listPlugins(context)
                                            val stremioCli = StremioAddonClient()
                                            for (ad in curAddons.filter { it.format == "Stremio" }) {
                                                runCatching {
                                                    val m = stremioCli.fetchManifest(ad.url)
                                                    val refreshed = ad.copy(
                                                        name = m.name.ifBlank { ad.name },
                                                        itemCount = m.catalogs.size.coerceAtLeast(ad.itemCount),
                                                    )
                                                    ExternalAddonsStore.add(context, ad.url, "stremio").getOrThrow()
                                                    if (refreshed.name != ad.name || refreshed.itemCount != ad.itemCount) updated++ else unchanged++
                                                }.onFailure { failed++ }
                                            }
                                            val cs3Manifests = mutableMapOf<String, List<CloudStreamPluginEntry>>()
                                            val nuvioManifests = mutableMapOf<String, List<NuvioPluginEntry>>()
                                            for (repo in curAddons.filter { it.format != "Stremio" }) {
                                                runCatching {
                                                    if (repo.format == "CloudStream") {
                                                        cs3Manifests[repo.id] = CloudStreamRepoParser().fetchRepository(repo.url).plugins
                                                    } else {
                                                        nuvioManifests[repo.id] = NuvioRepoParser().fetchRepository(repo.url).plugins
                                                    }
                                                }
                                            }
                                            for (pl in curPlugins) {
                                                runCatching {
                                                    if (pl.format == "CloudStream") {
                                                        val entry = cs3Manifests[pl.repoId]?.firstOrNull {
                                                            "cs3:${pl.repoId}:${it.internalName}" == pl.id || it.name == pl.name
                                                        }
                                                        val ver = entry?.let { "v${it.version}" } ?: pl.version
                                                        val url = entry?.url ?: pl.pluginUrl
                                                        if (entry != null && ver != pl.version) {
                                                            val tmpFile = CloudStreamRuntimeShim.downloadCs3Archive(context, url, httpClient = httpClient)
                                                            val loaded = CloudStreamRuntimeShim.inspectAndGate(tmpFile, allowNativeLibs = false, context = context)
                                                            require(loaded.status != eu.kanade.tachiyomi.extension.external.CloudStreamLoadResult.CompatibilityStatus.BLOCKED_NATIVE_LIBS) { loaded.message }
                                                            ExternalAddonsStore.installPlugin(
                                                                context,
                                                                pl.copy(pluginUrl = url, version = ver, localPath = tmpFile.absolutePath, providerNames = loaded.registeredProviders),
                                                            )
                                                            updated++
                                                        } else {
                                                            unchanged++
                                                        }
                                                    } else {
                                                        val entry = nuvioManifests[pl.repoId]?.firstOrNull {
                                                            "nuvio:${pl.repoId}:${it.id}" == pl.id || it.name == pl.name
                                                        }
                                                        val ver = entry?.version ?: pl.version
                                                        val url = entry?.scriptUrl ?: pl.pluginUrl
                                                        if (entry != null && ver != pl.version) {
                                                            val safeUrl = ExternalUrlGuard.normalizeAndValidate(url)
                                                            val src = httpClient.newCall(Request.Builder().url(safeUrl).get().build()).execute().use { resp ->
                                                                require(resp.isSuccessful) { "HTTP ${resp.code}" }
                                                                resp.body.string()
                                                            }
                                                            NuvioPluginSafety.validateScriptSource(src)
                                                            val target = File(pl.localPath)
                                                            target.parentFile?.mkdirs()
                                                            val tmp = File(target.parentFile, "${target.name}.tmp")
                                                            tmp.writeText(src, Charsets.UTF_8)
                                                            if (!tmp.renameTo(target)) {
                                                                target.writeText(src, Charsets.UTF_8)
                                                                tmp.delete()
                                                            }
                                                            ExternalAddonsStore.installPlugin(
                                                                context,
                                                                pl.copy(pluginUrl = safeUrl, version = ver),
                                                            )
                                                            updated++
                                                        } else {
                                                            unchanged++
                                                        }
                                                    }
                                                }.onFailure { failed++ }
                                            }
                                            Triple(updated, unchanged, failed)
                                        }
                                        busy = false
                                        message = "Atualização: ${summary.first} atualizado(s), ${summary.second} já atualizado(s), ${summary.third} falha(s)."
                                    }
                                },
                            ) { Text("Atualizar tudo", maxLines = 1, softWrap = false) }
                        }
                    }
                }

                // Format filter lives in the overflow menu (⋮ -> Filtrar)

                // AD04-03: Unified continuous list — 1) Installed addons & plugins, 2) Registered repositories
                val qNorm = repoQuery.trim().lowercase()
                val stremioInstalled = filteredAddons
                    .filter { it.format == "Stremio" && (qNorm.isBlank() || it.name.lowercase().contains(qNorm)) }
                    .let { if (sortMode == "name_desc") it.sortedByDescending { a -> a.name.lowercase() } else it.sortedBy { a -> a.name.lowercase() } }
                val pluginsMatching = filteredPlugins.filter { qNorm.isBlank() || it.name.lowercase().contains(qNorm) }
                val repoAddonsMatching = filteredAddons
                    .filter { it.format != "Stremio" && (qNorm.isBlank() || it.name.lowercase().contains(qNorm)) }
                    .let { if (sortMode == "name_desc") it.sortedByDescending { a -> a.name.lowercase() } else it.sortedBy { a -> a.name.lowercase() } }
                if (stremioInstalled.isEmpty() && pluginsMatching.isEmpty() && repoAddonsMatching.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Nenhuma extensão de Streaming instalada. Use o menu de três pontos no topo para abrir a Loja de extensões.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(onClick = { showStoreDialog = true }) {
                                    Text("Loja de extensões")
                                }
                            }
                        }
                    }
                }
                if (groupByRepo && (stremioInstalled.isNotEmpty() || pluginsMatching.isNotEmpty() || repoAddonsMatching.isNotEmpty())) {
                    val groupedPluginMap = pluginsMatching.groupBy { it.repoId.ifBlank { "unknown" } }
                    val allKeys = (groupedPluginMap.keys + stremioInstalled.map { it.id } + repoAddonsMatching.map { it.id }).distinct()
                        .sortedBy { k -> repoById[k]?.name?.lowercase() ?: k.lowercase() }
                    if (allKeys.size > 1) {
                        val allCollapsed = allKeys.all { it in collapsedRepos }
                        item(key = "grp_expand_all") {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    val next = if (allCollapsed) collapsedRepos - allKeys.toSet() else collapsedRepos + allKeys.toSet()
                                    collapsedRepos = next
                                    prefs.edit().putStringSet("collapsed_repos", next).apply()
                                }) {
                                    Icon(
                                        if (allCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (allCollapsed) "Expandir todos" else "Recolher todos")
                                }
                            }
                        }
                    }
                    allKeys.forEach { repoKey ->
                        val repoMeta = repoById[repoKey]
                        val groupPlugins = groupedPluginMap[repoKey].orEmpty()
                        val isStremio = repoMeta?.format == "Stremio"
                        val isCollapsed = repoKey in collapsedRepos
                        val groupLabel = repoMeta?.name ?: repoKey
                        val groupCount = if (groupPlugins.isNotEmpty()) groupPlugins.size else (repoMeta?.itemCount ?: 0)
                        item(key = "grp_hdr_$repoKey") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = if (isCollapsed) collapsedRepos - repoKey else collapsedRepos + repoKey
                                        collapsedRepos = next
                                        prefs.edit().putStringSet("collapsed_repos", next).apply()
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        if (isCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                                        contentDescription = if (isCollapsed) "Expandir" else "Recolher",
                                    )
                                    Text(
                                        "$groupLabel ($groupCount)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    repoMeta?.format?.let { fmt ->
                                        Text(fmt, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        if (!isCollapsed) {
                            if (isStremio && repoMeta != null) {
                                item(key = "grp_stremio_$repoKey") {
                                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            if (selectionMode) {
                                                Checkbox(
                                                    checked = repoMeta.id in selectedIds,
                                                    onCheckedChange = {
                                                        selectedIds = if (repoMeta.id in selectedIds) selectedIds - repoMeta.id else selectedIds + repoMeta.id
                                                    },
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(repoMeta.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${repoMeta.format} · ${formatItemCount(repoMeta.itemCount)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Switch(checked = repoMeta.enabled, onCheckedChange = { ExternalAddonsStore.toggle(context, repoMeta.id, it) })
                                            TextButton(onClick = { ExternalAddonsStore.remove(context, repoMeta.id) }) { Text("Remover") }
                                        }
                                    }
                                }
                            }
                            itemsIndexed(groupPlugins, key = { idx, plugin -> "grp_pl_${repoKey}_${idx}_${plugin.id}" }) { _, plugin ->
                                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (selectionMode) {
                                            Checkbox(
                                                checked = plugin.id in selectedIds,
                                                onCheckedChange = {
                                                    selectedIds = if (plugin.id in selectedIds) selectedIds - plugin.id else selectedIds + plugin.id
                                                },
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(plugin.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${plugin.format} · ${plugin.language.uppercase()} · ${plugin.version}${if (groupLabel.isNotBlank()) " · $groupLabel" else ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(checked = plugin.enabled, onCheckedChange = { ExternalAddonsStore.togglePlugin(context, plugin.id, it) })
                                        TextButton(onClick = { ExternalAddonsStore.uninstallPlugin(context, plugin.id) }) { Text("Remover") }
                                    }
                                }
                            }
                            if (!isStremio && repoMeta != null && groupPlugins.isEmpty()) {
                                item(key = "grp_repo_open_$repoKey") {
                                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text("${formatItemCount(repoMeta.itemCount)} disponíveis", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            OutlinedButton(onClick = {
                                                openRepo = repoMeta
                                                repoLoading = true
                                                message = null
                                                cs3Plugins = emptyList()
                                                nuvioPlugins = emptyList()
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) {
                                                        runCatching {
                                                            if (repoMeta.format == "CloudStream") {
                                                                CloudStreamRepoParser().fetchRepository(repoMeta.url).plugins to emptyList<NuvioPluginEntry>()
                                                            } else {
                                                                emptyList<CloudStreamPluginEntry>() to NuvioRepoParser().fetchRepository(repoMeta.url).plugins
                                                            }
                                                        }
                                                    }
                                                    repoLoading = false
                                                    res.onSuccess { (cs3, nuv) ->
                                                        cs3Plugins = cs3
                                                        nuvioPlugins = nuv
                                                    }.onFailure { t ->
                                                        message = t.message ?: "Erro abrindo repositório."
                                                    }
                                                }
                                            }) { Text("Abrir repositório") }
                                            TextButton(onClick = { ExternalAddonsStore.remove(context, repoMeta.id) }) { Text("Remover") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                itemsIndexed(stremioInstalled, key = { idx, entry -> "stremio_${idx}_${entry.id}" }) { _, entry ->
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (selectionMode) {
                                Checkbox(
                                    checked = entry.id in selectedIds,
                                    onCheckedChange = {
                                        selectedIds = if (entry.id in selectedIds) selectedIds - entry.id else selectedIds + entry.id
                                    },
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${entry.format} · ${formatItemCount(entry.itemCount)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(entry.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(checked = entry.enabled, onCheckedChange = { ExternalAddonsStore.toggle(context, entry.id, it) })
                            TextButton(onClick = { ExternalAddonsStore.remove(context, entry.id) }) { Text("Remover") }
                        }
                    }
                }
                itemsIndexed(pluginsMatching, key = { idx, plugin -> "plugin_${idx}_${plugin.id}" }) { _, plugin ->
                    val repoName = repoById[plugin.repoId]?.name
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (selectionMode) {
                                Checkbox(
                                    checked = plugin.id in selectedIds,
                                    onCheckedChange = {
                                        selectedIds = if (plugin.id in selectedIds) selectedIds - plugin.id else selectedIds + plugin.id
                                    },
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(plugin.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${plugin.format} · ${plugin.language.uppercase()} · ${plugin.version}${if (!repoName.isNullOrBlank()) " · $repoName" else ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = plugin.enabled, onCheckedChange = { ExternalAddonsStore.togglePlugin(context, plugin.id, it) })
                            TextButton(onClick = { ExternalAddonsStore.uninstallPlugin(context, plugin.id) }) { Text("Remover") }
                        }
                    }
                }
                if (repoAddonsMatching.isNotEmpty()) {
                    item {
                        Text(
                            "Disponíveis nos repositórios (${repoAddonsMatching.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    items(repoAddonsMatching, key = { "repo_${it.id}" }) { entry ->
                        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${entry.format} · ${formatItemCount(entry.itemCount)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(entry.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Switch(checked = entry.enabled, onCheckedChange = { ExternalAddonsStore.toggle(context, entry.id, it) })
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (entry.format == "CloudStream" || entry.format == "Nuvio JS") {
                                        OutlinedButton(onClick = {
                                            openRepo = entry
                                            repoLoading = true
                                            message = null
                                            cs3Plugins = emptyList()
                                            nuvioPlugins = emptyList()
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        if (entry.format == "CloudStream") {
                                                            CloudStreamRepoParser().fetchRepository(entry.url).plugins to emptyList<NuvioPluginEntry>()
                                                        } else {
                                                            emptyList<CloudStreamPluginEntry>() to NuvioRepoParser().fetchRepository(entry.url).plugins
                                                        }
                                                    }
                                                }
                                                repoLoading = false
                                                res.onSuccess { (cs3, nuv) ->
                                                    cs3Plugins = cs3
                                                    nuvioPlugins = nuv
                                                }.onFailure { t ->
                                                    message = t.message ?: "Erro abrindo repositório."
                                                }
                                            }
                                        }) {
                                            Text("Abrir repositório")
                                        }
                                    }
                                    TextButton(onClick = { ExternalAddonsStore.remove(context, entry.id) }) {
                                        Text("Remover")
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        },
    )
}

@Composable
private fun StreamingCatalogCard(
    title: String,
    coverModel: Any?,
    hasCover: Boolean,
    displayMode: LibraryDisplayMode,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val showOverlay = displayMode == LibraryDisplayMode.CompactGrid || !hasCover
    val showBelow = displayMode == LibraryDisplayMode.ComfortableGrid
    Column(
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            if (hasCover) {
                AsyncImage(
                    model = coverModel,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Movie,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            if (showOverlay) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f), Color.Black.copy(alpha = 0.94f)),
                            ),
                        )
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = title,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showBelow) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
            )
        } else {
            Spacer(Modifier.height(2.dp))
        }
    }
}

@Composable
private fun StreamingCatalogListRow(
    title: String,
    subtitle: String,
    coverModel: Any?,
    hasCover: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 48.dp, height = 72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (hasCover) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(Icons.Outlined.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun streamingSourcesTab(onOpenAddonsStore: () -> Unit): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by ExternalAddonsStore.revision.collectAsState()
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val workDetailStyle by uiPreferences.workDetailStyle.collectPrefAsState()
    var savedStreamingIds by remember { mutableStateOf(StreamingLibraryStore.load(context).map { it.itemId }.toSet()) }
    val sourcePrefs = remember { Injekt.get<SourcePreferences>() }
    val streamingDisplayMode by sourcePrefs.sourceDisplayMode.changes().collectAsState(
        initial = sourcePrefs.sourceDisplayMode.get(),
    )
    val enabledStreamingLangs by sourcePrefs.installedSourceLanguages(SourceFilterCategory.STREAMING).changes().collectAsState(
        initial = sourcePrefs.installedSourceLanguages(SourceFilterCategory.STREAMING).get(),
    )
    val disabledStreamingIds by sourcePrefs.disabledSourcesFor(SourceFilterCategory.STREAMING).changes().collectAsState(
        initial = sourcePrefs.disabledSourcesFor(SourceFilterCategory.STREAMING).get(),
    )
    val streamingFormats by sourcePrefs.streamingAllowedFormats.changes().collectAsState(
        initial = sourcePrefs.streamingAllowedFormats.get(),
    )
    val streamingSortMode by sourcePrefs.sourceSortMode(SourceFilterCategory.STREAMING).changes().collectAsState(
        initial = sourcePrefs.sourceSortMode(SourceFilterCategory.STREAMING).get(),
    )
    var showStreamingFilterDialog by remember { mutableStateOf(false) }
    val stremioClient = remember { StremioAddonClient() }
    val allStremioAddons = remember(revision) {
        ExternalAddonsStore.list(context).filter { it.enabled && it.format == "Stremio" }
    }
    val allPlugins = remember(revision) {
        ExternalAddonsStore.listPlugins(context).filter { it.enabled }
    }
    val availableStreamingLangs = remember(allPlugins) {
        (listOf("pt-BR", "pt", "en", "es", "all") + allPlugins.map { LocaleHelper.canonicalizeLanguageCode(it.language) })
            .filter { it.isNotBlank() }
            .distinct()
    }
    val activeStremioAddons = remember(allStremioAddons, disabledStreamingIds, streamingFormats, streamingSortMode, enabledStreamingLangs) {
        val base = allStremioAddons.filter {
            it.id !in disabledStreamingIds &&
                "Stremio" in streamingFormats &&
                SourceLanguageMatcher.matchesInstalledSource("all", enabledStreamingLangs)
        }
        if (streamingSortMode == "name_desc") base.sortedByDescending { it.name.lowercase() }
        else base.sortedBy { it.name.lowercase() }
    }
    val activePlugins = remember(allPlugins, disabledStreamingIds, streamingFormats, streamingSortMode, enabledStreamingLangs) {
        val base = allPlugins.filter {
            it.id !in disabledStreamingIds &&
                it.format in streamingFormats &&
                SourceLanguageMatcher.matchesInstalledSource(it.language.ifBlank { "all" }, enabledStreamingLangs)
        }
        when (streamingSortMode) {
            "name_desc" -> base.sortedByDescending { it.name.lowercase() }
            "lang_asc" -> base.sortedWith(compareBy({ LocaleHelper.canonicalizeLanguageCode(it.language) }, { it.name.lowercase() }))
            else -> base.sortedBy { it.name.lowercase() }
        }
    }

    var selectedSourceKey by remember { mutableStateOf<String?>(null) }
    var selectedManifest by remember { mutableStateOf<StremioManifest?>(null) }
    var selectedCatalog by remember { mutableStateOf<StremioCatalogSpec?>(null) }
    var stremioSkip by remember { mutableStateOf(0) }
    var stremioHasMore by remember { mutableStateOf(false) }
    var selectedPlugin by remember { mutableStateOf<InstalledExternalPlugin?>(null) }
    var stremioItems by remember { mutableStateOf<List<StremioMetaPreview>>(emptyList()) }
    var stremioMeta by remember { mutableStateOf<StremioMetaDetail?>(null) }
    var stremioVideo by remember { mutableStateOf<StremioVideoItem?>(null) }
    var stremioStreams by remember { mutableStateOf<List<StremioStreamItem>>(emptyList()) }

    var cs3Items by remember { mutableStateOf<List<Cs3CatalogItem>>(emptyList()) }
    var cs3Details by remember { mutableStateOf<Cs3LoadDetails?>(null) }
    var cs3DubFilter by remember { mutableStateOf("ALL") }
    var cs3SeasonFilter by remember { mutableStateOf<Int?>(null) }
    var cs3Links by remember { mutableStateOf<List<Cs3StreamLink>>(emptyList()) }

    var sourceListSearch by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var streamingLoadGen by remember { mutableStateOf(0) }
    var streamingLoadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val hasAnyInstalled = allStremioAddons.isNotEmpty() || allPlugins.isNotEmpty()
    val hasAnySource = activeStremioAddons.isNotEmpty() || activePlugins.isNotEmpty()
    val visibleStremioAddons = remember(activeStremioAddons, sourceListSearch) {
        val q = sourceListSearch.trim()
        if (q.isEmpty()) activeStremioAddons
        else activeStremioAddons.filter {
            eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher.matches(q, it.name, it.format, it.id)
        }
    }
    val visiblePlugins = remember(activePlugins, sourceListSearch) {
        val q = sourceListSearch.trim()
        if (q.isEmpty()) activePlugins
        else activePlugins.filter {
            eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher.matches(q, it.name, it.language, it.format, it.id)
        }
    }
    val localStreamingName = stringResource(MR.strings.local_source)
    val othersHeaderLabel = LocaleHelper.getSourceDisplayName("other", context)
    val builtinStreamingItems = remember(sourceListSearch, localStreamingName) {
        val q = sourceListSearch.trim()
        listOf(
            Triple(tachiyomi.source.local.LocalAnimeSource.ID, localStreamingName, eu.kanade.tachiyomi.R.drawable.ic_source_local_nox),
            Triple(eu.kanade.tachiyomi.source.TelegramSource.ID, "Telegram", eu.kanade.tachiyomi.R.drawable.ic_source_telegram),
        ).filter { (id, name, _) ->
            q.isEmpty() || eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher.matches(q, name, "other", id.toString())
        }
    }
    val pinnedStreamingSources by sourcePrefs.pinnedSources.changes().collectAsState(
        initial = sourcePrefs.pinnedSources.get(),
    )

    return TabContent(
        titleRes = MR.strings.label_extensions,
        titleOverride = "Fontes",
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = Icons.Outlined.TravelExplore,
                onClick = { navigator.push(GlobalStreamingSearchScreen(onOpenAddonsStore = onOpenAddonsStore)) },
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = Icons.Outlined.FilterList,
                onClick = { showStreamingFilterDialog = true },
            ),
        ),
        content = { contentPadding, _ ->
            if (showStreamingFilterDialog) {
                AlertDialog(
                    onDismissRequest = { showStreamingFilterDialog = false },
                    title = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Filtrar Streaming", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(
                                onClick = {
                                    val next = when (streamingSortMode) {
                                        "name_asc" -> "name_desc"
                                        "name_desc" -> "lang_asc"
                                        else -> "name_asc"
                                    }
                                    sourcePrefs.sourceSortMode(SourceFilterCategory.STREAMING).set(next)
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    when (streamingSortMode) {
                                        "name_desc" -> "Z→A"
                                        "lang_asc" -> "Idioma"
                                        else -> "A→Z"
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    },
                    text = {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            item {
                                Text("Formatos", style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("Stremio", "Nuvio JS", "CloudStream").forEach { fmt ->
                                        val sel = fmt in streamingFormats
                                        FilterChip(
                                            selected = sel,
                                            onClick = {
                                                val next = if (sel) streamingFormats - fmt else streamingFormats + fmt
                                                sourcePrefs.streamingAllowedFormats.set(next)
                                            },
                                            label = { Text(fmt, maxLines = 1, softWrap = false) },
                                        )
                                    }
                                }
                            }
                            item {
                                Text("Idiomas", style = MaterialTheme.typography.labelLarge)
                            }
                            items(availableStreamingLangs, key = { "st-lang-$it" }) { lang ->
                                val checked = SourceLanguageMatcher.matchesInstalledSource(lang, enabledStreamingLangs)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            sourcePrefs.installedSourceLanguages(SourceFilterCategory.STREAMING).set(
                                                SourceLanguageMatcher.toggleLanguage(
                                                    current = enabledStreamingLangs,
                                                    language = lang,
                                                    availableLanguages = availableStreamingLangs.toSet(),
                                                ),
                                            )
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null)
                                    Text(LocaleHelper.getSourceDisplayName(lang, context), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (hasAnyInstalled) {
                                item {
                                    Text("Visibilidade (sem desinstalar)", style = MaterialTheme.typography.labelLarge)
                                }
                                items(allStremioAddons, key = { "st-vis-${it.id}" }) { entry ->
                                    val visible = entry.id !in disabledStreamingIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val next = if (visible) disabledStreamingIds + entry.id else disabledStreamingIds - entry.id
                                                sourcePrefs.disabledSourcesFor(SourceFilterCategory.STREAMING).set(next)
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = visible, onCheckedChange = null)
                                        Text("${entry.name} (Stremio)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                items(allPlugins, key = { "pl-vis-${it.id}" }) { plugin ->
                                    val visible = plugin.id !in disabledStreamingIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val next = if (visible) disabledStreamingIds + plugin.id else disabledStreamingIds - plugin.id
                                                sourcePrefs.disabledSourcesFor(SourceFilterCategory.STREAMING).set(next)
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = visible, onCheckedChange = null)
                                        Text("${plugin.name} (${plugin.format})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(onClick = { showStreamingFilterDialog = false }) { Text("Fechar") }
                    },
                    dismissButton = {
                        TextButton(onClick = { sourcePrefs.resetInstalledSourceFilters(SourceFilterCategory.STREAMING) }) {
                            Text("Restaurar padrões", maxLines = 1, softWrap = false)
                        }
                    },
                )
            }
            val layoutDirection = LocalLayoutDirection.current
            BackHandler(enabled = selectedManifest != null || selectedPlugin != null) {
                streamingLoadJob?.cancel()
                streamingLoadGen++
                when {
                    stremioMeta != null -> {
                        stremioMeta = null; stremioStreams = emptyList(); stremioVideo = null
                    }
                    cs3Details != null -> {
                        cs3Details = null; cs3Links = emptyList(); cs3DubFilter = "ALL"; cs3SeasonFilter = null
                    }
                    else -> {
                        selectedSourceKey = null
                        selectedManifest = null
                        selectedCatalog = null
                        stremioSkip = 0
                        stremioHasMore = false
                        selectedPlugin = null
                        stremioItems = emptyList(); stremioMeta = null; stremioStreams = emptyList()
                        cs3Items = emptyList(); cs3Details = null; cs3Links = emptyList()
                        loading = false
                        statusMsg = null
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        top = contentPadding.calculateTopPadding(),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                    ),
            ) {
                if (selectedManifest == null && selectedPlugin == null) {
                    eu.kanade.presentation.components.SourcesSearchBox(
                        searchQuery = sourceListSearch.ifEmpty { null },
                        onChangeSearchQuery = { sourceListSearch = it.orEmpty() },
                        placeholderText = stringResource(MR.strings.action_search_for_source),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (selectedManifest == null && selectedPlugin == null) {
                        if (!hasAnySource && hasAnyInstalled) {
                            item(key = "streaming-filtered-hint") {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text("Nenhuma fonte online visível com os filtros atuais", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Altere os idiomas, formatos ou visibilidade no botão de filtro acima ou restaure os padrões.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { showStreamingFilterDialog = true }) { Text("Abrir filtros") }
                                            OutlinedButton(onClick = { sourcePrefs.resetInstalledSourceFilters(SourceFilterCategory.STREAMING) }) {
                                                Text("Restaurar padrões")
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (!hasAnySource && sourceListSearch.isBlank()) {
                            item(key = "streaming-empty-online") {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text("Nenhuma fonte online de Streaming ativa", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Adicione um repositório ou instale extensões na aba Extensões.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Button(onClick = onOpenAddonsStore) {
                                            Text("Abrir Extensões")
                                        }
                                    }
                                }
                            }
                        } else if (visibleStremioAddons.isEmpty() && visiblePlugins.isEmpty() && builtinStreamingItems.isEmpty() && sourceListSearch.isNotBlank()) {
                            item(key = "streaming-search-empty") {
                                Text(
                                    text = "Nenhuma fonte encontrada",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 24.dp),
                                )
                            }
                        }
                        items(visibleStremioAddons, key = { "card-st-${it.id}" }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedSourceKey = entry.id
                                    selectedPlugin = null
                                    cs3Items = emptyList(); cs3Details = null; cs3Links = emptyList()
                                    stremioMeta = null; stremioStreams = emptyList()
                                    loading = true; statusMsg = null
                                    streamingLoadJob?.cancel()
                                    val myGen = ++streamingLoadGen
                                    streamingLoadJob = scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val m = stremioClient.fetchManifest(entry.url)
                                                val browsable = m.browsableCatalogs()
                                                val cat = browsable.firstOrNull() ?: m.catalogs.firstOrNull()
                                                val list = if (cat != null && !cat.requiresSearch) {
                                                    stremioClient.fetchCatalog(m, cat.type, cat.id)
                                                } else {
                                                    emptyList()
                                                }
                                                Triple(m, cat, list)
                                            }
                                        }
                                        if (myGen != streamingLoadGen) return@launch
                                        loading = false
                                        res.onSuccess { (m, cat, list) ->
                                            selectedManifest = m
                                            selectedCatalog = cat
                                            stremioItems = list
                                            stremioSkip = list.size
                                            stremioHasMore = cat?.supportsSkip == true && list.size >= 15
                                        }.onFailure { statusMsg = "Não foi possível iniciar esta fonte." }
                                    }
                                },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(entry.name.take(1).uppercase(), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("Multilíngue · ${entry.format}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        items(visiblePlugins, key = { "card-pl-${it.id}" }) { plugin ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedSourceKey = plugin.id
                                    selectedManifest = null
                                    selectedPlugin = plugin
                                    stremioItems = emptyList(); stremioMeta = null; stremioStreams = emptyList()
                                    cs3Items = emptyList(); cs3Details = null; cs3Links = emptyList()
                                    loading = true; statusMsg = null
                                    streamingLoadJob?.cancel()
                                    val myGen = ++streamingLoadGen
                                    streamingLoadJob = scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                if (plugin.format == "CloudStream") {
                                                    val provider = CloudStreamRuntimeShim.ensureCs3PluginLoaded(
                                                        context = context,
                                                        localPath = plugin.localPath,
                                                        providerNames = plugin.providerNames,
                                                        fallbackName = plugin.name,
                                                    ) ?: error("Não foi possível iniciar esta fonte.")
                                                    CloudStreamRuntimeShim.fetchMainPageOrSearch(provider, query = null, page = 1)
                                                } else {
                                                    val script = File(plugin.localPath).readText(Charsets.UTF_8)
                                                    NuvioJsRuntime(plugin.id, context = context).use { rt ->
                                                        rt.loadPlugin(script)
                                                        val raw = rt.evaluateAsync("(typeof getCatalog === 'function' ? getCatalog() : (typeof getHome === 'function' ? getHome() : Promise.resolve([])))")
                                                        parseNuvioCatalog(raw)
                                                    }
                                                }
                                            }
                                        }
                                        if (myGen != streamingLoadGen) return@launch
                                        loading = false
                                        res.onSuccess { cs3Items = it }
                                            .onFailure { statusMsg = "Não foi possível iniciar esta fonte." }
                                    }
                                },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(plugin.name.take(1).uppercase(), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(plugin.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${LocaleHelper.getSourceDisplayName(plugin.language.ifBlank { "all" }, context)} · ${plugin.format}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        if (builtinStreamingItems.isNotEmpty()) {
                            item(key = "streaming-header-other") {
                                Text(
                                    text = othersHeaderLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                                )
                            }
                            items(builtinStreamingItems, key = { (id, _, _) -> "builtin-st-$id" }) { (sourceId, name, iconRes) ->
                                val isPinned = sourceId.toString() in pinnedStreamingSources
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        navigator.push(
                                            eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen(sourceId, ""),
                                        )
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        androidx.compose.foundation.Image(
                                            painter = androidx.compose.ui.res.painterResource(iconRes),
                                            contentDescription = name,
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(12.dp)),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                name,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                othersHeaderLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        androidx.compose.material3.IconButton(
                                            onClick = {
                                                val key = sourceId.toString()
                                                val next = if (isPinned) pinnedStreamingSources - key else pinnedStreamingSources + key
                                                sourcePrefs.pinnedSources.set(next)
                                            },
                                        ) {
                                            Icon(
                                                imageVector = if (isPinned) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                                contentDescription = if (isPinned) "Desafixar" else "Fixar",
                                                tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val isInWorkDetails = stremioMeta != null || cs3Details != null
                        if (!isInWorkDetails) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(onClick = {
                                        selectedSourceKey = null
                                        selectedManifest = null
                                        selectedCatalog = null
                                        stremioSkip = 0
                                        stremioHasMore = false
                                        selectedPlugin = null
                                        stremioItems = emptyList(); stremioMeta = null; stremioStreams = emptyList()
                                        cs3Items = emptyList(); cs3Details = null; cs3Links = emptyList()
                                        statusMsg = null
                                    }) { Text("← Fontes", color = MaterialTheme.colorScheme.onSurface) }
                                    Text(
                                        selectedManifest?.name ?: selectedPlugin?.name.orEmpty(),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        } else {
                            item(key = "streaming-details-native-back") {
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        when {
                                            stremioMeta != null -> {
                                                stremioMeta = null; stremioStreams = emptyList(); stremioVideo = null
                                            }
                                            cs3Details != null -> {
                                                cs3Details = null; cs3Links = emptyList(); cs3DubFilter = "ALL"; cs3SeasonFilter = null
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = "Voltar",
                                    )
                                }
                            }
                        }
                    }

                    if ((selectedManifest != null && stremioMeta == null) || (selectedPlugin != null && cs3Details == null)) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = search,
                                    onValueChange = { search = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text("Buscar") },
                                )
                                OutlinedButton(
                                    enabled = !loading,
                                    onClick = {
                                        loading = true; statusMsg = null
                                        val q = search.trim()
                                        val manifest = selectedManifest
                                        val plugin = selectedPlugin
                                        streamingLoadJob?.cancel()
                                        val myGen = ++streamingLoadGen
                                        streamingLoadJob = scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    if (manifest != null) {
                                                        if (q.isNotBlank()) {
                                                            val searchCats = manifest.searchCatalogs()
                                                            val targetCats = if (searchCats.isNotEmpty()) searchCats else listOfNotNull(selectedCatalog ?: manifest.browsableCatalogs().firstOrNull())
                                                            val merged = linkedMapOf<String, StremioMetaPreview>()
                                                            targetCats.forEach { sc ->
                                                                runCatching { stremioClient.fetchCatalog(manifest, sc.type, sc.id, q) }
                                                                    .getOrDefault(emptyList())
                                                                    .forEach { merged.putIfAbsent("${it.type}:${it.id}", it) }
                                                            }
                                                            Triple("stremio_search", merged.values.toList(), emptyList<Cs3CatalogItem>())
                                                        } else {
                                                            val cat = selectedCatalog ?: manifest.browsableCatalogs().firstOrNull()
                                                                ?: error("Addon sem catálogo disponível.")
                                                            val fetched = stremioClient.fetchCatalog(manifest, cat.type, cat.id)
                                                            Triple("stremio_cat:${cat.supportsSkip}", fetched, emptyList<Cs3CatalogItem>())
                                                        }
                                                    } else if (plugin != null && plugin.format == "CloudStream") {
                                                        val provider = CloudStreamRuntimeShim.ensureCs3PluginLoaded(
                                                            context = context,
                                                            localPath = plugin.localPath,
                                                            providerNames = plugin.providerNames,
                                                            fallbackName = plugin.name,
                                                        ) ?: error("Não foi possível iniciar esta fonte.")
                                                        Triple("cs3", emptyList<StremioMetaPreview>(), CloudStreamRuntimeShim.fetchMainPageOrSearch(provider, q.ifBlank { null }, 1))
                                                    } else if (plugin != null) {
                                                        val script = File(plugin.localPath).readText(Charsets.UTF_8)
                                                        val list = NuvioJsRuntime(plugin.id, context = context).use { rt ->
                                                            rt.loadPlugin(script)
                                                            val escaped = Json.encodeToString(q)
                                                            val raw = rt.evaluateAsync("(typeof search === 'function' ? search($escaped) : Promise.resolve([]))")
                                                            parseNuvioCatalog(raw)
                                                        }
                                                        Triple("nuvio", emptyList<StremioMetaPreview>(), list)
                                                    } else {
                                                        Triple("none", emptyList(), emptyList())
                                                    }
                                                }
                                            }
                                            if (myGen != streamingLoadGen) return@launch
                                            loading = false
                                            res.onSuccess { (mode, sList, cList) ->
                                                when {
                                                    mode == "stremio_search" -> {
                                                        stremioMeta = null; stremioStreams = emptyList()
                                                        stremioItems = sList
                                                        stremioHasMore = false
                                                    }
                                                    mode.startsWith("stremio_cat:") -> {
                                                        stremioMeta = null; stremioStreams = emptyList()
                                                        stremioItems = sList
                                                        stremioSkip = sList.size
                                                        stremioHasMore = mode.endsWith("true") && sList.size >= 15
                                                    }
                                                    mode == "cs3" || mode == "nuvio" -> {
                                                        cs3Details = null; cs3Links = emptyList()
                                                        cs3Items = cList
                                                    }
                                                }
                                            }.onFailure { statusMsg = it.message ?: "Erro na busca." }
                                        }
                                    },
                                ) {
                                    Text("Buscar")
                                }
                            }
                        }
                    }

                    statusMsg?.let { msg ->
                        item { Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }

                    if (loading) {
                        item { Text("Carregando...", style = MaterialTheme.typography.bodySmall) }
                    }

                    if (selectedManifest != null) {
                        val activeManifest = selectedManifest!!
                        val meta = stremioMeta
                        if (meta != null) {
                            val streamCandidates = stremioStreams.filter { it.url.isNotBlank() }.map { cand ->
                                StreamCandidate(
                                    url = cand.url,
                                    label = buildString {
                                        if (cand.name.isNotBlank()) append(cand.name)
                                        if (cand.qualityLabel.isNotBlank() && !cand.name.contains(cand.qualityLabel, ignoreCase = true)) {
                                            if (isNotEmpty()) append(" • ")
                                            append(cand.qualityLabel)
                                        }
                                        val cleanTitle = cand.title.replace("\n", " • ").trim()
                                        if (cleanTitle.isNotBlank() && cleanTitle != cand.name) {
                                            if (isNotEmpty()) append(" — ")
                                            append(cleanTitle.take(64))
                                        }
                                    }.ifBlank { cand.title },
                                    headers = cand.headers,
                                    subtitles = cand.subtitles.map { it.url },
                                )
                            }
                            item {
                                val streamLibKey = "${activeManifest.id}:${meta.type}:${meta.id}"
                                val isSavedInLib = streamLibKey in savedStreamingIds
                                val detailCover = meta.poster.ifBlank { meta.background }
                                val isCinematic = workDetailStyle == "cinematic"
                                val isCentered = workDetailStyle == "centered"
                                val isCompact = workDetailStyle == "compact"
                                val isNoxOriginal = workDetailStyle == "nox" || workDetailStyle.isBlank() || (!isCinematic && !isCentered && !isCompact)
                                val styleLabel = when {
                                    isCentered -> "Centralizado"
                                    isCompact -> "Compacto"
                                    isCinematic -> "Cinematográfico"
                                    else -> "Nox Original"
                                }
                                val cycleStyle: () -> Unit = {
                                    val next = when {
                                        isNoxOriginal -> "cinematic"
                                        isCinematic -> "centered"
                                        isCentered -> "compact"
                                        else -> "nox"
                                    }
                                    uiPreferences.workDetailStyle.set(next)
                                }
                                val toggleLibrary: () -> Unit = {
                                    val current = StreamingLibraryStore.load(context).toMutableList()
                                    if (current.any { it.itemId == streamLibKey }) {
                                        current.removeAll { it.itemId == streamLibKey }
                                    } else {
                                        current.add(
                                            StreamingMigrationRecord(
                                                itemId = streamLibKey,
                                                sourceId = activeManifest.id,
                                                sourceName = activeManifest.name,
                                                sourceFormat = "Stremio",
                                                title = meta.name,
                                                mediaType = meta.type.ifBlank { "movie" },
                                                posterUrl = detailCover,
                                                favorite = true,
                                                watchedEpisodes = 0,
                                            ),
                                        )
                                    }
                                    StreamingLibraryStore.save(context, current)
                                    savedStreamingIds = current.map { it.itemId }.toSet()
                                }
                                val actionRow: @Composable (Boolean) -> Unit = { centeredRow ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = if (centeredRow) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedButton(
                                            onClick = toggleLibrary,
                                            shape = RoundedCornerShape(999.dp),
                                            border = if (isSavedInLib) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (isSavedInLib) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = if (isSavedInLib) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (isSavedInLib) "Na biblioteca" else "Biblioteca", maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                                val baseColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                val canopyBrush = Brush.verticalGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                                        baseColor,
                                    ),
                                )
                                Surface(
                                    shape = RoundedCornerShape(if (isCompact) 14.dp else 20.dp),
                                    color = if (isNoxOriginal) Color.Transparent else baseColor,
                                    border = if (isNoxOriginal) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(if (isCinematic || isNoxOriginal) Modifier.background(canopyBrush) else Modifier),
                                    ) {
                                        if (isCentered) {
                                            Column(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                if (detailCover.isNotBlank()) {
                                                    AsyncImage(
                                                        model = ImageRequest.Builder(context).data(detailCover).build(),
                                                        contentDescription = meta.name,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .size(width = 124.dp, height = 186.dp)
                                                            .clip(RoundedCornerShape(14.dp)),
                                                    )
                                                }
                                                Text(
                                                    meta.name,
                                                    style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    textAlign = TextAlign.Center,
                                                )
                                                if (meta.genres.isNotEmpty()) {
                                                    Text(
                                                        meta.genres.take(5).joinToString(" • "),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                                if (meta.description.isNotBlank()) {
                                                    Text(
                                                        meta.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                                stremioVideo?.let {
                                                    Text("Selecionado: ${it.title}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                                                }
                                                actionRow(true)
                                            }
                                        } else {
                                            val coverW = if (isCompact) 84.dp else 112.dp
                                            val coverH = if (isCompact) 126.dp else 168.dp
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = if (isCompact) 12.dp else 16.dp,
                                                        end = if (isCompact) 12.dp else 16.dp,
                                                        top = if (isCinematic) 28.dp else 12.dp,
                                                        bottom = if (isCompact) 12.dp else 16.dp,
                                                    ),
                                                verticalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 14.dp), modifier = Modifier.fillMaxWidth()) {
                                                    if (detailCover.isNotBlank()) {
                                                        AsyncImage(
                                                            model = ImageRequest.Builder(context).data(detailCover).build(),
                                                            contentDescription = meta.name,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier
                                                                .size(width = coverW, height = coverH)
                                                                .clip(RoundedCornerShape(if (isCompact) 10.dp else 14.dp)),
                                                        )
                                                    }
                                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (isCompact) 4.dp else 6.dp)) {
                                                        Text(
                                                            meta.name,
                                                            style = if (isCompact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                                                            fontWeight = FontWeight.Bold,
                                                        )
                                                        if (meta.genres.isNotEmpty()) {
                                                            Text(
                                                                meta.genres.take(if (isCompact) 3 else 5).joinToString(" • "),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.primary,
                                                            )
                                                        }
                                                        if (meta.description.isNotBlank()) {
                                                            Text(
                                                                meta.description,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                maxLines = if (isCompact) 3 else 8,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                        stremioVideo?.let {
                                                            Text("Selecionado: ${it.title}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                                                        }
                                                    }
                                                }
                                                actionRow(false)
                                            }
                                        }
                                    }
                                }
                            }
                            if (streamCandidates.isNotEmpty() || stremioStreams.isNotEmpty()) {
                                item {
                                    Text(
                                        "Fontes e qualidades (${stremioStreams.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                            items(stremioStreams) { s ->
                                val displayLabel = buildString {
                                    if (s.name.isNotBlank()) append(s.name)
                                    if (s.qualityLabel.isNotBlank() && !s.name.contains(s.qualityLabel, ignoreCase = true)) {
                                        if (isNotEmpty()) append(" • ")
                                        append(s.qualityLabel)
                                    }
                                    if (s.audioLanguages.isNotEmpty()) {
                                        if (isNotEmpty()) append(" • ")
                                        append(s.audioLanguages.joinToString("/"))
                                    }
                                }.ifBlank { s.title.lineSequence().firstOrNull().orEmpty().ifBlank { "Stream" } }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (s.url.isNotBlank()) {
                                            context.startActivity(
                                                ExternalStreamPlayerActivity.newIntent(
                                                    context = context,
                                                    url = s.url,
                                                    title = ExternalStreamPlayerPolicy.dedupePlayerTitle(meta.name, stremioVideo?.title),
                                                    headers = s.headers,
                                                    subtitles = s.subtitles.map { it.url },
                                                    candidates = streamCandidates,
                                                    streamKey = "${activeManifest.id}:${meta.id}:${stremioVideo?.id ?: "movie"}",
                                                    coverUrl = meta.poster.ifBlank { meta.background },
                                                ),
                                            )
                                        } else {
                                            statusMsg = s.unsupportedReason ?: "Fonte requer Debrid ou motor P2P desativado por padrão."
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        androidx.compose.material3.Icon(
                                            Icons.Outlined.PlayArrow,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(displayLabel, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (s.title.isNotBlank()) {
                                                Text(s.title.replace("\n", " • "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (s.isTorrentInfoHash) {
                                                Text("Magnet/P2P (requer Debrid ou consentimento P2P)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                            itemsIndexed(meta.videos, key = { idx, v -> "stremio_vid_${idx}_${v.id}" }) { _, v ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        stremioVideo = v
                                        loading = true
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { runCatching { stremioClient.fetchStreams(activeManifest, meta.type, v.id) } }
                                            loading = false
                                            res.onSuccess { stremioStreams = it }.onFailure { statusMsg = it.message }
                                        }
                                    },
                                ) {
                                    Text(v.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                                }
                            }
                        } else {
                            // AD03-02: Catalog / category selector chips matching Desktop StreamingView
                            val browsableCats = activeManifest.browsableCatalogs()
                            if (browsableCats.size > 1) {
                                item(key = "stremio-catalog-chips") {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        itemsIndexed(browsableCats, key = { idx, c -> "cat_${idx}_${c.type}_${c.id}" }) { _, cat ->
                                            val sel = selectedCatalog?.id == cat.id && selectedCatalog?.type == cat.type
                                            val catLabel = cat.name.ifBlank { "${cat.id} (${cat.type})" }
                                            FilterChip(
                                                selected = sel,
                                                onClick = {
                                                    selectedCatalog = cat
                                                    loading = true
                                                    statusMsg = null
                                                    streamingLoadJob?.cancel()
                                                    val myGen = ++streamingLoadGen
                                                    streamingLoadJob = scope.launch {
                                                        val res = withContext(Dispatchers.IO) {
                                                            runCatching { stremioClient.fetchCatalog(activeManifest, cat.type, cat.id) }
                                                        }
                                                        if (myGen != streamingLoadGen) return@launch
                                                        loading = false
                                                        res.onSuccess { list ->
                                                            stremioItems = list
                                                            stremioSkip = list.size
                                                            stremioHasMore = cat.supportsSkip && list.size >= 15
                                                        }.onFailure { statusMsg = it.message ?: "Falha carregando catálogo." }
                                                    }
                                                },
                                                label = { Text(catLabel, maxLines = 1, softWrap = false) },
                                            )
                                        }
                                    }
                                }
                            }
                            // R16 §08: Unified display-mode chip reusing SourcePreferences.sourceDisplayMode
                            item(key = "stremio-display-mode-row") {
                                val modeLabel = when (streamingDisplayMode) {
                                    LibraryDisplayMode.ComfortableGrid -> "Exibição: Confortável"
                                    LibraryDisplayMode.CoverOnlyGrid -> "Exibição: Só capas"
                                    LibraryDisplayMode.List -> "Exibição: Lista"
                                    else -> "Exibição: Compacta"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            val next = when (streamingDisplayMode) {
                                                LibraryDisplayMode.CompactGrid -> LibraryDisplayMode.ComfortableGrid
                                                LibraryDisplayMode.ComfortableGrid -> LibraryDisplayMode.CoverOnlyGrid
                                                LibraryDisplayMode.CoverOnlyGrid -> LibraryDisplayMode.List
                                                else -> LibraryDisplayMode.CompactGrid
                                            }
                                            sourcePrefs.sourceDisplayMode.set(next)
                                        },
                                        label = { Text(modeLabel, maxLines = 1, softWrap = false) },
                                    )
                                }
                            }
                            // R16 §08: Configurable titles across all 4 modes (2 cols phone / 4 cols tablet)
                            val isWide = context.resources.configuration.screenWidthDp >= 600
                            val cols = if (streamingDisplayMode == LibraryDisplayMode.List) 1 else if (isWide) 4 else 2
                            val rows = stremioItems.chunked(cols)
                            itemsIndexed(rows, key = { rIdx, row -> "stremio_row_${rIdx}_${row.firstOrNull()?.id}" }) { _, rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    rowItems.forEach { preview ->
                                        val coverUrl = preview.bestPosterUrl()
                                        val openStremioItem = {
                                            navigator.push(
                                                StreamingDetailScreen(
                                                    sourceFormat = "Stremio",
                                                    providerId = activeManifest.id,
                                                    providerName = activeManifest.name,
                                                    providerUrl = activeManifest.manifestUrl,
                                                    metaType = preview.type.ifBlank { "movie" },
                                                    itemId = preview.id,
                                                    initialTitle = preview.name,
                                                    initialPoster = coverUrl,
                                                ),
                                            )
                                            Unit
                                        }
                                        val model = ImageRequest.Builder(context).data(coverUrl).build()
                                        if (streamingDisplayMode == LibraryDisplayMode.List) {
                                            StreamingCatalogListRow(
                                                title = preview.name,
                                                subtitle = listOfNotNull(preview.type.takeIf(String::isNotBlank), activeManifest.name.takeIf(String::isNotBlank)).joinToString(" · "),
                                                coverModel = model,
                                                hasCover = coverUrl.isNotBlank(),
                                                onClick = openStremioItem,
                                            )
                                        } else {
                                            StreamingCatalogCard(
                                                title = preview.name,
                                                coverModel = model,
                                                hasCover = coverUrl.isNotBlank(),
                                                displayMode = streamingDisplayMode,
                                                modifier = Modifier.weight(1f),
                                                onClick = openStremioItem,
                                            )
                                        }
                                    }
                                    repeat(cols - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                            if (stremioHasMore && selectedCatalog != null && !loading) {
                                item(key = "stremio-load-more") {
                                    OutlinedButton(
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            val cat = selectedCatalog ?: return@OutlinedButton
                                            loading = true
                                            streamingLoadJob?.cancel()
                                            val myGen = ++streamingLoadGen
                                            streamingLoadJob = scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    runCatching { stremioClient.fetchCatalog(activeManifest, cat.type, cat.id, skip = stremioSkip) }
                                                }
                                                if (myGen != streamingLoadGen) return@launch
                                                loading = false
                                                res.onSuccess { more ->
                                                    val existingIds = stremioItems.map { "${it.type}:${it.id}" }.toSet()
                                                    val fresh = more.filterNot { "${it.type}:${it.id}" in existingIds }
                                                    stremioItems = stremioItems + fresh
                                                    stremioSkip += more.size
                                                    stremioHasMore = fresh.isNotEmpty() && more.size >= 10
                                                }.onFailure { statusMsg = it.message }
                                            }
                                        },
                                    ) {
                                        Text("Carregar mais")
                                    }
                                }
                            }
                        }
                    } else if (selectedPlugin != null) {
                        val plugin = selectedPlugin!!
                        val details = cs3Details
                        if (details != null) {
                            item {
                                val dubOptions = details.episodes.mapNotNull { it.dubStatus?.takeIf(String::isNotBlank) }.distinct()
                                val seasonOptions = details.episodes.mapNotNull { it.season }.distinct().sorted()
                                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(details.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                        }
                                        if (details.plot.isNotBlank()) Text(details.plot, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (dubOptions.size > 1) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                androidx.compose.material3.FilterChip(selected = cs3DubFilter == "ALL", onClick = { cs3DubFilter = "ALL" }, label = { Text("Todos") })
                                                dubOptions.forEach { d ->
                                                    val lbl = if (d.contains("Dub", ignoreCase = true)) "Dublado" else if (d.contains("Sub", ignoreCase = true)) "Legendado" else d
                                                    androidx.compose.material3.FilterChip(selected = cs3DubFilter == d, onClick = { cs3DubFilter = d }, label = { Text(lbl) })
                                                }
                                            }
                                        }
                                        if (seasonOptions.size > 1) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                androidx.compose.material3.FilterChip(selected = cs3SeasonFilter == null, onClick = { cs3SeasonFilter = null }, label = { Text("Todas temp.") })
                                                seasonOptions.forEach { sn ->
                                                    androidx.compose.material3.FilterChip(selected = cs3SeasonFilter == sn, onClick = { cs3SeasonFilter = sn }, label = { Text("T$sn") })
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            items(cs3Links) { link ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        val hdrs = buildMap {
                                            putAll(link.headers)
                                            if (link.referer.isNotBlank() && keys.none { it.equals("referer", ignoreCase = true) }) {
                                                put("Referer", link.referer)
                                            }
                                        }
                                        context.startActivity(
                                            ExternalStreamPlayerActivity.newIntent(
                                                context = context,
                                                url = link.url,
                                                title = ExternalStreamPlayerPolicy.dedupePlayerTitle(details.name, link.name),
                                                headers = hdrs,
                                                subtitles = link.subtitles.map { it.second },
                                                coverUrl = details.posterUrl,
                                            ),
                                        )
                                    },
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text("${link.name} (${link.source})", fontWeight = FontWeight.Medium)
                                        Text(if (link.isM3u8) "HLS Stream" else "Vídeo direto", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            val filteredEps = details.episodes.filter { ep ->
                                (cs3DubFilter == "ALL" || ep.dubStatus == cs3DubFilter) &&
                                    (cs3SeasonFilter == null || ep.season == cs3SeasonFilter)
                            }
                            itemsIndexed(filteredEps, key = { idx, ep -> "cs3_ep_${idx}_${ep.dubStatus}_${ep.data}" }) { _, ep ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        loading = true
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    if (plugin.format == "CloudStream") {
                                                        val provider = CloudStreamRuntimeShim.ensureCs3PluginLoaded(
                                                            context = context,
                                                            localPath = plugin.localPath,
                                                            providerNames = plugin.providerNames,
                                                            fallbackName = plugin.name,
                                                        ) ?: error("Não foi possível iniciar esta fonte.")
                                                        CloudStreamRuntimeShim.loadLinks(provider, ep.data)
                                                    } else {
                                                        val script = File(plugin.localPath).readText(Charsets.UTF_8)
                                                        NuvioJsRuntime(plugin.id, context = context).use { rt ->
                                                            rt.loadPlugin(script)
                                                            val arg = Json.encodeToString(ep.data)
                                                            val normMt = if (details.type.equals("movie", true)) "movie" else "tv"
                                                            val sArg = ep.season?.toString() ?: "null"
                                                            val eArg = ep.episode?.toString() ?: "null"
                                                            val raw = rt.evaluateAsync("(function(){ var f=(typeof module!=='undefined'&&module&&module.exports&&module.exports.getStreams)||(typeof exports!=='undefined'&&exports&&exports.getStreams)||globalThis.getStreams; return typeof f==='function' ? f($arg,'$normMt',$sArg,$eArg) : []; })()")
                                                            parseNuvioStreams(raw)
                                                        }
                                                    }
                                                }
                                            }
                                            loading = false
                                            res.onSuccess { links ->
                                                cs3Links = links
                                                if (links.isEmpty()) statusMsg = "Nenhum stream retornado para ${ep.name}."
                                            }.onFailure { statusMsg = it.message }
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(ep.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val dubLbl = when {
                                            ep.dubStatus.isNullOrBlank() -> null
                                            ep.dubStatus.contains("Dub", ignoreCase = true) -> "Dublado"
                                            ep.dubStatus.contains("Sub", ignoreCase = true) -> "Legendado"
                                            else -> ep.dubStatus
                                        }
                                        if (dubLbl != null) {
                                            Text(
                                                dubLbl,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(start = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // R16 §08: Unified display-mode chip reusing SourcePreferences.sourceDisplayMode
                            item(key = "cs3-display-mode-row") {
                                val modeLabel = when (streamingDisplayMode) {
                                    LibraryDisplayMode.ComfortableGrid -> "Exibição: Confortável"
                                    LibraryDisplayMode.CoverOnlyGrid -> "Exibição: Só capas"
                                    LibraryDisplayMode.List -> "Exibição: Lista"
                                    else -> "Exibição: Compacta"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            val next = when (streamingDisplayMode) {
                                                LibraryDisplayMode.CompactGrid -> LibraryDisplayMode.ComfortableGrid
                                                LibraryDisplayMode.ComfortableGrid -> LibraryDisplayMode.CoverOnlyGrid
                                                LibraryDisplayMode.CoverOnlyGrid -> LibraryDisplayMode.List
                                                else -> LibraryDisplayMode.CompactGrid
                                            }
                                            sourcePrefs.sourceDisplayMode.set(next)
                                        },
                                        label = { Text(modeLabel, maxLines = 1, softWrap = false) },
                                    )
                                }
                            }
                            // R16 §08: Configurable titles for CloudStream / Nuvio JS matching Stremio & Library (2 cols phone / 4 cols tablet)
                            val isWideCs = context.resources.configuration.screenWidthDp >= 600
                            val colsCs = if (streamingDisplayMode == LibraryDisplayMode.List) 1 else if (isWideCs) 4 else 2
                            val rowsCs = cs3Items.chunked(colsCs)
                            itemsIndexed(rowsCs, key = { rIdx, row -> "cs3_row_${rIdx}_${row.firstOrNull()?.url}" }) { _, rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    rowItems.forEach { item ->
                                        val ref = remember(item.url) {
                                            runCatching {
                                                val u = java.net.URI(item.url)
                                                if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else null
                                            }.getOrNull()
                                        }
                                        val imgModel = remember(item.posterUrl, ref) {
                                            ImageRequest.Builder(context)
                                                .data(item.posterUrl)
                                                .apply {
                                                    if (!ref.isNullOrBlank()) {
                                                        httpHeaders(NetworkHeaders.Builder().set("Referer", ref).build())
                                                    }
                                                }
                                                .build()
                                        }
                                        val openCs3Item = {
                                            navigator.push(
                                                StreamingDetailScreen(
                                                    sourceFormat = plugin.format,
                                                    providerId = plugin.id,
                                                    providerName = plugin.name,
                                                    providerUrl = "",
                                                    metaType = if (plugin.format == "CloudStream") "series" else "movie",
                                                    itemId = item.url,
                                                    initialTitle = item.name,
                                                    initialPoster = item.posterUrl,
                                                ),
                                            )
                                            Unit
                                        }
                                        if (streamingDisplayMode == LibraryDisplayMode.List) {
                                            StreamingCatalogListRow(
                                                title = item.name,
                                                subtitle = plugin.name,
                                                coverModel = imgModel,
                                                hasCover = item.posterUrl.isNotBlank(),
                                                onClick = openCs3Item,
                                            )
                                        } else {
                                            StreamingCatalogCard(
                                                title = item.name,
                                                coverModel = imgModel,
                                                hasCover = item.posterUrl.isNotBlank(),
                                                displayMode = streamingDisplayMode,
                                                modifier = Modifier.weight(1f),
                                                onClick = openCs3Item,
                                            )
                                        }
                                    }
                                    repeat(colsCs - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

internal fun parseNuvioCatalog(raw: String): List<Cs3CatalogItem> {
    val el = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
    val arr: JsonArray = when (el) {
        is JsonArray -> el
        is JsonObject -> (el["items"] as? JsonArray) ?: (el["metas"] as? JsonArray) ?: return emptyList()
        else -> return emptyList()
    }
    return arr.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
            ?: obj["title"]?.jsonPrimitive?.contentOrNull
            ?: return@mapNotNull null
        val url = obj["id"]?.jsonPrimitive?.contentOrNull
            ?: obj["url"]?.jsonPrimitive?.contentOrNull
            ?: return@mapNotNull null
        val poster = obj["poster"]?.jsonPrimitive?.contentOrNull
            ?: obj["posterUrl"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        Cs3CatalogItem(name = name, url = url, posterUrl = poster, type = type)
    }
}

internal fun parseNuvioStreams(raw: String): List<Cs3StreamLink> {
    val el = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
    val arr: JsonArray = when (el) {
        is JsonArray -> el
        is JsonObject -> (el["streams"] as? JsonArray) ?: return emptyList()
        else -> return emptyList()
    }
    return arr.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (url.isBlank()) return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
            ?: obj["title"]?.jsonPrimitive?.contentOrNull
            ?: "Stream"
        val source = obj["provider"]?.jsonPrimitive?.contentOrNull ?: "Nuvio JS"
        val hdrs = (obj["headers"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty()
        Cs3StreamLink(
            name = name,
            source = source,
            url = url,
            isM3u8 = url.contains(".m3u8", ignoreCase = true),
            headers = hdrs,
        )
    }
}
