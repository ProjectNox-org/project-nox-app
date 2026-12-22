package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.parseAccentHex
import tachiyomi.i18n.selected
import tachiyomi.i18n.pref_accent_color_reset
import tachiyomi.i18n.pref_accent_color_invalid
import tachiyomi.i18n.pref_accent_color_hex_hint
import tachiyomi.i18n.pref_accent_color_default
import tachiyomi.i18n.pref_accent_color_custom
import tachiyomi.i18n.pref_accent_color
import tachiyomi.i18n.action_save
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

private val PRESET_ACCENT_HEXES = listOf(
    "#9D4EDD", // Nox Violet
    "#CBA6F7", // Catppuccin Mauve
    "#FF79C6", // Dracula Pink
    "#89B4FA", // Sapphire Blue
    "#5FE9FF", // Aurora Cyan
    "#A6E3A1", // Soft Mint
    "#40A02B", // Emerald Green
    "#FE8019", // Gruvbox Orange
    "#F59E0B", // Amber Gold
    "#F38BA8", // Coral Crimson
)

@Composable
internal fun AccentColorPreferenceWidget(
    valueHex: String,
    onSelectHex: (String) -> Unit,
) {
    var showCustomDialog by remember { mutableStateOf(false) }
    val normalizedSelected = valueHex.trim().uppercase()

    BasePreferenceWidget(
        title = stringResource(MR.strings.pref_accent_color),
        subcomponent = {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PrefsHorizontalPadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item(key = "accent_default") {
                    FilterChip(
                        selected = normalizedSelected.isEmpty(),
                        onClick = { onSelectHex("") },
                        label = { Text(stringResource(MR.strings.pref_accent_color_default)) },
                    )
                }

                items(PRESET_ACCENT_HEXES, key = { it }) { hex ->
                    val swatchColor = remember(hex) { parseAccentHex(hex) ?: Color.Magenta }
                    val isSelected = normalizedSelected == hex.uppercase()
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            )
                            .clickable { onSelectHex(hex) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(MR.strings.selected),
                                tint = if (swatchColor.luminance() > 0.45f) Color.Black else Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                item(key = "accent_custom") {
                    val isCustom = normalizedSelected.isNotEmpty() && PRESET_ACCENT_HEXES.none { it.equals(normalizedSelected, true) }
                    FilterChip(
                        selected = isCustom,
                        onClick = { showCustomDialog = true },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Colorize,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text(stringResource(MR.strings.pref_accent_color_custom)) },
                    )
                }

                if (normalizedSelected.isNotEmpty()) {
                    item(key = "accent_reset") {
                        FilterChip(
                            selected = false,
                            onClick = { onSelectHex("") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.RestartAlt,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = { Text(stringResource(MR.strings.pref_accent_color_reset)) },
                        )
                    }
                }
            }
        },
    )

    if (showCustomDialog) {
        var draftHex by remember(normalizedSelected) {
            mutableStateOf(normalizedSelected.ifEmpty { "#9D4EDD" })
        }
        val parsed = remember(draftHex) { parseAccentHex(draftHex) }
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            title = { Text(stringResource(MR.strings.pref_accent_color_custom)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(parsed ?: MaterialTheme.colorScheme.surfaceContainerHighest)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                        )
                        Spacer(Modifier.width(12.dp))
                        OutlinedTextField(
                            value = draftHex,
                            onValueChange = { raw ->
                                draftHex = raw.take(7)
                            },
                            label = { Text(stringResource(MR.strings.pref_accent_color_hex_hint)) },
                            singleLine = true,
                            isError = draftHex.isNotBlank() && parsed == null,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (draftHex.isNotBlank() && parsed == null) {
                        Text(
                            text = stringResource(MR.strings.pref_accent_color_invalid),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = parsed != null,
                    onClick = {
                        val clean = "#" + draftHex.trim().removePrefix("#").uppercase()
                        onSelectHex(clean)
                        showCustomDialog = false
                    },
                ) {
                    Text(stringResource(MR.strings.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomDialog = false }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}
