package eu.kanade.presentation.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.i18n.all
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MediaFilterChips(
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filters = listOf(
        "ALL" to stringResource(MR.strings.all),
        "MANGA" to stringResource(MR.strings.browse_media_manga),
        "ANIME" to stringResource(MR.strings.browse_media_anime),
        "NOVEL" to stringResource(MR.strings.browse_media_novel),
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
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
                shape = SegmentedButtonDefaults.itemShape(
                    index,
                    filters.size,
                ),
                icon = {},
                // Four equal segments on a phone leave ~95dp each; the default 12dp side padding
                // made "Light Novels" ellipsize.
                contentPadding = PaddingValues(horizontal = 4.dp),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    activeContentColor = if (isDark) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    },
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
