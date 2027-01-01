package eu.kanade.presentation.more.settings.screen.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.BackupInspectionSummary
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.universal.BackupFormatDetector
import eu.kanade.tachiyomi.data.backup.universal.BackupSourceFormat
import eu.kanade.tachiyomi.util.system.DeviceUtil
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_restore
import tachiyomi.i18n.backup_restore_content_full
import tachiyomi.i18n.backup_restore_missing_sources
import tachiyomi.i18n.backup_restore_missing_trackers
import tachiyomi.i18n.backup_summary_entries
import tachiyomi.i18n.backup_summary_preferences
import tachiyomi.i18n.backup_summary_private_extensions
import tachiyomi.i18n.backup_summary_repos
import tachiyomi.i18n.backup_summary_sources
import tachiyomi.i18n.backup_summary_title
import tachiyomi.i18n.import_open_in_other_formats
import tachiyomi.i18n.import_scenario_b_external
import tachiyomi.i18n.invalid_backup_file
import tachiyomi.i18n.invalid_backup_file_error
import tachiyomi.i18n.num_categories
import tachiyomi.i18n.pref_restore_backup
import tachiyomi.i18n.restore_miui_warning
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.SectionCard
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RestoreBackupScreen(
    private val uri: String,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<RestoreBackupViewModel>(
            factory = RestoreBackupViewModel.Factory,
            extras = CreationExtras {
                set(RestoreBackupViewModel.URI_KEY, uri)
            },
        )
        val state by viewModel.state.collectAsState()

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.pref_restore_backup),
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                )
            },
        ) { contentPadding ->
            LazyColumnWithAction(
                contentPadding = contentPadding,
                actionLabel = stringResource(MR.strings.action_restore),
                actionEnabled = !state.isValidating && !state.restoreStarted && state.canRestore && state.options.canRestore(),
                onClickAction = {
                    if (viewModel.startRestore()) {
                        navigator.pop()
                    }
                },
            ) {
                if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                    item {
                        WarningBanner(MR.strings.restore_miui_warning)
                    }
                }

                if (state.isValidating) {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.medium),
                                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.5.dp,
                                    )
                                    Text(
                                        text = state.validationStage,
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                                val fraction = state.validationProgress
                                if (fraction != null) {
                                    LinearProgressIndicator(
                                        progress = { fraction.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                Text(
                                    text = "Lendo cabeçalho e contagens sem carregar o arquivo inteiro na memória.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                state.summary?.let { summary ->
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.backup_summary_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = listOf(
                                        pluralStringResource(MR.plurals.backup_summary_entries, summary.totalEntries.toInt(), summary.totalEntries),
                                        pluralStringResource(MR.plurals.num_categories, summary.categoriesCount.toInt(), summary.categoriesCount),
                                        pluralStringResource(MR.plurals.backup_summary_sources, summary.sources.size, summary.sources.size),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = listOf(
                                        pluralStringResource(MR.plurals.backup_summary_repos, summary.extensionStoresCount.toInt(), summary.extensionStoresCount),
                                        pluralStringResource(MR.plurals.backup_summary_private_extensions, summary.privateExtensionsCount.toInt(), summary.privateExtensionsCount),
                                        pluralStringResource(MR.plurals.backup_summary_preferences, summary.preferencesCount.toInt(), summary.preferencesCount),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (state.canRestore) {
                    item {
                        SectionCard {
                            RestoreOptions.options.forEach { option ->
                                LabeledCheckbox(
                                    label = stringResource(option.label),
                                    checked = option.getter(state.options),
                                    onCheckedChange = {
                                        viewModel.toggle(option.setter, it)
                                    },
                                )
                            }
                        }
                    }
                }

                if (state.error != null) {
                    errorMessageItem(state.error)
                }
            }
        }
    }

    private fun LazyListScope.errorMessageItem(
        error: Any?,
    ) {
        item {
            SectionCard {
                Column(
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    val msg = buildAnnotatedString {
                        when (error) {
                            is MissingRestoreComponents -> {
                                appendLine(stringResource(MR.strings.backup_restore_content_full))
                                val cleanSources = error.sources.map { it.trim() }.filter { it.isNotBlank() }
                                if (cleanSources.isNotEmpty()) {
                                    appendLine()
                                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                        appendLine(stringResource(MR.strings.backup_restore_missing_sources))
                                    }
                                    cleanSources.joinTo(
                                        this,
                                        separator = "\n- ",
                                        prefix = "- ",
                                    )
                                }
                                val cleanTrackers = error.trackers.map { it.trim() }.filter { it.isNotBlank() }
                                if (cleanTrackers.isNotEmpty()) {
                                    appendLine()
                                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                        appendLine(stringResource(MR.strings.backup_restore_missing_trackers))
                                    }
                                    cleanTrackers.joinTo(
                                        this,
                                        separator = "\n- ",
                                        prefix = "- ",
                                    )
                                }
                            }

                            is InvalidRestore -> {
                                val extFormat = error.detectedExternalFormat
                                if (extFormat != null) {
                                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                        appendLine(
                                            stringResource(
                                                MR.strings.import_scenario_b_external,
                                                extFormat.displayName,
                                            ),
                                        )
                                    }
                                    appendLine()
                                }
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(stringResource(MR.strings.invalid_backup_file))
                                }
                                appendLine(error.uri.toString())

                                appendLine()

                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(stringResource(MR.strings.invalid_backup_file_error))
                                }
                                appendLine(error.message)
                            }

                            else -> {
                                appendLine(error.toString())
                            }
                        }
                    }

                    SelectionContainer {
                        Text(text = msg)
                    }
                    if (error is InvalidRestore && error.detectedExternalFormat != null && error.uri != null) {
                        val nav = LocalNavigator.currentOrThrow
                        androidx.compose.material3.Button(
                            onClick = { nav.replace(ImportOtherFormatsScreen(error.uri.toString())) },
                        ) {
                            Text(stringResource(MR.strings.import_open_in_other_formats))
                        }
                    }
                }
            }
        }
    }
}

