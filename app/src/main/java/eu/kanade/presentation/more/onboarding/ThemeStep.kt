package eu.kanade.presentation.more.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import eu.kanade.domain.ui.model.PerformanceProfile
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.presentation.more.settings.widget.AppThemeModePreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppThemePreferenceWidget
import tachiyomi.i18n.pref_performance_quality
import tachiyomi.i18n.pref_performance_max
import tachiyomi.i18n.pref_performance_balanced
import tachiyomi.i18n.pref_performance_auto
import tachiyomi.i18n.onboarding_performance_title
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal class ThemeStep : OnboardingStep {

    override val isComplete: Boolean = true

    private val uiPreferences: UiPreferences = Injekt.get()

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val isEntryLevel = remember(context) { DevicePerformanceTier.isEntryLevelDevice(context) }

        val themeModePref = uiPreferences.themeMode
        val themeMode by themeModePref.collectAsState()

        val appThemePref = uiPreferences.appTheme
        val appTheme by appThemePref.collectAsState()

        val amoledPref = uiPreferences.themeDarkAmoled
        val amoled by amoledPref.collectAsState()

        val profile by uiPreferences.performanceProfile.collectAsState()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        ) {
            AppThemeModePreferenceWidget(
                value = themeMode,
                onItemClick = {
                    themeModePref.set(it)
                    setAppCompatDelegateThemeMode(it)
                },
            )

            AppThemePreferenceWidget(
                value = appTheme,
                amoled = amoled,
                onItemClick = { appThemePref.set(it) },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = MaterialTheme.padding.small))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
            ) {
                Text(
                    text = stringResource(MR.strings.onboarding_performance_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                val options = listOf(
                    PerformanceProfile.AUTO to MR.strings.pref_performance_auto,
                    PerformanceProfile.MAX_PERFORMANCE to MR.strings.pref_performance_max,
                    PerformanceProfile.BALANCED to MR.strings.pref_performance_balanced,
                    PerformanceProfile.VISUAL_QUALITY to MR.strings.pref_performance_quality,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    options.forEach { (option, labelRes) ->
                        FilterChip(
                            selected = profile == option,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                                selectedLabelColor = MaterialTheme.colorScheme.tertiary,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = profile == option,
                                selectedBorderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.85f),
                                borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            ),
                            onClick = {
                                uiPreferences.performanceProfile.set(option)
                                val mode = when (option) {
                                    PerformanceProfile.AUTO -> if (isEntryLevel) BackgroundAnimationMode.DISABLED else BackgroundAnimationMode.REDUCED
                                    PerformanceProfile.MAX_PERFORMANCE -> BackgroundAnimationMode.DISABLED
                                    PerformanceProfile.BALANCED -> BackgroundAnimationMode.REDUCED
                                    PerformanceProfile.VISUAL_QUALITY -> BackgroundAnimationMode.FULL
                                    PerformanceProfile.CUSTOM -> uiPreferences.backgroundAnimationMode.get()
                                }
                                uiPreferences.backgroundAnimationMode.set(mode)
                                if (option == PerformanceProfile.CUSTOM) {
                                    uiPreferences.backgroundAnimationsEnabled.set(mode != BackgroundAnimationMode.DISABLED)
                                }
                            },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
            }
        }
    }
}
