package eu.kanade.presentation.more.settings.screen

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import tachiyomi.i18n.MR
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import eu.kanade.translation.recognizer.ModelPackState
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.OcrModelPackInfo
import tachiyomi.i18n.at.ocr_models_title
import tachiyomi.i18n.at.ocr_models_storage_info
import tachiyomi.i18n.at.ocr_models_status_offline
import tachiyomi.i18n.at.ocr_models_status_not_downloaded
import tachiyomi.i18n.at.ocr_models_status_installed
import tachiyomi.i18n.at.ocr_models_status_busy
import tachiyomi.i18n.at.ocr_models_status_bundled
import tachiyomi.i18n.at.ocr_models_mlkit_target_pt
import tachiyomi.i18n.at.ocr_models_mlkit_summary
import tachiyomi.i18n.at.ocr_models_mlkit_section
import tachiyomi.i18n.at.ocr_models_mlkit_pair_zh
import tachiyomi.i18n.at.ocr_models_mlkit_pair_ko
import tachiyomi.i18n.at.ocr_models_mlkit_pair_ja
import tachiyomi.i18n.at.ocr_models_mlkit_pair_es
import tachiyomi.i18n.at.ocr_models_mlkit_pair_en
import tachiyomi.i18n.at.ocr_models_action_resume
import tachiyomi.i18n.at.ocr_models_action_remove
import tachiyomi.i18n.at.ocr_models_action_pause
import tachiyomi.i18n.at.ocr_models_action_download
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.ocr_mega_local
import tachiyomi.i18n.ocr_mega_local_summary

private data class MlKitLangPackInfo(
    val code: String,
    val label: String,
    val downloaded: Boolean = false,
    val busy: Boolean = false,
    val errorMessage: String? = null,
)

