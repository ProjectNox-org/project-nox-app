package eu.kanade.tachiyomi.ui.browse.external

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaCoverDialog
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.SetIntervalDialog
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.external.CloudStreamRuntimeShim
import eu.kanade.tachiyomi.extension.external.Cs3EpisodeItem
import eu.kanade.tachiyomi.extension.external.ExternalRepoFormat
import eu.kanade.tachiyomi.extension.external.ExternalSourceId
import eu.kanade.tachiyomi.extension.external.NuvioJsRuntime
import eu.kanade.tachiyomi.extension.external.StremioAddonClient
import eu.kanade.tachiyomi.extension.external.StremioManifest
import eu.kanade.tachiyomi.extension.external.StremioStreamItem
import eu.kanade.tachiyomi.ui.manga.track.TrackInfoDialogHomeScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class StreamingEpisodeEntry(
    val id: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val released: String = "",
    val overview: String = "",
    val thumbnail: String = "",
    val dubStatus: String = "",
)

data class AggregatedStreamOption(
    val providerName: String,
    val ecosystem: String,
    val name: String,
    val title: String,
    val url: String,
    val qualityLabel: String = "",
    val audioLanguages: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<String> = emptyList(),
    val isTorrent: Boolean = false,
    val unsupportedReason: String? = null,
)

/**
 * Unified Android Streaming Detail Screen (R24 + R29).
 * Reuses the real Anime detail components (`MangaInfoBox`, `MangaActionRow` with all 4 mandatory
 * buttons, `ExpandableMangaDescription`, `ChapterHeader`, `SetIntervalDialog`, `MangaCoverDialog`,
 * `ChangeCategoryDialog`, and `TrackInfoDialogHomeScreen` with `ContentType.STREAMING`).
 */
