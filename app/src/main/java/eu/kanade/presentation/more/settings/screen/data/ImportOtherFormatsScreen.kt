package eu.kanade.presentation.more.settings.screen.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.universal.BackupFormatRegistry
import eu.kanade.tachiyomi.data.backup.universal.BackupSourceFormat
import eu.kanade.tachiyomi.data.backup.universal.UniversalBackupConverter
import eu.kanade.tachiyomi.data.backup.universal.UniversalImportPreview
import eu.kanade.tachiyomi.data.backup.universal.UniversalRestoreSummary
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.import_action_start
import tachiyomi.i18n.import_detected_format
import tachiyomi.i18n.import_in_progress
import tachiyomi.i18n.import_manual_format
import tachiyomi.i18n.import_open_in_restore
import tachiyomi.i18n.import_other_formats_title
import tachiyomi.i18n.import_preview_summary
import tachiyomi.i18n.import_result_summary
import tachiyomi.i18n.import_scenario_a_tachibk
import tachiyomi.i18n.invalid_backup_file
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.SectionCard
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ImportOtherFormatsScreen(
    private val uri: String,
) : Screen() {

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<ImportOtherFormatsViewModel>(
            factory = ImportOtherFormatsViewModel.Factory,
            extras = CreationExtras {
                set(ImportOtherFormatsViewModel.URI_KEY, uri)
            },
        )
        val state by viewModel.state.collectAsState()

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.import_other_formats_title),
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                )
            },
        ) { contentPadding ->
            LazyColumnWithAction(
                contentPadding = contentPadding,
                actionLabel = if (state.summary != null) {
                    stringResource(MR.strings.action_ok)
                } else if (state.isImporting) {
                    stringResource(MR.strings.import_in_progress)
                } else {
                    stringResource(MR.strings.import_action_start)
                },
                actionEnabled = !state.isLoading &&
                    !state.isImporting &&
                    (state.summary != null || (state.preview != null && state.options.canRestore())),
                onClickAction = {
                    if (state.summary != null) {
                        navigator.pop()
                    } else {
                        viewModel.startImport()
                    }
                },
            ) {
                val preview = state.preview

                if (preview?.detectedFormat?.format == BackupSourceFormat.TACHIBK && state.summary == null) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.import_scenario_a_tachibk),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Button(
                                    onClick = { navigator.replace(RestoreBackupScreen(uri)) },
                                ) {
                                    Text(stringResource(MR.strings.import_open_in_restore))
                                }
                            }
                        }
                    }
                }

                item {
                    SectionCard {
                        Column(
                            modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            val detectedText = preview?.detectedFormat?.format?.displayName
                                ?: state.detectedLabel
                                ?: BackupSourceFormat.UNKNOWN.displayName
                            Text(
                                text = stringResource(MR.strings.import_detected_format, detectedText),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = stringResource(MR.strings.import_manual_format),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                            ) {
                                BackupFormatRegistry().supportedFormats().forEach { fmt ->
                                    val selected = (state.manualOverride ?: preview?.effectiveFormat) == fmt
                                    FilterChip(
                                        selected = selected,
                                        enabled = !state.isImporting && state.summary == null,
                                        onClick = { viewModel.selectManualFormat(fmt) },
                                        label = { Text(fmt.displayName) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.error != null) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.invalid_backup_file),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = state.error.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }

                if (preview != null && state.summary == null) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(
                                        MR.strings.import_preview_summary,
                                        preview.mangaCount,
                                        preview.animeCount,
                                        preview.novelCount,
                                        preview.chaptersOrEpisodesCount,
                                        preview.categoriesCount,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                preview.warnings.forEach { w ->
                                    Text(
                                        text = "• $w",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    item {
                        SectionCard {
                            RestoreOptions.options.forEach { option ->
                                LabeledCheckbox(
                                    label = stringResource(option.label),
                                    checked = option.getter(state.options),
                                    onCheckedChange = { enabled ->
                                        if (!state.isImporting) {
                                            viewModel.toggle(option.setter, enabled)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (state.isImporting) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = state.progressLabel.ifBlank {
                                        stringResource(MR.strings.import_in_progress)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                LinearProgressIndicator(
                                    progress = { state.progressFraction.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                val summary = state.summary
                if (summary != null) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(
                                        MR.strings.import_result_summary,
                                        summary.restoredEntries,
                                        summary.categoriesCount,
                                        summary.durationMs,
                                        summary.errorsCount,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(modifier = Modifier.height(MaterialTheme.padding.extraSmall))
                                OutlinedButton(onClick = { navigator.pop() }) {
                                    Text(stringResource(MR.strings.action_ok))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class ImportOtherFormatsViewModel(
    private val context: Context,
    private val uri: String,
) : StateViewModel<ImportOtherFormatsViewModel.State>(State()) {

    companion object {
        val URI_KEY = CreationExtras.Key<String>()

        val Factory = viewModelFactory {
            initializer {
                ImportOtherFormatsViewModel(
                    context = Injekt.get<Application>(),
                    uri = get(URI_KEY)!!,
                )
            }
        }
    }

    init {
        loadPreview(overrideFormat = null)
    }

    fun selectManualFormat(format: BackupSourceFormat) {
        loadPreview(overrideFormat = format)
    }

    private fun loadPreview(overrideFormat: BackupSourceFormat?) {
        mutableState.update {
            it.copy(
                isLoading = true,
                manualOverride = overrideFormat,
                error = null,
            )
        }
        viewModelScope.launch {
            val result = withIOContext {
                runCatching {
                    UniversalBackupConverter().convertUri(
                        context = context,
                        uri = uri.toUri(),
                        overrideFormat = overrideFormat,
                    )
                }
            }
            result.fold(
                onSuccess = { preview ->
                    mutableState.update {
                        it.copy(
                            isLoading = false,
                            preview = preview,
                            detectedLabel = preview.detectedFormat.format.displayName,
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    mutableState.update {
                        it.copy(
                            isLoading = false,
                            preview = null,
                            error = err.message ?: err.toString(),
                        )
                    }
                },
            )
        }
    }

    fun toggle(setter: (RestoreOptions, Boolean) -> RestoreOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(options = setter(it.options, enabled))
        }
    }

    fun startImport() {
        val preview = state.value.preview ?: return
        val options = state.value.options
        mutableState.update {
            it.copy(isImporting = true, progressFraction = 0f, error = null)
        }
        viewModelScope.launch {
            val res = withIOContext {
                runCatching {
                    val restorer = BackupRestorer(
                        context = context,
                        notifier = BackupNotifier(context),
                        isSync = false,
                    )
                    restorer.restore(
                        backup = preview.backup,
                        options = options,
                        onProgress = { current, total, label ->
                            val frac = if (total > 0) current.toFloat() / total.toFloat() else 0f
                            mutableState.update { st ->
                                st.copy(
                                    progressFraction = frac.coerceIn(0f, 1f),
                                    progressLabel = "$label ($current/$total)",
                                )
                            }
                        },
                    )
                }
            }
            res.fold(
                onSuccess = { summary ->
                    mutableState.update {
                        it.copy(
                            isImporting = false,
                            progressFraction = 1f,
                            summary = summary,
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    mutableState.update {
                        it.copy(
                            isImporting = false,
                            error = err.message ?: err.toString(),
                        )
                    }
                },
            )
        }
    }

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val isImporting: Boolean = false,
        val preview: UniversalImportPreview? = null,
        val detectedLabel: String? = null,
        val manualOverride: BackupSourceFormat? = null,
        val options: RestoreOptions = RestoreOptions(),
        val progressFraction: Float = 0f,
        val progressLabel: String = "",
        val summary: UniversalRestoreSummary? = null,
        val error: String? = null,
    )
}
