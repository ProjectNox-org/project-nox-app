package eu.kanade.presentation.library.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.TopMediaSelector
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import eu.kanade.presentation.layout.LocalOpenYokaiOverflow
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active

@Composable
fun LibraryToolbar(
    hasActiveFilters: Boolean,
    selectedCount: Int,
    title: LibraryToolbarTitle,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
    onClickFilter: () -> Unit,
    onClickRefresh: () -> Unit,
    onClickGlobalUpdate: () -> Unit,
    onClickOpenRandomManga: () -> Unit,
    onClickOpenDuplicates: (() -> Unit)? = null,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior?,
    isMediaSelectorVisible: Boolean = true,
) = when {
    selectedCount > 0 -> LibrarySelectionToolbar(
        selectedCount = selectedCount,
        onClickUnselectAll = onClickUnselectAll,
        onClickSelectAll = onClickSelectAll,
        onClickInvertSelection = onClickInvertSelection,
    )
    else -> LibraryRegularToolbar(
        title = title,
        selectedMedia = selectedMedia,
        onSelectMedia = onSelectMedia,
        hasFilters = hasActiveFilters,
        searchQuery = searchQuery,
        onSearchQueryChange = onSearchQueryChange,
        onClickFilter = onClickFilter,
        onClickRefresh = onClickRefresh,
        onClickGlobalUpdate = onClickGlobalUpdate,
        onClickOpenRandomManga = onClickOpenRandomManga,
        onClickOpenDuplicates = onClickOpenDuplicates,
        scrollBehavior = scrollBehavior,
        isMediaSelectorVisible = isMediaSelectorVisible,
    )
}

@Composable
private fun LibraryRegularToolbar(
    title: LibraryToolbarTitle,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    hasFilters: Boolean,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    onClickFilter: () -> Unit,
    onClickRefresh: () -> Unit,
    onClickGlobalUpdate: () -> Unit,
    onClickOpenRandomManga: () -> Unit,
    onClickOpenDuplicates: (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior?,
    isMediaSelectorVisible: Boolean = true,
) {
    val layoutStyle = LocalAppLayoutStyle.current
    val openYokaiOverflow = LocalOpenYokaiOverflow.current
    val bgActive = LocalNoxBackgroundActive.current
    val pillAlpha = if (isSystemInDarkTheme()) 0.12f else 0.08f
    val headerBg = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.surface

    Surface(color = headerBg) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (layoutStyle == AppLayoutStyle.YOKAI && searchQuery == null) {
                YokaiPillLibraryHeader(
                    title = title,
                    hasFilters = hasFilters,
                    pillAlpha = pillAlpha,
                    onClickSearch = { onSearchQueryChange("") },
                    onClickFilter = onClickFilter,
                    onClickGlobalUpdate = onClickGlobalUpdate,
                    onClickRefresh = onClickRefresh,
                    onClickOpenRandomManga = onClickOpenRandomManga,
                    onClickOpenDuplicates = onClickOpenDuplicates,
                    onClickOverflowMenu = openYokaiOverflow,
                )
            } else {
                SearchToolbar(
                    titleContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title.text,
                                maxLines = 1,
                                modifier = Modifier.weight(1f, false),
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (title.numberOfManga != null) {
                                Pill(
                                    text = "${title.numberOfManga}",
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = pillAlpha),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    },
                    backgroundColor = if (bgActive) Color.Transparent else null,
                    searchQuery = searchQuery,
                    onChangeSearchQuery = onSearchQueryChange,
                    actions = {
                        val filterTint = if (hasFilters) MaterialTheme.colorScheme.active else LocalContentColor.current
                        val actionList = buildList {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_filter),
                                    icon = Icons.Outlined.FilterList,
                                    iconTint = filterTint,
                                    onClick = onClickFilter,
                                ),
                            )
                            if (openYokaiOverflow != null) {
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_open_more),
                                        onClick = openYokaiOverflow,
                                    ),
                                )
                            }
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_update_library),
                                    onClick = onClickGlobalUpdate,
                                ),
                            )
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_update_category),
                                    onClick = onClickRefresh,
                                ),
                            )
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_open_random_manga),
                                    onClick = onClickOpenRandomManga,
                                ),
                            )
                            if (onClickOpenDuplicates != null) {
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_manage_duplicates),
                                        onClick = onClickOpenDuplicates,
                                    ),
                                )
                            }
                        }
                        AppBarActions(actionList)
                        NoxProfileAvatarButton()
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
            AnimatedVisibility(
                visible = searchQuery == null && isMediaSelectorVisible,
                enter = expandVertically(animationSpec = tween(200)) + fadeIn(animationSpec = tween(150)),
                exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(animationSpec = tween(150)),
            ) {
                TopMediaSelector(
                    selectedMedia = selectedMedia,
                    onSelectMedia = onSelectMedia,
                )
            }
        }
    }
}

@Composable
private fun YokaiPillLibraryHeader(
    title: LibraryToolbarTitle,
    hasFilters: Boolean,
    pillAlpha: Float,
    onClickSearch: () -> Unit,
    onClickFilter: () -> Unit,
    onClickGlobalUpdate: () -> Unit,
    onClickRefresh: () -> Unit,
    onClickOpenRandomManga: () -> Unit,
    onClickOpenDuplicates: (() -> Unit)? = null,
    onClickOverflowMenu: (() -> Unit)?,
) {
    var showExtraMenu by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .statusBarsPadding()
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .height(50.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClickSearch)
                .padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = stringResource(MR.strings.action_search),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title.text,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (title.numberOfManga != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Pill(
                        text = "${title.numberOfManga}",
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = pillAlpha),
                        fontSize = 12.sp,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClickFilter) {
                    Icon(
                        imageVector = Icons.Outlined.FilterList,
                        contentDescription = stringResource(MR.strings.action_filter),
                        tint = if (hasFilters) MaterialTheme.colorScheme.active else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { showExtraMenu = true }) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(MR.strings.label_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DropdownMenu(
                        expanded = showExtraMenu,
                        onDismissRequest = { showExtraMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_update_library)) },
                            onClick = {
                                showExtraMenu = false
                                onClickGlobalUpdate()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_update_category)) },
                            onClick = {
                                showExtraMenu = false
                                onClickRefresh()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_open_random_manga)) },
                            onClick = {
                                showExtraMenu = false
                                onClickOpenRandomManga()
                            },
                        )
                        if (onClickOpenDuplicates != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(MR.strings.action_manage_duplicates)) },
                                onClick = {
                                    showExtraMenu = false
                                    onClickOpenDuplicates()
                                },
                            )
                        }
                        if (onClickOverflowMenu != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(MR.strings.action_open_more)) },
                                onClick = {
                                    showExtraMenu = false
                                    onClickOverflowMenu()
                                },
                            )
                        }
                    }
                }
                NoxProfileAvatarButton()
            }
        }
    }
}

@Composable
private fun LibrarySelectionToolbar(
    selectedCount: Int,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
) {
    AppBar(
        titleContent = { Text(text = "$selectedCount") },
        actions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = Icons.Outlined.SelectAll,
                        onClick = onClickSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = Icons.Outlined.FlipToBack,
                        onClick = onClickInvertSelection,
                    ),
                ),
            )
        },
        isActionMode = true,
        onCancelActionMode = onClickUnselectAll,
    )
}

@Immutable
data class LibraryToolbarTitle(
    val text: String,
    val numberOfManga: Int? = null,
)
