package mihon.feature.migration.config

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.migration.search.MigrateSearchScreen
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.flow.update
import mihon.core.viewmodel.StateViewModel
import mihon.feature.migration.list.MigrationListScreen
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_migration
import tachiyomi.i18n.migrationConfigScreen_availableHeader
import tachiyomi.i18n.migrationConfigScreen_continueButtonText
import tachiyomi.i18n.migrationConfigScreen_selectAllLabel
import tachiyomi.i18n.migrationConfigScreen_selectEnabledLabel
import tachiyomi.i18n.migrationConfigScreen_selectNoneLabel
import tachiyomi.i18n.migrationConfigScreen_selectPinnedLabel
import tachiyomi.i18n.migrationConfigScreen_selectedHeader
import tachiyomi.i18n.no_results_found
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import tachiyomi.presentation.core.util.plus
import tachiyomi.presentation.core.util.shouldExpandFAB
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrationConfigScreen(private val mangaIds: Collection<Long>) : Screen() {

    constructor(mangaId: Long) : this(listOf(mangaId))

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow

        val viewModel = viewModel<Model>()
        val state by viewModel.state.collectAsState()

        androidx.compose.runtime.LaunchedEffect(mangaIds) {
            viewModel.initSources(mangaIds)
        }

        var migrationSheetOpen by rememberSaveable { mutableStateOf(false) }

        fun continueMigration(openSheet: Boolean, extraSearchQuery: String?) {
            val mangaId = mangaIds.singleOrNull()
            if (mangaId == null && openSheet) {
                migrationSheetOpen = true
                return
            }
            val screen = if (mangaId == null) {
                MigrationListScreen(mangaIds, extraSearchQuery)
            } else {
                MigrateSearchScreen(mangaId)
            }
            navigator.replace(screen)
        }

        val uiPreferences = remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = backgroundStyle != eu.kanade.domain.ui.model.AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                if (state.isLoading) {
                    LoadingScreen()
                    return@NoxAppBackground
                }

                val (selectedSources, availableSources) = state.sources.partition { it.isSelected }
                val showLanguage by remember(state) {
                    derivedStateOf {
                        state.sources.distinctBy { it.source.lang }.size > 1
                    }
                }

                val lazyListState = rememberLazyListState()
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = {
                        AppBar(
                            backgroundColor = if (isBackgroundActive) Color.Transparent else null,
                    title = stringResource(MR.strings.label_migration),
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.migrationConfigScreen_selectAllLabel),
                                    icon = Icons.Outlined.SelectAll,
                                    onClick = { viewModel.toggleSelection(Model.SelectionConfig.All) },
                                ),
                                AppBar.Action(
                                    title = stringResource(MR.strings.migrationConfigScreen_selectNoneLabel),
                                    icon = Icons.Outlined.Deselect,
                                    onClick = { viewModel.toggleSelection(Model.SelectionConfig.None) },
                                ),
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.migrationConfigScreen_selectEnabledLabel),
                                    onClick = { viewModel.toggleSelection(Model.SelectionConfig.Enabled) },
                                ),
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.migrationConfigScreen_selectPinnedLabel),
                                    onClick = { viewModel.toggleSelection(Model.SelectionConfig.Pinned) },
                                ),
                            ),
                        )
                    },
                )
            },
            floatingActionButton = {
                if (selectedSources.isNotEmpty()) {
                    SmallExtendedFloatingActionButton(
                        text = { Text(text = stringResource(MR.strings.migrationConfigScreen_continueButtonText)) },
                        icon = { Icon(imageVector = Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null) },
                        onClick = {
                            viewModel.saveSources()
                            continueMigration(openSheet = true, extraSearchQuery = null)
                        },
                        expanded = lazyListState.shouldExpandFAB(),
                    )
                }
            },
        ) { contentPadding ->
            if (state.sources.isEmpty()) {
                EmptyScreen(
                    stringRes = MR.strings.no_results_found,
                    modifier = Modifier.padding(contentPadding),
                )
                return@Scaffold
            }
            val listContentPadding = contentPadding + PaddingValues(bottom = 88.dp)
            val reorderableState = rememberReorderableLazyListState(lazyListState, listContentPadding) { from, to ->
                val fromIndex = selectedSources.indexOfFirst { it.id == from.key }
                val toIndex = selectedSources.indexOfFirst { it.id == to.key }
                if (fromIndex == -1 || toIndex == -1) return@rememberReorderableLazyListState
                viewModel.orderSource(fromIndex, toIndex)
            }

            FastScrollLazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = lazyListState,
                contentPadding = listContentPadding,
            ) {
                listOf(selectedSources, availableSources).fastForEachIndexed { listIndex, sources ->
                    val selectedSourceList = listIndex == 0
                    if (sources.isNotEmpty()) {
                        val headerPrefix = if (selectedSourceList) "selected" else "available"
                        item("$headerPrefix-header") {
                            Text(
                                text = stringResource(
                                    resource = if (selectedSourceList) {
                                        MR.strings.migrationConfigScreen_selectedHeader
                                    } else {
                                        MR.strings.migrationConfigScreen_availableHeader
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .padding(MaterialTheme.padding.medium)
                                    .animateItem(),
                            )
                        }
                    }
                    itemsIndexed(
                        items = sources,
                        key = { _, item -> if (selectedSourceList) item.id else "available-${item.id}" },
                    ) { index, item ->
                        SourceItemContainer(
                            firstItem = index == 0,
                            lastItem = index == (sources.size - 1),
                            source = item,
                            showLanguage = showLanguage,
                            dragEnabled = selectedSourceList && sources.size > 1,
                            state = reorderableState,
                            key = { if (selectedSourceList) it.id else "available-${it.id}" },
                            onClick = { viewModel.toggleSelection(item.id) },
                        )
                    }
                }
            }
        }

        if (migrationSheetOpen) {
            MigrationConfigScreenSheet(
                preferences = viewModel.sourcePreferences,
                onDismissRequest = { migrationSheetOpen = false },
                onStartMigration = { extraSearchQuery ->
                    migrationSheetOpen = false
                    continueMigration(openSheet = false, extraSearchQuery = extraSearchQuery)
                },
            )
        }
            }
        }
    }

    @Composable
    private fun LazyItemScope.SourceItemContainer(
        firstItem: Boolean,
        lastItem: Boolean,
        source: MigrationSource,
        showLanguage: Boolean,
        dragEnabled: Boolean,
        state: ReorderableLazyListState,
        key: (MigrationSource) -> Any,
        onClick: () -> Unit,
    ) {
        val shape = remember(firstItem, lastItem) {
            val top = if (firstItem) 12.dp else 0.dp
            val bottom = if (lastItem) 12.dp else 0.dp
            RoundedCornerShape(top, top, bottom, bottom)
        }

        ReorderableItem(
            state = state,
            key = key(source),
            enabled = dragEnabled,
        ) { _ ->
            ElevatedCard(
                shape = shape,
                modifier = Modifier
                    .padding(horizontal = MaterialTheme.padding.medium)
                    .animateItem(),
            ) {
                SourceItem(
                    source = source,
                    showLanguage = showLanguage,
                    dragEnabled = dragEnabled,
                    scope = this@ReorderableItem,
                    onClick = onClick,
                )
            }
        }

        if (!lastItem) {
            HorizontalDivider(modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium))
        }
    }

    @Composable
    private fun SourceItem(
        source: MigrationSource,
        showLanguage: Boolean,
        dragEnabled: Boolean,
        scope: ReorderableCollectionItemScope,
        onClick: () -> Unit,
    ) {
        ListItem(
            modifier = Modifier.clickable(onClick = onClick),
            trailingContent = if (dragEnabled) {
                {
                    Icon(
                        imageVector = Icons.Outlined.DragHandle,
                        contentDescription = null,
                        modifier = with(scope) {
                            Modifier.draggableHandle()
                        },
                    )
                }
            } else {
                null
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceIcon(source = source.source)
                Text(
                    text = source.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (showLanguage) {
                    Pill(
                        text = LocaleHelper.getShortDisplayName(source.shortLanguage, uppercase = true),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    class Model(
        val sourcePreferences: SourcePreferences = Injekt.get(),
        private val sourceManager: SourceManager = Injekt.get(),
        private val getManga: tachiyomi.domain.manga.interactor.GetManga = Injekt.get(),
        private val novelExtensionManager: eu.kanade.tachiyomi.extension.novel.NovelExtensionManager = Injekt.get(),
    ) : StateViewModel<Model.State>(State()) {

        private val sourcesComparator = { includedSources: List<Long> ->
            compareBy<MigrationSource>(
                { !it.isSelected },
                { includedSources.indexOf(it.id) },
                { with(it) { "$name ($shortLanguage)" } },
            )
        }

        private var initialized = false

        fun initSources(mangaIds: Collection<Long>) {
            if (initialized) return
            initialized = true
            viewModelScope.launchIO {
                loadSources(mangaIds)
                mutableState.update { it.copy(isLoading = false) }
            }
        }

        private fun updateSources(action: (List<MigrationSource>) -> List<MigrationSource>) {
            mutableState.update { state ->
                val updatedSources = action(state.sources)
                val includedSources = updatedSources.mapNotNull { if (!it.isSelected) null else it.id }
                state.copy(sources = updatedSources.sortedWith(sourcesComparator(includedSources)))
            }
            saveSources()
        }

        private fun isAnimeSource(source: eu.kanade.tachiyomi.source.Source): Boolean {
            if (source is eu.kanade.tachiyomi.animesource.AnimeSource) return true
            val clazz = source.javaClass
            if (clazz.name.contains("anime", ignoreCase = true)) return true
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                if (current.name.contains("anime", ignoreCase = true)) return true
                if (current.interfaces.any { it.name.contains("anime", ignoreCase = true) }) return true
                current = current.superclass
            }
            return false
        }

        private fun isNovelSource(source: eu.kanade.tachiyomi.source.Source): Boolean {
            if (source is eu.kanade.tachiyomi.source.INovelSource) return true
            if (source is eu.kanade.tachiyomi.novelsource.NovelSource) return true
            val clazz = source.javaClass
            if (clazz.name.contains("novel", ignoreCase = true)) return true
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                if (current.name.contains("novel", ignoreCase = true)) return true
                if (current.interfaces.any { it.name.contains("novel", ignoreCase = true) }) return true
                current = current.superclass
            }
            if (novelExtensionManager.installedExtensions.value.any { ext ->
                    ext.sources.any { it.id == source.id }
                }
            ) {
                return true
            }
            return false
        }

        private suspend fun loadSources(mangaIds: Collection<Long>) {
            val firstManga = mangaIds.firstOrNull()?.let { getManga.await(it) }
            val firstMangaSource = firstManga?.source?.let { sourceManager.getOrStub(it) }
            val isAnime = firstMangaSource?.let { isAnimeSource(it) } ?: false
            val isNovel = (firstMangaSource?.let { isNovelSource(it) } == true) ||
                (
                    firstManga?.source?.let { sid ->
                        novelExtensionManager.installedExtensions.value.any { ext -> ext.sources.any { it.id == sid } }
                    } == true
                    )

            val languages = sourcePreferences.enabledLanguages.get()
            val novelLanguages = sourcePreferences.enabledNovelLanguages.get()
            val animeLanguages = sourcePreferences.enabledAnimeLanguages.get()
            val pinnedSources = sourcePreferences.pinnedSources.get().mapNotNull { it.toLongOrNull() }
            val includedSources = sourcePreferences.migrationSources.get()
            val disabledSources = sourcePreferences.disabledSources.get()
                .mapNotNull { it.toLongOrNull() }

            val allSources = (
                sourceManager.getAll() +
                    novelExtensionManager.installedExtensions.value.flatMap { it.sources }
                ).distinctBy { it.id }

            val sources = allSources
                .asSequence()
                .filter {
                    it.id != tachiyomi.source.local.LocalSource.ID &&
                        it.id != eu.kanade.tachiyomi.source.TelegramSource.ID
                }
                .filter {
                    if (isNovel) {
                        novelLanguages.isEmpty() ||
                            it.lang.isBlank() ||
                            it.lang in novelLanguages ||
                            novelLanguages.any { enabled ->
                                val enabledCode = LocaleHelper.mapNovelLangToCode(enabled)
                                val sourceCode = LocaleHelper.mapNovelLangToCode(it.lang)
                                enabledCode == sourceCode ||
                                    (sourceCode.startsWith("pt") && enabledCode.startsWith("pt"))
                            }
                    } else if (isAnime) {
                        animeLanguages.isEmpty() || it.lang in animeLanguages || it.lang in languages
                    } else {
                        it.lang in languages
                    }
                }
                .filter { isAnimeSource(it) == isAnime && isNovelSource(it) == isNovel }
                .map {
                    val source = Source(
                        id = it.id,
                        lang = it.lang,
                        name = it.name,
                        supportsLatest = false,
                        isStub = false,
                        isNovel = isNovelSource(it),
                        isAnime = isAnimeSource(it),
                    )
                    MigrationSource(
                        source = source,
                        isSelected = when {
                            includedSources.isNotEmpty() -> source.id in includedSources
                            pinnedSources.isNotEmpty() -> source.id in pinnedSources
                            else -> source.id !in disabledSources
                        },
                    )
                }
                .toList()

            mutableState.update { state ->
                state.copy(sources = sources.sortedWith(sourcesComparator(includedSources)))
            }
        }

        fun toggleSelection(id: Long) {
            updateSources { sources ->
                sources.map { source ->
                    source.copy(isSelected = if (source.source.id == id) !source.isSelected else source.isSelected)
                }
            }
        }

        fun toggleSelection(config: SelectionConfig) {
            val pinnedSources = sourcePreferences.pinnedSources.get().mapNotNull { it.toLongOrNull() }
            val disabledSources = sourcePreferences.disabledSources.get().mapNotNull { it.toLongOrNull() }
            val isSelected: (Long) -> Boolean = {
                when (config) {
                    SelectionConfig.All -> true
                    SelectionConfig.None -> false
                    SelectionConfig.Pinned -> it in pinnedSources
                    SelectionConfig.Enabled -> it !in disabledSources
                }
            }
            updateSources { sources ->
                sources.map { source ->
                    source.copy(isSelected = isSelected(source.source.id))
                }
            }
        }

        fun orderSource(from: Int, to: Int) {
            updateSources {
                it.toMutableList()
                    .apply {
                        add(to, removeAt(from))
                    }
                    .toList()
            }
        }

        fun saveSources() {
            state.value.sources
                .filter { source -> source.isSelected }
                .map { source -> source.source.id }
                .let { sources -> sourcePreferences.migrationSources.set(sources) }
        }

        data class State(
            val isLoading: Boolean = true,
            val sources: List<MigrationSource> = emptyList(),
        )

        enum class SelectionConfig {
            All,
            None,
            Pinned,
            Enabled,
        }
    }

    data class MigrationSource(
        val source: Source,
        val isSelected: Boolean,
    ) {
        val id: Long
            inline get() = source.id

        val name: String
            inline get() = source.name

        val shortLanguage: String = LocaleHelper.getShortDisplayName(source.lang)
    }
}
