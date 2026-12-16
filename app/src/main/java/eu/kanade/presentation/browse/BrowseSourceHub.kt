package eu.kanade.presentation.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.MangaPreviewCard
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_search
import tachiyomi.i18n.action_see_more
import tachiyomi.i18n.feed_empty
import tachiyomi.i18n.latest
import tachiyomi.i18n.popular
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Komikku/Mihon-style source overview: the first thing shown when a source is opened. It offers a
 * short Popular/Latest preview and lets the user expand the full, paginated listing.
 */
@Composable
fun BrowseSourceHub(
    state: BrowseSourceViewModel.HubState,
    supportsLatest: Boolean,
    contentPadding: PaddingValues,
    onSeeMore: (BrowseSourceViewModel.Listing) -> Unit,
    onMangaClick: (Manga) -> Unit,
    onSearch: (String) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }

    when (state) {
        BrowseSourceViewModel.HubState.Idle,
        BrowseSourceViewModel.HubState.Loading,
        -> HubSkeleton(contentPadding)
        is BrowseSourceViewModel.HubState.Success -> {
            LazyColumn(
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.large),
            ) {
                item(key = "hub_search") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MaterialTheme.padding.medium),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text(text = stringResource(MR.strings.action_search)) },
                        )
                        IconButton(
                            onClick = { if (query.isNotBlank()) onSearch(query.trim()) },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = stringResource(MR.strings.action_search),
                            )
                        }
                    }
                }
                if (state.popular.isNotEmpty()) {
                    item(key = "hub_popular") {
                        HubSection(
                            title = stringResource(MR.strings.popular),
                            entries = state.popular,
                            onSeeMore = { onSeeMore(BrowseSourceViewModel.Listing.Popular) },
                            onMangaClick = onMangaClick,
                        )
                    }
                }
                if (supportsLatest && state.latest.isNotEmpty()) {
                    item(key = "hub_latest") {
                        HubSection(
                            title = stringResource(MR.strings.latest),
                            entries = state.latest,
                            onSeeMore = { onSeeMore(BrowseSourceViewModel.Listing.Latest) },
                            onMangaClick = onMangaClick,
                        )
                    }
                }
                if (state.popular.isEmpty() && state.latest.isEmpty()) {
                    item(key = "hub_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp, vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(MR.strings.feed_empty),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HubSection(
    title: String,
    entries: List<Manga>,
    onSeeMore: () -> Unit,
    onMangaClick: (Manga) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onSeeMore)
                .padding(horizontal = MaterialTheme.padding.medium),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(MR.strings.action_see_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            // A source can return the same entry twice; the url is the stable per-source identity.
            items(entries.distinctBy { it.url }, key = { it.url }) { manga ->
                MangaPreviewCard(manga = manga, onClick = { onMangaClick(manga) })
            }
        }
    }
}

@Composable
private fun HubSkeleton(contentPadding: PaddingValues) {
    LazyColumn(
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.large),
    ) {
        items(2) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.medium)
                        .height(20.dp)
                        .fillMaxWidth(0.3f)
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
