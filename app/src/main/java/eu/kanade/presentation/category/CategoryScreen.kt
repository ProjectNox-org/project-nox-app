package eu.kanade.presentation.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.category.components.CategoryFloatingActionButton
import eu.kanade.presentation.category.components.CategoryListItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.MediaFilterChips
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.tachiyomi.ui.category.CategoryScreenState
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryMediaFilter
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_edit_categories
import tachiyomi.i18n.information_empty_category
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus

@Composable
fun CategoryScreen(
    state: CategoryScreenState.Success,
    onClickCreate: () -> Unit,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    navigateUp: () -> Unit,
) {
    val lazyListState = rememberLazyListState()
    val bgActive = LocalNoxBackgroundActive.current
    Scaffold(
        containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.action_edit_categories),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
                backgroundColor = if (bgActive) Color.Transparent else null,
            )
        },
        floatingActionButton = {
            CategoryFloatingActionButton(
                lazyListState = lazyListState,
                onCreate = onClickCreate,
            )
        },
    ) { paddingValues ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.information_empty_category,
                modifier = Modifier.padding(paddingValues),
            )
            return@Scaffold
        }

        CategoryContent(
            categories = state.categories,
            lazyListState = lazyListState,
            paddingValues = paddingValues,
            onClickRename = onClickRename,
            onClickDelete = onClickDelete,
            onChangeOrder = onChangeOrder,
        )
    }
}

@Composable
private fun CategoryContent(
    categories: List<Category>,
    lazyListState: LazyListState,
    paddingValues: PaddingValues,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
) {
    val mediaVisibility by eu.kanade.domain.ui.rememberMediaVisibility()
    // Filter by media type, like the library tabs. "All" keeps the original single-list behavior.
    var mediaFilter by rememberSaveable { mutableStateOf<Category.MediaType?>(null) }
    LaunchedEffect(mediaVisibility) {
        val current = mediaFilter
        if (current != null && !mediaVisibility.isVisible(current)) {
            mediaFilter = null
        } else if (current == null && mediaVisibility.visibleFilterKeys.size <= 1) {
            mediaFilter = Category.MediaType.valueOf(mediaVisibility.visibleFilterKeys.first())
        }
    }
    val visibleCategories = remember(categories, mediaFilter, mediaVisibility) {
        val base = CategoryMediaFilter.filter(categories, mediaFilter)
        base.filter { cat -> mediaVisibility.isVisible(cat.mediaType) }
    }

    val categoriesState = remember(mediaFilter) { visibleCategories.toMutableStateList() }
    val listContentPadding = PaddingValues(bottom = paddingValues.calculateBottomPadding() + 88.dp) +
        topSmallPaddingValues +
        PaddingValues(horizontal = MaterialTheme.padding.medium)
    val reorderableState = rememberReorderableLazyListState(lazyListState, listContentPadding) { from, to ->
        val visibleBefore = categoriesState.toList()
        val item = categoriesState.removeAt(from.index)
        categoriesState.add(to.index, item)
        // The repository orders every media type together, so translate the drag to a global index.
        val globalIndex = CategoryMediaFilter.globalIndexForMove(
            all = categories,
            visibleBefore = visibleBefore,
            moved = item,
            targetIndex = to.index,
        )
        onChangeOrder(item, globalIndex)
    }

    LaunchedEffect(visibleCategories) {
        if (!reorderableState.isAnyItemDragging) {
            categoriesState.clear()
            categoriesState.addAll(visibleCategories)
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                top = paddingValues.calculateTopPadding(),
                start = paddingValues.calculateStartPadding(layoutDirection),
                end = paddingValues.calculateEndPadding(layoutDirection),
            ),
    ) {
        MediaFilterChips(
            selectedMedia = mediaFilter?.name ?: "ALL",
            onSelectMedia = { key ->
                mediaFilter = if (key == "ALL") null else Category.MediaType.valueOf(key)
            },
            visibility = mediaVisibility,
        )
        if (categoriesState.isEmpty()) {
            EmptyScreen(
                stringRes = MR.strings.information_empty_category,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = paddingValues.calculateBottomPadding() + 88.dp),
            )
            return@Column
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = lazyListState,
            contentPadding = listContentPadding,
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            items(
                items = categoriesState,
                key = { category -> category.key },
            ) { category ->
                ReorderableItem(reorderableState, category.key) {
                    CategoryListItem(
                        modifier = Modifier.animateItem(),
                        category = category,
                        onRename = { onClickRename(category) },
                        onDelete = { onClickDelete(category) },
                    )
                }
            }
        }
    }
}

private val Category.key inline get() = "category-$id"
