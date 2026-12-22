package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.telegram.QrCodeMatrixEncoder
import eu.kanade.tachiyomi.data.telegram.TelegramCodeDeliveryType
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.tg_auth_change_phone
import tachiyomi.i18n.tg_auth_code
import tachiyomi.i18n.tg_auth_connect
import tachiyomi.i18n.tg_auth_connected
import tachiyomi.i18n.tg_auth_connected_as
import tachiyomi.i18n.tg_auth_continue
import tachiyomi.i18n.tg_auth_delivery_app
import tachiyomi.i18n.tg_auth_delivery_call
import tachiyomi.i18n.tg_auth_delivery_fragment
import tachiyomi.i18n.tg_auth_delivery_generic
import tachiyomi.i18n.tg_auth_delivery_sms
import tachiyomi.i18n.tg_auth_disconnect
import tachiyomi.i18n.tg_auth_disconnect_confirm_action
import tachiyomi.i18n.tg_auth_disconnect_confirm_body
import tachiyomi.i18n.tg_auth_disconnect_confirm_title
import tachiyomi.i18n.tg_auth_disconnected
import tachiyomi.i18n.tg_auth_email
import tachiyomi.i18n.tg_auth_email_desc
import tachiyomi.i18n.tg_auth_err_code
import tachiyomi.i18n.tg_auth_err_code_expired
import tachiyomi.i18n.tg_auth_err_password
import tachiyomi.i18n.tg_auth_err_phone
import tachiyomi.i18n.tg_auth_err_resend
import tachiyomi.i18n.tg_auth_password
import tachiyomi.i18n.tg_auth_password_desc
import tachiyomi.i18n.tg_auth_phone
import tachiyomi.i18n.tg_auth_phone_desc
import tachiyomi.i18n.tg_auth_qr_button
import tachiyomi.i18n.tg_auth_qr_copied
import tachiyomi.i18n.tg_auth_qr_copy_link
import tachiyomi.i18n.tg_auth_qr_desc
import tachiyomi.i18n.tg_auth_resend
import tachiyomi.i18n.tg_auth_restarting
import tachiyomi.i18n.tg_auth_send
import tachiyomi.i18n.tg_auth_shared_cloud_note
import tachiyomi.i18n.tg_auth_shared_ext_note
import tachiyomi.i18n.tg_auth_title
import tachiyomi.i18n.tg_auth_use_phone
import tachiyomi.i18n.tg_ext_error_flood_wait

enum class TelegramAuthUiContext {
    CLOUD,
    EXTENSION,
}

