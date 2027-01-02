package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import androidx.compose.foundation.layout.Arrangement
import eu.kanade.core.util.ifSourceReady
import eu.kanade.domain.feed.SavedSearch
import eu.kanade.domain.feed.SourceFilterSerializer
import eu.kanade.domain.nox.NoxDeviceAuthState
import eu.kanade.domain.nox.NoxSiteAccountManager
import eu.kanade.domain.nox.ProjectNoxConstants
import eu.kanade.presentation.browse.BrowseSourceContent
import eu.kanade.presentation.browse.BrowseSourceHub
import eu.kanade.presentation.browse.MissingSourceScreen
import eu.kanade.presentation.browse.components.BrowseSourceToolbar
import eu.kanade.presentation.browse.components.NoxDeviceAuthDialog
import eu.kanade.presentation.browse.components.NoxSeasonRankingDialog
import eu.kanade.presentation.browse.components.NoxSourceBrandHeader
import eu.kanade.presentation.browse.components.RemoveMangaDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.layout.HomeChromeLayout
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.feature.migration.dialog.MigrateMangaDialog
import mihon.presentation.core.util.collectAsLazyPagingItems
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_save
import tachiyomi.i18n.latest
import tachiyomi.i18n.popular
import tachiyomi.i18n.saved_search_name
import tachiyomi.i18n.saved_search_save
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.action_rename
import tachiyomi.i18n.saved_filter_added_to_feed
import tachiyomi.i18n.saved_filter_already_in_feed
import tachiyomi.i18n.saved_filter_default_name
import tachiyomi.i18n.saved_filter_default_summary
import tachiyomi.i18n.saved_filter_filters_label
import tachiyomi.i18n.saved_filter_query_label
import tachiyomi.i18n.saved_filter_saved_snackbar
import tachiyomi.i18n.saved_search_pin_to_feed
import tachiyomi.i18n.saved_search_rename_title
import tachiyomi.i18n.saved_searches_empty
import tachiyomi.i18n.source_no_filters_available
import tachiyomi.i18n.source_no_latest_available
import tachiyomi.i18n.source_saved_searches
import tachiyomi.i18n.source_saved_searches_count
import tachiyomi.i18n.source_saved_searches_hint
import tachiyomi.i18n.source_saved_searches_title

