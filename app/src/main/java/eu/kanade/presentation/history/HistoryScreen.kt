package eu.kanade.presentation.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import eu.kanade.domain.ui.MediaVisibility
import eu.kanade.domain.ui.rememberMediaVisibility
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.merge.model.ContentType
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import eu.kanade.core.util.insertSeparators
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.MediaFilterChips
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.history.components.HistoryItem
import eu.kanade.presentation.layout.LocalHomeBottomBarPadding
import eu.kanade.presentation.layout.LocalHomeBottomBarScrollConnection
import eu.kanade.presentation.layout.LocalOpenYokaiOverflow
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.ui.history.HistoryViewModel
import eu.kanade.tachiyomi.util.lang.toLocalDate
import tachiyomi.i18n.pref_clear_history
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.label_more
import tachiyomi.i18n.information_no_recent_manga
import tachiyomi.i18n.history
import kotlinx.datetime.LocalDate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun HistoryScreen(
    state: HistoryViewModel.State,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String?) -> Unit,
    onClickCover: (mangaId: Long) -> Unit,
    onClickResume: (mangaId: Long, chapterId: Long) -> Unit,
    onClickFavorite: (mangaId: Long) -> Unit,
    onDialogChange: (HistoryViewModel.Dialog?) -> Unit,
    navigateUp: (() -> Unit)? = null,
) {
    BackHandler(enabled = state.searchQuery != null) {
        onSearchQueryChange(null)
    }

    var selectedMediaFilter by rememberSaveable { mutableStateOf("ALL") }
    val sourceManager = remember { Injekt.get<SourceManager>() }
    val entryMediaTypeRepository = remember { Injekt.get<EntryMediaTypeRepository>() }
    val mediaVisibility by rememberMediaVisibility()

    val historyMangaIds = remember(state.list) {
        state.list
            ?.filterIsInstance<HistoryUiModel.Item>()
            ?.mapTo(HashSet()) { it.item.mangaId }
            ?: emptySet()
    }
    val entryMediaTypes by produceState<Map<Long, ContentType>>(initialValue = emptyMap(), historyMangaIds) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { entryMediaTypeRepository.all() }.getOrDefault(emptyMap())
        }
    }

    LaunchedEffect(mediaVisibility) {
        val coerced = mediaVisibility.coerceFilterKey(selectedMediaFilter)
        if (coerced != selectedMediaFilter) {
            selectedMediaFilter = coerced
        }
    }

    val filteredList = remember(state.list, selectedMediaFilter, mediaVisibility, entryMediaTypes) {
        val list = state.list ?: return@remember null
        val itemModels = list.filterIsInstance<HistoryUiModel.Item>()
        val visibleItems = itemModels.filter { model ->
            val mediaType = model.mediaKey ?: MediaVisibility.resolveContentTypeFilterKey(
                sourceId = model.item.coverData.sourceId,
                storedContentType = entryMediaTypes[model.item.mangaId],
                sourceManager = sourceManager,
            )
            mediaVisibility.isVisibleKey(mediaType) &&
                (selectedMediaFilter == "ALL" || mediaType == selectedMediaFilter)
        }
        visibleItems
            .insertSeparators { before, after ->
                val beforeDate = before?.item?.readAt?.time?.toLocalDate()
                val afterDate = after?.item?.readAt?.time?.toLocalDate()
                when {
                    beforeDate != afterDate && afterDate != null -> HistoryUiModel.Header(afterDate)
                    else -> null
                }
            }
    }

    val openYokaiOverflow = LocalOpenYokaiOverflow.current
    val homeBottomBarScroll = LocalHomeBottomBarScrollConnection.current
    val homeBottomBarPadding = LocalHomeBottomBarPadding.current
    Scaffold(
        modifier = if (homeBottomBarScroll != null) {
            Modifier.nestedScroll(homeBottomBarScroll)
        } else {
            Modifier
        },
        containerColor = if (LocalNoxBackgroundActive.current) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = { scrollBehavior ->
            SearchToolbar(
                titleContent = { AppBarTitle(stringResource(MR.strings.history)) },
                backgroundColor = if (LocalNoxBackgroundActive.current) Color.Transparent else null,
                searchQuery = state.searchQuery,
                onChangeSearchQuery = onSearchQueryChange,
                navigateUp = navigateUp,
                actions = {
                    val actionList = buildList {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.pref_clear_history),
                                icon = Icons.Outlined.DeleteSweep,
                                onClick = {
                                    onDialogChange(HistoryViewModel.Dialog.DeleteAll)
                                },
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
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            eu.kanade.presentation.components.NoxSnackbarHost(hostState = snackbarHostState)
        },
    ) { contentPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val bottomInset = if (homeBottomBarPadding > 0.dp) {
            maxOf(contentPadding.calculateBottomPadding(), homeBottomBarPadding) + 24.dp
        } else {
            24.dp
        }
        val listContentPadding = PaddingValues(bottom = bottomInset)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = contentPadding.calculateTopPadding(),
                    bottom = if (homeBottomBarPadding == 0.dp) contentPadding.calculateBottomPadding() else 0.dp,
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
        ) {
            MediaFilterChips(
                selectedMedia = selectedMediaFilter,
                onSelectMedia = { selectedMediaFilter = it },
                modifier = Modifier.fillMaxWidth(),
                visibility = mediaVisibility,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                filteredList.let {
                    if (it == null) {
                        LoadingScreen()
                    } else if (it.isEmpty()) {
                        val msg = if (!state.searchQuery.isNullOrEmpty() || selectedMediaFilter != "ALL") {
                            MR.strings.no_results_found
                        } else {
                            MR.strings.information_no_recent_manga
                        }
                        EmptyScreen(
                            stringRes = msg,
                        )
                    } else {
                        HistoryScreenContent(
                            history = it,
                            contentPadding = listContentPadding,
                            onClickCover = { history -> onClickCover(history.mangaId) },
                            onClickResume = { history -> onClickResume(history.mangaId, history.chapterId) },
                            onClickDelete = { item -> onDialogChange(HistoryViewModel.Dialog.Delete(item)) },
                            onClickFavorite = { history -> onClickFavorite(history.mangaId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryScreenContent(
    history: List<HistoryUiModel>,
    contentPadding: PaddingValues,
    onClickCover: (HistoryWithRelations) -> Unit,
    onClickResume: (HistoryWithRelations) -> Unit,
    onClickDelete: (HistoryWithRelations) -> Unit,
    onClickFavorite: (HistoryWithRelations) -> Unit,
) {
    FastScrollLazyColumn(
        contentPadding = contentPadding,
    ) {
        items(
            items = history,
            key = {
                when (it) {
                    is HistoryUiModel.Header -> "header-${it.date}"
                    is HistoryUiModel.Item -> "item-${it.item.id}"
                }
            },
            contentType = {
                when (it) {
                    is HistoryUiModel.Header -> "header"
                    is HistoryUiModel.Item -> "item"
                }
            },
        ) { item ->
            when (item) {
                is HistoryUiModel.Header -> {
                    ListGroupHeader(
                        modifier = Modifier.animateItem(),
                        text = relativeDateText(item.date),
                    )
                }
                is HistoryUiModel.Item -> {
                    val value = item.item
                    HistoryItem(
                        modifier = Modifier.animateItem(),
                        history = value,
                        progressBadge = item.progressBadge,
                        mediaKey = item.mediaKey,
                        onClickCover = { onClickCover(value) },
                        onClickResume = { onClickResume(value) },
                        onClickDelete = { onClickDelete(value) },
                        onClickFavorite = { onClickFavorite(value) },
                    )
                }
            }
        }
    }
}

sealed interface HistoryUiModel {
    data class Header(val date: LocalDate) : HistoryUiModel
    sealed interface ProgressBadge {
        data object Completed : ProgressBadge
        data class Watching(val timestamp: String) : ProgressBadge
        data class Reading(val page: Long) : ProgressBadge
        data object NotStarted : ProgressBadge
    }
    data class Item(
        val item: HistoryWithRelations,
        val progressBadge: ProgressBadge? = null,
        val mediaKey: String? = null,
    ) : HistoryUiModel
}

@PreviewLightDark
@Composable
internal fun HistoryScreenPreviews(
    @PreviewParameter(HistoryviewModelStateProvider::class)
    historyState: HistoryViewModel.State,
) {
    TachiyomiPreviewTheme {
        HistoryScreen(
            state = historyState,
            snackbarHostState = SnackbarHostState(),
            onSearchQueryChange = {},
            onClickCover = {},
            onClickResume = { _, _ -> run {} },
            onDialogChange = {},
            onClickFavorite = {},
        )
    }
}
