package eu.kanade.tachiyomi.ui.browse.source

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_global_search
import tachiyomi.i18n.browse_local_manga_subtitle
import tachiyomi.i18n.internal_error
import tachiyomi.i18n.label_sources
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun Screen.sourcesTab(
    sourcesViewModel: SourcesViewModel? = null,
): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = sourcesViewModel ?: viewModel<SourcesViewModel>()
    val state by viewModel.state.collectAsState()

    return TabContent(
        titleRes = MR.strings.label_sources,
        // Inline SourcesSearchBox handles filtering; keep top bar free for Global Search & Filters only.
        searchEnabled = false,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = Icons.Outlined.TravelExplore,
                onClick = { navigator.push(GlobalSearchScreen()) },
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = Icons.Outlined.FilterList,
                onClick = { navigator.push(SourcesFilterScreen()) },
            ),
        ),
        content = { contentPadding, snackbarHostState ->
            val isBrowseTabActive = cafe.adriel.voyager.navigator.tab.LocalTabNavigator.current.current.key ==
                eu.kanade.tachiyomi.ui.browse.BrowseTab.key
            BackHandler(enabled = isBrowseTabActive && !state.searchQuery.isNullOrBlank()) {
                viewModel.search(null)
            }

            SourcesScreen(
                state = state,
                contentPadding = contentPadding,
                onClickItem = { source, listing ->
                    navigator.push(BrowseSourceScreen(source.id, listing.query))
                },
                onClickPin = viewModel::togglePin,
                onLongClickItem = viewModel::showSourceDialog,
                onChangeSearchQuery = viewModel::search,
                onOpenFilters = { navigator.push(SourcesFilterScreen()) },
                onOpenContentSettings = { navigator.push(SettingsScreen(SettingsScreen.Destination.Browse)) },
                onOpenLocal = { navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage)) },
                onOpenTelegram = { navigator.push(eu.kanade.presentation.more.settings.screen.TelegramExtensionScreen()) },
                localSubtitle = stringResource(MR.strings.browse_local_manga_subtitle),
            )

            state.dialog?.let { dialog ->
                val source = dialog.source
                SourceOptionsDialog(
                    source = source,
                    onClickPin = {
                        viewModel.togglePin(source)
                        viewModel.closeDialog()
                    },
                    onClickDisable = {
                        viewModel.toggleSource(source)
                        viewModel.closeDialog()
                    },
                    onDismiss = viewModel::closeDialog,
                )
            }

            val internalErrString = stringResource(MR.strings.internal_error)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        SourcesViewModel.Event.FailedFetchingSources -> {
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        }
                    }
                }
            }
        },
    )
}
