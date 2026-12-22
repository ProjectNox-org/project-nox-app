package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableMap
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.language_picker_all
import tachiyomi.i18n.at.language_picker_close
import tachiyomi.i18n.at.language_picker_popular
import tachiyomi.i18n.at.language_picker_search_hint

/**
 * Layman-friendly searchable language picker dialog supporting dozens of Origin/Output languages
 * with pinned popular languages, instant filtering, and Purple/Yellow AMOLED visual hierarchy.
 */
@Composable
internal fun SearchableLanguagePickerDialog(
    title: String,
    entries: ImmutableMap<String, String>,
    selectedKey: String,
    popularKeys: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val cleanQuery = query.trim().lowercase()
    val filteredEntries = remember(entries, cleanQuery) {
        if (cleanQuery.isEmpty()) {
            entries.entries.toList()
        } else {
            entries.entries.filter { (key, label) ->
                label.lowercase().contains(cleanQuery) || key.lowercase().contains(cleanQuery)
            }
        }
    }
    val popularList = remember(filteredEntries, popularKeys, cleanQuery) {
        if (cleanQuery.isNotEmpty()) emptyList()
        else popularKeys.mapNotNull { pk -> filteredEntries.firstOrNull { it.key == pk } }
    }
    val popularSet = remember(popularList) { popularList.map { it.key }.toSet() }
    val remainingList = remember(filteredEntries, popularSet) {
        filteredEntries.filterNot { it.key in popularSet }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text(stringResource(ATMR.strings.language_picker_search_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = null)
                            }
                        }
                    } else {
                        null
                    },
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                ) {
                    if (popularList.isNotEmpty()) {
                        item(key = "hdr_popular") {
                            Text(
                                text = stringResource(ATMR.strings.language_picker_popular),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
                            )
                        }
                        items(popularList, key = { "pop_${it.key}" }) { (key, label) ->
                            LanguagePickerRow(
                                label = label,
                                selected = key.equals(selectedKey, ignoreCase = true),
                                onClick = { onSelect(key) },
                            )
                        }
                        if (remainingList.isNotEmpty()) {
                            item(key = "hdr_all") {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                                Text(
                                    text = stringResource(ATMR.strings.language_picker_all),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp),
                                )
                            }
                        }
                    }
                    items(remainingList, key = { "all_${it.key}" }) { (key, label) ->
                        LanguagePickerRow(
                            label = label,
                            selected = key.equals(selectedKey, ignoreCase = true),
                            onClick = { onSelect(key) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(ATMR.strings.language_picker_close))
            }
        },
    )
}

@Composable
private fun LanguagePickerRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
