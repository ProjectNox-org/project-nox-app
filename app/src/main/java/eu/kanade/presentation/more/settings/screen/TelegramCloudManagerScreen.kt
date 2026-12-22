package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
import eu.kanade.tachiyomi.data.telegram.TelegramWorkDestination
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.telegram.CloudManga
import eu.kanade.tachiyomi.data.telegram.LocalScanSeries
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import androidx.compose.ui.platform.LocalContext
import tachiyomi.i18n.telegram_cloud_toolbar_title
import tachiyomi.i18n.telegram_cloud_sync_action
import tachiyomi.i18n.telegram_cloud_send_queued_toast
import tachiyomi.i18n.telegram_cloud_send_from_local
import tachiyomi.i18n.telegram_cloud_send_all_local
import tachiyomi.i18n.telegram_cloud_send_action_short
import tachiyomi.i18n.telegram_cloud_search_hint
import tachiyomi.i18n.telegram_cloud_scanning_local
import tachiyomi.i18n.telegram_cloud_queue_summary
import tachiyomi.i18n.telegram_cloud_queue_clear
import tachiyomi.i18n.telegram_cloud_no_results_for
import tachiyomi.i18n.telegram_cloud_manga_deleted
import tachiyomi.i18n.telegram_cloud_local_safety_promise
import tachiyomi.i18n.telegram_cloud_local_empty
import tachiyomi.i18n.telegram_cloud_empty_local_description
import tachiyomi.i18n.telegram_cloud_empty_local
import tachiyomi.i18n.telegram_cloud_downloading_single_chapter
import tachiyomi.i18n.telegram_cloud_downloading_progress
import tachiyomi.i18n.telegram_cloud_download_saved
import tachiyomi.i18n.telegram_cloud_download_all
import tachiyomi.i18n.telegram_cloud_deleting_manga
import tachiyomi.i18n.telegram_cloud_deleting_chapter
import tachiyomi.i18n.telegram_cloud_delete_manga_dialog_title
import tachiyomi.i18n.telegram_cloud_delete_manga_dialog_text
import tachiyomi.i18n.telegram_cloud_delete_manga
import tachiyomi.i18n.telegram_cloud_delete_chapter
import tachiyomi.i18n.telegram_cloud_chapters_count
import tachiyomi.i18n.telegram_cloud_chapter_saved
import tachiyomi.i18n.telegram_cloud_chapter_download_error
import tachiyomi.i18n.telegram_cloud_chapter_deleted
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.manga_download
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_cancel
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.tg_cloud_chat_group_id_hint
import tachiyomi.i18n.tg_cloud_connect_tdlib
import tachiyomi.i18n.tg_cloud_create_topic_bot
import tachiyomi.i18n.tg_cloud_creating_topic
import tachiyomi.i18n.tg_cloud_discover_forum_topics
import tachiyomi.i18n.tg_cloud_discovering_topics
import tachiyomi.i18n.tg_cloud_discovery_bot_partial
import tachiyomi.i18n.tg_cloud_discovery_user_complete
import tachiyomi.i18n.tg_cloud_group_topics_count
import tachiyomi.i18n.tg_cloud_invalid_topic_input
import tachiyomi.i18n.tg_cloud_local_scan_caps_size
import tachiyomi.i18n.tg_cloud_local_scan_in_cloud
import tachiyomi.i18n.tg_cloud_local_scan_over_limit
import tachiyomi.i18n.tg_cloud_local_scan_topic_suffix
import tachiyomi.i18n.tg_cloud_queue_skipped_badge
import tachiyomi.i18n.tg_cloud_queue_state_cancelled
import tachiyomi.i18n.tg_cloud_queue_state_completed
import tachiyomi.i18n.tg_cloud_queue_state_failed
import tachiyomi.i18n.tg_cloud_queue_state_packaging
import tachiyomi.i18n.tg_cloud_queue_state_pending
import tachiyomi.i18n.tg_cloud_queue_state_translating
import tachiyomi.i18n.tg_cloud_queue_state_uploading
import tachiyomi.i18n.tg_cloud_queue_state_verifying
import tachiyomi.i18n.tg_cloud_save_destination
import tachiyomi.i18n.tg_cloud_set_work_topic_cd
import tachiyomi.i18n.tg_cloud_summary_chat
import tachiyomi.i18n.tg_cloud_summary_global
import tachiyomi.i18n.tg_cloud_summary_topic
import tachiyomi.i18n.tg_cloud_topic_general_tag
import tachiyomi.i18n.tg_cloud_topic_id_or_link_optional
import tachiyomi.i18n.tg_cloud_topic_label_optional
import tachiyomi.i18n.tg_cloud_use_global
import tachiyomi.i18n.tg_cloud_work_dest_desc
import tachiyomi.i18n.tg_cloud_work_dest_title
import tachiyomi.i18n.tg_topic_full_title_dialog

