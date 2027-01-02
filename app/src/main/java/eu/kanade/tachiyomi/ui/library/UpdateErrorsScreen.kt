package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.library.UpdateErrorEntry
import eu.kanade.domain.library.UpdateErrorPreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_clear
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_retry_all
import tachiyomi.i18n.copied_to_clipboard_plain
import tachiyomi.i18n.pref_update_errors
import tachiyomi.i18n.pref_update_errors_empty
import tachiyomi.i18n.update_errors_already_running
import tachiyomi.i18n.update_errors_clear_message
import tachiyomi.i18n.update_errors_clear_title
import tachiyomi.i18n.update_errors_retry_all_started
import tachiyomi.i18n.update_errors_retrying_single
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.DateFormat
import java.util.Date

class UpdateErrorsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<UpdateErrorsViewModel>()
        val entries by viewModel.entries.collectAsState()
        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val copiedMsg = stringResource(MR.strings.copied_to_clipboard_plain)
        var showClearDialog by remember { mutableStateOf(false) }

        LaunchedEffect(viewModel) {
            viewModel.messages.collect { msg ->
                snackbarHostState.showSnackbar(msg)
            }
        }

        if (showClearDialog) {
            AlertDialog(
                onDismissRequest = { showClearDialog = false },
                title = { Text(stringResource(MR.strings.update_errors_clear_title)) },
                text = { Text(stringResource(MR.strings.update_errors_clear_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showClearDialog = false
                            viewModel.clear()
                        },
                    ) {
                        Text(stringResource(MR.strings.action_clear))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = { scrollBehavior ->
                eu.kanade.presentation.components.AppBar(
                    title = stringResource(MR.strings.pref_update_errors),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                    actions = {
                        if (entries.isNotEmpty()) {
                            TextButton(onClick = viewModel::retryAll) {
                                Text(stringResource(MR.strings.action_retry_all))
                            }
                            IconButton(onClick = { showClearDialog = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteSweep,
                                    contentDescription = stringResource(MR.strings.action_clear),
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            if (entries.isEmpty()) {
                EmptyScreen(
                    stringRes = MR.strings.pref_update_errors_empty,
                    modifier = Modifier.padding(padding),
                )
            } else {
                val layoutDirection = LocalLayoutDirection.current
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(layoutDirection),
                        top = padding.calculateTopPadding(),
                        end = padding.calculateEndPadding(layoutDirection),
                        bottom = padding.calculateBottomPadding(),
                    ),
                ) {
                    items(entries, key = { it.mangaId }) { entry ->
                        UpdateErrorRow(
                            entry = entry,
                            onOpenWork = { navigator.push(MangaScreen(entry.mangaId)) },
                            onRetry = { viewModel.retry(it) },
                            onCopied = {
                                scope.launch { snackbarHostState.showSnackbar(copiedMsg) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateErrorRow(
    entry: UpdateErrorEntry,
    onOpenWork: () -> Unit,
    onRetry: (UpdateErrorEntry) -> Unit,
    onCopied: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val formattedDate = remember(entry.timestamp, dateFormat) { dateFormat.format(Date(entry.timestamp)) }
    var expanded by remember(entry.mangaId, entry.message) { mutableStateOf(false) }

    ListItem(
        headlineContent = {
            Text(
                text = entry.title,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${entry.sourceName} · $formattedDate",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = entry.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { expanded = !expanded },
                )
            }
        },
        trailingContent = {
            Row {
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("${entry.title}\n${entry.sourceName}\n${entry.message}"))
                        onCopied()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(MR.strings.action_copy_to_clipboard),
                    )
                }
                IconButton(onClick = { onRetry(entry) }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(MR.strings.action_retry),
                    )
                }
            }
        },
        modifier = Modifier
            .clickable(onClick = onOpenWork)
            .padding(horizontal = MaterialTheme.padding.small),
    )
}

class UpdateErrorsViewModel : ViewModel() {

    private val preferences: UpdateErrorPreferences = Injekt.get()
    private val context: android.app.Application = Injekt.get()

    val entries: StateFlow<List<UpdateErrorEntry>> = preferences.raw.changes()
        .map { preferences.all() }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    fun retry(entry: UpdateErrorEntry) {
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) {
                LibraryUpdateJob.startNow(context, mangaIds = listOf(entry.mangaId))
            }
            if (started) {
                withContext(Dispatchers.IO) { preferences.remove(entry.mangaId) }
                _messages.tryEmit(context.ctxStringResource(MR.strings.update_errors_retrying_single, entry.title))
            } else {
                _messages.tryEmit(context.ctxStringResource(MR.strings.update_errors_already_running))
            }
        }
    }

    fun retryAll() {
        val current = entries.value
        if (current.isEmpty()) return
        val ids = current.map { it.mangaId }
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) {
                LibraryUpdateJob.startNow(context, mangaIds = ids)
            }
            if (started) {
                withContext(Dispatchers.IO) { preferences.removeAll(ids) }
                _messages.tryEmit(context.ctxStringResource(MR.strings.update_errors_retry_all_started, ids.size))
            } else {
                _messages.tryEmit(context.ctxStringResource(MR.strings.update_errors_already_running))
            }
        }
    }

    fun clear() {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.clear()
        }
    }
}
