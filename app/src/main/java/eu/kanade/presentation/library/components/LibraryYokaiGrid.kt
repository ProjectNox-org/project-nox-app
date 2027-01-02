package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.util.plus

private val YokaiCornerRadius = 6.dp
private val YokaiBadgeShape = RoundedCornerShape(4.dp)
private val YokaiSpacing = 4.dp
private val YokaiGridPadding = 4.dp
private val YokaiBadgePadding = 3.dp
private val YokaiTitlePadding = 4.dp

/**
 * Responsive column count for Yōkai cover-first grid across phones and wide tablets.
 */
internal fun calculateYokaiGridColumns(screenWidthDp: Int): Int {
    return (screenWidthDp / 115).coerceIn(3, 8)
}

/**
 * Denser, cover-first library layout: adaptive columns by screen width, 2:3 covers, small
 * corner radius and a compact title overlay on top of the cover.
 */
@Composable
internal fun LibraryYokaiGrid(
    items: List<LibraryItem>,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    onClick: (LibraryManga) -> Unit,
    onLongClick: (LibraryManga) -> Unit,
    onClickContinueReading: ((LibraryManga) -> Unit)?,
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val columns = calculateYokaiGridColumns(screenWidth)

    FastScrollLazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding + PaddingValues(YokaiGridPadding),
        verticalArrangement = Arrangement.spacedBy(YokaiSpacing),
        horizontalArrangement = Arrangement.spacedBy(YokaiSpacing),
    ) {
        globalSearchItem(searchQuery, onGlobalSearchClicked)

        items(
            items = items,
            key = { it.libraryManga.manga.id },
            contentType = { "library_yokai_grid_item" },
        ) { libraryItem ->
            val manga = libraryItem.libraryManga.manga
            YokaiGridItem(
                isSelected = manga.id in selection,
                title = manga.title,
                coverData = libraryItem.coverData,
                downloadCount = libraryItem.badges.downloadCount,
                unreadCount = libraryItem.badges.unreadCount,
                isLocal = libraryItem.badges.isLocal,
                sourceLanguage = libraryItem.badges.sourceLanguage,
                sourceId = manga.source,
                showSourceIcon = libraryItem.badges.showSourceIcon,
                onLongClick = { onLongClick(libraryItem.libraryManga) },
                onClick = { onClick(libraryItem.libraryManga) },
                onClickContinueReading = if (onClickContinueReading != null && libraryItem.unreadCount > 0) {
                    { onClickContinueReading(libraryItem.libraryManga) }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun YokaiGridItem(
    title: String,
    coverData: tachiyomi.domain.manga.model.MangaCover,
    downloadCount: Int,
    unreadCount: Long,
    isLocal: Boolean,
    sourceLanguage: String,
    sourceId: Long,
    showSourceIcon: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickContinueReading: (() -> Unit)?,
) {
    val shape = RoundedCornerShape(YokaiCornerRadius)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(MangaCover.Book.ratio)
            .clip(shape)
            .then(
                if (isSelected) {
                    Modifier.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.secondary,
                        shape = shape,
                    )
                } else {
                    Modifier
                },
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        MangaCover.Book(
            modifier = Modifier.fillMaxSize(),
            data = coverData,
            shape = shape,
        )

        if (downloadCount > 0 || unreadCount > 0) {
            BadgeGroup(
                modifier = Modifier
                    .padding(YokaiBadgePadding)
                    .align(Alignment.TopStart),
                shape = YokaiBadgeShape,
            ) {
                DownloadsBadge(count = downloadCount)
                UnreadBadge(count = unreadCount)
            }
        }

        if (isLocal || sourceLanguage.isNotEmpty() || showSourceIcon) {
            BadgeGroup(
                modifier = Modifier
                    .padding(YokaiBadgePadding)
                    .align(Alignment.TopEnd),
                shape = YokaiBadgeShape,
            ) {
                LanguageBadge(
                    isLocal = isLocal,
                    sourceLanguage = sourceLanguage,
                    sourceId = sourceId,
                    showSourceIcon = showSourceIcon,
                )
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.78f))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
                color = androidx.compose.ui.graphics.Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onClickContinueReading != null) {
                ContinueReadingButton(
                    size = 24.dp,
                    iconSize = 14.dp,
                    onClick = onClickContinueReading,
                    modifier = Modifier.padding(start = YokaiTitlePadding),
                )
            }
        }
    }
}
