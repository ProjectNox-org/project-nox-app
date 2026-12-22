package eu.kanade.presentation.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_see_more
import tachiyomi.i18n.feed_configure
import tachiyomi.i18n.feed_customize_hint
import tachiyomi.i18n.feed_empty
import tachiyomi.i18n.feed_entries
import tachiyomi.i18n.feed_failed_sources
import tachiyomi.i18n.feed_load_more
import tachiyomi.i18n.feed_use_sources
import tachiyomi.i18n.in_library
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.i18n.feed_custom_fallback
import tachiyomi.i18n.feed_kind_latest
import tachiyomi.i18n.feed_kind_popular
import tachiyomi.i18n.feed_kind_search
import tachiyomi.i18n.feed_section_saved_prefix

@Composable
fun FeedScreen(
    state: FeedViewModel.State,
    contentPadding: PaddingValues,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenSource: (Long) -> Unit,
    onOpenManga: (Manga) -> Unit,
    onOpenSection: (FeedSection) -> Unit,
    onConfigure: () -> Unit,
    onUseEnabledSources: () -> Unit,
) {
    when (state) {
        FeedViewModel.State.Loading -> FeedSkeleton(contentPadding)
        is FeedViewModel.State.Success -> {
            val duplicateNames = remember(state.rows) {
                state.rows.groupingBy { it.sourceName }.eachCount().filterValues { it > 1 }.keys
            }
            PullRefresh(
                refreshing = state.isRefreshing,
                enabled = true,
                onRefresh = onRefresh,
                indicatorPadding = contentPadding,
            ) {
                if (state.rows.isEmpty()) {
                    if (state.isConfigured && state.searchQuery.isNullOrBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(contentPadding),
                        ) {
                            if (state.failedSources > 0) {
                                FeedFailureBanner(
                                    failedSources = state.failedSources,
                                    onRetry = onRefresh,
                                )
                            }
                            FeedEmptyState(
                                contentPadding = PaddingValues(0.dp),
                                onConfigure = onConfigure,
                                onUseEnabledSources = onUseEnabledSources,
                                message = stringResource(MR.strings.feed_empty),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(contentPadding),
                        ) {
                            if (state.failedSources > 0) {
                                FeedFailureBanner(
                                    failedSources = state.failedSources,
                                    onRetry = onRefresh,
                                )
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                EmptyScreen(
                                    stringRes = MR.strings.feed_empty,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            if (state.hasMore) {
                                FeedLoadMoreFooter(
                                    state = state,
                                    onLoadMore = onLoadMore,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = contentPadding,
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                    ) {
                        if (state.failedSources > 0) {
                            item(key = "feed_failure_banner", contentType = "feed_banner") {
                                FeedFailureBanner(
                                    failedSources = state.failedSources,
                                    onRetry = onRefresh,
                                )
                            }
                        }
                        items(state.rows, key = { it.rowKey }, contentType = { "feed_row" }) { row ->
                            val headerTitle = if (row.sourceName in duplicateNames && row.sourceLang.isNotBlank()) {
                                "${row.sourceName} (${row.sourceLang.uppercase()})"
                            } else {
                                row.sourceName
                            }
                            val section = row.section
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (section != null) onOpenSection(section) else onOpenSource(row.sourceId)
                                        }
                                        .padding(horizontal = MaterialTheme.padding.medium, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SourceIcon(
                                        source = row.source,
                                        modifier = Modifier.size(28.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = headerTitle,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (section != null) {
                                            Text(
                                                text = section.label(),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (section != null) {
                                            stringResource(MR.strings.action_see_more)
                                        } else {
                                            stringResource(MR.strings.feed_entries, row.entries.size)
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (section != null) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = if (section != null) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                                ) {
                                    items(
                                        // Sources can repeat an entry; the url is the stable identity.
                                        row.entries.distinctBy { it.url },
                                        key = { "${row.rowKey}_${it.url}" },
                                        contentType = { "feed_card" },
                                    ) { manga ->
                                        FeedCard(
                                            manga = manga,
                                            inLibrary = "${row.sourceId}|${manga.url}" in state.libraryKeys,
                                            onClick = { onOpenManga(manga) },
                                        )
                                    }
                                }
                            }
                        }
                        if (state.hasMore || state.isLoadingMore) {
                            item(key = "feed_load_more", contentType = "feed_footer") {
                                FeedLoadMoreFooter(
                                    state = state,
                                    onLoadMore = onLoadMore,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedFailureBanner(
    failedSources: Int,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(MR.strings.feed_failed_sources, failedSources),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text(stringResource(MR.strings.action_retry))
            }
        }
    }
}

@Composable
private fun FeedLoadMoreFooter(
    state: FeedViewModel.State.Success,
    onLoadMore: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp, horizontal = MaterialTheme.padding.medium),
        contentAlignment = Alignment.Center,
    ) {
        OutlinedButton(
            onClick = onLoadMore,
            enabled = !state.isLoadingMore,
        ) {
            if (state.isLoadingMore) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                stringResource(
                    MR.strings.feed_load_more,
                    state.loadedSourcesCount,
                    state.totalSourcesCount,
                ),
            )
        }
    }
}

@Composable
private fun FeedCard(manga: Manga, inLibrary: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(112.dp)
            .clickable(onClick = onClick),
    ) {
        Box {
            MangaCover.Book(
                // The cover reads the favourite flag to tint the placeholder the same way the
                // library and browse screens do.
                data = if (inLibrary) manga.copy(favorite = true) else manga,
                modifier = Modifier.fillMaxWidth(),
            )
            if (inLibrary) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                        .padding(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BookmarkAdded,
                        contentDescription = stringResource(MR.strings.in_library),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Text(
            text = manga.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun FeedSection.label(): String = when (kind) {
    FeedSectionKind.POPULAR -> stringResource(MR.strings.feed_kind_popular)
    FeedSectionKind.LATEST -> stringResource(MR.strings.feed_kind_latest)
    FeedSectionKind.SEARCH -> "${stringResource(MR.strings.feed_kind_search)}: $query"
    FeedSectionKind.SAVED_SEARCH -> {
        val targetName = savedSearchName?.takeIf { it.isNotBlank() }
            ?: query.ifBlank { stringResource(MR.strings.feed_custom_fallback) }
        stringResource(MR.strings.feed_section_saved_prefix, targetName)
    }
}

@Composable
private fun FeedEmptyState(
    contentPadding: PaddingValues,
    onConfigure: () -> Unit,
    onUseEnabledSources: () -> Unit,
    message: String? = null,
) {
    val resolvedMessage = message ?: stringResource(MR.strings.feed_customize_hint)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(contentPadding)
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            modifier = Modifier.height(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = resolvedMessage,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        FilledTonalButton(onClick = onConfigure) {
            Text(text = stringResource(MR.strings.feed_configure))
        }
        OutlinedButton(onClick = onUseEnabledSources) {
            Text(text = stringResource(MR.strings.feed_use_sources))
        }
    }
}

@Composable
private fun FeedSkeleton(contentPadding: PaddingValues) {
    LazyColumn(
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        items(3) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.medium)
                        .height(20.dp)
                        .fillMaxWidth(0.4f)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    items(4) {
                        Box(
                            modifier = Modifier
                                .width(112.dp)
                                .height(160.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                    }
                }
            }
        }
    }
}
