package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import eu.kanade.domain.ui.model.PerformanceProfile
import eu.kanade.presentation.more.settings.Preference
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.i18n.MR
import tachiyomi.i18n.pref_anim_mode_disabled
import tachiyomi.i18n.pref_anim_mode_full
import tachiyomi.i18n.pref_anim_mode_reduced
import tachiyomi.i18n.pref_background_animation_mode
import tachiyomi.i18n.pref_category_performance
import tachiyomi.i18n.pref_low_concurrency_mode
import tachiyomi.i18n.pref_low_concurrency_mode_summary
import tachiyomi.i18n.pref_performance_auto
import tachiyomi.i18n.pref_performance_balanced
import tachiyomi.i18n.pref_performance_custom
import tachiyomi.i18n.pref_performance_device_entry
import tachiyomi.i18n.pref_performance_device_standard
import tachiyomi.i18n.pref_performance_max
import tachiyomi.i18n.pref_performance_profile
import tachiyomi.i18n.pref_performance_quality
import tachiyomi.i18n.pref_reduced_image_cache
import tachiyomi.i18n.pref_reduced_image_cache_summary
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsPerformanceScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_performance

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val profile by uiPreferences.performanceProfile.collectAsState()
        val isEntryLevel = remember(context) { DevicePerformanceTier.isEntryLevelDevice(context) }

        return listOf(
            Preference.PreferenceItem.InfoPreference(
                title = stringResource(
                    if (isEntryLevel) {
                        MR.strings.pref_performance_device_entry
                    } else {
                        MR.strings.pref_performance_device_standard
                    },
                ),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = uiPreferences.performanceProfile,
                entries = persistentMapOf(
                    PerformanceProfile.AUTO to stringResource(MR.strings.pref_performance_auto),
                    PerformanceProfile.MAX_PERFORMANCE to stringResource(MR.strings.pref_performance_max),
                    PerformanceProfile.BALANCED to stringResource(MR.strings.pref_performance_balanced),
                    PerformanceProfile.VISUAL_QUALITY to stringResource(MR.strings.pref_performance_quality),
                    PerformanceProfile.CUSTOM to stringResource(MR.strings.pref_performance_custom),
                ),
                title = stringResource(MR.strings.pref_performance_profile),
                onValueChanged = { selected ->
                    when (selected) {
                        PerformanceProfile.MAX_PERFORMANCE -> {
                            uiPreferences.backgroundAnimationMode.set(BackgroundAnimationMode.DISABLED)
                        }
                        PerformanceProfile.BALANCED -> {
                            uiPreferences.backgroundAnimationMode.set(BackgroundAnimationMode.REDUCED)
                            uiPreferences.backgroundAnimationsEnabled.set(true)
                        }
                        PerformanceProfile.VISUAL_QUALITY -> {
                            uiPreferences.backgroundAnimationMode.set(BackgroundAnimationMode.FULL)
                            uiPreferences.backgroundAnimationsEnabled.set(true)
                        }
                        PerformanceProfile.AUTO -> {
                            val mode = if (isEntryLevel) {
                                BackgroundAnimationMode.DISABLED
                            } else {
                                BackgroundAnimationMode.REDUCED
                            }
                            uiPreferences.backgroundAnimationMode.set(mode)
                        }
                        PerformanceProfile.CUSTOM -> Unit
                    }
                    true
                },
            ),
            Preference.PreferenceItem.ListPreference(
                preference = uiPreferences.backgroundAnimationMode,
                entries = persistentMapOf(
                    BackgroundAnimationMode.DISABLED to stringResource(MR.strings.pref_anim_mode_disabled),
                    BackgroundAnimationMode.REDUCED to stringResource(MR.strings.pref_anim_mode_reduced),
                    BackgroundAnimationMode.FULL to stringResource(MR.strings.pref_anim_mode_full),
                ),
                title = stringResource(MR.strings.pref_background_animation_mode),
                onValueChanged = { mode ->
                    uiPreferences.performanceProfile.set(PerformanceProfile.CUSTOM)
                    uiPreferences.backgroundAnimationsEnabled.set(mode != BackgroundAnimationMode.DISABLED)
                    true
                },
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = uiPreferences.reducedImageCache,
                title = stringResource(MR.strings.pref_reduced_image_cache),
                subtitle = stringResource(MR.strings.pref_reduced_image_cache_summary),
                enabled = profile == PerformanceProfile.CUSTOM,
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = uiPreferences.lowConcurrencyMode,
                title = stringResource(MR.strings.pref_low_concurrency_mode),
                subtitle = stringResource(MR.strings.pref_low_concurrency_mode_summary),
                enabled = profile == PerformanceProfile.CUSTOM,
            ),
        )
    }
}
