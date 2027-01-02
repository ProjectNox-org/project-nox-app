package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.browse.GlobalSearchScreen
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GlobalSearchScreen(
    val searchQuery: String = "",
    private val extensionFilter: String? = null,
) : Screen() {

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow

        val viewModel = viewModel<GlobalSearchViewModel>(
            factory = GlobalSearchViewModel.Factory,
            extras = CreationExtras {
                set(GlobalSearchViewModel.INITIAL_QUERY_KEY, searchQuery)
                set(GlobalSearchViewModel.INITIAL_EXTENSION_FILTER_KEY, extensionFilter)
            },
        )
        val state by viewModel.state.collectAsState()
        var showSingleLoadingScreen by remember {
            mutableStateOf(searchQuery.isNotEmpty() && !extensionFilter.isNullOrEmpty() && state.total == 1)
        }

        if (showSingleLoadingScreen) {
            LoadingScreen()

            LaunchedEffect(state.items) {
                when (val result = state.items.values.singleOrNull()) {
                    SearchItemResult.Loading -> return@LaunchedEffect
                    is SearchItemResult.Success -> {
                        val manga = result.result.singleOrNull()
                        if (manga != null) {
                            navigator.replace(MangaScreen(manga.id, true))
                        } else {
                            // Backoff to result screen
                            showSingleLoadingScreen = false
                        }
                    }
                    else -> showSingleLoadingScreen = false
                }
            }
        } else {
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                GlobalSearchScreen(
                    state = state,
                    navigateUp = navigator::pop,
                    onChangeSearchQuery = viewModel::updateSearchQuery,
                    onSearch = { viewModel.search() },
                    getManga = { viewModel.getManga(it) },
                    onChangeSearchFilter = viewModel::setSourceFilter,
                    onToggleResults = viewModel::toggleFilterResults,
                    onClickSource = {
                        navigator.push(BrowseSourceScreen(it.id, state.searchQuery))
                    },
                    onClickItem = { navigator.push(MangaScreen(it.id, true)) },
                    onLongClickItem = { navigator.push(MangaScreen(it.id, true)) },
                    onRetrySource = viewModel::retrySource,
                    onOpenExtensions = {
                        eu.kanade.tachiyomi.ui.browse.BrowseTab.showExtension()
                        navigator.pop()
                    },
                    onOpenFilters = {
                        navigator.push(
                            eu.kanade.tachiyomi.ui.browse.source.SourcesFilterScreen(
                                eu.kanade.domain.source.model.SourceFilterCategory.MANGA,
                            ),
                        )
                    },
                    onSwitchToAllSources = viewModel::switchToAllSourcesAndSearch,
                    onRetryAllFailed = viewModel::retryAllFailed,
                    onRetrySearch = viewModel::retryFullSearch,
                )
            }
        }
        }
    }
}
