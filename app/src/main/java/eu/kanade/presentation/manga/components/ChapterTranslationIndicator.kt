package eu.kanade.presentation.manga.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.translation.model.Translation
import eu.kanade.translation.model.TranslationProgress
import eu.kanade.translation.model.TranslationStage
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_translate_downloaded_chapters
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.manga_translate
import tachiyomi.i18n.at.translation_action_resume
import tachiyomi.i18n.at.translation_action_retry_now
import tachiyomi.i18n.chapter_error
import tachiyomi.presentation.core.components.material.IconButtonTokens
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import tachiyomi.i18n.action_export_translated_cbz
import tachiyomi.i18n.action_share_translated_cbz
import tachiyomi.i18n.translation_action_force
import tachiyomi.i18n.translation_action_reset_lang
import tachiyomi.i18n.translation_skipped_same_lang

enum class ChapterTranslationAction {
    START,
    RESUME,
    CANCEL,
    FORCE_TRANSLATE,
    RESET_LANG_DETECTION,
    EXPORT_CBZ,
    SHARE_CBZ,
    DELETE,
}

@Composable
fun ChapterTranslationIndicator(
    enabled: Boolean,
    translationStateProvider: () -> Translation.State,
    translationProgressProvider: () -> TranslationProgress = { TranslationProgress() },
    onClick: (ChapterTranslationAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val translationState = translationStateProvider()
    val progress = translationProgressProvider()

    when {
        translationState == Translation.State.SKIPPED_SAME_LANGUAGE ||
            progress.stage == TranslationStage.SKIPPED_SAME_LANGUAGE -> {
            SkippedSameLanguageIndicator(
                enabled = enabled,
                modifier = modifier,
                onClick = onClick,
            )
        }
        translationState == Translation.State.TRANSLATED || progress.stage == TranslationStage.COMPLETED -> {
            TranslatedIndicator(
                enabled = enabled,
                modifier = modifier,
                onClick = onClick,
            )
        }
        translationState == Translation.State.ERROR || progress.stage == TranslationStage.FAILED -> {
            ErrorIndicator(
                enabled = enabled,
                modifier = modifier,
                onClick = onClick,
            )
        }
        translationState == Translation.State.QUEUE ||
            translationState == Translation.State.TRANSLATING ||
            progress.stage != TranslationStage.IDLE -> {
            TranslatingIndicator(
                enabled = enabled,
                translationState = translationState,
                progress = progress,
                modifier = modifier,
                onClick = onClick,
            )
        }
        else -> {
            NotTranslatedIndicator(
                enabled = enabled,
                modifier = modifier,
                onClick = onClick,
            )
        }
    }
}

@Composable
private fun NotTranslatedIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (ChapterTranslationAction) -> Unit,
) {
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { onClick(ChapterTranslationAction.START) },
                onClick = { onClick(ChapterTranslationAction.START) },
            )
            .secondaryItemAlpha(),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Translate,
            contentDescription = stringResource(ATMR.strings.manga_translate),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TranslatingIndicator(
    enabled: Boolean,
    translationState: Translation.State,
    progress: TranslationProgress,
    onClick: (ChapterTranslationAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    val stage = progress.stage
    val isWaitingOrPaused = stage == TranslationStage.WAITING_TRANSLATOR ||
        stage == TranslationStage.WAITING_NETWORK ||
        stage == TranslationStage.PAUSED

    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { onClick(ChapterTranslationAction.CANCEL) },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val ringColor = when (stage) {
            TranslationStage.WAITING_TRANSLATOR -> MaterialTheme.colorScheme.tertiary
            TranslationStage.WAITING_NETWORK -> MaterialTheme.colorScheme.secondary
            TranslationStage.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
            TranslationStage.RECOGNIZING_TEXT,
            TranslationStage.TRANSLATING,
            TranslationStage.APPLYING_TRANSLATION,
            TranslationStage.FINALIZING,
            -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val trackColor = ringColor.copy(alpha = TRACK_ALPHA)
        val stroke = Stroke(
            width = with(LocalDensity.current) { IndicatorStrokeWidth.toPx() },
            cap = StrokeCap.Round,
        )
        val percent = progress.progressPercent
        val isActiveWave = translationState == Translation.State.TRANSLATING && !isWaitingOrPaused
        val showDeterminate = percent != null && percent > 0 &&
            (progress.isMeasurable || isWaitingOrPaused)

        if (showDeterminate) {
            val animatedProgress by animateFloatAsState(
                targetValue = (percent.coerceIn(1, 99)) / 100f,
                animationSpec = WavyProgressIndicatorDefaults.ProgressAnimationSpec,
                label = "translationProgress",
            )
            CircularWavyProgressIndicator(
                progress = { animatedProgress },
                modifier = IndicatorModifier,
                color = ringColor,
                trackColor = trackColor,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = { p ->
                    if (isActiveWave) {
                        WavyProgressIndicatorDefaults.indicatorAmplitude(p) * INDICATOR_AMPLITUDE
                    } else {
                        0f
                    }
                },
                wavelength = IndicatorWavelength,
            )
        } else {
            CircularWavyProgressIndicator(
                modifier = IndicatorModifier,
                color = ringColor,
                trackColor = Color.Transparent,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = if (isActiveWave) INDICATOR_AMPLITUDE else 0f,
                wavelength = IndicatorWavelength,
            )
        }

        val centerIcon: ImageVector = when (stage) {
            TranslationStage.WAITING_TRANSLATOR -> Icons.Outlined.Schedule
            TranslationStage.WAITING_NETWORK -> Icons.Outlined.WifiOff
            TranslationStage.PAUSED -> Icons.Outlined.Pause
            else -> Icons.Outlined.Translate
        }

        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            if (isWaitingOrPaused) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(
                                if (stage == TranslationStage.PAUSED) {
                                    ATMR.strings.translation_action_resume
                                } else {
                                    ATMR.strings.translation_action_retry_now
                                },
                            ),
                        )
                    },
                    onClick = {
                        onClick(ChapterTranslationAction.RESUME)
                        isMenuExpanded = false
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_cancel)) },
                onClick = {
                    onClick(ChapterTranslationAction.CANCEL)
                    isMenuExpanded = false
                },
            )
        }
        Icon(
            imageVector = centerIcon,
            contentDescription = null,
            modifier = TranslatingModifier,
            tint = ringColor,
        )
    }
}

