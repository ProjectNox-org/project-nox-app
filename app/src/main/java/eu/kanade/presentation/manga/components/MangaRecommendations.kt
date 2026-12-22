// UI adapted from Komikku (https://github.com/komikku-app/komikku) RelatedMangasRow (Apache-2.0).
package eu.kanade.presentation.manga.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.MangaPreviewCard
import eu.kanade.tachiyomi.data.recommendations.RecommendationItem
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.manga_recommendations
import tachiyomi.i18n.manga_recommendations_empty
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.action_see_more

/**
 * Horizontal recommendations shelf shown on the details screen (even without favoriting):
 * merge-group siblings, titles the anime extension reports as related, library matches, and
 * external tracker suggestions. Mirrors Komikku's RelatedMangasRow cadence: compact spinner while
 * loading, clean cover cards without cluttered provider overlays, and "See more" opening the
 * multi-provider screen.
 */
@Composable
fun MangaRecommendations(
    entries: List<Manga>,
    externalEntries: List<RecommendationItem> = emptyList(),
    isLoading: Boolean,
    onMangaClick: (Manga) -> Unit,
    onExternalClick: (RecommendationItem) -> Unit = {},
    onSeeAllClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val isCompletelyEmpty = entries.isEmpty() && externalEntries.isEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(MR.strings.manga_recommendations),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (onSeeAllClick != null) {
                TextButton(onClick = onSeeAllClick) {
                    Text(stringResource(MR.strings.action_see_more))
                }
            }
        }

        if (!isLoading && isCompletelyEmpty) {
            Text(
                text = stringResource(MR.strings.manga_recommendations_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )
        } else if (isLoading && isCompletelyEmpty) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = MaterialTheme.padding.medium),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.5.dp,
                    color = androidx.compose.ui.graphics.Color(0xFFFACC15),
                    trackColor = MaterialTheme.colorScheme.primaryContainer,
                )
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                items(entries, key = { "local_${it.id}" }) { manga ->
                    MangaPreviewCard(
                        manga = manga,
                        onClick = { onMangaClick(manga) },
                        width = 104.dp,
                        coverHeight = 148.dp,
                    )
                }
                items(externalEntries, key = { it.id }) { item ->
                    ExternalRecommendationCard(
                        item = item,
                        onClick = { onExternalClick(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExternalRecommendationCard(
    item: RecommendationItem,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(104.dp)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .width(104.dp)
                .height(148.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = item.coverUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
