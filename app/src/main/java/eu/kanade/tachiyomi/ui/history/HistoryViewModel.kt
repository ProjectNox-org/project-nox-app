package eu.kanade.tachiyomi.ui.history

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.presentation.history.HistoryUiModel
import eu.kanade.tachiyomi.util.lang.toLocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class HistoryViewModel(
    private val addTracks: AddTracks = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getChaptersByMangaId: tachiyomi.domain.chapter.interactor.GetChaptersByMangaId = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val removeHistory: RemoveHistory = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val entryMediaTypeRepository: tachiyomi.domain.manga.repository.EntryMediaTypeRepository = Injekt.get(),
    private val mangaMergeManager: eu.kanade.domain.manga.MangaMergeManager = Injekt.get(),
    private val mergedChapterProvider: eu.kanade.domain.manga.MergedChapterProvider = Injekt.get(),
) : StateViewModel<HistoryViewModel.State>(State()) {

    private val _events: Channel<Event> = Channel(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            state.map { it.searchQuery }
                .distinctUntilChanged()
                .flatMapLatest { query ->
                    getHistory.subscribe(query ?: "")
                        .distinctUntilChanged()
                        .catch { error ->
                            logcat(LogPriority.ERROR, error)
                            _events.send(Event.InternalError)
                        }
                        .map { items ->
                            val chaptersCache = HashMap<Long, Map<Long, Chapter>>()
                            val mangaCache = HashMap<Long, Manga?>()
                            val storedTypes = runCatching { entryMediaTypeRepository.all() }.getOrDefault(emptyMap())
                            val badgesByChapterId = buildMap<Long, HistoryUiModel.ProgressBadge>(items.size) {
                                for (entry in items) {
                                    val chMap = chaptersCache.getOrPut(entry.mangaId) {
                                        runCatching {
                                            getChaptersByMangaId.await(entry.mangaId).associateBy { it.id }
                                        }.getOrDefault(emptyMap())
                                    }
                                    val ch = chMap[entry.chapterId] ?: continue
                                    val manga = mangaCache.getOrPut(entry.mangaId) {
                                        runCatching { getManga.await(entry.mangaId) }.getOrNull()
                                    }
                                    val srcId = manga?.source ?: entry.coverData.sourceId
                                    val mediaKey = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                                        sourceId = srcId,
                                        storedContentType = storedTypes[entry.mangaId],
                                        sourceManager = sourceManager,
                                    )
                                    val isVideoEntry = mediaKey == "ANIME" || mediaKey == "STREAMING" ||
                                        (ch.lastPageRead >= 1000L && (
                                            ch.name.startsWith("Ep", ignoreCase = true) ||
                                                ch.name.contains("Episódio", ignoreCase = true) ||
                                                ch.name.contains("Episode", ignoreCase = true)
                                            ))
                                    val badge = when {
                                        ch.read -> HistoryUiModel.ProgressBadge.Completed
                                        ch.lastPageRead > 0L && isVideoEntry -> {
                                            val totalSec = (ch.lastPageRead / 1000L).coerceAtLeast(1L)
                                            val hrs = totalSec / 3600L
                                            val mins = (totalSec % 3600L) / 60L
                                            val secs = totalSec % 60L
                                            val formatted = if (hrs > 0L) {
                                                "%d:%02d:%02d".format(hrs, mins, secs)
                                            } else {
                                                "%02d:%02d".format(mins, secs)
                                            }
                                            HistoryUiModel.ProgressBadge.Watching(formatted)
                                        }
                                        ch.lastPageRead > 0L -> HistoryUiModel.ProgressBadge.Reading(ch.lastPageRead + 1L)
                                        else -> HistoryUiModel.ProgressBadge.NotStarted
                                    }
                                    put(entry.chapterId, badge)
                                }
                            }
                            items.toHistoryUiModels(badgesByChapterId, storedTypes)
                        }
                        .flowOn(Dispatchers.IO)
                }
                .collect { newList -> mutableState.update { it.copy(list = newList) } }
        }
    }

    private fun List<HistoryWithRelations>.toHistoryUiModels(
        progressBadges: Map<Long, HistoryUiModel.ProgressBadge> = emptyMap(),
        storedTypes: Map<Long, tachiyomi.domain.merge.model.ContentType> = emptyMap(),
    ): List<HistoryUiModel> {
        return map {
            HistoryUiModel.Item(
                item = it,
                progressBadge = progressBadges[it.chapterId],
                mediaKey = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                    sourceId = it.coverData.sourceId,
                    storedContentType = storedTypes[it.mangaId],
                    sourceManager = sourceManager,
                ),
            )
        }
            .insertSeparators { before, after ->
                val beforeDate = before?.item?.readAt?.time?.toLocalDate()
                val afterDate = after?.item?.readAt?.time?.toLocalDate()
                when {
                    beforeDate != afterDate && afterDate != null -> HistoryUiModel.Header(afterDate)
                    // Return null to avoid adding a separator between two items.
                    else -> null
                }
            }
    }

    suspend fun getNextChapter(): Chapter? {
        return withIOContext {
            val uiPrefs = Injekt.get<eu.kanade.domain.ui.UiPreferences>()
            val entryRepo = Injekt.get<tachiyomi.domain.manga.repository.EntryMediaTypeRepository>()
            val visibility = eu.kanade.domain.ui.MediaVisibility.fromHiddenFlags(
                hideMangas = uiPrefs.hideMangas.get(),
                hideAnimes = uiPrefs.hideAnimes.get(),
                hideNovels = uiPrefs.hideNovels.get(),
                hideStreaming = uiPrefs.hideStreaming.get(),
            )
            getNextChapters.await(onlyUnread = false).firstOrNull { ch ->
                val manga = runCatching { getManga.await(ch.mangaId) }.getOrNull() ?: return@firstOrNull false
                val stored = runCatching { entryRepo.get(manga.id) }.getOrNull()
                val key = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                    sourceId = manga.source,
                    storedContentType = stored,
                    sourceManager = sourceManager,
                )
                visibility.isVisibleKey(key)
            }
        }
    }

    fun getNextChapterForManga(mangaId: Long, chapterId: Long) {
        viewModelScope.launchIO {
            val manga = getManga.await(mangaId)
            if (manga != null && libraryPreferences.seriesMergingEnabled.get() &&
                mangaMergeManager.groupIdOf(mangaId) != null
            ) {
                val group = mergedChapterProvider.load(manga)
                if (group.isMerged && group.chapters.isNotEmpty()) {
                    val ordered = group.chapters
                    val target = if (chapterId != -1L) {
                        val currentUnit = group.stitch.firstOrNull { it.chapterId == chapterId }?.unit
                        val currIdx = ordered.indexOfFirst { ch ->
                            ch.id == chapterId ||
                                (
                                    currentUnit != null &&
                                        group.stitch.any { it.chapterId == ch.id && it.unit == currentUnit }
                                    )
                        }
                        if (currIdx >= 0) {
                            val current = ordered[currIdx]
                            if (!current.read) {
                                current
                            } else {
                                ordered.drop(currIdx + 1).firstOrNull { !it.read } ?: ordered.getOrNull(currIdx + 1)
                            }
                        } else {
                            ordered.firstOrNull { !it.read }
                        }
                    } else {
                        ordered.firstOrNull { !it.read }
                    }
                    if (target != null) {
                        sendNextChapterEvent(listOf(target))
                        return@launchIO
                    }
                }
            }
            sendNextChapterEvent(getNextChapters.await(mangaId, chapterId, onlyUnread = false))
        }
    }

    private suspend fun sendNextChapterEvent(chapters: List<Chapter>) {
        val chapter = chapters.firstOrNull()
        _events.send(Event.OpenChapter(chapter))
    }

    fun removeFromHistory(history: HistoryWithRelations) {
        viewModelScope.launchIO {
            removeHistory.await(history)
        }
    }

    fun removeAllFromHistory(mangaId: Long) {
        viewModelScope.launchIO {
            removeHistory.await(mangaId)
        }
    }

    fun removeAllHistory() {
        viewModelScope.launchIO {
            val result = removeHistory.awaitAll()
            if (!result) return@launchIO
            runCatching {
                Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().clearHistoryRemote(null)
            }
            _events.send(Event.HistoryCleared)
        }
    }

    fun updateSearchQuery(query: String?) {
        mutableState.update { it.copy(searchQuery = query) }
    }

    fun setDialog(dialog: Dialog?) {
        mutableState.update { it.copy(dialog = dialog) }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(manga: Manga? = null): List<Category> {
        val storedTypes = if (manga != null) {
            runCatching { entryMediaTypeRepository.all() }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        return getCategories.await()
            .filterNot { it.isSystemCategory }
            .filter { category ->
                if (manga == null) return@filter true
                val mediaKey = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                    sourceId = manga.source,
                    storedContentType = storedTypes[manga.id],
                    sourceManager = sourceManager,
                )
                val type = category.mediaType
                when (mediaKey) {
                    "ANIME" -> type == tachiyomi.domain.category.model.Category.MediaType.ANIME
                    "STREAMING" -> type == tachiyomi.domain.category.model.Category.MediaType.STREAMING
                    "NOVEL" -> type == tachiyomi.domain.category.model.Category.MediaType.NOVEL
                    else -> type == tachiyomi.domain.category.model.Category.MediaType.MANGA
                }
            }
    }

    private fun moveMangaToCategory(mangaId: Long, categories: Category?) {
        val categoryIds = listOfNotNull(categories).map { it.id }
        moveMangaToCategory(mangaId, categoryIds)
    }

    private fun moveMangaToCategory(mangaId: Long, categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(manga.id, categories)
        if (manga.favorite) return

        viewModelScope.launchIO {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun addFavorite(mangaId: Long) {
        viewModelScope.launchIO {
            val manga = getManga.await(mangaId) ?: return@launchIO

            val duplicates = getDuplicateLibraryManga(manga)
            if (duplicates.isNotEmpty()) {
                mutableState.update { it.copy(dialog = Dialog.DuplicateManga(manga, duplicates)) }
                return@launchIO
            }

            addFavorite(manga)
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launchIO {
            // Move to default category if applicable
            val categories = getCategories(manga)
            val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
            val defaultCategory = categories.find { it.id == defaultCategoryId }

            when {
                // Default category set
                defaultCategory != null -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launchIO
                    moveMangaToCategory(manga.id, defaultCategory)
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0L || categories.isEmpty() -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launchIO
                    moveMangaToCategory(manga.id, null)
                }

                // Choose a category
                else -> showChangeCategoryDialog(manga)
            }

            // Sync with tracking services if applicable
            addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source))
        }
    }

    fun showMigrateDialog(target: Manga, current: Manga) {
        mutableState.update { currentState ->
            currentState.copy(dialog = Dialog.Migrate(target = target, current = current))
        }
    }

    fun showChangeCategoryDialog(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories(manga)
            val selection = getMangaCategoryIds(manga)
            mutableState.update { currentState ->
                currentState.copy(
                    dialog = Dialog.ChangeCategory(
                        manga = manga,
                        initialSelection = categories.mapAsCheckboxState { it.id in selection },
                    ),
                )
            }
        }
    }

    @Immutable
    data class State(
        val searchQuery: String? = null,
        val list: List<HistoryUiModel>? = null,
        val dialog: Dialog? = null,
    )

    sealed interface Dialog {
        data object DeleteAll : Dialog
        data class Delete(val history: HistoryWithRelations) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    sealed interface Event {
        data class OpenChapter(val chapter: Chapter?) : Event
        data object InternalError : Event
        data object HistoryCleared : Event
    }
}
