package eu.kanade.presentation.updates

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import eu.kanade.core.util.insertSeparators
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import eu.kanade.domain.ui.MediaVisibility
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.rememberMediaVisibility
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.merge.model.ContentType
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.MediaFilterChips
import eu.kanade.presentation.layout.LocalHomeBottomBarPadding
import eu.kanade.presentation.layout.LocalHomeBottomBarScrollConnection
import eu.kanade.presentation.layout.LocalOpenYokaiOverflow
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import eu.kanade.tachiyomi.ui.updates.UpdatesViewModel
import eu.kanade.tachiyomi.util.lang.toLocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_mark_as_read
import tachiyomi.i18n.action_select_all
import tachiyomi.i18n.action_select_inverse
import tachiyomi.i18n.action_update_library
import tachiyomi.i18n.action_view_upcoming
import tachiyomi.i18n.all
import tachiyomi.i18n.information_no_recent
import tachiyomi.i18n.label_more
import tachiyomi.i18n.label_recent_updates
import tachiyomi.i18n.no_results_found
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.active
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.seconds

@Composable
fun UpdateScreen(
    state: UpdatesViewModel.State,
    snackbarHostState: SnackbarHostState,
    lastUpdated: Long,
    onClickCover: (UpdatesItem) -> Unit,
    onSelectAll: (Boolean, Set<Long>?) -> Unit,
    onInvertSelection: (Set<Long>?) -> Unit,
    onCalendarClicked: () -> Unit,
    onUpdateLibrary: () -> Boolean,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onMultiBookmarkClicked: (List<UpdatesItem>, bookmark: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<UpdatesItem>, read: Boolean) -> Unit,
    onMultiDeleteClicked: (List<UpdatesItem>) -> Unit,
    onUpdateSelected: (UpdatesItem, Boolean, Boolean) -> Unit,
    onOpenChapter: (UpdatesItem) -> Unit,
    onFilterClicked: () -> Unit,
    hasActiveFilters: Boolean,
) {
    BackHandler(enabled = state.selectionMode) {
        onSelectAll(false, null)
    }

    var selectedMediaFilter by rememberSaveable { mutableStateOf("ALL") }
    var selectedSourceId by rememberSaveable { mutableStateOf<Long?>(null) }
    val sourceManager = remember { Injekt.get<SourceManager>() }
    val entryMediaTypeRepository = remember { Injekt.get<EntryMediaTypeRepository>() }
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val mediaVisibility by rememberMediaVisibility(uiPreferences)
    val groupUpdatesByTitle by uiPreferences.groupUpdatesByTitle.collectAsState()
    var expandedGroupKeys by rememberSaveable { mutableStateOf(setOf<String>()) }

    val updateMangaIds = remember(state.items) { state.items.mapTo(HashSet()) { it.update.mangaId } }
    val entryMediaTypes by produceState<Map<Long, ContentType>>(initialValue = emptyMap(), updateMangaIds) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { entryMediaTypeRepository.all() }.getOrDefault(emptyMap())
        }
    }

    // Coerce selected media filter immediately if the active category gets hidden.
    LaunchedEffect(mediaVisibility) {
        val coerced = mediaVisibility.coerceFilterKey(selectedMediaFilter)
        if (coerced != selectedMediaFilter) {
            selectedMediaFilter = coerced
            selectedSourceId = null
        }
    }

    // Single source of truth: exclude all items belonging to hidden categories before computing
    // day groups, unread badge counts, Mark-All-Read actions, and source filter chips.
    val visibilityFilteredItems = remember(state.items, mediaVisibility, entryMediaTypes) {
        state.items.filter { item ->
            val key = MediaVisibility.resolveContentTypeFilterKey(
                sourceId = item.update.sourceId,
                storedContentType = entryMediaTypes[item.update.mangaId],
                sourceManager = sourceManager,
            )
            mediaVisibility.isVisibleKey(key)
        }
    }

    LaunchedEffect(visibilityFilteredItems, selectedSourceId) {
        if (selectedSourceId != null && visibilityFilteredItems.none { it.update.sourceId == selectedSourceId }) {
            selectedSourceId = null
        }
    }

    val mediaFilteredItems = remember(visibilityFilteredItems, selectedMediaFilter, entryMediaTypes) {
        if (selectedMediaFilter == "ALL") {
            visibilityFilteredItems
        } else {
            visibilityFilteredItems.filter { item ->
                val mediaType = MediaVisibility.resolveContentTypeFilterKey(
                    sourceId = item.update.sourceId,
                    storedContentType = entryMediaTypes[item.update.mangaId],
                    sourceManager = sourceManager,
                )
                mediaType == selectedMediaFilter
            }
        }
    }

    val preparedDayGroups = remember(
        mediaFilteredItems,
        selectedSourceId,
        groupUpdatesByTitle,
    ) {
        val filtered = mediaFilteredItems.filter { selectedSourceId == null || it.update.sourceId == selectedSourceId }

        val itemsByDate = filtered.groupBy { it.update.dateFetch.toLocalDate() }
        itemsByDate.map { (date, dateItems) ->
            val itemsByManga = dateItems.groupBy { it.update.mangaId }
                .map { (mangaId, rawMangaItems) ->
                    "${date}_$mangaId" to sortSameDayMangaChapters(rawMangaItems)
                }
            Triple(date, "${date}_header", itemsByManga)
        }
    }

    val displayedUpdates = remember(preparedDayGroups) {
        preparedDayGroups.flatMap { (_, _, mangaGroups) ->
            mangaGroups.flatMap { it.second }
        }
    }
    val displayedChapterIds = remember(displayedUpdates) {
        displayedUpdates.mapTo(HashSet()) { it.update.chapterId }
    }

    val filteredUiModels = remember(preparedDayGroups, groupUpdatesByTitle, expandedGroupKeys) {
        val result = ArrayList<UpdatesUiModel>(preparedDayGroups.size * 4)
        for ((date, _, mangaGroups) in preparedDayGroups) {
            result.add(UpdatesUiModel.Header(date))
            for ((groupKey, mangaItems) in mangaGroups) {
                if (!groupUpdatesByTitle) {
                    for (chapterItem in mangaItems) {
                        result.add(UpdatesUiModel.Item(chapterItem))
                    }
                } else if (mangaItems.size == 1) {
                    result.add(UpdatesUiModel.Item(mangaItems.first(), isGroupedChild = false))
                } else {
                    val isExpanded = expandedGroupKeys.contains(groupKey)
                    result.add(
                        UpdatesUiModel.GroupHeader(
                            date = date,
                            groupKey = groupKey,
                            firstItem = mangaItems.first(),
                            items = mangaItems,
                            isExpanded = isExpanded,
                        ),
                    )
                    if (isExpanded) {
                        for (chapterItem in mangaItems) {
                            result.add(
                                UpdatesUiModel.Item(
                                    item = chapterItem,
                                    isGroupedChild = true,
                                ),
                            )
                        }
                    }
                }
            }
        }
        result
    }

    val homeBottomBarScroll = LocalHomeBottomBarScrollConnection.current
    val homeBottomBarPadding = LocalHomeBottomBarPadding.current
    Scaffold(
        modifier = if (homeBottomBarScroll != null) {
            Modifier.nestedScroll(homeBottomBarScroll)
        } else {
            Modifier
        },
        containerColor = if (LocalNoxBackgroundActive.current) {
            androidx.compose.ui.graphics.Color.Transparent
        } else {
            MaterialTheme.colorScheme.background
        },
        topBar = { scrollBehavior ->
            val unreadCount = displayedUpdates.count { !it.update.read }
            UpdatesAppBar(
                unreadCount = unreadCount,
                onMarkAllRead = {
                    onMultiMarkAsReadClicked(displayedUpdates.filter { !it.update.read }, true)
                },
                onCalendarClicked = { onCalendarClicked() },
                onUpdateLibrary = { onUpdateLibrary() },
                onFilterClicked = { onFilterClicked() },
                hasFilters = hasActiveFilters,
                actionModeCounter = state.selected.size,
                onSelectAll = { onSelectAll(true, displayedChapterIds) },
                onInvertSelection = { onInvertSelection(displayedChapterIds) },
                onCancelActionMode = { onSelectAll(false, null) },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            androidx.compose.runtime.LaunchedEffect(state.selectionMode) {
                eu.kanade.tachiyomi.ui.home.HomeScreen.setSelectionModeActive(state.selectionMode)
            }
            androidx.compose.runtime.DisposableEffect(Unit) {
                onDispose { eu.kanade.tachiyomi.ui.home.HomeScreen.setSelectionModeActive(false) }
            }
            Column {
                if (state.selectionMode) {
                    val liveProgress by eu.kanade.tachiyomi.data.GlobalProgressBus.state.collectAsState()
                    eu.kanade.presentation.components.GlobalProgressBanner(
                        stateProvider = { liveProgress },
                        compact = true,
                    )
                }
                UpdatesBottomBar(
                    selected = state.selected,
                    onDownloadChapter = onDownloadChapter,
                    onMultiBookmarkClicked = onMultiBookmarkClicked,
                    onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                    onMultiDeleteClicked = onMultiDeleteClicked,
                )
            }
        },
        snackbarHost = {
            eu.kanade.presentation.components.NoxSnackbarHost(
                hostState = snackbarHostState,
                applyHomeBottomBarPadding = !state.selectionMode,
            )
        },
    ) { contentPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val listContentPadding = PaddingValues(
            bottom = if (state.selectionMode) {
                contentPadding.calculateBottomPadding()
            } else {
                maxOf(contentPadding.calculateBottomPadding(), homeBottomBarPadding) + 24.dp
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = contentPadding.calculateTopPadding(),
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
        ) {
            if (state.selected.isEmpty()) {
                MediaFilterChips(
                    selectedMedia = selectedMediaFilter,
                    onSelectMedia = {
                        selectedMediaFilter = it
                        selectedSourceId = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    visibility = mediaVisibility,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when {
                    state.isLoading -> UpdatesSkeleton(listContentPadding)
                    visibilityFilteredItems.isEmpty() -> EmptyScreen(
                        stringRes = MR.strings.information_no_recent,
                        modifier = Modifier.padding(listContentPadding),
                        actions = listOf(
                            EmptyScreenAction(
                                stringRes = MR.strings.action_update_library,
                                icon = Icons.Outlined.Refresh,
                                onClick = { onUpdateLibrary() },
                            ),
                        ),
                    )
                    filteredUiModels.isEmpty() -> EmptyScreen(
                        stringRes = MR.strings.no_results_found,
                        modifier = Modifier.padding(listContentPadding),
                    )
                    else -> {
                        val scope = rememberCoroutineScope()
                        var isRefreshing by remember { mutableStateOf(false) }
                        val sourceOptions = remember(mediaFilteredItems) {
                            mediaFilteredItems.map { it.update.sourceId }.distinct().map { id ->
                                id to runCatching { sourceManager.getOrStub(id).name }.getOrDefault("#$id")
                            }.sortedBy { it.second.lowercase() }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            if (sourceOptions.size > 1 && state.selected.isEmpty()) {
                                UpdatesSourceFilter(
                                    options = sourceOptions,
                                    selectedSourceId = selectedSourceId,
                                    onSelect = { selectedSourceId = it },
                                )
                            }

                            PullRefresh(
                                refreshing = isRefreshing,
                                onRefresh = {
                                    val started = onUpdateLibrary()
                                    if (!started) return@PullRefresh
                                    scope.launch {
                                        // Fake refresh status but hide it after a second as it's a long running task
                                        isRefreshing = true
                                        delay(1.seconds)
                                        isRefreshing = false
                                    }
                                },
                                enabled = !state.selectionMode,
                                indicatorPadding = listContentPadding,
                            ) {
                                FastScrollLazyColumn(
                                    contentPadding = listContentPadding,
                                ) {
                                    updatesSummaryItem(
                                        lastUpdated = lastUpdated,
                                        chapterCount = displayedUpdates.size,
                                        seriesCount = displayedUpdates.map { it.update.mangaId }.distinct().size,
                                        onUpdate = { onUpdateLibrary() },
                                    )

                                    updatesUiItems(
                                        uiModels = filteredUiModels,
                                        selectionMode = state.selectionMode,
                                        entryMediaTypes = entryMediaTypes,
                                        onUpdateSelected = onUpdateSelected,
                                        onClickCover = onClickCover,
                                        onClickUpdate = onOpenChapter,
                                        onDownloadChapter = onDownloadChapter,
                                        onDeleteChapter = onMultiDeleteClicked,
                                        onToggleRead = { item ->
                                            onMultiMarkAsReadClicked(listOf(item), !item.update.read)
                                        },
                                        onToggleGroupRead = { groupItems ->
                                            val markRead = groupItems.any { !it.update.read }
                                            onMultiMarkAsReadClicked(groupItems, markRead)
                                        },
                                        onToggleExpand = { groupKey ->
                                            expandedGroupKeys = if (expandedGroupKeys.contains(groupKey)) {
                                                expandedGroupKeys - groupKey
                                            } else {
                                                expandedGroupKeys + groupKey
                                            }
                                        },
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

@Composable
private fun UpdatesSourceFilter(
    options: List<Pair<Long, String>>,
    selectedSourceId: Long?,
    onSelect: (Long?) -> Unit,
) {
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        FilterChip(
            selected = selectedSourceId == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(MR.strings.all)) },
        )
        options.forEach { (id, name) ->
            FilterChip(
                selected = selectedSourceId == id,
                onClick = { onSelect(if (selectedSourceId == id) null else id) },
                label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun UpdatesSkeleton(contentPadding: androidx.compose.foundation.layout.PaddingValues) {
    androidx.compose.foundation.lazy.LazyColumn(contentPadding = contentPadding) {
        items(8) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .width(180.dp)
                            .height(12.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                    Box(
                        modifier = Modifier
                            .width(120.dp)
                            .height(10.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdatesAppBar(
    unreadCount: Int = 0,
    onMarkAllRead: (() -> Unit)? = null,
    onCalendarClicked: () -> Unit,
    onUpdateLibrary: () -> Unit,
    onFilterClicked: () -> Unit,
    hasFilters: Boolean,
    // For action mode
    actionModeCounter: Int,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onCancelActionMode: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
) {
    val bgActive = LocalNoxBackgroundActive.current
    val openYokaiOverflow = LocalOpenYokaiOverflow.current
    AppBar(
        modifier = modifier,
        title = stringResource(MR.strings.label_recent_updates),
        backgroundColor = if (bgActive &&
            actionModeCounter == 0
        ) {
            androidx.compose.ui.graphics.Color.Transparent
        } else {
            null
        },
        actions = {
            val actionList = buildList {
                if (unreadCount > 0 && onMarkAllRead != null) {
                    add(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_mark_as_read),
                            icon = Icons.Outlined.DoneAll,
                            onClick = onMarkAllRead,
                        ),
                    )
                }
                add(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_filter),
                        icon = Icons.Outlined.FilterList,
                        iconTint = if (hasFilters) MaterialTheme.colorScheme.active else LocalContentColor.current,
                        onClick = onFilterClicked,
                    ),
                )
                add(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_view_upcoming),
                        icon = Icons.Outlined.CalendarMonth,
                        onClick = onCalendarClicked,
                    ),
                )
                add(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_update_library),
                        icon = Icons.Outlined.Refresh,
                        onClick = onUpdateLibrary,
                    ),
                )
                if (openYokaiOverflow != null) {
                    add(
                        AppBar.Action(
                            title = stringResource(MR.strings.label_more),
                            icon = Icons.Outlined.MoreVert,
                            onClick = openYokaiOverflow,
                        ),
                    )
                }
            }
            AppBarActions(actionList)
        },
        actionModeCounter = actionModeCounter,
        onCancelActionMode = onCancelActionMode,
        actionModeActions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = Icons.Outlined.SelectAll,
                        onClick = onSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = Icons.Outlined.FlipToBack,
                        onClick = onInvertSelection,
                    ),
                ),
            )
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun UpdatesBottomBar(
    selected: List<UpdatesItem>,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onMultiBookmarkClicked: (List<UpdatesItem>, bookmark: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<UpdatesItem>, read: Boolean) -> Unit,
    onMultiDeleteClicked: (List<UpdatesItem>) -> Unit,
) {
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected, true)
        }.takeIf { selected.fastAny { !it.update.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected, false)
        }.takeIf { selected.fastAll { it.update.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected, true)
        }.takeIf { selected.fastAny { !it.update.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected, false)
        }.takeIf { selected.fastAny { it.update.read || it.update.lastPageRead > 0L } },
        onDownloadClicked = {
            onDownloadChapter(selected, ChapterDownloadAction.START)
        }.takeIf {
            selected.fastAny { it.downloadStateProvider() != Download.State.DOWNLOADED }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected)
        }.takeIf { selected.fastAny { it.downloadStateProvider() == Download.State.DOWNLOADED } },
    )
}

sealed interface UpdatesUiModel {
    data class Header(val date: LocalDate) : UpdatesUiModel
    data class GroupHeader(
        val date: LocalDate,
        val groupKey: String,
        val firstItem: UpdatesItem,
        val items: List<UpdatesItem>,
        val isExpanded: Boolean,
    ) : UpdatesUiModel
    data class Item(
        val item: UpdatesItem,
        val isGroupedChild: Boolean = false,
    ) : UpdatesUiModel
}

private val EXPLICIT_CHAPTER_NUMBER_REGEX =
    Regex("(?i)(?:ch(?:ap(?:ter)?)?|cap(?:[ií]tulo)?|ep(?:is[oó]dio)?)\\.?\\s*(\\d+(?:\\.\\d+)?)")
private val CHAPTER_NUMBER_REGEX = Regex("\\d+(?:\\.\\d+)?")

private fun sortSameDayMangaChapters(items: List<UpdatesItem>): List<UpdatesItem> {
    if (items.size <= 1) return items
    return items.sortedWith(
        Comparator { a, b ->
            val numA = EXPLICIT_CHAPTER_NUMBER_REGEX.find(a.update.chapterName)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?: CHAPTER_NUMBER_REGEX.findAll(a.update.chapterName).lastOrNull()?.value?.toDoubleOrNull()
            val numB = EXPLICIT_CHAPTER_NUMBER_REGEX.find(b.update.chapterName)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?: CHAPTER_NUMBER_REGEX.findAll(b.update.chapterName).lastOrNull()?.value?.toDoubleOrNull()
            when {
                numA != null && numB != null && numA != numB -> numA.compareTo(numB)
                numA != null && numB == null -> -1
                numA == null && numB != null -> 1
                else -> {
                    val nameCmp = a.update.chapterName.compareTo(b.update.chapterName, ignoreCase = true)
                    if (nameCmp != 0) nameCmp else a.update.chapterId.compareTo(b.update.chapterId)
                }
            }
        },
    )
}
