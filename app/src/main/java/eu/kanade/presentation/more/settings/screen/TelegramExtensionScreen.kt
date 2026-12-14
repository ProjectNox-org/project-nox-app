package eu.kanade.presentation.more.settings.screen

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.telegram.QrCodeMatrixEncoder
import eu.kanade.tachiyomi.data.telegram.TelegramAccountChat
import eu.kanade.tachiyomi.data.telegram.TelegramChannelDoc
import eu.kanade.tachiyomi.data.telegram.TelegramChannelSource
import eu.kanade.tachiyomi.data.telegram.TelegramCodeDeliveryType
import eu.kanade.tachiyomi.data.telegram.TelegramDocumentClassifier
import eu.kanade.tachiyomi.data.telegram.TelegramDownloadStage
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramForumTopicSummary
import eu.kanade.tachiyomi.data.telegram.TelegramImportScope
import eu.kanade.tachiyomi.data.telegram.TelegramLinkInspection
import eu.kanade.tachiyomi.data.telegram.TelegramOrganizeMode
import eu.kanade.tachiyomi.data.telegram.TelegramReference
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import eu.kanade.tachiyomi.data.telegram.TelegramWorkEntry
import eu.kanade.tachiyomi.source.TelegramSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.LocalDocumentActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale

class TelegramExtensionScreen : Screen() {

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val manager = remember { Injekt.get<TelegramExtensionManager>() }
        val networkToLocalManga = remember { Injekt.get<NetworkToLocalManga>() }

        val authState by manager.authState.collectAsState()
        val snapshot by manager.catalogSnapshot.collectAsState()
        val isIndexing by manager.isIndexing.collectAsState()
        val syncProgress by manager.syncProgress.collectAsState()
        val downloadProgress by manager.downloadProgress.collectAsState()

        val channels = snapshot.channels
        val works = snapshot.works

        var selectedTab by rememberSaveable { mutableIntStateOf(0) }
        var showAddDialog by remember { mutableStateOf(false) }
        var showAuthDialog by remember { mutableStateOf(false) }
        var showJoinedChatsDialog by remember { mutableStateOf(false) }
        var joinedChatsLoading by remember { mutableStateOf(false) }
        var joinedChats by remember { mutableStateOf<List<TelegramAccountChat>>(emptyList()) }
        var topicPickerChannel by remember { mutableStateOf<TelegramChannelSource?>(null) }
        var topicPickerLoading by remember { mutableStateOf(false) }
        var expandedChannelIds by remember { mutableStateOf<Set<String>>(emptySet()) }
        var editingWork by remember { mutableStateOf<TelegramWorkEntry?>(null) }
        var editingDocTarget by remember { mutableStateOf<Pair<String, TelegramChannelDoc>?>(null) }
        var pickerTargetWorkId by remember { mutableStateOf<String?>(null) }
        var createManualChannelId by remember { mutableStateOf<String?>(null) }

        var worksQuery by rememberSaveable { mutableStateOf("") }
        var worksMediaFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, MANGA, NOVEL

