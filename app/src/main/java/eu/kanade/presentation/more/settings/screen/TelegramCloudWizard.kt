package eu.kanade.presentation.more.settings.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.telegram.BotValidationResult
import eu.kanade.tachiyomi.data.telegram.CloudConfigDiagnostic
import eu.kanade.tachiyomi.data.telegram.CloudDetectedChat
import eu.kanade.tachiyomi.data.telegram.TelegramAccountChat
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.tg_view_tutorial
import tachiyomi.i18n.tg_cloud_wizard_title
import tachiyomi.i18n.tg_cloud_wizard_button
import tachiyomi.i18n.tg_cloud_validate_token
import tachiyomi.i18n.tg_cloud_test_now
import tachiyomi.i18n.tg_cloud_step_5_title
import tachiyomi.i18n.tg_cloud_step_5_local_note
import tachiyomi.i18n.tg_cloud_step_5_desc
import tachiyomi.i18n.tg_cloud_step_4_title
import tachiyomi.i18n.tg_cloud_step_4_desc
import tachiyomi.i18n.tg_cloud_step_3_title
import tachiyomi.i18n.tg_cloud_step_3_desc
import tachiyomi.i18n.tg_cloud_step_2_title
import tachiyomi.i18n.tg_cloud_step_2_desc
import tachiyomi.i18n.tg_cloud_step_1_title
import tachiyomi.i18n.tg_cloud_step_1_desc
import tachiyomi.i18n.tg_cloud_status_verified
import tachiyomi.i18n.tg_cloud_status_pending
import tachiyomi.i18n.tg_cloud_show_token
import tachiyomi.i18n.tg_cloud_run_diagnostic
import tachiyomi.i18n.tg_cloud_open_telegram_failed
import tachiyomi.i18n.tg_cloud_open_botfather
import tachiyomi.i18n.tg_cloud_no_chats_found
import tachiyomi.i18n.tg_cloud_next
import tachiyomi.i18n.tg_cloud_newbot_copied
import tachiyomi.i18n.tg_cloud_local_removed_badge
import tachiyomi.i18n.tg_cloud_local_kept_badge
import tachiyomi.i18n.tg_cloud_history_empty
import tachiyomi.i18n.tg_cloud_history_clear
import tachiyomi.i18n.tg_cloud_history_button
import tachiyomi.i18n.tg_cloud_hide_token
import tachiyomi.i18n.tg_cloud_diag_ok_toast
import tachiyomi.i18n.tg_cloud_diag_fail_toast
import tachiyomi.i18n.tg_cloud_detect_chats
import tachiyomi.i18n.tg_cloud_copy_newbot
import tachiyomi.i18n.tg_cloud_back
import tachiyomi.i18n.pref_telegram_chat_id
import tachiyomi.i18n.pref_telegram_bot_token
import tachiyomi.i18n.action_close
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.DateFormat
import java.util.Date
import tachiyomi.i18n.tg_cloud_assistant_configure_2steps
import tachiyomi.i18n.tg_cloud_bot_authenticated
import tachiyomi.i18n.tg_cloud_bot_vs_account_hint
import tachiyomi.i18n.tg_cloud_chat_id_hint
import tachiyomi.i18n.tg_cloud_diag_step_bot
import tachiyomi.i18n.tg_cloud_diag_step_chat
import tachiyomi.i18n.tg_cloud_diag_step_download
import tachiyomi.i18n.tg_cloud_diag_step_integrity
import tachiyomi.i18n.tg_cloud_diag_step_permissions
import tachiyomi.i18n.tg_cloud_diag_step_topic
import tachiyomi.i18n.tg_cloud_diag_step_upload
import tachiyomi.i18n.tg_cloud_discover_bot_partial
import tachiyomi.i18n.tg_cloud_discover_topics
import tachiyomi.i18n.tg_cloud_discover_user_complete
import tachiyomi.i18n.tg_cloud_forum_badge
import tachiyomi.i18n.tg_cloud_forum_topics_badge
import tachiyomi.i18n.tg_cloud_open_collection_cta
import tachiyomi.i18n.tg_cloud_pick_from_account
import tachiyomi.i18n.tg_cloud_simple_setup_cta
import tachiyomi.i18n.tg_cloud_step2_forum_header
import tachiyomi.i18n.tg_cloud_target_topic_hint
import tachiyomi.i18n.tg_cloud_target_topic_label
import tachiyomi.i18n.tg_cloud_test_readonly
import tachiyomi.i18n.tg_cloud_topic_id_label
import tachiyomi.i18n.tg_cloud_wizard_finish
import tachiyomi.i18n.tg_cloud_wizard_step_bot
import tachiyomi.i18n.tg_cloud_wizard_step_forum
import tachiyomi.i18n.tg_ext_my_chats_empty
import tachiyomi.i18n.tg_topic_full_title_dialog
import tachiyomi.i18n.tg_wizard_step1_title

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TelegramCloudAssistantCard(
    preferences: TelegramPreferences,
    onOpenTutorial: () -> Unit,
    onOpenManager: () -> Unit = {},
    showTechnicalActions: Boolean = false,
) {
    val cloudManager = remember { Injekt.get<TelegramCloudManager>() }
    val extManager = remember { Injekt.get<TelegramExtensionManager>() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isVerified by preferences.cloudSetupVerified.changes().collectAsState(initial = preferences.cloudSetupVerified.get())
    val verifiedBot by preferences.cloudVerifiedBotUsername.changes().collectAsState(initial = preferences.cloudVerifiedBotUsername.get())
    val chatIdPref by preferences.chatId.changes().collectAsState(initial = preferences.chatId.get())
    val chatTitle by preferences.cloudChatTitle.changes().collectAsState(initial = preferences.cloudChatTitle.get())
    val isForum by preferences.cloudChatIsForum.changes().collectAsState(initial = preferences.cloudChatIsForum.get())
    val topicsJson by preferences.cloudKnownTopicsJson.changes().collectAsState(initial = preferences.cloudKnownTopicsJson.get())
    val authState by extManager.authState.collectAsState()
    val connectedAccount by extManager.connectedAccount.collectAsState()
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            extManager.ensureInitializedIfSessionExists()
        }
    }
    val knownTopicCount = remember(topicsJson, chatIdPref) {
        if (chatIdPref.isNotBlank()) {
            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.loadKnownTopicsForChat(preferences, chatIdPref).size
        } else {
            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.loadKnownTopics(preferences).size
        }
    }
    val history by cloudManager.transferHistory.collectAsState()

    var showWizard by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showAccountAuthDialog by remember { mutableStateOf(false) }
    var runningQuickCheck by remember { mutableStateOf(false) }
    var discoveringTopics by remember { mutableStateOf(false) }
    var discoveryStatusNote by remember { mutableStateOf<String?>(null) }
    var quickDiag by remember { mutableStateOf<CloudConfigDiagnostic?>(null) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (isVerified) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (isVerified) Icons.Outlined.VerifiedUser else Icons.Outlined.AutoFixHigh,
                    contentDescription = null,
                    tint = if (isVerified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(26.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(MR.strings.tg_cloud_wizard_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    val subtitleLine = buildString {
                        append(
                            if (isVerified) {
                                stringResource(MR.strings.tg_cloud_status_verified, verifiedBot.ifBlank { "bot" })
                            } else {
                                stringResource(MR.strings.tg_cloud_status_pending)
                            },
                        )
                        if (chatTitle.isNotBlank()) append(" • $chatTitle")
                        if (isForum) {
                            append(" (")
                            append(stringResource(MR.strings.tg_cloud_forum_topics_badge, knownTopicCount))
                            append(")")
                        }
                    }
                    Text(
                        text = subtitleLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isVerified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onOpenTutorial) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = stringResource(MR.strings.tg_view_tutorial),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // Concise single-line Bot vs Personal Account note + quick account status chip
            Text(
                text = stringResource(MR.strings.tg_cloud_bot_vs_account_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isVerified) {
                    Button(
                        onClick = onOpenManager,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_open_collection_cta),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { showWizard = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_assistant_configure_2steps),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Button(
                        onClick = { showWizard = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(MR.strings.tg_cloud_simple_setup_cta),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Secondary compact row: forum topic refresh + personal account connection pill
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isForum || chatIdPref.isNotBlank()) {
                    FilterChip(
                        selected = false,
                        enabled = !discoveringTopics,
                        onClick = {
                            scope.launch {
                                discoveringTopics = true
                                val res = cloudManager.discoverForumTopicsWithStatus()
                                discoveringTopics = false
                                val msg = when (res.source) {
                                    eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.USER_TDLIB_COMPLETE ->
                                        context.ctxStringResource(MR.strings.tg_cloud_discover_user_complete, res.topics.size)
                                    eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.BOT_API_PARTIAL ->
                                        context.ctxStringResource(MR.strings.tg_cloud_discover_bot_partial, res.topics.size)
                                    eu.kanade.tachiyomi.data.telegram.TopicDiscoverySource.ERROR ->
                                        res.errorMessage
                                }
                                discoveryStatusNote = msg
                                context.toast(msg)
                            }
                        },
                        leadingIcon = {
                            if (discoveringTopics) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        },
                        label = {
                            Text(
                                stringResource(MR.strings.tg_cloud_discover_topics),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            if (!discoveryStatusNote.isNullOrBlank()) {
                Text(
                    text = discoveryStatusNote!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (quickDiag != null) {
                val diag = quickDiag!!
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (diag.overallOk) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        diag.steps.forEach { (stepName, msg) ->
                            Text(
                                text = "• ${diagnosticStepDisplayName(stepName)}: $msg",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (showTechnicalActions) {
                val actionPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                WizardResponsiveButtonPair(
                    breakpointDp = 310,
                    primary = { mod ->
                        OutlinedButton(
                            enabled = !runningQuickCheck,
                            onClick = {
                                scope.launch {
                                    runningQuickCheck = true
                                    val result = cloudManager.runReadOnlyConnectivityTest()
                                    quickDiag = result
                                    runningQuickCheck = false
                                    val okMsg = context.ctxStringResource(MR.strings.tg_cloud_diag_ok_toast)
                                    val failMsg = context.ctxStringResource(MR.strings.tg_cloud_diag_fail_toast)
                                    context.toast(if (result.overallOk) okMsg else result.errorSummary.ifBlank { failMsg })
                                }
                            },
                            modifier = mod,
                            contentPadding = actionPadding,
                        ) {
                            if (runningQuickCheck) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                stringResource(MR.strings.tg_cloud_test_readonly),
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    secondary = { mod ->
                        OutlinedButton(onClick = { showHistory = true }, modifier = mod, contentPadding = actionPadding) {
                            Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "${stringResource(MR.strings.tg_cloud_history_button)} (${history.size})",
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                )
            }
        }
    }

    if (showAccountAuthDialog) {
        TelegramSharedAuthDialog(
            manager = extManager,
            onDismiss = { showAccountAuthDialog = false },
            onAuthenticated = {
                val configuredChat = preferences.chatId.get().trim()
                if (configuredChat.isNotBlank()) {
                    scope.launch {
                        cloudManager.discoverForumTopicsWithStatus(rawChatId = configuredChat)
                    }
                }
            },
        )
    }

    if (showWizard) {
        TelegramCloudGuidedWizardDialog(
            preferences = preferences,
            cloudManager = cloudManager,
            onDismiss = { showWizard = false },
        )
    }

    if (showHistory) {
        TelegramCloudTransferHistoryDialog(
            cloudManager = cloudManager,
            onDismiss = { showHistory = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TelegramCloudGuidedWizardDialog(
    preferences: TelegramPreferences,
    cloudManager: TelegramCloudManager,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(0) }
    var tokenInput by remember { mutableStateOf(preferences.botToken.get()) }
    var showToken by remember { mutableStateOf(false) }
    var chatIdInput by remember { mutableStateOf(preferences.chatId.get()) }

    var validatingBot by remember { mutableStateOf(false) }
    var botResult by remember { mutableStateOf<BotValidationResult?>(null) }

    var detectingChats by remember { mutableStateOf(false) }
    var detectedChats by remember { mutableStateOf<List<CloudDetectedChat>>(emptyList()) }
    var chatsChecked by remember { mutableStateOf(false) }

    var runningDiag by remember { mutableStateOf(false) }
    var runningReadOnlyCheck by remember { mutableStateOf(false) }
    var testTopicInput by remember {
        mutableStateOf(
            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.resolveDestination(preferences)?.topicId?.toString().orEmpty(),
        )
    }
    var allowGeneralTest by remember { mutableStateOf(false) }
    var diagnosticResult by remember { mutableStateOf<CloudConfigDiagnostic?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(MR.strings.tg_cloud_wizard_title))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    listOf(
                        stringResource(MR.strings.tg_cloud_wizard_step_bot),
                        stringResource(MR.strings.tg_cloud_wizard_step_forum),
                    ).forEachIndexed { idx, label ->
                        FilterChip(
                            selected = step == idx,
                            onClick = { step = idx },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (step) {
                    0 -> {
                        Text(
                            text = stringResource(MR.strings.tg_wizard_step1_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_1_desc),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val cannotOpenTgMsg = stringResource(MR.strings.tg_cloud_open_telegram_failed)
                        val copiedCmdMsg = stringResource(MR.strings.tg_cloud_newbot_copied)
                        WizardResponsiveButtonPair(
                            primary = { mod ->
                                Button(
                                    onClick = {
                                        runCatching {
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/BotFather"))
                                            context.startActivity(intent)
                                        }.onFailure { context.toast(cannotOpenTgMsg) }
                                    },
                                    modifier = mod,
                                ) {
                                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(MR.strings.tg_cloud_open_botfather),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            secondary = { mod ->
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("botfather_cmd", "/newbot"))
                                        context.toast(copiedCmdMsg)
                                    },
                                    modifier = mod,
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(MR.strings.tg_cloud_copy_newbot),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                        )
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            label = { Text(stringResource(MR.strings.pref_telegram_bot_token)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        WizardResponsiveButtonPair(
                            primary = { mod ->
                                Button(
                                    enabled = !validatingBot && tokenInput.isNotBlank(),
                                    onClick = {
                                        scope.launch {
                                            validatingBot = true
                                            val clean = tokenInput.trim()
                                            val res = cloudManager.validateBotToken(clean)
                                            botResult = res
                                            if (res.ok) {
                                                preferences.botToken.set(clean)
                                            }
                                            validatingBot = false
                                        }
                                    },
                                    modifier = mod,
                                ) {
                                    if (validatingBot) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text(
                                            text = stringResource(MR.strings.tg_cloud_validate_token),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            secondary = { mod ->
                                OutlinedButton(
                                    onClick = { showToken = !showToken },
                                    modifier = mod,
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (showToken) MR.strings.tg_cloud_hide_token else MR.strings.tg_cloud_show_token,
                                        ),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                        )
                        botResult?.let { res ->
                            Text(
                                text = if (res.ok) {
                                    stringResource(MR.strings.tg_cloud_bot_authenticated, res.botUsername, res.botName)
                                } else {
                                    "✕ ${res.error}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    else -> {
                        val extManager = remember { Injekt.get<TelegramExtensionManager>() }
                        val tdAuthState by extManager.authState.collectAsState()
                        var loadingAccountChats by remember { mutableStateOf(false) }
                        var accountChats by remember { mutableStateOf<List<TelegramAccountChat>>(emptyList()) }
                        var accountChatsLoaded by remember { mutableStateOf(false) }
                        var fullWizardTopicTitle by remember { mutableStateOf<String?>(null) }

                        Text(
                            text = stringResource(MR.strings.tg_cloud_step2_forum_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_3_desc),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (tdAuthState == TelegramUserAuthState.Ready) {
                            Button(
                                enabled = !loadingAccountChats,
                                onClick = {
                                    scope.launch {
                                        loadingAccountChats = true
                                        accountChats = extManager.listJoinedChannels().getOrDefault(emptyList())
                                        accountChatsLoaded = true
                                        loadingAccountChats = false
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (loadingAccountChats) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Outlined.PlaylistAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(MR.strings.tg_cloud_pick_from_account),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (accountChatsLoaded && accountChats.isEmpty()) {
                                Text(
                                    text = stringResource(MR.strings.tg_ext_my_chats_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            accountChats.forEach { ch ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            chatIdInput = ch.chatId.toString()
                                            preferences.chatId.set(chatIdInput)
                                            preferences.cloudChatIsForum.set(ch.isForum)
                                            preferences.cloudChatTitle.set(ch.title)
                                            scope.launch {
                                                cloudManager.discoverForumTopicsWithStatus(chatIdInput, tokenInput.trim())
                                            }
                                        },
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        val forumSuffix = stringResource(MR.strings.tg_cloud_forum_badge)
                                        Text(
                                            text = if (ch.isForum) "${ch.title} $forumSuffix" else ch.title,
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${if (ch.isForum) "Forum" else if (ch.isChannel) "Channel" else "Group"} • ID: ${ch.chatId}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            enabled = !detectingChats && tokenInput.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    detectingChats = true
                                    chatsChecked = false
                                    detectedChats = cloudManager.detectBotAccessibleChats(tokenInput.trim())
                                    chatsChecked = true
                                    detectingChats = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (detectingChats) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(MR.strings.tg_cloud_detect_chats),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (chatsChecked && detectedChats.isEmpty()) {
                            Text(
                                text = stringResource(MR.strings.tg_cloud_no_chats_found),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        detectedChats.forEach { chat ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        chatIdInput = chat.chatId.toString()
                                        preferences.chatId.set(chatIdInput)
                                        preferences.cloudChatIsForum.set(chat.isForum)
                                        preferences.cloudChatTitle.set(chat.title)
                                        scope.launch {
                                            cloudManager.discoverForumTopics(chatIdInput, tokenInput.trim())
                                        }
                                    },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    val forumSuffix = stringResource(MR.strings.tg_cloud_forum_badge)
                                    Text(
                                        text = if (chat.isForum) "${chat.title} $forumSuffix" else chat.title,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = "${chat.type} • ID: ${chat.chatId}${if (chat.username.isNotBlank()) " (@${chat.username})" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = chatIdInput,
                            onValueChange = { chatIdInput = it },
                            label = { Text(stringResource(MR.strings.pref_telegram_chat_id)) },
                            placeholder = { Text(stringResource(MR.strings.tg_cloud_chat_id_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val knownWizardTopics = remember(chatIdInput, diagnosticResult) {
                            eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.loadKnownTopicsForChat(
                                preferences,
                                chatIdInput.trim().ifBlank { preferences.chatId.get().trim() },
                            )
                        }
                        OutlinedTextField(
                            value = testTopicInput,
                            onValueChange = { raw ->
                                val parsed = eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination.parseTopicInput(raw)
                                if (parsed != null && raw.contains("t.me/", ignoreCase = true)) {
                                    testTopicInput = parsed.topicId.toString()
                                    if (!parsed.chatIdHint.isNullOrBlank() && parsed.chatIdHint.startsWith("-100")) {
                                        chatIdInput = parsed.chatIdHint
                                    }
                                } else {
                                    testTopicInput = raw
                                }
                            },
                            label = { Text(stringResource(MR.strings.tg_cloud_target_topic_label)) },
                            placeholder = { Text(stringResource(MR.strings.tg_cloud_target_topic_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (knownWizardTopics.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    knownWizardTopics.forEach { kt ->
                                        FilterChip(
                                            selected = testTopicInput.trim() == kt.topicId.toString(),
                                            enabled = !kt.isClosed,
                                            onClick = {
                                                testTopicInput = kt.topicId.toString()
                                                allowGeneralTest = kt.topicId == 1L
                                            },
                                            trailingIcon = {
                                                IconButton(
                                                    onClick = { fullWizardTopicTitle = "#${kt.topicId} • ${kt.title}" },
                                                    modifier = Modifier.size(18.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Info,
                                                        contentDescription = stringResource(MR.strings.tg_topic_full_title_dialog),
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            },
                                            label = {
                                                val chipText = if (kt.topicId == 1L) "#1 General" else "#${kt.topicId} ${kt.title}"
                                                Text(
                                                    text = if (kt.isClosed) "🔒 $chipText" else chipText,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        if (fullWizardTopicTitle != null) {
                            AlertDialog(
                                onDismissRequest = { fullWizardTopicTitle = null },
                                title = { Text(stringResource(MR.strings.tg_topic_full_title_dialog)) },
                                text = { Text(fullWizardTopicTitle!!) },
                                confirmButton = {
                                    TextButton(onClick = { fullWizardTopicTitle = null }) {
                                        Text(stringResource(MR.strings.action_close))
                                    }
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                enabled = !runningReadOnlyCheck && !runningDiag && tokenInput.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        runningReadOnlyCheck = true
                                        preferences.botToken.set(tokenInput.trim())
                                        preferences.chatId.set(chatIdInput.trim())
                                        val result = cloudManager.runReadOnlyConnectivityTest(
                                            rawToken = tokenInput.trim(),
                                            rawChatId = chatIdInput.trim(),
                                        )
                                        if (result.resolvedChatId.isNotBlank()) {
                                            chatIdInput = result.resolvedChatId
                                            preferences.chatId.set(result.resolvedChatId)
                                        }
                                        diagnosticResult = result
                                        runningReadOnlyCheck = false
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                if (runningReadOnlyCheck) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    stringResource(MR.strings.tg_cloud_test_readonly),
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(
                                enabled = !runningDiag && !runningReadOnlyCheck && tokenInput.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        runningDiag = true
                                        preferences.botToken.set(tokenInput.trim())
                                        preferences.chatId.set(chatIdInput.trim())
                                        val chosenTopic = eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
                                            .parseTopicInput(testTopicInput)
                                            ?.topicId
                                        val result = cloudManager.runFullConfigurationDiagnostic(
                                            rawToken = tokenInput.trim(),
                                            rawChatId = chatIdInput.trim(),
                                            targetTopicId = chosenTopic,
                                            allowGeneralTopic = allowGeneralTest || chosenTopic == 1L,
                                        )
                                        if (result.resolvedChatId.isNotBlank()) {
                                            chatIdInput = result.resolvedChatId
                                            preferences.chatId.set(result.resolvedChatId)
                                            cloudManager.discoverForumTopicsWithStatus(result.resolvedChatId, tokenInput.trim())
                                        }
                                        diagnosticResult = result
                                        runningDiag = false
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                if (runningDiag) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = stringResource(MR.strings.tg_cloud_run_diagnostic),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        diagnosticResult?.steps?.forEach { (k, v) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = if (v.startsWith("OK")) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (v.startsWith("OK")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text("${diagnosticStepDisplayName(k)}: $v", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (step < 1) {
                Button(
                    onClick = {
                        if (tokenInput.isNotBlank()) preferences.botToken.set(tokenInput.trim())
                        if (chatIdInput.isNotBlank()) preferences.chatId.set(chatIdInput.trim())
                        step += 1
                    },
                ) {
                    Text(stringResource(MR.strings.tg_cloud_next))
                }
            } else {
                Button(
                    onClick = {
                        if (tokenInput.isNotBlank()) preferences.botToken.set(tokenInput.trim())
                        if (chatIdInput.isNotBlank()) preferences.chatId.set(chatIdInput.trim())
                        onDismiss()
                    },
                ) {
                    Text(stringResource(MR.strings.tg_cloud_wizard_finish))
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(MR.strings.action_close))
                }
                if (step > 0) {
                    OutlinedButton(onClick = { step -= 1 }) {
                        Text(stringResource(MR.strings.tg_cloud_back))
                    }
                }
            }
        },
    )
}

@Composable
private fun TelegramCloudTransferHistoryDialog(
    cloudManager: TelegramCloudManager,
    onDismiss: () -> Unit,
) {
    val history by cloudManager.transferHistory.collectAsState()
    val scope = rememberCoroutineScope()
    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.tg_cloud_history_button)) },
        text = {
            if (history.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.tg_cloud_history_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(history, key = { "${it.id}_${it.timestamp}" }) { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = "${item.title} — ${item.chapterName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val mb = String.format("%.2f MB", item.sizeBytes / (1024f * 1024f))
                                Text(
                                    text = "${item.status} • ${item.artifactKind} • $mb • ${formatter.format(Date(item.timestamp))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.status == "FAILED") {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                                if (item.chatId.isNotBlank() || item.topicId != null) {
                                    val topicWord = stringResource(MR.strings.tg_cloud_topic_id_label)
                                    val destText = buildString {
                                        if (item.chatId.isNotBlank()) append("Chat ${item.chatId}")
                                        if (item.topicId != null) {
                                            if (isNotEmpty()) append(" • ")
                                            append("$topicWord #${item.topicId}")
                                            if (item.topicTitle.isNotBlank()) append(" (${item.topicTitle})")
                                        }
                                    }
                                    Text(
                                        text = destText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (item.localPreserved) {
                                        stringResource(MR.strings.tg_cloud_local_kept_badge)
                                    } else {
                                        stringResource(MR.strings.tg_cloud_local_removed_badge)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (item.errorReason.isNotBlank()) {
                                    Text(
                                        text = item.errorReason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_close))
            }
        },
        dismissButton = {
            if (history.isNotEmpty()) {
                TextButton(onClick = { scope.launch { cloudManager.clearTransferHistory() } }) {
                    Text(stringResource(MR.strings.tg_cloud_history_clear))
                }
            }
        },
    )
}

@Composable
private fun diagnosticStepDisplayName(stepKey: String): String = when (stepKey) {
    "getMe" -> stringResource(MR.strings.tg_cloud_diag_step_bot)
    "getChat" -> stringResource(MR.strings.tg_cloud_diag_step_chat)
    "getChatMember" -> stringResource(MR.strings.tg_cloud_diag_step_permissions)
    "topicGuard" -> stringResource(MR.strings.tg_cloud_diag_step_topic)
    "sendDocument" -> stringResource(MR.strings.tg_cloud_diag_step_upload)
    "getFile" -> stringResource(MR.strings.tg_cloud_diag_step_download)
    "roundTripSha256" -> stringResource(MR.strings.tg_cloud_diag_step_integrity)
    else -> stepKey
}

@Composable
private fun WizardResponsiveButtonPair(
    primary: @Composable (Modifier) -> Unit,
    secondary: @Composable (Modifier) -> Unit,
    breakpointDp: Int = 400,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth >= breakpointDp.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primary(Modifier.weight(1f))
                secondary(Modifier.weight(1f))
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primary(Modifier.fillMaxWidth())
                secondary(Modifier.fillMaxWidth())
            }
        }
    }
}
