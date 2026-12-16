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
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.telegram.BotValidationResult
import eu.kanade.tachiyomi.data.telegram.CloudConfigDiagnostic
import eu.kanade.tachiyomi.data.telegram.CloudDetectedChat
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TelegramCloudAssistantCard(
    preferences: TelegramPreferences,
    onOpenTutorial: () -> Unit,
) {
    val cloudManager = remember { Injekt.get<TelegramCloudManager>() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isVerified by preferences.cloudSetupVerified.changes().collectAsState(initial = preferences.cloudSetupVerified.get())
    val verifiedBot by preferences.cloudVerifiedBotUsername.changes().collectAsState(initial = preferences.cloudVerifiedBotUsername.get())
    val history by cloudManager.transferHistory.collectAsState()

    var showWizard by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var runningQuickCheck by remember { mutableStateOf(false) }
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
                    Text(
                        text = if (isVerified) {
                            stringResource(MR.strings.tg_cloud_status_verified, verifiedBot.ifBlank { "bot" })
                        } else {
                            stringResource(MR.strings.tg_cloud_status_pending)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isVerified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
                                text = "• $stepName: $msg",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { showWizard = true }) {
                    Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(MR.strings.tg_cloud_wizard_button))
                }
                OutlinedButton(
                    enabled = !runningQuickCheck,
                    onClick = {
                        scope.launch {
                            runningQuickCheck = true
                            val result = cloudManager.runFullConfigurationDiagnostic()
                            quickDiag = result
                            runningQuickCheck = false
                            val okMsg = context.ctxStringResource(MR.strings.tg_cloud_diag_ok_toast)
                            val failMsg = context.ctxStringResource(MR.strings.tg_cloud_diag_fail_toast)
                            context.toast(
                                if (result.overallOk) {
                                    okMsg
                                } else {
                                    result.errorSummary.ifBlank { failMsg }
                                },
                            )
                        }
                    },
                ) {
                    if (runningQuickCheck) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(MR.strings.tg_cloud_test_now))
                }
                OutlinedButton(onClick = { showHistory = true }) {
                    Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("${stringResource(MR.strings.tg_cloud_history_button)} (${history.size})")
                }
                TextButton(onClick = onOpenTutorial) {
                    Text(stringResource(MR.strings.tg_view_tutorial))
                }
            }
        }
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
                    (0..4).forEach { idx ->
                        FilterChip(
                            selected = step == idx,
                            onClick = { step = idx },
                            label = { Text("${idx + 1}") },
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (step) {
                    0 -> {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_1_title),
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
                    }

                    1 -> {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_2_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_2_desc),
                            style = MaterialTheme.typography.bodySmall,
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
                                                preferences.enableTelegramCloud.set(true)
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
                                    "✓ @${res.botUsername} (${res.botName}) autenticado!"
                                } else {
                                    "✕ ${res.error}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    2 -> {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_3_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_3_desc),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = chatIdInput,
                            onValueChange = { chatIdInput = it },
                            label = { Text(stringResource(MR.strings.pref_telegram_chat_id)) },
                            placeholder = { Text("-1001234567890 / @canal") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                                    },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(chat.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = "${chat.type} • ID: ${chat.chatId}${if (chat.username.isNotBlank()) " (@${chat.username})" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    3 -> {
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_4_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_4_desc),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(
                            enabled = !runningDiag,
                            onClick = {
                                scope.launch {
                                    runningDiag = true
                                    preferences.botToken.set(tokenInput.trim())
                                    preferences.chatId.set(chatIdInput.trim())
                                    preferences.enableTelegramCloud.set(true)
                                    val result = cloudManager.runFullConfigurationDiagnostic(
                                        rawToken = tokenInput.trim(),
                                        rawChatId = chatIdInput.trim(),
                                    )
                                    if (result.resolvedChatId.isNotBlank()) {
                                        chatIdInput = result.resolvedChatId
                                        preferences.chatId.set(result.resolvedChatId)
                                    }
                                    diagnosticResult = result
                                    runningDiag = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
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
                                Text("$k: $v", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    else -> {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_5_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_5_desc),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = stringResource(MR.strings.tg_cloud_step_5_local_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step < 4) {
                    TextButton(
                        onClick = {
                            if (tokenInput.isNotBlank()) preferences.botToken.set(tokenInput.trim())
                            if (chatIdInput.isNotBlank()) preferences.chatId.set(chatIdInput.trim())
                            step += 1
                        },
                    ) {
                        Text(stringResource(MR.strings.tg_cloud_next))
                    }
                }
                Button(
                    onClick = {
                        if (tokenInput.isNotBlank()) preferences.botToken.set(tokenInput.trim())
                        if (chatIdInput.isNotBlank()) preferences.chatId.set(chatIdInput.trim())
                        onDismiss()
                    },
                ) {
                    Text(stringResource(MR.strings.action_close))
                }
            }
        },
        dismissButton = {
            if (step > 0) {
                TextButton(onClick = { step -= 1 }) {
                    Text(stringResource(MR.strings.tg_cloud_back))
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
                                    text = "${item.status} • $mb • ${formatter.format(Date(item.timestamp))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.status == "FAILED") {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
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
private fun WizardResponsiveButtonPair(
    primary: @Composable (Modifier) -> Unit,
    secondary: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth >= 400.dp) {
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