@Composable
fun TelegramSharedAccountCard(
    manager: TelegramExtensionManager,
    contextMode: TelegramAuthUiContext,
    modifier: Modifier = Modifier,
    onOpenAuthDialog: () -> Unit,
    onAuthenticated: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val authState by manager.authState.collectAsState()
    val connectedAccount by manager.connectedAccount.collectAsState()
    var showDisconnectConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(contextMode) {
        withContext(Dispatchers.IO) {
            when (contextMode) {
                TelegramAuthUiContext.CLOUD -> manager.ensureInitializedIfSessionExists()
                TelegramAuthUiContext.EXTENSION -> manager.ensureInitialized()
            }
        }
    }

    var wasReady by remember { mutableStateOf(authState == TelegramUserAuthState.Ready) }
    LaunchedEffect(authState) {
        val isReady = authState == TelegramUserAuthState.Ready
        if (isReady && !wasReady) {
            onAuthenticated()
        }
        wasReady = isReady
    }

    val currentAuth = authState
    val isPendingAuth = currentAuth is TelegramUserAuthState.WaitCode ||
        currentAuth is TelegramUserAuthState.WaitQrCode ||
        currentAuth is TelegramUserAuthState.WaitPassword ||
        currentAuth is TelegramUserAuthState.WaitEmailAddress ||
        currentAuth is TelegramUserAuthState.WaitEmailCode ||
        currentAuth is TelegramUserAuthState.WaitRegistration
    val accountLabel = connectedAccount?.formattedLabel().orEmpty()

    val isConnecting = currentAuth is TelegramUserAuthState.LoggingOut || isPendingAuth
    val isError = currentAuth is TelegramUserAuthState.Error
    val isReady = currentAuth == TelegramUserAuthState.Ready
    val obsidianPurple = Color(0xFF7C4DFF)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            when {
                isReady -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = when {
                        isReady -> Icons.Outlined.VerifiedUser
                        isError -> Icons.Outlined.ErrorOutline
                        else -> Icons.Outlined.AccountCircle
                    },
                    contentDescription = null,
                    tint = when {
                        isReady -> MaterialTheme.colorScheme.primary
                        isError -> MaterialTheme.colorScheme.error
                        else -> obsidianPurple
                    },
                    modifier = Modifier.size(28.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(MR.strings.tg_auth_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    val subtitleText = when (currentAuth) {
                        TelegramUserAuthState.Ready -> {
                            if (accountLabel.isNotBlank()) {
                                stringResource(MR.strings.tg_auth_connected_as, accountLabel)
                            } else {
                                stringResource(MR.strings.tg_auth_connected)
                            }
                        }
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
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = when {
                            isError -> MaterialTheme.colorScheme.error
                            isReady -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            if (isReady) {
                OutlinedButton(
                    onClick = { showDisconnectConfirm = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Logout,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(MR.strings.tg_auth_disconnect),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Button(
                    enabled = currentAuth !is TelegramUserAuthState.LoggingOut,
                    onClick = {
                        if (isError) {
                            scope.launch {
                                manager.restartAuthToPhoneNumber()
                                onOpenAuthDialog()
                            }
                        } else {
                            onOpenAuthDialog()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isError) MaterialTheme.colorScheme.error else obsidianPurple,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    if (isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Icon(
                            imageVector = if (isError) Icons.Outlined.Refresh else Icons.Outlined.AccountCircle,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isError -> stringResource(MR.strings.action_retry)
                            isPendingAuth -> stringResource(MR.strings.tg_auth_continue)
                            else -> stringResource(MR.strings.tg_auth_connect)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                text = stringResource(
                    if (contextMode == TelegramAuthUiContext.CLOUD) {
                        MR.strings.tg_auth_shared_cloud_note
                    } else {
                        MR.strings.tg_auth_shared_ext_note
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isPendingAuth) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                manager.restartAuthToPhoneNumber()
                                onOpenAuthDialog()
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

    if (showDisconnectConfirm) {
        TelegramSharedDisconnectDialog(
            accountLabel = accountLabel,
            onConfirmDisconnect = {
                showDisconnectConfirm = false
                scope.launch { manager.logout() }
            },
            onDismiss = { showDisconnectConfirm = false },
        )
    }
}

@Composable
fun TelegramSharedDisconnectDialog(
    accountLabel: String,
    onConfirmDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.tg_auth_disconnect_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (accountLabel.isNotBlank()) {
                    Text(
                        text = accountLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = stringResource(MR.strings.tg_auth_disconnect_confirm_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            Button(onClick = onConfirmDisconnect) {
                Text(stringResource(MR.strings.tg_auth_disconnect_confirm_action))
            }
        },
    )
}

@Composable
fun TelegramSharedAuthDialog(
    manager: TelegramExtensionManager,
    onDismiss: () -> Unit,
    onAuthenticated: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val currentAuth by manager.authState.collectAsState()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            manager.ensureInitialized()
        }
    }

    val timeoutInitial = (currentAuth as? TelegramUserAuthState.WaitCode)?.timeoutSeconds ?: 0
    var resendRemainingSec by remember(currentAuth) { mutableIntStateOf(timeoutInitial.coerceAtLeast(0)) }

    LaunchedEffect(currentAuth) {
        localError = (currentAuth as? TelegramUserAuthState.Error)?.message
        isSubmitting = false
        if (currentAuth == TelegramUserAuthState.Ready) {
            input = ""
            onAuthenticated()
            onDismiss()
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

    val deliveryInfoText = when (val st = currentAuth) {
        is TelegramUserAuthState.WaitQrCode -> stringResource(MR.strings.tg_auth_qr_desc)
        is TelegramUserAuthState.WaitCode -> {
            val channelDesc = when (st.deliveryType) {
                TelegramCodeDeliveryType.TELEGRAM_APP -> stringResource(MR.strings.tg_auth_delivery_app)
                TelegramCodeDeliveryType.SMS -> stringResource(MR.strings.tg_auth_delivery_sms)
                TelegramCodeDeliveryType.CALL,
                TelegramCodeDeliveryType.FLASH_CALL,
                TelegramCodeDeliveryType.MISSED_CALL,
                -> stringResource(MR.strings.tg_auth_delivery_call)
                TelegramCodeDeliveryType.FRAGMENT -> stringResource(MR.strings.tg_auth_delivery_fragment)
                else -> stringResource(MR.strings.tg_auth_delivery_generic)
            }
            val masked = st.phoneNumberMasked.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            "$channelDesc$masked"
        }
        is TelegramUserAuthState.WaitPassword -> {
            val hint = st.passwordHint.takeIf { it.isNotBlank() }?.let { "\nDica: $it" }.orEmpty()
            "${stringResource(MR.strings.tg_auth_password_desc)}$hint"
        }
        is TelegramUserAuthState.WaitEmailAddress -> stringResource(MR.strings.tg_auth_email_desc)
        is TelegramUserAuthState.WaitEmailCode -> st.emailPattern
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
            if (!isSubmitting) onDismiss()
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
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismiss,
            ) {
                Text(stringResource(MR.strings.action_cancel))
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
    )
}
