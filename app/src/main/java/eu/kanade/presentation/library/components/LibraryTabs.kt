package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import tachiyomi.domain.category.model.Category
import tachiyomi.presentation.core.components.material.TabText

@Composable
internal fun LibraryTabs(
    categories: List<Category>,
    pagerState: PagerState,
    getItemCountForCategory: (Category) -> Int?,
    onTabItemClick: (Int) -> Unit,
) {
    val layoutStyle = LocalAppLayoutStyle.current
    val bgActive = LocalNoxBackgroundActive.current
    val currentPageIndex = pagerState.currentPage.coerceAtMost(categories.lastIndex)
    val rowContainerColor = if (bgActive) {
        Color.Transparent
    } else {
        MaterialTheme.colorScheme.surface
    }

    when (layoutStyle) {
        AppLayoutStyle.KOMIKKU -> {
            Column(modifier = Modifier.zIndex(2f)) {
                PrimaryScrollableTabRow(
                    selectedTabIndex = currentPageIndex,
                    containerColor = rowContainerColor,
                    edgePadding = 8.dp,
                    divider = {},
                ) {
                    categories.forEachIndexed { index, category ->
                        Tab(
                            selected = currentPageIndex == index,
                            onClick = { onTabItemClick(index) },
                            text = {
                                TabText(
                                    text = category.visualName,
                                    badgeCount = getItemCountForCategory(category),
                                )
                            },
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
        AppLayoutStyle.NOX,
        AppLayoutStyle.TADAMI,
        AppLayoutStyle.YOKAI,
        AppLayoutStyle.MIHON,
        -> {
            val isTadami = layoutStyle == AppLayoutStyle.TADAMI
            val isYokai = layoutStyle == AppLayoutStyle.YOKAI
            val isNox = layoutStyle == AppLayoutStyle.NOX
            ScrollableTabRow(
                selectedTabIndex = currentPageIndex,
                containerColor = rowContainerColor,
                edgePadding = 12.dp,
                indicator = {},
                divider = {},
                modifier = Modifier.clipToBounds(),
            ) {
                categories.forEachIndexed { index, category ->
                    val selected = currentPageIndex == index
                    val shape = if (isTadami) RoundedCornerShape(12.dp) else CircleShape
                    val selectedBg = when {
                        isNox -> MaterialTheme.colorScheme.primaryContainer
                        isTadami -> MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                        isYokai -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    }
                    val selectedFg = when {
                        isNox -> MaterialTheme.colorScheme.onPrimaryContainer
                        isTadami -> MaterialTheme.colorScheme.primary
                        isYokai -> MaterialTheme.colorScheme.onTertiary
                        else -> MaterialTheme.colorScheme.onPrimary
                    }
                    val borderModifier = if (isTadami && selected) {
                        Modifier.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                            shape = shape,
                        )
                    } else {
                        Modifier
                    }

                    Tab(
                        selected = selected,
                        onClick = { onTabItemClick(index) },
                        selectedContentColor = selectedFg,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                            .clip(shape)
                            .then(borderModifier)
                            .background(
                                if (selected) selectedBg else Color.Transparent,
                            ),
                        text = {
                            TabText(
                                text = category.visualName,
                                badgeCount = getItemCountForCategory(category),
                            )
                        },
                    )
                }
            }
        }
    }
}