data class BrowseSourceScreen(
    val sourceId: Long,
    private val listingQuery: String?,
    val savedSearchId: String? = null,
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    override fun onProvideAssistUrl() = assistUrl

    @Composable
    override fun Content() {
        if (!ifSourceReady(sourceId)) {
            LoadingScreen()
            return
        }

        val viewModel = viewModel<BrowseSourceViewModel>(
            factory = BrowseSourceViewModel.Factory,
            extras = CreationExtras {
                set(BrowseSourceViewModel.SOURCE_ID_KEY, sourceId)
                set(BrowseSourceViewModel.LISTING_QUERY_KEY, listingQuery)
                set(BrowseSourceViewModel.SAVED_SEARCH_ID_KEY, savedSearchId)
            },
        )
        val state by viewModel.state.collectAsState()
        val hubState by viewModel.hub.collectAsState()
        val savedSearches by viewModel.savedSearches.collectAsState()
        var showSaveDialog by remember { mutableStateOf(false) }
        var showSavedSearchesSheet by remember { mutableStateOf(false) }
        var renameTarget by remember { mutableStateOf<SavedSearch?>(null) }
        val noxManager = remember { Injekt.get<NoxSiteAccountManager>() }
        val isOfficialNox = remember(sourceId) { noxManager.isOfficialProjectNoxSource(sourceId) }
        LaunchedEffect(sourceId) {
            val sourceName = runCatching {
                Injekt.get<tachiyomi.domain.source.service.SourceManager>().get(sourceId)?.name
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Fonte"
            val incognito = runCatching {
                Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
            }.getOrDefault(false)
            Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>()
                .updateCustomNavigationPresence(
                    actionLabel = "Explorando $sourceName",
                    contextLabel = "Catálogo • Project Nox",
                    isIncognito = incognito,
                    smallLabel = sourceName,
                    screen = eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE_SOURCE,
                )
        }
        val noxSession by noxManager.session.collectAsState()
        val noxAdultEnabled by noxManager.adultCatalogEnabled.collectAsState()
        val noxHeaderExpanded by noxManager.headerExpanded.collectAsState()
        val noxCatalogConfigVersion by noxManager.catalogConfigVersion.collectAsState()
        val noxPendingSync by noxManager.pendingSyncCount.collectAsState()
        val noxHistory by noxManager.history.collectAsState()
        val noxAuthState by noxManager.deviceAuthState.collectAsState()
        val noxRanking by noxManager.ranking.collectAsState()
        var showNoxAuthDialog by remember { mutableStateOf(false) }
        var showNoxRankingDialog by remember { mutableStateOf(false) }
        val currentSearchQuery = (state.listing as? Listing.Search)?.query?.takeIf { it.isNotBlank() }
            ?: state.toolbarQuery?.takeIf { it.isNotBlank() }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val navigateUp: () -> Unit = {
            when {
                state.showHub -> navigator.pop()
                viewModel.openedOnHub -> viewModel.backToHub()
                !state.isUserQuery && state.toolbarQuery != null -> viewModel.setToolbarQuery(null)
                else -> navigator.pop()
            }
        }

        LaunchedEffect(state.showHub) {
            if (state.showHub) viewModel.loadHub()
        }

        if (viewModel.source is StubSource) {
            MissingSourceScreen(
                source = viewModel.source,
                navigateUp = navigateUp,
            )
            return
        }

        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current
        val uriHandler = LocalUriHandler.current
        val snackbarHostState = remember { SnackbarHostState() }
        val isWideScreen = LocalConfiguration.current.screenWidthDp >= 520
        val hasActiveFilters = remember(state.filters) { viewModel.hasActiveFilters() }
        val canSaveCurrent = currentSearchQuery != null || hasActiveFilters
        val quickActionsTracker = remember(sourceId, state.showHub) {
            HomeChromeLayout.HomeBottomBarScrollTracker(
                hideThresholdPx = 42f,
                showThresholdPx = 20f,
            )
        }
        val quickActionsContextKey = "${state.listing::class.simpleName}|${(state.listing as? Listing.Search)?.query.orEmpty()}|${state.showHub}|${state.activeSavedSearchId.orEmpty()}|${state.toolbarQuery != null}"
        var showQuickActions by remember(sourceId) { mutableStateOf(viewModel.quickActionsVisible) }
        LaunchedEffect(quickActionsContextKey) {
            val shouldBeVisible = viewModel.syncQuickActionsResetKey(quickActionsContextKey)
            if (shouldBeVisible && !showQuickActions) {
                quickActionsTracker.reset()
                showQuickActions = true
            }
        }
        val quickActionsNestedScroll = remember(quickActionsTracker) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // Only collapse when content actually scrolls (short/non-scrollable lists stay visible)
                    val nextVisible = if (consumed.y != 0f) {
                        quickActionsTracker.onPreScroll(consumed.y)
                    } else {
                        quickActionsTracker.onPostScroll(consumed.y, available.y)
                    }
                    showQuickActions = nextVisible
                    viewModel.quickActionsVisible = nextVisible
                    return Offset.Zero
                }
            }
        }

        LaunchedEffect(state.filterWarning) {
            val warning = state.filterWarning ?: return@LaunchedEffect
            snackbarHostState.showSnackbar(warning)
            viewModel.clearFilterWarning()
        }

        val onHelpClick = { uriHandler.openUri(LocalSource.HELP_URL) }
        fun getSourceHomeUrl(source: Source?): String? = when (source) {
            is HttpSource -> runCatching { source.getHomeUrl() }.getOrNull()
            is eu.kanade.tachiyomi.animesource.online.AnimeHttpSource -> runCatching { source.baseUrl }.getOrNull()
            is eu.kanade.tachiyomi.novelsource.online.NovelHttpSource -> runCatching { source.baseUrl }.getOrNull()
            else -> null
        }

        val onWebViewClick = f@{
            val url = getSourceHomeUrl(viewModel.source) ?: return@f
            navigator.push(
                WebViewScreen(
                    url = url,
                    initialTitle = viewModel.source?.name ?: "",
                    sourceId = viewModel.source?.id,
                ),
            )
        }

        LaunchedEffect(viewModel.source) {
            assistUrl = getSourceHomeUrl(viewModel.source)
        }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = {
                        Column(
                            modifier = Modifier
                                .background(if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.surface)
                                .pointerInput(Unit) {},
                        ) {
                    BrowseSourceToolbar(
                        searchQuery = state.toolbarQuery,
                        onSearchQueryChange = viewModel::setToolbarQuery,
                        source = viewModel.source,
                        displayMode = viewModel.displayMode,
                        onDisplayModeChange = { viewModel.displayMode = it },
                        navigateUp = navigateUp,
                        onWebViewClick = onWebViewClick,
                        onHelpClick = onHelpClick,
                        onSettingsClick = { navigator.push(SourcePreferencesScreen(sourceId)) },
                        onSearch = viewModel::search,
                    )

                    if (isOfficialNox) {
                        NoxSourceBrandHeader(
                            session = noxSession,
                            adultEnabled = noxAdultEnabled,
                            pendingSyncCount = noxPendingSync,
                            latestHistory = noxHistory.firstOrNull(),
                            isExpanded = noxHeaderExpanded,
                            onToggleExpanded = noxManager::toggleHeaderExpanded,
                            onConnectClick = { showNoxAuthDialog = true },
                            onOpenProfileClick = {
                                val targetProfileUrl = noxSession?.profileUrl?.takeIf { it.isNotBlank() }
                                    ?: noxSession?.username?.takeIf { it.isNotBlank() }?.let { uname ->
                                        "${ProjectNoxConstants.OFFICIAL_SITE_URL}/u/${android.net.Uri.encode(uname)}"
                                    }
                                    ?: "${ProjectNoxConstants.OFFICIAL_SITE_URL}/perfil"
                                runCatching { uriHandler.openUri(targetProfileUrl) }
                            },
                            onOpenRankingClick = { showNoxRankingDialog = true },
                            onLogoutClick = {
                                scope.launch {
                                    noxManager.logout()
                                    viewModel.refreshNoxCatalog()
                                }
                            },
                            onContinueLastReadClick = { item ->
                                viewModel.openNoxHistoryWork(item) { localId ->
                                    navigator.push(MangaScreen(localId, true))
                                }
                            },
                            onToggleAdultCatalog = {
                                if (noxSession == null) {
                                    showNoxAuthDialog = true
                                } else {
                                    noxManager.setAdultCatalogConfig(enabled = !noxAdultEnabled)
                                }
                            },
                        )
                    }

                    AnimatedVisibility(
                        visible = showQuickActions,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val noLatestMsg = stringResource(MR.strings.source_no_latest_available)
                            val noFiltersMsg = stringResource(MR.strings.source_no_filters_available)
                            SourceQuickActionGrid(
                                isWide = isWideScreen,
                                isHub = state.showHub,
                                isPopularSelected = !state.showHub && state.listing == Listing.Popular,
                                isLatestSupported = viewModel.source.supportsLatest,
                                isLatestSelected = !state.showHub && state.listing == Listing.Latest,
                                hasFilters = state.filters.isNotEmpty(),
                                isFilterSelected = !state.showHub && state.listing is Listing.Search && hasActiveFilters,
                                savedCount = savedSearches.size,
                                isSavedSelected = state.activeSavedSearchId != null && !state.showHub,
                                onPopularClick = {
                                    viewModel.resetFilters()
                                    viewModel.openListing(Listing.Popular)
                                },
                                onLatestClick = {
                                    if (viewModel.source.supportsLatest) {
                                        viewModel.resetFilters()
                                        viewModel.openListing(Listing.Latest)
                                    } else {
                                        scope.launch { snackbarHostState.showSnackbar(noLatestMsg) }
                                    }
                                },
                                onFiltersClick = {
                                    if (state.filters.isNotEmpty()) {
                                        viewModel.openFilterSheet()
                                    } else {
                                        scope.launch { snackbarHostState.showSnackbar(noFiltersMsg) }
                                    }
                                },
                                onSavedSearchesClick = { showSavedSearchesSheet = true },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { paddingValues ->
            Box(
                modifier = Modifier.nestedScroll(quickActionsNestedScroll),
            ) {
                if (state.showHub) {
                    BrowseSourceHub(
                        state = hubState,
                        supportsLatest = viewModel.source.supportsLatest,
                        contentPadding = paddingValues,
                        onSeeMore = viewModel::openListing,
                        onMangaClick = { navigator.push(MangaScreen(it.id, true)) },
                        onSearch = viewModel::search,
                    )
                } else {
                    val listingKey = viewModel.listingStateKey(state.listing, state.refreshNonce)
                    val mangaPagingItems = viewModel.mangaPagerFlowFlow.collectAsLazyPagingItems()
                    LaunchedEffect(listingKey, mangaPagingItems.itemCount) {
                        if (mangaPagingItems.itemCount > 0) {
                            viewModel.markListingLoaded(listingKey)
                        }
                    }
                    BrowseSourceContent(
                        source = viewModel.source,
                        mangaList = mangaPagingItems,
                        columns = viewModel.getColumnsPreference(LocalConfiguration.current.orientation),
                        displayMode = viewModel.displayMode,
                        snackbarHostState = snackbarHostState,
                        contentPadding = paddingValues,
                        gridState = viewModel.getGridState(listingKey),
                        listState = viewModel.getListState(listingKey),
                        wasLoadedBefore = viewModel.wasListingLoaded(listingKey),
                        onWebViewClick = onWebViewClick,
                        onHelpClick = { uriHandler.openUri(Constants.URL_HELP) },
                        onLocalSourceHelpClick = onHelpClick,
                        onMangaClick = { navigator.push((MangaScreen(it.id, true))) },
                        onMangaLongClick = { manga ->
                            scope.launchIO {
                                val duplicates = viewModel.getDuplicateLibraryManga(manga)
                                when {
                                    manga.favorite -> viewModel.setDialog(BrowseSourceViewModel.Dialog.RemoveManga(manga))
                                    duplicates.isNotEmpty() -> viewModel.setDialog(
                                        BrowseSourceViewModel.Dialog.AddDuplicateManga(manga, duplicates),
                                    )
                                    else -> viewModel.addFavorite(manga)
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                    )
                }
            }
        }
            }
        }

        val onDismissRequest = { viewModel.setDialog(null) }
        when (val dialog = state.dialog) {
            is BrowseSourceViewModel.Dialog.Filter -> {
                SourceFilterDialog(
                    onDismissRequest = onDismissRequest,
                    filters = state.filters,
                    onReset = viewModel::resetFilters,
                    onFilter = { viewModel.search(filters = state.filters) },
                    onUpdate = viewModel::setFilters,
                    onSaveFilter = {
                        viewModel.setDialog(null)
                        showSaveDialog = true
                    },
                )
            }
            is BrowseSourceViewModel.Dialog.AddDuplicateManga -> {
                DuplicateMangaDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.addFavorite(dialog.manga) },
                    onOpenManga = { navigator.push(MangaScreen(it.id)) },
                    onMigrate = { viewModel.setDialog(BrowseSourceViewModel.Dialog.Migrate(dialog.manga, it)) },
                )
            }

            is BrowseSourceViewModel.Dialog.Migrate -> {
                MigrateMangaDialog(
                    current = dialog.current,
                    target = dialog.target,
                    // Initiated from the context of [dialog.target] so we show [dialog.current].
                    onClickTitle = { navigator.push(MangaScreen(dialog.current.id)) },
                    onDismissRequest = onDismissRequest,
                )
            }
            is BrowseSourceViewModel.Dialog.RemoveManga -> {
                RemoveMangaDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        viewModel.changeMangaFavorite(dialog.manga)
                    },
                    mangaToRemove = dialog.manga,
                )
            }
            is BrowseSourceViewModel.Dialog.ChangeMangaCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    onConfirm = { include, _ ->
                        viewModel.changeMangaFavorite(dialog.manga)
                        viewModel.moveMangaToCategories(dialog.manga, include)
                    },
                )
            }
            else -> {}
        }

        if (showSaveDialog) {
            val defaultName = currentSearchQuery
                ?: viewModel.currentFilterSummary().takeIf { it.isNotBlank() }
                ?: stringResource(MR.strings.saved_filter_default_name)
            SaveSearchDialog(
                defaultName = defaultName,
                summary = buildString {
                    if (currentSearchQuery != null) {
                        append(stringResource(MR.strings.saved_filter_query_label, currentSearchQuery))
                    }
                    val fs = viewModel.currentFilterSummary()
                    if (fs.isNotBlank()) {
                        if (isNotEmpty()) append(" • ")
                        append(stringResource(MR.strings.saved_filter_filters_label, fs))
                    }
                },
                onDismiss = { showSaveDialog = false },
                onConfirm = { name ->
                    val saved = viewModel.saveCurrentSearch(name)
                    showSaveDialog = false
                    if (saved != null) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                context.ctxStringResource(MR.strings.saved_filter_saved_snackbar, saved.name),
                            )
                        }
                    }
                },
            )
        }

        if (showSavedSearchesSheet) {
            SavedSearchesSheet(
                savedSearches = savedSearches,
                activeSavedSearchId = state.activeSavedSearchId,
                canSaveCurrent = canSaveCurrent,
                onDismiss = { showSavedSearchesSheet = false },
                onSaveCurrent = {
                    showSavedSearchesSheet = false
                    showSaveDialog = true
                },
                onApply = { saved ->
                    showSavedSearchesSheet = false
                    viewModel.applySavedSearch(saved)
                },
                onRename = { saved -> renameTarget = saved },
                onPinToFeed = { saved ->
                    val added = viewModel.pinSavedSearchToFeed(saved)
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (added) {
                                context.ctxStringResource(MR.strings.saved_filter_added_to_feed, saved.name)
                            } else {
                                context.ctxStringResource(MR.strings.saved_filter_already_in_feed, saved.name)
                            },
                        )
                    }
                },
                onDelete = { saved -> viewModel.removeSavedSearch(saved.id) },
            )
        }

        renameTarget?.let { target ->
            RenameSavedSearchDialog(
                currentName = target.name,
                onDismiss = { renameTarget = null },
                onConfirm = { newName ->
                    viewModel.renameSavedSearch(target.id, newName)
                    renameTarget = null
                },
            )
        }

        LaunchedEffect(Unit) {
            queryEvent.receiveAsFlow()
                .collectLatest {
                    when (it) {
                        is SearchType.Genre -> viewModel.searchGenre(it.txt)
                        is SearchType.Text -> viewModel.search(it.txt)
                    }
                }
        }

        if (isOfficialNox) {
            LaunchedEffect(noxAuthState) {
                viewModel.onOfficialNoxAuthObserved(noxAuthState)
            }
            if (showNoxAuthDialog) {
                NoxDeviceAuthDialog(
                    onDirectLogin = noxManager::loginWithCredentials,
                    onRecoverPassword = noxManager::requestPasswordRecovery,
                    onLoginSuccess = {
                        showNoxAuthDialog = false
                        viewModel.refreshNoxCatalog()
                    },
                    onDismiss = { showNoxAuthDialog = false },
                )
            }
            if (showNoxRankingDialog) {
                NoxSeasonRankingDialog(
                    ranking = noxRanking,
                    onRefresh = { scope.launch { noxManager.refreshRanking() } },
                    onDismiss = { showNoxRankingDialog = false },
                )
            }
        }
    }

    suspend fun search(query: String) = queryEvent.send(SearchType.Text(query))
    suspend fun searchGenre(name: String) = queryEvent.send(SearchType.Genre(name))

    companion object {
        private val queryEvent = Channel<SearchType>()
    }

    sealed class SearchType(val txt: String) {
        class Text(txt: String) : SearchType(txt)
        class Genre(txt: String) : SearchType(txt)
    }
}

