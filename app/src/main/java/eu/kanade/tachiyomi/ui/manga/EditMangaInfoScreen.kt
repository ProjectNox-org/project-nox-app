package eu.kanade.tachiyomi.ui.manga

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_edit_info
import tachiyomi.i18n.action_fill_from_tracker
import tachiyomi.i18n.action_save
import tachiyomi.i18n.cancelled
import tachiyomi.i18n.completed
import tachiyomi.i18n.licensed
import tachiyomi.i18n.manga_artist
import tachiyomi.i18n.manga_author
import tachiyomi.i18n.manga_description
import tachiyomi.i18n.manga_genre
import tachiyomi.i18n.manga_status
import tachiyomi.i18n.manga_title
import tachiyomi.i18n.on_hiatus
import tachiyomi.i18n.ongoing
import tachiyomi.i18n.publishing_finished
import tachiyomi.i18n.unknown
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class EditMangaInfoScreen(private val mangaId: Long) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<EditMangaInfoViewModel>(
            key = "edit-manga-$mangaId",
            factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    @Suppress("UNCHECKED_CAST")
                    return EditMangaInfoViewModel(mangaId) as T
                }
            },
        )
        val state by viewModel.state.collectAsState()

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.action_edit_info),
                    navigateUp = navigator::pop,
                )
            },
        ) { padding ->
            when (val current = state) {
                EditMangaInfoViewModel.State.Loading -> LoadingScreen(Modifier.padding(padding))
                is EditMangaInfoViewModel.State.Ready -> EditMangaInfoForm(
                    state = current,
                    contentPadding = padding,
                    onFieldChange = viewModel::update,
                    onFillFromTracker = viewModel::fillFromTracker,
                    onSave = { viewModel.save(onSaved = navigator::pop) },
                )
            }
        }
    }
}

@Composable
private fun EditMangaInfoForm(
    state: EditMangaInfoViewModel.State.Ready,
    contentPadding: androidx.compose.foundation.layout.PaddingValues,
    onFieldChange: (EditMangaInfoViewModel.State.Ready) -> Unit,
    onFillFromTracker: () -> Unit,
    onSave: () -> Unit,
) {
    Column(
        modifier = Modifier
            .padding(contentPadding)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        InfoField(
            value = state.title,
            label = stringResource(MR.strings.manga_title),
            onChange = { onFieldChange(state.copy(title = it)) },
        )
        InfoField(
            value = state.author,
            label = stringResource(MR.strings.manga_author),
            onChange = { onFieldChange(state.copy(author = it)) },
        )
        InfoField(
            value = state.artist,
            label = stringResource(MR.strings.manga_artist),
            onChange = { onFieldChange(state.copy(artist = it)) },
        )
        InfoField(
            value = state.genre,
            label = stringResource(MR.strings.manga_genre),
            onChange = { onFieldChange(state.copy(genre = it)) },
        )
        InfoField(
            value = state.description,
            label = stringResource(MR.strings.manga_description),
            singleLine = false,
            minLines = 4,
            onChange = { onFieldChange(state.copy(description = it)) },
        )
        Text(
            text = stringResource(MR.strings.manga_status),
            style = MaterialTheme.typography.labelLarge,
        )
        StatusPicker(
            status = state.status,
            onSelect = { onFieldChange(state.copy(status = it)) },
        )
        TextButton(onClick = onFillFromTracker) {
            Text(stringResource(MR.strings.action_fill_from_tracker))
        }
        Button(
            onClick = onSave,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(MR.strings.action_save))
        }
    }
}

@Composable
private fun InfoField(
    value: String,
    label: String,
    singleLine: Boolean = true,
    minLines: Int = 1,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = minLines,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun StatusPicker(status: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(
        1 to stringResource(tachiyomi.i18n.MR.strings.ongoing),
        2 to stringResource(tachiyomi.i18n.MR.strings.completed),
        3 to stringResource(tachiyomi.i18n.MR.strings.licensed),
        4 to stringResource(tachiyomi.i18n.MR.strings.publishing_finished),
        5 to stringResource(tachiyomi.i18n.MR.strings.cancelled),
        6 to stringResource(tachiyomi.i18n.MR.strings.on_hiatus),
        0 to stringResource(tachiyomi.i18n.MR.strings.unknown),
    )
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEach { (value, label) ->
            androidx.compose.material3.FilterChip(
                selected = status == value,
                onClick = { onSelect(value) },
                label = { Text(label) },
            )
        }
    }
}

class EditMangaInfoViewModel(private val mangaId: Long) : ViewModel() {

    private val getManga: GetManga = Injekt.get()
    private val updateManga: UpdateManga = Injekt.get()
    private val getTracks: GetTracks = Injekt.get()

    sealed interface State {
        data object Loading : State
        data class Ready(
            val manga: Manga,
            val title: String,
            val author: String,
            val artist: String,
            val genre: String,
            val description: String,
            val status: Int,
        ) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val manga = getManga.await(mangaId) ?: return@launch
            _state.value = State.Ready(
                manga = manga,
                title = manga.title,
                author = manga.author.orEmpty(),
                artist = manga.artist.orEmpty(),
                genre = manga.genre.orEmpty().joinToString(", "),
                description = manga.description.orEmpty(),
                status = manga.status.toInt(),
            )
        }
    }

    fun update(value: State.Ready) {
        _state.value = value
    }

    fun fillFromTracker() {
        val current = _state.value as? State.Ready ?: return
        viewModelScope.launch {
            val track = getTracks.await(mangaId).firstOrNull() ?: return@launch
            if (track.title.isNotBlank() && track.title != current.title) {
                _state.value = current.copy(title = track.title)
            }
        }
    }

    fun save(onSaved: () -> Unit) {
        val current = _state.value as? State.Ready ?: return
        viewModelScope.launch {
            val ok = updateManga.await(
                MangaUpdate(
                    id = mangaId,
                    title = current.title.trim().ifBlank { current.manga.title },
                    author = current.author.trim(),
                    artist = current.artist.trim(),
                    description = current.description.trim(),
                    genre = current.genre.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    status = current.status.toLong(),
                ),
            )
            if (ok) onSaved()
        }
    }
}
