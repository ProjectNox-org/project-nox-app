package eu.kanade.tachiyomi.ui.browse.feed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.domain.feed.SavedSearch
import eu.kanade.domain.feed.SourceFilterSerializer
import eu.kanade.presentation.browse.FeedScreen
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.FlagEmoji
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun feedTab(
    media: String,
    isActive: Boolean = true,
    feedViewModel: FeedViewModel? = null,
): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val viewModel = feedViewModel ?: viewModel<FeedViewModel>()
    val state by viewModel.state.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val availableSources by viewModel.availableSources.collectAsState()
    var popular by rememberSaveable { mutableStateOf(false) }
    // Held by the ViewModel: the tab content can be recomposed or recreated right after the click,
    // which used to drop a local `remember` state before the sheet was ever composed.
    val showConfig by viewModel.configVisible.collectAsState()
    val showAdd by viewModel.addVisible.collectAsState()

    // Observed, not derived from the feed state: editing a switch must update the sheet even
    // though the feed itself is only reloaded when the sheet closes.
    val rawSections by viewModel.rawSections.collectAsState()
    val sections = remember(rawSections, media) { viewModel.sectionsFor(media) }

    LaunchedEffect(media, popular, isActive) {
        if (isActive) {
            viewModel.load(media, popular)
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val tab = TabContent(
        titleRes = MR.strings.feed,
        searchEnabled = true,
        content = { contentPadding, _ ->
            BackHandler(enabled = searchQuery != null) {
                viewModel.search(null)
            }

            Column(
                modifier = Modifier.padding(
                    top = contentPadding.calculateTopPadding(),
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
            ) {
                val isConfigured = (state as? FeedViewModel.State.Success)?.isConfigured == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!isConfigured) {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                            SegmentedButton(
                                selected = !popular,
                                onClick = { popular = false },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            ) {
                                Text(stringResource(MR.strings.latest))
                            }
                            SegmentedButton(
                                selected = popular,
                                onClick = { popular = true },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            ) {
                                Text(stringResource(MR.strings.popular))
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(MR.strings.feed_customize_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    IconButton(onClick = {
                        viewModel.setConfigVisible(true)
                        viewModel.refreshSources(media)
                    }) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = stringResource(MR.strings.feed_manage_title),
                        )
                    }
                }
                FeedScreen(
                    state = state,
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                    onRefresh = { viewModel.load(media, popular, forceRefresh = true) },
                    onLoadMore = { viewModel.loadMore() },
                    onOpenSource = { sourceId -> navigator.push(BrowseSourceScreen(sourceId, null)) },
                    onOpenManga = { navigator.push(MangaScreen(it.id, true)) },
                    onOpenSection = { section ->
                        navigator.push(
                            BrowseSourceScreen(
                                sourceId = section.sourceId,
                                listingQuery = section.listingQuery(),
                                savedSearchId = section.savedSearchId,
                            ),
                        )
                    },
                    onConfigure = {
                        viewModel.setConfigVisible(true)
                        viewModel.refreshSources(media)
                    },
                    onUseEnabledSources = { viewModel.useEnabledSources(media) },
                )
            }
        },
    )

    if (showConfig) {
        FeedConfigSheet(
            media = media,
            sources = availableSources,
            sections = sections,
            onDismiss = { viewModel.setConfigVisible(false) },
            onToggle = { source, enabled -> viewModel.toggleSource(media, source, enabled) },
            onRemoveSection = { sectionId -> viewModel.removeSection(sectionId, media) },
            onAddAdvanced = { viewModel.setAddVisible(true) },
            onMove = { sectionId, delta ->
                viewModel.moveSection(sectionId, delta, media)
            },
        )
    }

    if (showAdd) {
        AddFeedSectionDialog(
            sources = availableSources,
            savedSearchesForSource = { sourceId -> viewModel.savedSearchesForSource(sourceId) },
            onDismiss = { viewModel.setAddVisible(false) },
            onConfirm = { source, kind, query, savedSearch ->
                if (kind == FeedSectionKind.SAVED_SEARCH && savedSearch != null) {
                    viewModel.addSavedSearchSection(source, savedSearch)
                } else {
                    viewModel.addSection(source, kind, query)
                }
                viewModel.setAddVisible(false)
                viewModel.setConfigVisible(false)
            },
        )
    }

    return tab
}

@Composable
private fun FeedHeader(
    onConfigure: () -> Unit,
    onUseEnabledSources: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(MR.strings.feed_customize_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onConfigure) {
            Icon(imageVector = Icons.Outlined.Tune, contentDescription = stringResource(MR.strings.feed_manage_title))
        }
        TextButton(onClick = onUseEnabledSources) {
            Text(text = stringResource(MR.strings.feed_use_sources))
        }
    }
}

