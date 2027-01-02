package eu.kanade.tachiyomi.ui.browse.novel

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.SourcesFilterScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalNovelSearchScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_global_search
import tachiyomi.i18n.browse_local_novel_subtitle
import tachiyomi.i18n.label_sources
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun novelSourcesTab(
    sourcesViewModel: NovelSourcesViewModel? = null,
): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = sourcesViewModel ?: viewModel<NovelSourcesViewModel>()
    val state by viewModel.state.collectAsState()

    return TabContent(
        titleRes = MR.strings.label_sources,
        searchEnabled = false,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = Icons.Outlined.TravelExplore,
                onClick = { navigator.push(GlobalNovelSearchScreen()) },
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = Icons.Outlined.FilterList,
                onClick = { navigator.push(SourcesFilterScreen(SourceFilterCategory.NOVEL)) },
            ),
        ),
        content = { contentPadding, _ ->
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
                onOpenFilters = { navigator.push(SourcesFilterScreen(SourceFilterCategory.NOVEL)) },
                onOpenContentSettings = { navigator.push(SettingsScreen(SettingsScreen.Destination.Browse)) },
                onOpenLocal = { navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage)) },
                onOpenTelegram = { navigator.push(eu.kanade.presentation.more.settings.screen.TelegramExtensionScreen()) },
                localSubtitle = stringResource(MR.strings.browse_local_novel_subtitle),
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
        },
    )
}
