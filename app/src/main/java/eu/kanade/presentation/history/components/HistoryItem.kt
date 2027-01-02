package eu.kanade.presentation.history.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.history.HistoryUiModel
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.util.lang.toTimestampString
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.add_to_library
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.recent_anime_time
import tachiyomi.i18n.chapter_progress
import tachiyomi.i18n.completed
import tachiyomi.i18n.label_started
import tachiyomi.i18n.recent_manga_time
import tachiyomi.i18n.unread
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private val HistoryItemHeight = 96.dp

@Composable
fun HistoryItem(
    history: HistoryWithRelations,
    onClickCover: () -> Unit,
    onClickResume: () -> Unit,
    onClickDelete: () -> Unit,
    onClickFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    progressBadge: HistoryUiModel.ProgressBadge? = null,
    mediaKey: String? = null,
) {
    val sourceManager = remember { Injekt.get<SourceManager>() }
    val isVideo = remember(history.coverData.sourceId, mediaKey) {
        if (mediaKey != null) {
            mediaKey == "ANIME" || mediaKey == "STREAMING"
        } else {
            try {
                val fastBucket = sourceManager.getFastSourceBucket(history.coverData.sourceId)
                if (fastBucket != null) {
                    fastBucket == "Anime"
                } else {
                    val source = sourceManager.get(history.coverData.sourceId)
                    source is AnimeSource || source?.javaClass?.name?.contains("anime", ignoreCase = true) == true
                }
            } catch (e: Throwable) {
                false
            }
        }
    }
    Row(
        modifier = modifier
            .clickable(onClick = onClickResume)
            .heightIn(min = HistoryItemHeight)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Book(
            modifier = Modifier.height(80.dp),
            data = history.coverData,
            onClick = onClickCover,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = MaterialTheme.padding.medium, end = MaterialTheme.padding.small),
        ) {
            val textStyle = MaterialTheme.typography.bodyMedium
            Text(
                text = history.title,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = textStyle,
            )
            val readAt = remember(history.readAt) { history.readAt?.toTimestampString() ?: "" }
            val hasValidChapterNumber = history.chapterNumber.isFinite() && history.chapterNumber > -1.0
            Text(
                text = if (hasValidChapterNumber) {
                    val stringRes = if (isVideo) {
                        AYMR.strings.recent_anime_time
                    } else {
                        MR.strings.recent_manga_time
                    }
                    stringResource(
                        stringRes,
                        if (isVideo) {
                            formatEpisodeNumber(history.chapterNumber)
                        } else {
                            formatChapterNumber(history.chapterNumber)
                        },
                        readAt,
                    )
                } else {
                    readAt
                },
                modifier = Modifier.padding(top = 4.dp),
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val badgeText = when (progressBadge) {
                HistoryUiModel.ProgressBadge.Completed -> stringResource(MR.strings.completed)
                is HistoryUiModel.ProgressBadge.Watching ->
                    "${stringResource(MR.strings.label_started)} • ${progressBadge.timestamp}"
                is HistoryUiModel.ProgressBadge.Reading ->
                    "${stringResource(MR.strings.label_started)} • ${stringResource(MR.strings.chapter_progress, progressBadge.page)}"
                HistoryUiModel.ProgressBadge.NotStarted -> stringResource(MR.strings.unread)
                null -> null
            }
            if (!badgeText.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(
                        text = badgeText,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!history.coverData.isMangaFavorite) {
            IconButton(onClick = onClickFavorite) {
                Icon(
                    imageVector = Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(MR.strings.add_to_library),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        IconButton(onClick = onClickDelete) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = stringResource(MR.strings.action_delete),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun HistoryItemPreviews(
    @PreviewParameter(HistoryWithRelationsProvider::class)
    historyWithRelations: HistoryWithRelations,
) {
    TachiyomiPreviewTheme {
        Surface {
            HistoryItem(
                history = historyWithRelations,
                onClickCover = {},
                onClickResume = {},
                onClickDelete = {},
                onClickFavorite = {},
            )
        }
    }
}