@Composable
private fun FeedConfigSheet(
    media: String,
    sources: List<FeedViewModel.AvailableSource>,
    sections: List<FeedSection>,
    onDismiss: () -> Unit,
    onToggle: (FeedViewModel.AvailableSource, Boolean) -> Unit,
    onRemoveSection: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onAddAdvanced: () -> Unit,
) {
    val enabledBySource = remember(sections) { sections.associateBy { it.sourceId } }
    val customSearchSections = remember(sections) {
        sections.filter { it.kind == FeedSectionKind.SAVED_SEARCH || it.kind == FeedSectionKind.SEARCH }
    }
    // Captured once per loaded source list. Re-sorting on every toggle made the row jump to the
    // end of the list, because the lazy list keeps its pixel offset while the item changes index.
    val orderedSources = remember(sources) {
        val enabledIds = sections.mapTo(HashSet()) { it.sourceId }
        // distinctBy is required: one source can own several sections (latest + a saved search),
        // and listing it twice crashed the sheet with a repeated lazy key.
        (
            sections.mapNotNull { section -> sources.firstOrNull { it.id == section.sourceId } } +
                sources.filterNot { it.id in enabledIds }
            ).distinctBy { it.id }.toMutableStateList()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Text(
                text = stringResource(MR.strings.feed_sources_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium, vertical = 12.dp),
            )
            Text(
                text = stringResource(MR.strings.feed_sources_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (sources.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.feed_empty_sources),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(MaterialTheme.padding.medium),
                )
            }

            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(orderedSources, key = { it.id }) { source ->
                    val section = enabledBySource[source.id]
                    ListItem(
                        headlineContent = {
                            Text(
                                text = "${FlagEmoji.getEmojiLangFlag(source.source?.lang.orEmpty())} ${source.name}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(section?.label() ?: source.media)
                        },
                        leadingContent = {
                            val liveSource = source.source
                            if (liveSource != null) {
                                SourceIcon(source = liveSource, modifier = Modifier.size(32.dp))
                            } else {
                                Text(
                                    text = FlagEmoji.getEmojiLangFlag(""),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = section != null,
                                    onCheckedChange = { onToggle(source, it) },
                                )
                                if (section != null) {
                                    IconButton(
                                        onClick = {
                                            val index = orderedSources.indexOfFirst { it.id == source.id }
                                            val target = (index + -1).coerceIn(0, orderedSources.lastIndex)
                                            if (index >= 0 && target != index) {
                                                orderedSources.add(target, orderedSources.removeAt(index))
                                            }
                                            onMove(section.id, -1)
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.KeyboardArrowUp,
                                            contentDescription = stringResource(MR.strings.action_move_up),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val index = orderedSources.indexOfFirst { it.id == source.id }
                                            val target = (index + 1).coerceIn(0, orderedSources.lastIndex)
                                            if (index >= 0 && target != index) {
                                                orderedSources.add(target, orderedSources.removeAt(index))
                                            }
                                            onMove(section.id, 1)
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.KeyboardArrowDown,
                                            contentDescription = stringResource(MR.strings.action_move_down),
                                        )
                                    }
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
                if (customSearchSections.isNotEmpty()) {
                    item(key = "custom_sections_header") {
                        Text(
                            text = "Buscas e filtros salvos no Feed",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium, vertical = 8.dp),
                        )
                    }
                    items(customSearchSections, key = { "custom_${it.id}" }) { customSection ->
                        ListItem(
                            headlineContent = {
                                Text(customSection.sourceName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text(customSection.label(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                IconButton(onClick = { onRemoveSection(customSection.id) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(MR.strings.action_delete),
                                    )
                                }
                            },
                        )
                        HorizontalDivider()
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                TextButton(onClick = onAddAdvanced) {
                    Icon(imageVector = Icons.Outlined.Search, contentDescription = null)
                    Text(text = stringResource(MR.strings.feed_add_advanced))
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(MR.strings.action_close))
                }
            }
            Text(
                text = stringResource(MR.strings.feed_media_hint, media),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )
        }
    }
}

@Composable
private fun AddFeedSectionDialog(
    sources: List<FeedViewModel.AvailableSource>,
    savedSearchesForSource: (Long) -> List<SavedSearch>,
    onDismiss: () -> Unit,
    onConfirm: (FeedViewModel.AvailableSource, FeedSectionKind, String, SavedSearch?) -> Unit,
) {
    var selected by remember { mutableStateOf<FeedViewModel.AvailableSource?>(null) }
    var kind by remember { mutableStateOf(FeedSectionKind.LATEST) }
    var query by remember { mutableStateOf("") }
    var selectedSaved by remember { mutableStateOf<SavedSearch?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.feed_add_section)) },
        text = {
            if (selected == null) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(sources, key = { it.id }) { source ->
                        ListItem(
                            headlineContent = { Text(source.name) },
                            supportingContent = { Text(source.media) },
                            modifier = Modifier.clickable {
                                selected = source
                                selectedSaved = null
                            },
                        )
                    }
                }
            } else {
                val savedList = remember(selected?.id) { savedSearchesForSource(selected!!.id) }
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    Text(text = selected!!.name, style = MaterialTheme.typography.titleMedium)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        FeedSectionKind.entries.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = kind == option,
                                onClick = { kind = option },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = FeedSectionKind.entries.size,
                                ),
                            ) {
                                Text(
                                    text = option.label(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (kind == FeedSectionKind.SEARCH) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(MR.strings.feed_saved_search_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (kind == FeedSectionKind.SAVED_SEARCH) {
                        if (savedList.isEmpty()) {
                            Text(
                                text = "Esta fonte ainda não possui filtros ou buscas salvas. Abra a fonte, configure os filtros e toque em \"Salvar\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp),
                            ) {
                                items(savedList, key = { it.id }) { saved ->
                                    val filterSummary = remember(saved.filtersJson) {
                                        SourceFilterSerializer.summarize(saved.filtersJson)
                                    }
                                    val isChosen = selectedSaved?.id == saved.id
                                    ListItem(
                                        headlineContent = { Text(saved.name) },
                                        supportingContent = {
                                            val desc = buildString {
                                                if (saved.query.isNotBlank()) append("\"${saved.query}\"")
                                                if (filterSummary.isNotBlank()) {
                                                    if (isNotEmpty()) append(" · ")
                                                    append(filterSummary)
                                                }
                                            }
                                            if (desc.isNotBlank()) Text(desc)
                                        },
                                        leadingContent = {
                                            androidx.compose.material3.RadioButton(
                                                selected = isChosen,
                                                onClick = { selectedSaved = saved },
                                            )
                                        },
                                        modifier = Modifier.clickable { selectedSaved = saved },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val canConfirm = selected != null && when (kind) {
                FeedSectionKind.SEARCH -> query.isNotBlank()
                FeedSectionKind.SAVED_SEARCH -> selectedSaved != null
                else -> true
            }
            TextButton(
                onClick = {
                    val source = selected ?: return@TextButton
                    onConfirm(source, kind, query.trim(), selectedSaved)
                },
                enabled = canConfirm,
            ) {
                Text(text = stringResource(MR.strings.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

private fun FeedSectionKind.label(): String = when (this) {
    FeedSectionKind.LATEST -> "Recentes"
    FeedSectionKind.POPULAR -> "Populares"
    FeedSectionKind.SEARCH -> "Busca"
    FeedSectionKind.SAVED_SEARCH -> "Salvos"
}

private fun FeedSection.label(): String = when (kind) {
    FeedSectionKind.LATEST -> "Recentes"
    FeedSectionKind.POPULAR -> "Populares"
    FeedSectionKind.SEARCH -> "Busca: $query"
    FeedSectionKind.SAVED_SEARCH -> buildString {
        append("Filtro salvo: ")
        append(savedSearchName?.takeIf { it.isNotBlank() } ?: query.ifBlank { "Personalizado" })
    }
}

private fun FeedSection.listingQuery(): String? = when (kind) {
    FeedSectionKind.LATEST -> GetRemoteManga.QUERY_LATEST
    FeedSectionKind.POPULAR -> GetRemoteManga.QUERY_POPULAR
    FeedSectionKind.SEARCH -> query
    FeedSectionKind.SAVED_SEARCH -> query.takeIf { it.isNotBlank() }
}