class RestoreBackupViewModel(
    private val context: Context,
    private val uri: String,
) : StateViewModel<RestoreBackupViewModel.State>(State()) {

    companion object {
        val URI_KEY = CreationExtras.Key<String>()

        val Factory = viewModelFactory {
            initializer {
                RestoreBackupViewModel(
                    context = Injekt.get<Application>(),
                    uri = get(URI_KEY)!!,
                )
            }
        }
    }

    init {
        // Decoding a full backup (up to ~48 MB with embedded extensions) must not run on the main
        // thread; validate off the UI dispatcher and publish the result through the StateFlow.
        viewModelScope.launch {
            withIOContext {
                validate(uri.toUri())
            }
        }
    }

    fun toggle(setter: (RestoreOptions, Boolean) -> RestoreOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    fun startRestore(): Boolean {
        if (state.value.restoreStarted || !state.value.canRestore || state.value.isValidating) return false
        mutableState.update { it.copy(restoreStarted = true) }
        BackupRestoreJob.start(
            context = context,
            uri = uri.toUri(),
            options = state.value.options,
        )
        return true
    }

    private fun validate(uri: Uri) {
        val results = try {
            BackupFileValidator(context).validate(uri) { stage, fraction ->
                mutableState.update {
                    it.copy(
                        isValidating = true,
                        validationStage = stage,
                        validationProgress = fraction,
                    )
                }
            }
        } catch (e: Exception) {
            val detected = runCatching { BackupFormatDetector.detect(context, uri) }.getOrNull()
            val externalFormat = detected?.format?.takeIf {
                it != BackupSourceFormat.UNKNOWN && it != BackupSourceFormat.TACHIBK
            }
            setError(
                error = InvalidRestore(uri, e.message.toString(), externalFormat),
                canRestore = false,
                summary = null,
            )
            return
        }

        if (results.missingSources.isNotEmpty() || results.missingTrackers.isNotEmpty()) {
            setError(
                error = MissingRestoreComponents(uri, results.missingSources, results.missingTrackers),
                canRestore = true,
                summary = results.summary,
            )
            return
        }

        setError(error = null, canRestore = true, summary = results.summary)
    }

    private fun setError(error: Any?, canRestore: Boolean, summary: BackupInspectionSummary?) {
        mutableState.update {
            it.copy(
                error = error,
                canRestore = canRestore,
                isValidating = false,
                validationProgress = 1f,
                summary = summary,
            )
        }
    }

    @Immutable
    data class State(
        val error: Any? = null,
        val canRestore: Boolean = false,
        val isValidating: Boolean = true,
        val validationStage: String = "Abrindo arquivo de backup…",
        val validationProgress: Float? = null,
        val summary: BackupInspectionSummary? = null,
        val restoreStarted: Boolean = false,
        val options: RestoreOptions = RestoreOptions(),
    )
}

private data class MissingRestoreComponents(
    val uri: Uri,
    val sources: List<String>,
    val trackers: List<String>,
)

private data class InvalidRestore(
    val uri: Uri? = null,
    val message: String,
    val detectedExternalFormat: BackupSourceFormat? = null,
)
