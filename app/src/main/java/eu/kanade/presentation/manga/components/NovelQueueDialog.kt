// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) NovelQueueDialog.kt (AGPL-3.0).
package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.novel_dl_close
import tachiyomi.i18n.novel_dl_empty
import tachiyomi.i18n.novel_dl_failures
import tachiyomi.i18n.novel_dl_pause
import tachiyomi.i18n.novel_dl_paused
import tachiyomi.i18n.novel_dl_queue
import tachiyomi.i18n.novel_dl_resume
import tachiyomi.i18n.novel_dl_retry
import tachiyomi.i18n.novel_dl_running
import tachiyomi.i18n.novel_dl_warnings

private val NoxQueueAccentYellow = Color(0xFFFACC15)

@Composable
internal fun NovelQueueDialog(
    chapters: List<ChapterList.Item>,
    onRetry: (List<ChapterList.Item>) -> Unit,
    onDismiss: () -> Unit,
) {
    val manager = NovelDownloadManager
    val failures by manager.failedDownloads.collectAsState()
    val warnings by manager.chapterWarnings.collectAsState()
    val active by manager.downloadingChapters.collectAsState()
    val paused by manager.downloadsPaused.collectAsState()
    val failed = remember(chapters, failures) { chapters.filter { it.chapter.id in failures } }
    val saved = remember(chapters, warnings, failures) {
        chapters.filter { it.chapter.id in warnings && it.chapter.id !in failures }
    }
    val running = remember(chapters, active) { chapters.count { it.chapter.id in active } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.novel_dl_queue)) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    val label = when {
                        paused -> stringResource(MR.strings.novel_dl_paused)
                        running == 0 && failed.isEmpty() && saved.isEmpty() -> stringResource(MR.strings.novel_dl_empty)
                        else -> stringResource(MR.strings.novel_dl_running, running)
                    }
                    Text(
                        text = label,
                        color = if (paused) NoxQueueAccentYellow else MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (failed.isNotEmpty()) {
                    item {
                        QueueHeading(stringResource(MR.strings.novel_dl_failures, failed.size))
                        if (!paused) {
                            TextButton(
                                onClick = {
                                    onRetry(failed)
                                    onDismiss()
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = NoxQueueAccentYellow),
                            ) {
                                Text(stringResource(MR.strings.novel_dl_retry, failed.size))
                            }
                        }
                    }
                    items(failed) {
                        QueueEntry(it.chapter.name, failures[it.chapter.id].orEmpty(), failed = true)
                    }
                }
                if (saved.isNotEmpty()) {
                    item { QueueHeading(stringResource(MR.strings.novel_dl_warnings, saved.size)) }
                    items(saved) {
                        QueueEntry(it.chapter.name, warnings[it.chapter.id].orEmpty(), failed = false)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { manager.setPaused(!paused) },
                colors = ButtonDefaults.textButtonColors(contentColor = NoxQueueAccentYellow),
            ) {
                Text(stringResource(if (paused) MR.strings.novel_dl_resume else MR.strings.novel_dl_pause))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.novel_dl_close))
            }
        },
    )
}

@Composable
private fun QueueHeading(title: String) {
    Text(
        text = title,
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = NoxQueueAccentYellow,
    )
}

@Composable
private fun QueueEntry(title: String, reason: String, failed: Boolean) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
