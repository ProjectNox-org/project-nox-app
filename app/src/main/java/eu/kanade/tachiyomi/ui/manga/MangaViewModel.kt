package eu.kanade.tachiyomi.ui.manga

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.fetchSourceRelatedAnime
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.mergeRecommendationsWithSourceRelated
import eu.kanade.domain.manga.model.chaptersFiltered
import eu.kanade.domain.manga.model.downloadedFilter
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.components.ManageMergeSourceRow
import eu.kanade.presentation.details.EntryMergeGroupHost
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterTranslationAction
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.data.animedownload.AnimeDownloadManager
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.translation.TranslationCandidatePolicy
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.TranslationRequestOrigin
import eu.kanade.translation.model.Translation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.service.calculateChapterGap
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.chapter_settings_updated
import tachiyomi.i18n.confirm_tracker_update
import tachiyomi.i18n.delete_downloads_for_manga
import tachiyomi.i18n.no_chapters_error
import tachiyomi.i18n.snack_add_to_library
import tachiyomi.i18n.track_error
import tachiyomi.i18n.trackers_updated_summary
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.floor
import tachiyomi.i18n.action_share
import tachiyomi.i18n.action_share_translated_cbz
import tachiyomi.i18n.export_cbz_failed
import tachiyomi.i18n.export_cbz_in_progress
import tachiyomi.i18n.export_cbz_success_multi
import tachiyomi.i18n.export_cbz_success_single

private const val RECOMMENDATIONS_LIMIT = 12
private const val SOURCE_TIMEOUT_MS = 7_000L

