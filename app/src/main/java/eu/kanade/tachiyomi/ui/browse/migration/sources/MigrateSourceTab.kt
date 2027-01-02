package eu.kanade.tachiyomi.ui.browse.migration.sources

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.browse.MigrateSourceScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.migration.manga.MigrateMangaScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.internal_error
import tachiyomi.i18n.label_migration
import tachiyomi.i18n.migration_help_guide
import tachiyomi.presentation.core.i18n.stringResource

internal fun filterMigrateSourcesByMedia(
    items: List<Pair<Source, Long>>,
    selectedMedia: String,
): List<Pair<Source, Long>> {
    return items.filter { (source, _) ->
        when (selectedMedia) {
            "Anime" -> source.isAnime
            "Novel" -> source.isNovel
            "Streaming" -> false
            else -> !source.isAnime && !source.isNovel
        }
    }
}

@Composable
fun Screen.migrateSourceTab(selectedMedia: String): TabContent {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = viewModel<MigrateSourceViewModel>()
    val state by viewModel.state.collectAsState()

    LaunchedEffect(viewModel) {
        viewModel.channel.collectLatest { event ->
            when (event) {
                MigrateSourceViewModel.Event.FailedFetchingSourcesWithCount -> {
                    context.toast(MR.strings.internal_error)
                }
            }
        }
    }

    val filteredItems = filterMigrateSourcesByMedia(state.items, selectedMedia)
    val filteredState = state.copy(items = filteredItems)

    return TabContent(
        titleRes = MR.strings.label_migration,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.migration_help_guide),
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                onClick = {
                    uriHandler.openUri("https://github.com/ProjectNox-org/project-nox-app#readme")
                },
            ),
        ),
        content = { contentPadding, _ ->
            MigrateSourceScreen(
                state = filteredState,
                contentPadding = contentPadding,
                onClickItem = { source ->
                    navigator.push(MigrateMangaScreen(source.id))
                },
                onToggleSortingDirection = viewModel::toggleSortingDirection,
                onToggleSortingMode = viewModel::toggleSortingMode,
            )
        },
    )
}
