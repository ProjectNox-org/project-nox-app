package eu.kanade.tachiyomi.ui.library.duplicates

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.DuplicateLibraryGroup
import tachiyomi.domain.manga.interactor.DuplicateMatchReason
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_remove
import tachiyomi.i18n.duplicates_action_merge
import tachiyomi.i18n.duplicates_action_open
import tachiyomi.i18n.duplicates_anime_count
import tachiyomi.i18n.duplicates_card_meta
import tachiyomi.i18n.duplicates_chapter_count
import tachiyomi.i18n.duplicates_empty_subtitle
import tachiyomi.i18n.duplicates_empty_title
import tachiyomi.i18n.duplicates_filter_count
import tachiyomi.i18n.duplicates_groups_summary
import tachiyomi.i18n.duplicates_media_all
import tachiyomi.i18n.duplicates_media_anime
import tachiyomi.i18n.duplicates_media_manga
import tachiyomi.i18n.duplicates_media_novel
import tachiyomi.i18n.duplicates_merged_failed
import tachiyomi.i18n.duplicates_merged_success
import tachiyomi.i18n.duplicates_reason_both
import tachiyomi.i18n.duplicates_reason_title
import tachiyomi.i18n.duplicates_reason_tracker
import tachiyomi.i18n.duplicates_remove_body
import tachiyomi.i18n.duplicates_remove_title
import tachiyomi.i18n.duplicates_removed_success
import tachiyomi.i18n.duplicates_screen_title
import tachiyomi.i18n.duplicates_source_fallback
import tachiyomi.i18n.rec_refresh

class GlobalDuplicatesScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { GlobalDuplicatesViewModel() }
        val state by screenModel.state.collectAsState()
        val snackbarHostState = remember { SnackbarHostState() }
        var confirmRemove by remember { mutableStateOf<LibraryManga?>(null) }

        val activeEventMsg = when (val evt = state.statusEvent) {
            is GlobalDuplicatesViewModel.StatusEvent.Merged ->
                stringResource(MR.strings.duplicates_merged_success, evt.title)
            is GlobalDuplicatesViewModel.StatusEvent.MergeFailed ->
                stringResource(MR.strings.duplicates_merged_failed, evt.reason)
            is GlobalDuplicatesViewModel.StatusEvent.Removed ->
                stringResource(MR.strings.duplicates_removed_success, evt.title)
            null -> null
        }

        LaunchedEffect(activeEventMsg) {
            val msg = activeEventMsg ?: return@LaunchedEffect
            snackbarHostState.showSnackbar(msg)
            screenModel.clearStatusMessage()
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(MR.strings.duplicates_screen_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        IconButton(onClick = screenModel::refresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(MR.strings.rec_refresh))
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val counts = remember(state.groups) {
                        mapOf(
                            GlobalDuplicatesViewModel.MediaFilter.ALL to state.groups.size,
                            GlobalDuplicatesViewModel.MediaFilter.MANGA to state.groups.count { it.mediaType == ContentType.MANGA },
                            GlobalDuplicatesViewModel.MediaFilter.ANIME to state.groups.count { it.mediaType == ContentType.ANIME },
                            GlobalDuplicatesViewModel.MediaFilter.NOVEL to state.groups.count { it.mediaType == ContentType.NOVEL },
                        )
                    }
                    GlobalDuplicatesViewModel.MediaFilter.entries.forEach { filter ->
                        val baseLabel = when (filter) {
                            GlobalDuplicatesViewModel.MediaFilter.ALL -> stringResource(MR.strings.duplicates_media_all)
                            GlobalDuplicatesViewModel.MediaFilter.MANGA -> stringResource(MR.strings.duplicates_media_manga)
                            GlobalDuplicatesViewModel.MediaFilter.ANIME -> stringResource(MR.strings.duplicates_media_anime)
                            GlobalDuplicatesViewModel.MediaFilter.NOVEL -> stringResource(MR.strings.duplicates_media_novel)
                        }
                        val label = stringResource(MR.strings.duplicates_filter_count, baseLabel, counts[filter] ?: 0)
                        FilterChip(
                            selected = state.selectedFilter == filter,
                            onClick = { screenModel.setFilter(filter) },
                            label = { Text(label, maxLines = 1) },
                        )
                    }
                }

                when {
                    state.isLoading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    state.visibleGroups.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircleOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(48.dp),
                                )
                                Text(
                                    text = stringResource(MR.strings.duplicates_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(MR.strings.duplicates_empty_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    else -> {
                        Text(
                            text = stringResource(
                                MR.strings.duplicates_groups_summary,
                                state.visibleGroups.size,
                                state.totalEntriesInVisible,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(state.visibleGroups, key = { it.key }) { group ->
                                DuplicateGroupCard(
                                    group = group,
                                    sourceNames = state.sourceNames,
                                    mergingEnabled = state.mergingEnabled,
                                    onOpen = { entry -> navigator.push(MangaScreen(entry.manga.id)) },
                                    onMerge = { screenModel.mergeGroup(group) },
                                    onRemove = { entry -> confirmRemove = entry },
                                )
                            }
                        }
                    }
                }
            }
        }

        confirmRemove?.let { target ->
            AlertDialog(
                onDismissRequest = { confirmRemove = null },
                title = { Text(stringResource(MR.strings.duplicates_remove_title)) },
                text = {
                    Text(stringResource(MR.strings.duplicates_remove_body, target.manga.title))
                },
                confirmButton = {
                    androidx.compose.material3.Button(
                        onClick = {
                            screenModel.removeFromLibrary(target)
                            confirmRemove = null
                        },
                    ) {
                        Text(stringResource(MR.strings.action_remove))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRemove = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DuplicateGroupCard(
    group: DuplicateLibraryGroup,
    sourceNames: Map<Long, String>,
    mergingEnabled: Boolean,
    onOpen: (LibraryManga) -> Unit,
    onMerge: () -> Unit,
    onRemove: (LibraryManga) -> Unit,
) {
    val mediaLabel = when (group.mediaType) {
        ContentType.MANGA -> stringResource(MR.strings.duplicates_media_manga)
        ContentType.ANIME -> stringResource(MR.strings.duplicates_media_anime)
        ContentType.NOVEL -> stringResource(MR.strings.duplicates_media_novel)
        ContentType.ALL -> stringResource(MR.strings.duplicates_media_all)
    }
    val reasonLabel = when (group.matchReason) {
        DuplicateMatchReason.NORMALIZED_TITLE -> stringResource(MR.strings.duplicates_reason_title)
        DuplicateMatchReason.SHARED_TRACKER -> stringResource(MR.strings.duplicates_reason_tracker)
        DuplicateMatchReason.BOTH -> stringResource(MR.strings.duplicates_reason_both)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(MR.strings.duplicates_card_meta, mediaLabel, reasonLabel, group.entries.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (mergingEnabled && group.mediaType == ContentType.MANGA && group.entries.size >= 2) {
                    OutlinedButton(onClick = onMerge) {
                        Icon(Icons.Outlined.CallMerge, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(MR.strings.duplicates_action_merge), maxLines = 1)
                    }
                }
            }

            HorizontalDivider()

            group.entries.forEach { entry ->
                val srcName = sourceNames[entry.manga.source] ?: stringResource(MR.strings.duplicates_source_fallback, entry.manga.source)
                val countLabel = if (group.mediaType == ContentType.ANIME) {
                    stringResource(MR.strings.duplicates_anime_count, entry.totalChapters, entry.unreadCount)
                } else {
                    stringResource(MR.strings.duplicates_chapter_count, entry.totalChapters, entry.unreadCount)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MangaCover.Book(
                        data = entry.manga,
                        modifier = Modifier.width(52.dp),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = entry.manga.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = srcName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = countLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = { onOpen(entry) }) {
                            Icon(Icons.Outlined.OpenInNew, contentDescription = stringResource(MR.strings.duplicates_action_open))
                        }
                        IconButton(onClick = { onRemove(entry) }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(MR.strings.action_remove),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}
