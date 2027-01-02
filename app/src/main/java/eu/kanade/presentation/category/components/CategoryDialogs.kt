package eu.kanade.presentation.category.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import eu.kanade.core.preference.asToggleableState
import eu.kanade.presentation.category.visualName
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add
import tachiyomi.i18n.action_add_category
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_edit
import tachiyomi.i18n.action_edit_categories
import tachiyomi.i18n.action_move_category
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_rename_category
import tachiyomi.i18n.delete_category
import tachiyomi.i18n.delete_category_confirmation
import tachiyomi.i18n.error_category_exists
import tachiyomi.i18n.information_empty_category_dialog
import tachiyomi.i18n.information_required_plain
import tachiyomi.i18n.name
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.label_anime
import tachiyomi.i18n.media_type_manga
import tachiyomi.i18n.media_type_novel
import tachiyomi.i18n.media_type_streaming

@Composable
fun CategoryCreateDialog(
    onDismissRequest: () -> Unit,
    onCreate: (String, Long) -> Unit,
    categories: List<String>,
) {
    val mediaVisibility by eu.kanade.domain.ui.rememberMediaVisibility()
    val defaultMedia = remember(mediaVisibility) {
        tachiyomi.domain.category.model.Category.MediaType.valueOf(mediaVisibility.visibleFilterKeys.first())
    }
    var name by rememberSaveable { mutableStateOf("") }
    var selectedMedia by rememberSaveable(defaultMedia) {
        mutableStateOf(defaultMedia)
    }

    val focusRequester = remember { FocusRequester() }
    val trimmedName = name.trim()
    val nameAlreadyExists = remember(trimmedName, categories) {
        trimmedName.isNotEmpty() && categories.any { it.trim().equals(trimmedName, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                enabled = trimmedName.isNotEmpty() && !nameAlreadyExists,
                onClick = {
                    onCreate(trimmedName, selectedMedia.flag)
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_add_category))
        },
        text = {
            Column {
                OutlinedTextField(
                    modifier = Modifier
                        .focusRequester(focusRequester),
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(text = stringResource(MR.strings.name))
                    },
                    supportingText = {
                        val msgRes = if (trimmedName.isNotEmpty() && nameAlreadyExists) {
                            MR.strings.error_category_exists
                        } else {
                            MR.strings.information_required_plain
                        }
                        Text(text = stringResource(msgRes))
                    },
                    isError = trimmedName.isNotEmpty() && nameAlreadyExists,
                    singleLine = true,
                )

                Spacer(modifier = Modifier.padding(top = 16.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (mediaVisibility.showMangas) {
                        androidx.compose.material3.FilterChip(
                            selected = selectedMedia == tachiyomi.domain.category.model.Category.MediaType.MANGA,
                            onClick = { selectedMedia = tachiyomi.domain.category.model.Category.MediaType.MANGA },
                            label = { Text(stringResource(MR.strings.media_type_manga)) },
                        )
                    }
                    if (mediaVisibility.showAnimes) {
                        androidx.compose.material3.FilterChip(
                            selected = selectedMedia == tachiyomi.domain.category.model.Category.MediaType.ANIME,
                            onClick = { selectedMedia = tachiyomi.domain.category.model.Category.MediaType.ANIME },
                            label = { Text(stringResource(MR.strings.label_anime)) },
                        )
                    }
                    if (mediaVisibility.showNovels) {
                        androidx.compose.material3.FilterChip(
                            selected = selectedMedia == tachiyomi.domain.category.model.Category.MediaType.NOVEL,
                            onClick = { selectedMedia = tachiyomi.domain.category.model.Category.MediaType.NOVEL },
                            label = { Text(stringResource(MR.strings.media_type_novel)) },
                        )
                    }
                    if (mediaVisibility.showStreaming) {
                        androidx.compose.material3.FilterChip(
                            selected = selectedMedia == tachiyomi.domain.category.model.Category.MediaType.STREAMING,
                            onClick = { selectedMedia = tachiyomi.domain.category.model.Category.MediaType.STREAMING },
                            label = { Text(stringResource(MR.strings.media_type_streaming)) },
                        )
                    }
                }
            }
        },
    )

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

@Composable
fun CategoryRenameDialog(
    onDismissRequest: () -> Unit,
    onRename: (String) -> Unit,
    categories: List<String>,
    category: String,
) {
    var name by rememberSaveable(category) { mutableStateOf(category) }

    val focusRequester = remember { FocusRequester() }
    val trimmedName = name.trim()
    val valueHasChanged = trimmedName != category.trim()
    val nameAlreadyExists = remember(trimmedName, categories, category) {
        trimmedName.isNotEmpty() &&
            !trimmedName.equals(category.trim(), ignoreCase = true) &&
            categories.any { it.trim().equals(trimmedName, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                enabled = valueHasChanged && trimmedName.isNotEmpty() && !nameAlreadyExists,
                onClick = {
                    onRename(trimmedName)
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_rename_category))
        },
        text = {
            OutlinedTextField(
                modifier = Modifier.focusRequester(focusRequester),
                value = name,
                onValueChange = { name = it },
                label = { Text(text = stringResource(MR.strings.name)) },
                supportingText = {
                    val msgRes = if (valueHasChanged && nameAlreadyExists) {
                        MR.strings.error_category_exists
                    } else {
                        MR.strings.information_required_plain
                    }
                    Text(text = stringResource(msgRes))
                },
                isError = valueHasChanged && nameAlreadyExists,
                singleLine = true,
            )
        },
    )

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

@Composable
fun CategoryDeleteDialog(
    onDismissRequest: () -> Unit,
    onDelete: () -> Unit,
    category: String,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = {
                onDelete()
                onDismissRequest()
            }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.delete_category))
        },
        text = {
            Text(text = stringResource(MR.strings.delete_category_confirmation, category))
        },
    )
}

