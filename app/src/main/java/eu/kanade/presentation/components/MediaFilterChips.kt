package eu.kanade.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.MediaVisibility
import tachiyomi.i18n.MR
import tachiyomi.i18n.all
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.i18n.media_type_streaming
import tachiyomi.presentation.core.i18n.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaFilterChips(
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
    visibility: MediaVisibility = MediaVisibility.ALL_VISIBLE,
) {
    // Hide the redundant filter bar when only one media category is visible (no orphaned selector).
    if (visibility.visibleFilterKeys.size <= 1) return

    val allLabel = stringResource(MR.strings.all)
    val mangaLabel = stringResource(MR.strings.browse_media_manga)
    val animeLabel = stringResource(MR.strings.browse_media_anime)
    val novelLabel = stringResource(MR.strings.browse_media_novel)
    val streamingLabel = stringResource(MR.strings.media_type_streaming)
    val fontScale = LocalDensity.current.fontScale

    val filters = buildList {
        add("ALL" to allLabel)
        if (visibility.showMangas) add("MANGA" to mangaLabel)
        if (visibility.showAnimes) add("ANIME" to animeLabel)
        if (visibility.showNovels) add("NOVEL" to novelLabel)
        if (visibility.showStreaming) add("STREAMING" to streamingLabel)
    }

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val activeContentColor = if (isDark) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    // R20.5 §11: FlowRow keeps ALL 5 chips ("Todas | Mangás | Animes | Light Novels | Streaming")
    // 100% legible without right-edge clipping ("Strea", "Light No", "L") across 100%-200% scales!
    if (filters.size >= 5 || fontScale >= 1.15f) {
        FlowRow(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (fontScale < 1.15f) 5.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            filters.forEach { (key, label) ->
                val isSelected = selectedMedia == key
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectMedia(key) },
                    modifier = Modifier.defaultMinSize(minHeight = 32.dp),
                    shape = RoundedCornerShape(50),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f),
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = activeContentColor,
                    ),
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
        return
    }

    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        filters.forEachIndexed { index, (key, label) ->
            val isSelected = selectedMedia == key
            SegmentedButton(
                selected = isSelected,
                onClick = { onSelectMedia(key) },
                modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                shape = SegmentedButtonDefaults.itemShape(
                    index,
                    filters.size,
                ),
                icon = {},
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = SegmentedButtonDefaults.colors(
                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f),
                    activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    activeContentColor = activeContentColor,
                ),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
