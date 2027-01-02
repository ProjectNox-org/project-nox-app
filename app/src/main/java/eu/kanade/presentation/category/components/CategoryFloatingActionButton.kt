package eu.kanade.presentation.category.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.shouldExpandFAB

@Composable
fun CategoryFloatingActionButton(
    lazyListState: LazyListState,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expanded = lazyListState.shouldExpandFAB()
    val addLabel = stringResource(MR.strings.action_add)
    SmallExtendedFloatingActionButton(
        text = { Text(text = addLabel) },
        icon = {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = if (expanded) null else addLabel,
            )
        },
        onClick = onCreate,
        expanded = expanded,
        modifier = modifier.semantics {
            contentDescription = addLabel
        },
    )
}