@Composable
private fun SourceQuickActionGrid(
    isWide: Boolean,
    isHub: Boolean,
    isPopularSelected: Boolean,
    isLatestSupported: Boolean,
    isLatestSelected: Boolean,
    hasFilters: Boolean,
    isFilterSelected: Boolean,
    savedCount: Int,
    isSavedSelected: Boolean,
    onPopularClick: () -> Unit,
    onLatestClick: () -> Unit,
    onFiltersClick: () -> Unit,
    onSavedSearchesClick: () -> Unit,
) {
    val savedLabel = if (savedCount > 0) {
        stringResource(MR.strings.source_saved_searches_count, savedCount)
    } else {
        stringResource(MR.strings.source_saved_searches)
    }
    val popChip: @Composable (Modifier) -> Unit = { mod ->
        CompactSourceActionChip(
            selected = !isHub && isPopularSelected,
            icon = Icons.Outlined.Favorite,
            label = stringResource(MR.strings.popular),
            modifier = mod,
            onClick = onPopularClick,
        )
    }
    val latestChip: @Composable (Modifier) -> Unit = { mod ->
        CompactSourceActionChip(
            selected = isLatestSupported && !isHub && isLatestSelected,
            enabled = isLatestSupported,
            icon = Icons.Outlined.NewReleases,
            label = stringResource(MR.strings.latest),
            modifier = mod,
            onClick = onLatestClick,
        )
    }
    val filterChip: @Composable (Modifier) -> Unit = { mod ->
        CompactSourceActionChip(
            selected = hasFilters && isFilterSelected,
            enabled = hasFilters,
            icon = Icons.Outlined.FilterList,
            label = stringResource(MR.strings.action_filter),
            modifier = mod,
            onClick = onFiltersClick,
        )
    }
    val savedChip: @Composable (Modifier) -> Unit = { mod ->
        CompactSourceActionChip(
            selected = isSavedSelected,
            icon = Icons.Outlined.Bookmarks,
            label = savedLabel,
            modifier = mod,
            onClick = onSavedSearchesClick,
        )
    }

    val items = listOf(popChip, latestChip, filterChip, savedChip)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isWide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { chip -> chip(Modifier.weight(1f)) }
            }
        } else {
            val rows = items.chunked(2)
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    pair.forEach { chip -> chip(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun SavedSearchesSheet(
    savedSearches: List<SavedSearch>,
    activeSavedSearchId: String?,
    canSaveCurrent: Boolean,
    onDismiss: () -> Unit,
    onSaveCurrent: () -> Unit,
    onApply: (SavedSearch) -> Unit,
    onRename: (SavedSearch) -> Unit,
    onPinToFeed: (SavedSearch) -> Unit,
    onDelete: (SavedSearch) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(MR.strings.source_saved_searches_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Button(
                    onClick = onSaveCurrent,
                    enabled = canSaveCurrent,
                ) {
                    Icon(Icons.Outlined.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(MR.strings.saved_search_save))
                }
            }
            if (!canSaveCurrent) {
                Text(
                    text = stringResource(MR.strings.source_saved_searches_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (savedSearches.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(MR.strings.saved_searches_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(savedSearches, key = { it.id }) { saved ->
                        val isActive = saved.id == activeSavedSearchId
                        val filterSummary = remember(saved.filtersJson) {
                            SourceFilterSerializer.summarize(saved.filtersJson)
                        }
                        val subtitle = buildString {
                            if (saved.query.isNotBlank()) {
                                append(stringResource(MR.strings.saved_filter_query_label, saved.query))
                            }
                            if (filterSummary.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(filterSummary)
                            }
                            if (isEmpty()) append(stringResource(MR.strings.saved_filter_default_summary))
                        }
                        Surface(
                            onClick = { onApply(saved) },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isActive) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = saved.name,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = subtitle,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { onPinToFeed(saved) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.RssFeed,
                                                contentDescription = stringResource(MR.strings.saved_search_pin_to_feed),
                                            )
                                        }
                                        IconButton(onClick = { onRename(saved) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.Edit,
                                                contentDescription = stringResource(MR.strings.action_rename),
                                            )
                                        }
                                        IconButton(onClick = { onDelete(saved) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteOutline,
                                                contentDescription = stringResource(MR.strings.action_delete),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.heightIn(min = 12.dp))
        }
    }
}

@Composable
private fun SaveSearchDialog(
    defaultName: String,
    summary: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(defaultName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.saved_search_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(MR.strings.saved_search_name)) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun RenameSavedSearchDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.saved_search_rename_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(MR.strings.saved_search_name)) },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun CompactSourceActionChip(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val containerColor = when {
        selected && enabled -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderStroke = when {
        selected && enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.50f))
        !enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 34.dp),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected && enabled) MaterialTheme.colorScheme.tertiary else contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
