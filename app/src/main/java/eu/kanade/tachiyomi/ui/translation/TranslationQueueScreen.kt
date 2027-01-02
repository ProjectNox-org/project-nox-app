package eu.kanade.tachiyomi.ui.translation

import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_move_down
import tachiyomi.i18n.action_move_up
import tachiyomi.i18n.action_pause
import tachiyomi.i18n.action_resume
import tachiyomi.i18n.completed
import tachiyomi.i18n.label_translation_queue
import tachiyomi.i18n.translation_history_pages_progress
import tachiyomi.i18n.translation_history_title
import tachiyomi.i18n.translation_queue_cancel_all
import tachiyomi.i18n.translation_queue_cancel_all_body
import tachiyomi.i18n.translation_queue_cancel_all_title
import tachiyomi.i18n.translation_queue_cancel_item
import tachiyomi.i18n.translation_queue_clear_completed
import tachiyomi.i18n.translation_queue_completed_cleared
import tachiyomi.i18n.translation_queue_empty
import tachiyomi.i18n.translation_queue_empty_subtitle
import tachiyomi.i18n.translation_queue_error_details
import tachiyomi.i18n.translation_queue_failed
import tachiyomi.i18n.translation_queue_move_to_top
import tachiyomi.i18n.translation_queue_no_failed
import tachiyomi.i18n.translation_queue_pause_all
import tachiyomi.i18n.translation_queue_pending
import tachiyomi.i18n.translation_queue_resume_all
import tachiyomi.i18n.translation_queue_resume_incomplete
import tachiyomi.i18n.translation_queue_resumed_count
import tachiyomi.i18n.translation_queue_retried_count
import tachiyomi.i18n.translation_queue_retry_failed
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.translation.PersistedTranslationJob
import eu.kanade.translation.PersistedTranslationState
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.TranslationQueueStore
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * Dedicated Translation Queue screen (Issue #111 §22.1–§22.2), mirroring DownloadQueueScreen
 * with real per-page progress, ETA, 12 states, full queue controls, and link to History.
 */
object TranslationQueueScreen : Screen() {

    @Suppress("unused")
    private fun readResolve(): Any = TranslationQueueScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val manager = remember { Injekt.get<TranslationManager>() }
        val queueStore = remember(context) {
            TranslationQueueStore(File(context.filesDir, "translation_queue.json"))
        }
        val liveQueue by manager.queueState.collectAsState()
        var refreshTick by remember { mutableIntStateOf(0) }
        var confirmCancelAll by remember { mutableStateOf(false) }
        var errorDetailJob by remember { mutableStateOf<PersistedTranslationJob?>(null) }

        DisposableEffect(Unit) {
            refreshTick++
            onDispose { }
        }

        val persistedJobs by androidx.compose.runtime.produceState<List<PersistedTranslationJob>>(
            initialValue = emptyList(),
            key1 = liveQueue,
            key2 = refreshTick,
        ) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { queueStore.loadAll() }.getOrDefault(emptyList())
            }
        }
        val pendingCount = remember(persistedJobs) {
            persistedJobs.count {
                it.state in setOf(
                    PersistedTranslationState.PENDING,
                    PersistedTranslationState.PREPARING,
                    PersistedTranslationState.EXTRACTING_OCR,
                    PersistedTranslationState.TRANSLATING,
                    PersistedTranslationState.RENDERING,
                    PersistedTranslationState.FINALIZING,
                    PersistedTranslationState.WAITING_NETWORK,
                    PersistedTranslationState.WAITING_TRANSLATOR,
                    PersistedTranslationState.WAITING_MODELS,
                    PersistedTranslationState.PAUSED,
                )
            }
        }
        val completedCount = remember(persistedJobs) {
            persistedJobs.count {
                it.state == PersistedTranslationState.COMPLETED ||
                    it.state == PersistedTranslationState.SKIPPED_SAME_LANGUAGE
            }
        }
        val failedCount = remember(persistedJobs) {
            persistedJobs.count { it.state == PersistedTranslationState.FAILED }
        }
        val isRunning = remember(liveQueue, refreshTick) {
            manager.isRunning || liveQueue.any {
                it.status == eu.kanade.translation.model.Translation.State.TRANSLATING
            }
        }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = { scrollBehavior ->
                        AppBar(
                            title = if (pendingCount > 0) "${stringResource(MR.strings.label_translation_queue)} ($pendingCount)" else stringResource(MR.strings.label_translation_queue),
                            navigateUp = navigator::pop,
                            scrollBehavior = scrollBehavior,
                            backgroundColor = if (isBackgroundActive) Color.Transparent else null,
                            actions = {
                                AppBarActions(
                                    listOf(
                                        AppBar.Action(
                                            title = stringResource(MR.strings.translation_history_title),
                                            icon = Icons.Outlined.History,
                                            onClick = { navigator.push(TranslationHistoryScreen) },
                                        ),
                                        AppBar.OverflowAction(
                                            title = stringResource(MR.strings.translation_queue_retry_failed),
                                            onClick = {
                                                val retried = queueStore.retryFailed()
                                                if (retried > 0) {
                                                    manager.startTranslation()
                                                    context.toast(context.ctxStringResource(MR.strings.translation_queue_retried_count, retried))
                                                } else {
                                                    context.toast(context.ctxStringResource(MR.strings.translation_queue_no_failed))
                                                }
                                                refreshTick++
                                            },
                                        ),
                                        AppBar.OverflowAction(
                                            title = stringResource(MR.strings.translation_queue_resume_incomplete),
                                            onClick = {
                                                val resumed = queueStore.resumeIncomplete()
                                                if (resumed > 0) {
                                                    manager.startTranslation()
                                                    context.toast(context.ctxStringResource(MR.strings.translation_queue_resumed_count, resumed))
                                                }
                                                refreshTick++
                                            },
                                        ),
                                        AppBar.OverflowAction(
                                            title = stringResource(MR.strings.translation_queue_clear_completed),
                                            onClick = {
                                                queueStore.clearCompleted()
                                                context.toast(context.ctxStringResource(MR.strings.translation_queue_completed_cleared))
                                                refreshTick++
                                            },
                                        ),
                                        AppBar.OverflowAction(
                                            title = stringResource(MR.strings.translation_queue_cancel_all),
                                            onClick = { confirmCancelAll = true },
                                        ),
                                    ),
                                )
                            },
                        )
                    },
            floatingActionButton = {
                if (persistedJobs.isNotEmpty()) {
                    SmallExtendedFloatingActionButton(
                        text = {
                            Text(
                                stringResource(
                                    if (isRunning) MR.strings.translation_queue_pause_all else MR.strings.translation_queue_resume_all,
                                ),
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = if (isRunning) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            if (isRunning) {
                                manager.pauseTranslation()
                                queueStore.pauseAll()
                            } else {
                                queueStore.resumeIncomplete()
                                manager.startTranslation()
                            }
                            refreshTick++
                        },
                    )
                }
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        SummaryMetric(stringResource(MR.strings.translation_queue_pending), pendingCount)
                        SummaryMetric(stringResource(MR.strings.completed), completedCount)
                        SummaryMetric(stringResource(MR.strings.translation_queue_failed), failedCount)
                    }
                }

                if (persistedJobs.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Translate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(56.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = stringResource(MR.strings.translation_queue_empty),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(MR.strings.translation_queue_empty_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 92.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(persistedJobs, key = { _, j -> j.chapterId }) { index, job ->
                            val liveItem = liveQueue.find { it.chapter.id == job.chapterId }
                            val donePages = maxOf(job.completedPages.size, liveItem?.progress?.completedPages ?: 0)
                            val totalPages = maxOf(job.totalPages, liveItem?.progress?.totalPages ?: 0)
                            val pct = (liveItem?.progress?.progressPercent ?: job.progressPercent)
                                ?: if (totalPages > 0) ((donePages * 100) / totalPages).coerceIn(0, 100) else 0
                            val etaLabel = computeEtaLabel(job, donePages, totalPages)

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = job.mangaTitle,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = job.chapterName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val metaParts = buildList {
                                                add("${job.fromLangName} → ${job.toLangName}")
                                                if (job.engineName.isNotBlank()) add(job.engineName)
                                            }.joinToString(" · ")
                                            Text(
                                                text = metaParts,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = if (totalPages > 0) "$pct%" else job.state.displayLabelPtBr(),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (job.state == PersistedTranslationState.FAILED) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    }

                                    if (totalPages > 0) {
                                        LinearProgressIndicator(
                                            progress = { (pct / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val pagesText = if (totalPages > 0) {
                                            stringResource(MR.strings.translation_history_pages_progress, donePages, totalPages)
                                        } else {
                                            ""
                                        }
                                        val detail = listOfNotNull(
                                            job.state.displayLabelPtBr(),
                                            pagesText.takeIf { it.isNotBlank() },
                                            etaLabel,
                                        ).joinToString(" · ")
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        if (index > 0) {
                                            IconButton(onClick = { queueStore.moveToTop(job.chapterId); refreshTick++ }) {
                                                Icon(Icons.Outlined.VerticalAlignTop, contentDescription = stringResource(MR.strings.translation_queue_move_to_top))
                                            }
                                            IconButton(onClick = { queueStore.moveJob(job.chapterId, -1); refreshTick++ }) {
                                                Icon(Icons.Outlined.ArrowUpward, contentDescription = stringResource(MR.strings.action_move_up))
                                            }
                                        }
                                        if (index < persistedJobs.lastIndex) {
                                            IconButton(onClick = { queueStore.moveJob(job.chapterId, +1); refreshTick++ }) {
                                                Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(MR.strings.action_move_down))
                                            }
                                        }
                                        if (!job.errorMessage.isNullOrBlank()) {
                                            IconButton(onClick = { errorDetailJob = job }) {
                                                Icon(
                                                    Icons.Outlined.ErrorOutline,
                                                    contentDescription = stringResource(MR.strings.translation_queue_error_details),
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                        if (job.state == PersistedTranslationState.PAUSED ||
                                            job.state == PersistedTranslationState.FAILED ||
                                            job.state == PersistedTranslationState.CANCELLED ||
                                            job.state == PersistedTranslationState.PARTIALLY_COMPLETED
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    queueStore.updateState(job.chapterId, PersistedTranslationState.PENDING, null)
                                                    manager.startTranslation()
                                                    refreshTick++
                                                },
                                            ) {
                                                Icon(
                                                    if (job.state == PersistedTranslationState.FAILED) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                                                    contentDescription = stringResource(MR.strings.action_resume),
                                                )
                                            }
                                        } else if (job.state != PersistedTranslationState.COMPLETED &&
                                            job.state != PersistedTranslationState.SKIPPED_SAME_LANGUAGE
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    queueStore.updateState(job.chapterId, PersistedTranslationState.PAUSED, null)
                                                    refreshTick++
                                                },
                                            ) {
                                                Icon(Icons.Outlined.Pause, contentDescription = stringResource(MR.strings.action_pause))
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                liveItem?.let { manager.cancelQueuedTranslation(it) }
                                                queueStore.updateState(job.chapterId, PersistedTranslationState.CANCELLED, null)
                                                refreshTick++
                                            },
                                        ) {
                                            Icon(Icons.Outlined.Cancel, contentDescription = stringResource(MR.strings.translation_queue_cancel_item))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (confirmCancelAll) {
            AlertDialog(
                onDismissRequest = { confirmCancelAll = false },
                title = { Text(stringResource(MR.strings.translation_queue_cancel_all_title)) },
                text = { Text(stringResource(MR.strings.translation_queue_cancel_all_body)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmCancelAll = false
                            manager.clearQueue()
                            queueStore.cancelAllActive()
                            refreshTick++
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(MR.strings.action_cancel)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmCancelAll = false }) { Text(stringResource(MR.strings.action_close)) }
                },
            )
        }

        errorDetailJob?.let { j ->
            AlertDialog(
                onDismissRequest = { errorDetailJob = null },
                title = { Text(stringResource(MR.strings.translation_queue_error_details)) },
                text = { Text("${j.mangaTitle} — ${j.chapterName}\n\n${j.errorMessage.orEmpty()}") },
                confirmButton = {
                    TextButton(onClick = { errorDetailJob = null }) { Text(stringResource(MR.strings.action_close)) }
                },
            )
        }
            }
        }
    }

    @Composable
    private fun SummaryMetric(label: String, value: Int) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "$value",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    private fun computeEtaLabel(job: PersistedTranslationJob, donePages: Int, totalPages: Int): String? {
        if (donePages <= 0 || totalPages <= donePages) return null
        val start = job.startedAtMs ?: return null
        val elapsedMs = (System.currentTimeMillis() - start).coerceAtLeast(1_000L)
        val remSec = ((elapsedMs / donePages.toDouble()) * (totalPages - donePages) / 1000.0).toLong()
        return if (remSec >= 60) "~${remSec / 60}m ${remSec % 60}s" else "~${remSec}s"
    }
}