@Composable
fun ChangeCategoryDialog(
    initialSelection: List<CheckboxState<Category>>,
    onDismissRequest: () -> Unit,
    onEditCategories: () -> Unit,
    onConfirm: (List<Long>, List<Long>) -> Unit,
) {
    if (initialSelection.isEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = {
                tachiyomi.presentation.core.components.material.TextButton(
                    onClick = {
                        onDismissRequest()
                        onEditCategories()
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_edit_categories))
                }
            },
            dismissButton = {
                tachiyomi.presentation.core.components.material.TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            title = {
                Text(text = stringResource(MR.strings.action_move_category))
            },
            text = {
                Text(text = stringResource(MR.strings.information_empty_category_dialog))
            },
        )
        return
    }
    var selection by remember { mutableStateOf(initialSelection) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            Row {
                tachiyomi.presentation.core.components.material.TextButton(onClick = {
                    onDismissRequest()
                    onEditCategories()
                }) {
                    Text(text = stringResource(MR.strings.action_edit))
                }
                Spacer(modifier = Modifier.weight(1f))
                tachiyomi.presentation.core.components.material.TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
                tachiyomi.presentation.core.components.material.TextButton(
                    onClick = {
                        onDismissRequest()
                        onConfirm(
                            selection
                                .filter { it is CheckboxState.State.Checked || it is CheckboxState.TriState.Include }
                                .map { it.value.id },
                            selection
                                .filter { it is CheckboxState.State.None || it is CheckboxState.TriState.None }
                                .map { it.value.id },
                        )
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_move_category))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                selection.forEach { checkbox ->
                    val onChange: (CheckboxState<Category>) -> Unit = {
                        val index = selection.indexOf(it)
                        if (index != -1) {
                            val mutableList = selection.toMutableList()
                            mutableList[index] = it.next()
                            selection = mutableList.toList()
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChange(checkbox) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (checkbox) {
                            is CheckboxState.TriState -> {
                                TriStateCheckbox(
                                    state = checkbox.asToggleableState(),
                                    onClick = { onChange(checkbox) },
                                )
                            }
                            is CheckboxState.State -> {
                                Checkbox(
                                    checked = checkbox.isChecked,
                                    onCheckedChange = { onChange(checkbox) },
                                )
                            }
                        }

                        Text(
                            text = checkbox.value.visualName,
                            modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                        )
                    }
                }
            }
        },
    )
}
