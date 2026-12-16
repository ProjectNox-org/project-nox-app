package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.library.UpdateErrorEntry
import eu.kanade.domain.library.UpdateErrorPreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import tachiyomi.i18n.pref_update_errors_empty
import tachiyomi.i18n.pref_update_errors
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_clear
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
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

        Scaffold(
            topBar = {
                eu.kanade.presentation.components.AppBar(
                    title = stringResource(MR.strings.pref_update_errors),
                    navigateUp = navigator::pop,
                    actions = {
                        IconButton(onClick = viewModel::clear) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteSweep,
                                contentDescription = stringResource(MR.strings.action_clear),
                            )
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
                LazyColumn(
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding(),
                    ),
                ) {
                    items(entries, key = { it.mangaId }) { entry ->
                        UpdateErrorRow(entry = entry, onRetry = { viewModel.retry(it) })
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateErrorRow(entry: UpdateErrorEntry, onRetry: (UpdateErrorEntry) -> Unit) {
    ListItem(
        headlineContent = { Text(entry.title) },
        supportingContent = {
            Text(
                text = buildString {
                    append(entry.sourceName)
                    append(" · ")
                    append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.timestamp)))
                    append('\n')
                    append(entry.message)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            IconButton(onClick = { onRetry(entry) }) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(MR.strings.action_retry),
                )
            }
        },
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.small),
    )
}

class UpdateErrorsViewModel : ViewModel() {

    private val preferences: UpdateErrorPreferences = Injekt.get()
    private val context: android.app.Application = Injekt.get()

    private val _entries = MutableStateFlow(preferences.all())
    val entries: StateFlow<List<UpdateErrorEntry>> = _entries.asStateFlow()

    fun retry(entry: UpdateErrorEntry) {
        preferences.remove(entry.mangaId)
        LibraryUpdateJob.startNow(context, mangaIds = listOf(entry.mangaId))
        refresh()
    }

    fun clear() {
        preferences.clear()
        refresh()
    }

    private fun refresh() {
        viewModelScope.launch {
            _entries.value = preferences.all()
        }
    }
}
