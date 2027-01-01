package eu.kanade.presentation.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.layout.LocalOpenYokaiOverflow
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import kotlinx.coroutines.launch
import tachiyomi.i18n.label_more
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.TabText
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TabbedScreen(
    titleRes: StringResource? = null,
    title: String? = null,
    tabs: List<TabContent>,
    state: PagerState = rememberPagerState { tabs.size },
    searchQuery: String? = null,
    onChangeSearchQuery: (String?) -> Unit = {},
    navigationIcon: (@Composable () -> Unit)? = null,
    topContent: (@Composable () -> Unit)? = null,
    nestedScrollConnection: NestedScrollConnection? = null,
    isTopContentVisible: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val bgActive = LocalNoxBackgroundActive.current
    val openYokaiOverflow = LocalOpenYokaiOverflow.current

    Scaffold(
        modifier = if (nestedScrollConnection != null) Modifier.nestedScroll(nestedScrollConnection) else Modifier,
        containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = {
            val safePage = state.currentPage.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
            val tab = tabs[safePage]
            val searchEnabled = tab.searchEnabled

            Surface(
                color = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.surface,
                tonalElevation = if (bgActive) 0.dp else 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    SearchToolbar(
                        titleContent = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                navigationIcon?.invoke()
                                AppBarTitle(title ?: titleRes?.let { stringResource(it) })
                            }
                        },
                        backgroundColor = if (bgActive) Color.Transparent else null,
                        searchEnabled = searchEnabled,
                        searchQuery = if (searchEnabled) searchQuery else null,
                        onChangeSearchQuery = onChangeSearchQuery,
                        actions = {
                            val actionsWithOverflow = if (openYokaiOverflow != null) {
                                tab.actions + AppBar.Action(
                                    title = stringResource(tachiyomi.i18n.MR.strings.label_more),
                                    icon = Icons.Outlined.MoreVert,
                                    onClick = openYokaiOverflow,
                                )
                            } else {
                                tab.actions
                            }
                            AppBarActions(actionsWithOverflow)
                        },
                    )
                    if (topContent != null) {
                        AnimatedVisibility(
                            visible = searchQuery == null && isTopContentVisible,
                            enter = expandVertically(animationSpec = tween(200)) + fadeIn(animationSpec = tween(150)),
                            exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(animationSpec = tween(150)),
                        ) {
                            topContent()
                        }
                    }
                    if (bgActive) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.14f))
                    } else {
                        HorizontalDivider()
                    }
                }
            }
        },
        snackbarHost = { NoxSnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .padding(
                    top = contentPadding.calculateTopPadding(),
                    start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                    end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
                )
                .clipToBounds(),
        ) {
            val tabBarModifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (bgActive) {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                )
                .border(
                    width = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(14.dp),
                )
                .zIndex(1f)

            BoxWithConstraints(modifier = tabBarModifier) {
                val barWidth = maxWidth
                ProvideTextStyle(value = MaterialTheme.typography.titleSmall) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .widthIn(min = barWidth)
                            .padding(horizontal = 3.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        tabs.forEachIndexed { index, tab ->
                            val selected = state.currentPage == index
                            val contentColor = when {
                                selected && isDarkSurface -> MaterialTheme.colorScheme.tertiary
                                selected -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            CompositionLocalProvider(LocalContentColor provides contentColor) {
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 30.dp)
                                        .padding(horizontal = 2.dp, vertical = 2.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .then(
                                            if (selected) {
                                                Modifier.border(
                                                    width = 1.dp,
                                                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f),
                                                    shape = RoundedCornerShape(10.dp),
                                                )
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .background(
                                            if (selected) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f)
                                            } else {
                                                Color.Transparent
                                            },
                                        )
                                        .clickable(role = Role.Tab) {
                                            scope.launch { state.animateScrollToPage(index) }
                                        }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TabText(
                                        text = tab.titleOverride ?: stringResource(tab.titleRes),
                                        badgeCount = tab.badgeNumber,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val homeBottomPadding = eu.kanade.presentation.layout.LocalHomeBottomBarPadding.current
            val resolvedBottomPadding = maxOf(contentPadding.calculateBottomPadding(), homeBottomPadding)
            HorizontalPager(
                modifier = Modifier.fillMaxSize(),
                state = state,
                verticalAlignment = Alignment.Top,
            ) { page ->
                if (page in tabs.indices) {
                    tabs[page].content(
                        PaddingValues(bottom = resolvedBottomPadding),
                        snackbarHostState,
                    )
                }
            }
        }
    }
}

data class TabContent(
    val titleRes: StringResource,
    val badgeNumber: Int? = null,
    val searchEnabled: Boolean = false,
    val actions: List<AppBar.AppBarAction> = listOf(),
    val titleOverride: String? = null,
    val content: @Composable (contentPadding: PaddingValues, snackbarHostState: SnackbarHostState) -> Unit,
)