@Composable
private fun TranslatedIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (ChapterTranslationAction) -> Unit,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { isMenuExpanded = true },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Translate,
            contentDescription = stringResource(MR.strings.action_translate_downloaded_chapters),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.tertiary,
        )
        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_export_translated_cbz)) },
                onClick = {
                    onClick(ChapterTranslationAction.EXPORT_CBZ)
                    isMenuExpanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_share_translated_cbz)) },
                onClick = {
                    onClick(ChapterTranslationAction.SHARE_CBZ)
                    isMenuExpanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_delete)) },
                onClick = {
                    onClick(ChapterTranslationAction.DELETE)
                    isMenuExpanded = false
                },
            )
        }
    }
}

@Composable
private fun SkippedSameLanguageIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (ChapterTranslationAction) -> Unit,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { isMenuExpanded = true },
                onClick = { isMenuExpanded = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.CheckCircleOutline,
            contentDescription = stringResource(MR.strings.translation_skipped_same_lang),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.secondary.copy(alpha = 0.78f),
        )
        DropdownMenu(expanded = isMenuExpanded, onDismissRequest = { isMenuExpanded = false }) {
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.translation_skipped_same_lang)) },
                enabled = false,
                onClick = {},
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.translation_action_force)) },
                onClick = {
                    onClick(ChapterTranslationAction.FORCE_TRANSLATE)
                    isMenuExpanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.translation_action_reset_lang)) },
                onClick = {
                    onClick(ChapterTranslationAction.RESET_LANG_DETECTION)
                    isMenuExpanded = false
                },
            )
        }
    }
}

@Composable
private fun ErrorIndicator(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: (ChapterTranslationAction) -> Unit,
) {
    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .commonClickable(
                enabled = enabled,
                hapticFeedback = LocalHapticFeedback.current,
                onLongClick = { onClick(ChapterTranslationAction.START) },
                onClick = { onClick(ChapterTranslationAction.START) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = stringResource(MR.strings.chapter_error),
            modifier = Modifier.size(IndicatorSize),
            tint = MaterialTheme.colorScheme.error,
        )
    }
}

private fun Modifier.commonClickable(
    enabled: Boolean,
    hapticFeedback: HapticFeedback,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) = this.combinedClickable(
    enabled = enabled,
    onLongClick = {
        onLongClick()
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
    },
    onClick = onClick,
    role = Role.Button,
    interactionSource = null,
    indication = ripple(
        bounded = false,
        radius = IconButtonTokens.StateLayerSize / 2,
    ),
)

private val IndicatorSize = 26.dp
private val IndicatorPadding = 1.dp
private val IndicatorWavelength = 7.dp
private const val INDICATOR_AMPLITUDE = 0.6f
private const val TRACK_ALPHA = 0.25f

private val IndicatorStrokeWidth = 2.dp

private val IndicatorModifier = Modifier
    .size(IndicatorSize)
    .padding(IndicatorPadding)
private val TranslatingModifier = Modifier
    .size(IndicatorSize - 7.dp)