class MangaViewModel(
    private val context: Context,
    private val mangaId: Long,
    private val isFromSource: Boolean,
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    trackPreferences: TrackPreferences = Injekt.get(),
    readerPreferences: ReaderPreferences = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val animeDownloadManager: AnimeDownloadManager = Injekt.get(),
    private val translationManager: TranslationManager = Injekt.get(),
    private val translationPreferences: TranslationPreferences = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val getMangaAndChapters: GetMangaWithChapters = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getAvailableScanlators: GetAvailableScanlators = Injekt.get(),
    private val getExcludedScanlators: GetExcludedScanlators = Injekt.get(),
    private val setExcludedScanlators: SetExcludedScanlators = Injekt.get(),
    private val setMangaChapterFlags: SetMangaChapterFlags = Injekt.get(),
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags = Injekt.get(),
    private val setReadStatus: SetReadStatus = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val addTracks: AddTracks = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val filterChaptersForDownload: FilterChaptersForDownload = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val mergeManager: eu.kanade.domain.manga.MangaMergeManager = Injekt.get(),
    private val mergedChapterProvider: eu.kanade.domain.manga.MergedChapterProvider = Injekt.get(),
    private val getManga: tachiyomi.domain.manga.interactor.GetManga = Injekt.get(),
    private val getLibraryManga: tachiyomi.domain.manga.interactor.GetLibraryManga = Injekt.get(),
    private val getEnabledSources: eu.kanade.domain.source.interactor.GetEnabledSources = Injekt.get(),
    private val getEnabledAnimeSources: eu.kanade.domain.source.interactor.GetEnabledAnimeSources = Injekt.get(),
    private val networkToLocalManga: tachiyomi.domain.manga.interactor.NetworkToLocalManga = Injekt.get(),
    private val mangaChapterSettings: eu.kanade.domain.manga.MangaChapterSettings = Injekt.get(),
    private val mangaGroupCategories: eu.kanade.domain.manga.MangaGroupCategories = Injekt.get(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
) : StateViewModel<MangaViewModel.State>(State.Loading) {

    val mergeGroup = EntryMergeGroupHost(
        mergeManager = mergeManager,
        initialIds = longArrayOf(mangaId),
        anchorChanges = flowOf(mangaId),
        onSourceChange = { _, _ -> },
        resolveSources = { ids -> buildMergeSources(ids) },
    )

    private val tasteProfile = eu.kanade.domain.manga.TasteProfile(getLibraryManga)
    private val recommendationsRepository by lazy {
        eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository()
    }
    private var recommendationsJob: Job? = null
    private var refreshJob: Job? = null

    private data class MergeSnapshot(
        val mangasById: Map<Long, Manga> = emptyMap(),
        val pooledChapters: List<Chapter> = emptyList(),
        val stitch: List<tachiyomi.domain.merge.ChapterUnit> = emptyList(),
    )

    // Written by the chapter flow collector and read from action coroutines on other threads:
    // publish one immutable snapshot through a volatile reference instead of mutable fields.
    @Volatile
    private var mergeSnapshot = MergeSnapshot()

    private val pendingUserTranslateChapterIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    private suspend fun expandChaptersForMergeGroup(chapters: List<Chapter>): List<Chapter> {
        if (!libraryPreferences.seriesMergingEnabled.get() || mergeGroup.relatedIds.size <= 1) return chapters
        val snapshot = mergeSnapshot
        val stitch = snapshot.stitch.ifEmpty { mergedChapterProvider.stitchOf(mangaId) }
        val expandedIds = eu.kanade.domain.merge.expandToUnits(chapters.mapTo(HashSet()) { it.id }, stitch)
        if (expandedIds.size <= chapters.size) return chapters
        val poolById = (snapshot.pooledChapters + chapters).associateBy { it.id }.toMutableMap()
        val missingIds = expandedIds - poolById.keys
        if (missingIds.isNotEmpty()) {
            mergeGroup.relatedIds.toList().forEach { memberId ->
                getMangaAndChapters.awaitChapters(memberId, applyScanlatorFilter = false).forEach { ch ->
                    if (ch.id in missingIds) poolById[ch.id] = ch
                }
            }
        }
        return expandedIds.mapNotNull { poolById[it] }
    }

    private suspend fun resolveMangaFor(targetMangaId: Long): Manga? {
        return mergeSnapshot.mangasById[targetMangaId]
            ?: successState?.manga?.takeIf { it.id == targetMangaId }
            ?: getManga.await(targetMangaId)
    }

    private suspend fun buildMergeSources(ids: LongArray): List<ManageMergeSourceRow> {
        if (ids.size <= 1) return emptyList()
        return ids.map { id ->
            val m = getManga.await(id)
            val src = m?.let { sourceManager.getOrStub(it.source) }
            ManageMergeSourceRow(
                id = id,
                sourceName = src?.name ?: "Source $id",
                source = src?.let {
                    tachiyomi.domain.source.model.Source(
                        id = it.id,
                        lang = it.lang,
                        name = it.name,
                        supportsLatest = false,
                        isStub = it is tachiyomi.domain.source.model.StubSource,
                    )
                },
            )
        }
    }

    companion object {
        val MANGA_ID_KEY = CreationExtras.Key<Long>()

        val IS_FROM_SOURCE_KEY = CreationExtras.Key<Boolean>()

        val Factory = viewModelFactory {
            initializer {
                MangaViewModel(
                    context = Injekt.get<Application>(),
                    mangaId = get(MANGA_ID_KEY)!!,
                    isFromSource = get(IS_FROM_SOURCE_KEY)!!,
                )
            }
        }
    }

    private val successState: State.Success?
        get() = state.value as? State.Success

    val manga: Manga?
        get() = successState?.manga

    val source: Source?
        get() = successState?.source

    val isAnime: Boolean
        get() = (source is eu.kanade.tachiyomi.animesource.AnimeSource) ||
            (manga?.let { sourceManager.get(it.source) is eu.kanade.tachiyomi.animesource.AnimeSource } ?: false)

    private val isFavorited: Boolean
        get() = manga?.favorite ?: false

    private val allChapters: List<ChapterList.Item>?
        get() = successState?.chapters

    private val filteredChapters: List<ChapterList.Item>?
        get() = successState?.processedChapters

    val chapterSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val chapterSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkRead.get()

    private val skipFiltered by readerPreferences.skipFiltered.asState(viewModelScope)

    val isUpdateIntervalEnabled =
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateMangaRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val selectedChapterIds: HashSet<Long> = HashSet()
    private val autoTranslationPreference = translationPreferences.autoTranslateManga(mangaId)

    /**
     * Helper function to update the UI state only if it's currently in success state
     */
    private inline fun updateSuccessState(func: (State.Success) -> State.Success) {
        mutableState.update {
            when (it) {
                State.Loading -> it
                is State.Success -> func(it)
            }
        }
    }

    private val vmCreatedAtMs: Long = android.os.SystemClock.elapsedRealtime()
    private val openPerfLogged = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        mergeGroup.observe(viewModelScope)
        // Read the group once after the collectors start; a merge committed right before opening
        // the screen could otherwise be missed by the membership flow.
        viewModelScope.launchIO { mergeGroup.refresh(mangaId) }

        viewModelScope.launchIO {
            combine(
                mergeGroup.chips,
                mergeGroup.selectedSourceChanges,
                mergeGroup.state,
            ) { chips, selected, _ ->
                Triple(chips, selected, mergeManager.isRankingOverridden(mangaId))
            }.collectLatest { (chips, selected, overridden) ->
                updateSuccessState { state ->
                    state.copy(
                        mergeSources = chips,
                        selectedMergeSource = selected,
                        isMergeRankingOverridden = overridden,
                    )
                }
            }
        }

        viewModelScope.launchIO {
            autoTranslationPreference.changes()
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    updateSuccessState { state -> state.copy(autoTranslateEnabled = enabled) }
                }
        }

        viewModelScope.launchIO {
            combine(
                mergeGroup.state,
                getMangaAndChapters.subscribe(mangaId, applyScanlatorFilter = true).distinctUntilChanged(),
                downloadCache.changes,
                downloadManager.queueState,
                translationManager.queueState,
            ) { groupState, mangaAndChapters, _, _, _ -> groupState to mangaAndChapters }
                .flatMapLatest { (groupState, mangaAndChapters) ->
                    val (manga, ownChapters) = mangaAndChapters
                    if (!libraryPreferences.seriesMergingEnabled.get() || groupState.ids.size <= 1) {
                        mergeSnapshot = MergeSnapshot(mangasById = mapOf(manga.id to manga))
                        flowOf(manga to ownChapters)
                    } else if (groupState.selected != null) {
                        val selectedId = groupState.selected
                        mergeSnapshot = MergeSnapshot()
                        if (selectedId == mangaId) {
                            mergeSnapshot = MergeSnapshot(mangasById = mapOf(manga.id to manga))
                            flowOf(manga to ownChapters)
                        } else {
                            getMangaAndChapters.subscribe(selectedId, applyScanlatorFilter = true)
                                .map { pair ->
                                    mergeSnapshot = MergeSnapshot(mangasById = mapOf(pair.first.id to pair.first))
                                    pair
                                }
                        }
                    } else {
                        val flows = groupState.ids.map { id ->
                            getMangaAndChapters.subscribe(id, applyScanlatorFilter = true)
                        }
                        combine(flows) { pairs ->
                            val pooledChapters = pairs.flatMap { it.second }
                            val stitch = mergedChapterProvider.stitchOf(mangaId)
                            mergeSnapshot = MergeSnapshot(
                                mangasById = pairs.associate { it.first.id to it.first },
                                pooledChapters = pooledChapters,
                                stitch = stitch,
                            )
                            val mergedChapters = mergedChapterProvider.merged(pooledChapters, stitch)
                            val marks = eu.kanade.domain.merge.GroupMarks.of(
                                pooled = pooledChapters,
                                shown = mergedChapters,
                                stitch = stitch,
                                id = { it.id },
                                read = { it.read },
                                bookmark = { it.bookmark },
                            )
                            val markedChapters = mergedChapters.map { ch ->
                                val effectiveRead = marks.isRead(ch.id, ch.read)
                                val effectiveBookmark = marks.isBookmarked(ch.id, ch.bookmark)
                                if (effectiveRead == ch.read && effectiveBookmark == ch.bookmark) {
                                    ch
                                } else {
                                    ch.copy(read = effectiveRead, bookmark = effectiveBookmark)
                                }
                            }
                            manga to markedChapters
                        }
                    }
                }
                .collectLatest { (manga, chapters) ->
                    val fastItems = chapters.toChapterListItems(manga, includeDiskTranslationScan = false)
                    if (openPerfLogged.compareAndSet(false, true)) {
                        val elapsedMs = (android.os.SystemClock.elapsedRealtime() - vmCreatedAtMs).coerceAtLeast(0L)
                        android.util.Log.i(
                            "NoxPerfOpen",
                            "NOX_WORK_OPEN_MS mangaId=$mangaId chapters=${chapters.size} elapsed_ms=$elapsedMs cached=${chapters.isNotEmpty()}",
                        )
                    }
                    updateSuccessState {
                        it.copy(
                            manga = manga,
                            source = sourceManager.getOrStub(manga.source),
                            chapters = fastItems,
                        )
                    }
                    // Reconcile on-disk translation badges asynchronously so SAF never blocks opening
                    if (fastItems.isNotEmpty() && !isAnime && !(sourceManager.get(manga.source) is eu.kanade.tachiyomi.source.INovelSource)) {
                        val enriched = chapters.toChapterListItems(manga, includeDiskTranslationScan = true)
                        if (enriched != fastItems) {
                            updateSuccessState { cur ->
                                if (cur.manga.id == manga.id) cur.copy(chapters = enriched) else cur
                            }
                        }
                    }
                }
        }

        viewModelScope.launchIO {
            mergeGroup.selectedSourceChanges
                .flatMapLatest { selectedId ->
                    getExcludedScanlators.subscribe(selectedId ?: mangaId)
                }
                .distinctUntilChanged()
                .collectLatest { excludedScanlators ->
                    updateSuccessState {
                        it.copy(excludedScanlators = excludedScanlators)
                    }
                }
        }

        viewModelScope.launchIO {
            combine(
                mergeGroup.state,
                libraryPreferences.seriesMergingEnabled.changes(),
            ) { groupState, mergingEnabled -> groupState to mergingEnabled }
                .flatMapLatest { (groupState, mergingEnabled) ->
                    val targetIds = if (groupState.selected == null && mergingEnabled && groupState.ids.size > 1) {
                        groupState.ids.toList()
                    } else {
                        listOf(groupState.selected ?: mangaId)
                    }
                    combine(targetIds.map { getAvailableScanlators.subscribe(it) }) { sets ->
                        sets.flatMapTo(LinkedHashSet()) { it }
                    }
                }
                .distinctUntilChanged()
                .collectLatest { availableScanlators ->
                    updateSuccessState {
                        it.copy(availableScanlators = availableScanlators)
                    }
                }
        }

        observeDownloads()

        viewModelScope.launchIO {
            libraryPreferences.hideMissingChapters.changes()
                .distinctUntilChanged()
                .collectLatest { hide ->
                    updateSuccessState { it.copy(hideMissingChapters = hide) }
                }
        }

        viewModelScope.launchIO {
            val manga = getMangaAndChapters.awaitManga(mangaId)
            mergeSnapshot = mergeSnapshot.copy(mangasById = mapOf(manga.id to manga))
            val rawChapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = true)
            val chapters = rawChapters.toChapterListItems(manga, includeDiskTranslationScan = false)

            if (!manga.favorite) {
                setMangaDefaultChapterFlags.await(manga)
            }

            val needRefreshInfo = !manga.initialized
            val needRefreshChapter = chapters.isEmpty()

            // Show local metadata + chapter list IMMEDIATELY without waiting for SAF translation scans
            mutableState.update {
                State.Success(
                    manga = manga,
                    source = Injekt.get<SourceManager>().getOrStub(manga.source),
                    isFromSource = isFromSource,
                    chapters = chapters,
                    availableScanlators = getAvailableScanlators.await(mangaId),
                    excludedScanlators = getExcludedScanlators.await(mangaId),
                    isRefreshingData = needRefreshInfo || needRefreshChapter,
                    dialog = null,
                    hideMissingChapters = libraryPreferences.hideMissingChapters.get(),
                    autoTranslateEnabled = autoTranslationPreference.get(),
                    isMergeRankingOverridden = mergeManager.isRankingOverridden(mangaId),
                )
            }

            // Defer translation collector until Success state is set so anime works never leak a collector.
            if (!isAnime) {
                observeTranslations()
            }

            // Reconcile on-disk translation badges asynchronously after first paint
            if (rawChapters.isNotEmpty()) {
                viewModelScope.launchIO {
                    val reconciled = rawChapters.toChapterListItems(manga, includeDiskTranslationScan = true)
                    if (reconciled != chapters) {
                        updateSuccessState { cur ->
                            if (cur.manga.id == manga.id) cur.copy(chapters = reconciled) else cur
                        }
                    }
                }
            }

            // Start observe tracking since it only needs mangaId
            observeTrackers()

            // Local recommendations: merge-group siblings plus library entries sharing genres/author.
            loadRecommendations(manga)

            // Fetch info-chapters when needed
            if ((needRefreshInfo || needRefreshChapter) && viewModelScope.isActive) {
                fetchAllFromSource(
                    manualFetch = false,
                    fetchDetails = needRefreshInfo,
                    fetchChapters = needRefreshChapter,
                )
                if (needRefreshInfo && viewModelScope.isActive) {
                    val refreshed = runCatching { getManga.await(mangaId) }.getOrNull()
                    if (refreshed != null &&
                        (
                            refreshed.genre != manga.genre ||
                                refreshed.ogTitle != manga.ogTitle
                            )
                    ) {
                        loadRecommendations(refreshed)
                    }
                }
            }

            // Pull latest reading progress from Project Nox cloud if this is our official source
            runCatching {
                Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().syncWorkProgressFromSite(manga)
            }

            // Initial loading finished
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    /**
     * Komikku-style suggestions panel. Uses data already available locally: the other members of
     * the merge group are always related, and library entries sharing genres/author are ranked by
     * relevance. This keeps the screen instant and offline-friendly.
     */
    private fun loadRecommendations(manga: Manga) {
        recommendationsJob?.cancel()
        recommendationsJob = viewModelScope.launchIO {
            updateSuccessState { state ->
                if (state.recommendations.isEmpty() && state.externalRecommendations.isEmpty()) {
                    state.copy(isLoadingRecommendations = true)
                } else {
                    state
                }
            }

            val relatedIds = runCatching { mergeManager.computeRelatedIds(manga.id).toSet() }
                .getOrDefault(emptySet())
            val groupSuggestions = relatedIds
                .filterNot { it == manga.id }
                .mapNotNull { runCatching { getManga.await(it) }.getOrNull() }

            val genres = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                .filterThematicGenres(manga.genre)
            val author = manga.author.orEmpty().trim().lowercase()
            val targetBucket = mediaBucketOf(manga.source)
            val tasteWeights = if (libraryPreferences.tasteProfileEnabled.get()) {
                runCatching { tasteProfile.tagWeights() }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }

            val librarySuggestions = runCatching {
                getLibraryManga.await()
                    .asSequence()
                    .map { it.manga }
                    .filter { it.id != manga.id && it.id !in relatedIds }
                    .filter { mediaBucketOf(it.source) == targetBucket }
                    .mapNotNull { candidate ->
                        if (genres.isEmpty() && author.isEmpty()) return@mapNotNull null
                        val candidateGenres = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                            .filterThematicGenres(candidate.genre)
                        if (!eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                                .isToneCompatible(genres, candidateGenres, candidate.title)
                        ) {
                            return@mapNotNull null
                        }
                        val sharedGenres = candidateGenres.count { it in genres }
                        val sameAuthor = author.isNotEmpty() &&
                            candidate.author.orEmpty().trim().lowercase() == author
                        if (genres.size >= 2 && sharedGenres < 2 && !sameAuthor) return@mapNotNull null
                        val sameSource = candidate.source == manga.source
                        val tasteScore = tasteProfile.score(candidate.genre, tasteWeights).coerceAtMost(8)
                        val multiGenreBonus = if (sharedGenres >= 3) 4 else 0
                        val score =
                            sharedGenres * 3 + multiGenreBonus + tasteScore + (if (sameAuthor) 4 else 0) + (if (sameSource) 1 else 0)
                        if (score > 0) candidate to score else null
                    }
                    .sortedByDescending { it.second }
                    .map { it.first }
                    .toList()
            }.getOrDefault(emptyList())

            val localRecommendations = (groupSuggestions + librarySuggestions)
                .distinctBy { it.id }
                .take(RECOMMENDATIONS_LIMIT)

            if (localRecommendations.isNotEmpty()) {
                updateSuccessState { state ->
                    val merged = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                        .mergeAdditiveById(state.recommendations, localRecommendations, RECOMMENDATIONS_LIMIT)
                    state.copy(recommendations = merged)
                }
            }

            val mediaKind = when (targetBucket) {
                "Anime" -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.ANIME
                "Novel" -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.NOVEL
                else -> eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind.MANGA
            }

            // Launch remote trackers (AniList/MAL/MangaUpdates) and the anime extension's own
            // related-titles endpoint IMMEDIATELY in parallel with secondary source lookup.
            supervisorScope {
                val sourceRelatedDeferred = async { fetchRelatedFromSource(manga) }
                val sourceSuggestionsDeferred = async {
                    runCatching {
                        fetchSourceSuggestions(manga, relatedIds + librarySuggestions.map { it.id }.toSet())
                    }.getOrDefault(emptyList())
                }

                val externalCollector = launch {
                    val baseExclude = (listOf(manga.title) + localRecommendations.map { it.title })
                        .map { tachiyomi.domain.manga.service.TitleNormalizer.normalizeForDuplicate(it) }
                        .toSet()

                    runCatching {
                        recommendationsRepository.observeAll(manga, mediaKind).collect { externalResults ->
                            val seenTitles = baseExclude.toMutableSet()
                            val externalItems = externalResults
                                .flatMap { it.items }
                                .filter { item ->
                                    val candidateGenres = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                                        .filterThematicGenres(item.localManga?.genre)
                                    val compatible = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                                        .isToneCompatible(genres, candidateGenres, item.title)
                                    val norm = tachiyomi.domain.manga.service.TitleNormalizer.normalizeForDuplicate(item.title)
                                    compatible && norm.isNotEmpty() && seenTitles.add(norm)
                                }
                                .take(16)
                            if (externalItems.isNotEmpty()) {
                                updateSuccessState { state ->
                                    val merged = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                                        .mergeAdditiveExternal(state.externalRecommendations, externalItems, 16)
                                    state.copy(externalRecommendations = merged)
                                }
                            }
                        }
                    }
                }

                // Seasons, movies and spin-offs reported by the anime extension always appear first
                // in extension order and are never truncated by RECOMMENDATIONS_LIMIT.
                val relatedFromSource = sourceRelatedDeferred.await()
                if (relatedFromSource.isNotEmpty()) {
                    val prioritized = mergeRecommendationsWithSourceRelated(
                        groupSuggestions = groupSuggestions,
                        relatedFromSource = relatedFromSource,
                        librarySuggestions = librarySuggestions,
                        networkSuggestions = emptyList(),
                        defaultLimit = RECOMMENDATIONS_LIMIT,
                    )
                    updateSuccessState { state ->
                        state.copy(recommendations = prioritized)
                    }
                }

                val networkSuggestions = sourceSuggestionsDeferred.await()
                if (relatedFromSource.isNotEmpty() || networkSuggestions.isNotEmpty()) {
                    if (relatedFromSource.isNotEmpty()) {
                        val prioritized = mergeRecommendationsWithSourceRelated(
                            groupSuggestions = groupSuggestions,
                            relatedFromSource = relatedFromSource,
                            librarySuggestions = librarySuggestions,
                            networkSuggestions = networkSuggestions,
                            defaultLimit = RECOMMENDATIONS_LIMIT,
                        )
                        updateSuccessState { state ->
                            state.copy(recommendations = prioritized)
                        }
                    } else {
                        val combinedLocal = (groupSuggestions + librarySuggestions + networkSuggestions)
                            .distinctBy { it.id }
                            .take(RECOMMENDATIONS_LIMIT)
                        updateSuccessState { state ->
                            val merged = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter
                                .mergeAdditiveById(state.recommendations, combinedLocal, RECOMMENDATIONS_LIMIT)
                            state.copy(recommendations = merged)
                        }
                    }
                }
                externalCollector.join()
            }

            updateSuccessState {
                it.copy(isLoadingRecommendations = false)
            }
        }
    }

    /**
     * Other seasons, movies and spin-offs reported by the anime's own extension (adapted from PR #91).
     */
    private suspend fun fetchRelatedFromSource(manga: Manga): List<Manga> {
        val source = sourceManager.get(manga.source) as? AnimeCatalogueSource ?: return emptyList()
        val anime = SAnime.create().apply {
            url = manga.url
            title = manga.title
            thumbnail_url = manga.thumbnailUrl
            initialized = manga.initialized
        }
        val related = source.fetchSourceRelatedAnime(anime, SOURCE_TIMEOUT_MS)
        if (related.isEmpty()) return emptyList()
        val persisted = try {
            networkToLocalManga(related.map { it.toDomainManga(manga.source) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        return persisted.filterNot { it.id == manga.id }
    }

    /**
     * Searches the title on a few other enabled sources. This mirrors Komikku's source-backed
     * suggestions without loading every installed source: only three are queried, each with a
     * short timeout, and results must match the title.
     */
    private suspend fun fetchSourceSuggestions(manga: Manga, exclude: Set<Long>): List<Manga> {
        if (!libraryPreferences.suggestionsFromSources.get()) return emptyList()
        val sources = runCatching {
            when (mediaBucketOf(manga.source)) {
                "Anime" -> getEnabledAnimeSources.subscribe().first()
                "Novel" -> emptyList()
                else -> getEnabledSources.subscribe().first()
            }
        }.getOrDefault(emptyList())

        val targets = sources.asSequence()
            .filterNot { it.id == manga.source }
            .take(3)
            .toList()

        val remote = supervisorScope {
            targets.map { target ->
                async {
                    runCatching {
                        withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                            val extension = sourceManager.get(target.id) ?: return@withTimeoutOrNull emptyList()
                            extension.getSearchManga(1, manga.title, extension.getFilterList()).mangas
                                .asSequence()
                                .filter { it.title.equals(manga.title, ignoreCase = true) }
                                .take(4)
                                .map { it.toDomainManga(target.id) }
                                .toList()
                        } ?: emptyList()
                    }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
        }
        if (remote.isEmpty()) return emptyList()
        return runCatching { networkToLocalManga(remote) }
            .getOrDefault(emptyList())
            .filterNot { it.id in exclude || it.id == manga.id }
    }

    private fun mediaBucketOf(sourceId: Long): String {
        val source = sourceManager.getOrStub(sourceId)
        return when {
            source is eu.kanade.tachiyomi.animesource.AnimeSource -> "Anime"
            source is eu.kanade.tachiyomi.novelsource.NovelSource ||
                source is eu.kanade.tachiyomi.source.INovelSource -> "Novel"
            else -> "Manga"
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true) {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            updateSuccessState { it.copy(isRefreshingData = true) }
            try {
                fetchAllFromSource(
                    manualFetch = manualFetch,
                    fetchDetails = true,
                    fetchChapters = true,
                )
            } finally {
                updateSuccessState { it.copy(isRefreshingData = false) }
            }
        }
    }

    private suspend fun fetchAllFromSource(
        manualFetch: Boolean,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ) {
        val state = successState ?: return
        try {
            val targetMangas = if (
                libraryPreferences.seriesMergingEnabled.get() &&
                mergeGroup.selectedSource == null &&
                mergeGroup.relatedIds.size > 1
            ) {
                mergeGroup.relatedIds.toList().mapNotNull { resolveMangaFor(it) }.ifEmpty { listOf(state.manga) }
            } else {
                listOf(state.manga)
            }

            var lastError: Throwable? = null
            withIOContext {
                targetMangas.forEach { targetManga ->
                    val targetSource = if (targetManga.id == state.manga.id) {
                        state.source
                    } else {
                        sourceManager.getOrStub(targetManga.source)
                    }
                    try {
                        val update = updateMangaFromRemote(
                            source = targetSource,
                            manga = targetManga,
                            fetchDetails = fetchDetails,
                            fetchChapters = fetchChapters,
                            manualFetch = manualFetch,
                        )
                            .getOrThrow()

                        if (manualFetch) {
                            downloadNewChapters(update.newChapters, targetManga)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        lastError = e
                    }
                }
            }
            lastError?.let { throw it }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: LinkageError) {
            val compat = eu.kanade.tachiyomi.network.ExtensionCompatibilityException(state.source.name, e)
            logcat(LogPriority.ERROR, e) {
                "[Issue95] LinkageError in MangaViewModel.fetchAllFromSource for ${state.source.name}: ${compat.technicalDetail}"
            }
            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = compat.friendlyMessage)
            }
        } catch (e: Throwable) {
            val message = if (e is NoChaptersException) {
                context.stringResource(MR.strings.no_chapters_error)
            } else {
                logcat(LogPriority.ERROR, e)
                with(context) { e.formattedMessage }
            }

            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
        }
    }

    // Manga info - start

    fun toggleFavorite() {
        toggleFavorite(
            onRemoved = {
                viewModelScope.launch {
                    if (!hasDownloads()) return@launch
                    val result = snackbarHostState.showSnackbar(
                        message = context.stringResource(MR.strings.delete_downloads_for_manga),
                        actionLabel = context.stringResource(MR.strings.action_delete),
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        deleteDownloads()
                    }
                }
            },
        )
    }

    /**
     * Update favorite status of manga, (removes / adds) manga (to / from) library.
     */
    fun toggleFavorite(
        onRemoved: () -> Unit,
        checkDuplicate: Boolean = true,
    ) {
        val state = successState ?: return
        viewModelScope.launchIO {
            val manga = state.manga

            if (isFavorited) {
                // Remove from library
                if (libraryPreferences.seriesMergingEnabled.get() && mergeGroup.relatedIds.size > 1) {
                    mergeManager.removeFromGroup(mergeGroup.relatedIds, listOf(manga.id))
                }
                if (updateManga.awaitUpdateFavorite(manga.id, false)) {
                    runCatching {
                        Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onWorkFavoriteChanged(manga, false)
                    }
                    // Remove covers and update last modified in db
                    if (manga.removeCovers() != manga) {
                        updateManga.awaitUpdateCoverLastModified(manga.id)
                    }
                    withUIContext { onRemoved() }
                }
            } else {
                // Add to library
                val duplicates = if (checkDuplicate) getDuplicateLibraryManga(manga) else emptyList()

                // With "auto merge same title" enabled the duplicate is folded into the existing
                // series; otherwise ask what to do.
                val autoMerge = duplicates.isNotEmpty() && mergeManager.suggestGroupingOnAdd
                if (duplicates.isNotEmpty() && !autoMerge) {
                    updateSuccessState { it.copy(dialog = Dialog.DuplicateManga(manga, duplicates)) }
                    return@launchIO
                }

                // Now check if user previously set categories, when available
                val categories = getCategories(state.source)
                val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
                val defaultCategory = categories.find { it.id == defaultCategoryId }
                when {
                    // Default category set
                    defaultCategory != null -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        runCatching {
                            Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onWorkFavoriteChanged(manga, true)
                        }
                        moveMangaToCategory(defaultCategory)
                    }

                    // Automatic 'Default' or no categories
                    defaultCategoryId == 0L || categories.isEmpty() -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        runCatching {
                            Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onWorkFavoriteChanged(manga, true)
                        }
                        moveMangaToCategory(null)
                    }

                    // Choose a category
                    else -> showChangeCategoryDialog()
                }

                // Finally match with enhanced tracking when available
                addTracks.bindEnhancedTrackers(manga, state.source)

                if (autoMerge) {
                    mergeManager.merge(listOf(manga.id) + duplicates.map { it.manga.id })
                }
            }
        }
    }

    fun showChangeCategoryDialog() {
        val manga = successState?.manga ?: return
        val source = successState?.source ?: return
        viewModelScope.launch {
            val categories = getCategories(source)
            val selection = getMangaCategoryIds(manga)
            updateSuccessState { successState ->
                successState.copy(
                    dialog = Dialog.ChangeCategory(
                        manga = manga,
                        initialSelection = categories.mapAsCheckboxState { it.id in selection },
                    ),
                )
            }
        }
    }

    fun showRemoveFromLibraryDialog() {
        if (successState?.manga?.favorite == true) {
            updateSuccessState { it.copy(dialog = Dialog.RemoveFromLibrary) }
        }
    }

    fun showSetFetchIntervalDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState {
            it.copy(dialog = Dialog.SetFetchInterval(manga))
        }
    }

    fun setFetchInterval(manga: Manga, interval: Int) {
        viewModelScope.launchIO {
            if (
                updateManga.awaitUpdateFetchInterval(
                    // Custom intervals are negative
                    manga.copy(fetchInterval = -interval),
                )
            ) {
                val updatedManga = mangaRepository.getMangaById(manga.id)
                updateSuccessState { it.copy(manga = updatedManga) }
            }
        }
    }

    /**
     * Returns true if the manga has any downloads.
     */
    private fun hasDownloads(): Boolean {
        val state = successState ?: return false
        return hasDownloadsFor(state.manga, state.source)
    }

    private fun hasDownloadsFor(
        targetManga: Manga,
        targetSource: Source = sourceManager.getOrStub(
            targetManga.source,
        ),
    ): Boolean {
        if (targetSource is eu.kanade.tachiyomi.source.INovelSource || targetSource is eu.kanade.tachiyomi.novelsource.NovelSource) {
            return eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.getDownloadCount(targetManga.id) > 0
        }
        if (targetSource is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
            return animeDownloadManager.getDownloadCount(targetManga) > 0
        }
        return downloadManager.getDownloadCount(targetManga) > 0
    }

    /**
     * Deletes all the downloads for the manga.
     */
    private fun deleteDownloads() {
        val state = successState ?: return
        deleteDownloadsFor(state.manga, state.source)
    }

    private fun deleteDownloadsFor(
        targetManga: Manga,
        targetSource: Source = sourceManager.getOrStub(
            targetManga.source,
        ),
    ) {
        if (targetSource is eu.kanade.tachiyomi.source.INovelSource || targetSource is eu.kanade.tachiyomi.novelsource.NovelSource) {
            eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager.deleteManga(targetManga.id)
        } else if (targetSource is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
            animeDownloadManager.deleteManga(targetManga, targetSource)
        } else {
            downloadManager.deleteManga(targetManga, targetSource)
        }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(source: eu.kanade.tachiyomi.source.Source? = null): List<Category> {
        return getCategories.await()
            .filterNot { it.isSystemCategory }
            .filter { category ->
                if (source == null) return@filter true
                val type = category.mediaType
                when {
                    source is eu.kanade.tachiyomi.animesource.AnimeSource ->
                        type ==
                            tachiyomi.domain.category.model.Category.MediaType.ANIME
                    source is eu.kanade.tachiyomi.novelsource.NovelSource ||
                        source is eu.kanade.tachiyomi.source.INovelSource ->
                        type ==
                            tachiyomi.domain.category.model.Category.MediaType.NOVEL
                    else -> type == tachiyomi.domain.category.model.Category.MediaType.MANGA
                }
            }
    }

    /**
     * Gets the category id's the manga is in, if the manga is not in a category, returns the default id.
     *
     * @param manga the manga to get categories from.
     * @return Array of category ids the manga is in, if none returns default id
     */
    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(categories)
        if (manga.favorite) return

        viewModelScope.launchIO {
            if (updateManga.awaitUpdateFavorite(manga.id, true)) {
                runCatching {
                    Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onWorkFavoriteChanged(manga, true)
                }
            }
        }
    }

    /**
     * Move the given manga to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveMangaToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveMangaToCategory(categoryIds)
    }

    private fun moveMangaToCategory(categoryIds: List<Long>) {
        viewModelScope.launchIO {
            if (libraryPreferences.seriesMergingEnabled.get() && mergeGroup.relatedIds.size > 1) {
                mangaGroupCategories.set(mangaId, categoryIds, mergeManager)
            } else {
                setMangaCategories.await(mangaId, categoryIds)
            }
        }
    }

    /**
     * Move the given manga to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveMangaToCategory(category: Category?) {
        moveMangaToCategories(listOfNotNull(category))
    }

    // Manga info - end

    // Chapters list - start

    private fun observeDownloads() {
        viewModelScope.launchIO {
            downloadManager.statusFlow()
                .filter { it.manga.id == successState?.manga?.id || it.manga.id in mergeGroup.relatedIds }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            downloadManager.progressFlow()
                .filter { it.manga.id == successState?.manga?.id || it.manga.id in mergeGroup.relatedIds }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            animeDownloadManager.statusFlow()
                .filter { it.manga.id == successState?.manga?.id || it.manga.id in mergeGroup.relatedIds }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateAnimeDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            animeDownloadManager.progressFlow()
                .filter { it.manga.id == successState?.manga?.id || it.manga.id in mergeGroup.relatedIds }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateAnimeDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            combine(
                NovelDownloadManager.downloadedChapters,
                NovelDownloadManager.downloadingChapters,
            ) { downloaded, downloading -> downloaded to downloading }
                .collect { (downloaded, downloading) ->
                    val isNovel = successState?.source is eu.kanade.tachiyomi.source.INovelSource
                    if (!isNovel) return@collect

                    updateSuccessState { state ->
                        val newChapters = state.chapters.map { item ->
                            val isDl = downloaded.contains(item.chapter.id) ||
                                NovelDownloadManager.isChapterDownloaded(item.chapter.mangaId, item.chapter.id)
                            val isDling = downloading.contains(item.chapter.id)
                            val newState = when {
                                isDling -> Download.State.DOWNLOADING
                                isDl -> Download.State.DOWNLOADED
                                else -> Download.State.NOT_DOWNLOADED
                            }
                            if (newState != item.downloadState) item.copy(downloadState = newState) else item
                        }
                        state.copy(chapters = newChapters)
                    }
                }
        }
    }

    private fun updateDownloadState(download: Download) {
        updateSuccessState { successState ->
            val modifiedIndex = successState.chapters.indexOfFirst { it.id == download.chapter.id }
            if (modifiedIndex < 0) return@updateSuccessState successState

            val newChapters = successState.chapters.toMutableList().apply {
                val item = removeAt(modifiedIndex)
                    .copy(downloadState = download.status, downloadProgress = download.progress)
                add(modifiedIndex, item)
            }
            successState.copy(chapters = newChapters)
        }
        if (download.status == Download.State.DOWNLOADED &&
            pendingUserTranslateChapterIds.remove(download.chapter.id)
        ) {
            translationManager.translateChapter(
                download.manga,
                download.chapter,
                TranslationRequestOrigin.USER_ACTION,
            )
        }
    }

    private fun updateAnimeDownloadState(download: eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload) {
        updateSuccessState { successState ->
            val modifiedIndex = successState.chapters.indexOfFirst { it.id == download.chapter.id }
            if (modifiedIndex < 0) return@updateSuccessState successState

            val newChapters = successState.chapters.toMutableList().apply {
                val item = removeAt(modifiedIndex)
                    // We map AnimeDownload.State to Download.State
                    .copy(
                        downloadState = eu.kanade.tachiyomi.data.download.model.Download.State.valueOf(
                            download.status.name,
                        ),
                        downloadProgress = download.progress,
                    )
                add(modifiedIndex, item)
            }
            successState.copy(chapters = newChapters)
        }
    }

    private fun observeTranslations() {
        if (isAnime) return
        viewModelScope.launchIO {
            translationManager.statusFlow()
                .filter { it.manga.id == successState?.manga?.id || it.manga.id in mergeGroup.relatedIds }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect { translation ->
                    if (isAnime) return@collect
                    withUIContext {
                        updateTranslationState(translation)
                    }
                }
        }
    }

    private fun updateTranslationState(translation: Translation) {
        updateSuccessState { successState ->
            val modifiedIndex = successState.chapters.indexOfFirst { it.id == translation.chapter.id }
            if (modifiedIndex < 0) return@updateSuccessState successState

            val newChapters = successState.chapters.toMutableList().apply {
                val item = removeAt(modifiedIndex).copy(
                    translationState = translation.status,
                    translationProgress = translation.progress,
                )
                add(modifiedIndex, item)
            }
            successState.copy(chapters = newChapters)
        }
    }

    private fun List<Chapter>.toChapterListItems(
        manga: Manga,
        includeDiskTranslationScan: Boolean = true,
    ): List<ChapterList.Item> {
        val mangasById = mergeSnapshot.mangasById
        val isLocal = manga.isLocal()
        val isAnime =
            (source is eu.kanade.tachiyomi.animesource.AnimeSource) ||
                (sourceManager.get(manga.source) is eu.kanade.tachiyomi.animesource.AnimeSource)
        val isNovel =
            (source is eu.kanade.tachiyomi.source.INovelSource) ||
                (sourceManager.get(manga.source) is eu.kanade.tachiyomi.source.INovelSource)
        val queuedDownloads = if (isLocal || isAnime) emptyMap() else downloadManager.getQueuedDownloadsByChapterId()
        val downloadedChapterIdsByManga = if (isLocal || isAnime || isNovel) {
            emptyMap()
        } else {
            groupBy { it.mangaId }.mapValues { (mId, mChapters) ->
                downloadManager.getDownloadedChapterIds(mChapters, mangasById[mId] ?: manga)
            }
        }
        val translationSnapshotsByChapterId = if (isAnime || isNovel) {
            emptyMap()
        } else {
            val acc = HashMap<Long, TranslationManager.ChapterTranslationSnapshot>(size)
            groupBy { it.mangaId }.forEach { (mId, mChapters) ->
                val cm = mangasById[mId] ?: manga
                acc.putAll(
                    translationManager.getChapterTranslationSnapshots(
                        mangaTitle = cm.title,
                        sourceId = cm.source,
                        chapters = mChapters,
                        includeDiskScan = includeDiskTranslationScan,
                    ),
                )
            }
            acc
        }
        return map { chapter ->
            val chapterManga = mangasById[chapter.mangaId] ?: manga
            val activeAnimeDownload = if (isAnime) animeDownloadManager.getQueuedDownloadOrNull(chapter.id) else null
            val activeDownload = if (!isAnime) queuedDownloads[chapter.id] else null
            val isNovelDownloaded = isNovel && NovelDownloadManager.isChapterDownloaded(chapter.mangaId, chapter.id)
            val isNovelDownloading = isNovel && NovelDownloadManager.isChapterDownloading(chapter.id)
            val isAnimeDownloaded = if (isAnime) {
                animeDownloadManager.isChapterDownloaded(
                    chapter.name,
                    chapter.scanlator,
                    chapterManga.title,
                    chapterManga.source,
                )
            } else {
                false
            }
            val downloaded = if (isLocal || isNovelDownloaded || isAnimeDownloaded) {
                true
            } else if (isAnime) {
                false
            } else {
                chapter.id in downloadedChapterIdsByManga[chapter.mangaId].orEmpty()
            }
            val downloadState = when {
                isNovelDownloading -> Download.State.DOWNLOADING
                activeAnimeDownload != null -> Download.State.valueOf(activeAnimeDownload.status.name)
                activeDownload != null -> activeDownload.status
                downloaded -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }
            val snap = translationSnapshotsByChapterId[chapter.id]
            val translationState = snap?.state ?: Translation.State.NOT_TRANSLATED
            val translationProgress = snap?.progress ?: eu.kanade.translation.model.TranslationProgress()

            ChapterList.Item(
                chapter = chapter,
                downloadState = downloadState,
                translationState = translationState,
                translationProgress = translationProgress,
                downloadProgress = activeAnimeDownload?.progress ?: (activeDownload?.progress ?: 0),
                selected = chapter.id in selectedChapterIds,
            )
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    fun chapterSwipe(chapterItem: ChapterList.Item, swipeAction: LibraryPreferences.ChapterSwipeAction) {
        viewModelScope.launch {
            executeChapterSwipeAction(chapterItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    private fun executeChapterSwipeAction(
        chapterItem: ChapterList.Item,
        swipeAction: LibraryPreferences.ChapterSwipeAction,
    ) {
        val chapter = chapterItem.chapter
        when (swipeAction) {
            LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                markChaptersRead(listOf(chapter), !chapter.read)
            }
            LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                bookmarkChapters(listOf(chapter), !chapter.bookmark)
            }
            LibraryPreferences.ChapterSwipeAction.Download -> {
                val downloadAction: ChapterDownloadAction = when (chapterItem.downloadState) {
                    Download.State.ERROR,
                    Download.State.NOT_DOWNLOADED,
                    -> ChapterDownloadAction.START_NOW
                    Download.State.QUEUE,
                    Download.State.DOWNLOADING,
                    -> ChapterDownloadAction.CANCEL
                    Download.State.DOWNLOADED -> ChapterDownloadAction.DELETE
                }
                runChapterDownloadActions(
                    items = listOf(chapterItem),
                    action = downloadAction,
                )
            }
            LibraryPreferences.ChapterSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    /**
     * Returns the next unread chapter or null if everything is read.
     */
    fun getNextUnreadChapter(): Chapter? {
        val successState = successState ?: return null
        return successState.chapters.getNextUnread(successState.manga)
    }

    private fun getUnreadChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> !chapter.read && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun getUnreadChaptersSorted(): List<Chapter> {
        val manga = successState?.manga ?: return emptyList()
        val chaptersSorted = getUnreadChapters().sortedWith(getChapterSort(manga))
        return if (manga.sortDescending()) chaptersSorted.reversed() else chaptersSorted
    }

    private fun getBookmarkedChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> chapter.bookmark && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun startDownload(
        chapters: List<Chapter>,
        startNow: Boolean,
    ) {
        val successState = successState ?: return

        viewModelScope.launchNonCancellable {
            if (successState.source is eu.kanade.tachiyomi.source.INovelSource) {
                enqueueChaptersDownload(chapters)
            } else if (successState.source is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
                if (startNow) {
                    val chapterId = chapters.firstOrNull()?.id ?: return@launchNonCancellable
                    animeDownloadManager.startDownloadNow(chapterId)
                } else {
                    enqueueChaptersDownload(chapters)
                }
            } else {
                if (startNow) {
                    val chapterId = chapters.singleOrNull()?.id ?: return@launchNonCancellable
                    downloadManager.startDownloadNow(chapterId)
                } else {
                    enqueueChaptersDownload(chapters)
                    toggleAllSelection(false)
                }
            }

            if (!isFavorited && !successState.hasPromptedToAddBefore) {
                updateSuccessState { state ->
                    state.copy(hasPromptedToAddBefore = true)
                }
                val result = snackbarHostState.showSnackbar(
                    message = context.stringResource(MR.strings.snack_add_to_library),
                    actionLabel = context.stringResource(MR.strings.action_add),
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed && !isFavorited) {
                    toggleFavorite()
                }
            }
        }
    }

    fun runChapterDownloadActions(
        items: List<ChapterList.Item>,
        action: ChapterDownloadAction,
    ) {
        when (action) {
            ChapterDownloadAction.START -> {
                startDownload(items.map { it.chapter }, false)
                if (successState?.source is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
                    animeDownloadManager.startDownloads()
                } else if (items.any { it.downloadState == Download.State.ERROR }) {
                    downloadManager.startDownloads()
                }
            }
            ChapterDownloadAction.START_NOW -> {
                val chapter = items.singleOrNull()?.chapter ?: return
                val state = successState ?: return
                if (state.source is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
                    val episodeManga = mergeSnapshot.mangasById[chapter.mangaId] ?: state.manga
                    val episodeSource = if (episodeManga.id == state.manga.id) {
                        state.source
                    } else {
                        sourceManager.getOrStub(episodeManga.source)
                    }
                    updateSuccessState { it.copy(dialog = Dialog.ShowQualities(chapter, episodeManga, episodeSource)) }
                } else {
                    startDownload(listOf(chapter), true)
                }
            }
            ChapterDownloadAction.CANCEL -> {
                val chapterId = items.singleOrNull()?.id ?: return
                cancelDownload(chapterId)
            }
            ChapterDownloadAction.DELETE -> {
                deleteChapters(items.map { it.chapter })
            }
        }
    }

    private fun translateNovelChapterOnDemand(
        targetManga: Manga,
        chapter: Chapter,
        source: tachiyomi.domain.source.model.Source? = null,
    ) {
        viewModelScope.launchIO {
            val resolvedSrc = successState?.source?.takeIf { targetManga.id == successState?.manga?.id }
                ?: sourceManager.getOrStub(targetManga.source)
            val langHint = (resolvedSrc as? eu.kanade.tachiyomi.extension.novel.NovelSourceWrapper)?.lang
            val targetLang = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
                .resolveTargetLanguageCode("pt", context)
            val rawText = runCatching {
                val localFile = NovelDownloadManager.getChapterFile(targetManga.id, chapter.id)
                if (localFile.isFile && localFile.length() > 0L) {
                    localFile.readText()
                } else {
                    val wrapper = resolvedSrc as? eu.kanade.tachiyomi.extension.novel.NovelSourceWrapper
                        ?: error("Fonte de Light Novel indisponível para tradução em lote.")
                    wrapper.getChapterText(targetManga.url, chapter.url)
                }
            }.getOrElse { err ->
                logcat(LogPriority.ERROR, err) { "Failed loading novel chapter text for batch translate" }
                updateSuccessState { currentState ->
                    val idx = currentState.chapters.indexOfFirst { it.id == chapter.id }
                    if (idx < 0) return@updateSuccessState currentState
                    val list = currentState.chapters.toMutableList()
                    list[idx] = list[idx].copy(translationState = Translation.State.ERROR)
                    currentState.copy(chapters = list)
                }
                return@launchIO
            }
            val cleanText = NovelDownloadManager.cleanHtmlToPlainText(rawText)
            if (cleanText.isBlank()) return@launchIO
            val sourceLang = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
                .resolveSourceLanguageCode("auto")
            val queueItem = eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueItem(
                chapterId = chapter.id,
                mangaId = targetManga.id,
                chapterName = chapter.name,
                seriesTitle = targetManga.title,
                targetLang = targetLang,
                engineName = "ON_DEMAND",
                automatic = false,
            )
            eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue.enqueue(queueItem)
            eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue.markStatus(
                chapter.id,
                eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.RUNNING,
                progressPercent = 0,
            )
            updateSuccessState { currentState ->
                val idx = currentState.chapters.indexOfFirst { it.id == chapter.id }
                if (idx < 0) return@updateSuccessState currentState
                val list = currentState.chapters.toMutableList()
                list[idx] = list[idx].copy(translationState = Translation.State.TRANSLATING)
                currentState.copy(chapters = list)
            }
            runCatching {
                eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.translate(
                    chapterId = chapter.id,
                    text = cleanText,
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    seriesTitle = targetManga.title,
                    sourceLangHint = langHint,
                    targetContext = context,
                    onProgress = { pct ->
                        eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue
                            .updateProgress(chapter.id, pct)
                    },
                )
            }.onSuccess {
                eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue.markStatus(
                    chapter.id,
                    eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.COMPLETED,
                    progressPercent = 100,
                )
                updateSuccessState { currentState ->
                    val idx = currentState.chapters.indexOfFirst { it.id == chapter.id }
                    if (idx < 0) return@updateSuccessState currentState
                    val list = currentState.chapters.toMutableList()
                    list[idx] = list[idx].copy(translationState = Translation.State.TRANSLATED)
                    currentState.copy(chapters = list)
                }
            }.onFailure { err ->
                eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue.markStatus(
                    chapter.id,
                    eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.FAILED,
                    errorMessage = err.message,
                )
                updateSuccessState { currentState ->
                    val idx = currentState.chapters.indexOfFirst { it.id == chapter.id }
                    if (idx < 0) return@updateSuccessState currentState
                    val list = currentState.chapters.toMutableList()
                    list[idx] = list[idx].copy(translationState = Translation.State.ERROR)
                    currentState.copy(chapters = list)
                }
            }
        }
    }

    fun runChapterTranslationActions(
        item: ChapterList.Item,
        action: ChapterTranslationAction,
    ) {
        when (action) {
            ChapterTranslationAction.START, ChapterTranslationAction.RESUME -> {
                val state = successState ?: return
                val manga = state.manga
                val isNovelSource = state.source is eu.kanade.tachiyomi.source.INovelSource ||
                    state.source is eu.kanade.tachiyomi.novelsource.NovelSource
                if (isNovelSource) {
                    viewModelScope.launchNonCancellable {
                        val targetManga = resolveMangaFor(item.chapter.mangaId) ?: manga
                        translateNovelChapterOnDemand(targetManga, item.chapter)
                    }
                    return
                }
                if (item.downloadState != Download.State.DOWNLOADED) {
                    pendingUserTranslateChapterIds.add(item.chapter.id)
                    viewModelScope.launchNonCancellable {
                        enqueueChaptersDownload(listOf(item.chapter))
                        downloadManager.startDownloads()
                    }
                    return
                }
                viewModelScope.launchNonCancellable {
                    if (action == ChapterTranslationAction.RESUME &&
                        translationManager.resumeQueuedChapter(item.chapter.id)
                    ) {
                        return@launchNonCancellable
                    }
                    val targetManga = resolveMangaFor(item.chapter.mangaId) ?: manga
                    translationManager.translateChapter(
                        targetManga,
                        item.chapter,
                        TranslationRequestOrigin.USER_ACTION,
                    )
                }
            }
            ChapterTranslationAction.CANCEL -> {
                pendingUserTranslateChapterIds.remove(item.chapter.id)
                val activeTranslation = translationManager.getQueuedTranslationOrNull(item.chapter.id) ?: return
                translationManager.cancelQueuedTranslation(activeTranslation)
                updateTranslationState(
                    activeTranslation.apply {
                        status = Translation.State.NOT_TRANSLATED
                        updateProgress(eu.kanade.translation.model.TranslationStage.IDLE, 0, 0, null)
                    },
                )
            }
            ChapterTranslationAction.FORCE_TRANSLATE -> {
                if (item.downloadState != Download.State.DOWNLOADED) return
                val manga = successState?.manga ?: return
                viewModelScope.launchNonCancellable {
                    val targetManga = resolveMangaFor(item.chapter.mangaId) ?: manga
                    translationManager.forceTranslateChapter(targetManga, item.chapter)
                }
            }
            ChapterTranslationAction.RESET_LANG_DETECTION -> {
                viewModelScope.launchNonCancellable {
                    translationManager.resetChapterLanguageDetection(item.chapter.id)
                    updateSuccessState { currentState ->
                        val modifiedIndex = currentState.chapters.indexOfFirst { it.id == item.chapter.id }
                        if (modifiedIndex < 0) return@updateSuccessState currentState
                        val newChapters = currentState.chapters.toMutableList().apply {
                            val updated = removeAt(modifiedIndex).copy(
                                translationState = Translation.State.NOT_TRANSLATED,
                                translationProgress = eu.kanade.translation.model.TranslationProgress(),
                            )
                            add(modifiedIndex, updated)
                        }
                        currentState.copy(chapters = newChapters)
                    }
                }
            }
            ChapterTranslationAction.EXPORT_CBZ -> {
                exportTranslatedChaptersToCbz(listOf(item), shareAfter = false)
            }
            ChapterTranslationAction.SHARE_CBZ -> {
                exportTranslatedChaptersToCbz(listOf(item), shareAfter = true)
            }
            ChapterTranslationAction.DELETE -> {
                viewModelScope.launchNonCancellable {
                    try {
                        successState?.let { state ->
                            val targetManga = resolveMangaFor(item.chapter.mangaId) ?: state.manga
                            val targetSource = if (targetManga.id == state.manga.id) {
                                state.source
                            } else {
                                sourceManager.getOrStub(targetManga.source)
                            }
                            translationManager.deleteTranslationsBatch(
                                chapters = listOf(item.chapter),
                                manga = targetManga,
                                source = targetSource,
                            )
                            updateSuccessState { currentState ->
                                val modifiedIndex = currentState.chapters.indexOfFirst { it.id == item.chapter.id }
                                if (modifiedIndex < 0) return@updateSuccessState currentState
                                val newChapters = currentState.chapters.toMutableList().apply {
                                    val updated = removeAt(modifiedIndex).copy(
                                        translationState = Translation.State.NOT_TRANSLATED,
                                        translationProgress = eu.kanade.translation.model.TranslationProgress(),
                                    )
                                    add(modifiedIndex, updated)
                                }
                                currentState.copy(chapters = newChapters)
                            }
                        }
                    } catch (error: Throwable) {
                        logcat(LogPriority.ERROR, error)
                    }
                }
            }
        }
    }

    fun exportTranslatedChaptersToCbz(
        items: List<ChapterList.Item>,
        shareAfter: Boolean = false,
    ) {
        val state = successState ?: return
        val targets = items.filter { it.translationState == Translation.State.TRANSLATED }
        if (targets.isEmpty()) return
        viewModelScope.launchIO {
            val exporter = Injekt.get<eu.kanade.translation.TranslatedCbzExporter>()
            snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.export_cbz_in_progress),
                duration = SnackbarDuration.Short,
            )
            val results = mutableListOf<eu.kanade.translation.TranslatedCbzExporter.ExportResult>()
            for (item in targets) {
                val targetManga = resolveMangaFor(item.chapter.mangaId) ?: state.manga
                runCatching {
                    exporter.exportTranslatedCbz(targetManga, item.chapter)
                }.getOrNull()?.let(results::add)
            }
            toggleAllSelection(false)
            if (results.isEmpty()) {
                snackbarHostState.showSnackbar(context.stringResource(MR.strings.export_cbz_failed))
                return@launchIO
            }
            if (shareAfter) {
                launchShareCbzIntent(results)
                return@launchIO
            }
            val msg = if (results.size == 1) {
                context.stringResource(MR.strings.export_cbz_success_single, results.first().displayPath)
            } else {
                context.stringResource(MR.strings.export_cbz_success_multi, results.size, results.first().displayPath.substringBeforeLast('/'))
            }
            val snackbarResult = snackbarHostState.showSnackbar(
                message = msg,
                actionLabel = if (results.any { it.shareUri != null }) {
                    context.stringResource(MR.strings.action_share)
                } else {
                    null
                },
                duration = SnackbarDuration.Long,
            )
            if (snackbarResult == SnackbarResult.ActionPerformed) {
                launchShareCbzIntent(results)
            }
        }
    }

    private suspend fun launchShareCbzIntent(
        results: List<eu.kanade.translation.TranslatedCbzExporter.ExportResult>,
    ) = withUIContext {
        val uris = results.mapNotNull { it.shareUri }
        if (uris.isEmpty()) return@withUIContext
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.comicbook+zip"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/vnd.comicbook+zip"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val chooser = Intent.createChooser(intent, context.stringResource(MR.strings.action_share_translated_cbz)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
            .onFailure { logcat(LogPriority.WARN, it) { "Failed launching CBZ share chooser" } }
    }

    fun toggleAutomaticTranslation() {
        if (isAnime) return
        autoTranslationPreference.set(!autoTranslationPreference.get())
    }

    fun translateDownloadedChapters() {
        if (isAnime) return
        val state = successState ?: return
        if (state.manga.isLocal()) return
        val chapters = state.chapters
            .filter { item ->
                TranslationCandidatePolicy.canQueue(item.downloadState, item.translationState)
            }
            .map { it.chapter }
        if (chapters.isEmpty()) return

        viewModelScope.launchNonCancellable {
            chapters.groupBy { it.mangaId }.forEach { (targetMangaId, targetChapters) ->
                val targetManga = resolveMangaFor(targetMangaId) ?: state.manga
                if (!targetManga.isLocal()) {
                    translationManager.translateChapters(
                        manga = targetManga,
                        chapters = targetChapters,
                        origin = TranslationRequestOrigin.USER_ACTION,
                    )
                }
            }
        }
    }

    fun runDownloadAction(action: DownloadAction) {
        val chaptersToDownload = when (action) {
            DownloadAction.NEXT_1_CHAPTER -> getUnreadChaptersSorted().take(1)
            DownloadAction.NEXT_5_CHAPTERS -> getUnreadChaptersSorted().take(5)
            DownloadAction.NEXT_10_CHAPTERS -> getUnreadChaptersSorted().take(10)
            DownloadAction.NEXT_25_CHAPTERS -> getUnreadChaptersSorted().take(25)
            DownloadAction.UNREAD_CHAPTERS -> getUnreadChapters()
            DownloadAction.BOOKMARKED_CHAPTERS -> getBookmarkedChapters()
        }
        if (chaptersToDownload.isNotEmpty()) {
            startDownload(chaptersToDownload, false)
        }
    }

    private fun cancelDownload(chapterId: Long) {
        val state = successState ?: return
        if (state.source is eu.kanade.tachiyomi.source.INovelSource) {
            NovelDownloadManager.cancelDownload(chapterId)
        } else if (state.source is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
            val activeDownload = animeDownloadManager.getQueuedDownloadOrNull(chapterId) ?: return
            animeDownloadManager.cancelQueuedDownloads(listOf(activeDownload))
            updateAnimeDownloadState(
                activeDownload.apply {
                    status =
                        eu.kanade.tachiyomi.data.animedownload.model.AnimeDownload.State.NOT_DOWNLOADED
                },
            )
        } else {
            val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return
            downloadManager.cancelQueuedDownloads(listOf(activeDownload))
            updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
        }
    }

    fun markPreviousChapterRead(pointer: Chapter) {
        val manga = successState?.manga ?: return
        val chapters = filteredChapters.orEmpty().map { it.chapter }
        val prevChapters = if (manga.sortDescending()) chapters.asReversed() else chapters
        val pointerPos = prevChapters.indexOf(pointer)
        if (pointerPos != -1) markChaptersRead(prevChapters.take(pointerPos), true)
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param chapters the list of selected chapters.
     * @param read whether to mark chapters as read or unread.
     */
    fun markChaptersRead(chapters: List<Chapter>, read: Boolean) {
        toggleAllSelection(false)
        if (chapters.isEmpty()) return
        viewModelScope.launchIO {
            val targetChapters = expandChaptersForMergeGroup(chapters)
            setReadStatus.await(
                read = read,
                chapters = targetChapters.toTypedArray(),
            )

            if (!read || autoTrackState == AutoTrackState.NEVER || trackerManager.loggedInTrackers().isEmpty()) {
                return@launchIO
            }

            val anchorId = successState?.manga?.id ?: mangaId
            val candidateTrackIds = if (libraryPreferences.seriesMergingEnabled.get() &&
                mergeGroup.relatedIds.size > 1
            ) {
                val others = mergeGroup.relatedIds.toList().filter { it != anchorId }
                (listOf(anchorId) + others).filter { getTracks.await(it).isNotEmpty() }
            } else {
                listOf(anchorId).filter { getTracks.await(it).isNotEmpty() }
            }
            if (candidateTrackIds.isEmpty()) return@launchIO

            candidateTrackIds.forEach { refreshTrackers(it) }

            val tracks = candidateTrackIds.flatMap { getTracks.await(it) }
            val maxChapterNumber = chapters.maxOf { it.chapterNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxChapterNumber > track.lastChapterRead }

            if (!shouldPromptTrackingUpdate) return@launchIO
            if (autoTrackState == AutoTrackState.ALWAYS) {
                candidateTrackIds.forEach { targetId ->
                    trackChapter.await(context, targetId, maxChapterNumber)
                }
                withUIContext {
                    context.toast(context.stringResource(MR.strings.trackers_updated_summary, maxChapterNumber.toInt()))
                }
                return@launchIO
            }

            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.confirm_tracker_update, maxChapterNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                candidateTrackIds.forEach { targetId ->
                    trackChapter.await(context, targetId, maxChapterNumber)
                }
            }
        }
    }

    private suspend fun refreshTrackers(
        targetMangaId: Long = mangaId,
        refreshTracks: RefreshTracks = Injekt.get(),
    ) {
        refreshTracks.await(targetMangaId)
            .filter { it.first != null }
            .forEach { (track, e) ->
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data mangaId=$targetMangaId for service ${track!!.id}"
                }
                withUIContext {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track!!.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapters the list of chapters to download.
     */
    private suspend fun enqueueChaptersDownload(chapters: List<Chapter>) {
        val state = successState ?: return
        chapters.groupBy { it.mangaId }.forEach { (targetMangaId, targetChapters) ->
            val targetManga = resolveMangaFor(targetMangaId) ?: state.manga
            val targetSource = if (targetManga.id == state.manga.id) {
                state.source
            } else {
                sourceManager.getOrStub(targetManga.source)
            }
            if (targetSource is eu.kanade.tachiyomi.source.INovelSource) {
                NovelDownloadManager.downloadChapters(targetManga, targetChapters)
            } else if (targetSource is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
                animeDownloadManager.downloadChapters(targetManga, targetChapters)
            } else {
                downloadManager.downloadChapters(targetManga, targetChapters)
            }
        }
    }

    private fun downloadChapters(chapters: List<Chapter>) {
        viewModelScope.launchNonCancellable {
            enqueueChaptersDownload(chapters)
        }
        toggleAllSelection(false)
    }

    /**
     * Bookmarks the given list of chapters.
     * @param chapters the list of chapters to bookmark.
     */
    fun bookmarkChapters(chapters: List<Chapter>, bookmarked: Boolean) {
        viewModelScope.launchIO {
            val targetChapters = expandChaptersForMergeGroup(chapters)
            targetChapters
                .filterNot { it.bookmark == bookmarked }
                .map { ChapterUpdate(id = it.id, bookmark = bookmarked) }
                .let { updateChapter.awaitAll(it) }
        }
        toggleAllSelection(false)
    }

    /**
     * Deletes the given list of chapter.
     *
     * @param chapters the list of chapters to delete.
     */
    fun deleteChapters(chapters: List<Chapter>) {
        viewModelScope.launchNonCancellable {
            try {
                successState?.let { state ->
                    chapters.groupBy { it.mangaId }.forEach { (targetMangaId, targetChapters) ->
                        val targetManga = resolveMangaFor(targetMangaId) ?: state.manga
                        val targetSource = if (targetManga.id == state.manga.id) {
                            state.source
                        } else {
                            sourceManager.getOrStub(targetManga.source)
                        }
                        if (targetSource is eu.kanade.tachiyomi.source.INovelSource) {
                            targetChapters.forEach { NovelDownloadManager.deleteChapter(targetManga.id, it.id) }
                        } else if (targetSource is tachiyomi.source.local.LocalSource &&
                            targetChapters.any {
                                it.url.contains(tachiyomi.source.local.LocalSource.EPUB_CHAPTER_ANCHOR) ||
                                    tachiyomi.source.local.LocalSource.isLocalTextChapter(it.url)
                            }
                        ) {
                            var blockedEpub = false
                            val deletedIds = mutableListOf<Long>()
                            targetChapters.forEach { ch ->
                                if (ch.url.contains(tachiyomi.source.local.LocalSource.EPUB_CHAPTER_ANCHOR)) {
                                    blockedEpub = true
                                } else {
                                    runCatching {
                                        targetSource.deleteNovelChapter(targetManga.url, ch.url)
                                        NovelDownloadManager.deleteChapter(targetManga.id, ch.id)
                                        deletedIds += ch.id
                                    }.onFailure { err ->
                                        logcat(LogPriority.ERROR, err)
                                    }
                                }
                            }
                            if (deletedIds.isNotEmpty()) {
                                Injekt.get<tachiyomi.domain.chapter.repository.ChapterRepository>().removeChaptersWithIds(deletedIds)
                                fetchAllFromSource()
                            }
                            if (blockedEpub) {
                                snackbarHostState.showSnackbar(
                                    message = "An individual EPUB chapter cannot be deleted from the source file.",
                                )
                            }
                        } else if (targetSource is eu.kanade.tachiyomi.animesource.AnimeSource || isAnime) {
                            animeDownloadManager.deleteChapters(
                                targetChapters,
                                targetManga,
                                targetSource,
                            )
                        } else {
                            downloadManager.deleteChapters(
                                targetChapters,
                                targetManga,
                                targetSource,
                            )
                        }
                    }
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    private fun downloadNewChapters(chapters: List<Chapter>, targetManga: Manga? = null) {
        viewModelScope.launchNonCancellable {
            val manga = targetManga ?: successState?.manga ?: return@launchNonCancellable
            val chaptersToDownload = filterChaptersForDownload.await(manga, chapters)

            if (chaptersToDownload.isNotEmpty()) {
                downloadChapters(chaptersToDownload)
            }
        }
    }

    /**
     * Sets the read filter and requests an UI update.
     * @param state whether to display only unread chapters or all chapters.
     */
    fun setUnreadFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_UNREAD
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_READ
        }
        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaChapterFlags.awaitSetUnreadFilter(manga, flag)
            }
        }
    }

    /**
     * Sets the download filter and requests an UI update.
     * @param state whether to display only downloaded chapters or all chapters.
     */
    fun setDownloadedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_DOWNLOADED
        }

        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaChapterFlags.awaitSetDownloadedFilter(manga, flag)
            }
        }
    }

    fun setTranslationFilter(state: TriState) {
        mutableState.update { cur ->
            if (cur is State.Success) cur.copy(translationFilter = state) else cur
        }
    }

    /**
     * Sets the bookmark filter and requests an UI update.
     * @param state whether to display only bookmarked chapters or all chapters.
     */
    fun setBookmarkedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_BOOKMARKED
        }

        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaChapterFlags.awaitSetBookmarkFilter(manga, flag)
            }
        }
    }

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaChapterFlags.awaitSetDisplayMode(manga, mode)
            }
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, sort)
            }
        }
    }

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            libraryPreferences.setChapterSettingsDefault(manga)
            if (applyToExisting) {
                setMangaDefaultChapterFlags.awaitAll()
            }
            snackbarHostState.showSnackbar(message = context.stringResource(MR.strings.chapter_settings_updated))
        }
    }

    fun resetToDefaultSettings() {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            mangaChapterSettings.change(manga.id, mergeGroup.relatedIds.toList()) {
                setMangaDefaultChapterFlags.await(manga)
            }
            updateSuccessState { it.copy(translationFilter = TriState.DISABLED) }
        }
    }

    fun toggleSelection(
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        updateSuccessState { successState ->
            val visible = successState.processedChapters
            val selectedIndex = visible.indexOfFirst { it.id == item.chapter.id }
            if (selectedIndex < 0) return@updateSuccessState successState

            val selectedItem = visible[selectedIndex]
            if ((selectedItem.selected && selected) || (!selectedItem.selected && !selected)) {
                return@updateSuccessState successState
            }

            val firstSelection = visible.none { it.selected }
            val updatedVisibleFlags = HashMap<Long, Boolean>()
            updatedVisibleFlags[selectedItem.id] = selected
            selectedChapterIds.addOrRemove(item.id, selected)

            if (selected && fromLongPress) {
                if (firstSelection) {
                    selectedPositions[0] = selectedIndex
                    selectedPositions[1] = selectedIndex
                } else {
                    val range = if (selectedIndex < selectedPositions[0]) {
                        val r = selectedIndex + 1..<selectedPositions[0]
                        selectedPositions[0] = selectedIndex
                        r
                    } else if (selectedIndex > selectedPositions[1]) {
                        val r = (selectedPositions[1] + 1)..<selectedIndex
                        selectedPositions[1] = selectedIndex
                        r
                    } else {
                        IntRange.EMPTY
                    }

                    range.forEach { idx ->
                        val inbetweenItem = visible.getOrNull(idx) ?: return@forEach
                        if (!inbetweenItem.selected) {
                            selectedChapterIds.add(inbetweenItem.id)
                            updatedVisibleFlags[inbetweenItem.id] = true
                        }
                    }
                }
            } else if (!fromLongPress) {
                if (!selected) {
                    if (selectedIndex == selectedPositions[0]) {
                        selectedPositions[0] = visible.indexOfFirst {
                            (updatedVisibleFlags[it.id] ?: it.selected)
                        }
                    } else if (selectedIndex == selectedPositions[1]) {
                        selectedPositions[1] = visible.indexOfLast {
                            (updatedVisibleFlags[it.id] ?: it.selected)
                        }
                    }
                } else {
                    if (selectedIndex < selectedPositions[0]) {
                        selectedPositions[0] = selectedIndex
                    } else if (selectedIndex > selectedPositions[1]) {
                        selectedPositions[1] = selectedIndex
                    }
                }
            }

            // Apply selection changes to the FULL chapter list so filtered-out chapters are never dropped.
            val newChapters = successState.chapters.map { chItem ->
                val next = updatedVisibleFlags[chItem.id]
                if (next != null && next != chItem.selected) chItem.copy(selected = next) else chItem
            }
            successState.copy(chapters = newChapters)
        }
    }

    fun toggleAllSelection(selected: Boolean) {
        updateSuccessState { successState ->
            val visibleIds = if (selected) {
                successState.processedChapters.mapTo(HashSet()) { it.id }
            } else {
                null
            }
            val newChapters = successState.chapters.map {
                val targetSelected = if (visibleIds == null) false else it.id in visibleIds
                selectedChapterIds.addOrRemove(it.id, targetSelected)
                if (it.selected != targetSelected) it.copy(selected = targetSelected) else it
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun invertSelection() {
        updateSuccessState { successState ->
            val visibleIds = successState.processedChapters.mapTo(HashSet()) { it.id }
            val newChapters = successState.chapters.map {
                if (it.id !in visibleIds) {
                    it
                } else {
                    val next = !it.selected
                    selectedChapterIds.addOrRemove(it.id, next)
                    it.copy(selected = next)
                }
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun selectTranslatedChapters() {
        val state = successState ?: return
        val isNovelSrc = state.source is eu.kanade.tachiyomi.source.INovelSource ||
            state.source is eu.kanade.tachiyomi.novelsource.NovelSource
        updateSuccessState { current ->
            val visibleIds = current.processedChapters.mapTo(HashSet()) { it.id }
            val newChapters = current.chapters.map { item ->
                val hasTr = item.id in visibleIds && if (isNovelSrc) {
                    eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.hasCached(item.chapter.id)
                } else {
                    item.translationState == Translation.State.TRANSLATED
                }
                selectedChapterIds.addOrRemove(item.id, hasTr)
                if (item.selected != hasTr) item.copy(selected = hasTr) else item
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            current.copy(chapters = newChapters)
        }
    }

    fun showDeleteTranslationsDialog(chapters: List<Chapter>) {
        val state = successState ?: return
        if (chapters.isEmpty()) return
        viewModelScope.launchIO {
            val isNovelSrc = state.source is eu.kanade.tachiyomi.source.INovelSource ||
                state.source is eu.kanade.tachiyomi.novelsource.NovelSource
            val eligible = chapters.filter { ch ->
                if (isNovelSrc) {
                    eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.hasCached(ch.id)
                } else {
                    val targetManga = resolveMangaFor(ch.mangaId) ?: state.manga
                    val item = state.chapters.firstOrNull { it.id == ch.id }
                    item?.translationState == Translation.State.TRANSLATED ||
                        translationManager.isChapterTranslated(ch.name, ch.scanlator, targetManga.title, targetManga.source)
                }
            }
            if (eligible.isEmpty()) return@launchIO
            val estBytes = if (isNovelSrc) {
                eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.estimateCachedSizeBytes(eligible.map { it.id })
            } else {
                var sum = 0L
                eligible.groupBy { it.mangaId }.forEach { (mId, list) ->
                    val targetManga = resolveMangaFor(mId) ?: state.manga
                    val targetSource = if (targetManga.id == state.manga.id) state.source else sourceManager.getOrStub(targetManga.source)
                    sum += translationManager.estimateTranslationsSizeBytes(list, targetManga, targetSource)
                }
                sum
            }
            updateSuccessState { it.copy(dialog = Dialog.DeleteTranslations(eligible, estBytes)) }
        }
    }

    fun deleteTranslationsBatch(chapters: List<Chapter>, onResult: (String) -> Unit) {
        val state = successState ?: return
        if (chapters.isEmpty()) return
        viewModelScope.launchNonCancellable {
            val isNovelSrc = state.source is eu.kanade.tachiyomi.source.INovelSource ||
                state.source is eu.kanade.tachiyomi.novelsource.NovelSource
            var deletedTotal = 0
            var freedTotal = 0L
            val failedAll = mutableListOf<String>()
            if (isNovelSrc) {
                val res = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
                    .deleteTranslationsBatch(chapters.map { it.id })
                deletedTotal += res.deletedCount
                freedTotal += res.freedBytes
                failedAll.addAll(res.failedChapterNames)
            } else {
                chapters.groupBy { it.mangaId }.forEach { (mId, list) ->
                    val targetManga = resolveMangaFor(mId) ?: state.manga
                    val targetSource = if (targetManga.id == state.manga.id) state.source else sourceManager.getOrStub(targetManga.source)
                    val res = translationManager.deleteTranslationsBatch(list, targetManga, targetSource)
                    deletedTotal += res.deletedCount
                    freedTotal += res.freedBytes
                    failedAll.addAll(res.failedChapterNames)
                }
            }
            val clearedIds = chapters.map { it.id }.toSet()
            updateSuccessState { currentState ->
                val newChapters = currentState.chapters.map { item ->
                    if (item.id in clearedIds) {
                        item.copy(
                            translationState = Translation.State.NOT_TRANSLATED,
                            translationProgress = eu.kanade.translation.model.TranslationProgress(),
                        )
                    } else {
                        item
                    }
                }
                currentState.copy(chapters = newChapters)
            }
            val mb = String.format(java.util.Locale.US, "%.2f", freedTotal / (1024.0 * 1024.0))
            val msg = if (failedAll.isEmpty()) {
                "$deletedTotal tradução(ões) removida(s) (~$mb MB liberados). Originais preservados."
            } else {
                "$deletedTotal removida(s), ${failedAll.size} falha(s): ${failedAll.take(3).joinToString(", ")}"
            }
            withUIContext { onResult(msg) }
        }
    }

    // Chapters list - end

    // Track sheet - start

    private fun observeTrackers() {
        viewModelScope.launchIO {
            mergeGroup.selectedSourceChanges
                .flatMapLatest { selectedId ->
                    val targetId = selectedId ?: mangaId
                    val targetManga = resolveMangaFor(targetId)
                    val targetSource = targetManga?.let { sourceManager.getOrStub(it.source) } ?: source
                    combine(
                        getTracks.subscribe(targetId).catch { logcat(LogPriority.ERROR, it) },
                        trackerManager.loggedInTrackersFlow(),
                    ) { mangaTracks, loggedInTrackers ->
                        // Show only if the service supports this manga's source and media type
                        val isAnimeSrc = targetSource is eu.kanade.tachiyomi.animesource.AnimeSource
                        val isNovelSrc = targetSource is eu.kanade.tachiyomi.novelsource.NovelSource ||
                            targetSource is eu.kanade.tachiyomi.source.INovelSource
                        val supportedTrackers = loggedInTrackers.filter { tracker ->
                            val matchesMedia = when {
                                isAnimeSrc -> tracker.supportsAnime && !tracker.supportsNovelOnly
                                isNovelSrc -> true
                                else -> !tracker.supportsNovelOnly
                            }
                            matchesMedia && (targetSource?.let { (tracker as? EnhancedTracker)?.accept(it) } ?: true)
                        }
                        val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                        val supportedTrackerTracks = mangaTracks.filter { it.trackerId in supportedTrackerIds }
                        supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
                    }
                }
                .distinctUntilChanged()
                .collectLatest { (trackingCount, hasLoggedInTrackers) ->
                    updateSuccessState {
                        it.copy(
                            trackingCount = trackingCount,
                            hasLoggedInTrackers = hasLoggedInTrackers,
                        )
                    }
                }
        }
    }

    // Track sheet - end

    sealed interface Dialog {
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class DeleteChapters(val chapters: List<Chapter>) : Dialog
        data class DeleteTranslations(val chapters: List<Chapter>, val estimatedBytes: Long) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class SetFetchInterval(val manga: Manga) : Dialog
        data class ShowQualities(
            val episode: Chapter,
            val anime: Manga,
            val source: Source,
        ) : Dialog
        data object RemoveFromLibrary : Dialog
        data object SettingsSheet : Dialog
        data object TrackSheet : Dialog
        data object FullCover : Dialog
        data object ManageSources : Dialog
    }

    fun showManageSourcesDialog() {
        updateSuccessState { it.copy(dialog = Dialog.ManageSources) }
    }

    fun selectMergeSource(sourceId: Long?) {
        mergeGroup.selectSource(sourceId)
    }

    fun splitMergeSources(sourceIds: List<Long>) {
        viewModelScope.launchIO {
            val remaining = mergeManager.removeFromGroup(mergeGroup.relatedIds, sourceIds)
            if (remaining.size < 2 || mangaId in sourceIds) {
                withUIContext { dismissDialog() }
            }
        }
    }

    fun removeMergeSourcesFromLibrary(sourceIds: List<Long>) {
        viewModelScope.launchIO {
            val remaining = mergeManager.removeFromGroup(mergeGroup.relatedIds, sourceIds)
            val removedWithDownloads = removeEntriesFromLibrary(sourceIds)
            if (remaining.size < 2 || mangaId in sourceIds) {
                withUIContext { dismissDialog() }
            }
            promptDownloadDeletion(removedWithDownloads)
        }
    }

    fun removeAllMergeSourcesFromLibrary() {
        viewModelScope.launchIO {
            val allIds = mergeGroup.relatedIds.toList()
            mergeManager.clearSourceOrder(mangaId)
            mergeManager.removeFromGroup(mergeGroup.relatedIds, allIds)
            val removedWithDownloads = removeEntriesFromLibrary(allIds)
            withUIContext { dismissDialog() }
            promptDownloadDeletion(removedWithDownloads)
        }
    }

    private suspend fun removeEntriesFromLibrary(entryIds: List<Long>): List<Pair<Manga, Source>> {
        val removedWithDownloads = mutableListOf<Pair<Manga, Source>>()
        entryIds.distinct().forEach { id ->
            val entry = resolveMangaFor(id) ?: return@forEach
            if (updateManga.awaitUpdateFavorite(entry.id, false)) {
                if (entry.removeCovers() != entry) {
                    updateManga.awaitUpdateCoverLastModified(entry.id)
                }
                val entrySource = sourceManager.getOrStub(entry.source)
                if (hasDownloadsFor(entry, entrySource)) {
                    removedWithDownloads.add(entry to entrySource)
                }
            }
        }
        return removedWithDownloads
    }

    private fun promptDownloadDeletion(entries: List<Pair<Manga, Source>>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.delete_downloads_for_manga),
                actionLabel = context.stringResource(MR.strings.action_delete),
                withDismissAction = true,
            )
            if (result == SnackbarResult.ActionPerformed) {
                entries.forEach { (entry, entrySource) ->
                    deleteDownloadsFor(entry, entrySource)
                }
            }
        }
    }

    fun reorderMergeSources(orderedIds: List<Long>) {
        viewModelScope.launchIO {
            mergeManager.setSourceOrder(orderedIds)
            mergeGroup.refresh(mangaId)
            updateSuccessState { it.copy(isMergeRankingOverridden = true) }
        }
    }

    fun resetMergeSourceOrder() {
        viewModelScope.launchIO {
            mergeManager.clearSourceOrder(mangaId)
            mergeGroup.refresh(mangaId)
            updateSuccessState { it.copy(isMergeRankingOverridden = false) }
        }
    }

    fun dismissDialog() {
        updateSuccessState { it.copy(dialog = null) }
    }

    fun showDeleteChapterDialog(chapters: List<Chapter>) {
        updateSuccessState { it.copy(dialog = Dialog.DeleteChapters(chapters)) }
    }

    fun showSettingsDialog() {
        updateSuccessState { it.copy(dialog = Dialog.SettingsSheet) }
    }

    fun showTrackDialog() {
        updateSuccessState { it.copy(dialog = Dialog.TrackSheet) }
    }

    fun showCoverDialog() {
        updateSuccessState { it.copy(dialog = Dialog.FullCover) }
    }

    fun showMigrateDialog(duplicate: Manga) {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.Migrate(target = manga, current = duplicate)) }
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        val selectedId = mergeGroup.selectedSource
        val targetIds = if (
            selectedId == null &&
            libraryPreferences.seriesMergingEnabled.get() &&
            mergeGroup.relatedIds.size > 1
        ) {
            mergeGroup.relatedIds.toList()
        } else {
            listOf(selectedId ?: mangaId)
        }
        viewModelScope.launchIO {
            targetIds.forEach { targetId ->
                setExcludedScanlators.await(targetId, excludedScanlators)
            }
        }
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val manga: Manga,
            val source: Source,
            val isFromSource: Boolean,
            val chapters: List<ChapterList.Item>,
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            val isRefreshingData: Boolean = false,
            val dialog: Dialog? = null,
            val hasPromptedToAddBefore: Boolean = false,
            val hideMissingChapters: Boolean = false,
            val autoTranslateEnabled: Boolean = false,
            val mergeSources: List<ManageMergeSourceRow> = emptyList(),
            val selectedMergeSource: Long? = null,
            val isMergeRankingOverridden: Boolean = false,
            val recommendations: List<Manga> = emptyList(),
            val externalRecommendations: List<eu.kanade.tachiyomi.data.recommendations.RecommendationItem> = emptyList(),
            val isLoadingRecommendations: Boolean = false,
            val translationFilter: TriState = TriState.DISABLED,
        ) : State {
            val isMerged: Boolean get() = mergeSources.size > 1

            val processedChapters by lazy {
                chapters.applyFilters(manga).toList()
            }

            val isAnySelected by lazy {
                chapters.fastAny { it.selected }
            }

            val chapterListItems by lazy {
                val isNumberOrSourceSort =
                    manga.sorting == Manga.CHAPTER_SORTING_SOURCE ||
                        manga.sorting == Manga.CHAPTER_SORTING_NUMBER
                if (hideMissingChapters || filterActive || !isNumberOrSourceSort) {
                    return@lazy processedChapters
                }

                processedChapters.insertSeparators { before, after ->
                    val (lowerChapter, higherChapter) = if (manga.sortDescending()) {
                        after to before
                    } else {
                        before to after
                    }
                    if (higherChapter == null) return@insertSeparators null

                    if (lowerChapter == null) {
                        floor(higherChapter.chapter.chapterNumber)
                            .toInt()
                            .minus(1)
                            .coerceAtLeast(0)
                    } else {
                        calculateChapterGap(higherChapter.chapter, lowerChapter.chapter)
                    }
                        .takeIf { it > 0 }
                        ?.let { missingCount ->
                            ChapterList.MissingCount(
                                id = "${lowerChapter?.id}-${higherChapter.id}",
                                count = missingCount,
                            )
                        }
                }
            }

            val missingChapterCount by lazy {
                if (hideMissingChapters) 0 else chapters.map { it.chapter.chapterNumber }.missingChaptersCount()
            }

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                get() = scanlatorFilterActive || manga.chaptersFiltered() || translationFilter != TriState.DISABLED

            val isAnime: Boolean
                get() = source is eu.kanade.tachiyomi.animesource.AnimeSource

            val hasDownloadedChaptersToTranslate: Boolean
                get() = !manga.isLocal() && !isAnime && chapters.any { item ->
                    TranslationCandidatePolicy.canQueue(item.downloadState, item.translationState)
                }

            /**
             * Applies the view filters to the list of chapters obtained from the database.
             * @return an observable of the list of chapters filtered and sorted.
             */
            private fun List<ChapterList.Item>.applyFilters(manga: Manga): Sequence<ChapterList.Item> {
                val isLocalManga = manga.isLocal()
                val unreadFilter = manga.unreadFilter
                val downloadedFilter = manga.downloadedFilter
                val bookmarkedFilter = manga.bookmarkedFilter
                return asSequence()
                    .filter { (chapter) -> applyFilter(unreadFilter) { !chapter.read } }
                    .filter { (chapter) -> applyFilter(bookmarkedFilter) { chapter.bookmark } }
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded || isLocalManga } }
                    .filter { applyFilter(translationFilter) { it.translationState == Translation.State.TRANSLATED } }
                    .sortedWith { (chapter1), (chapter2) -> getChapterSort(manga).invoke(chapter1, chapter2) }
            }
        }
    }
}

@Immutable
sealed class ChapterList {
    @Immutable
    data class MissingCount(
        val id: String,
        val count: Int,
    ) : ChapterList()

    @Immutable
    data class Item(
        val chapter: Chapter,
        val downloadState: Download.State,
        val translationState: Translation.State = Translation.State.NOT_TRANSLATED,
        val translationProgress: eu.kanade.translation.model.TranslationProgress =
            eu.kanade.translation.model.TranslationProgress(),
        val downloadProgress: Int,
        val selected: Boolean = false,
    ) : ChapterList() {
        val id = chapter.id
        val isDownloaded = downloadState == Download.State.DOWNLOADED
    }
}
