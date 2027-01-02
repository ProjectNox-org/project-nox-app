package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.ach_cat_streaming
import tachiyomi.i18n.all
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.i18n.information_no_entries_found
import tachiyomi.i18n.label_default
import tachiyomi.i18n.label_library
import tachiyomi.i18n.no_next_chapter
import tachiyomi.i18n.update_already_running
import tachiyomi.i18n.updating_category
import tachiyomi.i18n.updating_library
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data object LibraryTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_library_enter)
            return TabOptions(
                index = 0u,
                title = stringResource(MR.strings.label_library),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val isTabActive = LocalTabNavigator.current.current.key == key
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current

        val uiPreferences = remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val hideMangas by uiPreferences.hideMangas.collectAsState()
        val hideAnimes by uiPreferences.hideAnimes.collectAsState()
        val hideNovels by uiPreferences.hideNovels.collectAsState()
        val hideStreaming by uiPreferences.hideStreaming.collectAsState()
        val visibleMediaList = remember(hideMangas, hideAnimes, hideNovels, hideStreaming) {
            buildList {
                if (!hideMangas) add("Manga")
                if (!hideAnimes) add("Anime")
                if (!hideNovels) add("Novel")
                if (!hideStreaming) add("Streaming")
            }.ifEmpty { listOf("Manga") }
        }
        val rawSelectedMedia by uiPreferences.lastUsedLibraryMedia.collectAsState()
        val selectedMedia = if (rawSelectedMedia in visibleMediaList) rawSelectedMedia else visibleMediaList.first()
        LaunchedEffect(visibleMediaList, rawSelectedMedia) {
            if (rawSelectedMedia !in visibleMediaList) {
                uiPreferences.lastUsedLibraryMedia.set(visibleMediaList.first())
            }
        }
        val seriesMergingEnabled by libraryPreferences.seriesMergingEnabled.collectAsState()

        val viewModel = viewModel<LibraryViewModel>()
        val settingsViewModel = viewModel<LibrarySettingsViewModel>()
        val state by viewModel.state.collectAsState()

        val snackbarHostState = remember { SnackbarHostState() }

        val isMediaSelectorVisibleState = rememberSaveable { mutableStateOf(true) }

        LaunchedEffect(state.coercedActiveCategoryIndex) {
            isMediaSelectorVisibleState.value = true
        }

        LaunchedEffect(isTabActive, selectedMedia) {
            if (!isTabActive) return@LaunchedEffect
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching {
                    val screen = when (selectedMedia) {
                        "Anime", "Streaming" -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.LIBRARY_ANIME
                        "Novel" -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.LIBRARY_NOVEL
                        else -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.LIBRARY_MANGA
                    }
                    val isIncognito = Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
                    eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
                        .updateAppNavigationIfEnabled(screen, isIncognito = isIncognito)
                }
            }
        }

        val homeBottomBarScroll = eu.kanade.presentation.layout.LocalHomeBottomBarScrollConnection.current
        val nestedScrollConnection = remember(homeBottomBarScroll) {
            var scrollAccum = 0f
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    val delta = available.y
                    if (delta != 0f) {
                        scrollAccum = if ((scrollAccum > 0f && delta < 0f) || (scrollAccum < 0f && delta > 0f)) {
                            delta
                        } else {
                            scrollAccum + delta
                        }
                        if (scrollAccum <= -48f) {
                            if (isMediaSelectorVisibleState.value) isMediaSelectorVisibleState.value = false
                            scrollAccum = 0f
                        } else if (scrollAccum >= 48f) {
                            if (!isMediaSelectorVisibleState.value) isMediaSelectorVisibleState.value = true
                            scrollAccum = 0f
                        }
                    }
                    homeBottomBarScroll?.onPreScroll(available, source)
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    homeBottomBarScroll?.onPostScroll(consumed, available, source)
                    return Offset.Zero
                }
            }
        }

        val onClickRefresh: (Category?) -> Boolean = { category ->
            val started = LibraryUpdateJob.startNow(context, category, selectedMedia)
            scope.launch {
                val msgRes = when {
                    !started -> MR.strings.update_already_running
                    category != null -> MR.strings.updating_category
                    else -> MR.strings.updating_library
                }
                snackbarHostState.showSnackbar(context.stringResource(msgRes))
            }
            started
        }

        Scaffold(
            modifier = Modifier.nestedScroll(nestedScrollConnection),
            containerColor = if (LocalNoxBackgroundActive.current) {
                Color.Transparent
            } else {
                MaterialTheme.colorScheme.background
            },
            topBar = { scrollBehavior ->
                val defaultTitle = when (selectedMedia) {
                    "All" -> stringResource(MR.strings.all)
                    "Anime" -> stringResource(MR.strings.browse_media_anime)
                    "Novel" -> stringResource(MR.strings.browse_media_novel)
                    "Streaming" -> stringResource(MR.strings.ach_cat_streaming)
                    else -> stringResource(MR.strings.browse_media_manga)
                }
                val title = state.getToolbarTitle(
                    defaultTitle = defaultTitle,
                    defaultCategoryTitle = stringResource(MR.strings.label_default),
                    page = state.coercedActiveCategoryIndex,
                )
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    selectedMedia = selectedMedia,
                    onSelectMedia = { uiPreferences.lastUsedLibraryMedia.set(it) },
                    onClickUnselectAll = viewModel::clearSelection,
                    onClickSelectAll = viewModel::selectAll,
                    onClickInvertSelection = viewModel::invertSelection,
                    onClickFilter = viewModel::showSettingsDialog,
                    onClickRefresh = { onClickRefresh(state.activeCategory) },
                    onClickGlobalUpdate = { onClickRefresh(null) },
                    onClickOpenRandomManga = {
                        scope.launch {
                            val randomItem = viewModel.getRandomLibraryItemForCurrentCategory()
                            if (randomItem != null) {
                                navigator.push(MangaScreen(randomItem.libraryManga.manga.id))
                            } else {
                                snackbarHostState.showSnackbar(
                                    context.stringResource(MR.strings.information_no_entries_found),
                                )
                            }
                        }
                    },
                    onClickOpenDuplicates = {
                        navigator.push(eu.kanade.tachiyomi.ui.library.duplicates.GlobalDuplicatesScreen())
                    },
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = viewModel::search,
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { !state.showEffectiveCategoryTabs },
                    isMediaSelectorVisible = true,
                )
            },
            bottomBar = {
                androidx.compose.runtime.LaunchedEffect(state.selectionMode) {
                    eu.kanade.tachiyomi.ui.home.HomeScreen.setSelectionModeActive(state.selectionMode)
                }
                androidx.compose.runtime.DisposableEffect(Unit) {
                    onDispose { eu.kanade.tachiyomi.ui.home.HomeScreen.setSelectionModeActive(false) }
                }
                androidx.compose.foundation.layout.Column {
                    if (state.selectionMode) {
                        // Adapted from Animetail #820 (Apache-2.0): scope progress reads to the banner lambda.
                        val liveProgress by eu.kanade.tachiyomi.data.GlobalProgressBus.state.collectAsState()
                        eu.kanade.presentation.components.GlobalProgressBanner(
                            stateProvider = { liveProgress },
                            compact = true,
                        )
                    }
                    LibraryBottomActionMenu(
                        visible = state.selectionMode,
                        onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                        onMarkAsReadClicked = { viewModel.markReadSelection(true) },
                        onMarkAsUnreadClicked = { viewModel.markReadSelection(false) },
                        onDownloadClicked = viewModel::performDownloadAction
                            .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                        onDeleteClicked = viewModel::openDeleteMangaDialog,
                        onMigrateClicked = {
                            val selection = state.selection
                            viewModel.clearSelection()
                            navigator.push(MigrationConfigScreen(selection))
                        },
                        onMergeClicked = viewModel::mergeSelection
                            .takeIf { seriesMergingEnabled && state.canMergeSelection },
                        onUnmergeClicked = viewModel::unmergeSelection
                            .takeIf { seriesMergingEnabled && state.selectionContainsMerged },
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
            when {
                state.isLoading -> {
                    LoadingScreen(Modifier.padding(contentPadding))
                }

                else -> {
                    LibraryContent(
                        categories = state.displayedCategories,
                        searchQuery = state.searchQuery,
                        selection = state.selection,
                        contentPadding = contentPadding,
                        currentPage = state.coercedActiveCategoryIndex,
                        hasActiveFilters = state.hasActiveFilters,
                        hasCustomCategories = state.hasCustomCategories,
                        showPageTabs = state.hasCustomCategories && (state.showCategoryTabs || !state.searchQuery.isNullOrEmpty()),
                        selectedMedia = selectedMedia,
                        onSelectMedia = { uiPreferences.lastUsedLibraryMedia.set(it) },
                        isMediaSelectorVisibleState = isMediaSelectorVisibleState,
                        onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onContinueReadingClicked = { it: LibraryManga ->
                            scope.launchIO {
                                val chapter = viewModel.getNextUnreadChapter(it.manga)
                                if (chapter != null) {
                                    val chapterManga = if (chapter.mangaId == it.manga.id) {
                                        it.manga
                                    } else {
                                        Injekt.get<tachiyomi.domain.manga.interactor.GetManga>().await(chapter.mangaId)
                                            ?: it.manga
                                    }
                                    val source = Injekt.get<SourceManager>().get(chapterManga.source)
                                    val intent = eu.kanade.tachiyomi.ui.reader.ChapterReaderRouter.newReaderIntent(
                                        context = context,
                                        manga = chapterManga,
                                        chapter = chapter,
                                        source = source,
                                    )
                                    context.startActivity(intent)
                                } else {
                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                                }
                            }
                            Unit
                        }.takeIf { state.showMangaContinueButton },
                        onToggleSelection = viewModel::toggleSelection,
                        onToggleRangeSelection = { category, manga ->
                            viewModel.toggleRangeSelection(category, manga)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onRefresh = { onClickRefresh(state.activeCategory) },
                        onGlobalSearchClicked = {
                            val q = viewModel.state.value.searchQuery ?: ""
                            when (selectedMedia) {
                                "Anime" -> navigator.push(
                                    eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalAnimeSearchScreen(q),
                                )
                                "Novel" -> navigator.push(
                                    eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalNovelSearchScreen(q),
                                )
                                "Streaming" -> navigator.push(
                                    eu.kanade.tachiyomi.ui.browse.external.GlobalStreamingSearchScreen(q),
                                )
                                else -> navigator.push(GlobalSearchScreen(q))
                            }
                        },
                        getItemCountForCategory = { state.getItemCountForCategory(it) },
                        getDisplayMode = { viewModel.getDisplayMode() },
                        getColumnsForOrientation = { viewModel.getColumnsForOrientation(it) },
                        getItemsForCategory = { state.getItemsForCategory(it) },
                    )
                }
            }
        }

        val onDismissRequest = viewModel::closeDialog
        when (val dialog = state.dialog) {
            is LibraryViewModel.Dialog.SettingsSheet -> run {
                LibrarySettingsDialog(
                    onDismissRequest = onDismissRequest,
                    viewModel = settingsViewModel,
                    category = state.activeCategory,
                )
            }
            is LibraryViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = {
                        viewModel.clearSelection()
                        navigator.push(CategoryScreen())
                    },
                    onConfirm = { include, exclude ->
                        viewModel.clearSelection()
                        viewModel.setMangaCategories(dialog.manga, include, exclude)
                    },
                )
            }
            is LibraryViewModel.Dialog.DeleteManga -> {
                DeleteLibraryMangaDialog(
                    containsLocalManga = dialog.manga.any(Manga::isLocal),
                    onDismissRequest = onDismissRequest,
                    onConfirm = { deleteManga, deleteChapter ->
                        viewModel.removeMangas(dialog.manga, deleteManga, deleteChapter)
                        viewModel.clearSelection()
                    },
                )
            }
            null -> {}
        }

        BackHandler(enabled = isTabActive && (state.selectionMode || state.searchQuery != null)) {
            when {
                state.selectionMode -> viewModel.clearSelection()
                state.searchQuery != null -> viewModel.search(null)
            }
        }

        LaunchedEffect(isTabActive, state.selectionMode) {
            if (!isTabActive) return@LaunchedEffect
            // Bottom nav visibility is independent from the media selector / scroll state.
            HomeScreen.showBottomNav(!state.selectionMode)
        }

        DisposableEffect(Unit) {
            onDispose {
                HomeScreen.showBottomNav(true)
            }
        }

        LaunchedEffect(state.isLoading) {
            if (!state.isLoading) {
                (context as? MainActivity)?.ready = true
            }
        }

        LaunchedEffect(Unit) {
            launch { queryEvent.receiveAsFlow().collect(viewModel::search) }
            launch { requestSettingsSheetEvent.receiveAsFlow().collectLatest { viewModel.showSettingsDialog() } }
        }
    }

    // For invoking search from other screen
    private val queryEvent = Channel<String>(Channel.UNLIMITED)
    fun search(query: String) {
        queryEvent.trySend(query)
    }

    // For opening settings sheet in LibraryController
    private val requestSettingsSheetEvent = Channel<Unit>(Channel.UNLIMITED)
    private fun requestOpenSettingsSheet() {
        requestSettingsSheetEvent.trySend(Unit)
    }
}
