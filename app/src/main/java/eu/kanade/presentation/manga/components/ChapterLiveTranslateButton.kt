package eu.kanade.presentation.manga.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.translation.live.LiveProgress
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.components.material.IconButtonTokens
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.at.live_translate_chapter_progress
import tachiyomi.i18n.at.live_translate_more_options
import tachiyomi.i18n.at.live_translate_open_now
import tachiyomi.i18n.at.live_translate_read_online
import tachiyomi.i18n.at.live_translate_stop
import tachiyomi.i18n.at.live_translate_while_reading
import tachiyomi.i18n.at.live_translate_whole_chapter

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * Action icon on un-downloaded manga chapters to read online with live translation,
 * with long-press option to pre-translate the full chapter in cache.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChapterLiveTranslateButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onTranslateWhole: (() -> Unit)? = null,
    progress: LiveProgress? = null,
    onStop: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val progressLabel = stringResource(ATMR.strings.live_translate_chapter_progress)
    val readOnlineLabel = stringResource(ATMR.strings.live_translate_read_online)
    val moreOptionsLabel = stringResource(ATMR.strings.live_translate_more_options)

    Box(modifier = modifier) {
        if (progress != null) {
            Row(
                modifier = Modifier
                    .height(IconButtonTokens.StateLayerSize)
                    .widthIn(min = IconButtonTokens.StateLayerSize)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = progressLabel,
                        onClick = { menu = true },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (progress.total > 0) {
                    CircularProgressIndicator(
                        progress = { (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) },
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = androidx.compose.ui.graphics.Color(0xFFFACC15),
                        trackColor = MaterialTheme.colorScheme.primaryContainer,
                    )
                    Text(
                        text = "${progress.done}/${progress.total}",
                        style = MaterialTheme.typography.labelSmall,
                        color = androidx.compose.ui.graphics.Color(0xFFFACC15),
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = androidx.compose.ui.graphics.Color(0xFFFACC15),
                        trackColor = MaterialTheme.colorScheme.primaryContainer,
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .size(IconButtonTokens.StateLayerSize)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = readOnlineLabel,
                        onLongClickLabel = moreOptionsLabel,
                        onLongClick = if (onTranslateWhole != null) ({ menu = true }) else null,
                        onClick = onClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box {
                    Icon(
                        imageVector = Icons.Outlined.Translate,
                        contentDescription = readOnlineLabel,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 4.dp, y = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (progress == null) {
                DropdownMenuItem(
                    text = { Text(stringResource(ATMR.strings.live_translate_while_reading)) },
                    onClick = {
                        menu = false
                        onClick()
                    },
                )
                onTranslateWhole?.let { startWhole ->
                    DropdownMenuItem(
                        text = { Text(stringResource(ATMR.strings.live_translate_whole_chapter)) },
                        onClick = {
                            menu = false
                            startWhole()
                        },
                    )
                }
            } else {
                DropdownMenuItem(
                    text = { Text(stringResource(ATMR.strings.live_translate_open_now)) },
                    onClick = {
                        menu = false
                        onClick()
                    },
                )
                onStop?.let { stopWhole ->
                    DropdownMenuItem(
                        text = { Text(stringResource(ATMR.strings.live_translate_stop)) },
                        onClick = {
                            menu = false
                            stopWhole()
                        },
                    )
                }
            }
        }
    }
}
