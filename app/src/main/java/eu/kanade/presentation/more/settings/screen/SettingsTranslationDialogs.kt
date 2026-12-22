package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.recognizer.OcrEngineCatalog
import eu.kanade.translation.recognizer.OcrEngineRatingInfo
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslatorEngineCatalog
import eu.kanade.translation.translator.TranslatorEngineRatingInfo
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.common_no
import tachiyomi.i18n.at.common_yes
import tachiyomi.i18n.at.dialog_action_close
import tachiyomi.i18n.at.dialog_action_details
import tachiyomi.i18n.at.dialog_action_tutorial
import tachiyomi.i18n.at.dialog_badge_api_key
import tachiyomi.i18n.at.dialog_badge_free
import tachiyomi.i18n.at.dialog_badge_offline
import tachiyomi.i18n.at.dialog_badge_online
import tachiyomi.i18n.at.dialog_badge_recommended
import tachiyomi.i18n.at.dialog_catalog_ocr_header
import tachiyomi.i18n.at.dialog_catalog_title
import tachiyomi.i18n.at.dialog_catalog_translator_header
import tachiyomi.i18n.at.dialog_detail_category
import tachiyomi.i18n.at.dialog_detail_cons
import tachiyomi.i18n.at.dialog_detail_hardware
import tachiyomi.i18n.at.dialog_detail_ja_vert
import tachiyomi.i18n.at.dialog_detail_ko
import tachiyomi.i18n.at.dialog_detail_latin
import tachiyomi.i18n.at.dialog_detail_methodology
import tachiyomi.i18n.at.dialog_detail_pricing
import tachiyomi.i18n.at.dialog_detail_pros
import tachiyomi.i18n.at.dialog_detail_quality
import tachiyomi.i18n.at.dialog_detail_recommended
import tachiyomi.i18n.at.dialog_detail_speed
import tachiyomi.i18n.at.dialog_detail_status
import tachiyomi.i18n.at.dialog_detail_support_flags
import tachiyomi.i18n.at.dialog_detail_zh
import tachiyomi.i18n.at.dialog_local_offline_free
import tachiyomi.i18n.at.dialog_online_api_disclaimer
import tachiyomi.i18n.at.dialog_online_api_section
import tachiyomi.i18n.at.dialog_online_consent_accept
import tachiyomi.i18n.at.dialog_online_consent_body
import tachiyomi.i18n.at.dialog_online_consent_title
import tachiyomi.i18n.at.dialog_select_ocr_title
import tachiyomi.i18n.at.dialog_select_translator_title
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.translation_status_not_validated

internal fun ocrTypeToProviderId(type: OcrEngineType): String? = when (type) {
    OcrEngineType.OCR_SPACE -> ApiProviderMetadata.PROVIDER_OCR_SPACE
    OcrEngineType.GEMINI_VISION -> ApiProviderMetadata.PROVIDER_OCR_GEMINI
    OcrEngineType.GOOGLE_CLOUD_VISION -> ApiProviderMetadata.PROVIDER_OCR_GOOGLE_VISION
    OcrEngineType.AZURE_AI_VISION -> ApiProviderMetadata.PROVIDER_OCR_AZURE_VISION
    OcrEngineType.CUSTOM_VISION_API -> ApiProviderMetadata.PROVIDER_OCR_CUSTOM_VISION
    else -> null
}