class StreamingDetailScreen(
    val sourceFormat: String, // "Stremio" | "CloudStream" | "Nuvio JS"
    val providerId: String,
    val providerName: String,
    val providerUrl: String, // Stremio manifest URL or empty
    val metaType: String, // "movie" | "series" | "anime" | ...
    val itemId: String,
    val initialTitle: String,
    val initialPoster: String = "",
    val existingMangaId: Long = -1L,
) : Screen() {

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val getManga = remember { Injekt.get<GetManga>() }
        val mangaRepo = remember { Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>() }
        val networkToLocalManga = remember { Injekt.get<NetworkToLocalManga>() }
        val updateManga = remember { Injekt.get<UpdateManga>() }
        val entryMediaTypeRepo = remember { Injekt.get<EntryMediaTypeRepository>() }
        val getCategories = remember { Injekt.get<GetCategories>() }
        val setMangaCategories = remember { Injekt.get<SetMangaCategories>() }
        val getTracks = remember { Injekt.get<GetTracks>() }
        val trackerManager = remember { Injekt.get<TrackerManager>() }

        val stremioClient = remember { StremioAddonClient() }
        val isTablet = isTabletUi()

        val canonicalUrl = remember(sourceFormat, providerId, metaType, itemId) {
            val scheme = when (sourceFormat) {
                "Stremio" -> "stremio"
                "Nuvio JS" -> "nuvio"
                else -> "cs3"
            }
            val encId = URLEncoder.encode(itemId, StandardCharsets.UTF_8.name())
            "$scheme://$providerId/${metaType.ifBlank { "series" }}/$encId"
        }
        val numericSourceId = remember(sourceFormat, providerId, itemId) {
            val fmt = when (sourceFormat) {
                "Stremio" -> ExternalRepoFormat.STREMIO
                "Nuvio JS" -> ExternalRepoFormat.NUVIO_JS
                else -> ExternalRepoFormat.CLOUDSTREAM
            }
            ExternalSourceId.compute(fmt, providerId)
        }
        val legacyLibKey = remember(providerId, metaType, itemId) {
            "$providerId:${metaType.ifBlank { "movie" }}:$itemId"
        }

        var localManga by remember { mutableStateOf<Manga?>(null) }
        var detailTitle by remember { mutableStateOf(initialTitle) }
        var detailPoster by remember { mutableStateOf(initialPoster) }
        var detailBackdrop by remember { mutableStateOf("") }
        var detailDesc by remember { mutableStateOf("") }
        var detailGenres by remember { mutableStateOf<List<String>>(emptyList()) }
        var detailYear by remember { mutableStateOf("") }
        var detailStatus by remember { mutableStateOf("") }
        var detailWebUrl by remember { mutableStateOf("") }
        var detailIsMovie by remember { mutableStateOf(metaType.equals("movie", ignoreCase = true)) }
        var detailMovieDataUrl by remember { mutableStateOf(itemId) }
        var detailTmdbId by remember { mutableStateOf<String?>(null) }
        var episodes by remember { mutableStateOf<List<StreamingEpisodeEntry>>(emptyList()) }
        var loading by remember { mutableStateOf(true) }
        var errorMsg by remember { mutableStateOf<String?>(null) }
        var refreshTick by remember { mutableIntStateOf(0) }

        var selectedSeasonFilter by remember { mutableStateOf<String>("all") }
        var selectedDubFilter by remember { mutableStateOf("all") }
        var sortAsc by remember { mutableStateOf(true) }
        var readFilter by remember { mutableStateOf("all") } // all | unread | read
        val watchedIds = remember { mutableStateMapOf<String, Boolean>() }
        val selectedEpIds = remember { mutableStateMapOf<String, Boolean>() }
        val collapsedSeasons = remember { mutableStateMapOf<String, Boolean>() }
        var selectMode by remember { mutableStateOf(false) }
        var episodeMenuKey by remember { mutableStateOf<String?>(null) }
        var progressRefreshTick by remember { mutableIntStateOf(0) }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    progressRefreshTick++
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        var showCoverDialog by remember { mutableStateOf(false) }
        var showIntervalDialog by remember { mutableStateOf(false) }
        var showCategoryDialog by remember { mutableStateOf(false) }
        var showStreamSheet by remember { mutableStateOf(false) }
        var streamSheetLabel by remember { mutableStateOf("") }
        var streamOptions by remember { mutableStateOf<List<AggregatedStreamOption>>(emptyList()) }
        var loadingStreams by remember { mutableStateOf(false) }
        var streamJob by remember { mutableStateOf<Job?>(null) }
        var detailJob by remember { mutableStateOf<Job?>(null) }
        var detailGen by remember { mutableIntStateOf(0) }
        var streamGen by remember { mutableIntStateOf(0) }

        var trackingCount by remember { mutableIntStateOf(0) }
        var streamingCategories by remember { mutableStateOf<List<Category>>(emptyList()) }
        var selectedCatIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

        // Load watched flags from shared prefs keyed by canonicalUrl
        val watchPrefs = remember { context.applicationContext.getSharedPreferences("nox_streaming_watch_state", android.content.Context.MODE_PRIVATE) }
        LaunchedEffect(canonicalUrl) {
            val raw = watchPrefs.getString(canonicalUrl, null)
            if (!raw.isNullOrBlank()) {
                runCatching { Json.decodeFromString<Set<String>>(raw) }.getOrNull()?.forEach { watchedIds[it] = true }
            }
        }
        fun persistWatched() {
            val set = watchedIds.filterValues { it }.keys.toSet()
            watchPrefs.edit().putString(canonicalUrl, Json.encodeToString(set)).apply()
        }

        // Resolve/hydrate SQLite Manga entry + tracking count + categories (strictly ContentType.STREAMING)
        suspend fun ensureLocalMangaRecord(): Manga {
            val current = localManga
            if (current != null && current.id > 0L) return current
            val existing = if (existingMangaId > 0L) {
                getManga.await(existingMangaId)
            } else {
                null
            } ?: mangaRepo.getMangaByUrlAndSourceId(canonicalUrl, numericSourceId)
            val resolved = existing ?: networkToLocalManga.invoke(
                Manga.create().copy(
                    source = numericSourceId,
                    url = canonicalUrl,
                    title = detailTitle.ifBlank { initialTitle },
                    author = providerName,
                    description = detailDesc,
                    genre = detailGenres.takeIf { it.isNotEmpty() },
                    thumbnailUrl = detailPoster.ifBlank { initialPoster },
                    favorite = false,
                    initialized = true,
                ),
            )
            entryMediaTypeRepo.set(resolved.id, ContentType.STREAMING)
            localManga = resolved
            trackingCount = runCatching { getTracks.await(resolved.id).size }.getOrDefault(0)
            return resolved
        }

        LaunchedEffect(canonicalUrl, refreshTick) {
            withIOContext {
                val rec = ensureLocalMangaRecord()
                val allCats = getCategories.await()
                streamingCategories = allCats.filter { !it.isSystemCategory && it.mediaType == Category.MediaType.STREAMING }
                selectedCatIds = runCatching { getCategories.await(rec.id).map { it.id }.toSet() }.getOrDefault(emptySet())
                trackingCount = runCatching { getTracks.await(rec.id).size }.getOrDefault(0)
            }
        }

        // Fetch work details with cancellation/generation guard
        LaunchedEffect(canonicalUrl, refreshTick) {
            detailJob?.cancel()
            val myGen = ++detailGen
            loading = true
            errorMsg = null
            detailJob = scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    when (sourceFormat) {
                        "Stremio" -> {
                            val manifest = stremioClient.fetchManifest(providerUrl)
                            val meta = stremioClient.fetchMeta(manifest, metaType.ifBlank { "movie" }, itemId)
                            Triple(manifest, meta, null as eu.kanade.tachiyomi.extension.external.Cs3LoadDetails?)
                        }
                        "CloudStream" -> {
                            val plugin = ExternalAddonsStore.listPlugins(context).firstOrNull { it.id == providerId }
                                ?: error("Fonte CloudStream não encontrada.")
                            val provider = CloudStreamRuntimeShim.ensureCs3PluginLoaded(
                                context = context,
                                localPath = plugin.localPath,
                                providerNames = plugin.providerNames,
                                fallbackName = plugin.name,
                            ) ?: error("Não foi possível iniciar esta fonte.")
                            val det = CloudStreamRuntimeShim.loadDetails(provider, itemId)
                            Triple(null, null, det)
                        }
                        else -> {
                            val plugin = ExternalAddonsStore.listPlugins(context).firstOrNull { it.id == providerId }
                                ?: error("Plugin Nuvio JS não encontrado.")
                            val script = File(plugin.localPath).readText(Charsets.UTF_8)
                            val metaObj = runCatching {
                                NuvioJsRuntime(plugin.id, context = context).use { rt ->
                                    rt.loadPlugin(script)
                                    val idLit = Json.encodeToString(itemId)
                                    val mtLit = Json.encodeToString(metaType.ifBlank { "movie" })
                                    val raw = rt.evaluateAsync("(typeof getMeta === 'function' ? getMeta($idLit, $mtLit) : (typeof getDetails === 'function' ? getDetails($idLit, $mtLit) : null))")
                                    Json.parseToJsonElement(raw) as? JsonObject
                                }
                            }.getOrNull()
                            val parsedDet = if (metaObj != null) {
                                val eps = (metaObj["videos"] as? JsonArray ?: metaObj["episodes"] as? JsonArray)?.mapNotNull { el ->
                                    val o = el as? JsonObject ?: return@mapNotNull null
                                    val eid = o["id"]?.jsonPrimitive?.contentOrNull ?: o["data"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                                    Cs3EpisodeItem(
                                        name = o["title"]?.jsonPrimitive?.contentOrNull ?: o["name"]?.jsonPrimitive?.contentOrNull ?: eid,
                                        data = eid,
                                        season = o["season"]?.jsonPrimitive?.intOrNull,
                                        episode = o["episode"]?.jsonPrimitive?.intOrNull,
                                    )
                                }.orEmpty()
                                eu.kanade.tachiyomi.extension.external.Cs3LoadDetails(
                                    name = metaObj["name"]?.jsonPrimitive?.contentOrNull ?: metaObj["title"]?.jsonPrimitive?.contentOrNull ?: initialTitle,
                                    url = itemId,
                                    plot = metaObj["description"]?.jsonPrimitive?.contentOrNull ?: metaObj["plot"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                    posterUrl = metaObj["poster"]?.jsonPrimitive?.contentOrNull ?: metaObj["posterUrl"]?.jsonPrimitive?.contentOrNull ?: initialPoster,
                                    episodes = eps,
                                    webUrl = (metaObj["website"]?.jsonPrimitive?.contentOrNull ?: metaObj["webUrl"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                        .takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }.orEmpty(),
                                    isMovie = eps.isEmpty() && metaType.equals("movie", ignoreCase = true),
                                    movieDataUrl = itemId,
                                )
                            } else {
                                eu.kanade.tachiyomi.extension.external.Cs3LoadDetails(
                                    name = initialTitle,
                                    url = itemId,
                                    posterUrl = initialPoster,
                                    episodes = emptyList(),
                                    isMovie = true,
                                    movieDataUrl = itemId,
                                )
                            }
                            Triple(null, null, parsedDet)
                        }
                    }
                }
                if (myGen != detailGen) return@launch
                res.onSuccess { (_, sMeta, cs3Det) ->
                    if (sMeta != null) {
                        detailTitle = sMeta.name.ifBlank { initialTitle }
                        detailPoster = sMeta.poster.ifBlank { sMeta.background.ifBlank { initialPoster } }
                        detailBackdrop = sMeta.background
                        detailDesc = sMeta.description
                        detailGenres = sMeta.genres
                        detailYear = sMeta.releaseInfo
                        detailStatus = sMeta.status
                        detailWebUrl = sMeta.website
                        detailTmdbId = Regex("""^tmdb:(\d+)""", RegexOption.IGNORE_CASE).find(sMeta.id)?.groupValues?.getOrNull(1)
                        val eps = sMeta.videos.map {
                            StreamingEpisodeEntry(
                                id = it.id,
                                title = it.title,
                                season = it.season,
                                episode = it.episode,
                                released = it.released,
                                overview = it.overview,
                                thumbnail = it.thumbnail,
                            )
                        }
                        episodes = eps
                        detailIsMovie = sMeta.type.equals("movie", ignoreCase = true) && eps.isEmpty()
                        detailMovieDataUrl = sMeta.id
                    } else if (cs3Det != null) {
                        detailTitle = cs3Det.name.ifBlank { initialTitle }
                        detailPoster = cs3Det.posterUrl.ifBlank { initialPoster }
                        detailBackdrop = cs3Det.backgroundPosterUrl
                        detailDesc = cs3Det.plot
                        detailGenres = cs3Det.tags
                        detailYear = cs3Det.year?.toString().orEmpty()
                        detailStatus = cs3Det.showStatus
                        detailWebUrl = cs3Det.webUrl
                        detailIsMovie = cs3Det.isMovie || (cs3Det.type.equals("Movie", ignoreCase = true) && cs3Det.episodes.size <= 1)
                        detailMovieDataUrl = cs3Det.movieDataUrl.ifBlank { itemId }
                        episodes = if (detailIsMovie) emptyList() else cs3Det.episodes.map {
                            StreamingEpisodeEntry(
                                id = it.data,
                                title = it.name,
                                season = it.season,
                                episode = it.episode,
                                overview = it.description,
                                thumbnail = it.posterUrl,
                                dubStatus = it.dubStatus.orEmpty(),
                            )
                        }
                    }
                    // Update SQLite metadata without overwriting custom cover
                    val rec = ensureLocalMangaRecord()
                    if (rec.id > 0L) {
                        val updatedThumb = if (rec.thumbnailUrl.isNullOrBlank()) detailPoster else rec.thumbnailUrl
                        updateManga.await(
                            MangaUpdate(
                                id = rec.id,
                                title = detailTitle.ifBlank { rec.title },
                                description = detailDesc.ifBlank { rec.description },
                                genre = detailGenres.ifEmpty { rec.genre },
                                thumbnailUrl = updatedThumb,
                                initialized = true,
                            ),
                        )
                        localManga = getManga.await(rec.id)
                    }
                    loading = false
                }.onFailure { err ->
                    errorMsg = err.message ?: "Não foi possível carregar os detalhes desta obra."
                    loading = false
                }
            }
        }

        fun resolveStreamsFor(videoId: String, label: String, season: Int?, episode: Int?) {
            streamJob?.cancel()
            val myGen = ++streamGen
            streamSheetLabel = label
            showStreamSheet = true
            loadingStreams = true
            streamOptions = emptyList()
            streamJob = scope.launch(Dispatchers.IO) {
                val results = mutableListOf<AggregatedStreamOption>()
                if (sourceFormat == "Stremio") {
                    val allAddons = ExternalAddonsStore.list(context).filter { it.enabled && it.format == "Stremio" }
                    val primaryEntry = allAddons.firstOrNull { it.id == providerId }
                    val subUrls = mutableListOf<String>()
                    supervisorScope {
                        // Fetch subtitles in parallel from all subtitle-capable addons
                        val subJobs = allAddons.map { addon ->
                            async {
                                withTimeoutOrNull(4_000L) {
                                    runCatching {
                                        val m = stremioClient.fetchManifest(addon.url)
                                        if (m.supportsResource("subtitles")) {
                                            stremioClient.fetchSubtitles(m, metaType.ifBlank { "movie" }, videoId).map { it.url }
                                        } else {
                                            emptyList()
                                        }
                                    }.getOrDefault(emptyList())
                                }.orEmpty()
                            }
                        }
                        // Fetch primary streams + complementary stream addons in parallel
                        val streamAddons = buildList {
                            if (primaryEntry != null) add(primaryEntry)
                            allAddons.forEach { if (it.id != providerId) add(it) }
                        }
                        val streamJobs = streamAddons.map { addon ->
                            async {
                                withTimeoutOrNull(7_000L) {
                                    runCatching {
                                        val m = stremioClient.fetchManifest(addon.url)
                                        if (!m.supportsResource("stream")) return@runCatching emptyList()
                                        stremioClient.fetchStreams(m, metaType.ifBlank { "movie" }, videoId).map { s ->
                                            AggregatedStreamOption(
                                                providerName = m.name,
                                                ecosystem = "Stremio",
                                                name = s.name,
                                                title = s.title,
                                                url = s.url,
                                                qualityLabel = s.qualityLabel,
                                                audioLanguages = s.audioLanguages,
                                                headers = s.headers,
                                                subtitles = s.subtitles.map { it.url },
                                                isTorrent = s.isTorrentInfoHash,
                                                unsupportedReason = s.unsupportedReason,
                                            )
                                        }
                                    }.getOrDefault(emptyList())
                                }.orEmpty()
                            }
                        }
                        // Also query enabled Nuvio JS scrapers if we have a TMDB id
                        val nuvioJobs = if (!detailTmdbId.isNullOrBlank()) {
                            ExternalAddonsStore.listPlugins(context)
                                .filter { it.enabled && it.format == "Nuvio JS" }
                                .map { pl ->
                                    async {
                                        withTimeoutOrNull(10_000L) {
                                            runCatching {
                                                val script = File(pl.localPath).readText(Charsets.UTF_8)
                                                val normMt = if (metaType.equals("movie", true)) "movie" else "tv"
                                                val raw = NuvioJsRuntime(pl.id, context = context).use { rt ->
                                                    rt.loadPlugin(script)
                                                    val tidLit = Json.encodeToString(detailTmdbId!!)
                                                    val sArg = season?.toString() ?: "null"
                                                    val eArg = episode?.toString() ?: "null"
                                                    rt.evaluateAsync("(function(){ var f=(typeof module!=='undefined'&&module&&module.exports&&module.exports.getStreams)||(typeof exports!=='undefined'&&exports&&exports.getStreams)||globalThis.getStreams; return typeof f==='function' ? f($tidLit,'$normMt',$sArg,$eArg) : []; })()")
                                                }
                                                parseNuvioStreams(raw).map { l ->
                                                    AggregatedStreamOption(
                                                        providerName = pl.name,
                                                        ecosystem = "Nuvio JS",
                                                        name = l.name,
                                                        title = l.source,
                                                        url = l.url,
                                                        headers = l.headers,
                                                        subtitles = l.subtitles.map { it.second },
                                                    )
                                                }
                                            }.getOrDefault(emptyList())
                                        }.orEmpty()
                                    }
                                }
                        } else {
                            emptyList()
                        }
                        subUrls.addAll(subJobs.awaitAll().flatten().distinct())
                        streamJobs.awaitAll().flatten().forEach { opt ->
                            results.add(opt.copy(subtitles = (opt.subtitles + subUrls).distinct()))
                        }
                        nuvioJobs.awaitAll().flatten().forEach { opt ->
                            results.add(opt.copy(subtitles = (opt.subtitles + subUrls).distinct()))
                        }
                    }
                } else if (sourceFormat == "CloudStream") {
                    runCatching {
                        val plugin = ExternalAddonsStore.listPlugins(context).firstOrNull { it.id == providerId }
                            ?: error("Plugin CloudStream não encontrado.")
                        val prov = CloudStreamRuntimeShim.ensureCs3PluginLoaded(context, plugin.localPath, plugin.providerNames, plugin.name)
                            ?: error("Não foi possível iniciar esta fonte.")
                        CloudStreamRuntimeShim.loadLinks(prov, videoId).forEach { l ->
                            results.add(
                                AggregatedStreamOption(
                                    providerName = plugin.name,
                                    ecosystem = "CloudStream",
                                    name = l.source.ifBlank { plugin.name },
                                    title = l.name.ifBlank { if (l.quality > 0) "${l.quality}p" else "Stream" },
                                    url = l.url,
                                    qualityLabel = if (l.quality > 0) "${l.quality}p" else "",
                                    headers = buildMap {
                                        putAll(l.headers)
                                        if (l.referer.isNotBlank() && keys.none { it.equals("referer", true) }) {
                                            put("Referer", l.referer)
                                        }
                                    },
                                    subtitles = l.subtitles.map { it.second },
                                ),
                            )
                        }
                    }
                } else {
                    runCatching {
                        val plugin = ExternalAddonsStore.listPlugins(context).firstOrNull { it.id == providerId }
                            ?: error("Plugin Nuvio JS não encontrado.")
                        val script = File(plugin.localPath).readText(Charsets.UTF_8)
                        val normMt = if (metaType.equals("movie", true)) "movie" else "tv"
                        val raw = NuvioJsRuntime(plugin.id, context = context).use { rt ->
                            rt.loadPlugin(script)
                            val idLit = Json.encodeToString(videoId)
                            val sArg = season?.toString() ?: "null"
                            val eArg = episode?.toString() ?: "null"
                            rt.evaluateAsync("(function(){ var f=(typeof module!=='undefined'&&module&&module.exports&&module.exports.getStreams)||(typeof exports!=='undefined'&&exports&&exports.getStreams)||globalThis.getStreams; return typeof f==='function' ? f($idLit,'$normMt',$sArg,$eArg) : []; })()")
                        }
                        parseNuvioStreams(raw).forEach { l ->
                            results.add(
                                AggregatedStreamOption(
                                    providerName = plugin.name,
                                    ecosystem = "Nuvio JS",
                                    name = l.name,
                                    title = l.source,
                                    url = l.url,
                                    headers = l.headers,
                                    subtitles = l.subtitles.map { it.second },
                                ),
                            )
                        }
                    }
                }
                if (myGen == streamGen) {
                    streamOptions = results
                    loadingStreams = false
                }
            }
        }

        val seasonKeys = remember(episodes) {
            episodes.map { it.season }.distinct().sortedWith(compareBy { if (it == null) 9999 else if (it == 0) 9998 else it })
        }
        val dubKeys = remember(episodes) {
            episodes.mapNotNull { it.dubStatus.takeIf(String::isNotBlank) }.distinct()
        }
        val visibleEpisodes = remember(episodes, selectedSeasonFilter, selectedDubFilter, sortAsc, readFilter, watchedIds.toMap()) {
            episodes.filter { ep ->
                val sk = ep.season?.toString() ?: "none"
                val seasonOk = selectedSeasonFilter == "all" || sk == selectedSeasonFilter
                val dubOk = selectedDubFilter == "all" || ep.dubStatus == selectedDubFilter
                val isWatched = watchedIds[ep.id] == true
                val readOk = when (readFilter) {
                    "read" -> isWatched
                    "unread" -> !isWatched
                    else -> true
                }
                seasonOk && dubOk && readOk
            }.let { list -> if (sortAsc) list else list.reversed() }
        }

        fun formatEpLabel(ep: StreamingEpisodeEntry): String = buildString {
            if (ep.season != null && ep.episode != null) {
                append(if (ep.season == 0) "Especial ${ep.episode}" else "T${ep.season}E${ep.episode}")
                if (ep.title.isNotBlank() && !ep.title.startsWith("S${ep.season}E${ep.episode}")) {
                    append(" — ${ep.title}")
                }
            } else {
                append(ep.title)
            }
        }

        fun formatProgressClock(sec: Double): String {
            val total = sec.toInt().coerceAtLeast(0)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }

        fun markPreviousEpisodesWatched(targetEp: StreamingEpisodeEntry) {
            val idx = episodes.indexOfFirst { it.id == targetEp.id && it.dubStatus == targetEp.dubStatus }
            if (idx > 0) {
                for (i in 0 until idx) {
                    watchedIds[episodes[i].id] = true
                }
                persistWatched()
            }
        }

        val savedProgressMap = remember(canonicalUrl, episodes, progressRefreshTick) {
            episodes.associate { ep ->
                val lbl = formatEpLabel(ep)
                val byLabel = ExternalStreamPlayerActivity.loadSavedProgress(context, "$canonicalUrl:$lbl")
                val chosen = if (byLabel.first >= 5.0) byLabel else ExternalStreamPlayerActivity.loadSavedProgress(context, "$canonicalUrl:${ep.title}")
                ep.id to chosen
            }
        }
        val hasAnyProgress = savedProgressMap.values.any { it.first >= 5.0 }

        val displayManga = remember(localManga, detailTitle, detailPoster, detailDesc, detailGenres, detailStatus, numericSourceId, canonicalUrl) {
            (localManga ?: Manga.create()).copy(
                source = numericSourceId,
                url = canonicalUrl,
                title = detailTitle.ifBlank { initialTitle },
                author = null,
                description = detailDesc,
                genre = detailGenres.takeIf { it.isNotEmpty() },
                thumbnailUrl = detailPoster.ifBlank { initialPoster },
                status = when {
                    detailStatus.contains("ongoing", true) || detailStatus.contains("continuing", true) -> 1L
                    detailStatus.contains("completed", true) || detailStatus.contains("ended", true) -> 2L
                    else -> 0L
                },
            )
        }

        val isFavorite = localManga?.favorite == true
        val webViewDisabledReason = if (detailWebUrl.isBlank()) {
            "Este provedor não disponibiliza uma página web navegável para esta obra."
        } else {
            null
        }
        val isBackdropActive = backgroundStyle != AppBackgroundStyle.NONE

        val toggleFavoriteAction: () -> Unit = {
            scope.launch {
                val rec = withIOContext { ensureLocalMangaRecord() }
                val nextFav = !rec.favorite
                withIOContext {
                    updateManga.await(MangaUpdate(id = rec.id, favorite = nextFav))
                    entryMediaTypeRepo.set(rec.id, ContentType.STREAMING)
                    localManga = getManga.await(rec.id)
                    // Keep StreamingLibraryStore synchronized for migration compatibility
                    val current = StreamingLibraryStore.load(context).toMutableList()
                    if (nextFav) {
                        if (current.none { it.itemId == legacyLibKey }) {
                            current.add(
                                StreamingMigrationRecord(
                                    itemId = legacyLibKey,
                                    sourceId = providerId,
                                    sourceName = providerName,
                                    sourceFormat = sourceFormat,
                                    title = detailTitle.ifBlank { initialTitle },
                                    mediaType = metaType.ifBlank { "movie" },
                                    posterUrl = detailPoster.ifBlank { initialPoster },
                                    favorite = true,
                                    watchedEpisodes = watchedIds.count { it.value },
                                ),
                            )
                        }
                    } else {
                        current.removeAll { it.itemId == legacyLibKey }
                    }
                    StreamingLibraryStore.save(context, current)
                }
                snackbarHostState.showSnackbar(if (nextFav) "Adicionado à Biblioteca (Streaming)" else "Removido da Biblioteca")
            }
        }

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackdropActive) {
            NoxAppBackground(modifier = Modifier.fillMaxSize()) {
                Scaffold(
                    containerColor = Color.Transparent,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            title = { Text(detailTitle.ifBlank { providerName }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                            navigationIcon = {
                                IconButton(onClick = { navigator.pop() }) {
                                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Voltar")
                                }
                            },
                            actions = {
                                IconButton(onClick = { refreshTick++ }) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = "Atualizar")
                                }
                            },
                        )
                    },
                    floatingActionButton = {
                        if (!loading && errorMsg == null && !detailIsMovie && episodes.isNotEmpty()) {
                            ExtendedFloatingActionButton(
                                onClick = {
                                    if (detailIsMovie) {
                                        resolveStreamsFor(detailMovieDataUrl, detailTitle, null, null)
                                    } else {
                                        val nextEp = episodes.firstOrNull { (savedProgressMap[it.id]?.first ?: 0.0) >= 5.0 && watchedIds[it.id] != true }
                                            ?: episodes.firstOrNull { watchedIds[it.id] != true }
                                            ?: episodes.firstOrNull()
                                        if (nextEp != null) {
                                            resolveStreamsFor(nextEp.id, formatEpLabel(nextEp), nextEp.season, nextEp.episode)
                                        }
                                    }
                                },
                                icon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                                text = {
                                    Text(
                                        when {
                                            detailIsMovie -> "Assistir"
                                            watchedIds.any { it.value } || hasAnyProgress -> "Continuar"
                                            else -> "Assistir"
                                        },
                                    )
                                },
                            )
                        }
                    },
                ) { padding ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = padding.calculateTopPadding(),
                            bottom = padding.calculateBottomPadding() + 96.dp,
                        ),
                    ) {
                        item(key = "streaming-info-box") {
                            MangaInfoBox(
                                isTabletUi = isTablet,
                                appBarPadding = 8.dp,
                                manga = displayManga,
                                sourceName = providerName,
                                isStubSource = false,
                                onCoverClick = { showCoverDialog = true },
                                doSearch = { q, _ ->
                                    navigator.push(GlobalStreamingSearchScreen(q))
                                },
                            )
                        }
                        item(key = "streaming-action-row") {
                            MangaActionRow(
                                favorite = isFavorite,
                                trackingCount = trackingCount,
                                nextUpdate = localManga?.expectedNextUpdate,
                                isUserIntervalMode = (localManga?.fetchInterval ?: 0) < 0,
                                onAddToLibraryClicked = toggleFavoriteAction,
                                onWebViewClicked = if (detailWebUrl.isNotBlank()) {
                                    { navigator.push(WebViewScreen(url = detailWebUrl, initialTitle = detailTitle, sourceId = numericSourceId)) }
                                } else {
                                    null
                                },
                                onWebViewLongClicked = if (detailWebUrl.isNotBlank()) {
                                    { context.copyToClipboard("URL", detailWebUrl) }
                                } else {
                                    null
                                },
                                showDisabledWebView = detailWebUrl.isBlank(),
                                webViewDisabledReason = webViewDisabledReason,
                                intervalLabelOverride = if (detailIsMovie) "N/A" else null,
                                addToLibraryLabelOverride = "Adicionar",
                                onTrackingClicked = {
                                    scope.launch {
                                        val rec = withIOContext { ensureLocalMangaRecord() }
                                        if (trackerManager.loggedInTrackers().isEmpty()) {
                                            navigator.push(SettingsScreen(SettingsScreen.Destination.Tracking))
                                        } else {
                                            navigator.push(
                                                TrackInfoDialogHomeScreen(
                                                    mangaId = rec.id,
                                                    mangaTitle = rec.title,
                                                    sourceId = numericSourceId,
                                                    mediaType = ContentType.STREAMING,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onEditIntervalClicked = if (isFavorite && !detailIsMovie) {
                                    { showIntervalDialog = true }
                                } else {
                                    null
                                },
                                onEditCategory = if (isFavorite && streamingCategories.isNotEmpty()) {
                                    { showCategoryDialog = true }
                                } else {
                                    null
                                },
                            )
                        }
                        item(key = "streaming-description") {
                            ExpandableMangaDescription(
                                defaultExpandState = !isFavorite,
                                description = detailDesc.ifBlank { null },
                                tagsProvider = { detailGenres.takeIf { it.isNotEmpty() } },
                                notes = listOfNotNull(
                                    detailYear.takeIf(String::isNotBlank),
                                    sourceFormat,
                                ).joinToString(" · "),
                                onTagSearch = { tag -> navigator.push(GlobalStreamingSearchScreen(tag)) },
                                onCopyTagToClipboard = { tag -> context.copyToClipboard(tag, tag) },
                                onEditNotes = { context.toast(webViewDisabledReason ?: detailWebUrl) },
                            )
                        }
                        if (loading) {
                            item(key = "streaming-loading") {
                                Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        } else if (errorMsg != null) {
                            item(key = "streaming-error") {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                ) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(errorMsg!!, style = MaterialTheme.typography.bodyMedium)
                                        OutlinedButton(onClick = { refreshTick++ }) { Text("Tentar novamente") }
                                    }
                                }
                            }
                        } else if (detailIsMovie) {
                            item(key = "streaming-movie-card") {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Filme", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                "Esta obra não é dividida em episódios.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Button(onClick = { resolveStreamsFor(detailMovieDataUrl, detailTitle, null, null) }) {
                                            Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Assistir filme")
                                        }
                                    }
                                }
                            }
                        } else {
                            if (seasonKeys.size > 1) {
                                item(key = "streaming-seasons-row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        item("season-all") {
                                            FilterChip(
                                                selected = selectedSeasonFilter == "all",
                                                onClick = { selectedSeasonFilter = "all" },
                                                label = { Text("Todas (${episodes.size})") },
                                            )
                                        }
                                        items(seasonKeys, key = { "s_${it ?: "none"}" }) { sn ->
                                            val sk = sn?.toString() ?: "none"
                                            val lbl = when (sn) {
                                                null -> "Sem temporada"
                                                0 -> "Especiais"
                                                else -> "T$sn"
                                            }
                                            val cnt = episodes.count { (it.season?.toString() ?: "none") == sk }
                                            FilterChip(
                                                selected = selectedSeasonFilter == sk,
                                                onClick = { selectedSeasonFilter = sk },
                                                label = { Text("$lbl ($cnt)") },
                                            )
                                        }
                                    }
                                }
                            }
                            if (dubKeys.size > 1) {
                                item(key = "streaming-dub-row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        item("dub-all") {
                                            FilterChip(selected = selectedDubFilter == "all", onClick = { selectedDubFilter = "all" }, label = { Text("Todos") })
                                        }
                                        items(dubKeys, key = { "dub_$it" }) { d ->
                                            val lbl = if (d.contains("Dub", true)) "Dublado" else if (d.contains("Sub", true)) "Legendado" else d
                                            FilterChip(selected = selectedDubFilter == d, onClick = { selectedDubFilter = d }, label = { Text(lbl) })
                                        }
                                    }
                                }
                            }
                            item(key = "streaming-ep-header") {
                                Column {
                                    ChapterHeader(
                                        enabled = true,
                                        chapterCount = visibleEpisodes.size,
                                        missingChapterCount = 0,
                                        onClick = { readFilter = if (readFilter == "all") "unread" else if (readFilter == "unread") "read" else "all" },
                                        isAnime = true,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            FilterChip(
                                                selected = readFilter != "all",
                                                onClick = { readFilter = when (readFilter) { "all" -> "unread"; "unread" -> "read"; else -> "all" } },
                                                label = { Text(when (readFilter) { "unread" -> "Não assistidos"; "read" -> "Assistidos"; else -> "Todos" }) },
                                            )
                                            FilterChip(
                                                selected = selectMode,
                                                onClick = {
                                                    selectMode = !selectMode
                                                    if (!selectMode) selectedEpIds.clear()
                                                },
                                                label = { Text(if (selectMode) "Cancelar" else "Selecionar") },
                                            )
                                        }
                                        IconButton(onClick = { sortAsc = !sortAsc }) {
                                            Icon(Icons.Outlined.SwapVert, contentDescription = "Ordenar")
                                        }
                                    }
                                    if (selectMode) {
                                        val activeSelected = visibleEpisodes.filter { selectedEpIds[it.id] == true }
                                        Column(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                "${activeSelected.size} ${if (activeSelected.size == 1) "selecionado" else "selecionados"}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                item("sel_all") {
                                                    OutlinedButton(onClick = {
                                                        visibleEpisodes.forEach { selectedEpIds[it.id] = true }
                                                    }) { Text("Todos") }
                                                }
                                                item("sel_inv") {
                                                    OutlinedButton(onClick = {
                                                        visibleEpisodes.forEach { ep ->
                                                            selectedEpIds[ep.id] = !(selectedEpIds[ep.id] == true)
                                                        }
                                                    }) { Text("Inverter") }
                                                }
                                                if (activeSelected.isNotEmpty()) {
                                                    item("sel_watched") {
                                                        OutlinedButton(onClick = {
                                                            activeSelected.forEach { watchedIds[it.id] = true }
                                                            persistWatched()
                                                            selectedEpIds.clear()
                                                            selectMode = false
                                                        }) { Text("Assistido") }
                                                    }
                                                    item("sel_unwatched") {
                                                        OutlinedButton(onClick = {
                                                            activeSelected.forEach { watchedIds.remove(it.id) }
                                                            persistWatched()
                                                            selectedEpIds.clear()
                                                            selectMode = false
                                                        }) { Text("Não assistido") }
                                                    }
                                                }
                                                if (activeSelected.size == 1) {
                                                    item("sel_prev") {
                                                        OutlinedButton(onClick = {
                                                            markPreviousEpisodesWatched(activeSelected.first())
                                                            selectedEpIds.clear()
                                                            selectMode = false
                                                        }) { Text("Anteriores") }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            val useSeasonGroups = selectedSeasonFilter == "all" && seasonKeys.size > 1
                            val renderEpisodeRow: @Composable (StreamingEpisodeEntry, String) -> Unit = { ep, rowKey ->
                                val isWatched = watchedIds[ep.id] == true
                                val epLabel = formatEpLabel(ep)
                                val progPair = savedProgressMap[ep.id] ?: (0.0 to 0.0)
                                val progPos = progPair.first
                                val progDur = progPair.second
                                val progFraction = if (progPos >= 5.0 && progDur > 10.0) (progPos / progDur).toFloat().coerceIn(0f, 1f) else 0f
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = if (selectedEpIds[ep.id] == true) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                    } else if (progPos >= 5.0 && !isWatched) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                    } else {
                                        null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 3.dp)
                                        .combinedClickable(
                                            onClick = {
                                                if (selectMode) {
                                                    selectedEpIds[ep.id] = !(selectedEpIds[ep.id] == true)
                                                } else {
                                                    resolveStreamsFor(ep.id, epLabel, ep.season, ep.episode)
                                                }
                                            },
                                            onLongClick = { episodeMenuKey = rowKey },
                                        ),
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = if (progFraction > 0f) 6.dp else 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (selectMode) {
                                                Checkbox(
                                                    checked = selectedEpIds[ep.id] == true,
                                                    onCheckedChange = { selectedEpIds[ep.id] = it },
                                                )
                                            }
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    epLabel,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (isWatched) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val meta = listOfNotNull(
                                                    ep.released.takeIf(String::isNotBlank)?.take(10),
                                                    ep.dubStatus.takeIf(String::isNotBlank)?.let {
                                                        if (it.contains("Dub", true)) "Dublado" else if (it.contains("Sub", true)) "Legendado" else it
                                                    },
                                                    when {
                                                        progPos >= 5.0 && progDur > 10.0 && !isWatched ->
                                                            "${formatProgressClock(progPos)} / ${formatProgressClock(progDur)}"
                                                        progPos >= 5.0 && !isWatched ->
                                                            "Retomar em ${formatProgressClock(progPos)}"
                                                        else -> null
                                                    },
                                                    if (isWatched) "Assistido" else null,
                                                ).joinToString(" · ")
                                                if (meta.isNotBlank()) {
                                                    Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                            IconButton(onClick = {
                                                if (isWatched) watchedIds.remove(ep.id) else watchedIds[ep.id] = true
                                                persistWatched()
                                            }) {
                                                Icon(
                                                    if (isWatched) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                                                    contentDescription = if (isWatched) "Marcar não assistido" else "Marcar assistido",
                                                    tint = if (isWatched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Box {
                                                IconButton(onClick = { episodeMenuKey = rowKey }) {
                                                    Icon(Icons.Outlined.MoreVert, contentDescription = "Ações do episódio")
                                                }
                                                DropdownMenu(
                                                    expanded = episodeMenuKey == rowKey,
                                                    onDismissRequest = { episodeMenuKey = null },
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text(if (progPos >= 5.0 && !isWatched) "Continuar / Escolher servidor" else "Assistir / Escolher servidor") },
                                                        onClick = {
                                                            episodeMenuKey = null
                                                            resolveStreamsFor(ep.id, epLabel, ep.season, ep.episode)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text(if (isWatched) "Marcar como não assistido" else "Marcar como assistido") },
                                                        onClick = {
                                                            episodeMenuKey = null
                                                            if (isWatched) watchedIds.remove(ep.id) else watchedIds[ep.id] = true
                                                            persistWatched()
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Marcar anteriores como assistidos") },
                                                        onClick = {
                                                            episodeMenuKey = null
                                                            markPreviousEpisodesWatched(ep)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Copiar título") },
                                                        onClick = {
                                                            episodeMenuKey = null
                                                            context.copyToClipboard(detailTitle, epLabel)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        if (progFraction > 0f && !isWatched) {
                                            LinearProgressIndicator(
                                                progress = { progFraction },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(3.dp)
                                                    .padding(horizontal = 12.dp),
                                            )
                                            Spacer(Modifier.height(6.dp))
                                        }
                                    }
                                }
                            }
                            if (useSeasonGroups) {
                                seasonKeys.forEach { sn ->
                                    val sk = sn?.toString() ?: "none"
                                    val groupEps = visibleEpisodes.filter { (it.season?.toString() ?: "none") == sk }
                                    if (groupEps.isNotEmpty()) {
                                        val isCollapsed = collapsedSeasons[sk] == true
                                        val watchedCount = groupEps.count { watchedIds[it.id] == true }
                                        val grpLabel = when (sn) {
                                            null -> "Sem temporada"
                                            0 -> "Especiais"
                                            else -> "Temporada $sn"
                                        }
                                        item(key = "st_s_hdr_$sk") {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainer,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                                    .clickable { collapsedSeasons[sk] = !isCollapsed },
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(
                                                        if (isCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                                                        contentDescription = if (isCollapsed) "Expandir temporada" else "Recolher temporada",
                                                    )
                                                    Text(
                                                        grpLabel,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Text(
                                                        "$watchedCount/${groupEps.size}",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        if (!isCollapsed) {
                                            itemsIndexed(groupEps, key = { idx, ep -> "st_ep_${sk}_${idx}_${ep.id}_${ep.dubStatus}" }) { idx, ep ->
                                                renderEpisodeRow(ep, "st_ep_${sk}_${idx}_${ep.id}_${ep.dubStatus}")
                                            }
                                        }
                                    }
                                }
                            } else {
                                itemsIndexed(visibleEpisodes, key = { idx, ep -> "st_ep_${idx}_${ep.id}_${ep.dubStatus}" }) { idx, ep ->
                                    renderEpisodeRow(ep, "st_ep_${idx}_${ep.id}_${ep.dubStatus}")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showCoverDialog) {
            MangaCoverDialog(
                manga = displayManga,
                snackbarHostState = snackbarHostState,
                isCustomCover = displayManga.hasCustomCover(),
                onShareClick = { context.copyToClipboard(detailTitle, detailPoster) },
                onSaveClick = { context.toast("Capa exibida em resolução original.") },
                onEditClick = null,
                onDismissRequest = { showCoverDialog = false },
            )
        }

        if (showIntervalDialog && localManga != null) {
            SetIntervalDialog(
                interval = localManga!!.fetchInterval,
                nextUpdate = localManga!!.expectedNextUpdate,
                onDismissRequest = { showIntervalDialog = false },
                onValueChanged = { nextVal ->
                    val rec = localManga ?: return@SetIntervalDialog
                    scope.launch {
                        withIOContext {
                            updateManga.await(MangaUpdate(id = rec.id, fetchInterval = -nextVal))
                            localManga = getManga.await(rec.id)
                        }
                        showIntervalDialog = false
                    }
                },
            )
        }

        if (showCategoryDialog && localManga != null) {
            ChangeCategoryDialog(
                initialSelection = streamingCategories.map { cat ->
                    if (cat.id in selectedCatIds) CheckboxState.State.Checked(cat) else CheckboxState.State.None(cat)
                },
                onDismissRequest = { showCategoryDialog = false },
                onEditCategories = {},
                onConfirm = { include, _ ->
                    val rec = localManga ?: return@ChangeCategoryDialog
                    scope.launch {
                        withIOContext {
                            setMangaCategories.await(rec.id, include)
                            selectedCatIds = include.toSet()
                        }
                        showCategoryDialog = false
                    }
                },
            )
        }

        if (showStreamSheet) {
            ModalBottomSheet(onDismissRequest = { showStreamSheet = false }) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Opções de reprodução — $streamSheetLabel",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (loadingStreams) {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (streamOptions.isEmpty()) {
                        Text(
                            "Nenhuma opção de reprodução disponível para este item nos provedores ativos.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val directCandidates = streamOptions.filter { it.url.isNotBlank() && !it.isTorrent }.map {
                            StreamCandidate(
                                url = it.url,
                                label = buildString {
                                    if (it.providerName.isNotBlank()) append("[${it.providerName}] ")
                                    append(it.name.ifBlank { it.title })
                                    if (it.qualityLabel.isNotBlank()) append(" • ${it.qualityLabel}")
                                }.take(80),
                                headers = it.headers,
                                subtitles = it.subtitles,
                            )
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().height(340.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(streamOptions, key = { idx, s -> "opt_${idx}_${s.providerName}_${s.url}" }) { _, s ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (s.url.isNotBlank() && !s.isTorrent) {
                                            showStreamSheet = false
                                            context.startActivity(
                                                ExternalStreamPlayerActivity.newIntent(
                                                    context = context,
                                                    url = s.url,
                                                    title = ExternalStreamPlayerPolicy.dedupePlayerTitle(detailTitle, streamSheetLabel),
                                                    headers = s.headers,
                                                    subtitles = s.subtitles,
                                                    candidates = directCandidates,
                                                    streamKey = "$canonicalUrl:$streamSheetLabel",
                                                    coverUrl = detailPoster,
                                                ),
                                            )
                                        } else {
                                            context.toast(s.unsupportedReason ?: "Fonte requer Debrid ou P2P.")
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "${s.name.ifBlank { s.providerName }} · ${s.ecosystem}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                buildString {
                                                    append(s.title.replace("\n", " • "))
                                                    if (s.qualityLabel.isNotBlank()) append(" · ${s.qualityLabel}")
                                                    if (s.audioLanguages.isNotEmpty()) append(" · ${s.audioLanguages.joinToString("/")}")
                                                    if (s.subtitles.isNotEmpty()) append(" · ${s.subtitles.size} leg.")
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (s.isTorrent && s.unsupportedReason != null) {
                                                Text(s.unsupportedReason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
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
