package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import eu.kanade.presentation.components.MergeSourceChips
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.ChapterTranslationAction
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.MangaRecommendations
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.manga.components.MissingChapterCountListItem
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.presentation.util.formatTime
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaViewModel
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.translation.live.LiveProgress
import eu.kanade.translation.live.LiveTranslateAvailability
import eu.kanade.translation.live.WholeChapterTranslations
import eu.kanade.translation.model.Translation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_resume
import tachiyomi.i18n.action_start
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.action_watch
import tachiyomi.i18n.aniyomi.display_mode_episode
import tachiyomi.i18n.aniyomi.episode_progress
import tachiyomi.i18n.aniyomi.episode_progress_no_total
import tachiyomi.i18n.chapter_progress
import tachiyomi.i18n.display_mode_chapter
import tachiyomi.i18n.telegram_cloud_local_safety_promise
import tachiyomi.i18n.telegram_cloud_send_action
import tachiyomi.i18n.telegram_cloud_send_confirm_summary
import tachiyomi.i18n.telegram_cloud_send_confirm_title
import tachiyomi.i18n.telegram_cloud_send_duplicates_hint
import tachiyomi.i18n.telegram_cloud_send_over20mb_notice
import tachiyomi.i18n.telegram_cloud_send_queued_toast
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.shouldExpandFAB
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit
import kotlin.time.Instant
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.i18n.action_search
import tachiyomi.i18n.tg_cloud_apply_topic
import tachiyomi.i18n.tg_cloud_auto_sync_work
import tachiyomi.i18n.tg_cloud_change_work_topic
import tachiyomi.i18n.tg_cloud_dest_not_configured
import tachiyomi.i18n.tg_cloud_discover_topics
import tachiyomi.i18n.tg_cloud_discovering_topics
import tachiyomi.i18n.tg_cloud_download_one_first
import tachiyomi.i18n.tg_cloud_effective_dest_auto_media
import tachiyomi.i18n.tg_cloud_effective_dest_auto_work
import tachiyomi.i18n.tg_cloud_effective_dest_chat
import tachiyomi.i18n.tg_cloud_effective_dest_topic
import tachiyomi.i18n.tg_cloud_forum_need_topic_error
import tachiyomi.i18n.tg_cloud_hide_work_topic
import tachiyomi.i18n.tg_cloud_invalid_topic_link
import tachiyomi.i18n.tg_cloud_need_config_error
import tachiyomi.i18n.tg_cloud_one_time_send
import tachiyomi.i18n.tg_cloud_save_dest_for_work
import tachiyomi.i18n.tg_cloud_send_mode_badge
import tachiyomi.i18n.tg_cloud_topic_id_or_link_label
import tachiyomi.i18n.tg_cloud_translate_mode_auto
import tachiyomi.i18n.tg_cloud_translate_mode_both
import tachiyomi.i18n.tg_cloud_translate_mode_original
import tachiyomi.i18n.tg_cloud_translate_mode_translated

/** Room kept under the chapter list for the "Start / Resume" extended FAB. */
private val MangaChapterListFabClearance = 80.dp