class TelegramCloudManagerScreen : Screen() {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val cloudManager = remember { Injekt.get<TelegramCloudManager>() }
        val telegramPrefs = remember { Injekt.get<tachiyomi.domain.telegram.TelegramPreferences>() }
        val networkHelper = remember { Injekt.get<eu.kanade.tachiyomi.network.NetworkHelper>() }
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }

        val mangas by cloudManager.cloudIndexFlow.collectAsState()
        var libraryMangaIds by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
        var searchQuery by remember { mutableStateOf<String?>(null) }
        var isSyncing by remember { mutableStateOf(false) }
        var downloadingManga by remember { mutableStateOf<String?>(null) }
        var downloadProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        val expandedMap = remember { mutableStateMapOf<String, Boolean>() }
        var downloadingChapterKey by remember { mutableStateOf<String?>(null) }
        var mangaToDelete by remember { mutableStateOf<CloudManga?>(null) }
        var topicTargetWork by remember { mutableStateOf<Pair<Long, String>?>(null) }
        var workDestinationsVersion by remember { mutableStateOf(0) }
        val localQueue by cloudManager.localUploadQueue.collectAsState()
        val isLocalQueueRunning by cloudManager.isLocalQueueRunning.collectAsState()
        var showLocalPicker by remember { mutableStateOf(false) }
        var localScanLoading by remember { mutableStateOf(false) }
        var localSeries by remember { mutableStateOf<List<LocalScanSeries>>(emptyList()) }

        val filteredMangas = remember(mangas, searchQuery) {
            val query = searchQuery?.trim()
            if (query.isNullOrEmpty()) {
                mangas
            } else {
                mangas.filter { it.title.contains(query, ignoreCase = true) }
            }
        }

        LaunchedEffect(Unit) {
            cloudManager.initializeTdlib()
            cloudManager.getCloudIndex()
            libraryMangaIds = runCatching {
                Injekt.get<tachiyomi.domain.manga.interactor.GetLibraryManga>().await()
                    .associate {
                        tachiyomi.domain.manga.service.TitleNormalizer.normalizeForDuplicate(it.manga.title) to it.manga.id
                    }
            }.getOrDefault(emptyMap())
        }

        Scaffold(
            topBar = {
                SearchToolbar(
                    titleContent = { AppBarTitle(stringResource(MR.strings.telegram_cloud_toolbar_title)) },
                    searchQuery = searchQuery,
                    onChangeSearchQuery = { searchQuery = it },
                    placeholderText = stringResource(MR.strings.telegram_cloud_search_hint),
                    navigateUp = { navigator.pop() },
                    actions = {
                        IconButton(
                            onClick = {
                                showLocalPicker = true
                                localScanLoading = true
                                scope.launch {
                                    localSeries = cloudManager.scanLocalSourceSeries()
                                    localScanLoading = false
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.CloudUpload, contentDescription = stringResource(MR.strings.telegram_cloud_send_from_local))
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    isSyncing = true
                                    try {
                                        cloudManager.syncFromTelegram()
                                    } catch (_: Exception) {
                                    } finally {
                                        isSyncing = false
                                    }
                                }
                            },
                            enabled = !isSyncing
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Outlined.CloudSync, contentDescription = stringResource(MR.strings.telegram_cloud_sync_action))
                            }
                        }
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                if (localQueue.isNotEmpty()) {
                    val pendingOrActive = localQueue.count {
                        it.status == "PENDING" ||
                            it.status == "TRANSLATING" ||
                            it.status == "PACKAGING" ||
                            it.status == "UPLOADING" ||
                            it.status == "VERIFYING"
                    }
                    val completedCount = localQueue.count { it.status == "COMPLETED" }
                    val skippedCount = localQueue.count { it.status == "SKIPPED_DUPLICATE" }
                    val failedCount = localQueue.count { it.status == "FAILED" || it.status == "CANCELLED" }
                    val totalActiveOrDone = localQueue.count { it.status != "SKIPPED_DUPLICATE" }.coerceAtLeast(1)
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val summaryText = buildString {
                                append(
                                    stringResource(
                                        MR.strings.telegram_cloud_queue_summary,
                                        completedCount,
                                        totalActiveOrDone,
                                        pendingOrActive,
                                        failedCount,
                                    ),
                                )
                                if (skippedCount > 0) {
                                    append(" • ")
                                    append(skippedCount)
                                    append(" ")
                                    append(stringResource(MR.strings.tg_cloud_queue_skipped_badge))
                                }
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val activeItem = localQueue.firstOrNull {
                                it.status == "TRANSLATING" ||
                                    it.status == "PACKAGING" ||
                                    it.status == "UPLOADING" ||
                                    it.status == "VERIFYING"
                            }
                            if (activeItem != null) {
                                val detailText = activeItem.stageDetail.takeIf { it.isNotBlank() }
                                    ?: "${localizeQueueStatus(activeItem.status)} (${activeItem.progressPercent}%)"
                                Text(
                                    text = "${activeItem.mangaTitle} — ${activeItem.chapterName} • $detailText",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isLocalQueueRunning || pendingOrActive > 0) {
                                val barProgress = if (activeItem != null &&
                                    (activeItem.status == "UPLOADING" || activeItem.status == "TRANSLATING") &&
                                    activeItem.progressPercent > 0
                                ) {
                                    (activeItem.progressPercent / 100f).coerceIn(0f, 1f)
                                } else {
                                    (completedCount.toFloat() / totalActiveOrDone.toFloat()).coerceIn(0f, 1f)
                                }
                                LinearProgressIndicator(
                                    progress = { barProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            val visibleIssuesOrActive = localQueue
                                .filter {
                                    it.id != activeItem?.id && (
                                        it.status == "FAILED" ||
                                            it.status == "TRANSLATING" ||
                                            it.status == "PACKAGING" ||
                                            it.status == "UPLOADING" ||
                                            it.status == "VERIFYING"
                                        )
                                }
                                .takeLast(4)
                            visibleIssuesOrActive.forEach { qItem ->
                                val detail = qItem.errorReason.takeIf { it.isNotBlank() }
                                    ?: qItem.stageDetail.takeIf { it.isNotBlank() }
                                    ?: localizeQueueStatus(qItem.status)
                                Text(
                                    text = "• ${qItem.mangaTitle} — ${qItem.chapterName}: $detail",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (qItem.status == "FAILED") {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (pendingOrActive > 0 || isLocalQueueRunning) {
                                    TextButton(onClick = { cloudManager.cancelLocalUploadQueue() }) {
                                        Text(stringResource(MR.strings.action_cancel))
                                    }
                                }
                                if (failedCount > 0) {
                                    TextButton(onClick = { cloudManager.retryFailedLocalUploads() }) {
                                        Text(stringResource(MR.strings.action_retry))
                                    }
                                }
                                if (!isLocalQueueRunning && pendingOrActive == 0) {
                                    TextButton(onClick = { cloudManager.clearCompletedLocalQueue() }) {
                                        Text(stringResource(MR.strings.telegram_cloud_queue_clear))
                                    }
                                }
                            }
                        }
                    }
                }
                if (mangas.isEmpty() && !isSyncing) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(MR.strings.telegram_cloud_empty_local),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(MR.strings.telegram_cloud_empty_local_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    isSyncing = true
                                    try {
                                        cloudManager.syncFromTelegram()
                                    } finally {
                                        isSyncing = false
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Outlined.CloudSync, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(MR.strings.telegram_cloud_sync_action))
                        }
                    }
                } else if (filteredMangas.isEmpty() && !searchQuery.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(MR.strings.no_results_found),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(MR.strings.telegram_cloud_no_results_for, searchQuery?.trim() ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(filteredMangas, key = { index, manga -> "${index}_${manga.title}" }) { _, manga ->
                            val isExpanded = expandedMap[manga.title] == true
                            val isDownloadingThis = downloadingManga == manga.title

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.MenuBook,
                                            contentDescription = null,
                                            modifier = Modifier.size(32.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        val resolvedMangaId = remember(manga.title, libraryMangaIds) {
                                            libraryMangaIds[
                                                tachiyomi.domain.manga.service.TitleNormalizer.normalizeForDuplicate(manga.title),
                                            ] ?: 0L
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            val workDest = remember(resolvedMangaId, manga.title, workDestinationsVersion) {
                                                TelegramCloudDestination.findWorkDestination(
                                                    telegramPrefs,
                                                    mangaId = resolvedMangaId,
                                                    mangaTitle = manga.title,
                                                )
                                            }
                                            Text(
                                                text = manga.title,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = stringResource(MR.strings.telegram_cloud_chapters_count, manga.chapters.size),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            val destSummary = when {
                                                workDest?.topicId != null -> stringResource(MR.strings.tg_cloud_summary_topic, workDest.topicId) +
                                                    (workDest.topicTitle?.let { " ($it)" } ?: "")
                                                workDest?.chatId?.isNotBlank() == true -> stringResource(MR.strings.tg_cloud_summary_chat, workDest.chatId)
                                                else -> stringResource(MR.strings.tg_cloud_summary_global)
                                            }
                                            Text(
                                                text = destSummary,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (workDest != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = { topicTargetWork = resolvedMangaId to manga.title },
                                            enabled = downloadingManga == null && downloadingChapterKey == null,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Forum,
                                                contentDescription = stringResource(MR.strings.tg_cloud_set_work_topic_cd),
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        IconButton(
                                            onClick = { mangaToDelete = manga },
                                            enabled = downloadingManga == null && downloadingChapterKey == null
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Delete,
                                                contentDescription = stringResource(MR.strings.telegram_cloud_delete_manga),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                        IconButton(onClick = { expandedMap[manga.title] = !isExpanded }) {
                                            Icon(
                                                imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                contentDescription = null
                                            )
                                        }
                                    }

                                    if (isDownloadingThis && downloadProgress != null) {
                                        Spacer(modifier = Modifier.height(12.dp))
                                        val (curr, total) = downloadProgress!!
                                        val frac = if (total > 0) curr.toFloat() / total.toFloat() else 0f
                                        LinearProgressIndicator(
                                            progress = { frac },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = stringResource(MR.strings.telegram_cloud_downloading_progress, curr, total),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    Button(
                                        onClick = {
                                            scope.launch {
                                                downloadingManga = manga.title
                                                try {
                                                    val success = cloudManager.downloadMangaToLocalSource(manga.title) { curr, tot ->
                                                        downloadProgress = curr to tot
                                                    }
                                                    if (success) {
                                                        snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_download_saved, manga.title))
                                                    }
                                                } finally {
                                                    downloadingManga = null
                                                    downloadProgress = null
                                                    cloudManager.getCloudIndex()
                                                }
                                            }
                                        },
                                        enabled = downloadingManga == null && downloadingChapterKey == null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Outlined.FolderSpecial, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(MR.strings.telegram_cloud_download_all, manga.chapters.size))
                                    }

                                    if (isExpanded) {
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            manga.chapters.forEach { chapter ->
                                                val chapterKey = "${manga.title}_${chapter.name}"
                                                val isThisChapterDownloading = downloadingChapterKey == chapterKey

                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 4.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = chapter.name,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clickable(enabled = downloadingManga == null && downloadingChapterKey == null) {
                                                                scope.launch {
                                                                    downloadingChapterKey = chapterKey
                                                                    try {
                                                                        snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_downloading_single_chapter, chapter.name))
                                                                        val ok = cloudManager.downloadSingleChapterToLocalSource(manga.title, chapter)
                                                                        if (ok) {
                                                                            snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_chapter_saved, chapter.name))
                                                                        } else {
                                                                            val err = cloudManager.lastDownloadError ?: ""
                                                                            snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_chapter_download_error, chapter.name, err))
                                                                        }
                                                                    } finally {
                                                                        downloadingChapterKey = null
                                                                        cloudManager.getCloudIndex()
                                                                    }
                                                                }
                                                            }
                                                    )
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        IconButton(
                                                            onClick = {
                                                                scope.launch {
                                                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_deleting_chapter, chapter.name))
                                                                    cloudManager.deleteChapter(manga.title, chapter)
                                                                    cloudManager.getCloudIndex()
                                                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_chapter_deleted, chapter.name))
                                                                }
                                                            },
                                                            enabled = downloadingManga == null && downloadingChapterKey == null,
                                                            modifier = Modifier.size(32.dp)
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Outlined.Delete,
                                                                contentDescription = stringResource(MR.strings.telegram_cloud_delete_chapter),
                                                                modifier = Modifier.size(18.dp),
                                                                tint = MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        if (isThisChapterDownloading) {
                                                            CircularProgressIndicator(
                                                                modifier = Modifier.size(20.dp),
                                                                strokeWidth = 2.dp
                                                            )
                                                        } else {
                                                            IconButton(
                                                                onClick = {
                                                                    scope.launch {
                                                                        downloadingChapterKey = chapterKey
                                                                        try {
                                                                            snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_downloading_single_chapter, chapter.name))
                                                                            val ok = cloudManager.downloadSingleChapterToLocalSource(manga.title, chapter)
                                                                            if (ok) {
                                                                                snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_chapter_saved, chapter.name))
                                                                            } else {
                                                                                val err = cloudManager.lastDownloadError
                                                                                val msg = if (!err.isNullOrBlank()) {
                                                                                    context.stringResource(MR.strings.telegram_cloud_chapter_download_error, chapter.name, err)
                                                                                } else {
                                                                                    context.stringResource(MR.strings.telegram_cloud_chapter_download_error, chapter.name, "")
                                                                                }
                                                                                snackbarHostState.showSnackbar(msg)
                                                                            }
                                                                        } finally {
                                                                            downloadingChapterKey = null
                                                                            cloudManager.getCloudIndex()
                                                                        }
                                                                    }
                                                                },
                                                                enabled = downloadingManga == null && downloadingChapterKey == null,
                                                                modifier = Modifier.size(32.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Outlined.Download,
                                                                    contentDescription = stringResource(MR.strings.manga_download),
                                                                    modifier = Modifier.size(20.dp),
                                                                    tint = MaterialTheme.colorScheme.primary
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (mangaToDelete != null) {
            val target = mangaToDelete!!
            AlertDialog(
                onDismissRequest = { mangaToDelete = null },
                title = { Text(stringResource(MR.strings.telegram_cloud_delete_manga_dialog_title)) },
                text = { Text(stringResource(MR.strings.telegram_cloud_delete_manga_dialog_text, target.title, target.chapters.size)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val title = target.title
                            mangaToDelete = null
                            scope.launch {
                                snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_deleting_manga, title))
                                val ok = cloudManager.deleteManga(title)
                                if (ok) {
                                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.telegram_cloud_manga_deleted, title))
                                }
                            }
                        }
                    ) {
                        Text(stringResource(MR.strings.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { mangaToDelete = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                }
            )
        }

        if (showLocalPicker) {
            AlertDialog(
                onDismissRequest = { showLocalPicker = false },
                title = { Text(stringResource(MR.strings.telegram_cloud_send_from_local)) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.telegram_cloud_local_safety_promise),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (localScanLoading) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(MR.strings.telegram_cloud_scanning_local))
                            }
                        } else if (localSeries.isEmpty()) {
                            Text(
                                text = stringResource(MR.strings.telegram_cloud_local_empty),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.height(280.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(localSeries, key = { it.dirName }) { series ->
                                    val sizeMb = String.format(java.util.Locale.US, "%.1f MB", series.totalBytes / (1024.0 * 1024.0))
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val resolvedSeriesId = remember(series.title, libraryMangaIds) {
                                                libraryMangaIds[
                                                    tachiyomi.domain.manga.service.TitleNormalizer.normalizeForDuplicate(series.title),
                                                ] ?: 0L
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                val seriesDest = remember(resolvedSeriesId, series.title, workDestinationsVersion) {
                                                    TelegramCloudDestination.findWorkDestination(
                                                        telegramPrefs,
                                                        mangaId = resolvedSeriesId,
                                                        mangaTitle = series.title,
                                                    )
                                                }
                                                Text(
                                                    text = series.title,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = stringResource(MR.strings.tg_cloud_local_scan_caps_size, series.chaptersCount, sizeMb) +
                                                        (if (series.duplicateCount > 0) " " + stringResource(MR.strings.tg_cloud_local_scan_in_cloud, series.duplicateCount).trimStart() else "") +
                                                        (if (series.over20MbCount > 0) " " + stringResource(MR.strings.tg_cloud_local_scan_over_limit, series.over20MbCount).trimStart() else "") +
                                                        (if (seriesDest?.topicId != null) " " + stringResource(MR.strings.tg_cloud_local_scan_topic_suffix, seriesDest.topicId).trimStart() else ""),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            IconButton(
                                                onClick = { topicTargetWork = resolvedSeriesId to series.title },
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Forum,
                                                    contentDescription = stringResource(MR.strings.tg_cloud_set_work_topic_cd),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        val added = cloudManager.enqueueLocalScanSeries(series)
                                                        snackbarHostState.showSnackbar(
                                                            context.stringResource(MR.strings.telegram_cloud_send_queued_toast, added),
                                                        )
                                                    }
                                                },
                                            ) {
                                                Text(stringResource(MR.strings.telegram_cloud_send_action_short))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (!localScanLoading && localSeries.isNotEmpty()) {
                        Button(
                            onClick = {
                                showLocalPicker = false
                                scope.launch {
                                    var total = 0
                                    for (s in localSeries) {
                                        total += cloudManager.enqueueLocalScanSeries(s)
                                    }
                                    snackbarHostState.showSnackbar(
                                        context.stringResource(MR.strings.telegram_cloud_send_queued_toast, total),
                                    )
                                }
                            },
                        ) {
                            Text(stringResource(MR.strings.telegram_cloud_send_all_local))
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showLocalPicker = false }) {
                        Text(stringResource(MR.strings.action_close))
                    }
                },
            )
        }

        val targetWork = topicTargetWork
        if (targetWork != null) {
            val (targetMangaId, targetMangaTitle) = targetWork
            val existingDest = remember(targetMangaId, targetMangaTitle, workDestinationsVersion) {
                TelegramCloudDestination.findWorkDestination(telegramPrefs, targetMangaId, targetMangaTitle)
            }
            var chatInput by remember(targetWork) { mutableStateOf(existingDest?.chatId.orEmpty()) }
            val activeChatForTopics = chatInput.trim().ifBlank { telegramPrefs.chatId.get().trim() }
            val knownTopics = remember(workDestinationsVersion, activeChatForTopics) {
                TelegramCloudDestination.loadKnownTopicsForChat(telegramPrefs, activeChatForTopics)
            }
            var topicInput by remember(targetWork) {
                mutableStateOf(existingDest?.topicId?.toString().orEmpty())
            }
            var topicTitleInput by remember(targetWork) {
                mutableStateOf(existingDest?.topicTitle.orEmpty())
            }
            var topicError by remember(targetWork) { mutableStateOf<String?>(null) }
            var discoveryNote by remember(targetWork) { mutableStateOf<String?>(null) }
            var creatingTopic by remember(targetWork) { mutableStateOf(false) }
            var discoveringTopics by remember(targetWork) { mutableStateOf(false) }
            val extManager = remember { Injekt.get<TelegramExtensionManager>() }
            val tdAuthState by extManager.authState.collectAsState()
            var showInlineAuthDialog by remember(targetWork) { mutableStateOf(false) }
            var fullTopicTitleTarget by remember(targetWork) { mutableStateOf<String?>(null) }

            val context = androidx.compose.ui.platform.LocalContext.current
            AlertDialog(
                onDismissRequest = { if (!creatingTopic && !discoveringTopics) topicTargetWork = null },
                title = { Text(stringResource(MR.strings.tg_cloud_work_dest_title, targetMangaTitle)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_work_dest_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            enabled = !discoveringTopics && !creatingTopic,
                            onClick = {
                                discoveringTopics = true
                                topicError = null
                                discoveryNote = null
                                scope.launch {
                                    val effectiveChat = chatInput.trim().ifBlank { telegramPrefs.chatId.get().trim() }
                                    val res = cloudManager.discoverForumTopicsWithStatus(rawChatId = effectiveChat)
                                    discoveringTopics = false
                                    workDestinationsVersion++
                                    discoveryNote = when (res.source) {
                                        eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.USER_TDLIB_COMPLETE ->
                                            context.stringResource(MR.strings.tg_cloud_discovery_user_complete, res.topics.size)
                                        eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.BOT_API_PARTIAL ->
                                            context.stringResource(
                                                MR.strings.tg_cloud_discovery_bot_partial,
                                                res.errorMessage.orEmpty(),
                                                res.topics.size,
                                            )
                                        eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.ERROR ->
                                            res.errorMessage
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (discoveringTopics) {
                                        MR.strings.tg_cloud_discovering_topics
                                    } else {
                                        MR.strings.tg_cloud_discover_forum_topics
                                    },
                                ),
                            )
                        }
                        if (!discoveryNote.isNullOrBlank()) {
                            Text(
                                text = discoveryNote!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (tdAuthState != TelegramUserAuthState.Ready) {
                            TextButton(
                                onClick = {
                                    showInlineAuthDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(MR.strings.tg_cloud_connect_tdlib))
                            }
                        }
                        if (showInlineAuthDialog) {
                            TelegramSharedAuthDialog(
                                manager = extManager,
                                onDismiss = { showInlineAuthDialog = false },
                                onAuthenticated = {
                                    discoveringTopics = true
                                    topicError = null
                                    scope.launch {
                                        val effectiveChat = chatInput.trim().ifBlank { telegramPrefs.chatId.get().trim() }
                                        val res = cloudManager.discoverForumTopicsWithStatus(rawChatId = effectiveChat)
                                        discoveringTopics = false
                                        workDestinationsVersion++
                                        discoveryNote = when (res.source) {
                                            eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.USER_TDLIB_COMPLETE ->
                                                context.stringResource(MR.strings.tg_cloud_discovery_user_complete, res.topics.size)
                                            eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.BOT_API_PARTIAL ->
                                                context.stringResource(
                                                    MR.strings.tg_cloud_discovery_bot_partial,
                                                    res.errorMessage.orEmpty(),
                                                    res.topics.size,
                                                )
                                            eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.ERROR ->
                                                res.errorMessage
                                        }
                                    }
                                },
                            )
                        }
                        OutlinedTextField(
                            value = chatInput,
                            onValueChange = { chatInput = it },
                            label = { Text(stringResource(MR.strings.tg_cloud_chat_group_id_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = topicInput,
                            onValueChange = { raw ->
                                topicError = null
                                val parsed = TelegramCloudDestination.parseTopicInput(raw)
                                if (parsed != null && raw.contains("t.me/", ignoreCase = true)) {
                                    topicInput = parsed.topicId.toString()
                                    if (!parsed.chatIdHint.isNullOrBlank() && parsed.chatIdHint.startsWith("-100")) {
                                        chatInput = parsed.chatIdHint
                                    }
                                } else {
                                    topicInput = raw
                                }
                            },
                            label = { Text(stringResource(MR.strings.tg_cloud_topic_id_or_link_optional)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = topicTitleInput,
                            onValueChange = { topicTitleInput = it },
                            label = { Text(stringResource(MR.strings.tg_cloud_topic_label_optional)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (knownTopics.isNotEmpty()) {
                            Text(
                                text = stringResource(MR.strings.tg_cloud_group_topics_count, knownTopics.size),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 160.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(knownTopics, key = { "${it.chatId}_${it.topicId}" }) { kt ->
                                    val isGeneral = kt.topicId == 1L
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(
                                            enabled = !kt.isClosed,
                                            onClick = {
                                                chatInput = kt.chatId
                                                topicInput = kt.topicId.toString()
                                                topicTitleInput = kt.title
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            val baseLabel = if (isGeneral) {
                                                stringResource(MR.strings.tg_cloud_topic_general_tag, kt.title)
                                            } else {
                                                "#${kt.topicId} • ${kt.title}"
                                            }
                                            Text(
                                                text = if (kt.isClosed) "🔒 $baseLabel" else baseLabel,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        IconButton(
                                            onClick = { fullTopicTitleTarget = "#${kt.topicId} • ${kt.title}" },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Info,
                                                contentDescription = stringResource(MR.strings.tg_topic_full_title_dialog),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (fullTopicTitleTarget != null) {
                            AlertDialog(
                                onDismissRequest = { fullTopicTitleTarget = null },
                                title = { Text(stringResource(MR.strings.tg_topic_full_title_dialog)) },
                                text = { Text(fullTopicTitleTarget!!) },
                                confirmButton = {
                                    TextButton(onClick = { fullTopicTitleTarget = null }) {
                                        Text(stringResource(MR.strings.action_close))
                                    }
                                },
                            )
                        }
                        if (telegramPrefs.botToken.get().isNotBlank() &&
                            (chatInput.trim().ifBlank { telegramPrefs.chatId.get().trim() }).toLongOrNull() != null
                        ) {
                            OutlinedButton(
                                enabled = !creatingTopic,
                                onClick = {
                                    creatingTopic = true
                                    topicError = null
                                    scope.launch {
                                        val effectiveChat = chatInput.trim().ifBlank { telegramPrefs.chatId.get().trim() }.toLong()
                                        val res = TelegramCloudDestination.createForumTopicViaBotApi(
                                            client = networkHelper.client,
                                            botToken = telegramPrefs.botToken.get(),
                                            chatId = effectiveChat,
                                            name = targetMangaTitle,
                                            preferences = telegramPrefs,
                                        )
                                        creatingTopic = false
                                        res.onSuccess { created ->
                                            chatInput = created.chatId
                                            topicInput = created.topicId.toString()
                                            topicTitleInput = created.title
                                            workDestinationsVersion++
                                        }.onFailure { err ->
                                            topicError = err.message
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (creatingTopic) {
                                        stringResource(MR.strings.tg_cloud_creating_topic)
                                    } else {
                                        stringResource(MR.strings.tg_cloud_create_topic_bot, targetMangaTitle.take(24))
                                    },
                                )
                            }
                        }
                        if (!topicError.isNullOrBlank()) {
                            Text(
                                text = topicError!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                confirmButton = {
                    val invalidTopicMsg = stringResource(MR.strings.tg_cloud_invalid_topic_input)
                    Button(
                        enabled = !creatingTopic,
                        onClick = {
                            val trimmedTopic = topicInput.trim()
                            val parsedTopic = if (trimmedTopic.isEmpty()) {
                                null
                            } else {
                                TelegramCloudDestination.parseTopicInput(trimmedTopic)?.topicId
                                    ?: run {
                                        topicError = invalidTopicMsg
                                        return@Button
                                    }
                            }
                            TelegramCloudDestination.upsertWorkDestination(
                                telegramPrefs,
                                TelegramWorkDestination(
                                    mangaId = targetMangaId,
                                    mangaTitle = targetMangaTitle,
                                    chatId = chatInput.trim(),
                                    topicId = parsedTopic,
                                    topicTitle = topicTitleInput.trim().ifBlank { null },
                                ),
                            )
                            workDestinationsVersion++
                            topicTargetWork = null
                        },
                    ) {
                        Text(stringResource(MR.strings.tg_cloud_save_destination))
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (existingDest != null) {
                            TextButton(
                                enabled = !creatingTopic,
                                onClick = {
                                    TelegramCloudDestination.clearWorkDestination(
                                        telegramPrefs,
                                        targetMangaId,
                                        targetMangaTitle,
                                    )
                                    workDestinationsVersion++
                                    topicTargetWork = null
                                },
                            ) {
                                Text(stringResource(MR.strings.tg_cloud_use_global))
                            }
                        }
                        TextButton(
                            enabled = !creatingTopic,
                            onClick = { topicTargetWork = null },
                        ) {
                            Text(stringResource(MR.strings.action_close))
                        }
                    }
                },
            )
        }
    }

    @Composable
    private fun localizeQueueStatus(status: String): String = when (status.uppercase()) {
        "PENDING" -> stringResource(MR.strings.tg_cloud_queue_state_pending)
        "TRANSLATING" -> stringResource(MR.strings.tg_cloud_queue_state_translating)
        "PACKAGING" -> stringResource(MR.strings.tg_cloud_queue_state_packaging)
        "UPLOADING" -> stringResource(MR.strings.tg_cloud_queue_state_uploading)
        "VERIFYING" -> stringResource(MR.strings.tg_cloud_queue_state_verifying)
        "SKIPPED_DUPLICATE" -> stringResource(MR.strings.tg_cloud_queue_skipped_badge)
        "COMPLETED" -> stringResource(MR.strings.tg_cloud_queue_state_completed)
        "FAILED" -> stringResource(MR.strings.tg_cloud_queue_state_failed)
        "CANCELLED" -> stringResource(MR.strings.tg_cloud_queue_state_cancelled)
        else -> status
    }
}