        val workCoverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val targetId = pickerTargetWorkId
            if (uri != null && targetId != null) {
                scope.launch {
                    manager.saveWorkImage(targetId, uri, isBanner = false)
                    editingWork = manager.works.value.firstOrNull { it.id == targetId }
                }
            }
        }
        val workBannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val targetId = pickerTargetWorkId
            if (uri != null && targetId != null) {
                scope.launch {
                    manager.saveWorkImage(targetId, uri, isBanner = true)
                    editingWork = manager.works.value.firstOrNull { it.id == targetId }
                }
            }
        }

        LaunchedEffect(Unit) {
            manager.ensureCatalogLoaded()
            manager.ensureInitialized()
        }

        val unavailableMsg = stringResource(MR.strings.tg_ext_unavailable)
        val invalidLinkMsg = stringResource(MR.strings.tg_ext_error_invalid_link)
        val notFoundMsg = stringResource(MR.strings.tg_ext_error_not_found)
        val networkErrMsg = stringResource(MR.strings.tg_ext_error_network)
        val accessDeniedMsg = stringResource(MR.strings.tg_ext_access_denied)
        val needsAuthMsg = stringResource(MR.strings.tg_ext_needs_auth)
        val floodWaitMsg = stringResource(MR.strings.tg_ext_error_flood_wait, 15)

        fun loadJoinedChats() {
            showJoinedChatsDialog = true
            joinedChatsLoading = true
            scope.launch {
                val res = manager.listJoinedChannels()
                joinedChatsLoading = false
                res.onSuccess {
                    joinedChats = it
                }.onFailure { err ->
                    val msg = when (err.message) {
                        "NEEDS_AUTH" -> needsAuthMsg
                        "NETWORK_ERROR" -> networkErrMsg
                        "FLOOD_WAIT" -> floodWaitMsg
                        else -> err.message ?: unavailableMsg
                    }
                    context.toast(msg)
                }
            }
        }

        val filteredWorks = remember(works, worksQuery, worksMediaFilter) {
            val normQ = TelegramDocumentClassifier.normalizeSearchKey(worksQuery)
            works.filter { w ->
                !w.ignored &&
                    (worksMediaFilter == "ALL" || w.mediaType.equals(worksMediaFilter, ignoreCase = true)) &&
                    (normQ.isBlank() ||
                        TelegramDocumentClassifier.normalizeSearchKey(w.title).contains(normQ) ||
                        TelegramDocumentClassifier.normalizeSearchKey(w.author).contains(normQ) ||
                        w.genres.any { TelegramDocumentClassifier.normalizeSearchKey(it).contains(normQ) })
            }
        }

        val totalAmbiguousCount = remember(snapshot.ambiguousDocsByChannelId) {
            snapshot.ambiguousDocsByChannelId.values.sumOf { it.size }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(MR.strings.tg_ext_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val newCount = manager.syncAllChannels()
                                    context.toast(context.ctxStringResource(MR.strings.tg_ext_new_chapters_found, newCount))
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(MR.strings.tg_ext_sync_all))
                        }
                        IconButton(onClick = { navigator.push(TelegramHelpScreen(TelegramHelpTopic.EXTENSION)) }) {
                            Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = stringResource(MR.strings.tg_help_title))
                        }
                    },
                )
            },
            floatingActionButton = {
                FloatingActionButton(onClick = { showAddDialog = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(MR.strings.tg_ext_add_channel))
                }
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
            ) {
                PrimaryTabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("${stringResource(MR.strings.tg_ext_tab_channels)} (${channels.size})") },
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("${stringResource(MR.strings.tg_ext_tab_works)} (${works.size})") },
                    )
                }

                // Non-blocking sync/index progress banner (never locks UI tab switches!)
                val currentSync = syncProgress
                if (isIndexing || currentSync != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = currentSync?.let {
                                        val step = if (it.totalTopics > 0) " (${it.processedTopics}/${it.totalTopics})" else ""
                                        "${it.channelTitle}$step • ${it.stageLabel}"
                                    } ?: stringResource(MR.strings.tg_ext_indexing_catalog),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (currentSync != null) {
                                    TextButton(
                                        onClick = { manager.cancelActiveSync() },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) {
                                        Text(stringResource(MR.strings.action_cancel), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            if (currentSync != null && currentSync.totalTopics > 0) {
                                LinearProgressIndicator(
                                    progress = { (currentSync.processedTopics.toFloat() / currentSync.totalTopics.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                            }
                        }
                    }
                }

                if (selectedTab == 0) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "auth_card") {
                            val currentAuth = authState
                            val isPendingAuth = currentAuth is TelegramUserAuthState.WaitCode ||
                                currentAuth is TelegramUserAuthState.WaitQrCode ||
                                currentAuth is TelegramUserAuthState.WaitPassword ||
                                currentAuth is TelegramUserAuthState.WaitEmailAddress ||
                                currentAuth is TelegramUserAuthState.WaitEmailCode ||
                                currentAuth is TelegramUserAuthState.WaitRegistration
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(stringResource(MR.strings.tg_auth_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            val subtitleText = when (currentAuth) {
                                                TelegramUserAuthState.Ready -> stringResource(MR.strings.tg_auth_connected)
                                                is TelegramUserAuthState.WaitCode -> {
                                                    val phoneHint = currentAuth.phoneNumberMasked.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                                                    "${stringResource(MR.strings.tg_auth_code)}$phoneHint"
                                                }
                                                is TelegramUserAuthState.WaitQrCode -> stringResource(MR.strings.tg_auth_qr_button)
                                                is TelegramUserAuthState.WaitPassword -> stringResource(MR.strings.tg_auth_password)
                                                is TelegramUserAuthState.LoggingOut -> stringResource(MR.strings.tg_auth_restarting)
                                                is TelegramUserAuthState.Error -> currentAuth.message
                                                else -> stringResource(MR.strings.tg_auth_disconnected)
                                            }
                                            Text(
                                                text = subtitleText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (currentAuth is TelegramUserAuthState.Error) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                        if (currentAuth == TelegramUserAuthState.Ready) {
                                            OutlinedButton(onClick = { scope.launch { manager.logout() } }) {
                                                Text(stringResource(MR.strings.tg_auth_disconnect))
                                            }
                                        } else {
                                            Button(onClick = { showAuthDialog = true }) {
                                                Text(
                                                    if (isPendingAuth) {
                                                        stringResource(MR.strings.tg_auth_continue)
                                                    } else {
                                                        stringResource(MR.strings.tg_auth_connect)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    if (isPendingAuth) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        manager.restartAuthToPhoneNumber()
                                                        showAuthDialog = true
                                                    }
                                                },
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Text(
                                                    text = stringResource(MR.strings.tg_auth_change_phone),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "quick_actions") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { showAddDialog = true },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                ) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(MR.strings.tg_ext_add_channel_short),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Button(
                                    onClick = { loadJoinedChats() },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                ) {
                                    Icon(Icons.Outlined.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(MR.strings.tg_ext_pick_from_account_short),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (channels.isEmpty()) {
                            item(key = "empty_channels") {
                                Text(
                                    text = stringResource(MR.strings.tg_ext_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 12.dp),
                                )
                            }
                        } else {
                            items(channels, key = { it.id }) { channel ->
                                val isExpanded = channel.id in expandedChannelIds
                                val worksCount = snapshot.worksCountByChannelId[channel.id] ?: 0
                                val ambiguousList = snapshot.ambiguousDocsByChannelId[channel.id].orEmpty()

                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = channel.title,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val statusLine = when (channel.status) {
                                                    "NEEDS_AUTH" -> needsAuthMsg
                                                    "ACCESS_DENIED" -> accessDeniedMsg
                                                    "NOT_FOUND" -> notFoundMsg
                                                    "NETWORK_ERROR" -> networkErrMsg
                                                    "FLOOD_WAIT" -> floodWaitMsg
                                                    "INVALID_LINK" -> invalidLinkMsg
                                                    "UNAVAILABLE" -> channel.errorDetail.ifBlank { unavailableMsg }
                                                    else -> stringResource(
                                                        MR.strings.tg_ext_channel_summary_line,
                                                        worksCount,
                                                        channel.docs.size,
                                                    )
                                                }
                                                Text(
                                                    text = statusLine,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (channel.status == "READY" || channel.status == "ADDED") {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    } else {
                                                        MaterialTheme.colorScheme.error
                                                    },
                                                )
                                                if (ambiguousList.isNotEmpty()) {
                                                    Text(
                                                        text = stringResource(MR.strings.tg_ext_ambiguous_hint, ambiguousList.size),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.tertiary,
                                                    )
                                                }
                                            }
                                            IconButton(
                                                onClick = {
                                                    scope.launch {
                                                        val (_, added) = manager.syncChannelWithCount(channel.id)
                                                        context.toast(context.ctxStringResource(MR.strings.tg_ext_new_chapters_found, added))
                                                    }
                                                },
                                            ) {
                                                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(MR.strings.tg_ext_sync))
                                            }
                                            IconButton(onClick = { manager.removeChannel(channel.id) }) {
                                                Icon(Icons.Outlined.Delete, contentDescription = stringResource(MR.strings.tg_ext_remove))
                                            }
                                        }

                                        FlowRow(
                                            modifier = Modifier.padding(top = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (channel.isForum) {
                                                FilterChip(
                                                    selected = true,
                                                    onClick = {
                                                        topicPickerChannel = channel
                                                        if (channel.discoveredTopics.isEmpty()) {
                                                            topicPickerLoading = true
                                                            scope.launch {
                                                                manager.fetchForumTopicsForChannel(channel.id)
                                                                topicPickerLoading = false
                                                                topicPickerChannel = manager.channels.value.firstOrNull { it.id == channel.id }
                                                            }
                                                        }
                                                    },
                                                    leadingIcon = { Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                    label = { Text(stringResource(MR.strings.tg_ext_select_topics, channel.selectedTopicIds.size), style = MaterialTheme.typography.labelSmall) },
                                                )
                                            }
                                            TelegramOrganizeMode.entries.forEach { mode ->
                                                val modeLabel = when (mode) {
                                                    TelegramOrganizeMode.AUTO -> stringResource(MR.strings.tg_ext_mode_auto)
                                                    TelegramOrganizeMode.SINGLE_WORK -> stringResource(MR.strings.tg_ext_mode_single)
                                                    TelegramOrganizeMode.MULTI_WORK -> stringResource(MR.strings.tg_ext_mode_multi)
                                                }
                                                FilterChip(
                                                    selected = channel.organizeMode == mode.name,
                                                    onClick = { manager.setChannelOrganizeMode(channel.id, mode) },
                                                    label = { Text(modeLabel, style = MaterialTheme.typography.labelSmall) },
                                                )
                                            }
                                        }

                                        if (channel.docs.isNotEmpty() || ambiguousList.isNotEmpty()) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                TextButton(
                                                    onClick = {
                                                        expandedChannelIds = if (isExpanded) {
                                                            expandedChannelIds - channel.id
                                                        } else {
                                                            expandedChannelIds + channel.id
                                                        }
                                                    },
                                                ) {
                                                    Icon(
                                                        imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(stringResource(MR.strings.tg_ext_docs_count, channel.docs.size))
                                                }
                                                TextButton(onClick = { createManualChannelId = channel.id }) {
                                                    Text(stringResource(MR.strings.tg_ext_create_manual_work), style = MaterialTheme.typography.labelSmall)
                                                }
                                            }

                                            if (isExpanded) {
                                                channel.docs.take(60).forEach { doc ->
                                                    val docKey = "${channel.id}::${doc.messageId}"
                                                    val dlProg = downloadProgress[docKey]
                                                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(
                                                                    text = doc.customTitle ?: doc.fileName,
                                                                    style = MaterialTheme.typography.bodyMedium,
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis,
                                                                )
                                                                val sizeLabel = formatMb(doc.sizeBytes)
                                                                val tagText = buildString {
                                                                    if (doc.topicTitle.isNotBlank()) append("${doc.topicTitle} • ")
                                                                    append(sizeLabel)
                                                                    if (doc.isAmbiguousSeries) append(" • ${stringResource(MR.strings.tg_ext_unassigned_label)}")
                                                                    if (doc.excluded) append(" • ${stringResource(MR.strings.tg_ext_exclude_doc)}")
                                                                }
                                                                Text(
                                                                    text = tagText,
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = if (doc.isAmbiguousSeries) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis,
                                                                )
                                                            }
                                                            IconButton(onClick = { editingDocTarget = channel.id to doc }) {
                                                                Icon(Icons.Outlined.Edit, contentDescription = stringResource(MR.strings.tg_ext_manage_chapters), modifier = Modifier.size(18.dp))
                                                            }
                                                            if (dlProg != null && dlProg.isActive) {
                                                                IconButton(onClick = { manager.cancelDownload(channel.id, doc.messageId) }) {
                                                                    Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.strings.action_cancel), modifier = Modifier.size(18.dp))
                                                                }
                                                            } else {
                                                                IconButton(
                                                                    onClick = {
                                                                        scope.launch {
                                                                            val file = manager.downloadDocument(channel.id, doc)
                                                                            if (file != null) {
                                                                                val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
                                                                                val intent = Intent(context, LocalDocumentActivity::class.java).apply {
                                                                                    action = Intent.ACTION_VIEW
                                                                                    setDataAndType(uri, doc.mimeType.ifBlank { "*/*" })
                                                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                                                }
                                                                                context.startActivity(intent)
                                                                            } else {
                                                                                context.toast(unavailableMsg)
                                                                            }
                                                                        }
                                                                    },
                                                                ) {
                                                                    Icon(Icons.Outlined.Download, contentDescription = stringResource(MR.strings.tg_ext_download_open))
                                                                }
                                                            }
                                                        }
                                                        if (dlProg != null && dlProg.isActive) {
                                                            val stageLabel = when (dlProg.stage) {
                                                                TelegramDownloadStage.INDEXING -> stringResource(MR.strings.tg_ext_stage_indexing)
                                                                TelegramDownloadStage.DOWNLOADING -> stringResource(MR.strings.tg_ext_stage_downloading)
                                                                TelegramDownloadStage.PREPARING -> stringResource(MR.strings.tg_ext_stage_preparing)
                                                                TelegramDownloadStage.EXTRACTING -> stringResource(MR.strings.tg_ext_stage_extracting)
                                                                TelegramDownloadStage.OPENING_READER -> stringResource(MR.strings.tg_ext_stage_opening)
                                                                else -> ""
                                                            }
                                                            val bytesStr = if (dlProg.totalBytes > 0L) {
                                                                val pct = ((dlProg.downloadedBytes * 100L) / dlProg.totalBytes).coerceIn(0L, 100L)
                                                                val speedStr = if (dlProg.speedBytesPerSec > 0L) {
                                                                    " • ${formatMb(dlProg.speedBytesPerSec)}/s"
                                                                } else {
                                                                    ""
                                                                }
                                                                val etaStr = dlProg.etaSeconds?.takeIf { it > 0L }?.let { sec ->
                                                                    val min = sec / 60L
                                                                    val rem = sec % 60L
                                                                    if (min > 0L) " • ~${min}m ${rem}s" else " • ~${rem}s"
                                                                }.orEmpty()
                                                                "$stageLabel ($pct% • ${formatMb(dlProg.downloadedBytes)} / ${formatMb(dlProg.totalBytes)}$speedStr$etaStr)"
                                                            } else {
                                                                stageLabel
                                                            }
                                                            Text(
                                                                text = bytesStr,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.primary,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(top = 2.dp),
                                                            )
                                                            if (dlProg.totalBytes > 0L) {
                                                                LinearProgressIndicator(
                                                                    progress = { (dlProg.downloadedBytes.toFloat() / dlProg.totalBytes.toFloat()).coerceIn(0f, 1f) },
                                                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                                                )
                                                            } else {
                                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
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
                } else {
                    // Tab 1: Obras (O(1) snapshot reads — ZERO blocking calculations on Main Thread!)
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "works_search_and_filter") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = worksQuery,
                                    onValueChange = { worksQuery = it },
                                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                    trailingIcon = {
                                        if (worksQuery.isNotEmpty()) {
                                            IconButton(onClick = { worksQuery = "" }) {
                                                Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.strings.action_cancel))
                                            }
                                        }
                                    },
                                    placeholder = { Text(stringResource(MR.strings.tg_ext_search_works_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        "ALL" to stringResource(MR.strings.all),
                                        "MANGA" to stringResource(MR.strings.ach_cat_manga),
                                        "NOVEL" to stringResource(MR.strings.ach_cat_novel),
                                    ).forEach { (key, label) ->
                                        FilterChip(
                                            selected = worksMediaFilter == key,
                                            onClick = { worksMediaFilter = key },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                                if (totalAmbiguousCount > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = stringResource(MR.strings.tg_ext_ambiguous_banner, totalAmbiguousCount),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (filteredWorks.isEmpty()) {
                            item(key = "empty_works") {
                                Text(
                                    text = stringResource(MR.strings.tg_ext_empty_works),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 12.dp),
                                )
                            }
                        } else {
                            items(filteredWorks, key = { it.id }, contentType = { "tg_work_card" }) { work ->
                                val chapterCount = snapshot.chapterCountByWorkId[work.id] ?: 0
                                val coverFile = remember(work.customCoverPath) {
                                    work.customCoverPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(64.dp)
                                                    .height(92.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (coverFile != null) {
                                                    AsyncImage(
                                                        model = ImageRequest.Builder(context)
                                                            .data(coverFile)
                                                            .crossfade(false)
                                                            .memoryCacheKey("tg_cover_${coverFile.name}")
                                                            .build(),
                                                        contentDescription = null,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                } else {
                                                    Text(
                                                        text = work.title.take(1).uppercase(),
                                                        style = MaterialTheme.typography.headlineMedium,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(
                                                    text = work.title,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (work.author.isNotBlank()) {
                                                    Text(
                                                        text = work.author,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                val countText = buildString {
                                                    append(stringResource(MR.strings.tg_ext_chapters_count, chapterCount))
                                                    if (work.expectedChapters != null && work.expectedChapters > 0) {
                                                        append(" • ${work.expectedChapters} caps")
                                                    }
                                                    append(" • ${work.mediaType}")
                                                }
                                                Text(
                                                    text = countText,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                if (work.genres.isNotEmpty() || work.tags.isNotEmpty()) {
                                                    Text(
                                                        text = (work.genres + work.tags).take(4).joinToString(" • "),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                if (work.description.isNotBlank()) {
                                                    Text(
                                                        text = work.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        val candidate = Manga.create().copy(
                                                            url = "${TelegramSource.EXT_WORK_PREFIX}${work.id}",
                                                            title = work.title,
                                                            source = TelegramSource.ID,
                                                            description = work.description.ifBlank { null },
                                                            author = work.author.ifBlank { null },
                                                            artist = work.artist.ifBlank { null },
                                                            genre = (work.genres + work.tags + work.categories).distinct().ifEmpty { null },
                                                            status = work.status.toLong(),
                                                            thumbnailUrl = work.customCoverPath
                                                                .takeIf { it.isNotBlank() && File(it).exists() }
                                                                ?.let { "http://telegram-ext-cover/${work.id}" },
                                                        )
                                                        val local = networkToLocalManga(candidate)
                                                        navigator.push(MangaScreen(local.id, fromSource = true))
                                                    }
                                                },
                                                modifier = Modifier.weight(1f),
                                                contentPadding = PaddingValues(horizontal = 10.dp),
                                            ) {
                                                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(MR.strings.tg_ext_open_work), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            OutlinedButton(
                                                onClick = { editingWork = work },
                                                contentPadding = PaddingValues(horizontal = 12.dp),
                                            ) {
                                                Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(MR.strings.tg_ext_edit_work), maxLines = 1)
                                            }
                                            IconButton(
                                                onClick = {
                                                    scope.launch {
                                                        val (_, added) = manager.syncWorkChannelIncremental(work.id)
                                                        context.toast(context.ctxStringResource(MR.strings.tg_ext_new_chapters_found, added))
                                                    }
                                                },
                                            ) {
                                                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(MR.strings.tg_ext_sync))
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

        // Smart Link Add & Topic/Import Scope Resolution Dialog (Modes A / B / C / D / E / F)
        if (showAddDialog) {
            var link by remember { mutableStateOf("") }
            val parsedPreview = remember(link) { TelegramExtensionManager.parseTelegramReference(link) }
            var inspecting by remember { mutableStateOf(false) }
            var inspection by remember { mutableStateOf<TelegramLinkInspection?>(null) }
            var chosenScope by remember { mutableStateOf(TelegramImportScope.MULTI_WORK_AUTO) }
            var selectedTopicIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
            var topicFilter by remember { mutableStateOf("") }
            var hideAdminTopics by remember { mutableStateOf(true) }

            AlertDialog(
                onDismissRequest = { showAddDialog = false },
                title = { Text(stringResource(MR.strings.tg_ext_add_channel)) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = link,
                            onValueChange = {
                                link = it
                                inspection = null
                            },
                            label = { Text(stringResource(MR.strings.tg_ext_channel_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (parsedPreview != null) {
                            val detail = when (parsedPreview) {
                                is TelegramReference.PublicChannel ->
                                    parsedPreview.messageId?.let { "${parsedPreview.displayLabel()} • Msg #$it" } ?: parsedPreview.displayLabel()
                                is TelegramReference.PrivateInternal ->
                                    parsedPreview.messageId?.let { "${parsedPreview.displayLabel()} • Msg #$it" } ?: parsedPreview.displayLabel()
                                is TelegramReference.InviteLink -> parsedPreview.displayLabel()
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (authState == TelegramUserAuthState.Ready && inspection == null) {
                                    TextButton(
                                        enabled = !inspecting,
                                        onClick = {
                                            inspecting = true
                                            scope.launch {
                                                val res = manager.inspectLinkOrChat(link)
                                                inspecting = false
                                                res.onSuccess { info ->
                                                    inspection = info
                                                    chosenScope = info.recommendedScope
                                                    selectedTopicIds = info.targetTopicId?.let { setOf(it) }.orEmpty()
                                                }
                                            }
                                        },
                                    ) {
                                        Text(
                                            if (inspecting) stringResource(MR.strings.tg_ext_analyzing_link)
                                            else stringResource(MR.strings.tg_ext_analyze_link),
                                        )
                                    }
                                }
                            }
                        } else if (link.isNotBlank()) {
                            Text(
                                text = invalidLinkMsg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        val inspected = inspection
                        if (inspected != null) {
                            HorizontalDivider()
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(inspected.chatTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    if (inspected.targetTopicTitle.isNotBlank()) {
                                        Text(
                                            text = "${stringResource(MR.strings.tg_ext_detected_topic, inspected.targetTopicId ?: 0)}: ${inspected.targetTopicTitle}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    } else if (inspected.isForum) {
                                        Text(
                                            text = stringResource(MR.strings.tg_ext_forum_detected, inspected.topics.size),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }

                            val scopeOptions = if (inspected.isForum) {
                                buildList {
                                    if (inspected.targetTopicId != null) add(TelegramImportScope.SINGLE_TOPIC)
                                    if (inspected.topics.isNotEmpty()) add(TelegramImportScope.SELECTED_TOPICS)
                                    add(TelegramImportScope.FULL_GROUP_TOPICS)
                                }
                            } else {
                                listOf(
                                    TelegramImportScope.DEDICATED_SINGLE_WORK,
                                    TelegramImportScope.MULTI_WORK_AUTO,
                                    TelegramImportScope.MANUAL,
                                )
                            }

                            scopeOptions.forEach { opt ->
                                val optLabel = when (opt) {
                                    TelegramImportScope.SINGLE_TOPIC ->
                                        "${stringResource(MR.strings.tg_ext_scope_single_topic)} (${inspected.targetTopicTitle.ifBlank { "#${inspected.targetTopicId}" }})"
                                    TelegramImportScope.SELECTED_TOPICS -> stringResource(MR.strings.tg_ext_scope_selected_topics)
                                    TelegramImportScope.FULL_GROUP_TOPICS -> stringResource(MR.strings.tg_ext_scope_full_group)
                                    TelegramImportScope.DEDICATED_SINGLE_WORK -> stringResource(MR.strings.tg_ext_mode_single)
                                    TelegramImportScope.MULTI_WORK_AUTO -> stringResource(MR.strings.tg_ext_mode_multi)
                                    TelegramImportScope.MANUAL -> stringResource(MR.strings.tg_ext_scope_manual)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { chosenScope = opt },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = chosenScope == opt, onClick = { chosenScope = opt })
                                    Text(optLabel, style = MaterialTheme.typography.bodySmall)
                                }
                            }

                            if (chosenScope == TelegramImportScope.SELECTED_TOPICS && inspected.topics.isNotEmpty()) {
                                OutlinedTextField(
                                    value = topicFilter,
                                    onValueChange = { topicFilter = it },
                                    label = { Text(stringResource(MR.strings.tg_ext_search_topics)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = hideAdminTopics, onCheckedChange = { hideAdminTopics = it })
                                    Text(stringResource(MR.strings.tg_ext_hide_admin_topics), style = MaterialTheme.typography.labelSmall)
                                }
                                val normTF = TelegramDocumentClassifier.normalizeSearchKey(topicFilter)
                                inspected.topics
                                    .filter { !hideAdminTopics || !it.isMenuOrAdmin }
                                    .filter { normTF.isBlank() || TelegramDocumentClassifier.normalizeSearchKey(it.title).contains(normTF) }
                                    .take(40)
                                    .forEach { t ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    selectedTopicIds = if (t.forumTopicId in selectedTopicIds) {
                                                        selectedTopicIds - t.forumTopicId
                                                    } else {
                                                        selectedTopicIds + t.forumTopicId
                                                    }
                                                },
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(
                                                checked = t.forumTopicId in selectedTopicIds,
                                                onCheckedChange = { chk ->
                                                    selectedTopicIds = if (chk) selectedTopicIds + t.forumTopicId else selectedTopicIds - t.forumTopicId
                                                },
                                            )
                                            Text(t.title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = parsedPreview != null && !inspecting,
                        onClick = {
                            scope.launch {
                                val resolvedInfo = inspection ?: if (authState == TelegramUserAuthState.Ready) {
                                    inspecting = true
                                    manager.inspectLinkOrChat(link).getOrNull().also { inspecting = false }
                                } else {
                                    null
                                }
                                val effectiveScope = if (inspection != null) {
                                    chosenScope
                                } else {
                                    resolvedInfo?.recommendedScope ?: TelegramImportScope.MULTI_WORK_AUTO
                                }
                                val chosenTopics = if (resolvedInfo != null && selectedTopicIds.isNotEmpty()) {
                                    resolvedInfo.topics.filter { it.forumTopicId in selectedTopicIds }
                                } else if (resolvedInfo?.targetTopicId != null && effectiveScope == TelegramImportScope.SINGLE_TOPIC) {
                                    listOf(
                                        TelegramForumTopicSummary(
                                            forumTopicId = resolvedInfo.targetTopicId,
                                            title = resolvedInfo.targetTopicTitle,
                                        ),
                                    )
                                } else {
                                    emptyList()
                                }
                                val organizeMode = when (effectiveScope) {
                                    TelegramImportScope.DEDICATED_SINGLE_WORK -> TelegramOrganizeMode.SINGLE_WORK
                                    else -> TelegramOrganizeMode.AUTO
                                }
                                manager.addConfiguredSource(
                                    rawLink = link,
                                    importScope = effectiveScope,
                                    organizeMode = organizeMode,
                                    selectedTopics = chosenTopics,
                                    inspection = resolvedInfo,
                                ).onSuccess { added ->
                                    showAddDialog = false
                                    scope.launch { manager.syncChannelWithCount(added.id) }
                                }.onFailure {
                                    context.toast(invalidLinkMsg)
                                }
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_add))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        // Forum Topic Selector Dialog for already-added groups (Mode B / C switching without data loss)
        val activeTopicCh = topicPickerChannel
        if (activeTopicCh != null) {
            var topicQuery by remember(activeTopicCh.id) { mutableStateOf("") }
            var hideAdmin by remember(activeTopicCh.id) { mutableStateOf(true) }
            var selectedIds by remember(activeTopicCh.id) { mutableStateOf(activeTopicCh.selectedTopicIds.toSet()) }
            var chosenScope by remember(activeTopicCh.id) {
                mutableStateOf(
                    runCatching { TelegramImportScope.valueOf(activeTopicCh.importScope) }
                        .getOrDefault(TelegramImportScope.SELECTED_TOPICS),
                )
            }

            AlertDialog(
                onDismissRequest = { topicPickerChannel = null },
                title = { Text("${activeTopicCh.title} • ${stringResource(MR.strings.tg_ext_select_topics, selectedIds.size)}") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { chosenScope = TelegramImportScope.SELECTED_TOPICS }) {
                            RadioButton(selected = chosenScope == TelegramImportScope.SELECTED_TOPICS, onClick = { chosenScope = TelegramImportScope.SELECTED_TOPICS })
                            Text(stringResource(MR.strings.tg_ext_scope_selected_topics), style = MaterialTheme.typography.bodySmall)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { chosenScope = TelegramImportScope.FULL_GROUP_TOPICS }) {
                            RadioButton(selected = chosenScope == TelegramImportScope.FULL_GROUP_TOPICS, onClick = { chosenScope = TelegramImportScope.FULL_GROUP_TOPICS })
                            Text(stringResource(MR.strings.tg_ext_scope_full_group), style = MaterialTheme.typography.bodySmall)
                        }

                        if (chosenScope == TelegramImportScope.SELECTED_TOPICS) {
                            OutlinedTextField(
                                value = topicQuery,
                                onValueChange = { topicQuery = it },
                                label = { Text(stringResource(MR.strings.tg_ext_search_topics)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = hideAdmin, onCheckedChange = { hideAdmin = it })
                                Text(stringResource(MR.strings.tg_ext_hide_admin_topics), style = MaterialTheme.typography.labelSmall)
                            }
                            if (topicPickerLoading) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                val normQ = TelegramDocumentClassifier.normalizeSearchKey(topicQuery)
                                activeTopicCh.discoveredTopics
                                    .filter { !hideAdmin || !it.isMenuOrAdmin }
                                    .filter { normQ.isBlank() || TelegramDocumentClassifier.normalizeSearchKey(it.title).contains(normQ) }
                                    .forEach { t ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    selectedIds = if (t.forumTopicId in selectedIds) selectedIds - t.forumTopicId else selectedIds + t.forumTopicId
                                                },
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(
                                                checked = t.forumTopicId in selectedIds,
                                                onCheckedChange = { chk ->
                                                    selectedIds = if (chk) selectedIds + t.forumTopicId else selectedIds - t.forumTopicId
                                                },
                                            )
                                            Text(t.title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val chId = activeTopicCh.id
                            topicPickerChannel = null
                            scope.launch {
                                manager.updateChannelTopicSelection(chId, chosenScope, selectedIds.toList())
                                manager.syncChannelWithCount(chId)
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { topicPickerChannel = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        // Account joined channels picker dialog
        if (showJoinedChatsDialog) {
            var query by remember { mutableStateOf("") }
            val filtered = remember(joinedChats, query) {
                val qNorm = TelegramDocumentClassifier.normalizeSearchKey(query)
                if (qNorm.isBlank()) joinedChats else joinedChats.filter {
                    TelegramDocumentClassifier.normalizeSearchKey(it.title).contains(qNorm)
                }
            }
            AlertDialog(
                onDismissRequest = { showJoinedChatsDialog = false },
                title = { Text(stringResource(MR.strings.tg_ext_my_chats_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(MR.strings.tg_ext_search_chats)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (joinedChatsLoading) {
                            Text(stringResource(MR.strings.tg_ext_my_chats_loading), style = MaterialTheme.typography.bodyMedium)
                        } else if (filtered.isEmpty()) {
                            Text(stringResource(MR.strings.tg_ext_my_chats_empty), style = MaterialTheme.typography.bodyMedium)
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                filtered.forEach { chat ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                scope.launch {
                                                    val added = manager.addJoinedChat(chat)
                                                    showJoinedChatsDialog = false
                                                    if (chat.isForum) {
                                                        topicPickerChannel = added
                                                        topicPickerLoading = true
                                                        manager.fetchForumTopicsForChannel(added.id)
                                                        topicPickerLoading = false
                                                        topicPickerChannel = manager.channels.value.firstOrNull { it.id == added.id }
                                                    } else {
                                                        manager.syncChannelWithCount(added.id)
                                                    }
                                                }
                                            },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = chat.title,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (chat.isForum) {
                                                    Text(
                                                        text = stringResource(MR.strings.tg_ext_forum_badge),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                            Icon(Icons.Outlined.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showJoinedChatsDialog = false }) {
                        Text(stringResource(MR.strings.action_close))
                    }
                },
            )
        }

        // Manual work creator dialog
        val manualChId = createManualChannelId
        if (manualChId != null) {
            var manualTitle by remember { mutableStateOf("") }
            var manualMedia by remember { mutableStateOf("MANGA") }
            AlertDialog(
                onDismissRequest = { createManualChannelId = null },
                title = { Text(stringResource(MR.strings.tg_ext_create_manual_work)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = manualTitle,
                            onValueChange = { manualTitle = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("MANGA" to stringResource(MR.strings.ach_cat_manga), "NOVEL" to stringResource(MR.strings.ach_cat_novel)).forEach { (k, l) ->
                                FilterChip(selected = manualMedia == k, onClick = { manualMedia = k }, label = { Text(l) })
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = manualTitle.isNotBlank(),
                        onClick = {
                            val title = manualTitle.trim()
                            val media = manualMedia
                            createManualChannelId = null
                            scope.launch {
                                manager.createManualWork(manualChId, title, media)
                                selectedTab = 1
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { createManualChannelId = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        // Work full metadata + chapter organization dialog
        val currentWork = editingWork
        if (currentWork != null) {
            var draftTitle by remember(currentWork.id) { mutableStateOf(currentWork.title) }
            var draftAuthor by remember(currentWork.id) { mutableStateOf(currentWork.author) }
            var draftArtist by remember(currentWork.id) { mutableStateOf(currentWork.artist) }
            var draftDesc by remember(currentWork.id) { mutableStateOf(currentWork.description) }
            var draftGenres by remember(currentWork.id) { mutableStateOf(currentWork.genres.joinToString(", ")) }
            var draftTags by remember(currentWork.id) { mutableStateOf(currentWork.tags.joinToString(", ")) }
            var draftCategories by remember(currentWork.id) { mutableStateOf(currentWork.categories.joinToString(", ")) }
            var draftStatus by remember(currentWork.id) { mutableIntStateOf(currentWork.status) }
            var draftMediaType by remember(currentWork.id) { mutableStateOf(currentWork.mediaType) }
            var selectedSplitIds by remember(currentWork.id) { mutableStateOf<Set<Long>>(emptySet()) }
            val workDocs = remember(currentWork.id, snapshot) { manager.resolveDocsForWork(currentWork.id) }
            val mergeCandidates = remember(currentWork.id, works) { works.filter { it.id != currentWork.id } }

            AlertDialog(
                onDismissRequest = { editingWork = null },
                title = { Text(stringResource(MR.strings.tg_ext_edit_work)) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    pickerTargetWorkId = currentWork.id
                                    workCoverPicker.launch(arrayOf("image/*"))
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.tg_ext_pick_cover), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = {
                                    pickerTargetWorkId = currentWork.id
                                    workBannerPicker.launch(arrayOf("image/*"))
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(MR.strings.tg_ext_pick_banner), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (currentWork.userEditedFields.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        manager.restoreWorkOriginalMetadata(currentWork.id)
                                        editingWork = manager.works.value.firstOrNull { it.id == currentWork.id }
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(MR.strings.tg_ext_restore_metadata))
                            }
                        }
                        OutlinedTextField(
                            value = draftTitle,
                            onValueChange = { draftTitle = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftAuthor,
                            onValueChange = { draftAuthor = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_author)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftArtist,
                            onValueChange = { draftArtist = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_artist)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftDesc,
                            onValueChange = { draftDesc = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_synopsis)) },
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftGenres,
                            onValueChange = { draftGenres = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_genres)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftTags,
                            onValueChange = { draftTags = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_tags)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftCategories,
                            onValueChange = { draftCategories = it },
                            label = { Text(stringResource(MR.strings.tg_ext_work_categories)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                "MANGA" to stringResource(MR.strings.ach_cat_manga),
                                "NOVEL" to stringResource(MR.strings.ach_cat_novel),
                            ).forEach { (typeKey, typeLabel) ->
                                FilterChip(
                                    selected = draftMediaType == typeKey,
                                    onClick = { draftMediaType = typeKey },
                                    label = { Text(typeLabel) },
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                SManga.UNKNOWN to stringResource(MR.strings.unknown),
                                SManga.ONGOING to stringResource(MR.strings.ongoing),
                                SManga.COMPLETED to stringResource(MR.strings.completed),
                                SManga.ON_HIATUS to stringResource(MR.strings.on_hiatus),
                                SManga.CANCELLED to stringResource(MR.strings.cancelled),
                            ).forEach { (stVal, stLabel) ->
                                FilterChip(
                                    selected = draftStatus == stVal,
                                    onClick = { draftStatus = stVal },
                                    label = { Text(stLabel, style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                        }

                        if (mergeCandidates.isNotEmpty()) {
                            HorizontalDivider()
                            Text(stringResource(MR.strings.tg_ext_merge_work), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                mergeCandidates.take(12).forEach { target ->
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                manager.mergeWorks(currentWork.id, target.id)
                                                editingWork = null
                                            }
                                        },
                                    ) {
                                        Text(target.title.take(24), maxLines = 1)
                                    }
                                }
                            }
                        }

                        if (workDocs.isNotEmpty()) {
                            HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(stringResource(MR.strings.tg_ext_manage_chapters), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                if (selectedSplitIds.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            val idsToSplit = selectedSplitIds
                                            scope.launch {
                                                manager.splitDocsToNewWork(
                                                    channelId = currentWork.channelId,
                                                    messageIds = idsToSplit,
                                                    newTitle = "${draftTitle.trim()} (Nova)",
                                                )
                                                selectedSplitIds = emptySet()
                                            }
                                        },
                                    ) {
                                        Text("${stringResource(MR.strings.tg_ext_split_work)} (${selectedSplitIds.size})")
                                    }
                                }
                            }
                            workDocs.forEach { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = item.doc.messageId in selectedSplitIds,
                                        onCheckedChange = { chk ->
                                            selectedSplitIds = if (chk) {
                                                selectedSplitIds + item.doc.messageId
                                            } else {
                                                selectedSplitIds - item.doc.messageId
                                            }
                                        },
                                    )
                                    Text(
                                        text = item.displayTitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    IconButton(onClick = { editingDocTarget = item.channel.id to item.doc }) {
                                        Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val parseCsv: (String) -> List<String> = { raw ->
                                raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                            }
                            scope.launch {
                                manager.updateWorkMetadata(
                                    workId = currentWork.id,
                                    title = draftTitle.trim(),
                                    description = draftDesc.trim(),
                                    author = draftAuthor.trim(),
                                    artist = draftArtist.trim(),
                                    genres = parseCsv(draftGenres),
                                    tags = parseCsv(draftTags),
                                    categories = parseCsv(draftCategories),
                                    status = draftStatus,
                                    mediaType = draftMediaType,
                                )
                                editingWork = null
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { editingWork = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        // Chapter rename / renumber / move / exclude dialog
        val docEdit = editingDocTarget
        if (docEdit != null) {
            val (channelId, doc) = docEdit
            var chTitle by remember(doc.messageId) { mutableStateOf(doc.customTitle ?: doc.fileName) }
            var chNumberText by remember(doc.messageId) { mutableStateOf(doc.customChapterNumber?.toString() ?: "") }
            var chExcluded by remember(doc.messageId) { mutableStateOf(doc.excluded) }
            AlertDialog(
                onDismissRequest = { editingDocTarget = null },
                title = { Text(stringResource(MR.strings.tg_ext_manage_chapters)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = chTitle,
                            onValueChange = { chTitle = it },
                            label = { Text(stringResource(MR.strings.tg_ext_rename_chapter)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = chNumberText,
                            onValueChange = { chNumberText = it },
                            label = { Text(stringResource(MR.strings.tg_ext_renumber_chapter)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = chExcluded, onCheckedChange = { chExcluded = it })
                            Text(stringResource(MR.strings.tg_ext_exclude_doc))
                        }
                        if (works.isNotEmpty()) {
                            Text(stringResource(MR.strings.tg_ext_move_to_work), style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                works.take(12).forEach { targetWork ->
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                manager.moveDocToWork(channelId, doc.messageId, targetWork.id)
                                                editingDocTarget = null
                                            }
                                        },
                                    ) {
                                        Text(targetWork.title.take(22), maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            scope.launch {
                                manager.updateDocCustomization(
                                    channelId = channelId,
                                    messageId = doc.messageId,
                                    customTitle = chTitle.trim(),
                                    customChapterNumber = chNumberText.replace(',', '.').toFloatOrNull(),
                                    excluded = chExcluded,
                                )
                                editingDocTarget = null
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { editingDocTarget = null }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        if (showAuthDialog) {
            var input by remember { mutableStateOf("") }
            var showPassword by remember { mutableStateOf(false) }
            var isSubmitting by remember { mutableStateOf(false) }
            var localError by remember { mutableStateOf<String?>(null) }
            val currentAuth = authState

            val timeoutInitial = (currentAuth as? TelegramUserAuthState.WaitCode)?.timeoutSeconds ?: 0
            var resendRemainingSec by remember(currentAuth) { mutableIntStateOf(timeoutInitial.coerceAtLeast(0)) }

            LaunchedEffect(currentAuth) {
                localError = (currentAuth as? TelegramUserAuthState.Error)?.message
                isSubmitting = false
                if (currentAuth == TelegramUserAuthState.Ready) {
                    input = ""
                    showAuthDialog = false
                }
            }

            LaunchedEffect(currentAuth, resendRemainingSec) {
                if (currentAuth is TelegramUserAuthState.WaitCode && resendRemainingSec > 0) {
                    delay(1_000L)
                    resendRemainingSec = (resendRemainingSec - 1).coerceAtLeast(0)
                }
            }

            val labelRes = when (currentAuth) {
                is TelegramUserAuthState.WaitCode -> MR.strings.tg_auth_code
                is TelegramUserAuthState.WaitPassword -> MR.strings.tg_auth_password
                is TelegramUserAuthState.WaitEmailAddress -> MR.strings.tg_auth_email
                is TelegramUserAuthState.WaitEmailCode -> MR.strings.tg_auth_code
                else -> MR.strings.tg_auth_phone
            }

            val isCodeStep = currentAuth is TelegramUserAuthState.WaitCode || currentAuth is TelegramUserAuthState.WaitEmailCode
            val isQrStep = currentAuth is TelegramUserAuthState.WaitQrCode
            val isPasswordStep = currentAuth is TelegramUserAuthState.WaitPassword
            val isPhoneStep = currentAuth is TelegramUserAuthState.WaitPhone ||
                currentAuth is TelegramUserAuthState.Idle ||
                currentAuth is TelegramUserAuthState.Error

            val deliveryInfoText = when (currentAuth) {
                is TelegramUserAuthState.WaitQrCode -> stringResource(MR.strings.tg_auth_qr_desc)
                is TelegramUserAuthState.WaitCode -> {
                    val channelDesc = when (currentAuth.deliveryType) {
                        TelegramCodeDeliveryType.TELEGRAM_APP -> stringResource(MR.strings.tg_auth_delivery_app)
                        TelegramCodeDeliveryType.SMS -> stringResource(MR.strings.tg_auth_delivery_sms)
                        TelegramCodeDeliveryType.CALL,
                        TelegramCodeDeliveryType.FLASH_CALL,
                        TelegramCodeDeliveryType.MISSED_CALL,
                        -> stringResource(MR.strings.tg_auth_delivery_call)
                        TelegramCodeDeliveryType.FRAGMENT -> stringResource(MR.strings.tg_auth_delivery_fragment)
                        else -> stringResource(MR.strings.tg_auth_delivery_generic)
                    }
                    val masked = currentAuth.phoneNumberMasked.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    "$channelDesc$masked"
                }
                is TelegramUserAuthState.WaitPassword -> {
                    val hint = currentAuth.passwordHint.takeIf { it.isNotBlank() }?.let { "\nDica: $it" }.orEmpty()
                    "${stringResource(MR.strings.tg_auth_password_desc)}$hint"
                }
                is TelegramUserAuthState.WaitEmailAddress -> stringResource(MR.strings.tg_auth_email_desc)
                is TelegramUserAuthState.WaitEmailCode -> currentAuth.emailPattern
                is TelegramUserAuthState.LoggingOut -> stringResource(MR.strings.tg_auth_restarting)
                else -> stringResource(MR.strings.tg_auth_phone_desc)
            }

            val translatedErr = when (localError) {
                "INVALID_PHONE_NUMBER" -> stringResource(MR.strings.tg_auth_err_phone)
                "INVALID_AUTH_CODE" -> stringResource(MR.strings.tg_auth_err_code)
                "EXPIRED_AUTH_CODE" -> stringResource(MR.strings.tg_auth_err_code_expired)
                "INVALID_PASSWORD" -> stringResource(MR.strings.tg_auth_err_password)
                "FLOOD_WAIT" -> stringResource(MR.strings.tg_ext_error_flood_wait, 15)
                "RESEND_UNAVAILABLE" -> stringResource(MR.strings.tg_auth_err_resend)
                else -> localError
            }

            AlertDialog(
                onDismissRequest = {
                    if (!isSubmitting) showAuthDialog = false
                },
                title = { Text(stringResource(MR.strings.tg_auth_title)) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = deliveryInfoText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (currentAuth is TelegramUserAuthState.LoggingOut) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(MR.strings.tg_auth_restarting), style = MaterialTheme.typography.bodyMedium)
                            }
                        } else if (isQrStep) {
                            val qrLink = (currentAuth as TelegramUserAuthState.WaitQrCode).link
                            val qrMatrix = remember(qrLink) {
                                if (qrLink.isNotBlank()) runCatching { QrCodeMatrixEncoder.encode(qrLink) }.getOrNull() else null
                            }
                            val clipboard = LocalClipboardManager.current
                            var linkCopied by remember(qrLink) { mutableStateOf(false) }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (qrMatrix != null) {
                                    Surface(
                                        color = Color.White,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.size(216.dp),
                                    ) {
                                        Canvas(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(14.dp),
                                        ) {
                                            val n = qrMatrix.size
                                            val cell = size.minDimension / n.toFloat()
                                            for (y in 0 until n) {
                                                for (x in 0 until n) {
                                                    if (qrMatrix.get(x, y)) {
                                                        drawRect(
                                                            color = Color.Black,
                                                            topLeft = Offset(x * cell, y * cell),
                                                            size = Size(cell + 0.4f, cell + 0.4f),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                                }
                                if (qrLink.isNotBlank()) {
                                    OutlinedButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(qrLink))
                                            linkCopied = true
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            stringResource(
                                                if (linkCopied) MR.strings.tg_auth_qr_copied else MR.strings.tg_auth_qr_copy_link,
                                            ),
                                        )
                                    }
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { next ->
                                    localError = null
                                    input = if (currentAuth is TelegramUserAuthState.WaitCode) {
                                        next.filter { it.isDigit() }.take(8)
                                    } else {
                                        next
                                    }
                                },
                                label = { Text(stringResource(labelRes)) },
                                placeholder = if (isPhoneStep) {
                                    { Text("+55 11 99999-9999") }
                                } else {
                                    null
                                },
                                singleLine = true,
                                enabled = !isSubmitting,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = when {
                                        isCodeStep -> KeyboardType.Number
                                        isPasswordStep -> KeyboardType.Password
                                        currentAuth is TelegramUserAuthState.WaitEmailAddress -> KeyboardType.Email
                                        else -> KeyboardType.Phone
                                    },
                                    imeAction = ImeAction.Done,
                                ),
                                visualTransformation = if (isPasswordStep && !showPassword) {
                                    PasswordVisualTransformation()
                                } else {
                                    VisualTransformation.None
                                },
                                trailingIcon = if (isPasswordStep) {
                                    {
                                        IconButton(onClick = { showPassword = !showPassword }) {
                                            Icon(
                                                imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = null,
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (!translatedErr.isNullOrBlank()) {
                            Text(
                                text = translatedErr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        if (currentAuth is TelegramUserAuthState.WaitCode) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    enabled = !isSubmitting && resendRemainingSec <= 0,
                                    onClick = {
                                        scope.launch {
                                            isSubmitting = true
                                            localError = null
                                            val r = manager.resendAuthCode()
                                            isSubmitting = false
                                            if (r.isFailure) {
                                                localError = r.exceptionOrNull()?.message
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    val resendTxt = if (resendRemainingSec > 0) {
                                        "${stringResource(MR.strings.tg_auth_resend)} (${resendRemainingSec}s)"
                                    } else {
                                        stringResource(MR.strings.tg_auth_resend)
                                    }
                                    Text(resendTxt, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }

                        if (isPhoneStep) {
                            OutlinedButton(
                                enabled = !isSubmitting,
                                onClick = {
                                    scope.launch {
                                        isSubmitting = true
                                        localError = null
                                        val r = manager.requestQrCodeLogin()
                                        isSubmitting = false
                                        if (r.isFailure) {
                                            localError = r.exceptionOrNull()?.message
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(MR.strings.tg_auth_qr_button))
                            }
                        }

                        if (isQrStep || isCodeStep || isPasswordStep || currentAuth is TelegramUserAuthState.WaitEmailAddress || currentAuth is TelegramUserAuthState.WaitRegistration) {
                            OutlinedButton(
                                enabled = !isSubmitting,
                                onClick = {
                                    scope.launch {
                                        isSubmitting = true
                                        localError = null
                                        input = ""
                                        val r = manager.restartAuthToPhoneNumber()
                                        isSubmitting = false
                                        if (r.isFailure) {
                                            localError = r.exceptionOrNull()?.message
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (isQrStep) MR.strings.tg_auth_use_phone else MR.strings.tg_auth_change_phone,
                                    ),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    if (!isQrStep) {
                        Button(
                            enabled = !isSubmitting && currentAuth !is TelegramUserAuthState.LoggingOut && input.isNotBlank(),
                        onClick = {
                            scope.launch {
                                isSubmitting = true
                                localError = null
                                val payload = input
                                val res = when (currentAuth) {
                                    is TelegramUserAuthState.WaitCode -> manager.submitAuthCode(payload)
                                    is TelegramUserAuthState.WaitPassword -> manager.submitPassword(payload)
                                    is TelegramUserAuthState.WaitEmailAddress -> manager.submitEmailAddress(payload)
                                    is TelegramUserAuthState.WaitEmailCode -> manager.submitEmailCode(payload)
                                    else -> manager.submitPhoneNumber(payload)
                                }
                                isSubmitting = false
                                if (res.isFailure) {
                                    localError = res.exceptionOrNull()?.message
                                } else {
                                    input = ""
                                }
                            }
                        },
                        ) {
                            Text(stringResource(MR.strings.tg_auth_send))
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isSubmitting,
                        onClick = { showAuthDialog = false },
                    ) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }
}

private fun formatMb(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "--"
    val mb = sizeBytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        "${(sizeBytes / 1024L).coerceAtLeast(1L)} KB"
    }
}