@Composable
fun MangaScreen(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onRecommendationClick: (Manga) -> Unit = {},
    onExternalRecommendationClick: (eu.kanade.tachiyomi.data.recommendations.RecommendationItem) -> Unit = {},
    onSeeAllRecommendationsClick: (() -> Unit)? = null,
    onEditInfoClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onMultiDeleteTranslationsClicked: ((List<Chapter>) -> Unit)? = null,
    onExportTranslatedChaptersClicked: ((List<ChapterList.Item>) -> Unit)? = null,
    onSelectTranslated: (() -> Unit)? = null,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val getCloudManager = {
        uy.kohesive.injekt.Injekt.get<eu.kanade.tachiyomi.data.telegram.TelegramCloudManager>()
    }
    val onCopyTagToClipboard: (tag: String) -> Unit = {
        if (it.isNotEmpty()) {
            context.copyToClipboard(it, it)
        }
    }

    var pendingCloudChapters by remember { mutableStateOf<List<Chapter>?>(null) }
    var pendingCloudPreview by remember { mutableStateOf<eu.kanade.tachiyomi.data.telegram.LocalBatchPreview?>(null) }
    var cloudDestVersion by remember { mutableStateOf(0) }
    var showWorkTopicInput by remember { mutableStateOf(false) }

    val triggerLocalCloudUpload: (() -> Unit)? = if (!state.isAnime) {
        {
            val targets = if (state.manga.isLocal()) {
                val selected = state.processedChapters.filter { it.selected }.map { it.chapter }
                if (selected.isNotEmpty()) selected else state.processedChapters.map { it.chapter }
            } else {
                val selected = state.processedChapters
                    .filter { it.selected && it.downloadState == Download.State.DOWNLOADED }
                    .map { it.chapter }
                if (selected.isNotEmpty()) {
                    selected
                } else {
                    state.processedChapters
                        .filter { it.downloadState == Download.State.DOWNLOADED }
                        .map { it.chapter }
                }
            }
            if (targets.isNotEmpty()) {
                scope.launch {
                    pendingCloudChapters = targets
                    pendingCloudPreview = getCloudManager().previewLocalChaptersUpload(state.manga, targets)
                }
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(context.ctxStringResource(MR.strings.tg_cloud_download_one_first))
                }
            }
        }
    } else {
        null
    }

    val previewSnapshot = pendingCloudPreview
    val chaptersSnapshot = pendingCloudChapters
    if (chaptersSnapshot != null && previewSnapshot != null) {
        val targets = chaptersSnapshot
        val preview = previewSnapshot
        val totalMb = String.format(java.util.Locale.US, "%.1f MB", preview.uploadableBytes / (1024.0 * 1024.0))
        val telegramPrefs = remember { uy.kohesive.injekt.Injekt.get<tachiyomi.domain.telegram.TelegramPreferences>() }
        val knownTopicsJson by telegramPrefs.cloudKnownTopicsJson.collectAsState()
        val cloudChatIsForum by telegramPrefs.cloudChatIsForum.collectAsState()
        val cloudChatTitlePref by telegramPrefs.cloudChatTitle.collectAsState()
        val cloudUploadModePref by telegramPrefs.cloudTranslationUploadMode.collectAsState()
        val cloudOrganizePref by telegramPrefs.cloudTopicOrganizeMode.collectAsState()
        val effectiveDest = remember(state.manga.id, state.manga.title, cloudDestVersion) {
            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.resolveDestination(
                telegramPrefs,
                state.manga.id,
                state.manga.title,
            )
        }
        var topicField by remember(state.manga.id, cloudDestVersion) {
            mutableStateOf(effectiveDest?.topicId?.toString().orEmpty())
        }
        var saveDestinationForWork by remember(state.manga.id) { mutableStateOf(true) }
        var topicErr by remember(state.manga.id) { mutableStateOf<String?>(null) }
        var topicFilter by remember(state.manga.id) { mutableStateOf("") }
        var discoveringTopics by remember(effectiveDest?.chatId) { mutableStateOf(false) }

        androidx.compose.runtime.LaunchedEffect(effectiveDest?.chatId) {
            val chatId = effectiveDest?.chatId?.toString()?.trim().orEmpty()
            if (chatId.isNotBlank()) {
                discoveringTopics = true
                runCatching { getCloudManager().discoverForumTopicsWithStatus(rawChatId = chatId) }
                discoveringTopics = false
            }
        }

        val knownTopics = remember(effectiveDest?.chatId, cloudDestVersion, knownTopicsJson) {
            effectiveDest?.chatId?.let {
                eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.loadKnownTopicsForChat(telegramPrefs, it.toString())
            }.orEmpty()
        }
        val parsedTopicInput = remember(topicField) {
            topicField.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.parseTopicInput(raw)?.topicId
            }
        }
        val orgMode = remember(cloudOrganizePref) {
            eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode.fromPref(cloudOrganizePref)
        }
        val activeTopicId = parsedTopicInput ?: effectiveDest?.topicId
        val forumNeedsTopic = remember(effectiveDest, activeTopicId, cloudChatIsForum, orgMode) {
            effectiveDest == null || (
                cloudChatIsForum &&
                    orgMode == eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode.MANUAL &&
                    activeTopicId == null
                )
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                pendingCloudChapters = null
                pendingCloudPreview = null
                showWorkTopicInput = false
            },
            title = { androidx.compose.material3.Text(stringResource(MR.strings.telegram_cloud_send_confirm_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.Text(
                        stringResource(
                            MR.strings.telegram_cloud_send_confirm_summary,
                            state.manga.title,
                            preview.uploadableCount,
                            totalMb,
                        ),
                    )
                    val selectedTopicTitle = activeTopicId?.let { tid ->
                        knownTopics.firstOrNull { it.topicId == tid }?.title
                            ?: effectiveDest?.topicTitle
                            ?: if (tid == 1L) "General" else null
                    }
                    val groupDisplay = effectiveDest?.let { dest ->
                        val cid = dest.chatId.toString()
                        cloudChatTitlePref.takeIf { it.isNotBlank() }?.let { "$it ($cid)" } ?: cid
                    }.orEmpty()
                    val destLabel = when {
                        effectiveDest == null -> stringResource(MR.strings.tg_cloud_dest_not_configured)
                        activeTopicId != null -> stringResource(
                            MR.strings.tg_cloud_effective_dest_topic,
                            groupDisplay,
                            activeTopicId,
                        ) + (selectedTopicTitle?.let { " ($it)" } ?: "")
                        cloudChatIsForum -> {
                            when (orgMode) {
                                eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode.AUTO_BY_WORK ->
                                    stringResource(
                                        MR.strings.tg_cloud_effective_dest_auto_work,
                                        groupDisplay,
                                        state.manga.title,
                                    )
                                eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode.AUTO_BY_MEDIA ->
                                    stringResource(
                                        MR.strings.tg_cloud_effective_dest_auto_media,
                                        groupDisplay,
                                    )
                                eu.kanade.tachiyomi.data.telegram.TelegramTopicOrganizeMode.MANUAL ->
                                    stringResource(MR.strings.tg_cloud_forum_need_topic_error)
                            }
                        }
                        else -> stringResource(MR.strings.tg_cloud_effective_dest_chat, groupDisplay)
                    }
                    val activeUploadMode = remember(cloudUploadModePref) {
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.fromPref(cloudUploadModePref)
                    }
                    val uploadModeLabel = when (activeUploadMode) {
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.ORIGINAL ->
                            stringResource(MR.strings.tg_cloud_translate_mode_original)
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.TRANSLATED ->
                            stringResource(MR.strings.tg_cloud_translate_mode_translated)
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.BOTH ->
                            stringResource(MR.strings.tg_cloud_translate_mode_both)
                        eu.kanade.tachiyomi.data.telegram.TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO ->
                            stringResource(MR.strings.tg_cloud_translate_mode_auto)
                    }
                    androidx.compose.material3.Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        androidx.compose.material3.Text(
                            text = stringResource(MR.strings.tg_cloud_send_mode_badge, uploadModeLabel),
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    androidx.compose.material3.Text(
                        text = destLabel,
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = if (forumNeedsTopic) {
                            androidx.compose.material3.MaterialTheme.colorScheme.error
                        } else {
                            androidx.compose.material3.MaterialTheme.colorScheme.primary
                        },
                    )
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.TextButton(
                            onClick = { showWorkTopicInput = !showWorkTopicInput },
                        ) {
                            androidx.compose.material3.Text(
                                stringResource(
                                    if (showWorkTopicInput) {
                                        MR.strings.tg_cloud_hide_work_topic
                                    } else {
                                        MR.strings.tg_cloud_change_work_topic
                                    },
                                ),
                            )
                        }
                        if (effectiveDest != null) {
                            androidx.compose.material3.OutlinedButton(
                                enabled = !discoveringTopics,
                                onClick = {
                                    scope.launch {
                                        discoveringTopics = true
                                        runCatching {
                                            getCloudManager().discoverForumTopicsWithStatus(rawChatId = effectiveDest.chatId.toString())
                                        }
                                        discoveringTopics = false
                                    }
                                },
                            ) {
                                if (discoveringTopics) {
                                    androidx.compose.material3.CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current,
                                        trackColor = MaterialTheme.colorScheme.primaryContainer,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = stringResource(MR.strings.tg_cloud_discover_topics),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(6.dp))
                                androidx.compose.material3.Text(
                                    stringResource(
                                        if (discoveringTopics) {
                                            MR.strings.tg_cloud_discovering_topics
                                        } else {
                                            MR.strings.tg_cloud_discover_topics
                                        },
                                    ),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (knownTopics.isNotEmpty()) {
                        if (knownTopics.size > 6) {
                            androidx.compose.material3.OutlinedTextField(
                                value = topicFilter,
                                onValueChange = { topicFilter = it },
                                label = { Text(stringResource(MR.strings.action_search)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val filteredTopics = remember(knownTopics, topicFilter) {
                            val q = topicFilter.trim()
                            if (q.isEmpty()) {
                                knownTopics
                            } else {
                                knownTopics.filter {
                                    it.title.contains(q, ignoreCase = true) ||
                                        it.topicId.toString().contains(q)
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                        ) {
                            filteredTopics.forEach { t ->
                                val selectedTopic = activeTopicId == t.topicId
                                val displayLabel = if (t.topicId == 1L) {
                                    val baseTitle = t.title.ifBlank { "General" }
                                    "#1 • $baseTitle"
                                } else {
                                    "#${t.topicId} • ${t.title.ifBlank { "#${t.topicId}" }}"
                                }
                                androidx.compose.material3.FilterChip(
                                    selected = selectedTopic,
                                    enabled = !t.isClosed,
                                    onClick = {
                                        topicErr = null
                                        topicField = t.topicId.toString()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    leadingIcon = if (t.isClosed) {
                                        {
                                            Icon(
                                                imageVector = Icons.Outlined.Lock,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = {
                                        androidx.compose.material3.Text(
                                            text = displayLabel,
                                            maxLines = 2,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                    ) {
                        androidx.compose.material3.FilterChip(
                            selected = saveDestinationForWork,
                            onClick = { saveDestinationForWork = true },
                            modifier = Modifier.fillMaxWidth(),
                            label = {
                                androidx.compose.material3.Text(
                                    text = stringResource(MR.strings.tg_cloud_save_dest_for_work),
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            },
                        )
                        androidx.compose.material3.FilterChip(
                            selected = !saveDestinationForWork,
                            onClick = { saveDestinationForWork = false },
                            modifier = Modifier.fillMaxWidth(),
                            label = {
                                androidx.compose.material3.Text(
                                    text = stringResource(MR.strings.tg_cloud_one_time_send),
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    if (forumNeedsTopic && !discoveringTopics) {
                        androidx.compose.material3.Text(
                            text = if (effectiveDest == null) {
                                stringResource(MR.strings.tg_cloud_need_config_error)
                            } else {
                                stringResource(MR.strings.tg_cloud_forum_need_topic_error)
                            },
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        )
                    }
                    if (showWorkTopicInput) {
                        androidx.compose.material3.OutlinedTextField(
                            value = topicField,
                            onValueChange = { raw ->
                                topicErr = null
                                val parsed = eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.parseTopicInput(raw)
                                topicField = if (parsed != null && raw.contains("t.me/", ignoreCase = true)) {
                                    parsed.topicId.toString()
                                } else raw
                            },
                            label = { androidx.compose.material3.Text(stringResource(MR.strings.tg_cloud_topic_id_or_link_label)) },
                            singleLine = true,
                        )
                        val invalidTopicMsg = stringResource(MR.strings.tg_cloud_invalid_topic_link)
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                val trimmed = topicField.trim()
                                val parsed = if (trimmed.isEmpty()) null else {
                                    eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.parseTopicInput(trimmed)?.topicId
                                        ?: run {
                                            topicErr = invalidTopicMsg
                                            return@OutlinedButton
                                        }
                                }
                                if (parsed == null) {
                                    eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.clearWorkDestination(
                                        telegramPrefs,
                                        state.manga.id,
                                        state.manga.title,
                                    )
                                } else {
                                    val knownTitle = eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
                                        .loadKnownTopicsForChat(telegramPrefs, effectiveDest?.chatId?.toString().orEmpty())
                                        .firstOrNull { it.topicId == parsed }
                                        ?.title
                                    eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.upsertWorkDestination(
                                        telegramPrefs,
                                        eu.kanade.tachiyomi.data.telegram.TelegramWorkDestination(
                                            mangaId = state.manga.id,
                                            mangaTitle = state.manga.title,
                                            chatId = effectiveDest?.chatId?.toString().orEmpty(),
                                            topicId = parsed,
                                            topicTitle = knownTitle,
                                        ),
                                    )
                                }
                                cloudDestVersion++
                                showWorkTopicInput = false
                            },
                        ) {
                            androidx.compose.material3.Text(stringResource(MR.strings.tg_cloud_apply_topic))
                        }
                        if (topicErr != null) {
                            androidx.compose.material3.Text(
                                text = topicErr!!,
                                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (preview.duplicateCount > 0) {
                        androidx.compose.material3.Text(
                            text = stringResource(
                                MR.strings.telegram_cloud_send_duplicates_hint,
                                preview.duplicateCount,
                            ),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (preview.over20MbCount > 0) {
                        androidx.compose.material3.Text(
                            text = stringResource(
                                MR.strings.telegram_cloud_send_over20mb_notice,
                                preview.over20MbCount,
                            ),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    val previewAutoSync = remember(state.manga.id) {
                        mutableStateOf(telegramPrefs.isWorkAutoSyncEnabled(state.manga.id))
                    }
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = previewAutoSync.value,
                            onCheckedChange = { checked ->
                                previewAutoSync.value = checked
                                telegramPrefs.setWorkAutoSync(state.manga.id, checked)
                            },
                        )
                        androidx.compose.material3.Text(
                            text = stringResource(MR.strings.tg_cloud_auto_sync_work),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        )
                    }
                    androidx.compose.material3.Text(
                        text = stringResource(MR.strings.telegram_cloud_local_safety_promise),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    enabled = preview.uploadableCount > 0 && !forumNeedsTopic,
                    onClick = {
                        val targetChat = effectiveDest?.chatId?.toString().orEmpty()
                        val chosenTopicId = parsedTopicInput ?: effectiveDest?.topicId
                        if (saveDestinationForWork && chosenTopicId != null && targetChat.isNotBlank()) {
                            val knownTitle = knownTopics.firstOrNull { it.topicId == chosenTopicId }?.title
                            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.upsertWorkDestination(
                                telegramPrefs,
                                eu.kanade.tachiyomi.data.telegram.TelegramWorkDestination(
                                    mangaId = state.manga.id,
                                    mangaTitle = state.manga.title,
                                    chatId = targetChat,
                                    topicId = chosenTopicId,
                                    topicTitle = knownTitle,
                                ),
                            )
                        }
                        val oneTimeOverride = if (!saveDestinationForWork) chosenTopicId else null
                        pendingCloudChapters = null
                        pendingCloudPreview = null
                        showWorkTopicInput = false
                        scope.launch {
                            val queued = getCloudManager().enqueueLocalChaptersUpload(
                                manga = state.manga,
                                chapters = targets,
                                skipDuplicates = true,
                                overrideTopicId = oneTimeOverride,
                            )
                            val count = queued.count { it.status == "PENDING" }
                            onAllChapterSelected(false)
                            snackbarHostState.showSnackbar(
                                context.ctxStringResource(MR.strings.telegram_cloud_send_queued_toast, count),
                            )
                        }
                    },
                ) {
                    androidx.compose.material3.Text(stringResource(MR.strings.telegram_cloud_send_action))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        pendingCloudChapters = null
                        pendingCloudPreview = null
                        showWorkTopicInput = false
                    },
                ) {
                    androidx.compose.material3.Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    if (!isTabletUi) {
        MangaScreenSmallImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onTranslateDownloadedClicked = onTranslateDownloadedClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onEditNotesClicked = onEditNotesClicked,
            onToggleAutomaticTranslation = onToggleAutomaticTranslation,
            onExportEpubClicked = onExportEpubClicked,
            onClickManageMergeSources = onClickManageMergeSources,
            onSelectMergeSource = onSelectMergeSource,
            onSplitMergeSource = onSplitMergeSource,
            onRecommendationClick = onRecommendationClick,
            onExternalRecommendationClick = onExternalRecommendationClick,
            onSeeAllRecommendationsClick = onSeeAllRecommendationsClick,
            onEditInfoClicked = onEditInfoClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onMultiDeleteTranslationsClicked = onMultiDeleteTranslationsClicked,
            onExportTranslatedChaptersClicked = onExportTranslatedChaptersClicked,
            onSelectTranslated = onSelectTranslated,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            onTranslationChapter = onTranslationChapter,
            onClickUploadToTelegramCloud = triggerLocalCloudUpload,
        )
    } else {
        MangaScreenLargeImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            nextUpdate = nextUpdate,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterButtonClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onTranslateDownloadedClicked = onTranslateDownloadedClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onEditNotesClicked = onEditNotesClicked,
            onToggleAutomaticTranslation = onToggleAutomaticTranslation,
            onExportEpubClicked = onExportEpubClicked,
            onClickManageMergeSources = onClickManageMergeSources,
            onSelectMergeSource = onSelectMergeSource,
            onSplitMergeSource = onSplitMergeSource,
            onRecommendationClick = onRecommendationClick,
            onExternalRecommendationClick = onExternalRecommendationClick,
            onSeeAllRecommendationsClick = onSeeAllRecommendationsClick,
            onEditInfoClicked = onEditInfoClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onMultiDeleteTranslationsClicked = onMultiDeleteTranslationsClicked,
            onExportTranslatedChaptersClicked = onExportTranslatedChaptersClicked,
            onSelectTranslated = onSelectTranslated,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            onTranslationChapter = onTranslationChapter,
            onClickUploadToTelegramCloud = triggerLocalCloudUpload,
        )
    }
}

@Composable
private fun MangaScreenSmallImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onEditNotesClicked: () -> Unit,
    onRecommendationClick: (Manga) -> Unit = {},
    onExternalRecommendationClick: (eu.kanade.tachiyomi.data.recommendations.RecommendationItem) -> Unit = {},
    onSeeAllRecommendationsClick: (() -> Unit)? = null,
    onEditInfoClicked: (() -> Unit)? = null,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onMultiDeleteTranslationsClicked: ((List<Chapter>) -> Unit)? = null,
    onExportTranslatedChaptersClicked: ((List<ChapterList.Item>) -> Unit)? = null,
    onSelectTranslated: (() -> Unit)? = null,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onClickUploadToTelegramCloud: (() -> Unit)? = null,
) {
    val chapterListState = rememberLazyListState()

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val sourceMap = remember(state.mergeSources) {
        state.mergeSources.associate { it.id to it.sourceName }
    }

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    val bgActive = LocalNoxBackgroundActive.current
    Scaffold(
        containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = {
            val selectedChapterCount: Int = remember(chapters) {
                chapters.count { it.selected }
            }
            val isFirstItemVisible by remember {
                derivedStateOf { chapterListState.firstVisibleItemIndex == 0 }
            }
            val isFirstItemScrolled by remember {
                derivedStateOf { chapterListState.firstVisibleItemScrollOffset > 0 }
            }
            val titleAlpha by animateFloatAsState(
                if (!isFirstItemVisible) 1f else 0f,
                label = "Top Bar Title",
            )
            val backgroundAlpha by animateFloatAsState(
                if (!isFirstItemVisible || isFirstItemScrolled) 1f else 0f,
                label = "Top Bar Background",
            )
            MangaToolbar(
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickTranslateDownloaded = onTranslateDownloadedClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickManageMergeSources = onClickManageMergeSources,
                onClickEditNotes = onEditNotesClicked,
                onClickEditInfo = onEditInfoClicked,
                automaticTranslationEnabled = state.autoTranslateEnabled,
                onClickToggleAutomaticTranslation = onToggleAutomaticTranslation,
                onClickExportEpub = onExportEpubClicked,
                isAnime = state.isAnime,
                isLocalSource = state.manga.isLocal(),
                onClickUploadToTelegramCloud = onClickUploadToTelegramCloud,
                mangaDescription = state.manga.description.orEmpty(),
                mangaGenresText = state.manga.genre?.joinToString(", ").orEmpty(),
                actionModeCounter = selectedChapterCount,
                onCancelActionMode = { onAllChapterSelected(false) },
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                onSelectTranslated = onSelectTranslated.takeIf { !state.isAnime },
                titleAlphaProvider = { titleAlpha },
                backgroundAlphaProvider = { backgroundAlpha },
            )
        },
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            val isNovelSource = state.source is eu.kanade.tachiyomi.source.INovelSource ||
                state.source is eu.kanade.tachiyomi.novelsource.NovelSource
            SharedMangaBottomActionMenu(
                selected = selectedChapters,
                allItems = chapters,
                novel = isNovelSource,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onTranslationChapter = onTranslationChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                onMultiDeleteTranslationsClicked = onMultiDeleteTranslationsClicked,
                onExportTranslatedChaptersClicked = onExportTranslatedChaptersClicked,
                fillFraction = 1f,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            val isReading = remember(state.chapters) {
                state.chapters.fastAny { it.chapter.read }
            }
            val fabLabel = if (state.isAnime) {
                stringResource(AYMR.strings.action_watch)
            } else {
                stringResource(if (isReading) MR.strings.action_resume else MR.strings.action_start)
            }
            eu.kanade.presentation.manga.components.WorkActionButton(
                label = fabLabel,
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                visible = isFABVisible,
            )
        },
    ) { contentPadding ->
        val topPadding = contentPadding.calculateTopPadding()

        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(top = topPadding),
        ) {
            val layoutDirection = LocalLayoutDirection.current
            val wholeLiveProgress by WholeChapterTranslations.progress.collectAsState()
            VerticalFastScroller(
                listState = chapterListState,
                topContentPadding = topPadding,
                endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(),
                    state = chapterListState,
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        // The extended FAB floats over the last rows; leave room so they stay reachable.
                        bottom = contentPadding.calculateBottomPadding() + MangaChapterListFabClearance,
                    ),
                ) {
                    item(
                        key = MangaScreenItem.INFO_BOX,
                        contentType = MangaScreenItem.INFO_BOX,
                    ) {
                        MangaInfoBox(
                            isTabletUi = false,
                            appBarPadding = topPadding,
                            manga = state.manga,
                            sourceName = remember(state.source) { state.source.getNameForMangaInfo() },
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                    }

                    item(
                        key = MangaScreenItem.ACTION_ROW,
                        contentType = MangaScreenItem.ACTION_ROW,
                    ) {
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = state.trackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                    }

                    item(
                        key = MangaScreenItem.DESCRIPTION_WITH_TAG,
                        contentType = MangaScreenItem.DESCRIPTION_WITH_TAG,
                    ) {
                        ExpandableMangaDescription(
                            defaultExpandState = state.isFromSource,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                    }

                    if (state.mergeSources.size > 1 && onSelectMergeSource != null && onSplitMergeSource != null) {
                        item(
                            key = "merge_source_chips",
                            contentType = "merge_source_chips",
                        ) {
                            MergeSourceChips(
                                sources = state.mergeSources,
                                selectedId = state.selectedMergeSource,
                                onSelect = onSelectMergeSource,
                                onSplitSource = onSplitMergeSource,
                            )
                        }
                    }

                    item(
                        key = "recommendations",
                        contentType = "recommendations",
                    ) {
                        MangaRecommendations(
                            entries = state.recommendations,
                            externalEntries = state.externalRecommendations,
                            isLoading = state.isLoadingRecommendations,
                            onMangaClick = onRecommendationClick,
                            onExternalClick = onExternalRecommendationClick,
                            onSeeAllClick = onSeeAllRecommendationsClick,
                            modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
                        )
                    }

                    item(
                        key = MangaScreenItem.CHAPTER_HEADER,
                        contentType = MangaScreenItem.CHAPTER_HEADER,
                    ) {
                        ChapterHeader(
                            enabled = !isAnySelected,
                            chapterCount = chapters.size,
                            missingChapterCount = state.missingChapterCount,
                            onClick = onFilterClicked,
                            isAnime = state.isAnime,
                        )
                    }

                    sharedChapterItems(
                        manga = state.manga,
                        chapters = listItem,
                        isAnyChapterSelected = chapters.fastAny { it.selected },
                        chapterSwipeStartAction = chapterSwipeStartAction,
                        chapterSwipeEndAction = chapterSwipeEndAction,
                        onChapterClicked = onChapterClicked,
                        onDownloadChapter = onDownloadChapter,
                        onChapterSelected = onChapterSelected,
                        onChapterSwipe = onChapterSwipe,
                        onTranslationChapter = onTranslationChapter,
                        isAnime = state.isAnime,
                        isNovel =
                        state.source is eu.kanade.tachiyomi.source.INovelSource ||
                            state.source is eu.kanade.tachiyomi.novelsource.NovelSource,
                        isMerged = state.isMerged,
                        selectedMergeSource = state.selectedMergeSource,
                        sourceMap = sourceMap,
                        wholeLiveProgress = wholeLiveProgress,
                    )
                }
            }
        }
    }
}

@Composable
fun MangaScreenLargeImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onEditNotesClicked: () -> Unit,
    onRecommendationClick: (Manga) -> Unit = {},
    onExternalRecommendationClick: (eu.kanade.tachiyomi.data.recommendations.RecommendationItem) -> Unit = {},
    onSeeAllRecommendationsClick: (() -> Unit)? = null,
    onEditInfoClicked: (() -> Unit)? = null,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onMultiDeleteTranslationsClicked: ((List<Chapter>) -> Unit)? = null,
    onExportTranslatedChaptersClicked: ((List<ChapterList.Item>) -> Unit)? = null,
    onSelectTranslated: (() -> Unit)? = null,

    // For swipe actions
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onClickUploadToTelegramCloud: (() -> Unit)? = null,
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val sourceMap = remember(state.mergeSources) {
        state.mergeSources.associate { it.id to it.sourceName }
    }

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val chapterListState = rememberLazyListState()
    val leftPaneScrollState = rememberScrollState()
    val tabletTitleThresholdPx = with(density) { 120.dp.roundToPx() }
    val tabletTitleAlpha by animateFloatAsState(
        if (leftPaneScrollState.value > tabletTitleThresholdPx) 1f else 0f,
        label = "Tablet Top Bar Title",
    )

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    val bgActive = LocalNoxBackgroundActive.current
    Scaffold(
        containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = {
            val selectedChapterCount = remember(chapters) {
                chapters.count { it.selected }
            }
            MangaToolbar(
                modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterButtonClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickTranslateDownloaded = onTranslateDownloadedClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickManageMergeSources = onClickManageMergeSources,
                onClickEditNotes = onEditNotesClicked,
                onClickEditInfo = onEditInfoClicked,
                automaticTranslationEnabled = state.autoTranslateEnabled,
                onClickToggleAutomaticTranslation = onToggleAutomaticTranslation,
                onClickExportEpub = onExportEpubClicked,
                isAnime = state.isAnime,
                isLocalSource = state.manga.isLocal(),
                onClickUploadToTelegramCloud = onClickUploadToTelegramCloud,
                mangaDescription = state.manga.description.orEmpty(),
                mangaGenresText = state.manga.genre?.joinToString(", ").orEmpty(),
                onCancelActionMode = { onAllChapterSelected(false) },
                actionModeCounter = selectedChapterCount,
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                onSelectTranslated = onSelectTranslated.takeIf { !state.isAnime },
                titleAlphaProvider = { tabletTitleAlpha },
                backgroundAlphaProvider = { 1f },
            )
        },
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            // Aligned by its own modifier: a wrapper would always be laid out, and the scaffold then drops the
            // navigation bar inset under the FAB
            val isNovelSource = state.source is eu.kanade.tachiyomi.source.INovelSource ||
                state.source is eu.kanade.tachiyomi.novelsource.NovelSource
            SharedMangaBottomActionMenu(
                selected = selectedChapters,
                allItems = chapters,
                novel = isNovelSource,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onTranslationChapter = onTranslationChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                onMultiDeleteTranslationsClicked = onMultiDeleteTranslationsClicked,
                onExportTranslatedChaptersClicked = onExportTranslatedChaptersClicked,
                fillFraction = 0.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.End),
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            val isReading = remember(state.chapters) {
                state.chapters.fastAny { it.chapter.read }
            }
            val fabLabel = if (state.isAnime) {
                stringResource(AYMR.strings.action_watch)
            } else {
                stringResource(
                    if (isReading) MR.strings.action_resume else MR.strings.action_start,
                )
            }
            eu.kanade.presentation.manga.components.WorkActionButton(
                label = fabLabel,
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                visible = isFABVisible,
            )
        },
    ) { contentPadding ->
        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(
                start = insetPadding.calculateStartPadding(layoutDirection),
                top = with(density) { topBarHeight.toDp() },
                end = insetPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            TwoPanelBox(
                modifier = Modifier.padding(
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
                startContent = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(leftPaneScrollState)
                            // Scrolls to its end above the system navigation bar (edge-to-edge in landscape).
                            .padding(bottom = contentPadding.calculateBottomPadding())
                            .padding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues()),
                    ) {
                        MangaInfoBox(
                            isTabletUi = true,
                            appBarPadding = contentPadding.calculateTopPadding(),
                            manga = state.manga,
                            sourceName = remember(state.source) { state.source.getNameForMangaInfo() },
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = state.trackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                        ExpandableMangaDescription(
                            defaultExpandState = true,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                    }
                },
                endContent = {
                    val wholeLiveProgress by WholeChapterTranslations.progress.collectAsState()
                    VerticalFastScroller(
                        listState = chapterListState,
                        topContentPadding = contentPadding.calculateTopPadding(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxHeight(),
                            state = chapterListState,
                            contentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding() + MangaChapterListFabClearance,
                            ),
                        ) {
                            if (state.mergeSources.size > 1 && onSelectMergeSource != null &&
                                onSplitMergeSource != null
                            ) {
                                item(
                                    key = "merge_source_chips",
                                    contentType = "merge_source_chips",
                                ) {
                                    MergeSourceChips(
                                        sources = state.mergeSources,
                                        selectedId = state.selectedMergeSource,
                                        onSelect = onSelectMergeSource,
                                        onSplitSource = onSplitMergeSource,
                                    )
                                }
                            }

                            item(
                                key = "recommendations",
                                contentType = "recommendations",
                            ) {
                                MangaRecommendations(
                                    entries = state.recommendations,
                                    externalEntries = state.externalRecommendations,
                                    isLoading = state.isLoadingRecommendations,
                                    onMangaClick = onRecommendationClick,
                                    onExternalClick = onExternalRecommendationClick,
                                    onSeeAllClick = onSeeAllRecommendationsClick,
                                    modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
                                )
                            }

                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                ChapterHeader(
                                    enabled = !isAnySelected,
                                    chapterCount = chapters.size,
                                    missingChapterCount = state.missingChapterCount,
                                    onClick = onFilterButtonClicked,
                                    isAnime = state.isAnime,
                                )
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                chapters = listItem,
                                isAnyChapterSelected = chapters.fastAny { it.selected },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                onChapterClicked = onChapterClicked,
                                onDownloadChapter = onDownloadChapter,
                                onChapterSelected = onChapterSelected,
                                onChapterSwipe = onChapterSwipe,
                                onTranslationChapter = onTranslationChapter,
                                isAnime = state.isAnime,
                                isNovel =
                                state.source is eu.kanade.tachiyomi.source.INovelSource ||
                                    state.source is eu.kanade.tachiyomi.novelsource.NovelSource,
                                isMerged = state.isMerged,
                                selectedMergeSource = state.selectedMergeSource,
                                sourceMap = sourceMap,
                                wholeLiveProgress = wholeLiveProgress,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SharedMangaBottomActionMenu(
    selected: List<ChapterList.Item>,
    allItems: List<ChapterList.Item> = selected,
    novel: Boolean = false,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onMultiDeleteTranslationsClicked: ((List<Chapter>) -> Unit)? = null,
    onExportTranslatedChaptersClicked: ((List<ChapterList.Item>) -> Unit)? = null,
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    var showNovelQueue by androidx.compose.runtime.saveable.rememberSaveable(novel, selected.isNotEmpty()) {
        mutableStateOf(false)
    }
    var novelCachedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val selectedIdsKey = remember(selected) { selected.map { it.chapter.id } }
    LaunchedEffect(novel, selectedIdsKey) {
        if (!novel || selectedIdsKey.isEmpty()) {
            novelCachedIds = emptySet()
        } else {
            novelCachedIds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                selectedIdsKey
                    .filter { eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.hasCached(it) }
                    .toSet()
            }
        }
    }
    if (showNovelQueue && novel && selected.isNotEmpty() && onDownloadChapter != null) {
        eu.kanade.presentation.manga.components.NovelQueueDialog(
            chapters = allItems,
            onRetry = { onDownloadChapter(it, ChapterDownloadAction.START) },
            onDismiss = { showNovelQueue = false },
        )
    }
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        onNovelQueue = if (novel && onDownloadChapter != null) ({ showNovelQueue = true }) else null,
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAll { it.chapter.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAny { it.chapter.read || it.chapter.lastPageRead > 0L } },
        onMarkPreviousAsReadClicked = {
            onMarkPreviousAsReadClicked(selected[0].chapter)
        }.takeIf { selected.size == 1 },
        onDownloadClicked = {
            onDownloadChapter!!(selected.toList(), ChapterDownloadAction.START)
        }.takeIf {
            onDownloadChapter != null && selected.fastAny { it.downloadState != Download.State.DOWNLOADED }
        },
        onTranslateClicked = {
            selected
                .filter {
                    if (novel) {
                        it.chapter.id !in novelCachedIds
                    } else {
                        it.translationState != Translation.State.TRANSLATED
                    }
                }
                .forEach { onTranslationChapter?.invoke(it, ChapterTranslationAction.START) }
        }.takeIf {
            onTranslationChapter != null && selected.fastAny {
                if (novel) {
                    it.chapter.id !in novelCachedIds
                } else {
                    it.translationState != Translation.State.TRANSLATED
                }
            }
        },
        onExportTranslatedCbzClicked = {
            val translated = selected.filter { it.translationState == Translation.State.TRANSLATED }
            onExportTranslatedChaptersClicked!!.invoke(translated)
        }.takeIf {
            onExportTranslatedChaptersClicked != null &&
                selected.fastAny { it.translationState == Translation.State.TRANSLATED }
        },
        onDeleteTranslationsClicked = {
            onMultiDeleteTranslationsClicked!!.invoke(selected.fastMap { it.chapter })
        }.takeIf {
            onMultiDeleteTranslationsClicked != null &&
                selected.fastAny {
                    if (novel) {
                        it.chapter.id in novelCachedIds
                    } else {
                        it.translationState == Translation.State.TRANSLATED
                    }
                }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected.fastMap { it.chapter })
        }.takeIf {
            selected.fastAny { it.downloadState == Download.State.DOWNLOADED }
        },
    )
}

private fun LazyListScope.sharedChapterItems(
    manga: Manga,
    chapters: List<ChapterList>,
    isAnyChapterSelected: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    isAnime: Boolean = false,
    isNovel: Boolean = false,
    isMerged: Boolean = false,
    selectedMergeSource: Long? = null,
    sourceMap: Map<Long, String> = emptyMap(),
    wholeLiveProgress: Map<Long, LiveProgress> = emptyMap(),
) {
    items(
        items = chapters,
        key = { item ->
            when (item) {
                is ChapterList.MissingCount -> "missing-count-${item.id}"
                is ChapterList.Item -> "chapter-${item.id}"
            }
        },
        contentType = { item ->
            when (item) {
                is ChapterList.MissingCount -> MangaScreenItem.MISSING_CHAPTER
                is ChapterList.Item -> MangaScreenItem.CHAPTER
            }
        },
    ) { item ->
        val haptic = LocalHapticFeedback.current

        when (item) {
            is ChapterList.MissingCount -> {
                MissingChapterCountListItem(count = item.count, isAnime = isAnime)
            }
            is ChapterList.Item -> {
                val context = LocalContext.current
                val canLiveTranslate = remember(manga.id, manga.source, isAnime, isNovel) {
                    !isAnime && !isNovel && LiveTranslateAvailability.canLiveTranslate(manga)
                }
                val sourceLabel = if (isMerged && selectedMergeSource == null) {
                    sourceMap[item.chapter.mangaId]
                } else {
                    null
                }
                val scanlator = listOfNotNull(
                    sourceLabel,
                    item.chapter.scanlator.takeIf { !it.isNullOrBlank() },
                ).joinToString(" • ").ifEmpty { null }
                val formattedTitle = remember(item.chapter.id, manga.displayMode, item.chapter.chapterNumber, item.chapter.name, isAnime) {
                    if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                        null
                    } else {
                        item.chapter.name
                    }
                }
                val formattedDate = relativeDateText(item.chapter.dateUpload)
                MangaChapterListItem(
                    title = formattedTitle ?: stringResource(
                        if (isAnime) AYMR.strings.display_mode_episode else MR.strings.display_mode_chapter,
                        if (isAnime) {
                            formatEpisodeNumber(item.chapter.chapterNumber, item.chapter.name)
                        } else {
                            formatChapterNumber(item.chapter.chapterNumber)
                        },
                    ),
                    date = formattedDate,
                    readProgress = when {
                        isAnime -> {
                            when {
                                !item.chapter.read && item.chapter.lastPageRead > 0L -> {
                                    if (item.chapter.totalSeconds > 0L) {
                                        stringResource(
                                            AYMR.strings.episode_progress,
                                            formatTime(item.chapter.lastPageRead),
                                            formatTime(item.chapter.totalSeconds),
                                        )
                                    } else {
                                        stringResource(
                                            AYMR.strings.episode_progress_no_total,
                                            formatTime(item.chapter.lastPageRead),
                                        )
                                    }
                                }
                                item.chapter.totalSeconds > 0L -> formatTime(item.chapter.totalSeconds)
                                else -> null
                            }
                        }
                        isNovel -> {
                            item.chapter.lastPageRead
                                .takeIf { !item.chapter.read && it in 1L..99L }
                                ?.let { "$it%" }
                        }
                        else -> {
                            item.chapter.lastPageRead
                                .takeIf { !item.chapter.read && it > 0L }
                                ?.let {
                                    stringResource(
                                        MR.strings.chapter_progress,
                                        it + 1,
                                    )
                                }
                        }
                    },
                    scanlator = scanlator,
                    read = item.chapter.read,
                    bookmark = item.chapter.bookmark,
                    selected = item.selected,
                    downloadIndicatorEnabled = !isAnyChapterSelected && !manga.isLocal(),
                    downloadStateProvider = { item.downloadState },
                    // TachiyomiAT
                    translationStateProvider = { item.translationState },
                    translationProgressProvider = { item.translationProgress },
                    downloadProgressProvider = { item.downloadProgress },
                    chapterSwipeStartAction = chapterSwipeStartAction,
                    chapterSwipeEndAction = chapterSwipeEndAction,
                    onLongClick = {
                        onChapterSelected(item, !item.selected, true)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onClick = {
                        onChapterItemClick(
                            chapterItem = item,
                            isAnyChapterSelected = isAnyChapterSelected,
                            onToggleSelection = { onChapterSelected(item, !item.selected, false) },
                            onChapterClicked = onChapterClicked,
                        )
                    },
                    // TachiyomiAT
                    onTranslationClick = if (onTranslationChapter != null) {
                        { onTranslationChapter(item, it) }
                    } else {
                        null
                    },
                    onDownloadClick = if (onDownloadChapter != null) {
                        { onDownloadChapter(listOf(item), it) }
                    } else {
                        null
                    },
                    onChapterSwipe = {
                        onChapterSwipe(item, it)
                    },
                    fillermark = isAnime && item.chapter.fillermark,
                    previewUrl = item.chapter.previewUrl.takeIf { isAnime },
                    summary = item.chapter.summary.takeIf { isAnime },
                    onLiveTranslateClick = if (canLiveTranslate && !isAnyChapterSelected) {
                        {
                            context.startActivity(
                                ReaderActivity.newIntent(
                                    context = context,
                                    mangaId = manga.id,
                                    chapterId = item.chapter.id,
                                    liveTranslate = true,
                                ),
                            )
                        }
                    } else {
                        null
                    },
                    onLiveTranslateWhole = if (canLiveTranslate && !isAnyChapterSelected) {
                        { WholeChapterTranslations.start(manga, item.chapter) }
                    } else {
                        null
                    },
                    onLiveTranslateStop = if (canLiveTranslate && !isAnyChapterSelected) {
                        { WholeChapterTranslations.stop(item.chapter.id) }
                    } else {
                        null
                    },
                    liveTranslateProgress = wholeLiveProgress[item.chapter.id],
                    selectionActive = isAnyChapterSelected,
                )
            }
        }
    }
}

private fun onChapterItemClick(
    chapterItem: ChapterList.Item,
    isAnyChapterSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    when {
        chapterItem.selected -> onToggleSelection(false)
        isAnyChapterSelected -> onToggleSelection(true)
        else -> onChapterClicked(chapterItem.chapter)
    }
}
