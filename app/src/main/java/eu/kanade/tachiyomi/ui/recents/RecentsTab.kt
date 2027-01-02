package eu.kanade.tachiyomi.ui.recents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_recent_manga
import tachiyomi.i18n.label_recent_updates
import tachiyomi.i18n.label_recents
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Combined Recents tab used by the Yōkai layout (3-tab bottom bar), hosting Updates and History
 * behind a compact sub-switcher while reusing both tabs' existing ViewModels and logic.
 */
data object RecentsTab : Tab {

    private var requestedSubTab: Int? = null
    private var activeSubTabSnapshot: Int = 0

    fun selectUpdates() {
        requestedSubTab = 0
        activeSubTabSnapshot = 0
    }

    fun selectHistory() {
        requestedSubTab = 1
        activeSubTabSnapshot = 1
    }

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 1u,
            title = stringResource(MR.strings.label_recents),
            icon = rememberVectorPainter(Icons.Outlined.History),
        )

    override suspend fun onReselect(navigator: Navigator) {
        if (activeSubTabSnapshot == 1) {
            HistoryTab.onReselect(navigator)
        } else {
            UpdatesTab.onReselect(navigator)
        }
    }

    @Composable
    override fun Content() {
        var activeSubTab by rememberSaveable { mutableIntStateOf(requestedSubTab ?: activeSubTabSnapshot) }
        requestedSubTab?.let { pending ->
            activeSubTab = pending
            requestedSubTab = null
        }
        androidx.compose.runtime.LaunchedEffect(activeSubTab) {
            activeSubTabSnapshot = activeSubTab
        }

        androidx.activity.compose.BackHandler(enabled = activeSubTab != 0) {
            activeSubTab = 0
        }

        val bgColor = if (LocalNoxBackgroundActive.current) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surface
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = bgColor,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .statusBarsPadding()
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    FilterChip(
                        selected = activeSubTab == 0,
                        onClick = { activeSubTab = 0 },
                        shape = RoundedCornerShape(50),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.NewReleases,
                                contentDescription = null,
                            )
                        },
                        label = { Text(text = stringResource(MR.strings.label_recent_updates)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                    FilterChip(
                        selected = activeSubTab == 1,
                        onClick = { activeSubTab = 1 },
                        shape = RoundedCornerShape(50),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.History,
                                contentDescription = null,
                            )
                        },
                        label = { Text(text = stringResource(MR.strings.label_recent_manga)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                if (activeSubTab == 0) {
                    UpdatesTab.Content()
                } else {
                    HistoryTab.Content()
                }
            }
        }
    }
}