@Composable
fun OcrEngineSelectorDialog(
    selectedType: OcrEngineType,
    onSelect: (OcrEngineType) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var detailTarget by remember { mutableStateOf<OcrEngineRatingInfo?>(null) }
    var tutorialTarget by remember { mutableStateOf<ApiProviderGuide?>(null) }

    detailTarget?.let { info ->
        OcrEngineDetailDialog(info = info, onDismissRequest = { detailTarget = null })
    }
    tutorialTarget?.let { guide ->
        ApiProviderTutorialDialog(guide = guide, onDismissRequest = { tutorialTarget = null })
    }

    val localEngines = remember { OcrEngineCatalog.all.filter { it.isLocalOffline } }
    val onlineEngines = remember { OcrEngineCatalog.all.filter { !it.isLocalOffline } }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = stringResource(ATMR.strings.dialog_select_ocr_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(ATMR.strings.dialog_local_offline_free),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                localEngines.forEach { info ->
                    val badge = buildString {
                        append(stringResource(ATMR.strings.dialog_badge_offline))
                        append(" • ")
                        append(stringResource(ATMR.strings.dialog_badge_free))
                    }
                    CompactEngineChoiceRow(
                        title = localizedOcrEngineLabel(info.type),
                        subtitle = if (info.overallScore != null) {
                            info.formattedScore
                        } else {
                            stringResource(ATMR.strings.translation_status_not_validated)
                        },
                        badge = badge,
                        selected = info.type == selectedType,
                        onSelect = {
                            onSelect(info.type)
                            onDismissRequest()
                        },
                        onInspect = { detailTarget = info },
                        onTutorial = null,
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text(
                    text = stringResource(ATMR.strings.dialog_online_api_section),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = stringResource(ATMR.strings.dialog_online_api_disclaimer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                onlineEngines.forEach { info ->
                    val guide = ocrTypeToProviderId(info.type)?.let(ApiProviderMetadata::get)
                    CompactEngineChoiceRow(
                        title = localizedOcrEngineLabel(info.type),
                        subtitle = if (info.overallScore != null) {
                            info.formattedScore
                        } else {
                            stringResource(ATMR.strings.translation_status_not_validated)
                        },
                        badge = stringResource(ATMR.strings.dialog_badge_api_key),
                        selected = info.type == selectedType,
                        onSelect = {
                            onSelect(info.type)
                            onDismissRequest()
                        },
                        onInspect = { detailTarget = info },
                        onTutorial = guide?.let { g -> { tutorialTarget = g } },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(ATMR.strings.dialog_action_close))
            }
        },
    )
}

@Composable
fun TranslatorEngineSelectorDialog(
    selectedEngine: TextTranslators,
    isNovel: Boolean,
    onSelect: (TextTranslators) -> Unit,
    onDismissRequest: () -> Unit,
    onlineConsentGranted: Boolean = true,
    onGrantOnlineConsent: () -> Unit = {},
) {
    var detailTarget by remember { mutableStateOf<TranslatorEngineRatingInfo?>(null) }
    var tutorialTarget by remember { mutableStateOf<ApiProviderGuide?>(null) }
    var pendingOnlineSelection by remember { mutableStateOf<TextTranslators?>(null) }

    detailTarget?.let { info ->
        TranslatorEngineDetailDialog(info = info, onDismissRequest = { detailTarget = null })
    }
    tutorialTarget?.let { guide ->
        ApiProviderTutorialDialog(guide = guide, onDismissRequest = { tutorialTarget = null })
    }
    pendingOnlineSelection?.let { engineToConfirm ->
        AlertDialog(
            onDismissRequest = { pendingOnlineSelection = null },
            title = { Text(stringResource(ATMR.strings.dialog_online_consent_title)) },
            text = {
                Text(
                    stringResource(
                        ATMR.strings.dialog_online_consent_body,
                        localizedTranslatorLabel(engineToConfirm),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onGrantOnlineConsent()
                        onSelect(engineToConfirm)
                        pendingOnlineSelection = null
                        onDismissRequest()
                    },
                ) {
                    Text(stringResource(ATMR.strings.dialog_online_consent_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingOnlineSelection = null }) {
                    Text(stringResource(ATMR.strings.dialog_action_close))
                }
            },
        )
    }

    val allEntries = remember(isNovel) {
        TranslatorEngineCatalog.all.filter { entry ->
            if (isNovel) entry.supportsNovels else entry.supportsManga
        }
    }
    val localEngines = remember(allEntries) { allEntries.filter { it.isLocalOffline } }
    val onlineEngines = remember(allEntries) { allEntries.filter { !it.isLocalOffline } }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = stringResource(ATMR.strings.dialog_select_translator_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (localEngines.isNotEmpty()) {
                    Text(
                        text = stringResource(ATMR.strings.dialog_local_offline_free),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    localEngines.forEach { info ->
                        val engineEnum = TextTranslators.entries.getOrNull(info.ordinalId) ?: TextTranslators.MLKIT
                        CompactEngineChoiceRow(
                            title = localizedTranslatorLabel(engineEnum),
                            subtitle = if (info.overallScore != null) {
                                info.formattedScore
                            } else {
                                stringResource(ATMR.strings.translation_status_not_validated)
                            },
                            badge = "${stringResource(ATMR.strings.dialog_badge_offline)} · ${stringResource(ATMR.strings.dialog_badge_free)}",
                            selected = engineEnum == selectedEngine,
                            onSelect = {
                                onSelect(engineEnum)
                                onDismissRequest()
                            },
                            onInspect = { detailTarget = info },
                            onTutorial = null,
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }

                Text(
                    text = stringResource(ATMR.strings.dialog_online_api_section),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = stringResource(ATMR.strings.dialog_online_api_disclaimer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                onlineEngines.forEach { info ->
                    val engineEnum = TextTranslators.entries.getOrNull(info.ordinalId) ?: TextTranslators.GOOGLE
                    val guide = translatorToProviderId(engineEnum)?.let(ApiProviderMetadata::get)
                    val onlineTag = stringResource(ATMR.strings.dialog_badge_online)
                    val freeOrKeyTag = if (info.requiresApiKey) {
                        stringResource(ATMR.strings.dialog_badge_api_key)
                    } else {
                        stringResource(ATMR.strings.dialog_badge_free)
                    }
                    val badge = buildString {
                        append(onlineTag).append(" · ").append(freeOrKeyTag)
                        if (engineEnum == TextTranslators.GOOGLE) {
                            append(" · ").append(stringResource(ATMR.strings.dialog_badge_recommended))
                        }
                    }
                    CompactEngineChoiceRow(
                        title = localizedTranslatorLabel(engineEnum),
                        subtitle = if (info.overallScore != null) {
                            info.formattedScore
                        } else {
                            stringResource(ATMR.strings.translation_status_not_validated)
                        },
                        badge = badge,
                        selected = engineEnum == selectedEngine,
                        onSelect = {
                            if (!onlineConsentGranted) {
                                pendingOnlineSelection = engineEnum
                            } else {
                                onSelect(engineEnum)
                                onDismissRequest()
                            }
                        },
                        onInspect = { detailTarget = info },
                        onTutorial = guide?.let { g -> { tutorialTarget = g } },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(ATMR.strings.dialog_action_close))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactEngineChoiceRow(
    title: String,
    subtitle: String,
    badge: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onInspect: () -> Unit,
    onTutorial: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "• $badge",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onTutorial != null) {
                IconButton(onClick = onTutorial) {
                    Icon(
                        Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = stringResource(ATMR.strings.dialog_action_tutorial),
                    )
                }
            }
            IconButton(onClick = onInspect) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = stringResource(ATMR.strings.dialog_action_details),
                )
            }
        }
    }
}

@Composable
fun OcrEngineDetailDialog(
    info: OcrEngineRatingInfo,
    onDismissRequest: () -> Unit,
) {
    val scoreLabel = if (info.overallScore != null) {
        info.formattedScore
    } else {
        stringResource(ATMR.strings.translation_status_not_validated)
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = "${localizedOcrEngineLabel(info.type)} ($scoreLabel)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(ATMR.strings.dialog_detail_category, localizedOcrCategoryLabel(info.type)), style = MaterialTheme.typography.labelMedium)
                Text(stringResource(ATMR.strings.dialog_detail_status, info.measurementStatus), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(ATMR.strings.dialog_detail_hardware, info.hardwareProfile), style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text(
                    stringResource(ATMR.strings.dialog_detail_latin, info.latinSupport),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(ATMR.strings.dialog_detail_ja_vert, info.japaneseVerticalSupport),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(ATMR.strings.dialog_detail_ko, info.koreanSupport),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(ATMR.strings.dialog_detail_zh, info.chineseSupport),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(ATMR.strings.dialog_detail_pricing, info.pricingSummary),
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                Text(
                    stringResource(ATMR.strings.dialog_detail_methodology),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(info.methodologySummary, style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(ATMR.strings.dialog_detail_pros),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                info.pros.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    stringResource(ATMR.strings.dialog_detail_cons),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                info.cons.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    text = stringResource(ATMR.strings.dialog_detail_recommended, info.recommendedFor),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(ATMR.strings.dialog_action_close))
            }
        },
    )
}

@Composable
fun TranslatorEngineDetailDialog(
    info: TranslatorEngineRatingInfo,
    onDismissRequest: () -> Unit,
) {
    val yes = stringResource(ATMR.strings.common_yes)
    val no = stringResource(ATMR.strings.common_no)
    val engineEnum = TextTranslators.entries.getOrNull(info.ordinalId) ?: TextTranslators.GOOGLE
    val scoreLabel = if (info.overallScore != null) {
        info.formattedScore
    } else {
        stringResource(ATMR.strings.translation_status_not_validated)
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = "${localizedTranslatorLabel(engineEnum)} ($scoreLabel)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(ATMR.strings.dialog_detail_status, info.measurementStatus), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(ATMR.strings.dialog_detail_quality, info.qualityNote), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(ATMR.strings.dialog_detail_speed, info.speedNote), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(ATMR.strings.dialog_detail_pricing, localizedTranslatorPricingSummary(info)), style = MaterialTheme.typography.bodySmall)
                Text(
                    text = stringResource(
                        ATMR.strings.dialog_detail_support_flags,
                        if (info.supportsNovels) yes else no,
                        if (info.supportsManga) yes else no,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                Text(
                    stringResource(ATMR.strings.dialog_detail_pros),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                info.pros.forEach { Text("+ $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    stringResource(ATMR.strings.dialog_detail_cons),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                info.cons.forEach { Text("- $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    text = stringResource(ATMR.strings.dialog_detail_recommended, info.recommendedFor),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(ATMR.strings.dialog_action_close))
            }
        },
    )
}

@Composable
fun EngineComparisonCatalogDialog(
    onDismissRequest: () -> Unit,
) {
    var selectedOcr by remember { mutableStateOf<OcrEngineRatingInfo?>(null) }
    var selectedTranslator by remember { mutableStateOf<TranslatorEngineRatingInfo?>(null) }

    selectedOcr?.let { info ->
        OcrEngineDetailDialog(info = info, onDismissRequest = { selectedOcr = null })
    }
    selectedTranslator?.let { tr ->
        TranslatorEngineDetailDialog(info = tr, onDismissRequest = { selectedTranslator = null })
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(ATMR.strings.dialog_catalog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(ATMR.strings.dialog_catalog_ocr_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                OcrEngineCatalog.all.forEach { ocr ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedOcr = ocr },
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(localizedOcrEngineLabel(ocr.type), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(localizedOcrCategoryLabel(ocr.type), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                if (ocr.overallScore != null) {
                                    ocr.formattedScore
                                } else {
                                    stringResource(ATMR.strings.translation_status_not_validated)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text(
                    text = stringResource(ATMR.strings.dialog_catalog_translator_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                TranslatorEngineCatalog.all.forEach { tr ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedTranslator = tr },
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val trEnum = TextTranslators.entries.getOrNull(tr.ordinalId) ?: TextTranslators.GOOGLE
                            Column(modifier = Modifier.weight(1f)) {
                                Text(localizedTranslatorLabel(trEnum), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(localizedTranslatorPricingSummary(tr), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                if (tr.overallScore != null) {
                                    tr.formattedScore
                                } else {
                                    stringResource(ATMR.strings.translation_status_not_validated)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(ATMR.strings.dialog_action_close))
            }
        },
    )
}
