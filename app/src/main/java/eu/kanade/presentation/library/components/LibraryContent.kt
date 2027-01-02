package eu.kanade.presentation.library.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.presentation.components.TopMediaSelector
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.seconds

private val TrueSelectorVisibleState = mutableStateOf(true)

@Composable
fun LibraryContent(
    categories: List<Category>,
    searchQuery: String?,
    selection: Set<Long>,
    contentPadding: PaddingValues,
    currentPage: Int,
    hasActiveFilters: Boolean,
    hasCustomCategories: Boolean = true,
    showPageTabs: Boolean,
    selectedMedia: String = "Manga",
    onSelectMedia: (String) -> Unit = {},
    isMediaSelectorVisibleState: State<Boolean> = TrueSelectorVisibleState,
    onChangeCurrentPage: (Int) -> Unit,
    onClickManga: (Long) -> Unit,
    onContinueReadingClicked: ((LibraryManga) -> Unit)?,
    onToggleSelection: (Category, LibraryManga) -> Unit,
    onToggleRangeSelection: (Category, LibraryManga) -> Unit,
    onRefresh: () -> Boolean,
    onGlobalSearchClicked: () -> Unit,
    getItemCountForCategory: (Category) -> Int?,
    getDisplayMode: (Int) -> PreferenceMutableState<LibraryDisplayMode>,
    getColumnsForOrientation: (Boolean) -> PreferenceMutableState<Int>,
    getItemsForCategory: (Category) -> List<LibraryItem>,
) {
    val bgActive = LocalNoxBackgroundActive.current
    val headerBg = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.surface
    val density = LocalDensity.current
    var headerOverlayHeightPx by remember { mutableIntStateOf(0) }
    val headerOverlayHeightDp = with(density) { headerOverlayHeightPx.toDp() }
    val showMediaSelector = searchQuery == null
    val hasHeaderOverlay = showMediaSelector || (showPageTabs && categories.isNotEmpty())

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                top = contentPadding.calculateTopPadding(),
                start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
            )
            .clipToBounds(),
    ) {
        val pagerState = rememberPagerState(currentPage) { categories.size }

        val scope = rememberCoroutineScope()
        var isRefreshing by remember(pagerState.currentPage) { mutableStateOf(false) }

        if (showPageTabs && categories.isNotEmpty()) {
            LaunchedEffect(categories) {
                if (categories.size <= pagerState.currentPage) {
                    pagerState.scrollToPage(categories.size - 1)
                }
            }
        }

        PullRefresh(
            refreshing = isRefreshing,
            enabled = selection.isEmpty(),
            onRefresh = {
                val started = onRefresh()
                if (!started) return@PullRefresh
                scope.launch {
                    // Fake refresh status but hide it after a second as it's a long running task
                    isRefreshing = true
                    delay(1.seconds)
                    isRefreshing = false
                }
            },
        ) {
            val listBottomPadding = maxOf(
                contentPadding.calculateBottomPadding(),
                if (selection.isEmpty()) {
                    eu.kanade.presentation.layout.LocalHomeBottomBarPadding.current
                } else {
                    0.dp
                },
            )
            LibraryPager(
                state = pagerState,
                contentPadding = PaddingValues(
                    top = if (hasHeaderOverlay) headerOverlayHeightDp else 0.dp,
                    bottom = listBottomPadding,
                ),
                hasActiveFilters = hasActiveFilters,
                hasCustomCategories = hasCustomCategories,
                selection = selection,
                searchQuery = searchQuery,
                onGlobalSearchClicked = onGlobalSearchClicked,
                getCategoryForPage = { page -> categories[page] },
                getDisplayMode = getDisplayMode,
                getColumnsForOrientation = getColumnsForOrientation,
                getItemsForCategory = getItemsForCategory,
                onClickManga = { category, manga ->
                    if (selection.isNotEmpty()) {
                        onToggleSelection(category, manga)
                    } else {
                        onClickManga(manga.manga.id)
                    }
                },
                onLongClickManga = onToggleRangeSelection,
                onClickContinueReading = onContinueReadingClicked,
            )
        }

        if (hasHeaderOverlay) {
            LibraryHeaderOverlay(
                modifier = Modifier.align(Alignment.TopStart),
                visibleState = isMediaSelectorVisibleState,
                keepTabsPinned = searchQuery != null && showPageTabs && categories.isNotEmpty(),
                headerBg = headerBg,
                showMediaSelector = showMediaSelector,
                selectedMedia = selectedMedia,
                onSelectMedia = onSelectMedia,
                showPageTabs = showPageTabs && categories.isNotEmpty(),
                categories = categories,
                pagerState = pagerState,
                getItemCountForCategory = getItemCountForCategory,
                onTabItemClick = {
                    scope.launch {
                        pagerState.animateScrollToPage(it)
                    }
                },
                onHeightMeasured = { measured ->
                    if (headerOverlayHeightPx != measured) {
                        headerOverlayHeightPx = measured
                    }
                },
            )
        }

        LaunchedEffect(pagerState.currentPage) {
            onChangeCurrentPage(pagerState.currentPage)
        }
    }
}

@Composable
private fun LibraryHeaderOverlay(
    modifier: Modifier,
    visibleState: State<Boolean>,
    keepTabsPinned: Boolean,
    headerBg: Color,
    showMediaSelector: Boolean,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    showPageTabs: Boolean,
    categories: List<Category>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    getItemCountForCategory: (Category) -> Int?,
    onTabItemClick: (Int) -> Unit,
    onHeightMeasured: (Int) -> Unit,
) {
    // Isolate state read here so hiding the selector translates on the GPU layer without
    // resizing Scaffold.topBar or mutating LazyVerticalGrid contentPadding mid-scroll.
    val visible = keepTabsPinned || visibleState.value
    val slideProgress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "libraryHeaderOverlaySlide",
    )
    var measuredPx by remember { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds(),
    ) {
        Surface(
            color = headerBg,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (measuredPx != size.height) {
                        measuredPx = size.height
                        onHeightMeasured(size.height)
                    }
                }
                .graphicsLayer {
                    translationY = -measuredPx * (1f - slideProgress)
                    alpha = slideProgress
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (showMediaSelector) {
                    val uiPrefs = remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>() }
                    val hideMangas by uiPrefs.hideMangas.collectAsState()
                    val hideAnimes by uiPrefs.hideAnimes.collectAsState()
                    val hideNovels by uiPrefs.hideNovels.collectAsState()
                    val hideStreaming by uiPrefs.hideStreaming.collectAsState()
                    TopMediaSelector(
                        selectedMedia = selectedMedia,
                        onSelectMedia = onSelectMedia,
                        showAll = false,
                        showMangas = !hideMangas,
                        showAnimes = !hideAnimes,
                        showNovels = !hideNovels,
                        showStreaming = !hideStreaming,
                    )
                }
                if (showPageTabs) {
                    LibraryTabs(
                        categories = categories,
                        pagerState = pagerState,
                        getItemCountForCategory = getItemCountForCategory,
                        onTabItemClick = onTabItemClick,
                    )
                }
            }
        }
    }
}
