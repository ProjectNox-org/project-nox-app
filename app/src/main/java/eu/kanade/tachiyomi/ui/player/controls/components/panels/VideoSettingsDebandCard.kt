package eu.kanade.tachiyomi.ui.player.controls.components.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Gradient
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NotInterested
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import eu.kanade.presentation.player.components.ExpandableCard
import eu.kanade.presentation.player.components.SliderItem
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.player.DebandSettings
import eu.kanade.tachiyomi.ui.player.Debanding
import eu.kanade.tachiyomi.ui.player.controls.CARDS_MAX_WIDTH
import eu.kanade.tachiyomi.ui.player.controls.panelCardsColors
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.pref_category_display
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun VideoSettingsDebandCard(
    deband: Debanding,
    onDebandingChange: (Debanding) -> Unit,
    debandSettingsValue: (DebandSettings) -> Int,
    onDebandingSettingsChange: (DebandSettings, Int) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isExpanded by remember { mutableStateOf(true) }

    ExpandableCard(
        isExpanded,
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium)) {
                Icon(Icons.Default.Gradient, null)
                Text(stringResource(MR.strings.pref_category_display))
            }
        },
        onExpand = { isExpanded = !isExpanded },
        modifier.widthIn(max = CARDS_MAX_WIDTH),
        colors = panelCardsColors(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = MaterialTheme.padding.extraSmall, end = MaterialTheme.padding.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Debanding.entries.forEach {
                    IconToggleButton(
                        checked = deband == it,
                        onCheckedChange = { _ -> onDebandingChange(it) },
                    ) {
                        when (it) {
                            Debanding.None -> Icon(Icons.Default.NotInterested, null)
                            Debanding.CPU -> Icon(Icons.Default.Memory, null)
                            Debanding.GPU -> Icon(Icons.Default.Settings, null)
                        }
                    }
                }

                Text(stringResource(deband.stringRes))

                Spacer(Modifier.weight(1f))
                TextButton(onClick = onReset) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Restore, null)
                        Text(stringResource(MR.strings.action_reset))
                    }
                }
            }

            DebandSettings.entries.forEach { debandSettings ->
                SliderItem(
                    label = stringResource(debandSettings.stringRes),
                    value = debandSettingsValue(debandSettings),
                    onChange = { onDebandingSettingsChange(debandSettings, it) },
                    // ANK -->
                    valueRange = debandSettings.start..debandSettings.end,
                    steps = 0,
                    // ANK <--
                )
            }
        }
    }
}
