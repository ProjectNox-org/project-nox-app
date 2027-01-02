package eu.kanade.presentation.updates

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import tachiyomi.i18n.updates_summary_series
import tachiyomi.i18n.updates_summary_series_plural
import tachiyomi.i18n.updates_summary_chapters
import tachiyomi.i18n.updates_summary_chapters_plural
import tachiyomi.i18n.updates_group_episodes_count
import tachiyomi.i18n.updates_group_episodes_plural
import tachiyomi.i18n.updates_group_chapters_count
import tachiyomi.i18n.updates_group_chapters_plural
import tachiyomi.i18n.label_new
import tachiyomi.i18n.unread
import tachiyomi.i18n.chapter_progress
import tachiyomi.i18n.aniyomi.episode_progress_no_total
import tachiyomi.i18n.aniyomi.action_mark_as_unseen
import tachiyomi.i18n.aniyomi.action_mark_as_seen
import tachiyomi.i18n.action_update_library
import tachiyomi.i18n.action_mark_as_unread
import tachiyomi.i18n.action_mark_as_read
import tachiyomi.i18n.action_filter_bookmarked
import me.saket.swipe.SwipeAction
import me.saket.swipe.SwipeableActionsBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadIndicator
import eu.kanade.presentation.manga.components.DotSeparatorText
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.formatTime
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.episode_prefix

private const val NEW_BADGE_WINDOW_MS = 24L * 60L * 60L * 1000L

