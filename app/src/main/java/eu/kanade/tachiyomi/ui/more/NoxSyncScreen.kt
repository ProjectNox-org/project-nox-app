package eu.kanade.tachiyomi.ui.more

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cash.sqldelight.async.coroutines.awaitAsOne
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.SavedSearchPreferences
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.sync.BilateralSyncOutcome
import eu.kanade.tachiyomi.data.sync.CategoryRecordDto
import eu.kanade.tachiyomi.data.sync.ChapterProgressDto
import eu.kanade.tachiyomi.data.sync.DeltaBatchPayload
import eu.kanade.tachiyomi.data.sync.ExtensionRefDto
import eu.kanade.tachiyomi.data.sync.FirstSyncChoice
import eu.kanade.tachiyomi.data.sync.FirstSyncDecisionDto
import eu.kanade.tachiyomi.data.sync.FirstSyncScope
import eu.kanade.tachiyomi.data.sync.HistoryRecordDto
import eu.kanade.tachiyomi.data.sync.NoxSyncClient
import eu.kanade.tachiyomi.data.sync.NoxSyncNsdDiscovery
import eu.kanade.tachiyomi.data.sync.NoxSyncStore
import eu.kanade.tachiyomi.data.sync.NoxSyncUiStatus
import eu.kanade.tachiyomi.data.sync.ProfileSyncPayloadDto
import eu.kanade.tachiyomi.data.sync.ReadStateChangeDto
import eu.kanade.tachiyomi.data.sync.RepoRefDto
import eu.kanade.tachiyomi.data.sync.RevisionMetaDto
import eu.kanade.tachiyomi.data.sync.SharedPreferencesPatchDto
import eu.kanade.tachiyomi.data.sync.SyncCategorySelectionDto
import eu.kanade.tachiyomi.data.sync.SyncContentType
import eu.kanade.tachiyomi.data.sync.TrustedSyncPeer
import eu.kanade.tachiyomi.data.sync.WorkKeyDto
import eu.kanade.tachiyomi.data.sync.WorkRecordDto
import eu.kanade.tachiyomi.data.sync.WorkTrackerRecordDto
import eu.kanade.tachiyomi.data.sync.XpEventDto
import eu.kanade.tachiyomi.data.sync.buildSelectionFromFlags
import eu.kanade.tachiyomi.data.sync.formatSyncPeerLabel
import eu.kanade.tachiyomi.data.sync.isRemoteRevisionNewer
import eu.kanade.tachiyomi.data.sync.missingHistoryDurationMs
import eu.kanade.tachiyomi.data.sync.normalizeCrossPlatformPath
import eu.kanade.tachiyomi.data.sync.normalizeEpochMs
import eu.kanade.tachiyomi.data.sync.normalizeSyncUrl
import eu.kanade.tachiyomi.data.sync.noxSyncJson
import eu.kanade.tachiyomi.data.sync.parseNoxPairingInput
import eu.kanade.tachiyomi.data.sync.prefMatchesSelection
import eu.kanade.tachiyomi.data.sync.reconcileSyncPeerLists
import eu.kanade.tachiyomi.data.sync.resolveLivePeerAddress
import eu.kanade.tachiyomi.data.sync.resolveSyncChapterUpdatedAtMs
import eu.kanade.tachiyomi.data.sync.resolveSyncWorkUpdatedAtMs
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import tachiyomi.data.Database
import tachiyomi.domain.manga.model.MangaUpdate
import eu.kanade.tachiyomi.data.sync.sanitizeRepoUrl
import eu.kanade.tachiyomi.data.sync.sanitizeSharedPrefs
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.ui.player.settings.PlayerPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.model.displayRepoName
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.UUID
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.nox_sync_code_too_short
import tachiyomi.i18n.nox_sync_decision_unify_done
import tachiyomi.i18n.nox_sync_decision_waiting_local
import tachiyomi.i18n.nox_sync_decision_waiting_peer
import tachiyomi.i18n.nox_sync_field_host
import tachiyomi.i18n.nox_sync_field_port
import tachiyomi.i18n.nox_sync_first_sync_body
import tachiyomi.i18n.nox_sync_first_sync_title
import tachiyomi.i18n.nox_sync_lan_devices
import tachiyomi.i18n.nox_sync_manual_connect
import tachiyomi.i18n.nox_sync_no_paired
import tachiyomi.i18n.nox_sync_pair_code_hint
import tachiyomi.i18n.nox_sync_pair_failed
import tachiyomi.i18n.nox_sync_paired_devices
import tachiyomi.i18n.nox_sync_paired_with
import tachiyomi.i18n.nox_sync_prefer_peer
import tachiyomi.i18n.nox_sync_prefer_this_device
import tachiyomi.i18n.nox_sync_revoke
import tachiyomi.i18n.nox_sync_revoked_badge
import tachiyomi.i18n.nox_sync_snapshots_title
import tachiyomi.i18n.nox_sync_status_blocked_divergence
import tachiyomi.i18n.nox_sync_status_disabled
import tachiyomi.i18n.nox_sync_status_error
import tachiyomi.i18n.nox_sync_status_offline_pending
import tachiyomi.i18n.nox_sync_status_paired
import tachiyomi.i18n.nox_sync_status_paused
import tachiyomi.i18n.nox_sync_status_searching
import tachiyomi.i18n.nox_sync_status_syncing
import tachiyomi.i18n.nox_sync_status_up_to_date
import tachiyomi.i18n.nox_sync_subtitle
import tachiyomi.i18n.nox_sync_title
import tachiyomi.i18n.nox_sync_unify_recommended
import tachiyomi.i18n.nox_sync_use_device
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

private data class SyncRunSummary(
    val sentCount: Int,
    val sentAcked: Long,
    val receivedApplied: Long,
    val mediaCount: Int,
    val resolvedHost: String,
    val resolvedPort: Int,
)

class NoxSyncScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val accentYellow = eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current
        val scope = rememberCoroutineScope()
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val parentBgActive = LocalNoxBackgroundActive.current
        val backgroundStyle by with(uiPreferences.appBackgroundStyle) {
            changes().collectAsState(initial = get())
        }
        val isBackgroundActive = parentBgActive || backgroundStyle != AppBackgroundStyle.NONE

        val store = remember { NoxSyncStore(context) }
        val getFavorites = remember { Injekt.get<GetFavorites>() }
        val getManga = remember { Injekt.get<GetManga>() }
        val getMangaByUrlAndSourceId = remember { Injekt.get<GetMangaByUrlAndSourceId>() }
        val database = remember { Injekt.get<Database>() }
        val updateManga = remember { Injekt.get<UpdateManga>() }
        val mediaTypeResolver = remember { Injekt.get<MediaTypeResolver>() }
        val entryMediaTypeRepository = remember { Injekt.get<tachiyomi.domain.manga.repository.EntryMediaTypeRepository>() }
        val getCategories = remember { Injekt.get<GetCategories>() }
        val createCategoryWithName = remember { Injekt.get<CreateCategoryWithName>() }
        val getChaptersByMangaId = remember { Injekt.get<GetChaptersByMangaId>() }
        val getChapter = remember { Injekt.get<GetChapter>() }
        val updateChapter = remember { Injekt.get<UpdateChapter>() }
        val getHistory = remember { Injekt.get<GetHistory>() }
        val upsertHistory = remember { Injekt.get<UpsertHistory>() }
        val getTracks = remember { Injekt.get<GetTracks>() }
        val trackerManager = remember { Injekt.get<TrackerManager>() }
        val getExtensionStores = remember { Injekt.get<GetExtensionStores>() }
        val addExtensionStore = remember { Injekt.get<AddExtensionStore>() }
        val extensionManager = remember { Injekt.get<ExtensionManager>() }
        val novelExtensionManager = remember { Injekt.get<NovelExtensionManager>() }
        val sourceManager = remember { Injekt.get<SourceManager>() }
        val readerPreferences = remember { Injekt.get<ReaderPreferences>() }
        val playerPreferences = remember { Injekt.get<PlayerPreferences>() }
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val storagePreferences = remember { Injekt.get<StoragePreferences>() }
        val feedPreferences = remember { Injekt.get<FeedPreferences>() }
        val savedSearchPreferences = remember { runCatching { Injekt.get<SavedSearchPreferences>() }.getOrNull() }
        val gamificationManager = remember { Injekt.get<NoxGamificationManager>() }
        val identity = remember { store.getOrCreateIdentity() }
        val state by store.state.collectAsState()
        val status by store.status.collectAsState()
        val lastError by store.lastError.collectAsState()

        val nsd = remember(identity.deviceId) { NoxSyncNsdDiscovery(context, identity.deviceId) }
        val lanPeers by nsd.peers.collectAsState()

        DisposableEffect(state.enabled) {
            if (state.enabled) nsd.start() else nsd.stop()
            onDispose { nsd.stop() }
        }

        var manualHost by remember { mutableStateOf("") }
        var manualPort by remember { mutableStateOf("49210") }
        var pairingCode by remember { mutableStateOf("") }
        var showAdvancedConnection by remember { mutableStateOf(false) }
        var isBusy by remember { mutableStateOf(false) }
        var feedback by remember { mutableStateOf<String?>(null) }
        var isError by remember { mutableStateOf(false) }
        var showFirstSyncModal by remember { mutableStateOf(false) }
        var pendingPeer by remember { mutableStateOf<TrustedSyncPeer?>(null) }
        var remoteConnectedHints by remember { mutableStateOf<List<String>>(emptyList()) }
        val checkedCats = remember {
            androidx.compose.runtime.mutableStateListOf<Boolean>().apply {
                repeat(15) { add(true) }
                add(false) // Downloads desmarcado por padrão
            }
        }
        val (dedupPaired, visibleLanPeers) = remember(state.peers, lanPeers) {
            reconcileSyncPeerLists(state.peers, lanPeers)
        }

        val codeTooShortMsg = stringResource(MR.strings.nox_sync_code_too_short)
        val pairFailedMsg = stringResource(MR.strings.nox_sync_pair_failed)
        val revokedLabel = stringResource(MR.strings.nox_sync_revoked_badge)
        val unifyDoneMsg = stringResource(MR.strings.nox_sync_decision_unify_done)
        val waitingLocalMsg = stringResource(MR.strings.nox_sync_decision_waiting_local)

        suspend fun syncPeerLive(
            peer: TrustedSyncPeer,
            reason: String,
            selection: SyncCategorySelectionDto = buildSelectionFromFlags(checkedCats),
        ) {
            isBusy = true
            feedback = null
            store.setStatus(NoxSyncUiStatus.SYNCING)
            val (liveHost, livePort) = resolveLivePeerAddress(peer, lanPeers)
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val nowMs = System.currentTimeMillis()
                    val favorites = getFavorites.await()
                    val allCategories = if (selection.categories) getCategories.await() else emptyList()
                    val categoryRecords = allCategories.map { cat ->
                        val ct = when (cat.mediaType) {
                            Category.MediaType.ANIME -> SyncContentType.ANIME
                            Category.MediaType.NOVEL -> SyncContentType.NOVEL
                            Category.MediaType.STREAMING -> SyncContentType.STREAMING
                            else -> SyncContentType.MANGA
                        }
                        CategoryRecordDto(
                            id = cat.id.toString(),
                            contentType = ct,
                            name = cat.name,
                            sortOrder = cat.order.toInt(),
                            flags = cat.flags,
                            revision = RevisionMetaDto(
                                lamport = nowMs,
                                updatedAtMs = nowMs,
                                updatedByDevice = identity.deviceId,
                                deleted = false,
                            ),
                        )
                    }

                    val workKeyByMangaId = HashMap<Long, WorkKeyDto>(favorites.size)
                    val chapterUrlById = HashMap<Long, String>()
                    val progressRecords = ArrayList<ChapterProgressDto>()
                    val historyRecords = ArrayList<HistoryRecordDto>()
                    val exportedHistoryKeys = HashSet<Pair<WorkKeyDto, String>>()

                    val workRecords = favorites.map { manga ->
                        val ct = when (mediaTypeResolver.contentTypeOf(manga.source, manga.id)) {
                            ContentType.ANIME -> SyncContentType.ANIME
                            ContentType.NOVEL -> SyncContentType.NOVEL
                            ContentType.STREAMING -> SyncContentType.STREAMING
                            else -> SyncContentType.MANGA
                        }
                        val wk = WorkKeyDto(
                            contentType = ct,
                            sourceId = manga.source,
                            normalizedUrl = normalizeSyncUrl(manga.url),
                        )
                        workKeyByMangaId[manga.id] = wk
                        val catIds = getCategories.await(manga.id).map { it.id.toString() }
                        val src = runCatching { sourceManager.get(manga.source) }.getOrNull()
                        val srcName = sourceManager.getFastSourceName(manga.source) ?: src?.name.orEmpty()
                        val srcLang = sourceManager.getFastSourceLang(manga.source) ?: src?.lang.orEmpty()

                        val chapters = getChaptersByMangaId.await(manga.id)
                        for (ch in chapters) {
                            val normItemUrl = normalizeSyncUrl(ch.url)
                            chapterUrlById[ch.id] = normItemUrl
                            if (ch.read || ch.bookmark || ch.lastPageRead > 0L) {
                                val updatedAt = resolveSyncChapterUpdatedAtMs(ch.lastModifiedAt, ch.dateFetch)
                                progressRecords.add(
                                    ChapterProgressDto(
                                        workKey = wk,
                                        itemUrl = normItemUrl,
                                        name = ch.name,
                                        number = ch.chapterNumber.toFloat(),
                                        scanlator = ch.scanlator,
                                        readOrWatched = ch.read,
                                        bookmark = ch.bookmark,
                                        lastPageOrMs = ch.lastPageRead,
                                        totalPagesOrMs = ch.totalSeconds,
                                        changeKind = if (ch.read) {
                                            ReadStateChangeDto.EXPLICIT_MARK_READ
                                        } else {
                                            ReadStateChangeDto.PROGRESS_UPDATE
                                        },
                                        lastReadAtMs = normalizeEpochMs(ch.lastModifiedAt),
                                        revision = RevisionMetaDto(
                                            lamport = nowMs,
                                            updatedAtMs = updatedAt,
                                            updatedByDevice = identity.deviceId,
                                            deleted = false,
                                        ),
                                    ),
                                )
                            }
                        }

                        val favHistory = runCatching { getHistory.await(manga.id) }.getOrDefault(emptyList())
                        for (h in favHistory) {
                            val readAtMs = h.readAt?.time ?: continue
                            val itemUrl = chapterUrlById[h.chapterId] ?: continue
                            exportedHistoryKeys.add(wk to itemUrl)
                            historyRecords.add(
                                HistoryRecordDto(
                                    workKey = wk,
                                    itemUrl = itemUrl,
                                    seenAtMs = readAtMs,
                                    durationMs = h.readDuration.coerceAtLeast(0L),
                                    revision = RevisionMetaDto(
                                        lamport = nowMs,
                                        updatedAtMs = readAtMs,
                                        updatedByDevice = identity.deviceId,
                                        deleted = false,
                                    ),
                                ),
                            )
                        }

                        WorkRecordDto(
                            key = wk,
                            title = manga.title,
                            author = manga.author,
                            artist = manga.artist,
                            description = manga.description,
                            coverUrl = manga.thumbnailUrl,
                            status = manga.status.toInt(),
                            favorite = manga.favorite,
                            categoryIds = catIds,
                            genres = manga.genre.orEmpty(),
                            sourceName = srcName,
                            sourceLang = srcLang,
                            revision = RevisionMetaDto(
                                lamport = nowMs,
                                updatedAtMs = resolveSyncWorkUpdatedAtMs(
                                    favoriteModifiedAt = manga.favoriteModifiedAt,
                                    lastModifiedAt = manga.lastModifiedAt,
                                    dateAdded = manga.dateAdded,
                                ),
                                updatedByDevice = identity.deviceId,
                                deleted = false,
                            ),
                        )
                    }

                    // Include recent non-favorite history entries (bounded to keep batch lean).
                    val recentHistory = runCatching { getHistory.subscribe("").first().take(200) }.getOrDefault(emptyList())
                    for (hw in recentHistory) {
                        val readAtMs = hw.readAt?.time ?: continue
                        val wk = workKeyByMangaId[hw.mangaId] ?: run {
                            val m = getManga.await(hw.mangaId) ?: continue
                            val ct = when (mediaTypeResolver.contentTypeOf(m.source, m.id)) {
                                ContentType.ANIME -> SyncContentType.ANIME
                                ContentType.NOVEL -> SyncContentType.NOVEL
                                ContentType.STREAMING -> SyncContentType.STREAMING
                                else -> SyncContentType.MANGA
                            }
                            WorkKeyDto(ct, m.source, normalizeSyncUrl(m.url)).also { workKeyByMangaId[m.id] = it }
                        }
                        val itemUrl = chapterUrlById[hw.chapterId] ?: run {
                            val ch = getChapter.await(hw.chapterId) ?: continue
                            normalizeSyncUrl(ch.url).also { chapterUrlById[ch.id] = it }
                        }
                        if (!exportedHistoryKeys.add(wk to itemUrl)) continue
                        historyRecords.add(
                            HistoryRecordDto(
                                workKey = wk,
                                itemUrl = itemUrl,
                                seenAtMs = readAtMs,
                                durationMs = hw.readDuration.coerceAtLeast(0L),
                                revision = RevisionMetaDto(
                                    lamport = nowMs,
                                    updatedAtMs = readAtMs,
                                    updatedByDevice = identity.deviceId,
                                    deleted = false,
                                ),
                            ),
                        )
                    }

                    val localRepos = runCatching { getExtensionStores.get() }.getOrDefault(emptyList())
                    val repoRecords = localRepos.mapNotNull { repo ->
                        val cleanUrl = sanitizeRepoUrl(repo.indexUrl) ?: return@mapNotNull null
                        RepoRefDto(
                            id = cleanUrl,
                            name = repo.displayRepoName(),
                            format = if (repo.isLegacy) "legacy" else "v2",
                            url = cleanUrl,
                            enabled = true,
                            revision = RevisionMetaDto(
                                lamport = nowMs,
                                updatedAtMs = nowMs,
                                updatedByDevice = identity.deviceId,
                                deleted = false,
                            ),
                        )
                    }

                    val extensionRecords = buildList {
                        for (ext in extensionManager.installedExtensionsFlow.value) {
                            add(
                                ExtensionRefDto(
                                    pkgName = ext.pkgName,
                                    contentType = if (ext.isAnime) SyncContentType.ANIME else SyncContentType.MANGA,
                                    sourceIds = ext.sources.mapNotNull { runCatching { it.id }.getOrNull() },
                                    repoUrl = ext.resolvedStoreIndexUrl?.let(::sanitizeRepoUrl).orEmpty(),
                                    versionName = ext.versionName,
                                    enabled = true,
                                    revision = RevisionMetaDto(
                                        lamport = nowMs,
                                        updatedAtMs = nowMs,
                                        updatedByDevice = identity.deviceId,
                                        deleted = false,
                                    ),
                                ),
                            )
                        }
                        for (ext in novelExtensionManager.installedExtensions.value) {
                            add(
                                ExtensionRefDto(
                                    pkgName = ext.plugin.id,
                                    contentType = SyncContentType.NOVEL,
                                    sourceIds = ext.sources.map { it.id },
                                    repoUrl = ext.plugin.repoUrl?.let(::sanitizeRepoUrl).orEmpty(),
                                    versionName = ext.plugin.version,
                                    enabled = true,
                                    revision = RevisionMetaDto(
                                        lamport = nowMs,
                                        updatedAtMs = nowMs,
                                        updatedByDevice = identity.deviceId,
                                        deleted = false,
                                    ),
                                ),
                            )
                        }
                    }

                    val rawPrefs: Map<String, JsonElement> = mapOf(
                        "pref_theme_mode_key" to JsonPrimitive(uiPreferences.themeMode.get().name),
                        "pref_app_theme" to JsonPrimitive(uiPreferences.appTheme.get().name),
                        "pref_app_layout_style" to JsonPrimitive(uiPreferences.layoutStyle.get().name),
                        "pref_app_background_style" to JsonPrimitive(uiPreferences.appBackgroundStyle.get().name),
                        "pref_app_background_animations" to JsonPrimitive(uiPreferences.backgroundAnimationsEnabled.get()),
                        "pref_ambient_effect" to JsonPrimitive(uiPreferences.ambientEffect.get()),
                        "pref_ambient_intensity" to JsonPrimitive(uiPreferences.ambientIntensity.get()),
                        "pref_nox_ambient_enabled" to JsonPrimitive(uiPreferences.noxAmbientEnabled.get()),
                        "pref_nox_ambient_intensity" to JsonPrimitive(uiPreferences.noxAmbientIntensity.get()),
                        "pref_performance_profile" to JsonPrimitive(uiPreferences.performanceProfile.get().name),
                        "pref_background_animation_mode" to JsonPrimitive(uiPreferences.backgroundAnimationMode.get().name),
                        "pref_reduced_image_cache" to JsonPrimitive(uiPreferences.reducedImageCache.get()),
                        "pref_low_concurrency_mode" to JsonPrimitive(uiPreferences.lowConcurrencyMode.get()),
                        "pref_custom_background_gif_path" to JsonPrimitive(normalizeCrossPlatformPath(uiPreferences.customBackgroundGifPath.get())),
                        "pref_custom_background_png_path" to JsonPrimitive(normalizeCrossPlatformPath(uiPreferences.customBackgroundPngPath.get())),
                        "pref_theme_dark_amoled_key" to JsonPrimitive(uiPreferences.themeDarkAmoled.get()),
                        "pref_custom_accent_hex" to JsonPrimitive(uiPreferences.customAccentHex.get()),
                        "pref_custom_secondary_accent_hex" to JsonPrimitive(uiPreferences.customSecondaryAccentHex.get()),
                        "relative_time_v2" to JsonPrimitive(uiPreferences.relativeTime.get()),
                        "app_date_format" to JsonPrimitive(uiPreferences.dateFormat.get()),
                        "app_time_format" to JsonPrimitive(uiPreferences.timeFormat.get().name),
                        "tablet_ui_mode" to JsonPrimitive(uiPreferences.tabletUiMode.get().name),
                        "pref_panorama_cover" to JsonPrimitive(uiPreferences.panoramaCover.get()),
                        "pref_theme_cover_based" to JsonPrimitive(uiPreferences.themeCoverBased.get()),
                        "pref_group_updates_by_title" to JsonPrimitive(uiPreferences.groupUpdatesByTitle.get()),
                        "pref_hide_mangas" to JsonPrimitive(uiPreferences.hideMangas.get()),
                        "pref_hide_animes" to JsonPrimitive(uiPreferences.hideAnimes.get()),
                        "pref_hide_novels" to JsonPrimitive(uiPreferences.hideNovels.get()),
                        "pref_hide_streaming" to JsonPrimitive(uiPreferences.hideStreaming.get()),
                        "pref_hide_feed_tab" to JsonPrimitive(uiPreferences.hideFeedTab.get()),
                        "pref_feed_sections" to JsonPrimitive(feedPreferences.rawSections.get()),
                        "pref_feed_show_saved_searches" to JsonPrimitive(feedPreferences.showSavedSearches.get()),
                        "pref_feed_timeout_seconds" to JsonPrimitive(feedPreferences.effectiveTimeoutSeconds()),
                        "pref_saved_searches" to JsonPrimitive(savedSearchPreferences?.raw?.get().orEmpty()),
                        "pref_move_history_to_more" to JsonPrimitive(uiPreferences.moveHistoryToMore.get()),
                        "show_translations" to JsonPrimitive(readerPreferences.showTranslations.get()),
                        "pref_enable_transitions_key" to JsonPrimitive(readerPreferences.pageTransitions.get()),
                        "pref_show_page_number_key" to JsonPrimitive(readerPreferences.showPageNumber.get()),
                        "fullscreen" to JsonPrimitive(readerPreferences.fullscreen.get()),
                        "pref_auto_webtoon" to JsonPrimitive(readerPreferences.autoWebtoon.get()),
                        "pref_default_reading_mode_key" to JsonPrimitive(readerPreferences.defaultReadingMode.get()),
                        "pref_image_scale_type_key" to JsonPrimitive(readerPreferences.imageScaleType.get()),
                        "pref_zoom_start_key" to JsonPrimitive(readerPreferences.zoomStart.get()),
                        "pref_reader_theme_key" to JsonPrimitive(readerPreferences.readerTheme.get()),
                        "crop_borders" to JsonPrimitive(readerPreferences.cropBorders.get()),
                        "crop_borders_webtoon" to JsonPrimitive(readerPreferences.cropBordersWebtoon.get()),
                        "webtoon_side_padding" to JsonPrimitive(readerPreferences.webtoonSidePadding.get()),
                        "pref_preserve_watching_position" to JsonPrimitive(playerPreferences.preserveWatchingPosition().get()),
                        "pref_progress_preference" to JsonPrimitive(playerPreferences.progressPreference().get()),
                        "player_fullscreen" to JsonPrimitive(playerPreferences.playerFullscreen().get()),
                        "pref_enable_skip_intro" to JsonPrimitive(playerPreferences.enableSkipIntro().get()),
                        "pref_player_speed" to JsonPrimitive(playerPreferences.playerSpeed().get()),
                        "pref_library_columns_portrait_key" to JsonPrimitive(libraryPreferences.portraitColumns.get()),
                        "pref_library_columns_landscape_key" to JsonPrimitive(libraryPreferences.landscapeColumns.get()),
                        "pref_series_merging_enabled" to JsonPrimitive(libraryPreferences.seriesMergingEnabled.get()),
                        "storage_dir" to JsonPrimitive(normalizeCrossPlatformPath(storagePreferences.baseStorageDirectory.get())),
                        "auto_translate_after_download" to JsonPrimitive(translationPreferences.autoTranslateAfterDownload().get()),
                        "nox_live_translate_online" to JsonPrimitive(translationPreferences.liveTranslateOnline().get()),
                        "auto_translate_novels" to JsonPrimitive(translationPreferences.autoTranslateNovels().get()),
                        "translate_sound_effects" to JsonPrimitive(translationPreferences.translateSoundEffects().get()),
                        "translate_language_from" to JsonPrimitive(translationPreferences.translateFromLanguage().get()),
                        "translate_language_to" to JsonPrimitive(translationPreferences.translateToLanguage().get()),
                        "novel_translate_language_from" to JsonPrimitive(translationPreferences.novelTranslateFromLanguage().get()),
                        "novel_translate_language_to" to JsonPrimitive(translationPreferences.novelTranslateToLanguage().get()),
                        "translation_engine" to JsonPrimitive(translationPreferences.translationEngine().get()),
                        "ocr_engine" to JsonPrimitive(translationPreferences.ocrEngine().get()),
                        "novel_translation_engine" to JsonPrimitive(translationPreferences.novelTranslationEngine().get()),
                        "translation_font" to JsonPrimitive(translationPreferences.translationFont().get()),
                        "deepseek_model" to JsonPrimitive(translationPreferences.deepSeekModel().get()),
                        "libretranslate_url" to JsonPrimitive(translationPreferences.libreTranslateUrl().get()),
                        "custom_openai_endpoint" to JsonPrimitive(translationPreferences.customOpenAiEndpoint().get()),
                        "custom_openai_model" to JsonPrimitive(translationPreferences.customOpenAiModel().get()),
                    )
                    val safePrefs = if (selection.preferences) {
                        sanitizeSharedPrefs(rawPrefs).filterKeys { prefMatchesSelection(it, selection) }
                    } else {
                        emptyMap()
                    }
                    val prefsPatch = SharedPreferencesPatchDto(
                        entries = safePrefs,
                        revision = RevisionMetaDto(
                            lamport = nowMs,
                            updatedAtMs = nowMs,
                            updatedByDevice = identity.deviceId,
                            deleted = false,
                        ),
                    )

                    val allowedMediaExts = setOf("png", "jpg", "jpeg", "gif", "webp")
                    fun pickAsset(path: String, base: String): Pair<String, File>? {
                        if (path.isBlank()) return null
                        val f = File(path)
                        if (!f.isFile || f.length() <= 0L || f.length() > 16L * 1024L * 1024L) return null
                        val ext = f.extension.lowercase(Locale.ROOT)
                        if (ext !in allowedMediaExts) return null
                        return "profile/$base.$ext" to f
                    }

                    val localProfile = gamificationManager.profile.value
                    val avatarAsset = pickAsset(localProfile.avatarPath, "avatar")
                    val bannerAsset = pickAsset(localProfile.bannerPath, "banner")
                    val activeBgStyle = uiPreferences.appBackgroundStyle.get()
                    val wallpaperRaw = when (activeBgStyle) {
                        eu.kanade.domain.ui.model.AppBackgroundStyle.CUSTOM_GIF ->
                            uiPreferences.customBackgroundGifPath.get().ifBlank { uiPreferences.customBackgroundPngPath.get() }
                        eu.kanade.domain.ui.model.AppBackgroundStyle.CUSTOM_PNG ->
                            uiPreferences.customBackgroundPngPath.get().ifBlank { uiPreferences.customBackgroundGifPath.get() }
                        else -> uiPreferences.customBackgroundGifPath.get().ifBlank { uiPreferences.customBackgroundPngPath.get() }
                    }
                    val wallpaperAsset = pickAsset(wallpaperRaw, "wallpaper")
                    val mediaAssetsToSend = if (selection.mediaAssets || selection.downloads) {
                        listOfNotNull(avatarAsset, bannerAsset, wallpaperAsset)
                    } else {
                        emptyList()
                    }

                    val gamiState = gamificationManager.state.value
                    val connectedHints = buildSet {
                        runCatching {
                            trackerManager.trackers.filter { it.isLoggedIn }.forEach { add(it.name) }
                        }
                    }.toList()
                    val profilePayload = ProfileSyncPayloadDto(
                        nickname = localProfile.displayName,
                        bio = localProfile.bio,
                        avatarRelPath = avatarAsset?.first,
                        bannerRelPath = bannerAsset?.first,
                        wallpaperRelPath = wallpaperAsset?.first,
                        privacyHideNsfw = !localProfile.showStats,
                        updatedAtMs = nowMs,
                        featuredAchievements = localProfile.featuredAchievements,
                        showName = localProfile.showName,
                        showBio = localProfile.showBio,
                        showAvatar = localProfile.showAvatar,
                        showStats = localProfile.showStats,
                        showLevelXp = localProfile.showLevelXp,
                        showAchievements = localProfile.showAchievements,
                        gamificationEnabled = true,
                        longestStreak = gamiState.longestStreak.toLong(),
                        unlockedAt = gamiState.unlockedAt,
                        connectedServicesHint = connectedHints,
                    )
                    val rewardById = NoxGamificationManager.ACHIEVEMENTS.associate { it.id to it.xpReward }
                    val xpEventRecords = if (selection.achievementsXp) {
                        gamiState.unlockedAt.map { (achId, unlockedMs) ->
                            XpEventDto(
                                eventId = "ach_$achId",
                                kind = "achievement_unlock",
                                deltaXp = rewardById[achId] ?: 0,
                                occurredAtMs = unlockedMs,
                                deviceId = identity.deviceId,
                            )
                        }
                    } else {
                        emptyList()
                    }

                    val allTracks = if (selection.trackers) {
                        runCatching { getTracks.awaitAll() }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val trackerRecords = allTracks.mapNotNull { tr ->
                        val wk = workKeyByMangaId[tr.mangaId] ?: run {
                            val m = getManga.await(tr.mangaId) ?: return@mapNotNull null
                            val ct = when (mediaTypeResolver.contentTypeOf(m.source, m.id)) {
                                ContentType.ANIME -> SyncContentType.ANIME
                                ContentType.NOVEL -> SyncContentType.NOVEL
                                ContentType.STREAMING -> SyncContentType.STREAMING
                                else -> SyncContentType.MANGA
                            }
                            WorkKeyDto(ct, m.source, normalizeSyncUrl(m.url)).also { workKeyByMangaId[m.id] = it }
                        }
                        val serviceSlug = trackerManager.get(tr.trackerId)?.name
                            ?.lowercase(Locale.ROOT)
                            ?.replace(" ", "_")
                            ?: "tracker_${tr.trackerId}"
                        WorkTrackerRecordDto(
                            workKey = wk,
                            serviceId = serviceSlug,
                            remoteId = tr.remoteId.toString(),
                            remoteTitle = tr.title,
                            status = tr.status.toString(),
                            progress = tr.lastChapterRead.toLong(),
                            totalUnits = tr.totalChapters,
                            score = tr.score,
                            startedAt = if (tr.startDate > 0L) tr.startDate.toString() else "",
                            finishedAt = if (tr.finishDate > 0L) tr.finishDate.toString() else "",
                            revision = RevisionMetaDto(
                                lamport = nowMs,
                                updatedAtMs = nowMs,
                                updatedByDevice = identity.deviceId,
                                deleted = false,
                            ),
                        )
                    }

                    val snapshotJson = buildJsonObject {
                        put("peer", peer.deviceId)
                        put("works", workRecords.size)
                        put("categories", categoryRecords.size)
                        put("progress", progressRecords.size)
                        put("history", historyRecords.size)
                        put("xp_events", xpEventRecords.size)
                        put("repos", repoRecords.size)
                        put("extensions", extensionRecords.size)
                        put("prefs", safePrefs.size)
                        put("trackers", trackerRecords.size)
                        put("media", mediaAssetsToSend.size)
                    }
                    store.createSafetySnapshot(reason, noxSyncJson.encodeToString(JsonElement.serializer(), snapshotJson))

                    val filteredWorks = if (selection.library) workRecords else emptyList()
                    val filteredProgress = progressRecords.filter { pr ->
                        when (pr.workKey.contentType) {
                            SyncContentType.ANIME -> selection.progressAnime
                            SyncContentType.STREAMING -> selection.progressAnime || selection.progress
                            SyncContentType.NOVEL -> selection.progressNovel
                            SyncContentType.MANGA -> selection.progressManga
                        }
                    }
                    val filteredHistory = if (selection.history) historyRecords else emptyList()
                    val filteredRepos = if (selection.reposExtensions) repoRecords else emptyList()
                    val filteredExtensions = if (selection.reposExtensions) extensionRecords else emptyList()
                    val filteredProfile = if (selection.profileXp) profilePayload else null

                    val batch = DeltaBatchPayload(
                        batchId = UUID.randomUUID().toString(),
                        senderDeviceId = identity.deviceId,
                        lamport = nowMs,
                        works = filteredWorks,
                        categories = categoryRecords,
                        progress = filteredProgress,
                        history = filteredHistory,
                        xpEvents = xpEventRecords,
                        repos = filteredRepos,
                        extensions = filteredExtensions,
                        prefs = if (safePrefs.isNotEmpty()) prefsPatch else null,
                        selection = selection,
                        profile = filteredProfile,
                        workTrackers = trackerRecords,
                        isFinal = true,
                    )
                    val sentCount = filteredWorks.size +
                        categoryRecords.size +
                        filteredProgress.size +
                        filteredHistory.size +
                        xpEventRecords.size +
                        filteredRepos.size +
                        filteredExtensions.size +
                        trackerRecords.size +
                        (if (safePrefs.isNotEmpty()) 1 else 0) +
                        (if (filteredProfile != null) 1 else 0)

                    val client = NoxSyncClient(identity, state.displayName, "android")
                    var activeHost = liveHost
                    var activePort = livePort
                    val connectedSession = try {
                        client.resumeAndConnect(activeHost, activePort, peer)
                    } catch (firstErr: Exception) {
                        // §17 IP-change auto-rediscovery: probe NSD peers again before failing.
                        val freshPeers = nsd.peers.value
                        val rediscovered = freshPeers.firstOrNull {
                            !it.deviceId.isNullOrBlank() && it.deviceId == peer.deviceId
                        } ?: freshPeers.firstOrNull {
                            it.host != activeHost && it.displayName.equals(peer.displayName, ignoreCase = true)
                        }
                        if (rediscovered != null) {
                            activeHost = rediscovered.host
                            activePort = rediscovered.port
                            client.resumeAndConnect(activeHost, activePort, peer)
                        } else {
                            throw firstErr
                        }
                    }
                    connectedSession.use { session ->
                        val sentAcked = client.sendDeltaBatch(session, batch)
                        var receivedApplied = 0L

                        // Receive responder echo and compute real semantic-diff applied count.
                        runCatching {
                            client.recvDeltaBatchAndAck(session) { incoming ->
                                runBlocking {
                                    var applied = 0L

                                    // 1. Categories (create only if absent by name + contentType).
                                    val existingCats = getCategories.await()
                                    val existingCatKeys = existingCats.map { c ->
                                        val ct = when (c.mediaType) {
                                            Category.MediaType.ANIME -> SyncContentType.ANIME
                                            Category.MediaType.NOVEL -> SyncContentType.NOVEL
                                            Category.MediaType.STREAMING -> SyncContentType.STREAMING
                                            else -> SyncContentType.MANGA
                                        }
                                        ct to c.name.trim().lowercase(Locale.ROOT)
                                    }.toMutableSet()
                                    for (cat in incoming.categories) {
                                        if (cat.revision.deleted) continue
                                        val key = cat.contentType to cat.name.trim().lowercase(Locale.ROOT)
                                        if (cat.name.isBlank() || key in existingCatKeys) continue
                                        val ctFlag = when (cat.contentType) {
                                            SyncContentType.ANIME -> Category.MediaType.ANIME.flag
                                            SyncContentType.NOVEL -> Category.MediaType.NOVEL.flag
                                            SyncContentType.STREAMING -> Category.MediaType.STREAMING.flag
                                            SyncContentType.MANGA -> Category.MediaType.MANGA.flag
                                        }
                                        if (createCategoryWithName.await(cat.name.trim(), ctFlag) is CreateCategoryWithName.Result.Success) {
                                            existingCatKeys.add(key)
                                            applied += 1L
                                        }
                                    }

                                    // 1b. Works (upsert incoming favorite works from peer).
                                    for (inc in incoming.works) {
                                        if (inc.title.isBlank() || inc.key.normalizedUrl.isBlank()) continue
                                        val mappedContentType = when (inc.key.contentType) {
                                            SyncContentType.ANIME -> ContentType.ANIME
                                            SyncContentType.NOVEL -> ContentType.NOVEL
                                            SyncContentType.STREAMING -> ContentType.STREAMING
                                            SyncContentType.MANGA -> ContentType.MANGA
                                        }
                                        val existing = getMangaByUrlAndSourceId.await(
                                            inc.key.normalizedUrl,
                                            inc.key.sourceId,
                                        )
                                        val safeCover = inc.coverUrl?.takeIf {
                                            it.startsWith("http://") || it.startsWith("https://")
                                        }
                                        if (existing == null) {
                                            if (!inc.revision.deleted && inc.favorite) {
                                                val insertedId = runCatching {
                                                    database.mangasQueries.insertReturningId(
                                                        source = inc.key.sourceId,
                                                        url = inc.key.normalizedUrl,
                                                        artist = inc.artist,
                                                        author = inc.author,
                                                        description = inc.description,
                                                        genre = inc.genres.ifEmpty { null },
                                                        title = inc.title,
                                                        status = inc.status.toLong(),
                                                        thumbnailUrl = safeCover,
                                                        favorite = true,
                                                        lastUpdate = inc.revision.updatedAtMs.coerceAtLeast(0L),
                                                        nextUpdate = 0L,
                                                        calculateInterval = 0L,
                                                        initialized = false,
                                                        viewerFlags = 0L,
                                                        chapterFlags = 0L,
                                                        coverLastModified = 0L,
                                                        dateAdded = inc.revision.updatedAtMs.coerceAtLeast(System.currentTimeMillis()),
                                                        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                                                        version = 1L,
                                                        notes = "",
                                                        memo = kotlinx.serialization.json.JsonObject(emptyMap()),
                                                    ).awaitAsOne()
                                                }.getOrNull()
                                                if (insertedId != null) {
                                                    runCatching {
                                                        entryMediaTypeRepository.set(insertedId, mappedContentType)
                                                    }
                                                    applied += 1L
                                                }
                                            }
                                        } else if (!inc.revision.deleted && inc.favorite) {
                                            runCatching {
                                                if (entryMediaTypeRepository.get(existing.id) != mappedContentType) {
                                                    entryMediaTypeRepository.set(existing.id, mappedContentType)
                                                }
                                            }
                                            val newerRemote = isRemoteRevisionNewer(
                                                remoteAtMs = inc.revision.updatedAtMs,
                                                remoteDeviceId = inc.revision.updatedByDevice,
                                                localAtRaw = existing.lastModifiedAt,
                                                localDeviceId = identity.deviceId,
                                                remoteLamport = inc.revision.lamport,
                                            )
                                            val titleChanged = newerRemote && inc.title.isNotBlank() && inc.title != existing.title
                                            val authorChanged = newerRemote && !inc.author.isNullOrBlank() && inc.author != existing.author
                                            val coverChanged = newerRemote && !safeCover.isNullOrBlank() && safeCover != existing.thumbnailUrl
                                            val descChanged = newerRemote && !inc.description.isNullOrBlank() && inc.description != existing.description
                                            if (!existing.favorite || titleChanged || authorChanged || coverChanged || descChanged) {
                                                updateManga.await(
                                                    MangaUpdate(
                                                        id = existing.id,
                                                        favorite = true,
                                                        title = if (titleChanged || existing.title.isBlank()) inc.title else existing.title,
                                                        author = if (authorChanged || existing.author.isNullOrBlank()) inc.author else existing.author,
                                                        thumbnailUrl = if (coverChanged || existing.thumbnailUrl.isNullOrBlank()) safeCover else existing.thumbnailUrl,
                                                        description = if (descChanged || existing.description.isNullOrBlank()) inc.description else existing.description,
                                                    ),
                                                )
                                                applied += 1L
                                            }
                                        } else if (
                                            inc.revision.deleted &&
                                            existing.favorite &&
                                            isRemoteRevisionNewer(
                                                remoteAtMs = inc.revision.updatedAtMs,
                                                remoteDeviceId = inc.revision.updatedByDevice,
                                                localAtRaw = existing.lastModifiedAt,
                                                localDeviceId = identity.deviceId,
                                                remoteLamport = inc.revision.lamport,
                                            )
                                        ) {
                                            updateManga.await(
                                                MangaUpdate(
                                                    id = existing.id,
                                                    favorite = false,
                                                ),
                                            )
                                            applied += 1L
                                        }
                                    }

                                    // 2. Progress (semantic diff against existing local chapters only).
                                    for (inc in incoming.progress) {
                                        val localManga = getMangaByUrlAndSourceId.await(
                                            inc.workKey.normalizedUrl,
                                            inc.workKey.sourceId,
                                        ) ?: continue
                                        val localCh = getChapter.await(inc.itemUrl, localManga.id) ?: continue
                                        val sameState = localCh.read == inc.readOrWatched &&
                                            localCh.bookmark == inc.bookmark &&
                                            localCh.lastPageRead == inc.lastPageOrMs
                                        if (sameState) continue
                                        val isExplicitReset = inc.changeKind == ReadStateChangeDto.EXPLICIT_MARK_UNREAD_RESET && localCh.read
                                        if (
                                            !isExplicitReset &&
                                            !isRemoteRevisionNewer(
                                                remoteAtMs = inc.revision.updatedAtMs,
                                                remoteDeviceId = inc.revision.updatedByDevice,
                                                localAtRaw = localCh.lastModifiedAt,
                                                localDeviceId = identity.deviceId,
                                                remoteLamport = inc.revision.lamport,
                                            )
                                        ) {
                                            continue
                                        }
                                        updateChapter.await(
                                            ChapterUpdate(
                                                id = localCh.id,
                                                read = inc.readOrWatched,
                                                bookmark = inc.bookmark,
                                                lastPageRead = inc.lastPageOrMs,
                                            ),
                                        )
                                        applied += 1L
                                    }

                                    // 3. History (upsert only when newer or longer duration).
                                    for (inc in incoming.history) {
                                        if (inc.seenAtMs <= 0L) continue
                                        val localManga = getMangaByUrlAndSourceId.await(
                                            inc.workKey.normalizedUrl,
                                            inc.workKey.sourceId,
                                        ) ?: continue
                                        val localCh = getChapter.await(inc.itemUrl, localManga.id) ?: continue
                                        val existingHist = getHistory.await(localManga.id)
                                            .firstOrNull { it.chapterId == localCh.id }
                                        val existingMs = existingHist?.readAt?.time ?: 0L
                                        val existingDur = existingHist?.readDuration ?: 0L
                                        if (inc.seenAtMs <= existingMs && inc.durationMs <= existingDur) continue
                                        upsertHistory.await(
                                            HistoryUpdate(
                                                chapterId = localCh.id,
                                                readAt = Date(maxOf(inc.seenAtMs, existingMs)),
                                                sessionReadDuration = missingHistoryDurationMs(existingDur, inc.durationMs),
                                            ),
                                        )
                                        applied += 1L
                                    }

                                    // 4. Repos (only sanitized HTTP(S) URLs not already present).
                                    val knownRepoUrls = getExtensionStores.get()
                                        .mapNotNull { sanitizeRepoUrl(it.indexUrl) }
                                        .toMutableSet()
                                    for (repo in incoming.repos) {
                                        if (repo.revision.deleted) continue
                                        val clean = sanitizeRepoUrl(repo.url) ?: continue
                                        if (clean in knownRepoUrls) continue
                                        if (runCatching { addExtensionStore(clean) }.getOrNull()?.isSuccess == true) {
                                            knownRepoUrls.add(clean)
                                            applied += 1L
                                        }
                                    }

                                    // 5. Profile metadata + visibility (silent, zero dup XP/pop-up).
                                    incoming.profile?.let { incProfile ->
                                        val cur = gamificationManager.profile.value
                                        val nextName = incProfile.nickname.ifBlank { cur.displayName }
                                        val nextBio = incProfile.bio.ifBlank { cur.bio }
                                        val nextFeatured = if (incProfile.featuredAchievements.isNotEmpty()) incProfile.featuredAchievements else cur.featuredAchievements
                                        gamificationManager.updateProfile {
                                            it.copy(
                                                displayName = nextName,
                                                bio = nextBio,
                                                featuredAchievements = nextFeatured,
                                                showName = incProfile.showName,
                                                showBio = incProfile.showBio,
                                                showAvatar = incProfile.showAvatar,
                                                showStats = incProfile.showStats && !incProfile.privacyHideNsfw,
                                                showLevelXp = incProfile.showLevelXp,
                                                showAchievements = incProfile.showAchievements,
                                            )
                                        }
                                        val cleanHints = incProfile.connectedServicesHint
                                            .map { it.trim() }
                                            .filter {
                                                it.isNotEmpty() && it.length <= 48 &&
                                                    !it.contains('=') && !it.contains(':') &&
                                                    !it.lowercase(Locale.ROOT).contains("token") &&
                                                    !it.lowercase(Locale.ROOT).contains("secret")
                                            }
                                            .distinct()
                                        if (cleanHints.isNotEmpty()) {
                                            remoteConnectedHints = cleanHints
                                        }
                                        applied += 1L
                                    }

                                    // 6. Safe allowlisted non-secret preferences (defense-in-depth sanitized).
                                    incoming.prefs?.entries?.let(::sanitizeSharedPrefs)?.let { entries ->
                                        fun applyBool(key: String, getter: () -> Boolean, setter: (Boolean) -> Unit) {
                                            val v = (entries[key] as? JsonPrimitive)?.booleanOrNull ?: return
                                            if (getter() != v) {
                                                setter(v)
                                                applied += 1L
                                            }
                                        }
                                        fun applyInt(key: String, getter: () -> Int, setter: (Int) -> Unit) {
                                            val v = (entries[key] as? JsonPrimitive)?.intOrNull ?: return
                                            if (getter() != v) {
                                                setter(v)
                                                applied += 1L
                                            }
                                        }
                                        fun applyFloat(key: String, getter: () -> Float, setter: (Float) -> Unit) {
                                            val v = (entries[key] as? JsonPrimitive)?.floatOrNull ?: return
                                            if (getter() != v) {
                                                setter(v)
                                                applied += 1L
                                            }
                                        }
                                        fun applyString(key: String, getter: () -> String, setter: (String) -> Unit) {
                                            val prim = entries[key] as? JsonPrimitive ?: return
                                            if (!prim.isString) return
                                            val v = prim.contentOrNull ?: return
                                            if (getter() != v) {
                                                setter(v)
                                                applied += 1L
                                            }
                                        }
                                        applyBool("pref_theme_dark_amoled_key", uiPreferences.themeDarkAmoled::get, uiPreferences.themeDarkAmoled::set)
                                        applyBool("pref_app_background_animations", uiPreferences.backgroundAnimationsEnabled::get, uiPreferences.backgroundAnimationsEnabled::set)
                                        applyInt("pref_ambient_effect", uiPreferences.ambientEffect::get) { v -> if (v in 0..8) uiPreferences.ambientEffect.set(v) }
                                        if (!entries.containsKey("pref_ambient_effect")) {
                                            applyInt("ui.ambientEffect", uiPreferences.ambientEffect::get) { v -> if (v in 0..8) uiPreferences.ambientEffect.set(v) }
                                        }
                                        applyInt("pref_ambient_intensity", uiPreferences.ambientIntensity::get) { v -> if (v in 1..3) uiPreferences.ambientIntensity.set(v) }
                                        if (!entries.containsKey("pref_ambient_intensity")) {
                                            applyInt("ui.ambientIntensity", uiPreferences.ambientIntensity::get) { v -> if (v in 1..3) uiPreferences.ambientIntensity.set(v) }
                                        }
                                        applyBool("pref_nox_ambient_enabled", uiPreferences.noxAmbientEnabled::get, uiPreferences.noxAmbientEnabled::set)
                                        if (!entries.containsKey("pref_nox_ambient_enabled")) {
                                            applyBool("ui.noxAmbientEnabled", uiPreferences.noxAmbientEnabled::get, uiPreferences.noxAmbientEnabled::set)
                                        }
                                        applyString("pref_nox_ambient_intensity", uiPreferences.noxAmbientIntensity::get, uiPreferences.noxAmbientIntensity::set)
                                        if (!entries.containsKey("pref_nox_ambient_intensity")) {
                                            applyString("ui.noxAmbientIntensity", uiPreferences.noxAmbientIntensity::get, uiPreferences.noxAmbientIntensity::set)
                                        }
                                        val bgStyleRaw = (entries["pref_app_background_style"] ?: entries["ui.backgroundStyle"])
                                            ?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.contentOrNull
                                        if (!bgStyleRaw.isNullOrBlank()) {
                                            runCatching { eu.kanade.domain.ui.model.AppBackgroundStyle.valueOf(bgStyleRaw) }.getOrNull()?.let { st ->
                                                if (uiPreferences.appBackgroundStyle.get() != st) {
                                                    uiPreferences.appBackgroundStyle.set(st)
                                                    applied += 1L
                                                }
                                            }
                                        }
                                        applyBool("pref_reduced_image_cache", uiPreferences.reducedImageCache::get, uiPreferences.reducedImageCache::set)
                                        applyBool("pref_low_concurrency_mode", uiPreferences.lowConcurrencyMode::get, uiPreferences.lowConcurrencyMode::set)
                                        applyString("pref_custom_accent_hex", uiPreferences.customAccentHex::get, uiPreferences.customAccentHex::set)
                                        applyString("pref_custom_secondary_accent_hex", uiPreferences.customSecondaryAccentHex::get, uiPreferences.customSecondaryAccentHex::set)
                                        if (!entries.containsKey("pref_custom_accent_hex")) {
                                            applyString("ui.accentPrimaryHex", uiPreferences.customAccentHex::get, uiPreferences.customAccentHex::set)
                                        }
                                        if (!entries.containsKey("pref_custom_secondary_accent_hex")) {
                                            applyString("ui.accentSecondaryHex", uiPreferences.customSecondaryAccentHex::get, uiPreferences.customSecondaryAccentHex::set)
                                        }
                                        applyBool("relative_time_v2", uiPreferences.relativeTime::get, uiPreferences.relativeTime::set)
                                        applyBool("pref_panorama_cover", uiPreferences.panoramaCover::get, uiPreferences.panoramaCover::set)
                                        applyBool("pref_theme_cover_based", uiPreferences.themeCoverBased::get, uiPreferences.themeCoverBased::set)
                                        applyBool("pref_group_updates_by_title", uiPreferences.groupUpdatesByTitle::get, uiPreferences.groupUpdatesByTitle::set)
                                        applyBool("pref_hide_mangas", uiPreferences.hideMangas::get, uiPreferences.hideMangas::set)
                                        applyBool("pref_hide_animes", uiPreferences.hideAnimes::get, uiPreferences.hideAnimes::set)
                                        applyBool("pref_hide_novels", uiPreferences.hideNovels::get, uiPreferences.hideNovels::set)
                                        applyBool("pref_hide_streaming", uiPreferences.hideStreaming::get, uiPreferences.hideStreaming::set)
                                        if (uiPreferences.hideMangas.get() && uiPreferences.hideAnimes.get() && uiPreferences.hideNovels.get() && uiPreferences.hideStreaming.get()) {
                                            uiPreferences.hideMangas.set(false)
                                        }
                                        applyBool("pref_hide_feed_tab", uiPreferences.hideFeedTab::get, uiPreferences.hideFeedTab::set)
                                        applyBool("pref_feed_show_saved_searches", feedPreferences.showSavedSearches::get, feedPreferences.showSavedSearches::set)
                                        applyInt("pref_feed_timeout_seconds", feedPreferences::effectiveTimeoutSeconds) { next ->
                                            if (next in 15..120) feedPreferences.feedTimeoutSeconds.set(next)
                                        }
                                        applyString("pref_feed_sections", feedPreferences.rawSections::get) { raw ->
                                            if (raw.isBlank() || runCatching { noxSyncJson.decodeFromString<List<eu.kanade.domain.feed.FeedSection>>(raw) }.isSuccess) {
                                                feedPreferences.rawSections.set(raw)
                                            }
                                        }
                                        if (savedSearchPreferences != null) {
                                            applyString("pref_saved_searches", savedSearchPreferences.raw::get) { raw ->
                                                if (raw.isBlank() || runCatching { noxSyncJson.decodeFromString<List<eu.kanade.domain.feed.SavedSearch>>(raw) }.isSuccess) {
                                                    savedSearchPreferences.raw.set(raw)
                                                }
                                            }
                                        }
                                        applyBool("pref_move_history_to_more", uiPreferences.moveHistoryToMore::get, uiPreferences.moveHistoryToMore::set)
                                        applyBool("show_translations", readerPreferences.showTranslations::get, readerPreferences.showTranslations::set)
                                        applyBool("pref_enable_transitions_key", readerPreferences.pageTransitions::get, readerPreferences.pageTransitions::set)
                                        applyBool("pref_show_page_number_key", readerPreferences.showPageNumber::get, readerPreferences.showPageNumber::set)
                                        applyBool("fullscreen", readerPreferences.fullscreen::get, readerPreferences.fullscreen::set)
                                        applyBool("pref_auto_webtoon", readerPreferences.autoWebtoon::get, readerPreferences.autoWebtoon::set)
                                        applyInt("pref_default_reading_mode_key", readerPreferences.defaultReadingMode::get, readerPreferences.defaultReadingMode::set)
                                        applyInt("pref_image_scale_type_key", readerPreferences.imageScaleType::get, readerPreferences.imageScaleType::set)
                                        applyInt("pref_zoom_start_key", readerPreferences.zoomStart::get, readerPreferences.zoomStart::set)
                                        applyInt("pref_reader_theme_key", readerPreferences.readerTheme::get, readerPreferences.readerTheme::set)
                                        applyBool("crop_borders", readerPreferences.cropBorders::get, readerPreferences.cropBorders::set)
                                        applyBool("crop_borders_webtoon", readerPreferences.cropBordersWebtoon::get, readerPreferences.cropBordersWebtoon::set)
                                        applyInt("webtoon_side_padding", readerPreferences.webtoonSidePadding::get, readerPreferences.webtoonSidePadding::set)
                                        applyBool("pref_preserve_watching_position", { playerPreferences.preserveWatchingPosition().get() }, { playerPreferences.preserveWatchingPosition().set(it) })
                                        applyFloat("pref_progress_preference", { playerPreferences.progressPreference().get() }, { playerPreferences.progressPreference().set(it) })
                                        applyBool("player_fullscreen", { playerPreferences.playerFullscreen().get() }, { playerPreferences.playerFullscreen().set(it) })
                                        applyBool("pref_enable_skip_intro", { playerPreferences.enableSkipIntro().get() }, { playerPreferences.enableSkipIntro().set(it) })
                                        applyFloat("pref_player_speed", { playerPreferences.playerSpeed().get() }, { playerPreferences.playerSpeed().set(it) })
                                        applyBool("auto_translate_after_download", { translationPreferences.autoTranslateAfterDownload().get() }, { next ->
                                            translationPreferences.autoTranslateAfterDownload().set(next)
                                            if (!next) runCatching { Injekt.get<eu.kanade.translation.TranslationManager>().cancelPendingAutomaticTranslations() }
                                        })
                                        applyBool("nox_live_translate_online", { translationPreferences.liveTranslateOnline().get() }, { translationPreferences.liveTranslateOnline().set(it) })
                                        applyBool("auto_translate_novels", { translationPreferences.autoTranslateNovels().get() }, { next ->
                                            translationPreferences.autoTranslateNovels().set(next)
                                            if (!next) runCatching { eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.cancelPendingAutomaticTranslations(context) }
                                        })
                                        applyBool("translate_sound_effects", { translationPreferences.translateSoundEffects().get() }, { translationPreferences.translateSoundEffects().set(it) })
                                        applyString("translate_language_from", { translationPreferences.translateFromLanguage().get() }, { translationPreferences.translateFromLanguage().set(it) })
                                        applyString("translate_language_to", { translationPreferences.translateToLanguage().get() }, { translationPreferences.translateToLanguage().set(it) })
                                        applyString("novel_translate_language_from", { translationPreferences.novelTranslateFromLanguage().get() }, { translationPreferences.novelTranslateFromLanguage().set(it) })
                                        applyString("novel_translate_language_to", { translationPreferences.novelTranslateToLanguage().get() }, { translationPreferences.novelTranslateToLanguage().set(it) })
                                        applyInt("translation_engine", { translationPreferences.translationEngine().get() }, { translationPreferences.translationEngine().set(it) })
                                        applyInt("ocr_engine", { translationPreferences.ocrEngine().get() }, { translationPreferences.ocrEngine().set(it) })
                                        applyInt("novel_translation_engine", { translationPreferences.novelTranslationEngine().get() }, { translationPreferences.novelTranslationEngine().set(it) })
                                        applyInt("translation_font", { translationPreferences.translationFont().get() }, { translationPreferences.translationFont().set(it) })
                                        applyString("deepseek_model", { translationPreferences.deepSeekModel().get() }, { translationPreferences.deepSeekModel().set(it) })
                                        applyString("libretranslate_url", { translationPreferences.libreTranslateUrl().get() }, { translationPreferences.libreTranslateUrl().set(it) })
                                        applyString("custom_openai_endpoint", { translationPreferences.customOpenAiEndpoint().get() }, { translationPreferences.customOpenAiEndpoint().set(it) })
                                        applyString("custom_openai_model", { translationPreferences.customOpenAiModel().get() }, { translationPreferences.customOpenAiModel().set(it) })
                                    }

                                    receivedApplied = applied
                                    applied
                                }
                            }
                        }

                        // Send local profile media assets (.png/.gif/.webp) and receive any peer media gracefully.
                        var mediaCount = 0
                        for ((relPath, assetFile) in mediaAssetsToSend) {
                            val sentOk = runCatching {
                                client.sendMediaResumable(session, UUID.randomUUID().toString(), relPath, assetFile.readBytes())
                                true
                            }.getOrDefault(false)
                            if (sentOk) {
                                mediaCount += 1
                            } else {
                                break
                            }
                        }
                        val mediaDestDir = File(context.applicationContext.filesDir, "nox_sync/media").apply { mkdirs() }
                        val profDestDir = File(mediaDestDir, "profile")
                        for (idx in 0 until 64) {
                            val got = runCatching { client.recvMediaResumable(session, mediaDestDir) }.getOrDefault(false)
                            if (!got) break
                            mediaCount += 1
                        }
                        if (profDestDir.isDirectory) {
                            val exts = listOf("png", "jpg", "jpeg", "gif", "webp")
                            val latestProf = gamificationManager.profile.value
                            var updatedProf = latestProf
                            var profDirty = false
                            for (ext in exts) {
                                val av = File(profDestDir, "avatar.$ext")
                                if (av.isFile && av.length() > 0L) {
                                    updatedProf = updatedProf.copy(avatarPath = av.absolutePath)
                                    profDirty = true
                                }
                                val bn = File(profDestDir, "banner.$ext")
                                if (bn.isFile && bn.length() > 0L) {
                                    updatedProf = updatedProf.copy(bannerPath = bn.absolutePath)
                                    profDirty = true
                                }
                                val wp = File(profDestDir, "wallpaper.$ext")
                                if (wp.isFile && wp.length() > 0L) {
                                    if (ext == "gif") {
                                        uiPreferences.customBackgroundGifPath.set(wp.absolutePath)
                                        uiPreferences.appBackgroundStyle.set(eu.kanade.domain.ui.model.AppBackgroundStyle.CUSTOM_GIF)
                                    } else {
                                        uiPreferences.customBackgroundPngPath.set(wp.absolutePath)
                                        uiPreferences.appBackgroundStyle.set(eu.kanade.domain.ui.model.AppBackgroundStyle.CUSTOM_PNG)
                                    }
                                    receivedApplied += 1L
                                }
                            }
                            if (profDirty && updatedProf != latestProf) {
                                gamificationManager.updateProfile { updatedProf }
                                receivedApplied += 1L
                            }
                        }

                        SyncRunSummary(
                            sentCount = sentCount,
                            sentAcked = sentAcked,
                            receivedApplied = receivedApplied,
                            mediaCount = mediaCount,
                            resolvedHost = activeHost,
                            resolvedPort = activePort,
                        )
                    }
                }
            }
            isBusy = false
            outcome.onSuccess { summary ->
                if (summary.resolvedHost != peer.lastHost || summary.resolvedPort != peer.lastPort) {
                    store.upsertPeer(peer.copy(lastHost = summary.resolvedHost, lastPort = summary.resolvedPort))
                }
                store.markFirstSyncDone(peer.deviceId)
                store.setStatus(NoxSyncUiStatus.UP_TO_DATE)
                isError = false
                feedback = "Sincronizado com ${peer.displayName} — Enviados: ${summary.sentCount} | Aplicados: ${summary.receivedApplied} | Mídia: ${summary.mediaCount}"
            }.onFailure { err ->
                store.setStatus(NoxSyncUiStatus.ERROR, err.message)
                isError = true
                feedback = "Falha ao sincronizar com ${peer.displayName}: ${err.message ?: pairFailedMsg}"
            }
        }
        val statusLabel = when (status) {
            NoxSyncUiStatus.DISABLED -> stringResource(MR.strings.nox_sync_status_disabled)
            NoxSyncUiStatus.SEARCHING -> stringResource(MR.strings.nox_sync_status_searching)
            NoxSyncUiStatus.PAIRED -> stringResource(MR.strings.nox_sync_status_paired)
            NoxSyncUiStatus.SYNCING -> stringResource(MR.strings.nox_sync_status_syncing)
            NoxSyncUiStatus.UP_TO_DATE -> stringResource(MR.strings.nox_sync_status_up_to_date)
            NoxSyncUiStatus.OFFLINE_PENDING -> stringResource(
                MR.strings.nox_sync_status_offline_pending,
                state.pendingOutboxCount,
            )
            NoxSyncUiStatus.PAUSED -> stringResource(MR.strings.nox_sync_status_paused)
            NoxSyncUiStatus.BLOCKED_DIVERGENCE -> stringResource(MR.strings.nox_sync_status_blocked_divergence)
            NoxSyncUiStatus.ERROR -> lastError ?: stringResource(MR.strings.nox_sync_status_error)
        }

        val bgActive = isBackgroundActive
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.nox_sync_title),
                    backgroundColor = if (bgActive) Color.Transparent else null,
                    navigateUp = navigator::pop,
                )
            },
        ) { contentPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Sync, contentDescription = null, tint = accentYellow)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "${stringResource(MR.strings.nox_sync_subtitle)} • ID ${identity.fingerprintShort()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Switch(
                                    checked = state.enabled,
                                    onCheckedChange = { store.setEnabled(it) },
                                    colors = androidx.compose.material3.SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                                        uncheckedThumbColor = Color(0xFFB8B0C8),
                                        uncheckedTrackColor = Color(0xFF2B2438),
                                        uncheckedBorderColor = Color(0xFF5A4F70),
                                    ),
                                )
                                Text(
                                    text = if (state.enabled) "Ativo" else "Desativado",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.enabled) accentYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // Manual LAN connection + pairing code
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(MR.strings.nox_sync_manual_connect),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            OutlinedTextField(
                                value = pairingCode,
                                onValueChange = { pairingCode = it.uppercase().take(8) },
                                label = { Text(stringResource(MR.strings.nox_sync_pair_code_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextButton(
                                onClick = { showAdvancedConnection = !showAdvancedConnection },
                                modifier = Modifier.fillMaxWidth(),
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                    contentColor = accentYellow,
                                ),
                            ) {
                                Text(
                                    if (showAdvancedConnection) "Ocultar opções avançadas (IP / Porta / QR)"
                                    else "Opções avançadas (IP / Porta / Link do QR)",
                                )
                            }
                            if (showAdvancedConnection) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = manualHost,
                                        onValueChange = { manualHost = it },
                                        label = { Text(stringResource(MR.strings.nox_sync_field_host)) },
                                        placeholder = { Text("192.168.1.50") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1.6f),
                                    )
                                    OutlinedTextField(
                                        value = manualPort,
                                        onValueChange = { manualPort = it.filter(Char::isDigit) },
                                        label = { Text(stringResource(MR.strings.nox_sync_field_port)) },
                                        singleLine = true,
                                        modifier = Modifier.weight(0.9f),
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                        val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                        val parsed = parseNoxPairingInput(clip)
                                        if (parsed != null) {
                                            manualHost = parsed.host
                                            manualPort = parsed.port.toString()
                                            pairingCode = parsed.code
                                            isError = false
                                            feedback = "Dados do QR preenchidos (${parsed.host}:${parsed.port}). Toque em conectar."
                                        } else {
                                            isError = true
                                            feedback = "Copie o link do QR Code (projectnox://pair?...) no computador e tente novamente."
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Colar link do QR Code")
                                }
                            }
                            Button(
                                onClick = {
                                    val port = manualPort.toIntOrNull() ?: return@Button
                                    val code = pairingCode.trim()
                                    if (code.length < 6) {
                                        isError = true
                                        feedback = codeTooShortMsg
                                        return@Button
                                    }
                                    isBusy = true
                                    feedback = null
                                    store.setStatus(NoxSyncUiStatus.SYNCING)
                                    scope.launch {
                                        val client = NoxSyncClient(identity, state.displayName, "android")
                                        val res = client.pairAndTestAsync(manualHost.trim(), port, code)
                                        isBusy = false
                                        res.onSuccess { peer ->
                                            store.upsertPeer(peer)
                                            store.setStatus(NoxSyncUiStatus.PAIRED)
                                            pendingPeer = peer
                                            isError = false
                                            feedback = MR.strings.nox_sync_paired_with
                                                .let { context.getString(it.resourceId, peer.displayName, peer.platform) }
                                            showFirstSyncModal = true
                                        }.onFailure { err ->
                                            store.setStatus(NoxSyncUiStatus.ERROR, err.message)
                                            isError = true
                                            feedback = err.message ?: pairFailedMsg
                                        }
                                    }
                                },
                                enabled = !isBusy && manualHost.isNotBlank() && pairingCode.length >= 6,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accentYellow,
                                    contentColor = Color.Black,
                                ),
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = accentYellow)
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(stringResource(MR.strings.nox_sync_manual_connect))
                            }
                            feedback?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isError) MaterialTheme.colorScheme.error else accentYellow,
                                )
                            }
                        }
                    }
                }

                // LAN discovered peers (deduplicated & excluding already-paired peers to prevent Compose duplicate key crash)
                if (visibleLanPeers.isNotEmpty()) {
                    item(key = "hdr_lan_peers") {
                        Text(
                            text = stringResource(MR.strings.nox_sync_lan_devices, visibleLanPeers.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = accentYellow,
                        )
                    }
                    items(visibleLanPeers, key = { "lan_${it.deviceId}" }) { peer ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.Devices, contentDescription = null)
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        formatSyncPeerLabel(peer.displayName, peer.deviceId),
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text("${peer.platform} • ${peer.host}:${peer.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = {
                                    manualHost = peer.host
                                    manualPort = peer.port.toString()
                                    isError = false
                                    feedback = "Selecionado: ${formatSyncPeerLabel(peer.displayName, peer.deviceId)}. Digite o código de 6 caracteres e toque em Conectar."
                                }) {
                                    Text(stringResource(MR.strings.nox_sync_use_device))
                                }
                            }
                        }
                    }
                }

                // 1-click official reconnect hints (service names only, zero secrets transferred)
                if (remoteConnectedHints.isNotEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, accentYellow.copy(alpha = 0.4f)),
                            color = accentYellow.copy(alpha = 0.08f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Contas encontradas no outro dispositivo",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Tokens e senhas nunca são copiados. Reconecte pelos fluxos oficiais:",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    remoteConnectedHints.forEach { svc ->
                                        OutlinedButton(
                                            onClick = {
                                                val target = if (svc.lowercase(Locale.ROOT).contains("telegram")) {
                                                    eu.kanade.presentation.more.settings.screen.SettingsTelegramScreen
                                                } else {
                                                    eu.kanade.presentation.more.settings.screen.SettingsTrackingScreen
                                                }
                                                navigator.push(target)
                                            },
                                        ) {
                                            Text("Reconectar $svc", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Paired trusted devices
                item {
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(MR.strings.nox_sync_paired_devices),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (dedupPaired.isEmpty()) {
                    item(key = "empty_paired_peers") {
                        Text(
                            text = stringResource(MR.strings.nox_sync_no_paired),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(dedupPaired, key = { "paired_${it.deviceId}" }) { peer ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        formatSyncPeerLabel(peer.displayName, peer.deviceId),
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${peer.platform} • ${peer.lastHost}:${peer.lastPort}" + if (peer.revoked) " ($revokedLabel)" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (peer.revoked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                }
                                if (!peer.revoked) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            modifier = Modifier.weight(1f),
                                            enabled = !isBusy,
                                            onClick = {
                                                scope.launch { syncPeerLive(peer, "manual_sync") }
                                            },
                                        ) {
                                            Text("Sincronizar agora", maxLines = 1)
                                        }
                                        OutlinedButton(onClick = { store.revokePeer(peer.deviceId) }) {
                                            Text(stringResource(MR.strings.nox_sync_revoke), maxLines = 1)
                                        }
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        OutlinedButton(onClick = { store.removePeer(peer.deviceId) }) {
                                            Text("Remover", maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Safety snapshots
                if (state.snapshots.isNotEmpty()) {
                    item {
                        HorizontalDivider()
                        Text(
                            stringResource(MR.strings.nox_sync_snapshots_title, state.snapshots.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    items(state.snapshots, key = { it.snapshotId }) { snap ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("${snap.snapshotId} — ${formatSyncSnapshotReason(snap.reason)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (showFirstSyncModal && pendingPeer != null) {
            val peer = pendingPeer!!
            var selectedMode by remember { mutableStateOf("local") }
            var showSummary by remember { mutableStateOf(false) }
            val catLabels = remember {
                listOf(
                    "Obras da biblioteca",
                    "Categorias e organização",
                    "Progresso de mangás",
                    "Progresso de animes",
                    "Progresso de light novels",
                    "Histórico de leitura e reprodução",
                    "Perfil, avatar, banner e vitrine",
                    "116 conquistas, XP e ofensiva",
                    "Aparência e fundo cósmico",
                    "Cor principal e secundária",
                    "Preferências do leitor",
                    "Preferências do player",
                    "Feed e pesquisas salvas",
                    "Extensões e repositórios",
                    "Rastreadores (sem tokens)",
                    "Downloads (opcional)",
                )
            }
            val activeCount = checkedCats.count { it }
            val modeOptions = listOf(
                Triple("local", "Priorizar o celular — Recomendado", "Mantém os dados deste aparelho como referência principal."),
                Triple("remote", "Priorizar o computador", "Mantém os dados do outro dispositivo conectado como referência principal."),
                Triple("merge", "Mesclar tudo", "Combina obras e progresso mais recente dos dois lados."),
            )
            AlertDialog(
                onDismissRequest = { showFirstSyncModal = false },
                title = { Text("Como deseja fazer a primeira sincronização?") },
                text = {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().height(420.dp),
                    ) {
                        item {
                            Text(
                                "Antes de alterar qualquer dado, uma cópia de segurança é criada automaticamente.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        items(modeOptions) { (id, title, sub) ->
                            val active = selectedMode == id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    if (active) 1.5.dp else 1.dp,
                                    if (active) accentYellow else MaterialTheme.colorScheme.outlineVariant,
                                ),
                                color = if (active) accentYellow.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                modifier = Modifier.fillMaxWidth().clickable { selectedMode = id },
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.RadioButton(
                                        selected = active,
                                        onClick = { selectedMode = id },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                    "Categorias ($activeCount/16)",
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Row {
                                    TextButton(
                                        onClick = { for (i in checkedCats.indices) checkedCats[i] = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) { Text("Tudo", maxLines = 1, softWrap = false) }
                                    TextButton(
                                        onClick = { for (i in checkedCats.indices) checkedCats[i] = i < 15 },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) { Text("Personalizar", maxLines = 1, softWrap = false) }
                                }
                            }
                        }
                        items(catLabels.size) { idx ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { checkedCats[idx] = !checkedCats[idx] },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = checkedCats[idx],
                                    onCheckedChange = { checkedCats[idx] = it },
                                )
                                Text(catLabels[idx], style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (showSummary) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = accentYellow.copy(alpha = 0.10f),
                                    border = BorderStroke(1.dp, accentYellow.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "Resumo: Origem=${if (selectedMode == "local") "Celular" else if (selectedMode == "remote") peer.displayName else "Mesclar"} • " +
                                            "$activeCount/16 categorias • Backup automático pré-sync ativo • Zero tokens transferidos.",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        }
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { showSummary = !showSummary }) {
                            Text(if (showSummary) "Ocultar resumo" else "Ver resumo")
                        }
                        TextButton(onClick = { showFirstSyncModal = false }) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = activeCount > 0,
                        onClick = {
                            showFirstSyncModal = false
                            val reason = when (selectedMode) {
                                "local" -> "pre_first_sync_prefer_a"
                                "merge" -> "pre_first_sync_unify"
                                else -> "pre_first_sync_prefer_b"
                            }
                            val sel = buildSelectionFromFlags(checkedCats)
                            scope.launch { syncPeerLive(peer, reason, sel) }
                        },
                    ) { Text("Confirmar") }
                },
            )
        }
            }
        }
    }
}

private fun formatSyncSnapshotReason(reason: String): String = when (reason) {
    "pre_first_sync_prefer_a" -> "Backup pré-sync (manter este dispositivo)"
    "pre_first_sync_prefer_b" -> "Backup pré-sync (usar outro dispositivo)"
    "pre_first_sync_unify" -> "Backup pré-sync (mesclar dispositivos)"
    "manual_sync" -> "Sincronização manual"
    "auto_sync" -> "Sincronização automática"
    else -> reason.replace('_', ' ').replaceFirstChar { it.uppercase() }
}
