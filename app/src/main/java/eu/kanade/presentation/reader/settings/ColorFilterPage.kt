package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.alpha
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.Companion.ColorFilterMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.i18n.MR
import tachiyomi.i18n.color_filter_a_value
import tachiyomi.i18n.color_filter_b_value
import tachiyomi.i18n.color_filter_g_value
import tachiyomi.i18n.color_filter_r_value
import tachiyomi.i18n.pref_color_filter_mode
import tachiyomi.i18n.pref_custom_brightness
import tachiyomi.i18n.pref_custom_color_filter
import tachiyomi.i18n.pref_grayscale
import tachiyomi.i18n.pref_inverted_colors
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.components.noxFilterChipColors
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.pref_image_adaptive_binarization
import tachiyomi.i18n.pref_image_denoise
import tachiyomi.i18n.pref_image_levels_title
import tachiyomi.i18n.pref_image_processing_title
import tachiyomi.i18n.pref_image_sharpening
import tachiyomi.i18n.pref_levels_black_point
import tachiyomi.i18n.pref_levels_midtone_gamma
import tachiyomi.i18n.pref_levels_white_point

@Composable
internal fun ColumnScope.ColorFilterPage(viewModel: ReaderSettingsViewModel) {
    val customBrightness by viewModel.preferences.customBrightness.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_custom_brightness),
        pref = viewModel.preferences.customBrightness,
    )

    /*
     * Sets the brightness of the screen. Range is [-75, 100].
     * From -75 to -1 a semi-transparent black view is shown at the top with the minimum brightness.
     * From 1 to 100 it sets that value as brightness.
     * 0 sets system brightness and hides the overlay.
     */
    if (customBrightness) {
        val customBrightnessValue by viewModel.preferences.customBrightnessValue.collectAsState()
        SliderItem(
            value = customBrightnessValue,
            valueRange = -75..100,
            steps = 0,
            label = stringResource(MR.strings.pref_custom_brightness),
            onChange = { viewModel.preferences.customBrightnessValue.set(it) },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }

    val colorFilter by viewModel.preferences.colorFilter.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_custom_color_filter),
        pref = viewModel.preferences.colorFilter,
    )
    if (colorFilter) {
        val colorFilterValue by viewModel.preferences.colorFilterValue.collectAsState()
        SliderItem(
            value = colorFilterValue.red,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_r_value),
            onChange = { newRValue ->
                viewModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newRValue, RED_MASK, 16)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.green,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_g_value),
            onChange = { newGValue ->
                viewModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newGValue, GREEN_MASK, 8)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.blue,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_b_value),
            onChange = { newBValue ->
                viewModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newBValue, BLUE_MASK, 0)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.alpha,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_a_value),
            onChange = { newAValue ->
                viewModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newAValue, ALPHA_MASK, 24)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )

        val colorFilterMode by viewModel.preferences.colorFilterMode.collectAsState()
        SettingsChipRow(MR.strings.pref_color_filter_mode) {
            ColorFilterMode.mapIndexed { index, it ->
                FilterChip(
                    selected = colorFilterMode == index,
                    onClick = { viewModel.preferences.colorFilterMode.set(index) },
                    label = { Text(stringResource(it.first)) },
                    colors = noxFilterChipColors(),
                )
            }
        }
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_grayscale),
        pref = viewModel.preferences.grayscale,
    )
    CheckboxItem(
        label = stringResource(MR.strings.pref_inverted_colors),
        pref = viewModel.preferences.invertedColors,
    )

    val whitePoint by viewModel.preferences.levelsWhitePoint.collectAsState()
    val midtoneGamma by viewModel.preferences.levelsMidtoneGamma.collectAsState()
    val blackPoint by viewModel.preferences.levelsBlackPoint.collectAsState()
    val sharpening by viewModel.preferences.imageSharpening.collectAsState()
    val denoise by viewModel.preferences.imageDenoise.collectAsState()
    val adaptiveBinarization by viewModel.preferences.imageAdaptiveBinarization.collectAsState()
    val anyEnhancementActive = whitePoint != 0 || midtoneGamma != 0 || blackPoint != 0 ||
        sharpening != 0 || denoise != 0 || adaptiveBinarization != 0

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(MR.strings.pref_image_levels_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                if (anyEnhancementActive) {
                    TextButton(
                        onClick = {
                            viewModel.preferences.levelsWhitePoint.set(0)
                            viewModel.preferences.levelsMidtoneGamma.set(0)
                            viewModel.preferences.levelsBlackPoint.set(0)
                            viewModel.preferences.imageSharpening.set(0)
                            viewModel.preferences.imageDenoise.set(0)
                            viewModel.preferences.imageAdaptiveBinarization.set(0)
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_reset))
                    }
                }
            }
            SliderItem(
                value = whitePoint,
                valueRange = 0..100,
                steps = 0,
                label = stringResource(MR.strings.pref_levels_white_point),
                valueString = "$whitePoint%",
                onChange = { viewModel.preferences.levelsWhitePoint.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = midtoneGamma,
                valueRange = -100..100,
                steps = 0,
                label = stringResource(MR.strings.pref_levels_midtone_gamma),
                valueString = "$midtoneGamma",
                onChange = { viewModel.preferences.levelsMidtoneGamma.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = blackPoint,
                valueRange = 0..100,
                steps = 0,
                label = stringResource(MR.strings.pref_levels_black_point),
                valueString = "$blackPoint%",
                onChange = { viewModel.preferences.levelsBlackPoint.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(
                text = stringResource(MR.strings.pref_image_processing_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            SliderItem(
                value = sharpening,
                valueRange = 0..100,
                steps = 0,
                label = stringResource(MR.strings.pref_image_sharpening),
                valueString = "$sharpening",
                onChange = { viewModel.preferences.imageSharpening.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = denoise,
                valueRange = 0..100,
                steps = 0,
                label = stringResource(MR.strings.pref_image_denoise),
                valueString = "$denoise",
                onChange = { viewModel.preferences.imageDenoise.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = adaptiveBinarization,
                valueRange = 0..100,
                steps = 0,
                label = stringResource(MR.strings.pref_image_adaptive_binarization),
                valueString = "$adaptiveBinarization",
                onChange = { viewModel.preferences.imageAdaptiveBinarization.set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }
}

private fun getColorValue(currentColor: Int, color: Int, mask: Long, bitShift: Int): Int {
    return (color shl bitShift) or (currentColor and mask.inv().toInt())
}
private const val ALPHA_MASK: Long = 0xFF000000
private const val RED_MASK: Long = 0x00FF0000
private const val GREEN_MASK: Long = 0x0000FF00
private const val BLUE_MASK: Long = 0x000000FF