internal fun LazyListScope.updatesSummaryItem(
    lastUpdated: Long,
    chapterCount: Int,
    seriesCount: Int,
    onUpdate: (() -> Unit)? = null,
) {
    item(key = "updates-summary") {
        Surface(
            modifier = Modifier
                .animateItem(fadeInSpec = null, fadeOutSpec = null)
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pluralStringResource(MR.plurals.updates_summary_chapters_plural, chapterCount, chapterCount),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = pluralStringResource(
                            MR.plurals.updates_summary_series_plural,
                            seriesCount,
                            seriesCount,
                            relativeTimeSpanString(lastUpdated),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onUpdate != null) {
                    TextButton(onClick = onUpdate) {
                        Text(text = stringResource(MR.strings.action_update_library))
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.updatesUiItems(
    uiModels: List<UpdatesUiModel>,
    selectionMode: Boolean,
    entryMediaTypes: Map<Long, tachiyomi.domain.merge.model.ContentType> = emptyMap(),
    onUpdateSelected: (UpdatesItem, Boolean, Boolean) -> Unit,
    onClickCover: (UpdatesItem) -> Unit,
    onClickUpdate: (UpdatesItem) -> Unit,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onDeleteChapter: ((List<UpdatesItem>) -> Unit)? = null,
    onToggleRead: ((UpdatesItem) -> Unit)? = null,
    onToggleGroupRead: ((List<UpdatesItem>) -> Unit)? = null,
    onToggleExpand: ((String) -> Unit)? = null,
) {
    items(
        items = uiModels,
        contentType = {
            when (it) {
                is UpdatesUiModel.Header -> "header"
                is UpdatesUiModel.GroupHeader -> "groupHeader"
                is UpdatesUiModel.Item -> if (it.isGroupedChild) "groupedChild" else "item"
            }
        },
        key = {
            when (it) {
                is UpdatesUiModel.Header -> "updatesHeader-${it.date}"
                is UpdatesUiModel.GroupHeader -> "updatesGroup-${it.groupKey}"
                is UpdatesUiModel.Item -> "updates-${it.item.update.mangaId}-${it.item.update.chapterId}"
            }
        },
    ) { item ->
        when (item) {
            is UpdatesUiModel.Header -> {
                ListGroupHeader(
                    modifier = Modifier.animateItem(),
                    text = relativeDateText(item.date),
                )
            }
            is UpdatesUiModel.GroupHeader -> {
                val firstItem = item.firstItem
                val sourceManager = remember { Injekt.get<SourceManager>() }
                val isAnime = remember(firstItem.update.sourceId, entryMediaTypes[firstItem.update.mangaId]) {
                    val key = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                        sourceId = firstItem.update.sourceId,
                        storedContentType = entryMediaTypes[firstItem.update.mangaId],
                        sourceManager = sourceManager,
                    )
                    key == "ANIME" || key == "STREAMING"
                }
                UpdatesGroupHeaderItem(
                    modifier = Modifier.animateItem(),
                    group = item,
                    sourceName = firstItem.sourceName,
                    isAnime = isAnime,
                    selectionMode = selectionMode,
                    onClickCover = { onClickCover(firstItem) }.takeIf { !selectionMode },
                    onToggleExpand = {
                        if (selectionMode) {
                            val shouldSelect = item.items.any { !it.selected }
                            item.items.forEach { child ->
                                if (child.selected != shouldSelect) {
                                    onUpdateSelected(child, shouldSelect, false)
                                }
                            }
                        } else {
                            onToggleExpand?.invoke(item.groupKey)
                        }
                    },
                    onLongClick = {
                        val shouldSelect = item.items.any { !it.selected }
                        item.items.forEach { child ->
                            if (child.selected != shouldSelect) {
                                onUpdateSelected(child, shouldSelect, false)
                            }
                        }
                    },
                    onToggleGroupRead = if (!selectionMode && onToggleGroupRead != null) {
                        { onToggleGroupRead(item.items) }
                    } else {
                        null
                    },
                )
            }
            is UpdatesUiModel.Item -> {
                val updatesItem = item.item
                val sourceManager = remember { Injekt.get<SourceManager>() }
                val isAnime = remember(updatesItem.update.sourceId, entryMediaTypes[updatesItem.update.mangaId]) {
                    val key = eu.kanade.domain.ui.MediaVisibility.resolveContentTypeFilterKey(
                        sourceId = updatesItem.update.sourceId,
                        storedContentType = entryMediaTypes[updatesItem.update.mangaId],
                        sourceManager = sourceManager,
                    )
                    key == "ANIME" || key == "STREAMING"
                }
                val sourceName = remember(updatesItem.update.sourceId) {
                    runCatching {
                        sourceManager.getOrStub(updatesItem.update.sourceId).name
                    }.getOrDefault("")
                }
                UpdatesUiItem(
                    modifier = Modifier.animateItem(),
                    update = updatesItem.update,
                    sourceName = updatesItem.sourceName.ifBlank { sourceName },
                    selected = updatesItem.selected,
                    isAnime = isAnime,
                    isGroupedChild = item.isGroupedChild,
                    readProgress = updatesItem.update.lastPageRead
                        .takeIf { !updatesItem.update.read && it > 0L }
                        ?.let {
                            if (isAnime) {
                                stringResource(
                                    AYMR.strings.episode_progress_no_total,
                                    formatTime(it),
                                )
                            } else {
                                stringResource(
                                    MR.strings.chapter_progress,
                                    it + 1,
                                )
                            }
                        },
                    onLongClick = {
                        onUpdateSelected(updatesItem, !updatesItem.selected, true)
                    },
                    onClick = {
                        when {
                            selectionMode -> onUpdateSelected(updatesItem, !updatesItem.selected, false)
                            else -> onClickUpdate(updatesItem)
                        }
                    },
                    onClickCover = { onClickCover(updatesItem) }.takeIf { !selectionMode && !item.isGroupedChild },
                    onDownloadChapter = { action: ChapterDownloadAction ->
                        onDownloadChapter(listOf(updatesItem), action)
                    }.takeIf { !selectionMode },
                    onDeleteChapter = if (!selectionMode && onDeleteChapter != null) {
                        { onDeleteChapter(listOf(updatesItem)) }
                    } else {
                        null
                    },
                    onToggleRead = if (!selectionMode && onToggleRead != null) {
                        { onToggleRead(updatesItem) }
                    } else {
                        null
                    },
                    downloadStateProvider = updatesItem.downloadStateProvider,
                    downloadProgressProvider = updatesItem.downloadProgressProvider,
                )
            }
        }
    }
}

@Composable
private fun UpdatesGroupHeaderItem(
    group: UpdatesUiModel.GroupHeader,
    sourceName: String,
    isAnime: Boolean,
    selectionMode: Boolean,
    onClickCover: (() -> Unit)?,
    onToggleExpand: () -> Unit,
    onLongClick: () -> Unit,
    onToggleGroupRead: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val first = group.firstItem.update
    val allRead = group.items.all { it.update.read }
    val anySelected = group.items.any { it.selected }
    val textAlpha = if (allRead) DISABLED_ALPHA else 1f
    val unreadCount = group.items.count { !it.update.read }

    Row(
        modifier = modifier
            .selectedBackground(anySelected)
            .combinedClickable(
                onClick = onToggleExpand,
                onLongClick = {
                    onLongClick()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
            )
            .height(60.dp)
            .padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Square(
            modifier = Modifier
                .padding(vertical = 6.dp)
                .fillMaxHeight(),
            data = first.coverData,
            onClick = onClickCover,
        )

        Column(
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            Text(
                text = first.mangaTitle,
                maxLines = 1,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.copy(alpha = textAlpha),
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (unreadCount > 0) {
                    Icon(
                        imageVector = Icons.Filled.Circle,
                        contentDescription = stringResource(MR.strings.unread),
                        modifier = Modifier
                            .height(8.dp)
                            .padding(end = 4.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = if (isAnime) {
                        pluralStringResource(MR.plurals.updates_group_episodes_plural, group.items.size, group.items.size)
                    } else {
                        pluralStringResource(MR.plurals.updates_group_chapters_plural, group.items.size, group.items.size)
                    },
                    maxLines = 1,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = textAlpha),
                    overflow = TextOverflow.Ellipsis,
                )
                if (sourceName.isNotBlank()) {
                    DotSeparatorText()
                    Text(
                        text = sourceName,
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = textAlpha),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (onToggleGroupRead != null) {
            IconButton(
                onClick = onToggleGroupRead,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = if (allRead) Icons.Outlined.RemoveDone else Icons.Outlined.Done,
                    contentDescription = stringResource(
                        when {
                            isAnime && allRead -> AYMR.strings.action_mark_as_unseen
                            isAnime -> AYMR.strings.action_mark_as_seen
                            allRead -> MR.strings.action_mark_as_unread
                            else -> MR.strings.action_mark_as_read
                        },
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (!selectionMode) {
            Icon(
                imageVector = if (group.isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun UpdatesUiItem(
    update: UpdatesWithRelations,
    sourceName: String = "",
    selected: Boolean,
    readProgress: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickCover: (() -> Unit)?,
    onDownloadChapter: ((ChapterDownloadAction) -> Unit)?,
    onDeleteChapter: (() -> Unit)? = null,
    onToggleRead: (() -> Unit)? = null,
    // Download Indicator
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    modifier: Modifier = Modifier,
    isAnime: Boolean = false,
    isGroupedChild: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val textAlpha = if (update.read) DISABLED_ALPHA else 1f
    val epPrefix = stringResource(MR.strings.episode_prefix)
    val displayName = remember(update.chapterName, isAnime, epPrefix) {
        if (isAnime) {
            val replaced = update.chapterName
                .replace(Regex("(?i)^(?:cap[íi]tulo|cap\\.?|chapter)\\s*"), "$epPrefix ")
                .replace(Regex("(?i)\\b(?:cap[íi]tulo|cap\\.?|chapter)\\b"), epPrefix)
            if (replaced == update.chapterName && update.chapterName.trim().matches(Regex("^\\d+(?:\\.\\d+)?$"))) {
                "$epPrefix ${update.chapterName.trim()}"
            } else {
                replaced
            }
        } else {
            update.chapterName
        }
    }

    val startSwipeActions = if (onToggleRead != null) {
        listOf(
            SwipeAction(
                icon = {
                    Icon(
                        imageVector = if (update.read) Icons.Outlined.RemoveDone else Icons.Outlined.Done,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(16.dp),
                    )
                },
                background = MaterialTheme.colorScheme.primaryContainer,
                onSwipe = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggleRead()
                },
            ),
        )
    } else {
        emptyList()
    }
    val endSwipeActions = if (onDownloadChapter != null) {
        val currentState = downloadStateProvider()
        val isDownloaded = currentState == Download.State.DOWNLOADED
        val isQueuedOrActive = currentState == Download.State.QUEUE || currentState == Download.State.DOWNLOADING
        if (isDownloaded && onDeleteChapter != null) {
            listOf(
                SwipeAction(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(16.dp),
                        )
                    },
                    background = MaterialTheme.colorScheme.secondaryContainer,
                    onSwipe = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDeleteChapter()
                    },
                ),
            )
        } else if (!isDownloaded && !isQueuedOrActive) {
            listOf(
                SwipeAction(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(16.dp),
                        )
                    },
                    background = MaterialTheme.colorScheme.secondaryContainer,
                    onSwipe = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDownloadChapter(ChapterDownloadAction.START)
                    },
                ),
            )
        } else {
            emptyList()
        }
    } else {
        emptyList()
    }

    SwipeableActionsBox(
        modifier = modifier,
        startActions = startSwipeActions,
        endActions = endSwipeActions,
        swipeThreshold = 80.dp,
    ) {
        Row(
            modifier = Modifier
                .selectedBackground(selected)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        onLongClick()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                )
                .height(if (isGroupedChild) 46.dp else 56.dp)
                .padding(
                    start = if (isGroupedChild) 56.dp else MaterialTheme.padding.medium,
                    end = MaterialTheme.padding.medium,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        if (!isGroupedChild) {
            MangaCover.Square(
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .fillMaxHeight(),
                data = update.coverData,
                onClick = onClickCover,
            )
        }

        Column(
            modifier = Modifier
                .padding(horizontal = if (isGroupedChild) MaterialTheme.padding.small else MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            if (!isGroupedChild) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = update.mangaTitle,
                        maxLines = 1,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalContentColor.current.copy(alpha = textAlpha),
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val isNew = !update.read && (System.currentTimeMillis() - update.dateFetch) < NEW_BADGE_WINDOW_MS
                    if (isNew) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = stringResource(MR.strings.label_new),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                var textHeight by remember { mutableIntStateOf(0) }
                if (!update.read) {
                    Icon(
                        imageVector = Icons.Filled.Circle,
                        contentDescription = stringResource(MR.strings.unread),
                        modifier = Modifier
                            .height(8.dp)
                            .padding(end = 4.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                if (update.bookmark) {
                    Icon(
                        imageVector = Icons.Filled.Bookmark,
                        contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                        modifier = Modifier
                            .sizeIn(
                                maxHeight = if (textHeight > 0) {
                                    with(LocalDensity.current) { (textHeight.toDp() - 2.dp).coerceAtLeast(8.dp) }
                                } else {
                                    14.dp
                                },
                            ),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                }
                Text(
                    text = displayName,
                    maxLines = 1,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(alpha = textAlpha),
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { textHeight = it.size.height },
                    modifier = Modifier
                        .weight(weight = 1f, fill = false),
                )
                if (readProgress != null) {
                    DotSeparatorText()
                    Text(
                        text = readProgress,
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalContentColor.current.copy(alpha = DISABLED_ALPHA),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (sourceName.isNotBlank()) {
                    DotSeparatorText()
                    Text(
                        text = sourceName,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = textAlpha),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (onToggleRead != null) {
            IconButton(
                onClick = onToggleRead,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = if (update.read) Icons.Outlined.RemoveDone else Icons.Outlined.Done,
                    contentDescription = stringResource(
                        when {
                            isAnime && update.read -> AYMR.strings.action_mark_as_unseen
                            isAnime -> AYMR.strings.action_mark_as_seen
                            update.read -> MR.strings.action_mark_as_unread
                            else -> MR.strings.action_mark_as_read
                        },
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        ChapterDownloadIndicator(
            enabled = onDownloadChapter != null,
            modifier = Modifier.padding(start = 4.dp),
            downloadStateProvider = downloadStateProvider,
            downloadProgressProvider = downloadProgressProvider,
            onClick = { onDownloadChapter?.invoke(it) },
        )
    }
    }
}