object SettingsOcrModelsScreen : Screen {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsOcrModelsScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val manager = remember(context) { OcrModelManager.getInstance(context) }
        val packs by manager.packs.collectAsState()
        val optionalUsedFormatted = remember(packs) {
            Formatter.formatShortFileSize(context, manager.totalOptionalStorageBytes())
        }
        val scope = rememberCoroutineScope()
        val remoteModelManager = remember { RemoteModelManager.getInstance() }
        val mlKitStates by eu.kanade.translation.translator.MlKitOfflineModelDownloader.states.collectAsState()
        val labelTargetPt = stringResource(ATMR.strings.ocr_models_mlkit_target_pt)
        val labelPairEn = stringResource(ATMR.strings.ocr_models_mlkit_pair_en)
        val labelPairJa = stringResource(ATMR.strings.ocr_models_mlkit_pair_ja)
        val labelPairKo = stringResource(ATMR.strings.ocr_models_mlkit_pair_ko)
        val labelPairZh = stringResource(ATMR.strings.ocr_models_mlkit_pair_zh)
        val labelPairEs = stringResource(ATMR.strings.ocr_models_mlkit_pair_es)
        val uiLocale = remember(context.resources.configuration) {
            context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
        }
        val allMlKitPacks = remember(labelTargetPt, uiLocale) {
            val coreLabels = mapOf(
                TranslateLanguage.PORTUGUESE to labelTargetPt,
                TranslateLanguage.ENGLISH to labelPairEn,
                TranslateLanguage.JAPANESE to labelPairJa,
                TranslateLanguage.KOREAN to labelPairKo,
                TranslateLanguage.CHINESE to labelPairZh,
                TranslateLanguage.SPANISH to labelPairEs,
                TranslateLanguage.ARABIC to "العربية / Arabic (Offline)",
            )
            val pinned = listOf(
                TranslateLanguage.PORTUGUESE,
                TranslateLanguage.ENGLISH,
                TranslateLanguage.JAPANESE,
                TranslateLanguage.KOREAN,
                TranslateLanguage.CHINESE,
                TranslateLanguage.SPANISH,
                TranslateLanguage.ARABIC,
                TranslateLanguage.RUSSIAN,
                TranslateLanguage.FRENCH,
                TranslateLanguage.GERMAN,
                TranslateLanguage.ITALIAN,
            )
            val available = TranslateLanguage.getAllLanguages().toSet()
            val rest = available.filterNot { it in pinned }.sortedBy {
                java.util.Locale.forLanguageTag(it).getDisplayName(uiLocale)
            }
            (pinned.filter { it in available } + rest).map { code ->
                val display = coreLabels[code] ?: java.util.Locale.forLanguageTag(code)
                    .getDisplayName(uiLocale)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(uiLocale) else it.toString() }
                MlKitLangPackInfo(code = code, label = "$display (Offline)")
            }
        }
        var translatePacks by remember(allMlKitPacks) { mutableStateOf(allMlKitPacks) }

        suspend fun refreshMlKitModels() {
            val downloadedCodes = eu.kanade.translation.translator.MlKitOfflineModelDownloader
                .refreshDownloadedStates(allMlKitPacks.map { it.code })
            translatePacks = allMlKitPacks.map { pack ->
                val st = mlKitStates[pack.code]
                val busy = st?.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.QUEUED ||
                    st?.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.DOWNLOADING ||
                    st?.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.RETRYING
                pack.copy(
                    downloaded = pack.code in downloadedCodes,
                    busy = busy,
                    errorMessage = st?.errorMessage,
                )
            }
        }

        LaunchedEffect(Unit) {
            refreshMlKitModels()
        }
        LaunchedEffect(mlKitStates) {
            translatePacks = translatePacks.map { pack ->
                val st = mlKitStates[pack.code] ?: return@map pack
                val busy = st.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.QUEUED ||
                    st.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.DOWNLOADING ||
                    st.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.RETRYING
                pack.copy(
                    downloaded = st.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.DOWNLOADED || pack.downloaded && st.phase == eu.kanade.translation.translator.MlKitModelDownloadPhase.IDLE,
                    busy = busy,
                    errorMessage = st.errorMessage,
                )
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(ATMR.strings.ocr_models_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                )
            },
        ) { paddingValues ->
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = paddingValues.calculateTopPadding() + 8.dp,
                    bottom = paddingValues.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(ATMR.strings.ocr_mega_local),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(MR.strings.ocr_mega_local_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item {
                    Text(
                        text = stringResource(ATMR.strings.ocr_models_storage_info, optionalUsedFormatted),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(packs, key = { it.id }) { pack ->
                    ModelPackCard(
                        pack = pack,
                        formattedTotal = Formatter.formatShortFileSize(context, pack.totalBytes),
                        formattedInstalled = Formatter.formatShortFileSize(context, pack.installedBytes),
                        onDownload = { manager.downloadPack(pack.id) },
                        onPause = { manager.pauseOrCancel(pack.id) },
                        onRemove = { manager.removePack(pack.id) },
                    )
                }
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = stringResource(ATMR.strings.ocr_models_mlkit_section),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(ATMR.strings.ocr_models_mlkit_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(translatePacks, key = { "mlkit_${it.code}" }) { item ->
                    Card(
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    text = when {
                                        item.busy -> stringResource(ATMR.strings.ocr_models_status_busy)
                                        item.downloaded -> stringResource(ATMR.strings.ocr_models_status_offline)
                                        else -> stringResource(ATMR.strings.ocr_models_status_not_downloaded)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.downloaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                item.errorMessage?.let { err ->
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (item.downloaded) {
                                OutlinedButton(
                                    enabled = !item.busy,
                                    onClick = {
                                        scope.launch {
                                            val result = eu.kanade.translation.translator.MlKitOfflineModelDownloader.remove(item.code)
                                            if (result.isFailure) {
                                                translatePacks = translatePacks.map {
                                                    if (it.code == item.code) it.copy(errorMessage = result.exceptionOrNull()?.localizedMessage ?: "Falha ao remover pacote") else it
                                                }
                                            }
                                            refreshMlKitModels()
                                        }
                                    },
                                ) {
                                    Text(stringResource(ATMR.strings.ocr_models_action_remove))
                                }
                            } else {
                                Button(
                                    enabled = !item.busy,
                                    onClick = {
                                        eu.kanade.translation.translator.MlKitOfflineModelDownloader.enqueue(item.code)
                                    },
                                ) {
                                    Text(stringResource(ATMR.strings.ocr_models_action_download))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPackCard(
    pack: OcrModelPackInfo,
    formattedTotal: String,
    formattedInstalled: String,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = pack.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = pack.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Tamanho: $formattedTotal ($formattedInstalled local) • SHA-256: ${pack.sha256Label}",
                style = MaterialTheme.typography.labelSmall,
            )
            if (!pack.compatibleWithDevice) {
                Text(
                    text = "Compatibilidade: requer dispositivo ARM64 (arm64-v8a).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (pack.state == ModelPackState.DOWNLOADING) {
                val progress = if (pack.totalBytes > 0L) {
                    (pack.installedBytes.toFloat() / pack.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            pack.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (pack.state) {
                    ModelPackState.BUNDLED -> {
                        Text(
                            text = stringResource(ATMR.strings.ocr_models_status_bundled),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    ModelPackState.NOT_INSTALLED,
                    ModelPackState.PAUSED,
                    ModelPackState.ERROR,
                    -> {
                        Button(
                            enabled = pack.compatibleWithDevice,
                            onClick = onDownload,
                        ) {
                            Icon(Icons.Outlined.CloudDownload, contentDescription = null)
                            Text(
                                if (pack.state == ModelPackState.PAUSED) {
                                    stringResource(ATMR.strings.ocr_models_action_resume)
                                } else {
                                    stringResource(ATMR.strings.ocr_models_action_download)
                                },
                            )
                        }
                    }
                    ModelPackState.DOWNLOADING -> {
                        OutlinedButton(onClick = onPause) {
                            Icon(Icons.Outlined.Pause, contentDescription = null)
                            Text(stringResource(ATMR.strings.ocr_models_action_pause))
                        }
                    }
                    ModelPackState.INSTALLED -> {
                        Text(
                            text = stringResource(ATMR.strings.ocr_models_status_installed),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = onRemove) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                            Text(stringResource(ATMR.strings.ocr_models_action_remove))
                        }
                    }
                }
            }
        }
    }
}
