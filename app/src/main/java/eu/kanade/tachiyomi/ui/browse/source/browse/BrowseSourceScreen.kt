package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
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
import eu.kanade.core.util.ifSourceReady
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
import eu.kanade.presentation.manga.DuplicateMangaDialog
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
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class BrowseSourceScreen(
    val sourceId: Long,
    private val listingQuery: String?,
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
            },
        )
        val state by viewModel.state.collectAsState()
        val hubState by viewModel.hub.collectAsState()
        val savedSearches by viewModel.savedSearches.collectAsState()
        var showSaveDialog by remember { mutableStateOf(false) }
        val noxManager = remember { Injekt.get<NoxSiteAccountManager>() }
        val isOfficialNox = remember(sourceId) { noxManager.isOfficialProjectNoxSource(sourceId) }
        val noxSession by noxManager.session.collectAsState()
        val noxAdultEnabled by noxManager.adultCatalogEnabled.collectAsState()
        val noxAdultMode by noxManager.adultCatalogMode.collectAsState()
        val noxHeaderExpanded by noxManager.headerExpanded.collectAsState()
        val noxCatalogConfigVersion by noxManager.catalogConfigVersion.collectAsState()
        var lastObservedCatalogConfigVersion by remember { mutableStateOf(noxCatalogConfigVersion) }
        LaunchedEffect(isOfficialNox, noxCatalogConfigVersion) {
            if (isOfficialNox && noxCatalogConfigVersion != lastObservedCatalogConfigVersion) {
                lastObservedCatalogConfigVersion = noxCatalogConfigVersion
                viewModel.refreshNoxCatalog()
            }
        }
        val noxPendingSync by noxManager.pendingSyncCount.collectAsState()
        val noxHistory by noxManager.history.collectAsState()
        val noxAuthState by noxManager.deviceAuthState.collectAsState()
        val noxRanking by noxManager.ranking.collectAsState()
        var showNoxAuthDialog by remember { mutableStateOf(false) }
        var showNoxRankingDialog by remember { mutableStateOf(false) }
        val currentSearchQuery = (state.listing as? Listing.Search)?.query?.takeIf { it.isNotBlank() }
            ?: state.toolbarQuery?.takeIf { it.isNotBlank() }

        val navigator = LocalNavigator.currentOrThrow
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

        Scaffold(
            topBar = {
                Column(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface)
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
                            adultMode = noxAdultMode,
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
                            onContinueLastReadClick = { item ->
                                viewModel.openNoxHistoryWork(item) { localId ->
                                    navigator.push(MangaScreen(localId, true))
                                }
                            },
                            onToggleAdultCatalog = {
                                if (noxSession == null) {
                                    showNoxAuthDialog = true
                                } else {
                                    val (nextEnabled, nextMode) = when {
                                        !noxAdultEnabled || noxAdultMode == "normal" -> true to "all"
                                        noxAdultMode == "all" -> true to "adult"
                                        else -> false to "normal"
                                    }
                                    noxManager.setAdultCatalogConfig(enabled = nextEnabled, mode = nextMode)
                                }
                            },
                        )
                    }

                    if (!state.showHub) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CompactSourceActionChip(
                                    selected = state.listing == Listing.Popular,
                                    icon = Icons.Outlined.Favorite,
                                    label = stringResource(MR.strings.popular),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        viewModel.resetFilters()
                                        viewModel.setListing(Listing.Popular)
                                    },
                                )
                                if (viewModel.source.supportsLatest) {
                                    CompactSourceActionChip(
                                        selected = state.listing == Listing.Latest,
                                        icon = Icons.Outlined.NewReleases,
                                        label = stringResource(MR.strings.latest),
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            viewModel.resetFilters()
                                            viewModel.setListing(Listing.Latest)
                                        },
                                    )
                                }
                                if (state.filters.isNotEmpty()) {
                                    CompactSourceActionChip(
                                        selected = state.listing is Listing.Search,
                                        icon = Icons.Outlined.FilterList,
                                        label = stringResource(MR.strings.action_filter),
                                        modifier = Modifier.weight(1f),
                                        onClick = viewModel::openFilterSheet,
                                    )
                                }
                            }
                            if (currentSearchQuery != null) {
                                CompactSourceActionChip(
                                    selected = false,
                                    icon = Icons.Outlined.BookmarkAdd,
                                    label = stringResource(MR.strings.saved_search_save),
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { showSaveDialog = true },
                                )
                            }
                        }

                        if (savedSearches.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = MaterialTheme.padding.small),
                                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                savedSearches.forEach { saved ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FilterChip(
                                            selected = false,
                                            onClick = { viewModel.search(saved.query) },
                                            label = { Text(saved.name) },
                                        )
                                        IconButton(onClick = { viewModel.removeSavedSearch(saved.id) }) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = stringResource(MR.strings.action_delete),
                                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                }
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { paddingValues ->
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
                BrowseSourceContent(
                    source = viewModel.source,
                    mangaList = viewModel.mangaPagerFlowFlow.collectAsLazyPagingItems(),
                    columns = viewModel.getColumnsPreference(LocalConfiguration.current.orientation),
                    displayMode = viewModel.displayMode,
                    snackbarHostState = snackbarHostState,
                    contentPadding = paddingValues,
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

        val onDismissRequest = { viewModel.setDialog(null) }
        when (val dialog = state.dialog) {
            is BrowseSourceViewModel.Dialog.Filter -> {
                SourceFilterDialog(
                    onDismissRequest = onDismissRequest,
                    filters = state.filters,
                    onReset = viewModel::resetFilters,
                    onFilter = { viewModel.search(filters = state.filters) },
                    onUpdate = viewModel::setFilters,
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

        if (showSaveDialog && currentSearchQuery != null) {
            SaveSearchDialog(
                query = currentSearchQuery,
                onDismiss = { showSaveDialog = false },
                onConfirm = { name ->
                    viewModel.saveCurrentSearch(name)
                    showSaveDialog = false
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
                if (noxAuthState is NoxDeviceAuthState.Authorized) {
                    viewModel.refreshNoxCatalog()
                }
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
private fun SaveSearchDialog(
    query: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.saved_search_save)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(MR.strings.saved_search_name)) },
            )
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
private fun CompactSourceActionChip(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderStroke = if (selected) {
        null
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 40.dp),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
